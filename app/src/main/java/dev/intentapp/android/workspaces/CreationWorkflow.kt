package dev.intentapp.android.workspaces

import dev.intent.core.protocol.attachments.AttachmentUploadService
import dev.intentapp.android.agents.AgentSpecialist
import dev.intentapp.android.agents.NewAgentOptionsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class CreationWorkflow(
    private val operations: WorkspaceOperations,
    initial: WorkspaceDraft = WorkspaceDraft(),
    private val persist: (WorkspaceDraft) -> Unit = {},
    private val upload: (
        String
    ) -> AttachmentUploadService = { error("Media upload is unavailable") },
    initialLastSpecialist: String? = null,
    private val persistLastSpecialist: (String) -> Unit = {}
) {
    private val mutableDraft = MutableStateFlow(initial)
    val draft = mutableDraft.asStateFlow()
    private var lastSpecialist: String? = initialLastSpecialist
    val repositories = CreationRepositoryStore(operations)
    val options = NewAgentOptionsStore(operations)
    fun update(value: WorkspaceDraft) {
        persist(value)
        mutableDraft.value = value
    }

    fun selectSpecialist(specialistId: String) {
        lastSpecialist = specialistId
        persistLastSpecialist(specialistId)
        update(draft.value.copy(specialist = specialistId))
    }

    fun resolveSpecialist(specialists: List<AgentSpecialist>): String {
        val current = draft.value.specialist
        val remembered = lastSpecialist
        return when {
            current.isNotBlank() && specialists.any { it.id == current } -> current
            remembered != null && remembered.isBlank() -> ""
            remembered != null && specialists.any { it.id == remembered } -> remembered
            else -> defaultWorkspaceSpecialist(specialists)?.id.orEmpty()
        }
    }
    fun create(): String {
        if (draft.value.submitted == null) {
            val current = draft.value
            val catalog = options.load()
            require(catalog.providers.any { it.id == current.provider && it.selectable }) {
                "Choose a signed-in provider. Refresh agent choices."
            }
            require(
                current.specialist.isBlank() ||
                    catalog.specialists.any { it.id == current.specialist }
            ) {
                "Choose a specialist. Refresh agent choices."
            }
            val models = options.models(current.provider)
            val selected = models.firstOrNull { it.id == current.model }
            require(current.model.isBlank() || selected != null) { "Choose an available model." }
            require(
                current.reasoning.isBlank() || current.reasoning in selected?.effortLevels.orEmpty()
            ) {
                "Choose an available reasoning level."
            }
        }
        val id = CreationSubmission(operations, upload, ::update).submit(draft.value)
        draft.value.media.forEach { java.io.File(it.path).delete() }
        update(WorkspaceDraft())
        return id
    }
}

/** Next or Create, as reported by the visible step to the shared bottom bar. */
internal data class CreationNext(val label: String, val enabled: Boolean, val run: () -> Unit)

internal fun defaultWorkspaceSpecialist(specialists: List<AgentSpecialist>): AgentSpecialist? =
    specialists.firstOrNull { it.id.equals("developer", ignoreCase = true) }
        ?: specialists.firstOrNull { it.name.equals("Developer", ignoreCase = true) }
        ?: specialists.filter { it.role == "orchestrator" }.minByOrNull { it.id }
        ?: specialists.firstOrNull()
