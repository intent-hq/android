@file:Suppress("TooManyFunctions") // One composable for each kind of grouped row.

package dev.intentapp.android.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.models.CondensedItem
import dev.intent.core.protocol.models.CondensedRange
import dev.intent.core.protocol.models.CondensedUpdateHeader
import dev.intent.core.protocol.models.ConversationMessage
import dev.intentapp.android.R
import dev.intentapp.android.design.DisclosureChevron
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing

/** Turn length from the group summary, for replies whose message does not carry its own. */
internal val LocalTurnDurationMs = compositionLocalOf<Long?> { null }

/** iOS CondensedTimelineRowView. [message] draws one transcript row. */
@Composable
internal fun CondensedRow(
    item: CondensedItem,
    state: CondensedState,
    actions: CondensedActions,
    message: @Composable (TranscriptRow) -> Unit
) {
    when (item.kind) {
        CondensedItem.REPLY -> ReplyRow(item, state, actions, message)
        CondensedItem.UPDATES -> UpdatesRow(item, state, actions, message)
        CondensedItem.NOTICE -> NoticeRow(item, message)
        else -> Messages(item.allMessages(), message)
    }
}

@Composable
private fun Messages(
    messages: List<ConversationMessage>,
    message: @Composable (TranscriptRow) -> Unit
) {
    val rows = remember(messages) { transcriptRows(messages) }
    rows.forEach { key(it.id) { message(it) } }
}

@Composable
private fun ReplyRow(
    item: CondensedItem,
    state: CondensedState,
    actions: CondensedActions,
    message: @Composable (TranscriptRow) -> Unit
) {
    val collapse = LocalCollapseIntermediateOutput.current
    val fold = remember(item, collapse) { if (collapse) item.replyFold() else null }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val showAll = fold == null || expanded
    Column(verticalArrangement = Arrangement.spacedBy(MESSAGE_BLOCK_SPACING)) {
        item.surfacedTrigger?.let { TriggerLabel(it) }
        fold?.let { CompactDisclosure(it.label, expanded) { expanded = !expanded } }
        if (showAll) {
            val inline = remember(item) { item.messages.map { it.id }.toSet() }
            item.omittedMessages?.let {
                OmittedRange(it, "earlier message", inline, state, actions, message)
            }
            item.omittedActivity?.let {
                OmittedRange(it, "earlier activity step", inline, state, actions, message)
            }
        }
        CompositionLocalProvider(
            LocalCollapseIntermediateOutput provides (collapse && fold == null),
            LocalTurnDurationMs provides
                item.workSummary?.durationMs.takeIf { item.messages.size == 1 }
        ) {
            Messages(
                if (showAll) {
                    item.messages
                } else {
                    item.messages.filterNot { it.id in fold.hiddenIds }
                },
                message
            )
        }
    }
}

@Composable
private fun TriggerLabel(trigger: CondensedUpdateHeader) {
    Row(horizontalArrangement = Arrangement.spacedBy(IntentSpacing.small)) {
        Text(
            trigger.sender.label,
            style = MaterialTheme.typography.labelSmall,
            color = IntentScreen.secondaryText,
            maxLines = 1
        )
        trigger.preview?.takeIf { it.isNotBlank() }?.let { Preview(it) }
    }
}

@Composable
private fun Preview(text: String) = Text(
    text,
    style = MaterialTheme.typography.bodySmall,
    color = IntentScreen.secondaryText,
    maxLines = 1,
    overflow = TextOverflow.Ellipsis
)

@Suppress("LongParameterList") // One range, its row state and the shared message slot.
@Composable
private fun OmittedRange(
    range: CondensedRange,
    noun: String,
    inline: Set<String>,
    state: CondensedState,
    actions: CondensedActions,
    message: @Composable (TranscriptRow) -> Unit
) {
    val target = CondensedTarget(range.startSeq, range.endSeq)
    val expanded = target in state.expanded
    DisclosureRow(expanded, { actions.toggle(target) }) {
        FileListIcon(IntentScreen.secondaryText)
        Text(
            countLabel(range.messageCount, noun),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = IntentScreen.secondaryText
        )
    }
    if (expanded) RangeMessages(target, state, actions, message, inline)
}

@Composable
private fun NoticeRow(item: CondensedItem, message: @Composable (TranscriptRow) -> Unit) {
    val notice = item.message ?: return
    if (item.noticeKind != "turn-failure") {
        message(TranscriptRow(listOf(notice)))
        return
    }
    val reason = item.failureRun?.latestReason ?: notice.failureDetails() ?: notice.error
        ?: notice.contentBlocks.mapNotNull { it.text }.joinToString("\n")
    Column(verticalArrangement = Arrangement.spacedBy(IntentSpacing.small)) {
        TurnFailureCard(notice.id, reason)
        val failures = item.failureRun?.recordedFailureCount ?: 0
        if (failures > 1) {
            Text(
                "$failures consecutive failures",
                style = MaterialTheme.typography.labelSmall,
                color = IntentScreen.secondaryText
            )
        }
    }
}

