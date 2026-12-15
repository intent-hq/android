package dev.intentapp.android.agents

import dev.intentapp.android.workspaces.CreationChoice
import dev.intentapp.android.workspaces.CreationOptionsStore
import dev.intentapp.android.workspaces.WorkspaceOperations
import dev.intentapp.android.workspaces.obj
import dev.intentapp.android.workspaces.rows
import dev.intentapp.android.workspaces.string
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

data class AgentSpecialist(
    val id: String,
    val name: String,
    val description: String = "",
    val role: String? = null,
    val resolvedModel: String? = null,
    val resolvedProvider: String? = null,
    val icon: String? = null
)

data class AgentModelChoice(
    val id: String,
    val name: String,
    val provider: String,
    val effortLevels: List<String> = emptyList(),
    val isDefault: Boolean = false
)

internal fun List<AgentModelChoice>.defaultModel(
    provider: String,
    specialist: AgentSpecialist?
): AgentModelChoice? {
    val pinned = specialist?.takeIf { it.resolvedProvider == provider }?.resolvedModel
    return firstOrNull { it.provider == provider && it.id == pinned }
        ?: firstOrNull { it.provider == provider && it.isDefault }
}

internal fun List<AgentModelChoice>.creationModel(
    provider: String,
    model: String,
    specialist: AgentSpecialist?
): AgentModelChoice? = if (model.isBlank()) {
    defaultModel(provider, specialist) ?: firstOrNull { it.provider == provider }
} else {
    firstOrNull { it.provider == provider && it.id == model }
}

internal fun AgentModelChoice?.creationDefaultLabel(): String =
    this?.let { "Default (${it.name})" } ?: "Provider default"

data class NewAgentOptions(
    val specialists: List<AgentSpecialist>,
    val providers: List<CreationChoice>
) {
    val defaultSpecialist: AgentSpecialist?
        get() = specialists.firstOrNull { it.id.equals("developer", ignoreCase = true) }
            ?: specialists.firstOrNull { it.name.equals("Developer", ignoreCase = true) }
            ?: specialists.filter { it.role == "orchestrator" }.minByOrNull { it.id }
            ?: specialists.firstOrNull()
    val defaultProvider: CreationChoice?
        get() = providers.firstOrNull { it.id == "auggie" && it.selectable }
            ?: providers.firstOrNull { it.selectable }
}

data class NewAgentDraft(
    val specialist: String = "",
    val name: String = "",
    val provider: String = "",
    val model: String = "",
    val reasoning: String = ""
) {
    fun params(
        workspaceId: String,
        options: NewAgentOptions,
        models: List<AgentModelChoice>
    ): JsonObject {
        require(options.specialists.any { it.id == specialist }) { "Choose a specialist" }
        require(
            options.providers.any {
                it.id == provider && it.selectable
            }
        ) { "Choose a signed-in provider" }
        val selectedModel = models.creationModel(
            provider,
            model,
            options.specialists.first {
                it.id ==
                    specialist
            }
        )
        return buildJsonObject {
            put("workspaceId", workspaceId)
            put("specialistId", specialist)
            if (name.isNotEmpty()) put("name", name)
            if (provider != "auggie" || options.providers.any { it.id.startsWith("auggie@") }) {
                put("provider", provider)
            }
            selectedModel?.let {
                put("model", it.id)
                if (reasoning in it.effortLevels) put("reasoningEffort", reasoning)
            }
        }
    }
}

/** Uses the workspace provider policy without changing the Create workspace form. */
class NewAgentOptionsStore(internal val operations: WorkspaceOperations) {
    fun load(): NewAgentOptions = NewAgentOptions(
        specialists = operations.request("specialist.list").rows("specialists")
            .filter { it["hidden"] != JsonPrimitive(true) && it.text("role") != "internal" }
            .map {
                AgentSpecialist(
                    it.string("id"),
                    it.string("name"),
                    it.text("description").orEmpty(),
                    it.text("role"),
                    it.text("resolvedModel"),
                    it.text("resolvedProvider"),
                    it.text("icon")
                )
            },
        providers = CreationOptionsStore(operations).loadProviders()
    )

    fun models(provider: String): List<AgentModelChoice> = operations.request(
        "models.list",
        buildJsonObject { put("providerId", provider) }
    ).rows("models").filter { it.text("provider") == provider }.map {
        AgentModelChoice(
            it.string("id"),
            it.text("name") ?: it.string("id"),
            provider,
            (it["effortLevels"] as? JsonArray).orEmpty()
                .mapNotNull { level -> (level as? JsonPrimitive)?.contentOrNull }
                .filter(String::isNotBlank).distinct(),
            it["isDefault"] == JsonPrimitive(true)
        )
    }

    @Suppress("TooGenericExceptionCaught") // Use the host default if model discovery fails.
    internal fun creationModels(provider: String, model: String): List<AgentModelChoice> = try {
        models(provider)
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        if (model.isNotBlank()) throw failure
        emptyList()
    }

    fun create(
        workspaceId: String,
        draft: NewAgentDraft,
        options: NewAgentOptions,
        models: List<AgentModelChoice>
    ): String = operations.request(
        "agent.create",
        draft.params(workspaceId, options, models)
    ).obj("agent").string("id")
}

private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull
