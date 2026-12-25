package dev.intentapp.android.conversation

import dev.intent.core.protocol.models.ChatEntity
import dev.intent.core.protocol.models.ChatPush
import dev.intent.core.protocol.models.CondensedItem
import dev.intent.core.protocol.models.CondensedPage
import dev.intent.core.protocol.models.ConversationMessage
import dev.intent.core.protocol.models.ConversationPage
import dev.intent.core.protocol.models.EntityDelta
import java.io.Closeable
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ConversationState(
    val messages: List<ConversationMessage> = emptyList(),
    val nextToken: String? = null,
    val isLoading: Boolean = true,
    val loadingOlder: Boolean = false,
    val hydrating: Set<String> = emptySet(),
    val error: String? = null,
    val isStreaming: Boolean = false,
    /** Grouped history. [messages] then holds only the messages those groups show. */
    val condensed: CondensedState? = null
)

/** Every message that can be on screen, including rows inside expanded groups. */
internal fun ConversationState.loadedMessages(): List<ConversationMessage> =
    condensed?.shownMessages() ?: messages

/** The newest message this view has shown. Grouped updates only name the one that began them. */
internal fun ConversationState.seenMessageId(): String? {
    val tail = condensed?.visibleItems?.lastOrNull()
        ?.takeIf { it.kind == CondensedItem.UPDATES && it.liveSection == null }
    return tail?.let { it.singleSection?.inputMessageId ?: it.pendingInputMessageId }
        ?.ifEmpty { null }
        ?: messages.lastOrNull { it.isStreaming != true && it.id.isNotEmpty() }?.id
}

