package dev.intentapp.android.smoke

import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.models.ContentBlock
import dev.intent.core.protocol.models.ConversationMessage
import dev.intentapp.android.conversation.ConversationScreen
import dev.intentapp.android.conversation.ConversationState
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.testing.createIntentComposeRule
import java.io.File
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatParityTest {
    @get:Rule val compose = createIntentComposeRule()

    @Test
    fun completedWorkFoldsAndUsageWarningOwnsItsEcho() {
        val limit = "You've hit your usage limit. Try again tomorrow."
        val reply = ConversationMessage(
            "reply",
            "assistant",
            listOf(
                ContentBlock("text", text = "<group:Working>Checking the build</group>"),
                ContentBlock("text", text = "The build passed.")
            ),
            metadata = JsonObject(
                mapOf(
                    "turnStartedAt" to JsonPrimitive("2026-12-15T12:00:00Z"),
                    "turnEndedAt" to JsonPrimitive("2026-12-15T12:01:28Z")
                )
            )
        )
        val echo =
            ConversationMessage("echo", "assistant", listOf(ContentBlock("text", text = limit)))
        val warning = ConversationMessage(
            "notice",
            "system",
            listOf(
                ContentBlock(
                    "text",
                    text = limit,
                    metadata = JsonObject(mapOf("kind" to JsonPrimitive("turn-failure")))
                )
            )
        )
        compose.setContent {
            IntentTheme {
                Surface(Modifier.fillMaxSize()) {
                    ConversationScreen(
                        ConversationState(
                            messages = listOf(reply, echo, warning),
                            isLoading = false
                        ),
                        {},
                        { _, _ -> },
                        {}
                    )
                }
            }
        }
        compose.onNodeWithText("The build passed.").assertIsDisplayed()
        compose.onNodeWithText("Working").assertDoesNotExist()
        compose.onAllNodesWithText(limit).assertCountEquals(1)
        screenshot("chat-parity-folded")
        compose.onNodeWithText("Worked for 1m 28s").performClick()
        compose.onNodeWithText("Checking the build").assertIsDisplayed()
        compose.onNodeWithText("Details").performClick()
        compose.onNodeWithText("Copy").assertIsDisplayed()
        screenshot("chat-parity-expanded")
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.let(::File)
            ?: File(
                instrumentation.targetContext.externalMediaDirs.first(),
                "additional_test_output"
            )
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(directory, "$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }
}
