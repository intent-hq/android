package dev.intentapp.android.voice

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.models.ContentBlock
import dev.intent.core.protocol.models.ConversationMessage
import dev.intentapp.android.connection.ConnectionDiagnostics
import dev.intentapp.android.connection.ConnectionSettings
import dev.intentapp.android.conversation.ComposerDraft
import dev.intentapp.android.conversation.ConversationComposer
import dev.intentapp.android.conversation.ConversationScreen
import dev.intentapp.android.conversation.ConversationSendState
import dev.intentapp.android.conversation.ConversationState
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.settings.AppPreferences
import dev.intentapp.android.settings.LocalAppPreferences
import dev.intentapp.android.testing.captureScreenshot
import dev.intentapp.android.testing.createIntentComposeRule
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VoiceDictationTest {
    @get:Rule val compose = createIntentComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val preferences by lazy { AppPreferences(context) }
    private val transcriber = FakeTranscriber()
    private val captures = mutableListOf<FakeCapture>()
    private val sent = mutableListOf<String>()
    private val draft = ComposerDraft()
    private var permitted = true
    private var dark by mutableStateOf(false)
    private var visible by mutableStateOf(true)
    private var running by mutableStateOf(false)
    private var stops = 0

    @Before fun startInKeyboardMode() = preferences.setVoiceInput(false)

    @Test
    fun recordingBecomesAReviewableDraftInBothThemes() {
        show()
        capture("voice-keyboard")
        tap("Dictate")
        waitFor("Stop recording")
        captures.last().speak()
        capture("voice-recording")
        tap("Stop recording")
        waitForMessage(TRANSCRIPT)
        assertTrue("Dictation must not send", sent.isEmpty())
        compose.onNodeWithText("Talk").assertIsDisplayed()
        capture("voice-draft")

        tap("Send")
        compose.waitUntil(TIMEOUT) { !exists("Message") }
        assertEquals(listOf(TRANSCRIPT), sent)
        capture("voice-talk")
        running = true
        capture("voice-talk-running")
        tap("Stop response")
        assertEquals(1, stops)
        running = false

        assertTrue("The choice is remembered", AppPreferences(context).voiceInput.value)
        tap("Use keyboard")
        compose.onNodeWithContentDescription("Message").performTextInput("typed")
        waitFor("Dictate")
        assertFalse(AppPreferences(context).voiceInput.value)
    }

    @Test
    fun transcriptGoesToTheCaretAndKeepsEditsMadeWhileTranscribing() {
        val release = CompletableDeferred<Unit>()
        transcriber.gate = release
        draft.text = "Start end"
        show()
        compose.onNodeWithContentDescription("Message")
            .performTextInputSelection(TextRange("Start".length))
        tap("Dictate")
        tap("Stop recording")
        waitForText("Transcribing…")
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
        capture("voice-transcribing")
        compose.onNodeWithContentDescription("Message").performTextReplacement("Edited end")
        compose.onNodeWithContentDescription("Message")
            .performTextInputSelection(TextRange("Edited".length))
        release.complete(Unit)
        waitForMessage("Edited $TRANSCRIPT end")
    }

    @Test
    fun discardingARecordingOrTranscriptionLeavesNoDraft() {
        transcriber.gate = CompletableDeferred()
        show()
        tap("Dictate")
        tap("Discard recording")
        compose.onNodeWithText("Talk").performClick()
        tap("Stop recording")
        waitForText("Transcribing…")
        tap("Discard recording")
        waitForText("Talk")
        assertTrue(captures.all { it.stopped })
        assertEquals("", draft.text)
    }

    @Test
    fun downloadNeedsConsentAndCanBeCancelledAndRetried() {
        transcriber.isInstalled = false
        transcriber.installGate = CompletableDeferred()
        show()
        tap("Dictate")
        waitForText("Download voice model?")
        assertEquals(0, transcriber.installs)
        capture("voice-consent")
        compose.onNodeWithText("Not Now").performClick()
        compose.onNodeWithText("Talk").performClick()
        compose.onNodeWithText("Download").performClick()
        waitForText("Downloading 42%")
        capture("voice-downloading")
        tap("Cancel download")
        waitForText("Talk")

        transcriber.installGate = null
        transcriber.fails = true
        compose.onNodeWithText("Talk").performClick()
        compose.onNodeWithText("Download").performClick()
        waitForText("Retry download")
        capture("voice-download-failed")

        transcriber.fails = false
        compose.onNodeWithText("Retry download").performClick()
        compose.onNodeWithText("Download").performClick()
        waitForText("Talk")
        assertTrue("Nothing records before the download", captures.isEmpty())
        compose.onNodeWithText("Talk").performClick()
        waitFor("Stop recording")
    }

    @Test
    fun failedTranscriptionKeepsTheRecordingForTryAgain() {
        transcriber.fails = true
        show()
        tap("Dictate")
        tap("Stop recording")
        waitForText("Try again")
        capture("voice-retry")
        val recording = transcriber.recordings.last()
        transcriber.fails = false
        compose.onNodeWithText("Try again").performClick()
        waitForMessage(TRANSCRIPT)
        assertTrue(recording === transcriber.recordings.last())
    }

    @Test
    fun microphoneProblemsExplainThemselves() {
        permitted = false
        show()
        tap("Dictate")
        waitForText("Microphone access is off. Open Settings")
        assertTrue(captures.isEmpty())
        capture("voice-denied")

        permitted = true
        captureFails = true
        compose.onNodeWithText("Talk").performClick()
        waitForText("Recording couldn’t start. Another app might be using the microphone.")
        capture("voice-recording-failed")

        captureFails = false
        transcriber.text = ""
        compose.onNodeWithText("Talk").performClick()
        tap("Stop recording")
        waitForText("No speech heard.")
        capture("voice-no-speech")
    }

    @Test
    fun interruptionLeavingAndBackgroundFinishTheRecording() {
        show()
        tap("Dictate")
        waitFor("Stop recording")
        captures.last().interrupt()
        waitForMessage(TRANSCRIPT)

        compose.onNodeWithText("Talk").performClick()
        waitFor("Stop recording")
        visible = false
        compose.waitUntil(TIMEOUT) { draft.text == "$TRANSCRIPT $TRANSCRIPT" }
        visible = true

        compose.onNodeWithText("Talk").performClick()
        waitFor("Stop recording")
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.performGlobalAction(
            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
        )
        compose.waitUntil(TIMEOUT) { captures.last().stopped }
        compose.waitUntil(TIMEOUT) { transcriber.recordings.size == 3 }
    }

    @Test
    fun veryShortRecordingIsDiscarded() {
        captureSeconds = 0.2
        show()
        tap("Dictate")
        tap("Stop recording")
        waitForText("Talk")
        assertTrue(transcriber.recordings.isEmpty())
    }

    @Test
    fun settingsRemovesTheModel() {
        val services = services()
        compose.setContent {
            IntentTheme(dark) {
                CompositionLocalProvider(LocalVoiceServices provides services) {
                    ConnectionSettings(
                        ConnectionDiagnostics(),
                        preferences = preferences,
                        onConnections = {}
                    )
                }
            }
        }
        capture("voice-settings")
        compose.onNodeWithText("Remove voice model").performClick()
        waitForText("Remove the voice model?")
        capture("voice-remove")
        compose.onNodeWithText("Remove").performClick()
        compose.waitUntil(TIMEOUT) { !transcriber.isInstalled }
        compose.onNodeWithText("Remove voice model").assertDoesNotExist()
    }

    private var captureFails = false
    private var captureSeconds = 1.0

    private fun services() = VoiceServices(
        VoiceModelStore(transcriber),
        { FakeCapture(captureFails, captureSeconds).also { captures += it } },
        { permitted }
    )

    private fun show() {
        val services = services()
        compose.setContent {
            IntentTheme(dark) {
                CompositionLocalProvider(
                    LocalVoiceServices provides services,
                    LocalAppPreferences provides preferences
                ) {
                    Scaffold { padding ->
                        Box(Modifier.fillMaxSize().padding(padding)) {
                            if (visible) Chat()
                        }
                    }
                }
            }
        }
    }

    @androidx.compose.runtime.Composable
    private fun Chat() {
        ConversationScreen(
            ConversationState(messages = MESSAGES, isLoading = false),
            {},
            { _, _ -> },
            {}
        ) {
            ConversationComposer(
                ConversationSendState(running = running),
                { sent.add(it) },
                {},
                { _, _ -> false },
                draft = draft,
                onStop = { stops++ }
            )
        }
    }

    private fun capture(name: String) {
        for (theme in listOf("light", "dark")) {
            dark = theme == "dark"
            compose.waitForIdle()
            // The display shows a Compose frame, dialog or window transition slightly later.
            Thread.sleep(SETTLE_MILLIS)
            captureScreenshot("$name-$theme")
        }
        dark = false
        compose.waitForIdle()
    }

    private fun tap(description: String) {
        waitFor(description)
        compose.onNodeWithContentDescription(description).performClick()
    }

    private fun exists(description: String) =
        compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    private fun waitFor(description: String) = compose.waitUntil(TIMEOUT) { exists(description) }

    private fun waitForText(text: String) = compose.waitUntil(TIMEOUT) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForMessage(text: String) {
        compose.waitUntil(TIMEOUT) { draft.text == text }
        compose.onNodeWithContentDescription("Message").assertTextContains(text)
    }

    private companion object {
        const val TIMEOUT = 10_000L
        const val SETTLE_MILLIS = 400L
        const val TRANSCRIPT = "Add a settings page and keep the existing tests green."
        val MESSAGES = listOf(
            ConversationMessage(
                "user",
                "user",
                listOf(ContentBlock("text", text = "What should we build next?"))
            ),
            ConversationMessage(
                "reply",
                "assistant",
                listOf(
                    ContentBlock(
                        "text",
                        text = "The settings page is the smallest useful step. " +
                            "Tell me what it should contain."
                    )
                )
            )
        )
    }
}

