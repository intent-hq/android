package dev.intentapp.android.terminals

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.intentapp.android.R

/** iOS TerminalKeyBar: modifier, punctuation, keyboard and arrow capsules above the keyboard. */
@OptIn(ExperimentalLayoutApi::class)
@Suppress("LongParameterList")
@Composable
internal fun TerminalKeyBar(
    canvas: TerminalCanvas,
    enabled: Boolean,
    control: Boolean,
    onControl: () -> Unit,
    arrows: Boolean,
    onArrows: () -> Unit
) {
    val keyboardVisible = WindowInsets.isImeVisible
    Column(
        Modifier.padding(GROUP_SPACING).testTag("terminal-key-bar"),
        verticalArrangement = Arrangement.spacedBy(GROUP_SPACING),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (arrows) {
            KeyGroup(Modifier.testTag("terminal-arrow-keys"), Arrangement.spacedBy(GROUP_SPACING)) {
                listOf(
                    Triple(R.drawable.ic_arrow_left, "Left Arrow", 'D'),
                    Triple(R.drawable.ic_arrow_up, "Up Arrow", 'A'),
                    Triple(R.drawable.ic_arrow_down, "Down Arrow", 'B'),
                    Triple(R.drawable.ic_arrow_right, "Right Arrow", 'C')
                ).forEach { (icon, label, code) ->
                    IconKey(icon, label, enabled, iconSize = ARROW_ICON) { canvas.arrow(code) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(GROUP_SPACING)) {
            KeyGroup {
                TextKey("esc", "Escape", enabled) { canvas.input("\u001b") }
                TextKey("ctrl", "Control", enabled, selected = control, onClick = onControl)
                TextKey("tab", "Tab", enabled) { canvas.input("\t") }
            }
            KeyGroup(Modifier.weight(1f)) {
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    listOf("~", "|", "/", "-", "_", "$").forEach { symbol ->
                        TextKey(symbol, symbol, enabled) { canvas.input(symbol) }
                    }
                }
            }
            KeyGroup(inset = 0.dp) {
                IconKey(
                    if (keyboardVisible) R.drawable.ic_keyboard_hide else R.drawable.ic_keyboard,
                    if (keyboardVisible) "Hide keyboard" else "Show keyboard",
                    enabled || keyboardVisible,
                    onClick = canvas::toggleKeyboard
                )
            }
            KeyGroup(inset = 0.dp) {
                IconKey(
                    R.drawable.ic_dpad,
                    "Arrow keys",
                    true,
                    selected = arrows,
                    state = if (arrows) "Expanded" else "Collapsed",
                    onClick = onArrows
                )
            }
        }
    }
}

@Composable
private fun KeyGroup(
    modifier: Modifier = Modifier,
    arrangement: Arrangement.Horizontal = Arrangement.spacedBy(KEY_SPACING),
    inset: androidx.compose.ui.unit.Dp = GROUP_INSET,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier.clip(CircleShape)
            .background(Color.White.copy(alpha = CONTROL_FILL), CircleShape)
            .border(1.dp, Color.White.copy(alpha = CONTROL_BORDER), CircleShape)
            .padding(horizontal = inset),
        horizontalArrangement = arrangement,
        content = content
    )
}

@Composable
private fun TextKey(
    text: String,
    label: String,
    enabled: Boolean,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    Key(
        label,
        enabled,
        selected,
        state = if (label == "Control") if (selected) "On" else "Off" else null,
        width = KEY_WIDTH,
        onClick = onClick
    ) { color ->
        Text(text, color = color, style = KeyText)
    }
}

@Suppress("LongParameterList")
@Composable
private fun IconKey(
    @DrawableRes icon: Int,
    label: String,
    enabled: Boolean,
    selected: Boolean = false,
    state: String? = null,
    iconSize: androidx.compose.ui.unit.Dp = ICON_SIZE,
    onClick: () -> Unit
) {
    Key(label, enabled, selected, state, width = CONTROL_SIZE, onClick = onClick) { color ->
        Icon(painterResource(icon), null, Modifier.size(iconSize), tint = color)
    }
}

@Suppress("LongParameterList")
@Composable
private fun Key(
    label: String,
    enabled: Boolean,
    selected: Boolean,
    state: String?,
    width: androidx.compose.ui.unit.Dp,
    onClick: () -> Unit,
    content: @Composable (Color) -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill = when {
        pressed -> Color.White.copy(alpha = SELECTED_FILL)
        selected && label == "Control" -> TerminalAppearance.accent.copy(alpha = SELECTED_FILL)
        else -> Color.Transparent
    }
    val color = when {
        !enabled -> TerminalAppearance.muted
        selected -> TerminalAppearance.accent
        else -> Color.White
    }
    Box(
        Modifier.size(width, CONTROL_SIZE)
            .clip(CircleShape)
            .background(fill, CircleShape)
            .focusProperties { canFocus = false }
            .clickable(interaction, null, enabled, role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                state?.let { stateDescription = it }
            },
        contentAlignment = Alignment.Center
    ) { content(color) }
}

private val KeyText = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Medium,
    fontSize = 15.sp
)
private val CONTROL_SIZE = 46.dp
private val KEY_WIDTH = 42.dp
private val KEY_SPACING = 2.dp
private val GROUP_SPACING = 8.dp
private val GROUP_INSET = 4.dp
private val ICON_SIZE = 22.dp
private val ARROW_ICON = 15.dp
private const val CONTROL_FILL = 0.10f
private const val CONTROL_BORDER = 0.12f
private const val SELECTED_FILL = 0.20f
