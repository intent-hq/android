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
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextInputSelection
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextRange
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.RpcError
import dev.intent.core.protocol.RpcErrorCode
import dev.intent.core.protocol.models.ContentBlock
import dev.intent.core.protocol.models.ConversationMessage
import dev.intent.core.protocol.session.RpcException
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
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
    private val server = FakeVoiceServer()
    private val engine by lazy { VoiceEngineChoice(context) }
    private val draft = ComposerDraft(workspaceId = "workspace")
    private var runsModel = true
    private var permitted = true
    private var dark by mutableStateOf(false)
    private var visible by mutableStateOf(true)
    private var running by mutableStateOf(false)
    private var stops = 0

    @Before
    fun startInKeyboardModeWithoutAChoice() {
        preferences.setVoiceInput(false)
        engine.value = null
    }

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
        tapText("Talk")
        tapText("Download")
        waitForText("Downloading 42%")
        capture("voice-downloading")
        tap("Cancel download")
        waitForText("Talk")

        transcriber.installGate = null
        transcriber.fails = true
        tapText("Talk")
        tapText("Download")
        waitForText("Retry download")
        capture("voice-download-failed")

        transcriber.fails = false
        tapText("Retry download")
        tapText("Download")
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
    fun serverModelIsOfferedBeforeAnyDownloadAndRemembered() {
        transcriber.isInstalled = false
        server.keys += "fal"
        captureSample = 2f
        show()
        tap("Dictate")
        waitForText("Choose a voice model")
        compose.onNodeWithText("On this device").assertIsDisplayed()
        compose.onNodeWithText("Nemotron, 660 MB download").assertIsDisplayed()
        capture("voice-choose")
        tapText("fal.ai")
        tap("Stop recording")
        waitForMessage(FakeVoiceServer.TRANSCRIPT)

        val request = server.transcriptions.single()
        assertEquals("fal", request.text("provider"))
        assertEquals("workspace", request.text("workspaceId"))
        assertEquals("audio/wav", request.text("mimeType"))
        val wave = ByteBuffer.wrap(Base64.getDecoder().decode(request.text("audio")))
            .order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wave.array(), 0, 4))
        assertEquals("WAVEfmt ", String(wave.array(), 8, 8))
        assertEquals("mono", 1, wave.getShort(22).toInt())
        assertEquals(16_000, wave.getInt(24))
        assertEquals("16 bit", 16, wave.getShort(34).toInt())
        assertEquals(32_000, wave.getInt(40))
        assertEquals(44 + 32_000, wave.capacity())
        assertEquals("Loud audio clips", Short.MAX_VALUE, wave.getShort(44))

        tapText("Talk")
        tap("Stop recording")
        compose.waitUntil(TIMEOUT) { server.transcriptions.size == 2 }
        assertEquals(0, transcriber.installs)
        assertTrue(transcriber.recordings.isEmpty())
    }

    @Test
    fun choosingTheDeviceDownloadsWithoutAskingAgain() {
        transcriber.isInstalled = false
        transcriber.installGate = CompletableDeferred()
        server.keys += "fal"
        show()
        tap("Dictate")
        tapText("On this device")
        waitForText("Downloading 42%")
        assertEquals(VoiceEngine.OnDevice, engine.value)
        assertTrue(captures.isEmpty())
    }

    @Test
    fun savedProviderThatThisServerLacksIsNeverReplaced() {
        engine.value = VoiceEngine.OpenAi
        server.keys += "fal"
        show()
        tap("Dictate")
        waitForText("Choose a voice model")
        assertTrue(captures.isEmpty())
        assertTrue(server.transcriptions.isEmpty())
        assertEquals(VoiceEngine.OpenAi, engine.value)
    }

    @Test
    fun unreadableServerSettingsLeaveOnlyTheDeviceModel() {
        transcriber.isInstalled = false
        server.keys += "fal"
        server.settingsError = RpcError(RpcErrorCode.FORBIDDEN, "Forbidden")
        show()
        tap("Dictate")
        waitForText("Download voice model?")
    }

    @Test
    fun providerRemovedDuringARecordingKeepsItForAnotherModel() {
        engine.value = VoiceEngine.Fal
        server.keys += "fal"
        show()
        tap("Dictate")
        waitFor("Stop recording")
        server.keys.clear()
        server.keys += "openai"
        tap("Stop recording")
        waitForText("Try again")
        waitForText("This voice model isn’t set up on this server. Choose another in Settings.")
        capture("voice-unavailable")
        tapText("Try again")
        waitForText("Try again")
        assertTrue(server.transcriptions.all { it.text("provider") == "fal" })

        engine.value = VoiceEngine.OnDevice
        tapText("Try again")
        waitForMessage(TRANSCRIPT)
    }

    @Test
    fun phoneThatCannotRunTheModelDictatesOnlyThroughTheServer() {
        runsModel = false
        show()
        compose.waitUntil(TIMEOUT) { server.reads > 0 }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Dictate").assertDoesNotExist()

        visible = false
        compose.waitForIdle()
        server.whisper = "base.en"
        visible = true
        tap("Dictate")
        waitForText("Choose a voice model")
        compose.onNodeWithText("On this device").assertDoesNotExist()
        capture("voice-choose-server-only")
        tapText("Whisper on your server")
        tap("Stop recording")
        waitForMessage(FakeVoiceServer.TRANSCRIPT)
        assertEquals("whisper", server.transcriptions.single().text("provider"))
    }

    @Test
    fun settingsChangeTheModelAndManageTheDownload() {
        transcriber.isInstalled = false
        transcriber.installGate = CompletableDeferred()
        server.keys += listOf("fal", "openai")
        showSettings()
        tapText("fal.ai")
        compose.onNodeWithText("fal.ai").assertIsSelected()
        capture("voice-settings-server")
        tapText("Download model (660 MB)")
        waitForText("Cancel download (42%)")
        capture("voice-settings-downloading")
        tapText("Cancel download (42%)")
        transcriber.installGate = null
        tapText("Download model (660 MB)")
        waitForText("Remove downloaded model")
        tapText("On this device")
        compose.onNodeWithText("On this device").assertIsSelected()
        compose.onNodeWithText("fal.ai").assertIsNotSelected()
        capture("voice-settings-device")
        tapText("Remove downloaded model")
        waitForText("Remove the on-device model?")
        capture("voice-remove")
        tapText("Remove")
        waitForText("Download model (660 MB)")
        assertFalse(transcriber.isInstalled)
    }

    @Test
    fun settingsShowASavedProviderThatThisServerLacks() {
        engine.value = VoiceEngine.ElevenLabs
        server.keys += "fal"
        showSettings()
        waitForText("Not set up on this server")
        compose.onNodeWithText("ElevenLabs").assertIsSelected()
        capture("voice-settings-missing")
    }

    private var captureFails = false
    private var captureSeconds = 1.0
    private var captureSample = 0f

    private fun services() = VoiceServices(
        VoiceModelStore(transcriber).takeIf { runsModel },
        engine,
        { FakeCapture(captureFails, captureSeconds, captureSample).also { captures += it } },
        { permitted }
    )

    private fun showSettings() {
        val services = services()
        val voiceServer = VoiceServer(server) { true }
        compose.setContent {
            IntentTheme(dark) {
                CompositionLocalProvider(
                    LocalVoiceServices provides services,
                    LocalVoiceServer provides voiceServer
                ) {
                    ConnectionSettings(
                        ConnectionDiagnostics(),
                        preferences = preferences,
                        onConnections = {}
                    )
                }
            }
        }
        waitForText("VOICE")
        compose.onNodeWithText("VOICE").performScrollTo()
    }

    private fun show() {
        val services = services()
        val voiceServer = VoiceServer(server) { true }
        compose.setContent {
            IntentTheme(dark) {
                CompositionLocalProvider(
                    LocalVoiceServices provides services,
                    LocalVoiceServer provides voiceServer,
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

    private fun tapText(text: String) {
        waitForText(text)
        compose.onNodeWithText(text).performClick()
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

private class FakeCapture(
    private val fails: Boolean,
    private val seconds: Double,
    private val sample: Float
) : VoiceCapture {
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
        return VoiceRecording(
            FloatArray((SAMPLE_RATE * seconds).toInt()) { sample },
            SAMPLE_RATE
        )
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

/** Answers like the daemon in docs/protocol/methods/voice.md and settings.md. */
private class FakeVoiceServer : VoiceRequests {
    val keys = mutableListOf<String>()
    var whisper: String? = null
    var settingsError: RpcError? = null
    var reads = 0
    val transcriptions = mutableListOf<JsonObject>()

    override suspend fun request(
        method: String,
        params: JsonObject,
        timeoutMillis: Long
    ): JsonObject = when (method) {
        "settings.get" -> {
            reads++
            settingsError?.let { throw RpcException(it) }
            buildJsonObject { put("value", setting(params.text("path"))) }
        }
        "voice.whisperModels.list" -> buildJsonObject {
            put("selected", whisper ?: "base")
            putJsonArray("models") {
                addJsonObject {
                    put("id", whisper ?: "base")
                    put("state", if (whisper == null) "missing" else "ready")
                }
            }
        }
        "voice.transcribe" -> {
            transcriptions += params
            val provider = params.text("provider")
            if (provider != "whisper" && provider !in keys) {
                throw RpcException(
                    RpcError(
                        RpcErrorCode.INTERNAL_ERROR,
                        "Internal error",
                        buildJsonObject { put("code", "voice-no-api-key") }
                    )
                )
            }
            buildJsonObject {
                put("text", " $TRANSCRIPT\n")
                put("provider", provider)
            }
        }
        else -> throw RpcException(RpcError(RpcErrorCode.METHOD_NOT_FOUND, method))
    }

    private fun setting(path: String): String? = when (path) {
        "voice.provider" -> "fal"
        "voice.fal.model" -> "fal-ai/elevenlabs/speech-to-text/scribe-v2"
        "voice.openai.model" -> "gpt-4o-transcribe"
        else -> "********".takeIf { path.split(".")[1] in keys }
    }

    companion object {
        const val TRANSCRIPT = "Rename the settings page and update its screenshots."
    }
}

private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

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
