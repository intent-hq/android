package dev.intentapp.android.agents

import dev.intentapp.android.workspaces.WorkspaceOperations
import java.io.Closeable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NewAgentOptionsTest {
    @Test
    fun loadsOnlyVisibleEnabledProvidersAndPickableSpecialists() {
        val store = NewAgentOptionsStore(OptionsHost())
        val options = store.load()
        assertEquals(listOf("worker", "coordinator"), options.specialists.map { it.id })
        assertEquals("coordinator", options.defaultSpecialist?.id)
        assertEquals(listOf("auggie", "codex", "unknown"), options.providers.map { it.id })
        assertFalse(options.providers.first().selectable)
        assertTrue(options.providers.last().selectable)
        assertEquals("codex", options.defaultProvider?.id)
        val models = store.models("codex")
        assertEquals(listOf("model"), models.map { it.id })
        assertEquals(listOf("low", "high"), models.single().effortLevels)
    }

    @Test
    fun resolvesDefaultsAndStaleSelectionsCannotLeak() {
        val store = NewAgentOptionsStore(OptionsHost())
        val options = store.load()
        val draft = NewAgentDraft("worker", "Worker", "codex", "model", "high")
        val params = draft.params("workspace", options, store.models("codex"))
        assertEquals(JsonPrimitive("high"), params["reasoningEffort"])
        assertEquals(JsonPrimitive("model"), params["model"])
        assertEquals(JsonPrimitive("codex"), params["provider"])
        assertEquals(JsonPrimitive("worker"), params["specialistId"])
        assertEquals(JsonPrimitive("workspace"), params["workspaceId"])
        val default = draft.copy(
            model = "",
            reasoning = ""
        ).params("workspace", options, store.models("codex"))
        assertEquals(JsonPrimitive("model"), default["model"])
        assertFalse(default.containsKey("reasoningEffort"))
        val stale = draft.copy(
            provider = "unknown"
        ).params("workspace", options, store.models("codex"))
        assertFalse(stale.containsKey("model"))
        assertFalse(stale.containsKey("reasoningEffort"))
        val invalidEffort = draft.copy(
            reasoning = "max"
        ).params("workspace", options, store.models("codex"))
        assertFalse(invalidEffort.containsKey("reasoningEffort"))
    }

    @Test
    fun providerProfilesKeepSavedOrderAndResolveDefaultsForTheSelectedAccount() {
        val host = OptionsHost(withProfiles = true)
        val options = NewAgentOptionsStore(host).load()
        val codex = options.providers.filter { it.id.startsWith("codex") }
        assertEquals(listOf("codex", "codex@work", "codex@backup"), codex.map { it.id })
        assertEquals(
            listOf("Codex · Personal", "Codex · Work", "Codex · Backup"),
            codex.map {
                it.name
            }
        )
        assertFalse(codex.last().selectable)

        val provider = "codex@work"
        val draft = NewAgentDraft("worker", provider = provider)
        val models = listOf(
            AgentModelChoice("first", "First", provider),
            AgentModelChoice("default-model", "Default model", provider, isDefault = true)
        )
        val pin = options.specialists.first().copy(
            resolvedModel = "first",
            resolvedProvider = provider
        )
        assertEquals(JsonPrimitive("default-model"), draft.params("w", options, models)["model"])
        assertEquals(
            JsonPrimitive("first"),
            draft.params("w", options.copy(specialists = listOf(pin)), models)["model"]
        )
        assertFalse(draft.params("w", options, emptyList()).containsKey("model"))
    }

    @Test
    fun auggieAndEmptyNameUseDaemonDefaults() {
        val options =
            NewAgentOptions(
                listOf(AgentSpecialist("s", "S")),
                listOf(dev.intentapp.android.workspaces.CreationChoice("auggie", "Auggie"))
            )
        assertEquals(
            Json.parseToJsonElement("""{"workspaceId":"w","specialistId":"s"}"""),
            NewAgentDraft(specialist = "s", provider = "auggie").params("w", options, emptyList())
        )
    }

    @Test
    fun createUsesAgentCreateAndReturnsNewId() {
        val host = OptionsHost()
        val store = NewAgentOptionsStore(host)
        assertEquals(
            "new-agent",
            store.create(
                "w",
                NewAgentDraft("worker", provider = "codex"),
                store.load(),
                emptyList()
            )
        )
        assertEquals("agent.create", host.lastMethod)
    }

    @Test(expected = IllegalArgumentException::class)
    fun signedOutProviderCannotSubmit() {
        val store = NewAgentOptionsStore(OptionsHost())
        NewAgentDraft("worker", provider = "auggie").params("w", store.load(), emptyList())
    }

    @Test(expected = IllegalArgumentException::class)
    fun hiddenSpecialistCannotSubmit() {
        val store = NewAgentOptionsStore(OptionsHost())
        NewAgentDraft("hidden", provider = "codex").params("w", store.load(), emptyList())
    }

    @Test(expected = IllegalStateException::class)
    fun failedProviderPolicyHasNoFallback() {
        NewAgentOptionsStore(OptionsHost(failSettings = true)).load()
    }
}

private class OptionsHost(
    private val failSettings: Boolean = false,
    private val withProfiles: Boolean = false
) : WorkspaceOperations {
    var lastMethod = ""
    override fun request(method: String, params: JsonObject): JsonObject {
        lastMethod = method
        return Json.parseToJsonElement(
            when (method) {
                "specialist.list" ->
                    """{"specialists":[
                    {"id":"worker","name":"Worker"},
                    {"id":"hidden","name":"Hidden","hidden":true},
                    {"id":"internal","name":"Internal","role":"internal"},
                    {"id":"coordinator","name":"Coordinator","role":"orchestrator"}]}"""
                "providers.catalog" -> if (withProfiles) {
                    """{"providers":[{"id":"codex","visible":true,"canBeDisabled":false,"supportsProfiles":true}],
                    "defaultNames":{"codex":"Personal"},"profiles":[
                    {"baseProviderId":"codex","providerRef":"codex@work","name":"Work"},
                    {"baseProviderId":"codex","providerRef":"codex@backup","name":"Backup"}]}"""
                } else {
                    """{"providers":[
                    {"id":"auggie","visible":true,"canBeDisabled":false},
                    {"id":"codex","visible":true,"canBeDisabled":true},
                    {"id":"unknown","visible":true,"canBeDisabled":false},
                    {"id":"disabled","visible":true,"canBeDisabled":true},
                    {"id":"hidden","visible":false,"canBeDisabled":false}]}"""
                }
                "settings.get" -> {
                    check(!failSettings)
                    """{"path":"providers.enabled","value":{"codex":true}}"""
                }
                "host.providerAuthStatus" -> {
                    assertEquals(JsonPrimitive(true), params["includeProfiles"])
                    """{"providers":[{"id":"auggie","authenticated":false},{"id":"codex","authenticated":true},
                       {"id":"codex@backup","authenticated":false}]}"""
                }
                "models.list" -> {
                    assertEquals(JsonPrimitive("codex"), params["providerId"])
                    """{"models":[{"id":"model","name":"Model","provider":"codex","effortLevels":["low","high","high",""]},
                        {"id":"stale","provider":"auggie"}]}"""
                }
                "agent.create" -> """{"agent":{"id":"new-agent"}}"""
                else -> error(method)
            }
        ) as JsonObject
    }
    override fun events(workspaceId: String, receive: (JsonObject) -> Unit): Closeable =
        Closeable {}
}
