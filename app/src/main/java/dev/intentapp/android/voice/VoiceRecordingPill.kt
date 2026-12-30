package dev.intentapp.android.voice

import android.os.SystemClock
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun RowScope.RecordingPill(startedAt: Long, levels: List<Double>, onStop: () -> Unit) {
    val content = MaterialTheme.colorScheme.onPrimary
    val seconds by produceState(0L, startedAt) {
        while (true) {
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            value = elapsed / MILLIS_PER_SECOND
            delay(MILLIS_PER_SECOND - elapsed % MILLIS_PER_SECOND)
        }
    }
    Pill(
        // The timer and bars change constantly, so TalkBack reads one stable label.
        Modifier.clickable(onClick = onStop).clearAndSetSemantics {
            contentDescription = "Stop recording"
            role = Role.Button
            onClick {
                onStop()
                true
            }
        },
        MaterialTheme.colorScheme.primary
    ) {
        Box(Modifier.size(STOP_SIZE).background(content, RoundedCornerShape(4.dp)))
        Text(
            "%d:%02d".format(seconds / SECONDS_PER_MINUTE, seconds % SECONDS_PER_MINUTE),
            color = content,
            style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum")
        )
        LevelMeter(levels, content)
    }
}

@Composable
private fun LevelMeter(levels: List<Double>, color: Color) {
    val missing = VoiceDictationController.LEVEL_COUNT - levels.size
    Row(
        Modifier.height(LEVEL_MAXIMUM),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(VoiceDictationController.LEVEL_COUNT) { index ->
            val level = levels.getOrElse(index - missing) { 0.0 }.toFloat()
            val height by animateDpAsState(
                LEVEL_MINIMUM + (LEVEL_MAXIMUM - LEVEL_MINIMUM) * level,
                tween(LEVEL_ANIMATION_MILLIS, easing = LinearEasing),
                label = "level"
            )
            Box(Modifier.width(3.dp).height(height).background(color, CircleShape))
        }
    }
}

// iOS Conversation.Design.Voice geometry.
private val STOP_SIZE = 18.dp
private val LEVEL_MINIMUM = 3.dp
private val LEVEL_MAXIMUM = 26.dp
private const val LEVEL_ANIMATION_MILLIS = 100
private const val MILLIS_PER_SECOND = 1_000L
private const val SECONDS_PER_MINUTE = 60
