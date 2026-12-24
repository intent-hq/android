package dev.intentapp.android.connection

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.session.SessionState
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentButton
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.navigation.CompactAppBar
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

/**
 * After a new pairing, the splash plays one full cycle. If the first session is still not
 * admitted, it fades to the current connection step with Retry and a way back to Connections.
 * Launch and saved-connection switches keep the splash, with a way back once they run long.
 */
@Composable
internal fun ConnectingScreen(
    state: ConnectionState,
    onRetry: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    var slow by rememberSaveable(state.activeId) { mutableStateOf(false) }
    val stuck = rememberStuck(state)
    BackHandler(state.newPairing || stuck, onBack = onBack)
    Crossfade(slow, modifier, animationSpec = tween(FADE_MILLIS), label = "connecting") {
        if (it) {
            SlowConnection(state, onRetry, onBack)
        } else {
            Box {
                LaunchSplash(Modifier.fillMaxSize(), onFirstCycle = { slow = state.newPairing })
                ConnectingBack(stuck && !state.newPairing, onBack)
            }
        }
    }
}

@Composable
internal fun ConnectingBack(visible: Boolean, onBack: () -> Unit, modifier: Modifier = Modifier) {
    AnimatedVisibility(visible, modifier, enter = fadeIn(), exit = fadeOut()) {
        CompositionLocalProvider(LocalContentColor provides IntentScreen.text) {
            CompactAppBar("", onBack = onBack)
        }
    }
}

/** True once a connection attempt has run long enough to need a way out. */
@Composable
internal fun rememberStuck(state: ConnectionState): Boolean {
    var stuck by remember(state.connectingSince) { mutableStateOf(false) }
    LaunchedEffect(state.connectingSince) {
        delay(STUCK_MILLIS)
        stuck = true
    }
    return stuck && state.connecting
}

@Composable
private fun SlowConnection(state: ConnectionState, onRetry: () -> Unit, onBack: () -> Unit) {
    val name = state.connections.firstOrNull { it.id == state.activeId }?.displayName
    Column(
        Modifier
            .fillMaxSize()
            .background(IntentScreen.canvas)
            .testTag("slow-connection")
    ) {
        CompactAppBar("", onBack = onBack)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewport = maxHeight
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = viewport)
                    .fillMaxWidth()
                    .padding(horizontal = IntentSpacing.page)
                    // Offsets the app bar so the block sits on the splash logo's center line.
                    .padding(bottom = 56.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    if (name == null) "Connecting" else "Connecting to $name",
                    Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(Modifier.size(IntentSpacing.page))
                val current = connectStep(state.phase)
                Column(verticalArrangement = Arrangement.spacedBy(IntentSpacing.row)) {
                    ConnectStep.entries.forEach { step ->
                        StepRow(
                            step,
                            current,
                            if (step == current) currentLabel(state) else step.title
                        )
                    }
                }
                Spacer(Modifier.size(IntentSpacing.content))
                Text(
                    "${elapsedLabel(state.connectingSince)} · Taking longer than usual",
                    style = MaterialTheme.typography.bodySmall,
                    color = IntentScreen.secondaryText
                )
                Spacer(Modifier.size(IntentSpacing.page))
                IntentButton(onClick = onRetry) { Text("Retry now") }
            }
        }
    }
}

@Composable
private fun StepRow(step: ConnectStep, current: ConnectStep, label: String) {
    val status = when {
        step.ordinal < current.ordinal -> "Done"
        step == current -> "Current"
        else -> "Pending"
    }
    Row(
        Modifier.clearAndSetSemantics { contentDescription = "$label, $status" },
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.row),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val icon = Modifier.size(STEP_ICON)
        when (status) {
            "Current" -> CircularProgressIndicator(
                icon.padding(3.dp),
                color = IntentScreen.text,
                strokeWidth = 2.dp
            )
            "Done" -> Icon(
                painterResource(R.drawable.ic_check_circle),
                null,
                icon,
                tint = IntentScreen.text
            )
            else -> Icon(
                painterResource(R.drawable.ic_waiting),
                null,
                icon,
                tint = IntentScreen.secondaryText
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = if (step == current) IntentScreen.text else IntentScreen.secondaryText
        )
    }
}

@Composable
private fun elapsedLabel(since: Long): String {
    var now by remember { mutableLongStateOf(System.nanoTime()) }
    LaunchedEffect(since) {
        while (true) {
            now = System.nanoTime()
            delay(TICK_MILLIS)
        }
    }
    val seconds = TimeUnit.NANOSECONDS.toSeconds((now - since).coerceAtLeast(0))
    return "%d:%02d".format(seconds / SECONDS_PER_MINUTE, seconds % SECONDS_PER_MINUTE)
}

internal enum class ConnectStep(val title: String) {
    Reach("Reach your computer"),
    Verify("Verify identity"),
    Open("Open workspaces")
}

internal fun connectStep(phase: SessionState?): ConnectStep = when (phase) {
    SessionState.HANDSHAKING -> ConnectStep.Verify
    SessionState.READY -> ConnectStep.Open
    else -> ConnectStep.Reach
}

private fun currentLabel(state: ConnectionState): String = when (connectStep(state.phase)) {
    ConnectStep.Reach -> when {
        state.phase == SessionState.DISCONNECTED -> "Waiting to retry…"
        state.attempt > 1 -> "Retrying (attempt ${state.attempt})…"
        else -> "Reaching your computer…"
    }
    ConnectStep.Verify -> "Verifying identity…"
    ConnectStep.Open -> "Opening workspaces…"
}

private const val STUCK_MILLIS = 3_000L
private const val FADE_MILLIS = 400
private const val TICK_MILLIS = 1_000L
private const val SECONDS_PER_MINUTE = 60
private val STEP_ICON = 20.dp
