package dev.intentapp.android.conversation

import dev.intent.core.protocol.RpcError
import dev.intent.core.protocol.RpcErrorCode
import dev.intent.core.protocol.models.Agent
import dev.intent.core.protocol.models.CommandResult
import dev.intent.core.protocol.models.ContentBlock
import dev.intent.core.protocol.models.ConversationMessage
import dev.intent.core.protocol.models.ConversationPage
import dev.intent.core.protocol.models.QueueResult
import dev.intent.core.protocol.models.QueuedMessage
import dev.intent.core.protocol.models.ResourceContents
import dev.intent.core.protocol.models.SendResult
import dev.intent.core.protocol.session.RpcException
import java.io.Closeable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationSendStoreTest {
    private val commands = FakeCommands()
    private val store = ConversationSendStore(commands, "agent")

    @Test
    fun draftClearsOnlyAfterConfirmedSendAndEchoClearsAfterUncertainReply() {
        val draft = ComposerDraft("keep me")
        store.send(draft.text, onConfirmed = draft.confirmation())
        assertEquals("keep me", draft.text)
        val sent = commands.sent.single()
        sent.result.completeExceptionally(IllegalStateException("timeout"))
        assertEquals("keep me", draft.text)
        store.observe(listOf(ConversationMessage("echo", "user", appMessageId = sent.id)))
        assertEquals("", draft.text)
    }

    @Test
    fun confirmedSendPreservesTextEditedWhileRequestWasPending() {
        val draft = ComposerDraft("first")
        store.send(draft.text, onConfirmed = draft.confirmation())
        draft.text = "second"
        commands.sent.single().result.complete(SendResult(true, false, messageId = "confirmed"))
        assertEquals("second", draft.text)
    }

    @Test
    fun suggestionSendsOnlyPromptAndRejectsDuplicateUntilReconciled() {
        val draft = ComposerDraft().apply { text = "Unfinished draft" }
        assertTrue(store.sendSuggestedPrompt("Run tests"))
        assertFalse(store.sendSuggestedPrompt("Run tests"))
        val sent = commands.sent.single()
        assertEquals("Run tests", sent.content)
        assertNull(sent.metadata)
        assertTrue(commands.images.isEmpty())
        assertTrue(store.state.value.attempts.single().files.isEmpty())
        assertEquals("Unfinished draft", draft.text)
        sent.result.completeExceptionally(IllegalStateException("timeout"))
        assertFalse(store.sendSuggestedPrompt("Run tests"))
        assertEquals(SendStatus.UNCONFIRMED, store.state.value.attempts.single().status)
        store.observe(listOf(ConversationMessage("echo", "user", appMessageId = sent.id)))
        assertTrue(store.sendSuggestedPrompt("Review code"))
    }

    @Test
    fun sendsOnceAndEchoWinsOverLateFailure() {
        store.send("Hello")
        val sent = commands.sent.single()
        assertEquals("Hello", sent.content)
        store.observe(listOf(ConversationMessage("canonical", "user", appMessageId = sent.id)))
        sent.result.completeExceptionally(IllegalStateException("timeout"))
        assertTrue(store.state.value.attempts.isEmpty())
        assertEquals(1, commands.sent.size)
    }

    @Test
    fun reconnectReconcilesUnconfirmedSendWithoutReplaying() {
        store.start()
        store.send("Hello")
        val sent = commands.sent.single()
        sent.result.completeExceptionally(IllegalStateException("disconnected"))
        assertEquals(SendStatus.UNCONFIRMED, store.state.value.attempts.single().status)
        commands.rows = listOf(ConversationMessage("server", "user", appMessageId = sent.id))
        commands.refresh()
        assertTrue(store.state.value.attempts.isEmpty())
        assertEquals(1, commands.sent.size)
    }

    @Test
    fun absentRowsAndUnknownCorrelationNeverProveNonDelivery() {
        store.send("Hello")
        commands.sent.single().result.completeExceptionally(IllegalStateException("timeout"))
        store.observe(
            listOf(ConversationMessage(commands.sent.single().id, "user", appMessageId = "foreign"))
        )
        store.refresh()
        assertEquals(SendStatus.UNCONFIRMED, store.state.value.attempts.single().status)
        assertEquals(1, commands.sent.size)
    }

    @Test
    fun queuedSendRetractsOnlyAfterAcknowledgement() {
        store.send("Later")
        val sent = commands.sent.single()
        val queued =
            QueuedMessage(
                "q",
                "Later",
                "now",
                0,
                buildJsonObject {
                    put("userAppMessageId", sent.id)
                }
            )
        commands.queued = listOf(queued)
        sent.result.complete(SendResult(true, true, queuedMessage = queued))
        assertEquals(SendStatus.QUEUED, store.state.value.attempts.single().status)
        store.retract("q")
        assertEquals("q", store.state.value.queue.single().id)
        commands.queued = emptyList()
        commands.removals.single().complete(CommandResult(true))
        assertTrue(store.state.value.queue.isEmpty())
        assertTrue(store.state.value.attempts.isEmpty())
    }

    @Test
    fun questionAnswerUsesTagAndReappearsAfterQueueRetraction() {
        commands.details =
            Agent(
                "agent",
                "Agent",
                metadata = buildJsonObject {
                    put("pendingQuestionsMessageId", "questions")
                }
            )
        commands.rows = listOf(questionRow())
        store.refresh()
        assertEquals("questions", store.state.value.questions?.messageId)
        val file = buildJsonObject {
            put("type", "file")
            put("attachmentId", "document")
        }
        assertTrue(
            store.answer(
                "questions",
                mapOf("q" to QuestionAnswer(listOf("One"), "custom")),
                files = listOf(file)
            )
        )
        assertEquals(listOf(file), commands.files)
        val sent = commands.sent.single()
        assertEquals("Q: Choose?\nA: One, (Other) custom", sent.content)
        assertEquals("questions", sent.metadata.answeredQuestion())
        assertFalse(store.answer("questions", emptyMap()))
        val queued = QueuedMessage(
            "q-row",
            sent.content,
            "now",
            0,
            buildJsonObject {
                put("type", "question_answers")
                put("answeredQuestionsMessageId", "questions")
                put("userAppMessageId", sent.id)
            }
        )
        commands.queued = listOf(queued)
        sent.result.complete(SendResult(true, true, queuedMessage = queued))
        assertNull(store.state.value.questions)
        store.retract("q-row")
        commands.queued = emptyList()
        commands.removals.single().complete(CommandResult(true))
        assertEquals("questions", store.state.value.questions?.messageId)
    }

    @Test
    fun explicitClearedMarkerAndStreamingRowsDoNotShowQuestions() {
        commands.rows = listOf(questionRow())
        commands.details =
            Agent(
                "agent",
                "Agent",
                metadata = buildJsonObject {
                    put("pendingQuestionsMessageId", "")
                }
            )
        store.refresh()
        assertNull(store.state.value.questions)
        commands.details = Agent("agent", "Agent")
        commands.rows = listOf(questionRow().copy(isStreaming = true))
        store.refresh()
        assertNull(store.state.value.questions)
    }

    @Test
    fun staleReadAndClosedMutationCannotOverwriteState() {
        val old = CompletableFuture<QueueResult>()
        commands.queueReply = old
        store.refresh()
        commands.queueReply = null
        commands.queued = listOf(QueuedMessage("new", "new", "now", 0))
        store.refresh()
        old.complete(QueueResult(true, emptyList()))
        assertEquals("new", store.state.value.queue.single().id)
        store.send("Hello")
        store.close()
        val before = store.state.value
        commands.sent.single().result.complete(SendResult(true, false))
        assertEquals(before, store.state.value)
    }

    @Test
    fun attachmentOnlySendKeepsReferencesAcrossUnconfirmedDelivery() {
        val image = buildJsonObject {
            put("type", "image")
            put("attachmentId", "photo")
        }
        assertTrue(store.send("", images = listOf(image)))
        assertEquals(listOf(image), commands.images)
        commands.sent.single().result.completeExceptionally(IllegalStateException("lost"))
        assertEquals(listOf(image), store.state.value.attempts.single().images)
        store.refresh()
        assertEquals(1, commands.sent.size)
    }

    @Test
    fun onlyLocalPreDispatchFailureAllowsRetryWithSameIdentityAndAttachments() {
        val image = buildJsonObject { put("attachmentId", "photo") }
        store.send("Hello", images = listOf(image))
        val sent = commands.sent.single()
        assertEquals(SendStatus.SENDING, store.state.value.attempts.single().status)
        sent.result.completeExceptionally(
            java.util.concurrent.CompletionException(
                dev.intent.core.protocol.session.SessionDisconnectedException(requestNotSent = true)
            )
        )
        assertEquals(SendStatus.NOT_SENT, store.state.value.attempts.single().status)
        store.retry(sent.id)
        assertEquals(SendStatus.SENDING, store.state.value.attempts.single().status)
        assertEquals(sent.id, commands.sent.last().id)
        assertEquals(listOf(image), commands.images)
        store.retry(sent.id)
        assertEquals(2, commands.sent.size)
        commands.sent.last().result.complete(SendResult(true, false, messageId = "canonical"))
        assertEquals(SendStatus.ACCEPTED, store.state.value.attempts.single().status)
        store.observe(listOf(ConversationMessage("canonical", "user", appMessageId = sent.id)))
        assertTrue(store.state.value.attempts.isEmpty())
    }

    @Test
    fun disconnectAfterDispatchAndRemoteFailureNeverAllowReplay() {
        store.send("Hello")
        val sent = commands.sent.single()
        sent.result.completeExceptionally(
            dev.intent.core.protocol.session.SessionDisconnectedException()
        )
        store.retry(sent.id)
        assertEquals(SendStatus.UNCONFIRMED, store.state.value.attempts.single().status)
        assertEquals(1, commands.sent.size)
        store.send("Next")
        commands.sent.last().result.complete(SendResult(false, false))
        store.retry(commands.sent.last().id)
        assertEquals(SendStatus.UNCONFIRMED, store.state.value.attempts.last().status)
        assertEquals(2, commands.sent.size)
    }

    @Test
    fun stopIsGuardedUntilTurnEndsAndReconnectDoesNotReplay() {
        commands.details = Agent("agent", "Agent", turnInFlight = true)
        store.refresh()
        store.stopReply()
        store.stopReply()
        assertEquals(1, commands.stops.size)
        commands.stops.single().complete(CommandResult(true))
        store.stopReply()
        assertEquals(1, commands.stops.size)
        commands.details = Agent("agent", "Agent")
        store.refresh()
        assertFalse(store.state.value.running)
        store.stopReply()
        assertEquals(1, commands.stops.size)
        store.observeRunning(true)
        store.stopReply()
        assertEquals(2, commands.stops.size)
    }

    @Test
    fun queueMutationsGuardDuplicatesAndPreserveQueuedSendNowOutcome() {
        commands.queued = listOf(QueuedMessage("q", "Original", "now", 0))
        store.refresh()
        store.editQueued("q", "  Updated  ")
        store.sendNow("q")
        store.retract("q")
        assertEquals(listOf("q" to "Updated"), commands.edits)
        assertTrue(commands.now.isEmpty())
        assertTrue(commands.removals.isEmpty())
        commands.queued = listOf(commands.queued.single().copy(content = "Updated"))
        commands.editResult.complete(CommandResult(true))
        assertEquals("Updated", store.state.value.queue.single().content)
        store.sendNow("q")
        store.sendNow("q")
        assertEquals(1, commands.now.size)
        commands.now.single().complete(
            SendResult(true, true, queuedMessage = commands.queued.single())
        )
        assertEquals("q", store.state.value.queue.single().id)
        store.sendNow("q")
        commands.queued = emptyList()
        commands.now.last().complete(SendResult(true, false, "q"))
        assertTrue(store.state.value.queue.isEmpty())
    }

    @Test
    fun dismissRejectsStaleSetsAndDoesNotResurfaceAfterRefresh() {
        commands.rows = listOf(questionRow())
        store.refresh()
        store.dismissQuestions("old")
        assertTrue(commands.dismissals.isEmpty())
        store.dismissQuestions("questions")
        store.dismissQuestions("questions")
        assertFalse(store.answer("questions", emptyMap()))
        assertEquals(1, commands.dismissals.size)
        commands.dismissals.single().complete(CommandResult(true))
        store.refresh()
        assertNull(store.state.value.questions)
        commands.rows = listOf(questionRow().copy(id = "new"))
        store.refresh()
        assertEquals("new", store.state.value.questions?.messageId)
    }

    @Test
    fun failedDismissalKeepsQuestionsAndClosedControlCannotChangeState() {
        commands.rows = listOf(questionRow())
        store.refresh()
        store.dismissQuestions("questions")
        commands.dismissals.single().completeExceptionally(IllegalStateException("offline"))
        assertEquals("questions", store.state.value.questions?.messageId)
        assertTrue(store.state.value.error!!.contains("dismissal"))
        store.dismissQuestions("questions")
        store.close()
        val before = store.state.value
        commands.dismissals.last().complete(CommandResult(true))
        assertEquals(before, store.state.value)
    }

    @Test
    fun concurrentQueueMutationsApplyUnderLockWithoutClobberingOtherItems() {
        commands.queued = listOf(
            QueuedMessage("q1", "First", "now", 0),
            QueuedMessage("q2", "Second", "now", 1)
        )
        store.refresh()
        commands.queueReply = CompletableFuture()
        store.editQueued("q1", "First edited")
        store.retract("q2")

        val started = CountDownLatch(1)
        val completer = thread(start = false) {
            started.countDown()
            commands.editResult.complete(CommandResult(true))
        }
        synchronized(store) {
            completer.start()
            assertTrue(started.await(LOCK_WAIT_SECONDS, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(LOCK_WAIT_SECONDS)
            while (completer.state != Thread.State.BLOCKED && System.nanoTime() < deadline) {
                Thread.yield()
            }
            assertEquals(Thread.State.BLOCKED, completer.state)
            commands.removals.single().complete(CommandResult(true))
            assertEquals(listOf("q1"), store.state.value.queue.map { it.id })
        }
        completer.join(TimeUnit.SECONDS.toMillis(LOCK_WAIT_SECONDS))
        assertFalse(completer.isAlive)
        assertEquals(listOf("q1"), store.state.value.queue.map { it.id })
        assertEquals("First edited", store.state.value.queue.single().content)
    }

    @Test
    fun unacknowledgedOrClosedQueueMutationDoesNotOverwriteQueue() {
        commands.queued = listOf(QueuedMessage("q", "Original", "now", 0))
        store.refresh()
        commands.queueReply = CompletableFuture()
        store.editQueued("q", "Changed")
        commands.editResult.complete(CommandResult(false))
        assertEquals("Original", store.state.value.queue.single().content)
        assertTrue(store.state.value.error!!.contains("queue change"))

        commands.queueReply = null
        store.refresh()
        store.retract("q")
        store.close()
        val before = store.state.value
        commands.removals.single().complete(CommandResult(true))
        assertEquals(before, store.state.value)
    }

    @Test
    fun steersByDefaultWhenSupportedRunningAndSteerable() {
        var steerByDefault = true
        val steerStore = ConversationSendStore(
            commands,
            "agent",
            supportsAgentSteer = { true },
            steerByDefault = { steerByDefault }
        )
        steerStore.start()
        commands.details = Agent("agent", "Agent", turnInFlight = true, steerable = true)
        steerStore.refresh()
        assertTrue(steerStore.state.value.canSteer)

        steerStore.send("steer me")
        assertEquals("steer", commands.sent.last().priority)

        steerStore.send("queue explicitly", priority = SendPriority.NORMAL)
        assertNull(commands.sent.last().priority)

        steerByDefault = false
        steerStore.send("queue with setting off")
        assertNull(commands.sent.last().priority)

        steerStore.send("steer explicitly", priority = SendPriority.STEER)
        assertEquals("steer", commands.sent.last().priority)

        commands.onSteerable(false)
        assertFalse(steerStore.state.value.canSteer)
        steerByDefault = true
        steerStore.send("non steerable")
        assertNull(commands.sent.last().priority)

        commands.onSteerable(true)
        assertTrue(steerStore.state.value.canSteer)
        steerStore.observeRunning(false)
        assertFalse(steerStore.state.value.canSteer)
        steerStore.send("idle send")
        assertNull(commands.sent.last().priority)
        steerStore.close()
    }

    @Test
    fun refusedComposerSteerFallsBackOnceToNormalSend() {
        val steerStore = ConversationSendStore(
            commands,
            "agent",
            supportsAgentSteer = { true },
            steerByDefault = { true }
        )
        commands.details = Agent("agent", "Agent", turnInFlight = true, steerable = true)
        steerStore.refresh()
        assertTrue(steerStore.state.value.canSteer)

        steerStore.send("follow up")
        assertEquals(1, commands.sent.size)
        val first = commands.sent[0]
        assertEquals("steer", first.priority)
        first.result.completeExceptionally(steerUnsupportedError())

        assertEquals(2, commands.sent.size)
        val fallback = commands.sent[1]
        assertEquals(first.id, fallback.id)
        assertNull(fallback.priority)
        assertFalse(steerStore.state.value.steerable)
        assertFalse(steerStore.state.value.canSteer)
        fallback.result.complete(SendResult(true, true, messageId = "q1"))
        assertEquals(SendStatus.QUEUED, steerStore.state.value.attempts.single().status)
        steerStore.close()
    }

    @Test
    fun steerQueuedSendsModeSteerAndFallsBackOnceToInterrupt() {
        val steerStore = ConversationSendStore(
            commands,
            "agent",
            supportsAgentSteer = { true },
            steerByDefault = { true }
        )
        commands.details = Agent("agent", "Agent", turnInFlight = true, steerable = true)
        commands.queued = listOf(QueuedMessage("q1", "Queued", "now", 0))
        steerStore.refresh()
        assertTrue(steerStore.state.value.canSteer)

        steerStore.steerQueued("q1")
        assertEquals(1, commands.nowCalls.size)
        assertEquals("q1" to "steer", commands.nowCalls[0])
        commands.now[0].completeExceptionally(steerUnsupportedError())

        assertEquals(2, commands.nowCalls.size)
        assertEquals("q1" to null, commands.nowCalls[1])
        assertFalse(steerStore.state.value.steerable)
        assertFalse(steerStore.state.value.canSteer)
        commands.queued = emptyList()
        commands.now[1].complete(SendResult(true, false, messageId = "m2"))
        assertTrue(steerStore.state.value.queue.isEmpty())
        steerStore.close()
    }

    private fun steerUnsupportedError() = RpcException(
        RpcError(
            RpcErrorCode.INVALID_PARAMS,
            "steer unsupported",
            buildJsonObject { put("code", "steer-unsupported") }
        )
    )

    private companion object {
        const val LOCK_WAIT_SECONDS = 5L
    }

    private fun questionRow() = ConversationMessage(
        "questions",
        "assistant",
        listOf(
            ContentBlock(
                "resource",
                resource = ResourceContents(
                    mimeType = QUESTION_MIME,
                    text = """
                {"attachmentId":"q","header":"Choice","question":"Choose?",
                "options":[{"label":"One"},{"label":"Two"}]}
                    """.trimIndent()
                )
            )
        )
    )
}

private data class SentCommand(
    val id: String,
    val content: String,
    val metadata: JsonObject?,
    val priority: String? = null,
    val result: CompletableFuture<SendResult> = CompletableFuture()
)

private class FakeCommands : ConversationCommands {
    val stops = mutableListOf<CompletableFuture<CommandResult>>()
    val edits = mutableListOf<Pair<String, String>>()
    val editResult = CompletableFuture<CommandResult>()
    val now = mutableListOf<CompletableFuture<SendResult>>()
    val nowCalls = mutableListOf<Pair<String, String?>>()
    val dismissals = mutableListOf<CompletableFuture<CommandResult>>()
    override fun stopReply() = CompletableFuture<CommandResult>().also { stops.add(it) }
    override fun editQueued(id: String, content: String): CompletableFuture<CommandResult> {
        edits.add(id to content)
        return editResult
    }
    override fun sendNow(id: String, mode: String?): CompletableFuture<SendResult> {
        nowCalls.add(id to mode)
        return CompletableFuture<SendResult>().also { now.add(it) }
    }
    override fun dismissQuestions(id: String) =
        CompletableFuture<CommandResult>().also { dismissals.add(it) }
    var images = emptyList<JsonObject>()
    var files = emptyList<JsonObject>()
    override fun sendAttachments(
        id: String,
        content: String,
        metadata: JsonObject?,
        images: List<JsonObject>,
        files: List<JsonObject>,
        priority: String?
    ): CompletableFuture<SendResult> {
        this.images = images
        this.files = files
        return SentCommand(id, content, metadata, priority).also { sent.add(it) }.result
    }
    val sent = mutableListOf<SentCommand>()
    val removals = mutableListOf<CompletableFuture<CommandResult>>()
    var rows = emptyList<ConversationMessage>()
    var queued = emptyList<QueuedMessage>()
    var details = Agent("agent", "Agent")
    var queueReply: CompletableFuture<QueueResult>? = null
    var refresh: () -> Unit = {}
    var onSteerable: (Boolean) -> Unit = {}
    override fun send(id: String, content: String, metadata: JsonObject?) =
        SentCommand(id, content, metadata).also { sent.add(it) }.result
    override fun queue() =
        queueReply ?: CompletableFuture.completedFuture(QueueResult(true, queued))
    override fun agent() = CompletableFuture.completedFuture(details)
    override fun history(aroundId: String?) =
        CompletableFuture.completedFuture(ConversationPage("agent", rows))
    override fun retract(id: String) = CompletableFuture<CommandResult>().also { removals.add(it) }
    override fun watch(onRefresh: () -> Unit, onError: (Throwable) -> Unit): Closeable {
        refresh = onRefresh
        return Closeable {}
    }
    override fun watch(
        onRefresh: () -> Unit,
        onError: (Throwable) -> Unit,
        onSteerable: (Boolean) -> Unit
    ): Closeable {
        refresh = onRefresh
        this.onSteerable = onSteerable
        return Closeable {}
    }
}
