@file:Suppress("MagicNumber") // Geometry and glyph transforms from iOS AssistantLaunchButton.

package dev.intentapp.android.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R

@Composable
internal fun IntentLauncherButton(
    progress: Float,
    open: Boolean,
    create: Boolean,
    createLabel: String = "Create",
    onClick: () -> Unit
) {
    val fraction = progress.coerceIn(0f, 1f)
    val size = if (create) (80 - 32 * fraction).dp else 48.dp
    Surface(
        onClick = onClick,
        modifier = Modifier.size(size).semantics {
            contentDescription = when {
                create -> if (open) "Close create menu" else createLabel
                open -> "Close app launcher"
                else -> "Open app launcher"
            }
        },
        shape = RoundedCornerShape(if (create) (40 - 20 * fraction).dp else 20.dp),
        color = if (!create) {
            MaterialTheme.colorScheme.surfaceContainerHighest
        } else {
            lerp(
                MaterialTheme.colorScheme.primary,
                MaterialTheme.colorScheme.surfaceContainerHighest,
                fraction
            )
        },
        contentColor = if (!create) {
            MaterialTheme.colorScheme.onSurface
        } else {
            lerp(
                MaterialTheme.colorScheme.onPrimary,
                MaterialTheme.colorScheme.onSurface,
                fraction
            )
        },
        shadowElevation = (10 * (1 - fraction)).dp
    ) {
        Box(contentAlignment = Alignment.Center) {
            val glyph = Modifier.size((22 + 2 * fraction).dp)
            Icon(
                painterResource(if (create) R.drawable.ic_add else R.drawable.ic_more),
                null,
                glyph.graphicsLayer {
                    rotationZ = 90 * fraction + if (create) 0f else 90f
                    scaleX = 1 - 0.4f * fraction
                    scaleY = scaleX
                    alpha = 1 - fraction
                }
            )
            Icon(
                painterResource(R.drawable.intent_close),
                null,
                glyph.graphicsLayer {
                    rotationZ = -90 * (1 - fraction)
                    scaleX = 0.6f + 0.4f * fraction
                    scaleY = scaleX
                    alpha = fraction
                }
            )
        }
    }
}
