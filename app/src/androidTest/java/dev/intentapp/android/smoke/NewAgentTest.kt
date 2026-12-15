package dev.intentapp.android.smoke

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.pairing.PairingPayload
import dev.intentapp.android.connection.ConnectionController
import dev.intentapp.android.connection.ConnectionRoot
import dev.intentapp.android.connection.createConnectionSession
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.testing.createIntentComposeRule
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NewAgentTest {
    @get:Rule val compose = createIntentComposeRule()

    @Test
    fun createFromWorkspaceOpensConversation() {
        val repository = MemoryConnections()
        val saved = repository.add(
            PairingPayload(listOf("desktop.test"), 443, "smoke-token", "AB".repeat(32))
        )
        repository.select(saved.id)
        lateinit var server: SmokeServer
        val dark = mutableStateOf(false)
        ConnectionController(repository, { connection, callback ->
            createConnectionSession(connection, callback, transport = {
                SmokeServer(it, responses).also { fixture -> server = fixture }
            })
        }).use { controller ->
            controller.restore()
            compose.setContent {
                IntentTheme(darkTheme = dark.value) { ConnectionRoot(controller, {}) }
            }
            waitFor("Android smoke workspace")
            compose.onNodeWithText("Android smoke workspace").performClick()
            compose.onNodeWithText("Agents").performClick()
            compose.onNodeWithContentDescription("Create").performClick()
            screenshot("workspace-create-menu")
            compose.onNodeWithContentDescription("New agent").performClick()
            waitFor("Developer")
            screenshot("new-agent-specialist-light")
            compose.runOnIdle { dark.value = true }
            screenshot("new-agent-specialist-dark")
            compose.runOnIdle { dark.value = false }
            compose.onNodeWithText("Next").performClick()
            waitFor("Default (Test model)")
            compose.onNodeWithText("high").performScrollTo().performClick()
            screenshot("new-agent-model-light")
            compose.runOnIdle { dark.value = true }
            screenshot("new-agent-model-dark")
            compose.runOnIdle { dark.value = false }
            compose.onNodeWithText("Create agent").performClick()
            waitFor("Message")
            compose.onNodeWithContentDescription("Message").assertIsDisplayed()
            val request = server.requests.single {
                it.method == "agent.create"
            }.params as JsonObject
            assertEquals(JsonPrimitive("workspace"), request["workspaceId"])
            assertEquals(JsonPrimitive("developer"), request["specialistId"])
            assertEquals(JsonPrimitive("codex"), request["provider"])
            assertEquals(JsonPrimitive("test-model"), request["model"])
            assertEquals(JsonPrimitive("high"), request["reasoningEffort"])
        }
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.let(::File)
            ?: File(instrumentation.targetContext.cacheDir, "screenshots")
        directory.mkdirs()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    private fun waitFor(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(
                hasText(text)
            ).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private companion object {
        val responses = mapOf(
            "specialist.list" to
                """{"specialists":[
                    {"id":"orchestrator","name":"Coordinator","role":"orchestrator","description":"Plans and coordinates tasks."},
                    {"id":"developer","name":"Developer","role":"implementor","description":"Implements features and fixes."}
                ]}""",
            "providers.catalog" to
                """{"providers":[{"id":"codex","name":"Codex","visible":true,"canBeDisabled":false,"supportsProfiles":true}],
                   "profiles":[{"baseProviderId":"codex","providerRef":"codex@work","name":"Work"}]}""",
            "settings.get" to """{"path":"providers.enabled","value":null}""",
            "host.providerAuthStatus" to
                """{"providers":[{"id":"codex","authenticated":true},{"id":"codex@work","authenticated":false}]}""",
            "models.list" to
                """{"models":[{"id":"test-model","name":"Test model","provider":"codex","isDefault":true,"effortLevels":["low","high"]}]}""",
            "agent.create" to """{"agent":{"id":"new-agent","name":"Developer"}}""",
            "agent.get" to """{"agent":{"id":"new-agent","name":"Developer"}}""",
            "agent.getQueue" to """{"success":true,"queue":[]}""",
            "agent.getConversation" to """{"agentId":"new-agent","messages":[]}""",
            "chat.subscribe" to """{"subscriptionId":"chat"}""",
            "chat.snapshot" to
                """{"subscriptionId":"chat","kind":"snapshot","seq":0,"snapshot":{"agentId":"new-agent","messages":[]}}""",
            "chat.unsubscribe" to "{}"
        )
    }
}
