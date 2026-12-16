package dev.intentapp.android.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentButton as Button
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.workspaces.CreationIconAction
import dev.intentapp.android.workspaces.WorkspaceDraft
import kotlinx.serialization.json.Json

val LocalProposalStore = staticCompositionLocalOf<ProposalStore?> { null }
val LocalProposalMessage = staticCompositionLocalOf { "" }
val LocalOpenProposalWorkspace = staticCompositionLocalOf<(String) -> Unit> { {} }

@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod") // Proposal states.
fun ProposalCard(proposal: ActionProposal) {
    val store = LocalProposalStore.current
    val message = LocalProposalMessage.current
    val state = store?.state?.collectAsState()?.value ?: ProposalState()
    var selection by remember(proposal.id, message) { mutableStateOf(proposal.initialSelection) }
    var draft by rememberSaveable(proposal.id, message, stateSaver = proposalDraftSaver) {
        mutableStateOf(proposal.initialDraft())
    }
    var dismiss by remember { mutableStateOf(false) }
    val receipt = store?.key(proposal, message).orEmpty()
    val pending = state.pending[proposal.id] == message
    val attempted = receipt in state.attempts
    LaunchedEffect(store, proposal.id, message) { store?.refresh() }
    Card(Modifier.fillMaxWidth().testTag("proposal-${proposal.id}")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(proposal.title, style = MaterialTheme.typography.titleMedium)
            proposal.summary?.let { Text(it) }
            proposal.warnings.forEach { Text(it) }
            proposal.items.forEach { item ->
                Row(Modifier.fillMaxWidth()) {
                    Checkbox(
                        item.id in selection,
                        { checked ->
                            selection = if (checked) selection + item.id else selection - item.id
                        },
                        enabled =
                        pending &&
                            !state.busy &&
                            !item.disabled &&
                            item.id !in state.completed[receipt].orEmpty()
                    )
                    Column {
                        Text(item.title)
                        if (item.id in state.completed[receipt].orEmpty()) Text("Applied")
                    }
                }
            }
            if (proposal.creation && pending && store != null) {
                ProposalCreationFields(proposal, store, draft, !attempted && !state.busy) {
                    draft = it
                }
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = {
                    store?.refresh()
                }, enabled = !state.busy) { Text("Refresh proposal") }
            }
            when {
                state.resolutions[proposal.id] != null -> Text(
                    if (state.resolutions[proposal.id] ==
                        "applied"
                    ) {
                        "Applied"
                    } else {
                        "Dismissed"
                    }
                )
                pending -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (proposal.creation) {
                        CreationIconAction(
                            R.drawable.intent_close,
                            "Dismiss",
                            !state.busy && !attempted
                        ) {
                            dismiss = true
                        }
                    } else {
                        TextButton(onClick = {
                            dismiss = true
                        }, enabled = !state.busy && !attempted) { Text("Dismiss") }
                    }
                    if (proposal.method != null || proposal.creation) {
                        Button(
                            onClick = { store?.apply(proposal, message, selection, draft) },
                            enabled =
                            !state.busy &&
                                (
                                    if (proposal.creation) {
                                        state.canCreate &&
                                            (
                                                draft.repository != null ||
                                                    proposal.repository.isNotBlank()
                                                )
                                    } else {
                                        selection.isNotEmpty()
                                    }
                                    )
                        ) {
                            when {
                                state.busy && proposal.creation -> CircularProgressIndicator(
                                    Modifier.size(16.dp)
                                )
                                state.busy -> Text("Applying…")
                                attempted -> Text("Retry")
                                proposal.creation -> Text("+ Create")
                                else -> Text("Apply")
                            }
                        }
                    }
                }
                else -> Text("Waiting for confirmation availability…")
            }
            state.created[receipt]?.let { id ->
                val open = LocalOpenProposalWorkspace.current
                TextButton(onClick = { open(id) }) { Text("Open workspace") }
            }
        }
    }
    if (dismiss) {
        AlertDialog(
            onDismissRequest = { dismiss = false },
            title = { Text("Dismiss this proposal?") },
            text = { Text("The agent will be told that you dismissed it.") },
            confirmButton = {
                TextButton(onClick = {
                    dismiss = false
                    store?.dismiss(proposal, message)
                }) { Text("Dismiss proposal") }
            },
            dismissButton = { TextButton(onClick = { dismiss = false }) { Text("Cancel") } }
        )
    }
}

private val proposalDraftSaver = Saver<WorkspaceDraft, String>(
    save = { Json.encodeToString(WorkspaceDraft.serializer(), it) },
    restore = { Json.decodeFromString(WorkspaceDraft.serializer(), it) }
)
