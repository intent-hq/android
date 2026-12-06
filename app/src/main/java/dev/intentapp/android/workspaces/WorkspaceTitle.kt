package dev.intentapp.android.workspaces

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import dev.intentapp.android.design.IntentScreen
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.delay

internal const val NEW_WORKSPACE_TITLE = "New Workspace"

internal fun isUntitledWorkspace(title: String?): Boolean = title.isNullOrBlank()

internal fun workspaceDisplayTitle(title: String?): String =
    title?.trim()?.takeIf { it.isNotEmpty() } ?: NEW_WORKSPACE_TITLE

/** Mirrors iOS WorkspaceTitleShimmerLifetime: 60 s from the earlier of creation or first display. */
internal class WorkspaceTitleShimmerLifetime(
    createdAt: String?,
    firstShownAt: Instant = Instant.now()
) {
    val deadline: Instant

    init {
        val created = createdAt?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            runCatching { Instant.parse(raw) }.getOrNull()
        } ?: firstShownAt
        val anchor = if (created.isBefore(firstShownAt)) created else firstShownAt
        deadline = anchor.plus(SHIMMER_TIMEOUT)
    }

    fun remainingMs(now: Instant = Instant.now()): Long =
        Duration.between(now, deadline).toMillis().coerceAtLeast(0L)
}

/** Displays a workspace title, or a muted shimmering New Workspace placeholder until renamed. */
@Suppress("LongParameterList")
@Composable
internal fun WorkspaceTitleText(
    title: String?,
    createdAt: String?,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip
) {
    if (!isUntitledWorkspace(title)) {
        Text(
            title!!.trim(),
            modifier = modifier,
            style = style,
            maxLines = maxLines,
            overflow = overflow
        )
    } else {
        UntitledWorkspaceTitle(createdAt, style, modifier, maxLines, overflow)
    }
}

@Composable
private fun UntitledWorkspaceTitle(
    createdAt: String?,
    style: TextStyle,
    modifier: Modifier,
    maxLines: Int,
    overflow: TextOverflow
) {
    val context = LocalContext.current
    val reduceMotion = remember(context) {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }
    val lifetime = remember(createdAt) { WorkspaceTitleShimmerLifetime(createdAt) }
    var active by remember(lifetime) { mutableStateOf(lifetime.remainingMs() > 0L) }
    LaunchedEffect(lifetime) {
        val remaining = lifetime.remainingMs()
        if (remaining > 0L) delay(remaining)
        active = false
    }
    val base = IntentScreen.secondaryText.copy(alpha = SHIMMER_BASE_ALPHA)
    val peak = lerp(IntentScreen.secondaryText, IntentScreen.text, SHIMMER_PEAK_BLEND)
    val textStyle = if (active && !reduceMotion) {
        val progress by rememberShimmerProgress()
        style.copy(brush = shimmerBrush(progress, base, peak))
    } else {
        style.copy(color = base)
    }
    Text(
        NEW_WORKSPACE_TITLE,
        modifier = modifier,
        style = textStyle,
        maxLines = maxLines,
        overflow = overflow
    )
}

@Composable
private fun rememberShimmerProgress() = rememberInfiniteTransition(
    label = "Workspace title shimmer"
).animateFloat(
    initialValue = 0f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
        animation = keyframes {
            durationMillis = SHIMMER_DURATION_MS
            0f at 0 using LinearEasing
            1f at SHIMMER_SWEEP_MS using LinearEasing
            1f at SHIMMER_DURATION_MS
        }
    ),
    label = "Workspace title shimmer progress"
)

private fun shimmerBrush(progress: Float, base: Color, peak: Color): Brush =
    object : ShaderBrush() {
        override fun createShader(size: Size): Shader {
            val width = size.width.coerceAtLeast(1f)
            val band = width * SHIMMER_BAND_FRACTION
            val center = -band + (width + band * 2f) * progress
            return LinearGradientShader(
                from = Offset(center - band, 0f),
                to = Offset(center + band, 0f),
                colors = listOf(base, peak, base),
                colorStops = listOf(0f, SHIMMER_MID_STOP, 1f),
                tileMode = TileMode.Clamp
            )
        }
    }

private const val SHIMMER_TIMEOUT_SECONDS = 60L
private val SHIMMER_TIMEOUT: Duration = Duration.ofSeconds(SHIMMER_TIMEOUT_SECONDS)
private const val SHIMMER_DURATION_MS = 4_000
private const val SHIMMER_SWEEP_MS = 3_200
private const val SHIMMER_BASE_ALPHA = 0.58f
private const val SHIMMER_PEAK_BLEND = 0.45f
private const val SHIMMER_BAND_FRACTION = 0.5f
private const val SHIMMER_MID_STOP = 0.5f
