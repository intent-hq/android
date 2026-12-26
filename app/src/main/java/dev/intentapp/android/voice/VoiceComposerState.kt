package dev.intentapp.android.voice

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.intentapp.android.conversation.ComposerDraft
import dev.intentapp.android.design.performSelectionTick
import dev.intentapp.android.navigation.LocalConnectionReady
import dev.intentapp.android.settings.AppPreferences
import dev.intentapp.android.settings.LocalAppPreferences
import kotlinx.coroutines.CompletableDeferred

/** Connects one draft's dictation session to the composer. */
@Suppress("LongParameterList") // Composition-scoped collaborators.
class VoiceComposerState internal constructor(
    val controller: VoiceDictationController,
    private val preferences: AppPreferences,
    private val requestPermission: suspend () -> Boolean,
    private val focusManager: FocusManager,
    private val haptics: HapticFeedback,
    private val voiceInput: () -> Boolean,
    private val keyboardVisible: () -> Boolean
) {
    val focusRequester = FocusRequester()
    var fieldFocused by mutableStateOf(false)
    var focusRequested by mutableStateOf(false)

    val showsBar: Boolean
        get() = controller.phase != VoicePhase.Idle ||
            (voiceInput() && !(fieldFocused && keyboardVisible()))

    fun dictate() {
        preferences.setVoiceInput(true)
        focusManager.clearFocus()
        talk()
    }

    fun talk() {
        haptics.performSelectionTick()
        controller.start(requestPermission)
    }

    fun choose(engine: VoiceEngine) = controller.choose(engine, requestPermission)

    fun stop() {
        haptics.performSelectionTick()
        controller.finish()
    }

    fun useKeyboard() {
        preferences.setVoiceInput(false)
        focusRequested = true
    }
}

/** Null when neither this phone nor its server can turn speech into text. */
@Composable
fun rememberVoiceComposerState(draft: ComposerDraft): VoiceComposerState? {
    val services = LocalVoiceServices.current
    val preferences = LocalAppPreferences.current
    if (services == null || preferences == null) return null
    val voiceInput = preferences.voiceInput.collectAsState()
    val requestPermission = rememberMicrophonePermission()
    val focusManager = LocalFocusManager.current
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val keyboardVisible = remember(ime, density) { derivedStateOf { ime.getBottom(density) > 0 } }
    val state = remember(services, preferences, draft, keyboardVisible, focusManager, haptics) {
        VoiceComposerState(
            draft.voice(services),
            preferences,
            services.requestPermission ?: requestPermission,
            focusManager,
            haptics,
            voiceInput::value,
            keyboardVisible::value
        )
    }
    val controller = state.controller
    val server = LocalVoiceServer.current
    val connected = LocalConnectionReady.current
    SideEffect { controller.router.server = server }
    LaunchedEffect(services, server, connected) {
        if (services.model == null && connected) server?.load()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { controller.finish() }
    DisposableEffect(controller) { onDispose { controller.finish() } }
    val view = LocalView.current
    val staysAwake = controller.isBusy || services.model?.state is VoiceModelState.Installing
    DisposableEffect(view, staysAwake) {
        if (staysAwake) view.keepScreenOn = true
        onDispose { if (staysAwake) view.keepScreenOn = false }
    }
    val available = services.model != null ||
        !server?.options.isNullOrEmpty() ||
        controller.phase != VoicePhase.Idle ||
        controller.notice != null
    return state.takeIf { available }
}

@Composable
internal fun Modifier.voiceFocus(voice: VoiceComposerState?): Modifier {
    if (voice == null) return this
    val keyboard = LocalSoftwareKeyboardController.current
    // The field appears in the same frame that voice mode ends, so focus it afterwards.
    LaunchedEffect(voice.focusRequested) {
        if (voice.focusRequested) {
            voice.focusRequester.requestFocus()
            keyboard?.show()
            voice.focusRequested = false
        }
    }
    DisposableEffect(voice) { onDispose { voice.fieldFocused = false } }
    return focusRequester(voice.focusRequester).onFocusChanged { voice.fieldFocused = it.isFocused }
}

@Composable
private fun rememberMicrophonePermission(): suspend () -> Boolean {
    val context = LocalContext.current
    var result by remember { mutableStateOf<CompletableDeferred<Boolean>?>(null) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { result?.complete(it) }
    return remember(context, launcher) {
        {
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED ||
                CompletableDeferred<Boolean>().let {
                    result = it
                    launcher.launch(Manifest.permission.RECORD_AUDIO)
                    it.await()
                }
        }
    }
}
