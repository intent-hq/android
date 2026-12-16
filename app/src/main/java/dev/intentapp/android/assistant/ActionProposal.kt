package dev.intentapp.android.assistant

import dev.intent.core.protocol.models.ContentBlock
import dev.intentapp.android.workspaces.CreationRepository
import dev.intentapp.android.workspaces.WorkspaceDraft
import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

data class ProposalItem(
    val id: String,
    val title: String,
    val selected: Boolean,
    val disabled: Boolean
)

data class ActionProposal(
    val kind: String,
    val payload: JsonObject,
    val preview: JsonObject,
    val id: String
) {
    val title: String get() = preview.text("title").orEmpty()
    val summary: String? get() = preview.text("summary")
    val warnings: List<String> get() = (preview["warnings"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    val method: String? get() = if (kind == "bulk-op") {
        when (payload.text("operation")) {
            "workspace.bulkArchive" -> "workspace.archive"
            "workspace.bulkDelete" -> "workspace.delete"
            else -> null
        }
    } else {
        null
    }
    val creation: Boolean get() = kind == "workspace-create" &&
        payload.text("operation") == "workspace.create"
    val items: List<ProposalItem> get() {
        val previews = (preview["bulkItems"] as? JsonArray).orEmpty().map { it.objectValue() }
        return (payload["ids"] as? JsonArray).orEmpty().mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull
        }.distinct().map { id ->
            val row = previews.firstOrNull { it.text("id") == id } ?: JsonObject(emptyMap())
            ProposalItem(
                id,
                row.text("title") ?: id,
                (row["selected"] as? JsonPrimitive)?.booleanOrNull != false,
                (row["disabled"] as? JsonPrimitive)?.booleanOrNull == true
            )
        }
    }
    val initialSelection: Set<String> get() = items.filter {
        it.selected && !it.disabled
    }.map { it.id }.toSet()
    val creationParams: JsonObject get() = payload["params"].objectValue()
    private val creationPreview: JsonObject get() = preview["workspaceCreate"].objectValue()
    val creationTitle: String get() = creationParams.text("title")
        ?: creationPreview.text("title").orEmpty()
    val prompt: String get() = creationParams["initialAgent"].objectValue().text("prompt")
        ?: creationPreview.text("initialPrompt")
        ?: listOf("initialMessage", "initialPrompt", "prompt", "message")
            .firstNotNullOfOrNull { creationParams.text(it) }.orEmpty()
    val repository: String get() = creationParams.text("githubUrl")
        ?: creationParams.text("repositoryPath")
        ?: if (creationPreview.text("mode") == "sibling") {
            ""
        } else {
            creationPreview.text("githubUrl") ?: creationPreview.text("repoPath").orEmpty()
        }

    val githubRepository: CreationRepository? get() {
        val url = creationParams.text("githubUrl") ?: creationPreview.text("githubUrl")
        val uri = url?.let { runCatching { URI(it) }.getOrNull() }
        val parts = uri?.takeIf { it.host.equals("github.com", ignoreCase = true) }
            ?.path.orEmpty().trim('/').split('/')
        val owner = parts.firstOrNull()?.takeIf { parts.size >= 2 }
            ?: creationParams.text("repositoryOwner")
        val name = parts.getOrNull(1)?.removeSuffix(".git") ?: creationParams.text("repositoryName")
        return if (owner.isNullOrBlank() || name.isNullOrBlank()) {
            null
        } else {
            CreationRepository(owner, name)
        }
    }

    fun initialDraft(): WorkspaceDraft {
        val agent = creationParams["initialAgent"].objectValue()
        return WorkspaceDraft(
            title = creationTitle,
            prompt = prompt,
            baseRef = creationParams.text("baseRef").orEmpty(),
            specialist = (
                agent.text("specialist") ?: creationPreview.text("specialist")
                    ?: creationParams.text("specialist")
                ).orEmpty(),
            provider = agent.text("provider").orEmpty(),
            model = agent.text("model").orEmpty(),
            reasoning = agent.text("reasoningEffort").orEmpty()
        )
    }

    fun creationRequest(title: String, prompt: String, key: String): JsonObject =
        creationRequest(initialDraft().copy(title = title, prompt = prompt), key)

    fun creationRequest(draft: WorkspaceDraft, key: String): JsonObject {
        require(repository.isNotBlank() || draft.repository != null) {
            "This proposal has no repository. Ask the agent to propose it again."
        }
        val params = creationParams.toMutableMap()
        applySource(params, draft)
        params.setText("title", draft.title.trim())
        if (params["idempotencyKey"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()) {
            params["idempotencyKey"] =
                JsonPrimitive(key)
        }
        params.remove("specialist")
        params["initialAgent"] = editedAgent(draft)
        return JsonObject(params)
    }

    private fun applySource(params: MutableMap<String, JsonElement>, draft: WorkspaceDraft) {
        applySourceFallbacks(params)
        if (!params["githubUrl"]?.jsonPrimitive?.contentOrNull.isNullOrBlank() &&
            params["clonePath"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()
        ) {
            params.remove("repositoryPath")
        }
        draft.repository?.takeUnless { it.fullName == githubRepository?.fullName }?.let {
            listOf(
                "repositoryPath",
                "clonePath",
                "repositoryOwner",
                "repositoryName",
                "isNewRepo",
                "prNumber"
            )
                .forEach(params::remove)
            params["githubUrl"] = JsonPrimitive("https://github.com/${it.fullName}")
        }
        params.setText("baseRef", draft.baseRef.trim())
    }

    private fun applySourceFallbacks(params: MutableMap<String, JsonElement>) {
        if (creationPreview.text("mode") == "sibling") return
        mapOf(
            "githubUrl" to "githubUrl",
            "repositoryPath" to "repoPath",
            "clonePath" to "clonePath",
            "isNewRepo" to "isNewRepo",
            "scope" to "scope"
        ).forEach { (target, source) ->
            if (target !in params) creationPreview[source]?.let { params[target] = it }
        }
    }

    private fun editedAgent(draft: WorkspaceDraft): JsonObject {
        val agent = creationParams["initialAgent"].objectValue().toMutableMap()
        agent.remove("agentId")
        agent.setText("prompt", draft.prompt.trim())
        val specialist = draft.specialist
        if (specialist != initialDraft().specialist) agent.remove("name")
        agent.setText("specialist", specialist)
        val model = draft.model.takeIf { draft.provider.isNotBlank() }.orEmpty()
        agent.setText("provider", draft.provider)
        agent.setText("model", model)
        agent.setText("reasoningEffort", draft.reasoning.takeIf { model.isNotBlank() }.orEmpty())
        agent.putIfAbsent("name", JsonPrimitive("Agent"))
        agent.putIfAbsent("agentType", JsonPrimitive("workspace"))
        agent["metadata"] = buildJsonObject {
            agent["metadata"].objectValue().forEach { (key, value) ->
                if (key != "specialist") put(key, value)
            }
            put("isInitialAgent", true)
            if (specialist.isNotBlank()) put("specialist", specialist)
        }
        return JsonObject(agent)
    }

    companion object {
        fun parse(block: ContentBlock): ActionProposal? {
            if (block.type != "resource" ||
                block.resource?.mimeType != "application/vnd.intent.proposal+json"
            ) {
                return null
            }
            return runCatching {
                val row = Json.parseToJsonElement(block.resource?.text.orEmpty()).jsonObject
                val preview = row["preview"]!!.jsonObject
                ActionProposal(
                    row["kind"]!!.jsonPrimitive.content,
                    row["payload"]!!.jsonObject,
                    preview,
                    row.text("applyToolCallId") ?: preview["title"]!!.jsonPrimitive.content
                )
            }.getOrNull()
        }
    }
}

private fun MutableMap<String, JsonElement>.setText(key: String, value: String) {
    if (value.isBlank()) remove(key) else put(key, JsonPrimitive(value))
}
