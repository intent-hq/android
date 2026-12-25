package dev.intentapp.android.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.errors.TurnFailureCategory
import dev.intent.core.protocol.errors.TurnFailureSummary
import dev.intentapp.android.R
import dev.intentapp.android.design.DisclosureLabel
import dev.intentapp.android.design.IntentColors
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing

/** iOS TurnFailureNoticeView: what went wrong, with the original error on demand. */
@Composable
internal fun TurnFailureCard(id: String, details: String, modifier: Modifier = Modifier) {
    val summary = remember(details) { TurnFailureSummary(details) }
    val tint = if (summary.category == TurnFailureCategory.UsageLimit) {
        IntentColors.statusAttention
    } else {
        IntentScreen.error
    }
    var expanded by rememberSaveable(id) { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.medium
    Row(
        modifier
            .fillMaxWidth()
            .testTag("turn-failure")
            .clip(shape)
            .background(tint.copy(alpha = SURFACE_ALPHA))
            .border(1.dp, tint.copy(alpha = BORDER_ALPHA), shape)
            .padding(horizontal = IntentSpacing.page, vertical = IntentSpacing.row),
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.medium)
    ) {
        Icon(
            painterResource(R.drawable.ic_close_circle),
            null,
            Modifier.padding(top = 1.dp).size(18.dp),
            tint = tint
        )
        Column(verticalArrangement = Arrangement.spacedBy(IntentSpacing.small)) {
            Text(
                summary.category.title,
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall,
                color = IntentScreen.text
            )
            summary.message?.let { FailureMessage(it, summary.link) }
            if (details.isNotBlank()) {
                DisclosureLabel(
                    "Details",
                    expanded,
                    MaterialTheme.typography.bodySmall,
                    IntentScreen.secondaryText,
                    Modifier.clickable { expanded = !expanded }.heightIn(min = ACTION_HEIGHT)
                )
                if (expanded) FailureDetails(details)
            }
        }
    }
}

@Composable
private fun FailureMessage(message: String, link: String?) {
    val start = link?.let(message::indexOf) ?: -1
    SelectionContainer {
        Text(
            buildAnnotatedString {
                if (link == null || start < 0) {
                    append(message)
                } else {
                    append(message.substring(0, start))
                    val style =
                        TextLinkStyles(SpanStyle(textDecoration = TextDecoration.Underline))
                    withLink(LinkAnnotation.Url(link, style)) { append(link) }
                    append(message.substring(start + link.length))
                }
            },
            style = MaterialTheme.typography.bodyMedium,
            color = IntentScreen.text
        )
    }
}

@Suppress("DEPRECATION") // Same clipboard API as existing connection details.
@Composable
private fun FailureDetails(details: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(details) { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(IntentScreen.text.copy(alpha = DETAILS_ALPHA))
            .padding(horizontal = IntentSpacing.row)
            .padding(top = IntentSpacing.row)
    ) {
        SelectionContainer {
            Text(
                details,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = IntentScreen.text
            )
        }
        Row(
            Modifier.clickable {
                clipboard.setText(AnnotatedString(details))
                copied = true
            }.heightIn(min = ACTION_HEIGHT),
            horizontalArrangement = Arrangement.spacedBy(IntentSpacing.small),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painterResource(if (copied) R.drawable.ic_check else R.drawable.ic_copy),
                null,
                Modifier.size(14.dp),
                tint = IntentScreen.secondaryText
            )
            Text(
                if (copied) "Copied" else "Copy",
                style = MaterialTheme.typography.labelSmall,
                color = IntentScreen.secondaryText
            )
        }
    }
}

private const val SURFACE_ALPHA = 0.1f
private const val BORDER_ALPHA = 0.3f
private const val DETAILS_ALPHA = 0.06f
private val ACTION_HEIGHT = 48.dp
