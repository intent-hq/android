package dev.intentapp.android.agents

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentColors
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.performSelectionTick

/** iOS SpecialistStepView / ProviderModelStepView: uppercase eyebrow over 20dp surface card. */
@Composable
internal fun AgentFormSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(SectionHeaderSpacing)) {
        Text(
            title.uppercase(),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.labelSmall,
            color = IntentScreen.secondaryText
        )
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(CardRadius))
                .background(IntentScreen.surface),
            content = content
        )
    }
}

@Composable
internal fun AgentNameField(value: String, onValueChange: (String) -> Unit, enabled: Boolean) {
    val style = MaterialTheme.typography.bodyLarge.copy(color = IntentScreen.text)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = RowMinHeight)
            .padding(horizontal = RowHorizontalPadding, vertical = FieldVerticalPadding)
            .semantics { contentDescription = "Agent name" },
        enabled = enabled,
        singleLine = true,
        textStyle = style,
        cursorBrush = SolidColor(IntentScreen.text),
        decorationBox = { field ->
            Box(contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) {
                    Text("Agent name", style = style, color = IntentScreen.secondaryText)
                }
                field()
            }
        }
    )
}

@Suppress("LongParameterList") // Choice label, optional subtitle/avatar, selection, and divider.
@Composable
internal fun AgentCreationChoice(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    showsDivider: Boolean = false,
    onClick: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = RowMinHeight)
                .clickable(enabled = enabled, role = Role.Button) {
                    if (!selected) haptics.performSelectionTick()
                    onClick()
                }
                .semantics { this.selected = selected }
                .alpha(if (enabled) 1f else DISABLED_ALPHA)
                .padding(horizontal = RowHorizontalPadding, vertical = RowVerticalPadding),
            horizontalArrangement = Arrangement.spacedBy(IntentSpacing.content),
            verticalAlignment = Alignment.CenterVertically
        ) {
            leading?.invoke()
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(IntentSpacing.small)
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.titleSmall,
                    color = IntentScreen.text,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = IntentScreen.secondaryText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (selected) {
                Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(CheckIconSize),
                    tint = IntentColors.statusComplete
                )
            }
        }
        if (showsDivider) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

@Composable
internal fun AgentCardMessage(text: String, isError: Boolean = false) {
    Text(
        text,
        modifier = Modifier.padding(
            horizontal = RowHorizontalPadding,
            vertical = RowVerticalPadding
        ),
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) IntentScreen.error else IntentScreen.secondaryText
    )
}

private val CardRadius = 20.dp
private val SectionHeaderSpacing = 12.dp
private val RowMinHeight = 56.dp
private val RowHorizontalPadding = 20.dp
private val RowVerticalPadding = 14.dp
private val FieldVerticalPadding = 16.dp
private val CheckIconSize = 18.dp
private const val DISABLED_ALPHA = 0.4f
