package dev.intentapp.android.workspaces

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

data class CreationChoice(
    val id: String,
    val name: String,
    val selectable: Boolean = true,
    val label: String = name
)
class CreationOptionsStore(private val operations: WorkspaceOperations) {
    fun loadProviders(): List<CreationChoice> {
        val catalog = operations.request("providers.catalog").rows("providers")
        val settings = operations.request(
            "settings.get",
            buildJsonObject {
                put("path", "providers.enabled")
            }
        )
        require(settings.string("path") == "providers.enabled")
        val enabled = if (settings["value"] ==
            JsonNull
        ) {
            JsonObject(emptyMap())
        } else {
            settings.obj("value")
        }
        val authentication = operations.request("host.providerAuthStatus").rows("providers")
        return catalog.filter {
            it["visible"] == JsonPrimitive(true) &&
                (
                    it["canBeDisabled"] == JsonPrimitive(false) ||
                        enabled[it.string("id")] == JsonPrimitive(true)
                    )
        }.map { entry ->
            val choice = entry.choice()
            val auth = authentication.firstOrNull {
                it.string("id") == choice.id
            }?.get("authenticated")
            val signedOut = auth == JsonPrimitive(false)
            choice.copy(
                label = if (signedOut) "${choice.name} (not signed in)" else choice.name,
                selectable = !signedOut
            )
        }
    }
}

private fun JsonObject.choice(): CreationChoice {
    val id = string("id")
    val name = (get("shortName") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
    return CreationChoice(id, name ?: providerDisplayName(id))
}

/** iOS ProviderInfo.displayName, used when an older host omits shortName. */
internal fun providerDisplayName(id: String): String = when (id) {
    "auggie" -> "Auggie"
    "claude-code" -> "Claude Code"
    "codex" -> "Codex"
    "opencode" -> "OpenCode"
    "droid" -> "Droid"
    "grok" -> "Grok"
    "pi" -> "Pi"
    else -> id.split('-').joinToString("-") { part -> part.replaceFirstChar(Char::uppercaseChar) }
}
