package dev.intentapp.android.notes

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.models.Note
import dev.intent.core.protocol.models.NoteTaskRow
import dev.intentapp.android.attachments.LocalMediaGallery
import dev.intentapp.android.attachments.markdownImages
import dev.intentapp.android.design.IntentButton as Button
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.markdown.LocalMarkdownListItemRenderer
import dev.intentapp.android.markdown.LocalMarkdownNoteLink
import dev.intentapp.android.markdown.MarkdownNode
import dev.intentapp.android.markdown.children
import dev.intentapp.android.markdown.markdownRuns
import dev.intentapp.android.navigation.ChromeAction
import dev.intentapp.android.navigation.CompactAppBar
import org.commonmark.node.ListItem

// Independent note, task, and error states with explicit page actions.
@Suppress("CyclomaticComplexMethod", "LongParameterList", "LongMethod")
@Composable
fun NoteReaderScreen(
    state: NoteReaderState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    onTaskStatus: (NoteTaskRow, String) -> Unit = { _, _ -> },
    onNoteStatus: (String) -> Unit = {},
    actions: List<ChromeAction> = emptyList(),
    onNoteSelected: ((String) -> Unit)? = null,
    onAgentSelected: ((String) -> Unit)? = null,
    onLinkedTaskStatus: (String, String) -> Unit = { _, _ -> }
) {
    val body = state.note?.content
    val document = remember(body, state.tasks) { parseNoteMarkdown(body.orEmpty(), state.tasks) }
    val lines = remember(body) { body.orEmpty().lines() }
    val images = remember(document) { markdownImages(document) }
    val onNote = onNoteSelected ?: LocalMarkdownNoteLink.current
    val enabled = !state.saving && !state.loading && state.error == null
    val notes = state.relatedNotes.filterNot { it.id == state.note?.id } + listOfNotNull(state.note)
    Column(modifier.fillMaxSize().background(IntentScreen.canvas)) {
        CompactAppBar(
            state.note?.title ?: "Note",
            actions = listOf(ChromeAction("Refresh", run = onRetry)) + actions
        )
        LazyColumn(
            contentPadding = IntentScreen.pageInsets,
            verticalArrangement = Arrangement.spacedBy(IntentScreen.itemSpacing)
        ) {
            if (state.loading || state.saving) item { CircularProgressIndicator() }
            state.mutationError?.let { message ->
                item { Text(message, color = MaterialTheme.colorScheme.error) }
            }
            state.note?.let { note ->
                if (note.tags.isNotEmpty()) {
                    item {
                        Text(
                            note.tags.joinToString(" · ") { "#$it" },
                            style = MaterialTheme.typography.labelMedium,
                            color = IntentScreen.secondaryText
                        )
                    }
                }
                if (note.metadata?.task != null) {
                    item {
                        NoteTaskMetadata(
                            note,
                            notes,
                            enabled,
                            onNoteStatus,
                            onNote,
                            onAgentSelected
                        )
                    }
                }
            }
            state.relatedNotesError?.let { message -> item { Text(message) } }
            state.error?.let { message ->
                item {
                    Column {
                        Text(message, color = MaterialTheme.colorScheme.error)
                        Button(onClick = onRetry) { Text("Retry") }
                    }
                }
            }
            if (state.deleted) item { Text("This note was deleted.") }
            if (state.note != null && body == null) {
                item { Text("The note body is not available.") }
            }
            state.note?.takeIf { it.contentTruncated }?.let { note ->
                item {
                    Column {
                        Text(noteTruncationMessage(note))
                        TextButton(onClick = onRetry) { Text("Retry loading note") }
                    }
                }
            }
            if (body == "") item { Text("This note is empty.") }
            items(document.children()) { node ->
                CompositionLocalProvider(
                    LocalMediaGallery provides images,
                    LocalMarkdownNoteLink provides onNote,
                    LocalMarkdownListItemRenderer provides { item ->
                        val task = noteTaskForItem(item, lines, state.tasks)
                        if (task == null) {
                            false
                        } else {
                            InlineNoteTask(
                                item,
                                task,
                                notes,
                                enabled,
                                onNote,
                                { onTaskStatus(task, it) },
                                onLinkedTaskStatus
                            )
                            true
                        }
                    }
                ) {
                    MarkdownNode(node)
                }
            }
        }
    }
}

@Suppress("LongParameterList") // Plain rows and linked cards use different protocol mutations.
@Composable
private fun InlineNoteTask(
    item: ListItem,
    task: NoteTaskRow,
    notes: List<Note>,
    enabled: Boolean,
    onNote: ((String) -> Unit)?,
    onStatus: (String) -> Unit,
    onLinkedStatus: (String, String) -> Unit
) {
    val linkedId = linkedTaskId(task)
    if (linkedId == null) {
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Checkbox(
                    checked = task.status == "done",
                    onCheckedChange = { onStatus(if (it) "done" else "todo") },
                    enabled = enabled
                )
                Column(Modifier.weight(1f)) {
                    noteTaskBody(item).forEach { MarkdownNode(it) }
                    TaskStatusMenu(task.status, checkboxStatuses, enabled, onStatus)
                }
            }
        }
    } else {
        val linked = notes.firstOrNull { it.id == linkedId && !it.isArchived }
        Surface(
            color = IntentScreen.surface,
            shape = RoundedCornerShape(LinkedTaskCardRadius),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val title = linked?.title ?: noteTaskBody(item).firstOrNull()?.let {
                    markdownRuns(it).joinToString("") { run -> run.text }
                } ?: task.text
                if (onNote != null) {
                    TextButton(onClick = { onNote(linkedId) }) { Text(title) }
                } else {
                    Text(title, style = MaterialTheme.typography.titleSmall)
                }
                TaskStatusMenu(
                    linked?.metadata?.task?.status ?: "Details unavailable",
                    taskNoteStatuses,
                    enabled && linked?.metadata?.task != null,
                    { onLinkedStatus(linkedId, it) }
                )
                linkedNoteTaskBody(item, linkedId).forEach { MarkdownNode(it) }
            }
        }
    }
}

private val LinkedTaskCardRadius = 16.dp

@Suppress("UnusedPrivateMember", "MagicNumber") // Invoked by Android Studio; fixture line numbers.
@Preview(showBackground = true)
@Composable
private fun NoteReaderPreview() {
    MaterialTheme {
        NoteReaderScreen(
            NoteReaderState(
                note = Note(
                    id = "spec",
                    title = "Project plan",
                    content = "Project plan\n\n- [x] Load the note\n- [/] Check the result"
                ),
                tasks = listOf(
                    NoteTaskRow(3, "Load the note", "done"),
                    NoteTaskRow(4, "Check the result", "in-progress")
                ),
                loading = false
            ),
            onRetry = {}
        )
    }
}
