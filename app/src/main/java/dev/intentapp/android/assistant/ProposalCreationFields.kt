package dev.intentapp.android.assistant

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import dev.intentapp.android.agents.creationDefaultLabel
import dev.intentapp.android.agents.defaultModel
import dev.intentapp.android.design.IntentTextButton
import dev.intentapp.android.workspaces.CreationMenuChoice
import dev.intentapp.android.workspaces.CreationOptionField
import dev.intentapp.android.workspaces.CreationPromptCard
import dev.intentapp.android.workspaces.CreationSectionLabel
import dev.intentapp.android.workspaces.CreationSourceCard
import dev.intentapp.android.workspaces.WorkspaceDraft
import dev.intentapp.android.workspaces.providerDisplayName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ProposalCreationFields(
    proposal: ActionProposal,
    store: ProposalStore,
    draft: WorkspaceDraft,
    enabled: Boolean,
    onEdit: (WorkspaceDraft) -> Unit
) {
    var sourceOpen by remember { mutableStateOf(false) }
    OutlinedTextField(
        draft.title,
        { onEdit(draft.copy(title = it)) },
        Modifier.fillMaxWidth(),
        label = { Text("Workspace title") },
        singleLine = true,
        enabled = enabled
    )
    CreationPromptCard(draft.prompt, { onEdit(draft.copy(prompt = it)) }, enabled) {}
    CreationSourceCard(
        draft.repository?.fullName ?: proposal.repository.ifBlank { "Choose repository" },
        draft.baseRef.ifBlank { draft.repository?.defaultBranch.orEmpty() },
        newRepository = false,
        enabled = enabled
    ) { sourceOpen = true }
    if (sourceOpen && enabled) {
        ProposalSourceDialog(proposal, store, draft, onEdit) { sourceOpen = false }
    }
    ProposalAgentFields(store, draft, enabled, onEdit)
}

@Composable
@Suppress("LongMethod")
private fun ProposalSourceDialog(
    proposal: ActionProposal,
    store: ProposalStore,
    draft: WorkspaceDraft,
    onEdit: (WorkspaceDraft) -> Unit,
    onDismiss: () -> Unit
) {
    val original = proposal.githubRepository
    val selected = draft.repository ?: original
    val repositories = proposalOptions(store) { store.sources.repositories("") }
    val branches = proposalOptions(store, selected) {
        selected?.let { store.sources.loadBranches(it, "").branches }.orEmpty()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Workspace source") },
        text = {
            Column {
                val choices =
                    listOfNotNull(original, selected) +
                        repositories?.getOrNull().orEmpty().mapNotNull { it.github }
                CreationOptionField(
                    "Repository",
                    listOf(
                        CreationMenuChoice(
                            "",
                            proposal.repository.ifBlank {
                                "Choose repository"
                            }
                        )
                    ) +
                        choices.filter { it.fullName != original?.fullName }
                            .distinctBy {
                                it.fullName
                            }.map { CreationMenuChoice(it.fullName, it.fullName) },
                    draft.repository?.fullName.orEmpty(),
                    true
                ) { id ->
                    if (id != draft.repository?.fullName.orEmpty()) {
                        val repo = choices.firstOrNull { it.fullName == id }
                        onEdit(
                            draft.copy(
                                repository = repo,
                                baseRef = if (repo == null) proposal.initialDraft().baseRef else ""
                            )
                        )
                    }
                }
                CreationOptionField(
                    "Branch",
                    listOf(CreationMenuChoice("", "Default branch")) +
                        (listOf(draft.baseRef) + branches?.getOrNull().orEmpty())
                            .filter(String::isNotBlank).distinct().map {
                                CreationMenuChoice(it, it)
                            },
                    draft.baseRef,
                    selected != null
                ) { onEdit(draft.copy(baseRef = it)) }
                if (selected == null && proposal.repository.isNotBlank()) {
                    OutlinedTextField(
                        draft.baseRef,
                        { onEdit(draft.copy(baseRef = it)) },
                        label = { Text("Branch") },
                        singleLine = true
                    )
                }
                if (repositories?.isFailure == true || branches?.isFailure == true) {
                    Text("Some source choices could not load. Reopen to retry.")
                }
            }
        },
        confirmButton = { IntentTextButton(onClick = onDismiss) { Text("Done") } }
    )
}

@Composable
@Suppress("LongMethod")
private fun ProposalAgentFields(
    store: ProposalStore,
    draft: WorkspaceDraft,
    enabled: Boolean,
    onEdit: (WorkspaceDraft) -> Unit
) {
    val optionsResult = proposalOptions(store) { store.agentOptions.load() }
    val options = optionsResult?.getOrNull()
    val modelsResult = proposalOptions(store, draft.provider) {
        if (draft.provider.isBlank()) emptyList() else store.agentOptions.models(draft.provider)
    }
    val models = modelsResult?.getOrNull().orEmpty()
    val specialist = options?.specialists?.firstOrNull { it.id == draft.specialist }
    val efforts = models.firstOrNull { it.id == draft.model }?.effortLevels.orEmpty()
    CreationSectionLabel("Agent")
    CreationOptionField(
        "Specialist",
        proposalChoices(
            "None",
            draft.specialist,
            options?.specialists.orEmpty().map { CreationMenuChoice(it.id, it.name) }
        ),
        draft.specialist,
        enabled && options != null
    ) { onEdit(draft.copy(specialist = it)) }
    CreationOptionField(
        "Provider",
        proposalChoices(
            "Default provider",
            draft.provider,
            options?.providers.orEmpty().map { CreationMenuChoice(it.id, it.label, it.selectable) },
            providerDisplayName(draft.provider)
        ),
        draft.provider,
        enabled && options != null
    ) {
        if (it != draft.provider) onEdit(draft.copy(provider = it, model = "", reasoning = ""))
    }
    CreationOptionField(
        "Model",
        proposalChoices(
            models.defaultModel(draft.provider, specialist).creationDefaultLabel(),
            draft.model,
            models.map { CreationMenuChoice(it.id, it.name) }
        ),
        draft.model,
        enabled && draft.provider.isNotBlank() && modelsResult?.isSuccess == true
    ) { id ->
        val levels = models.firstOrNull { it.id == id }?.effortLevels.orEmpty()
        onEdit(
            draft.copy(
                model = id,
                reasoning = draft.reasoning.takeIf {
                    it in levels
                }.orEmpty()
            )
        )
    }
    CreationOptionField(
        "Reasoning",
        proposalChoices("Auto", draft.reasoning, efforts.map { CreationMenuChoice(it, it) }),
        draft.reasoning,
        enabled && draft.model.isNotBlank() && modelsResult?.isSuccess == true
    ) { onEdit(draft.copy(reasoning = it)) }
    if (optionsResult?.isFailure == true || modelsResult?.isFailure == true) {
        Text("Some agent choices could not load.")
    }
}

private fun proposalChoices(
    defaultLabel: String,
    selected: String,
    choices: List<CreationMenuChoice>,
    selectedLabel: String = selected
): List<CreationMenuChoice> = (
    listOf(CreationMenuChoice("", defaultLabel)) + choices +
        CreationMenuChoice(selected, selectedLabel)
    ).distinctBy { it.id }

@Composable
@Suppress("TooGenericExceptionCaught") // Surface host failures without swallowing cancellation.
private fun <T> proposalOptions(
    store: ProposalStore,
    key: Any? = null,
    load: suspend () -> T
): Result<T>? = key(store, key) {
    val result by produceState<Result<T>?>(null) {
        value = try {
            Result.success(withContext(Dispatchers.IO) { load() })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }
    result
}
