package dev.intentapp.android.workspaces

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.serialization.json.JsonArray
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
    fun loadProviders(activeProvider: String? = null): List<CreationChoice> {
        val catalog = operations.request("providers.catalog")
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
        val authentication = operations.request(
            "host.providerAuthStatus",
            buildJsonObject { put("includeProfiles", true) }
        ).rows("providers").associateBy { it.string("id") }
        val profiles = (catalog["profiles"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            .groupBy { it.text("baseProviderId") }
        val defaultNames = catalog["defaultNames"] as? JsonObject
        val entries = catalog.rows("providers")
        val choices = entries.flatMap { entry ->
            val base = entry.choice()
            val accounts = entry.profileChoices(base, profiles[base.id].orEmpty())
            val default = defaultNames?.text(base.id) ?: "Default"
            val baseChoice = if (accounts.isEmpty()) {
                base
            } else {
                base.copy(
                    name = "${base.name} · $default"
                )
            }
            val visible = entry["visible"] == JsonPrimitive(true) &&
                (
                    entry["canBeDisabled"] == JsonPrimitive(false) ||
                        enabled[base.id] == JsonPrimitive(true)
                    )
            (listOf(baseChoice) + accounts).filter { visible || it.id == activeProvider }
        }
        val fallback = activeProvider?.takeUnless { id -> choices.any { it.id == id } }?.let { id ->
            val base = entries.firstOrNull { it.string("id") == id.substringBefore('@') }?.choice()
            val name = base?.name ?: providerDisplayName(id.substringBefore('@'))
            CreationChoice(id, if ('@' in id) "$name · Removed profile" else name)
        }
        return (choices + listOfNotNull(fallback)).map { choice ->
            val signedOut = choice.id != activeProvider &&
                authentication[choice.id]?.get("authenticated") == JsonPrimitive(false)
            choice.copy(
                label = if (signedOut) "${choice.name} (not signed in)" else choice.name,
                selectable = !signedOut
            )
        }
    }
}

private fun JsonObject.profileChoices(
    base: CreationChoice,
    profiles: List<JsonObject>
): List<CreationChoice> {
    if (get("supportsProfiles") != JsonPrimitive(true)) return emptyList()
    return profiles.mapNotNull { profile ->
        val ref = profile.text("providerRef") ?: return@mapNotNull null
        val name = profile.text("name") ?: return@mapNotNull null
        ref.takeIf { it.startsWith("${base.id}@") && it.length > base.id.length + 1 }
            ?.let { CreationChoice(it, "${base.name} · $name") }
    }.distinctBy { it.id }
}

private fun JsonObject.text(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotEmpty)

private fun JsonObject.choice(): CreationChoice {
    val id = string("id")
    val name = text("displayName") ?: text("shortName")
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

@Composable
internal fun providerRevision(operations: WorkspaceOperations): Int {
    var revision by remember(operations) { mutableIntStateOf(0) }
    LaunchedEffect(operations) {
        callbackFlow {
            val lease = operations.providerChanges { trySend(Unit) }
            awaitClose { lease.close() }
        }.collect { revision++ }
    }
    return revision
}
