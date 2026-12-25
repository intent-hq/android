package dev.intentapp.android.conversation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.models.ContentBlock
import dev.intent.core.protocol.models.ConversationMessage
import dev.intentapp.android.design.DisclosureLabel
import dev.intentapp.android.design.IntentScreen

@Composable
internal fun TranscriptSectionContent(
    section: TranscriptSection,
    last: Boolean,
    hydrating: Set<String>,
    onHydrate: (ContentBlock) -> Unit
) {
    var expandedOverride by androidx.compose.runtime.saveable.rememberSaveable(section.id) {
        mutableStateOf<Boolean?>(null)
    }
    val expanded = expandedOverride ?: last
    Column(verticalArrangement = Arrangement.spacedBy(MESSAGE_BLOCK_SPACING)) {
        section.name?.let { name ->
            DisclosureLabel(
                name,
                expanded,
                style = MaterialTheme.typography.labelLarge,
                color = if (expanded) IntentScreen.text else IntentScreen.secondaryText,
                modifier = Modifier.clickable {
                    expandedOverride = !expanded
                }.padding(vertical = 6.dp)
            )
        }
        if (section.name != null && !expanded) {
            section.blocks.firstNotNullOfOrNull { block ->
                block.text?.trim()?.takeIf { block.type == "text" && it.isNotEmpty() }
            }?.let { preview ->
                Text(
                    preview,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = IntentScreen.secondaryText
                )
            }
        }
        if (section.name == null || expanded) {
            Column(Modifier.padding(start = if (section.name == null) 0.dp else 12.dp)) {
                TranscriptSectionBlocks(section.blocks, hydrating, onHydrate)
            }
        }
    }
}

internal val LocalCollapseIntermediateOutput = staticCompositionLocalOf { true }

@Composable
internal fun TranscriptSections(
    message: ConversationMessage,
    sections: List<TranscriptSection>,
    hydrating: Set<String>,
    onHydrate: (String, String) -> Unit
) {
    val collapse = LocalCollapseIntermediateOutput.current
    val duration = LocalTurnDurationMs.current
    val fold = remember(message, sections, collapse, duration) {
        if (collapse) transcriptTurnFold(message, sections, duration) else null
    }
    var expanded by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    sections.forEachIndexed { index, section ->
        androidx.compose.runtime.key(section.id) {
            val hidden = fold != null && section.id in fold.hiddenIds
            if (fold != null && section.id == fold.hiddenIds.first()) {
                CompactDisclosure(fold.label, expanded) { expanded = !expanded }
            }
            if (!hidden || expanded) {
                androidx.compose.runtime.CompositionLocalProvider(
                    dev.intentapp.android.assistant.LocalProposalMessage provides message.id
                ) {
                    TranscriptSectionContent(
                        section,
                        sections.drop(index + 1).all { it.name == null && it.isWork() },
                        hydrating
                    ) { block ->
                        block.id?.let { onHydrate(message.id, it) }
                    }
                }
            }
        }
    }
}