/** Snapshot epochs fence paging and hydration replies across reconnects and invalidations. */
@Suppress("TooManyFunctions") // Paging and refresh share the same synchronized lifecycle.
class ConversationStore(private val session: ConversationSession, private val agentId: String) :
    Closeable {
    private val mutableState = MutableStateFlow(ConversationState())
    val state = mutableState.asStateFlow()
    private var lease: Closeable? = null
    private var activityLease: Closeable? = null
    private var chatLive = false
    private var generation = 0L
    private var epoch = 0L
    private var closed = false
    private var refreshHistory: ConversationState? = null
    private var refreshGap: RefreshGap? = null
    private var sectionRequest = 0L

    val supportsCondensed: Boolean get() = session.condensed?.supported == true

    @Synchronized
    fun start() {
        if (closed || lease != null) return
        val current = ++generation
        var subscribed = false
        lease = session.subscribe(
            { push -> guarded(current) { apply(push) } },
            {
                guarded(current) {
                    // Only the requested refresh retains history, not a later reconnect.
                    if (subscribed) refreshHistory = null
                    subscribed = true
                    resetPending()
                }
            },
            { guarded(current) { fail() } }
        )
        activityLease = session.subscribeActivity { activity ->
            guarded(current) {
                val streaming = activity.streaming(chatLive)
                if (streaming != null) {
                    mutableState.value = state.value.copy(isStreaming = streaming)
                }
            }
        }
    }

    @Synchronized
    private fun guarded(current: Long, action: () -> Unit) {
        if (!closed && generation == current) action()
    }

    private fun resetPending() {
        refreshGap = null
        chatLive = false
        epoch++
        mutableState.value =
            state.value.copy(
                isLoading = true,
                loadingOlder = false,
                hydrating = emptySet(),
                error = null
            )
    }

    private fun apply(push: ChatPush) {
        push.condensed?.let {
            applyCondensed(it)
            return
        }
        val snapshot = push.snapshot
        val delta = push.delta
        if (snapshot != null) {
            if (snapshot.agentId != agentId) return
            chatLive = true
            epoch++
            // Grouped rows cannot be joined to plain pages.
            val retained = refreshHistory
                ?.takeIf { it.condensed == null && it.messages.isNotEmpty() }
            refreshHistory = null
            refreshGap = null
            val tail = ConversationState(
                snapshot.messages.distinctBy { it.id },
                snapshot.nextToken,
                false,
                isStreaming = snapshot.turnInFlight ||
                    snapshot.isResponding ||
                    snapshot.messages.any { it.isStreaming == true }
            )
            if (retained == null || tail.messages.isEmpty()) {
                mutableState.value = tail
            } else {
                refreshGap = RefreshGap(retained, tail)
                mutableState.value =
                    state.value.copy(
                        isLoading = false,
                        loadingOlder = true,
                        isStreaming = tail.isStreaming
                    )
                fillRefreshGap()
            }
        } else if (delta != null && !state.value.isLoading) {
            refreshGap?.deltas?.add(delta)
            val condensed = state.value.condensed?.applyLive(delta, agentId)
            mutableState.value = state.value.copy(
                messages = condensed?.flatten()
                    ?: reduceConversation(state.value.messages, delta, agentId),
                condensed = condensed,
                isStreaming = delta.streaming(state.value.isStreaming, agentId),
                error = null
            )
        }
    }

    private fun applyCondensed(page: CondensedPage) {
        val current = state.value
        val streaming = page.turnInFlight || page.items.streaming()
        val fromSeq = page.replaceFromSeq
        if (fromSeq != null) {
            val resident = current.condensed ?: return
            val (next, keptOlder) = resident.replaceTail(page, fromSeq)
            if (!keptOlder) epoch++
            mutableState.value = current.copy(
                messages = next.flatten(),
                condensed = next,
                nextToken = if (keptOlder) current.nextToken else page.nextToken,
                loadingOlder = keptOlder && current.loadingOlder,
                hydrating = if (keptOlder) current.hydrating else emptySet(),
                isStreaming = streaming,
                error = null
            )
            return
        }
        chatLive = true
        epoch++
        val retained = refreshHistory
        refreshHistory = null
        refreshGap = null
        val older = retained?.condensed?.olderThan(page.items).orEmpty()
        val next = CondensedState(older + page.items)
        mutableState.value = ConversationState(
            next.flatten(),
            if (older.isEmpty()) page.nextToken else retained?.nextToken,
            isLoading = false,
            isStreaming = streaming,
            condensed = next
        )
    }

    private fun CondensedState.flatten() = items.flatMap { it.allMessages() }

    private fun fillRefreshGap() {
        val gap = refreshGap ?: return
        val tail = gap.tail
        val retainedIds = gap.retained.messages.map { it.id }.toSet()
        val overlap = tail.messages.indexOfFirst { it.id in retainedIds }
        val token = tail.nextToken
        val pagingStopped = gap.tokens.size >= MAX_REFRESH_PAGES || token in gap.tokens
        if (overlap >= 0 || token == null || pagingStopped) {
            val retainedIndex = gap.retained.messages.indexOfFirst {
                it.id ==
                    tail.messages.firstOrNull()?.id
            }
            val prefix = gap.retained.messages.take(retainedIndex.coerceAtLeast(0))
            mutableState.value = tail.copy(
                messages = gap.deltas.fold(prefix + tail.messages) { messages, delta ->
                    reduceConversation(messages, delta, agentId)
                },
                nextToken = if (retainedIndex >= 0) gap.retained.nextToken else token,
                isStreaming = state.value.isStreaming
            )
            refreshGap = null
            return
        }
        gap.tokens.add(token)
        val current = epoch
        session.history(token).whenComplete { page, error ->
            synchronized(this) {
                if (!closed && epoch == current && refreshGap === gap) {
                    if (error != null || page.agentId != agentId) {
                        fail()
                    } else {
                        gap.prepend(page)
                        fillRefreshGap()
                    }
                }
            }
        }
    }

    @Suppress("ReturnCount") // Paging prerequisites, then one of two history formats.
    @Synchronized
    fun loadOlder() {
        val token = state.value.nextToken ?: return
        if (closed || state.value.isLoading || state.value.loadingOlder) return
        val current = epoch
        mutableState.value = state.value.copy(loadingOlder = true, error = null)
        if (state.value.condensed != null) {
            loadOlderCondensed(token, current)
            return
        }
        session.history(token).whenComplete { page, error ->
            synchronized(this) {
                if (!closed && epoch == current) {
                    if (error != null || page.agentId != agentId) {
                        fail()
                    } else {
                        // Current rows win overlap: live updates cannot be erased by a slow page.
                        val currentIds = state.value.messages.map { it.id }.toSet()
                        mutableState.value = state.value.copy(
                            messages =
                            page.messages.filter {
                                it.id !in currentIds
                            } + state.value.messages,
                            nextToken = page.nextToken?.takeUnless { it == token },
                            loadingOlder = false
                        )
                    }
                }
            }
        }
    }

    private fun loadOlderCondensed(token: String, current: Long) {
        val source = session.condensed ?: return
        source.older(token).whenComplete { page, error ->
            synchronized(this) {
                if (!closed && epoch == current && state.value.nextToken == token) {
                    if (error != null) {
                        fail()
                    } else {
                        val next = state.value.condensed?.prepend(page)
                        mutableState.value = state.value.copy(
                            messages = next?.flatten() ?: state.value.messages,
                            condensed = next,
                            nextToken = page.nextToken?.takeUnless { it == token },
                            loadingOlder = false
                        )
                    }
                }
            }
        }
    }

    /** Switches between grouped and full history. Takes effect before or after [start]. */
    @Suppress("ReturnCount") // Only an open, supported conversation has to reload.
    @Synchronized
    fun setCondensed(enabled: Boolean) {
        val source = session.condensed ?: return
        if (closed || source.enabled == enabled) return
        source.enabled = enabled
        if (lease == null || !source.supported) return
        stop()
        mutableState.value = ConversationState()
        start()
    }

    @Synchronized
    fun toggle(target: CondensedTarget) {
        val current = state.value.condensed ?: return
        val opening = target !in current.expanded
        updateCondensed {
            it.copy(expanded = if (opening) it.expanded + target else it.expanded - target)
        }
        if (!opening) return
        val single = current.items.firstOrNull { it.target() == target }
            ?.takeIf { it.visibleUpdateCount == 1 }?.singleSection
        when {
            !target.headers -> if (target !in current.messages) load(target)
            target in current.headers -> Unit
            single != null -> updateCondensed {
                it.copy(headers = it.headers + (target to CondensedSection(listOf(single))))
            }
            else -> load(target)
        }
    }

    /** Reads the first page of a range, its next page, or retries the page that failed. */
    @Synchronized
    fun load(target: CondensedTarget) {
        val current = state.value.condensed
        val source = session.condensed
        if (closed || current == null || source == null) return
        if (target.headers) {
            loadSection(
                current.headers[target],
                { next -> updateCondensed { it.copy(headers = it.headers + (target to next)) } },
                { state.value.condensed?.headers?.get(target) },
                { token ->
                    source.headers(target, token).thenApply { it.sections to it.nextToken }
                },
                // Header pages run backward in time; message pages run forward.
                { loaded, page -> (page + loaded).distinctBy { it.id } }
            )
        } else {
            loadSection(
                current.messages[target],
                { next -> updateCondensed { it.copy(messages = it.messages + (target to next)) } },
                { state.value.condensed?.messages?.get(target) },
                { token ->
                    source.messages(target, token).thenApply { it.messages to it.nextToken }
                },
                { loaded, page -> (loaded + page).distinctBy { it.id } }
            )
        }
    }

    private fun <T> loadSection(
        previous: CondensedSection<T>?,
        write: (CondensedSection<T>) -> Unit,
        read: () -> CondensedSection<T>?,
        fetch: (String?) -> CompletableFuture<Pair<List<T>, String?>>,
        join: (List<T>, List<T>) -> List<T>
    ) {
        if (previous?.loading == true) return
        val request = ++sectionRequest
        val started = (previous ?: CondensedSection())
            .copy(loading = true, failed = false, request = request)
        write(started)
        fetch(started.nextToken).whenComplete { page, error ->
            synchronized(this) {
                val entry = read()
                if (!closed && entry?.request == request) {
                    write(
                        if (error != null) {
                            entry.copy(loading = false, failed = true)
                        } else {
                            entry.copy(
                                rows = join(entry.rows, page.first),
                                nextToken = page.second?.takeUnless { it == started.nextToken },
                                loading = false
                            )
                        }
                    )
                }
            }
        }
    }

    private fun updateCondensed(change: (CondensedState) -> CondensedState) {
        mutableState.value = state.value.copy(condensed = state.value.condensed?.let(change))
    }

    @Synchronized
    fun hydrate(messageId: String, blockId: String) {
        val original = state.value.loadedMessages().filter { it.id == messageId }
            .firstNotNullOfOrNull { row -> row.contentBlocks.find { it.id == blockId } }
            ?: return
        if (closed || blockId in state.value.hydrating) return
        val current = epoch
        mutableState.value =
            state.value.copy(hydrating = state.value.hydrating + blockId, error = null)
        session.hydrate(messageId, blockId).whenComplete { result, error ->
            synchronized(this) {
                if (!closed && epoch == current) {
                    mutableState.value =
                        state.value.copy(hydrating = state.value.hydrating - blockId)
                    if (error != null || result.block.id != blockId) {
                        fail()
                    } else {
                        // A live block replacement always wins over an older read.
                        val patch = { message: ConversationMessage ->
                            if (message.id == messageId) {
                                message.copy(
                                    contentBlocks = message.contentBlocks.map {
                                        if (it == original) result.block else it
                                    }
                                )
                            } else {
                                message
                            }
                        }
                        mutableState.value = state.value.copy(
                            messages = state.value.messages.map(patch),
                            condensed = state.value.condensed?.mapMessages(patch)
                        )
                    }
                }
            }
        }
    }

    private fun fail() {
        refreshHistory = null
        refreshGap = null
        mutableState.value =
            state.value.copy(
                isLoading = false,
                loadingOlder = false,
                error = "Cannot load conversation. Retry."
            )
    }

    @Synchronized
    fun refresh() {
        val history = state.value
        stop()
        refreshHistory = history
        start()
    }

    @Synchronized
    fun stop() {
        refreshHistory = null
        generation++
        resetPending()
        lease?.close()
        lease = null
        activityLease?.close()
        activityLease = null
    }

    @Synchronized
    override fun close() {
        closed = true
        stop()
    }
}

private const val MAX_REFRESH_PAGES = 10

private class RefreshGap(val retained: ConversationState, var tail: ConversationState) {
    val tokens = mutableSetOf<String>()
    val deltas = mutableListOf<EntityDelta<ChatEntity>>()

    fun prepend(page: ConversationPage) {
        // Snapshot rows and live updates win over older page copies.
        val currentIds = tail.messages.map { it.id }.toSet()
        tail = tail.copy(
            messages =
            page.messages.distinctBy { it.id }.filter { it.id !in currentIds } + tail.messages,
            nextToken = page.nextToken
        )
    }
}
