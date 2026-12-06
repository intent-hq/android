package dev.intentapp.android.smoke

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.intent.core.protocol.models.ContentBlock
import dev.intent.core.protocol.models.ConversationMessage
import dev.intentapp.android.conversation.ConversationComposer
import dev.intentapp.android.conversation.ConversationScreen
import dev.intentapp.android.conversation.ConversationSendState
import dev.intentapp.android.conversation.ConversationState
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.testing.createIntentComposeRule
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Mirrors MainActivity: edge-to-edge, adjustResize, and a root Scaffold. */
@RunWith(AndroidJUnit4::class)
class ConversationKeyboardTest {
    @get:Rule val compose = createIntentComposeRule()

    @Test
    fun composerStaysAboveKeyboardInLongTranscript() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val original = ParcelFileDescriptor.AutoCloseInputStream(
            automation.executeShellCommand("settings get secure $KEYBOARD_SETTING")
        ).bufferedReader().use { it.readText().trimEnd('\n') }
        try {
            ParcelFileDescriptor.AutoCloseInputStream(
                automation.executeShellCommand("settings put secure $KEYBOARD_SETTING 1")
            ).use { it.readBytes() }
            assertComposerStaysAboveKeyboard()
        } finally {
            val restoreCommand = if (original == "null") {
                "settings delete secure $KEYBOARD_SETTING"
            } else {
                "settings put secure $KEYBOARD_SETTING $original"
            }
            ParcelFileDescriptor.AutoCloseInputStream(
                automation.executeShellCommand(restoreCommand)
            ).use { it.readBytes() }
        }
    }

    private fun assertComposerStaysAboveKeyboard() {
        lateinit var view: View
        val messages = (0 until 60).map {
            ConversationMessage(
                "message-$it",
                if (it % 2 == 0) "user" else "assistant",
                listOf(
                    ContentBlock("text", text = "Message $it\n" + "Scrollback line. ".repeat(12))
                )
            )
        }
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED).single() as ComponentActivity
            activity.enableEdgeToEdge()
        }
        compose.setContent {
            view = LocalView.current
            IntentTheme {
                Scaffold { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        ConversationScreen(
                            ConversationState(messages = messages, isLoading = false),
                            {},
                            { _, _ -> },
                            {}
                        ) {
                            ConversationComposer(ConversationSendState(), {
                                true
                            }, {}, { _, _ -> false })
                        }
                    }
                }
            }
        }
        val field = compose.onNodeWithContentDescription("Message")
        field.performClick()
        compose.waitUntil(TIMEOUT) { imeBottom(view) > 0 }
        // Wait for the keyboard animation to settle before measuring the gap.
        var last = -1f
        compose.waitUntil(TIMEOUT) {
            Thread.sleep(SETTLE_MS)
            val bottom = field.fetchSemanticsNode().boundsInWindow.bottom
            (bottom == last).also { last = bottom }
        }
        val keyboardTop = view.rootView.height - imeBottom(view)
        val gap = keyboardTop - last
        val maxGap = MAX_GAP_DP * view.resources.displayMetrics.density
        screenshot("conversation-keyboard")
        val windowTop = IntArray(2).also(view::getLocationOnScreen)[1]
        assertEquals("The system panned the window instead of resizing content", 0, windowTop)
        assertTrue("Composer is under the keyboard: gap=$gap", gap >= 0)
        assertTrue("Composer floats above the keyboard: gap=$gap", gap <= maxGap)
    }

    private fun imeBottom(view: View): Int = ViewCompat.getRootWindowInsets(view)
        ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0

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

    private companion object {
        const val KEYBOARD_SETTING = "show_ime_with_hard_keyboard"
        const val TIMEOUT = 10_000L
        const val SETTLE_MS = 300L
        const val MAX_GAP_DP = 48
    }
}
