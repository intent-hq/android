package dev.intentapp.android.workspaces

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.models.Workspace
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing

internal enum class WorkspacePrKind(val label: String) {
    Open("Open"),
    Draft("Draft"),
    Merged("Merged"),
    Closed("Closed")
}

internal data class WorkspacePrBadge(val number: Long, val kind: WorkspacePrKind)

internal fun workspacePrBadge(workspace: Workspace): WorkspacePrBadge? {
    val number = workspace.prNumber?.takeIf { it > 0 } ?: return null
    val status = workspace.prStatus?.trim()?.lowercase()
    val kind = when {
        status == "merged" || workspace.displayStatus == "pr_merged" -> WorkspacePrKind.Merged
        status == "closed" -> WorkspacePrKind.Closed
        status == "draft" -> WorkspacePrKind.Draft
        else -> WorkspacePrKind.Open
    }
    return WorkspacePrBadge(number, kind)
}

@Composable
internal fun WorkspacePrPill(badge: WorkspacePrBadge) {
    val icon = when (badge.kind) {
        WorkspacePrKind.Open -> R.drawable.ic_pr_open
        WorkspacePrKind.Draft -> R.drawable.ic_pr_draft
        WorkspacePrKind.Merged -> R.drawable.ic_pr_merged
        WorkspacePrKind.Closed -> R.drawable.ic_pr_closed
    }
    Surface(
        color = Color.Transparent,
        contentColor = IntentScreen.secondaryText,
        shape = CircleShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = "${badge.kind.label} pull request #${badge.number}"
        }
    ) {
        Row(
            Modifier
                .heightIn(min = PR_PILL_MIN_HEIGHT)
                .padding(
                    horizontal = PR_PILL_HORIZONTAL_PADDING,
                    vertical = PR_PILL_VERTICAL_PADDING
                ),
            horizontalArrangement = Arrangement.spacedBy(IntentSpacing.small),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(PR_PILL_ICON_SIZE),
                tint = IntentScreen.secondaryText
            )
            Text(
                "#${badge.number}",
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
internal fun WorkspaceArchivedPill() {
    Surface(
        color = Color.Transparent,
        contentColor = IntentScreen.secondaryText,
        shape = CircleShape,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Text(
            "Archived",
            modifier = Modifier
                .heightIn(min = PR_PILL_MIN_HEIGHT)
                .padding(
                    horizontal = PR_PILL_HORIZONTAL_PADDING,
                    vertical = PR_PILL_VERTICAL_PADDING
                ),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false
        )
    }
}

private val PR_PILL_ICON_SIZE = 12.dp
private val PR_PILL_MIN_HEIGHT = 20.dp
private val PR_PILL_HORIZONTAL_PADDING = 8.dp
private val PR_PILL_VERTICAL_PADDING = 2.dp
