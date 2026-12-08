package dev.intentapp.android.workspaces

import dev.intent.core.protocol.attachments.AttachmentUploadService
import dev.intentapp.android.agents.AgentSpecialist
import dev.intentapp.android.agents.NewAgentOptions
import dev.intentapp.android.agents.NewAgentOptionsStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Suppress("LongParameterList") // Transport, draft, upload and per-connection agent memory.
class CreationWorkflow(
    private val operations: WorkspaceOperations,
    initial: WorkspaceDraft = WorkspaceDraft(),
    private val persist: (WorkspaceDraft) -> Unit = {},
    private val upload: (
        String
    ) -> AttachmentUploadService = { error("Media upload is unavailable") },
    initialLastSpecialist: String? = null,
    private val persistLastSpecialist: (String) -> Unit = {},
    private val lastAgent: CreationAgentMemory = CreationAgentMemory()
) {
    private val mutableDraft = MutableStateFlow(initial.retryable())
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

    /** Like iOS WorkspaceAgentSelection: remember each explicit provider, model and reasoning choice. */
    fun selectAgent(provider: String, model: String = "", reasoning: String = "") {
        lastAgent.remember(CreationAgentChoice(provider, model, reasoning))
        update(draft.value.copy(provider = provider, model = model, reasoning = reasoning))
    }

    /** Keep an in-progress provider, else the remembered one, else the host default. */
    fun resolveAgent(options: NewAgentOptions): WorkspaceDraft {
        val current = draft.value
        fun usable(id: String) = options.providers.any { it.id == id && it.selectable }
        val remembered = lastAgent.choice?.takeIf { usable(it.provider) }
        return when {
            usable(current.provider) -> current
            remembered != null -> current.copy(
                provider = remembered.provider,
                model = remembered.model,
                reasoning = remembered.reasoning
            )
            else -> current.copy(
                provider = options.defaultProvider?.id.orEmpty(),
                model = "",
                reasoning = ""
            )
        }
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

@Serializable
data class CreationAgentChoice(
    val provider: String,
    val model: String = "",
    val reasoning: String = ""
)

/** The last explicit provider, model and reasoning choice for one connection. */
class CreationAgentMemory(
    initial: CreationAgentChoice? = null,
    private val persist: (CreationAgentChoice) -> Unit = {}
) {
    var choice: CreationAgentChoice? = initial
        private set

    fun remember(value: CreationAgentChoice) {
        choice = value
        persist(value)
    }
}

/** Next or Create, as reported by the visible step to the shared bottom bar. */
internal data class CreationNext(val label: String, val enabled: Boolean, val run: () -> Unit)

internal fun defaultWorkspaceSpecialist(specialists: List<AgentSpecialist>): AgentSpecialist? =
    specialists.firstOrNull { it.id.equals("developer", ignoreCase = true) }
        ?: specialists.firstOrNull { it.name.equals("Developer", ignoreCase = true) }
        ?: specialists.filter { it.role == "orchestrator" }.minByOrNull { it.id }
        ?: specialists.firstOrNull()
