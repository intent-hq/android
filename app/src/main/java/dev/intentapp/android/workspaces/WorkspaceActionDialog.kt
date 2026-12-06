package dev.intentapp.android.workspaces

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.design.IntentTextField as OutlinedTextField

@Composable
internal fun WorkspaceActionDialog(state: WorkspaceActionState, store: WorkspaceActionStore) {
    val workspace = state.workspace ?: return
    val action = state.action ?: return
    var draft by rememberSaveable(workspace.id, action) { mutableStateOf(workspace.title) }
    AlertDialog(
        onDismissRequest = store::cancel,
        title = { Text("${action.label} workspace") },
        text = {
            Column {
                if (action == WorkspaceAction.Rename) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        label = { Text("Workspace name") },
                        singleLine = true,
                        enabled = !state.busy
                    )
                } else {
                    val displayTitle = workspaceDisplayTitle(workspace.title)
                    Text(
                        if (action == WorkspaceAction.Archive) {
                            "Archive \"$displayTitle\"? Active work will stop. You can unarchive it later."
                        } else {
                            "Delete \"$displayTitle\"? This cannot be undone."
                        }
                    )
                }
                state.error?.let { Text(it, color = IntentScreen.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !state.busy, onClick = { store.submit(draft) }) {
                Text(
                    if (action ==
                        WorkspaceAction.Rename
                    ) {
                        "Save"
                    } else {
                        action.label
                    },
                    color = if (action ==
                        WorkspaceAction.Delete
                    ) {
                        IntentScreen.error
                    } else {
                        IntentScreen.text
                    }
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !state.busy, onClick = store::cancel) { Text("Cancel") }
        }
    )
}
