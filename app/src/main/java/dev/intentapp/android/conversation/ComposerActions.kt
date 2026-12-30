package dev.intentapp.android.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.voice.VoiceComposerState

@Composable
internal fun ComposerStopAction(state: ConversationSendState, onStop: () -> Unit) {
    if (!state.running) return
    ComposerActionButton(label = "Stop", enabled = !state.stopping, onClick = onStop) {
        Box(
            Modifier.size(COMPOSER_STOP_SIZE)
                .background(MaterialTheme.colorScheme.onPrimary, RoundedCornerShape(4.dp))
        )
    }
}

@Composable
internal fun VoiceComposerState.DictateControl(hidden: Boolean) {
    if (showsBar || hidden) return
    IconButton(onClick = ::dictate) {
        Icon(painterResource(R.drawable.ic_audio), "Dictate")
    }
}

@Composable
internal fun ComposerSendAction(
    canSteer: Boolean,
    steerByDefault: Boolean,
    enabled: Boolean,
    onSend: () -> Unit,
    onAlternateSend: (() -> Unit)?
) {
    val willSteer = canSteer && steerByDefault
    val alternate = onAlternateSend.takeIf { canSteer }
    var showSendMenu by remember { mutableStateOf(false) }
    Box {
        ComposerActionButton(
            label = if (willSteer) "Steer" else "Send",
            enabled = enabled,
            onClick = onSend,
            onLongClick = alternate?.let { { showSendMenu = true } }
        ) {
            Icon(
                painterResource(R.drawable.ic_arrow_right),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onPrimary
            )
        }
        if (alternate != null) {
            DropdownMenu(
                expanded = showSendMenu,
                onDismissRequest = { showSendMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text(if (willSteer) "Queue message" else "Steer") },
                    onClick = {
                        showSendMenu = false
                        alternate()
                    },
                    enabled = enabled
                )
            }
        }
    }
}

// iOS WorkspaceComposerAction: 48x40dp lime tile with 16dp radius.
@Composable
private fun ComposerActionButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val interactionModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
            onLongClick = onLongClick
        )
    } else {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    }
    Box(
        Modifier
            .size(width = COMPOSER_ACTION_WIDTH, height = COMPOSER_ACTION_HEIGHT)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.primary)
            .alpha(if (enabled) 1f else COMPOSER_DISABLED_ALPHA)
            .then(interactionModifier)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

private val COMPOSER_ACTION_WIDTH = 48.dp
private val COMPOSER_ACTION_HEIGHT = 40.dp
private val COMPOSER_STOP_SIZE = 18.dp
private const val COMPOSER_DISABLED_ALPHA = 0.4f
