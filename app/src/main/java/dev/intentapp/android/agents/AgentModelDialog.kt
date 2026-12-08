package dev.intentapp.android.agents

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.models.Agent
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.workspaces.CreationBottomBar
import dev.intentapp.android.workspaces.CreationMenuChoice
import dev.intentapp.android.workspaces.CreationNext
import dev.intentapp.android.workspaces.CreationOptionField
import dev.intentapp.android.workspaces.WorkspaceOperations
import kotlinx.coroutines.launch

/** iOS ModelPickerView: AgentModelFields select menus over Close and Save controls. */
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "CyclomaticComplexMethod") // Declarative loading and selection states.
@Composable
fun AgentModelDialog(
    agent: Agent,
    operations: WorkspaceOperations,
    controls: AgentControls,
    onChanged: (Agent) -> Unit,
    onDismiss: () -> Unit
) {
    val selection =
        remember(agent.id) { AgentModelSelection(agent, operations, controls, onChanged) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(selection) { selection.load() }
    LaunchedEffect(selection.provider) { selection.loadModels() }
    val enabled = !selection.busy
    val modelsEnabled = enabled && !selection.loadingModels && !selection.loading
    ModalBottomSheet(
        onDismissRequest = { if (!selection.busy) onDismiss() },
        sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { !selection.busy }
        ),
        containerColor = IntentScreen.canvas,
        contentColor = IntentScreen.text
    ) {
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = IntentSpacing.page),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                "Model settings",
                Modifier.padding(bottom = 16.dp),
                style = MaterialTheme.typography.titleLarge
            )
            if (selection.loading && selection.providers.isEmpty()) {
                Text("Loading providers…", color = IntentScreen.secondaryText)
            }
            if (selection.providers.isNotEmpty()) {
                CreationOptionField(
                    "Provider",
                    selection.providers.map { CreationMenuChoice(it.id, it.label, it.selectable) },
                    selection.provider,
                    enabled && !selection.loading,
                    selection::selectProvider
                )
            }
            selection.error?.let { Text(it, color = IntentScreen.error) }
            if (selection.error != null) {
                TextButton(enabled = enabled && !selection.loading, onClick = {
                    scope.launch { selection.load() }
                }) { Text("Retry providers") }
            }
            if (selection.provider.isNotBlank()) {
                val models = selection.models.map { CreationMenuChoice(it.id, it.name) }
                val current = selection.model.takeIf { id ->
                    id != "default" && models.none { it.id == id }
                }?.let { listOf(CreationMenuChoice(it, it)) }.orEmpty()
                CreationOptionField(
                    "Model",
                    listOf(CreationMenuChoice("default", "Provider default")) + models + current,
                    selection.model,
                    modelsEnabled,
                    selection::selectModel
                )
                if (selection.loadingModels) {
                    Text("Loading models…", color = IntentScreen.secondaryText)
                }
                selection.modelError?.let { Text(it, color = IntentScreen.error) }
                if (selection.modelError != null) {
                    TextButton(enabled = modelsEnabled, onClick = {
                        scope.launch { selection.loadModels() }
                    }) { Text("Retry models") }
                }
                CreationOptionField(
                    "Reasoning",
                    listOf(CreationMenuChoice("", "Auto")) +
                        selection.efforts.map { CreationMenuChoice(it, it) },
                    selection.reasoning.orEmpty(),
                    modelsEnabled && (selection.efforts.isNotEmpty() || selection.reasoning != null)
                ) { selection.reasoning = it.takeIf(String::isNotBlank) }
                if (selection.efforts.isEmpty()) {
                    Text(
                        "Choose a model with reasoning options to override Auto.",
                        style = MaterialTheme.typography.bodySmall,
                        color = IntentScreen.secondaryText
                    )
                }
            }
        }
        CreationBottomBar(
            back = CreationNext("Cancel", enabled, onDismiss),
            backIsClose = true,
            next = CreationNext(
                if (selection.busy) "Saving…" else "Save",
                selection.canSave
            ) { scope.launch { if (selection.save()) onDismiss() } }
        )
    }
}
