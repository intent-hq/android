package dev.intentapp.android.git

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentColors
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing

@Composable
internal fun GitRepositoryPicker(state: GitState, onSelect: (String?) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = IntentSpacing.medium),
        verticalArrangement = Arrangement.spacedBy(IntentSpacing.medium)
    ) {
        if (state.roots.isNotEmpty()) {
            RepositoryDropdown(
                state = state,
                expanded = expanded,
                onOpen = { expanded = true },
                onDismiss = { expanded = false },
                onSelect = onSelect
            )
        }
        val branch = state.status.branch ?: "No branch"
        Text(
            branch,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            color = IntentScreen.secondaryText,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        state.repositoryError?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (it == GIT_OFFLINE) IntentScreen.secondaryText else IntentScreen.error
            )
        }
    }
}

@Composable
private fun RepositoryDropdown(
    state: GitState,
    expanded: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onSelect: (String?) -> Unit
) {
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = RepoControlHeight)
                .clip(RoundedCornerShape(RepoControlRadius))
                .background(IntentScreen.surface)
                .semantics { contentDescription = "Repository" }
                .clickable(role = Role.DropdownList, onClick = onOpen)
                .padding(horizontal = RepoHorizontalPadding, vertical = IntentSpacing.row),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(IntentSpacing.medium)
        ) {
            Column(Modifier.weight(1f)) { RepositoryLabel(state.selectedRoot) }
            Icon(
                painterResource(R.drawable.ic_chevron_down),
                contentDescription = null,
                modifier = Modifier.size(RepoCheckSize),
                tint = IntentScreen.secondaryText
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            shape = RoundedCornerShape(RepoControlRadius),
            containerColor = IntentScreen.surface
        ) {
            DropdownMenuItem(
                text = { Text("Main repository", style = MaterialTheme.typography.bodyLarge) },
                trailingIcon = selectionCheck(state.selectedRoot == null),
                onClick = {
                    onDismiss()
                    onSelect(null)
                }
            )
            state.roots.forEach { root ->
                DropdownMenuItem(
                    text = { RepositoryLabel(root) },
                    trailingIcon = selectionCheck(state.selectedRoot?.id == root.id),
                    onClick = {
                        onDismiss()
                        onSelect(root.id)
                    }
                )
            }
        }
    }
}

private fun selectionCheck(selected: Boolean): (@Composable () -> Unit)? = if (selected) {
    {
        Icon(
            painterResource(R.drawable.ic_check),
            contentDescription = null,
            modifier = Modifier.size(RepoCheckSize),
            tint = IntentColors.statusComplete
        )
    }
} else {
    null
}

@Composable
private fun RepositoryLabel(root: dev.intent.core.protocol.models.GitRoot?) {
    Column {
        Text(
            root?.displayName ?: "Main repository",
            style = MaterialTheme.typography.titleSmall,
            color = IntentScreen.text
        )
        root?.let {
            Text(
                it.path,
                style = MaterialTheme.typography.bodySmall,
                color = IntentScreen.secondaryText
            )
        }
    }
}

private val RepoControlHeight = 48.dp
private val RepoControlRadius = 20.dp
private val RepoHorizontalPadding = 20.dp
private val RepoCheckSize = 16.dp
