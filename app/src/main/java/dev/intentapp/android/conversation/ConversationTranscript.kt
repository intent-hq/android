package dev.intentapp.android.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.pullToRefresh
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.models.CondensedItem
import dev.intentapp.android.attachments.LocalMediaGallery
import kotlinx.coroutines.launch

/** One list row: a grouped item when the daemon condenses history, else plain messages. */
private class TranscriptEntry(
    val id: String,
    val row: TranscriptRow? = null,
    val item: CondensedItem? = null
)

/** Reverse layout anchors the latest row at the bottom, including rows taller than the viewport. */
@OptIn(ExperimentalMaterial3Api::class)
// Shared viewport and content state.
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun ConversationTranscript(
    state: ConversationState,
    onLoadOlder: () -> Unit,
    onHydrate: (String, String) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    onSuggestedPrompt: (String) -> Boolean = { false },
    suggestionsEnabled: Boolean = true,
    condensedActions: CondensedActions = CondensedActions()
) {
    val list = rememberLazyListState()
    val grouping = remember { TranscriptRowGrouping() }
    val messages = remember(state.messages) { visibleTranscriptMessages(state.messages) }
    val items = state.condensed?.items
    val rows = remember(messages, items) {
        state.condensed?.visibleItems?.map { TranscriptEntry(it.rowKey(), item = it) }
            ?.distinctBy { it.id }
            ?: grouping.rows(messages).map { TranscriptEntry(it.id, it) }
    }
    val newest = if (items == null) messages.lastOrNull() else rows.lastOrNull()?.item
    val latestId = if (items == null) {
        messages.lastOrNull()?.id
    } else {
        rows.lastOrNull()?.item?.allMessages()?.lastOrNull()?.id
    }
    val currentRows by rememberUpdatedState(rows)
    var policy by remember { mutableStateOf(TranscriptScrollPolicy()) }
    val currentState by rememberUpdatedState(state)
    val loadOlder by rememberUpdatedState(onLoadOlder)
    val scope = rememberCoroutineScope()
    val gestures = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0) {
                    policy = policy.pause()
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(list) {
        snapshotFlow {
            val value = currentState
            TranscriptViewport(
                atBottom = !list.canScrollBackward,
                atTop = list.layoutInfo.visibleItemsInfo.any {
                    it.key == currentRows.firstOrNull()?.id
                },
                scrolling = list.isScrollInProgress,
                nextToken = value.nextToken,
                loading = value.isLoading || value.loadingOlder
            )
        }.collect { viewport ->
            policy = policy.observe(viewport)
            if (policy.shouldLoad(viewport)) {
                policy = policy.copy(requestedToken = viewport.nextToken)
                loadOlder()
            }
        }
    }
    var previousIds by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(rows, state.isStreaming) {
        val ids = rows.map { it.id }.toSet()
        if (isDisjointReplacement(previousIds, ids)) {
            policy = policy.resume()
        }
        previousIds = ids
        policy = policy.contentChanged(newest)
        if (policy.following && rows.isNotEmpty()) list.scrollToItem(0)
    }
    val refresh = rememberPullToRefreshState()
    // Downward overscroll at a page boundary means read older, never discard loaded history.
    val canRefresh = state.nextToken == null && !state.loadingOlder
    Box(
        modifier = modifier.nestedScroll(gestures).pullToRefresh(
            isRefreshing = state.isLoading,
            state = refresh,
            enabled = canRefresh,
            onRefresh = onRefresh
        )
    ) {
        val images = remember(state.messages, state.condensed) {
            transcriptImages(state.loadedMessages())
        }
        CompositionLocalProvider(LocalMediaGallery provides images) {
            LazyColumn(
                state = list,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize().testTag("transcript"),
                verticalArrangement = Arrangement.spacedBy(TRANSCRIPT_ROW_SPACING, Alignment.Bottom)
            ) {
                if (state.isStreaming) {
                    item(key = "live-thinking-footer") { ConversationThinkingFooter() }
                }
                items(rows.asReversed(), key = { it.id }) { entry ->
                    val message: @Composable (TranscriptRow) -> Unit = { row ->
                        TranscriptMessage(
                            row,
                            state.hydrating,
                            onHydrate,
                            onSuggestedPrompt,
                            suggestionsEnabled,
                            row.showsSuggestions(latestId, state.isStreaming)
                        )
                    }
                    val condensed = state.condensed
                    if (entry.item != null && condensed != null) {
                        CondensedRow(entry.item, condensed, condensedActions, message)
                    } else {
                        entry.row?.let { message(it) }
                    }
                }
            }
        }
        if (canRefresh) {
            PullToRefreshDefaults.Indicator(
                state = refresh,
                isRefreshing = state.isLoading,
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
        if (state.loadingOlder) {
            CircularProgressIndicator(Modifier.align(Alignment.TopCenter).size(24.dp))
        }
        if (state.showsEmptyTranscript()) {
            EmptyConversation(Modifier.align(Alignment.Center))
        }
        state.error?.let {
            Text(it, Modifier.align(Alignment.TopCenter), color = MaterialTheme.colorScheme.error)
        }
        if (!policy.following && policy.hasNewMessages) {
            Box(Modifier.align(Alignment.BottomCenter).padding(8.dp)) {
                FilledTonalButton(onClick = {
                    scope.launch {
                        list.scrollToItem(0)
                        policy = policy.resume()
                    }
                }) { Text("New messages ↓") }
            }
        }
    }
}

@Composable
private fun EmptyConversation(modifier: Modifier = Modifier) {
    val agent = dev.intentapp.android.agents.LocalConversationAgent.current
    Column(
        modifier.padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val name = agent?.name?.takeIf { it.isNotBlank() }
        if (name != null) {
            Text(name, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            agent.model?.takeIf { it.isNotBlank() }?.let {
                Text(
                    "Using $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            Text("No messages yet", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun isDisjointReplacement(previous: Set<String>, current: Set<String>) =
    previous.isNotEmpty() && current.isNotEmpty() && previous.none { it in current }

private fun ConversationState.showsEmptyTranscript(): Boolean = !isLoading &&
    !isStreaming &&
    (condensed?.visibleItems?.isEmpty() ?: messages.isEmpty())

private fun TranscriptRow.showsSuggestions(latestId: String?, streaming: Boolean): Boolean =
    !streaming && messages.last().id == latestId
