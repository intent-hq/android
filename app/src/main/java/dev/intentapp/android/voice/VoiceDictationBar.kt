package dev.intentapp.android.voice

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton
import kotlin.math.roundToInt

/** iOS VoiceDictationBar: a round control beside one wide pill for the current phase. */
@Composable
fun VoiceDictationBar(state: VoiceComposerState, onStopResponse: (() -> Unit)?) {
    val voice = state.controller
    Column(Modifier.fillMaxWidth().padding(IntentSpacing.medium)) {
        voice.notice?.takeUnless { voice.isBusy }?.let { NoticeRow(it) }
        Row(horizontalArrangement = Arrangement.spacedBy(IntentSpacing.medium)) {
            if (voice.holdsRecording) {
                CircleButton(R.drawable.intent_close, "Discard recording", voice::cancel)
            } else {
                CircleButton(R.drawable.ic_keyboard_input, "Use keyboard", state::useKeyboard)
            }
            MainControl(state)
            onStopResponse?.let {
                CircleButton(R.drawable.ic_stop_fill, "Stop response", it)
            }
        }
    }
    when (voice.phase) {
        VoicePhase.ChoosingEngine -> VoiceEngineSheet(
            voice.services.model,
            voice.router.server?.options.orEmpty(),
            state::choose,
            voice::dismissQuestion
        )
        VoicePhase.ConfirmingDownload ->
            DownloadConsent({ state.choose(VoiceEngine.OnDevice) }, voice::dismissQuestion)
        else -> Unit
    }
}

@Composable
private fun RowScope.MainControl(state: VoiceComposerState) {
    val voice = state.controller
    val engine = voice.services.engine.value
    val model = voice.services.model.takeIf { engine == null || engine == VoiceEngine.OnDevice }
    when (val phase = voice.phase) {
        VoicePhase.ChoosingEngine, VoicePhase.ConfirmingDownload, VoicePhase.Idle ->
            when (val installation = model?.state) {
                is VoiceModelState.Installing ->
                    InstallPill(installation.fraction, model::cancelInstall)
                VoiceModelState.Failed ->
                    ActionPill("Retry download", R.drawable.ic_clockwise_arrow, state::talk)
                else -> ActionPill("Talk", R.drawable.ic_audio, state::talk)
            }
        VoicePhase.Starting -> StatusPill("Starting…")
        is VoicePhase.Recording -> RecordingPill(phase.startedAt, voice.levels, state::stop)
        VoicePhase.Transcribing -> StatusPill("Transcribing…")
        is VoicePhase.TranscriptionFailed ->
            ActionPill("Try again", R.drawable.ic_clockwise_arrow, voice::retry)
    }
}

@Composable
private fun DownloadConsent(onConfirm: () -> Unit, onDecline: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDecline,
        title = { Text("Download voice model?") },
        text = {
            Text(
                "Dictation runs on this device, so your voice never leaves it. " +
                    "The English model is a one-time download of about 660 MB."
            )
        },
        confirmButton = { IntentTextButton(onClick = onConfirm) { Text("Download") } },
        dismissButton = { IntentTextButton(onClick = onDecline) { Text("Not Now") } }
    )
}

@Composable
private fun NoticeRow(notice: VoiceNotice) {
    val context = LocalContext.current
    val denied = notice == VoiceNotice.MicrophoneDenied
    val text = when (notice) {
        VoiceNotice.MicrophoneDenied -> buildAnnotatedString {
            append("Microphone access is off. ")
            withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) {
                append("Open Settings")
            }
        }
        VoiceNotice.EngineUnavailable -> buildAnnotatedString {
            append("This voice model isn’t set up on this server. Choose another in Settings.")
        }
        VoiceNotice.NoSpeech -> buildAnnotatedString { append("No speech heard.") }
        VoiceNotice.RecordingFailed -> buildAnnotatedString {
            append("Recording couldn’t start. Another app might be using the microphone.")
        }
    }
    Text(
        text,
        Modifier
            .fillMaxWidth()
            .clickable(enabled = denied, role = Role.Button) {
                context.startActivity(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null)
                    )
                )
            }
            .semantics { liveRegion = LiveRegionMode.Polite }
            .heightIn(min = 48.dp)
            .wrapContentHeight()
            .padding(horizontal = IntentSpacing.content),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
internal fun RowScope.Pill(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.background,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        Modifier
            .weight(1f)
            .height(CONTROL_SIZE)
            .clip(CircleShape)
            .background(color)
            .then(modifier)
            .padding(horizontal = IntentSpacing.content),
        horizontalArrangement = Arrangement.spacedBy(CONTENT_SPACING, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
private fun RowScope.ActionPill(title: String, icon: Int, onClick: () -> Unit) {
    Pill(Modifier.clickable(role = Role.Button, onClick = onClick)) {
        Icon(painterResource(icon), null, Modifier.size(24.dp))
        Text(title, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun RowScope.StatusPill(title: String) {
    Pill(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        CircularProgressIndicator(
            Modifier.size(20.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            strokeWidth = 2.dp
        )
        Text(title, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun RowScope.InstallPill(fraction: Double, onCancel: () -> Unit) {
    val progress by animateFloatAsState(fraction.toFloat(), label = "download")
    val fill = MaterialTheme.colorScheme.onSurface.copy(alpha = PROGRESS_ALPHA)
    Pill(Modifier.drawBehind { drawRect(fill, size = Size(size.width * progress, size.height)) }) {
        Text(
            if (fraction < 1) "Downloading ${(fraction * PERCENT).roundToInt()}%" else "Preparing…",
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum")
        )
        Box(
            Modifier
                .size(48.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onCancel)
                .semantics { contentDescription = "Cancel download" },
            contentAlignment = Alignment.Center
        ) {
            Icon(painterResource(R.drawable.intent_close), null, Modifier.size(16.dp))
        }
    }
}

@Composable
private fun CircleButton(icon: Int, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(CONTROL_SIZE)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.background)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        Icon(painterResource(icon), null, Modifier.size(24.dp))
    }
}

// iOS Conversation.Design.Voice geometry.
private val CONTROL_SIZE = 56.dp
private val CONTENT_SPACING = 10.dp
private const val PROGRESS_ALPHA = 0.12f
private const val PERCENT = 100