private class FakeCapture(private val fails: Boolean, private val seconds: Double) : VoiceCapture {
    private var onLevel: (Double) -> Unit = {}
    private var onInterruption: () -> Unit = {}
    var stopped = false
        private set

    override fun start(onLevel: (Double) -> Unit, onInterruption: () -> Unit) {
        if (fails) throw IOException("No microphone")
        this.onLevel = onLevel
        this.onInterruption = onInterruption
    }

    override fun stop(): VoiceRecording {
        stopped = true
        return VoiceRecording(FloatArray((SAMPLE_RATE * seconds).toInt()), SAMPLE_RATE)
    }

    fun speak() {
        val count = VoiceDictationController.LEVEL_COUNT
        repeat(count) { onLevel((it * 7 % count).toDouble() / count) }
    }

    fun interrupt() = onInterruption()

    private companion object {
        const val SAMPLE_RATE = 16_000
    }
}

private class FakeTranscriber : VoiceTranscriber {
    override var isInstalled = true
    var gate: CompletableDeferred<Unit>? = null
    var installGate: CompletableDeferred<Unit>? = null
    var fails = false
    var text = "Add a settings page and keep the existing tests green."
    var installs = 0
    val recordings = mutableListOf<VoiceRecording>()

    override suspend fun install(onProgress: (Double) -> Unit) {
        installs++
        onProgress(0.42)
        installGate?.await()
        if (fails) throw IOException("Offline")
        isInstalled = true
    }

    override suspend fun prepare() = Unit

    override suspend fun transcribe(recording: VoiceRecording): String {
        recordings += recording
        gate?.await()
        if (fails) throw IOException("Broken")
        return text
    }

    override suspend fun unload() = Unit

    override suspend fun uninstall() {
        isInstalled = false
    }
}