@Composable
private fun UpdatesRow(
    item: CondensedItem,
    state: CondensedState,
    actions: CondensedActions,
    message: @Composable (TranscriptRow) -> Unit
) {
    val target = item.target()
    val expanded = target in state.expanded
    Column(verticalArrangement = Arrangement.spacedBy(MESSAGE_BLOCK_SPACING)) {
        if (item.visibleUpdateCount > 0) {
            UpdatesLabel(item, expanded) { actions.toggle(target) }
        }
        item.liveSection?.let { live ->
            Column(
                Modifier.padding(start = CONTENT_INDENT),
                verticalArrangement = Arrangement.spacedBy(MESSAGE_BLOCK_SPACING)
            ) {
                Text(
                    live.sender.label,
                    style = MaterialTheme.typography.labelSmall,
                    color = IntentScreen.secondaryText
                )
                Messages(listOf(live.message), message)
            }
        }
        if (expanded && item.visibleUpdateCount > 0) {
            val section = state.headers[target] ?: CondensedSection(loading = true)
            Column(Modifier.padding(start = CONTENT_INDENT)) {
                // Each further page is older, so its control sits above the loaded ones.
                SectionFooter(section, "Show more updates", "Could not load updates.") {
                    actions.load(target)
                }
                section.rows.forEach { header ->
                    key(header.id) { UpdateSection(header, state, actions, message) }
                }
            }
        }
    }
}

@Composable
private fun UpdatesLabel(item: CondensedItem, expanded: Boolean, onClick: () -> Unit) {
    val color = if (expanded) IntentScreen.text else IntentScreen.secondaryText
    DisclosureRow(expanded, onClick, Modifier.testTag("condensed-updates")) {
        FileListIcon(color)
        Text(
            item.updatesTitle(),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (item.failureCount > 0) {
            Text(
                "${item.failureCount} failed",
                style = MaterialTheme.typography.labelSmall,
                color = IntentScreen.error
            )
        }
    }
}

internal fun CondensedItem.updatesTitle(): String {
    val count = countLabel(visibleUpdateCount, "update")
    val named = recentSenders.take(MAX_NAMED_SENDERS)
    if (named.isEmpty()) return count
    val others = recentSenders.size - named.size + otherSenderCount
    return "$count · ${named.joinToString { it.label }}${if (others > 0) " +$others" else ""}"
}

@Composable
private fun UpdateSection(
    header: CondensedUpdateHeader,
    state: CondensedState,
    actions: CondensedActions,
    message: @Composable (TranscriptRow) -> Unit
) {
    val target = header.target()
    val expanded = target in state.expanded
    DisclosureRow(expanded, { actions.toggle(target) }, Modifier.testTag("condensed-section")) {
        Column(Modifier.weight(1f)) {
            Text(
                header.sender.label,
                style = MaterialTheme.typography.labelMedium,
                color = if (header.hasFailure) IntentScreen.error else IntentScreen.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            header.preview?.takeIf { it.isNotBlank() }?.let { Preview(it) }
        }
    }
    if (expanded) RangeMessages(target, state, actions, message)
}

@Composable
private fun RangeMessages(
    target: CondensedTarget,
    state: CondensedState,
    actions: CondensedActions,
    message: @Composable (TranscriptRow) -> Unit,
    inline: Set<String> = emptySet()
) {
    val section = state.messages[target] ?: CondensedSection(loading = true)
    Column(
        Modifier.padding(start = CONTENT_INDENT, bottom = MESSAGE_BLOCK_SPACING),
        verticalArrangement = Arrangement.spacedBy(MESSAGE_BLOCK_SPACING)
    ) {
        // A range spans the messages its reply already shows.
        Messages(section.rows.filterNot { it.id in inline }, message)
        SectionFooter(section, "Load more messages", "Could not load messages.") {
            actions.load(target)
        }
    }
}

@Composable
private fun SectionFooter(
    section: CondensedSection<*>,
    more: String,
    failure: String,
    onLoad: () -> Unit
) {
    when {
        section.loading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        section.failed -> FooterAction("$failure Tap to retry.", IntentScreen.error, onLoad)
        section.nextToken != null -> FooterAction(more, IntentScreen.secondaryText, onLoad)
    }
}

@Composable
private fun FooterAction(label: String, color: Color, onClick: () -> Unit) = Text(
    label,
    Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = ROW_HEIGHT)
        .wrapContentHeight(),
    style = MaterialTheme.typography.labelMedium,
    color = color
)

@Composable
private fun DisclosureRow(
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    Row(
        modifier.fillMaxWidth().clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                stateDescription = if (expanded) "Expanded" else "Collapsed"
            }
            .heightIn(min = ROW_HEIGHT),
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.small),
        verticalAlignment = Alignment.CenterVertically
    ) {
        content()
        DisclosureChevron(expanded, size = 12.dp)
    }
}

@Composable
private fun FileListIcon(tint: Color) =
    Icon(painterResource(R.drawable.ic_file_list), null, Modifier.size(16.dp), tint = tint)

private fun countLabel(count: Int, noun: String) = "$count $noun${if (count == 1) "" else "s"}"

private const val MAX_NAMED_SENDERS = 2
private val ROW_HEIGHT = 48.dp
private val CONTENT_INDENT = 12.dp
