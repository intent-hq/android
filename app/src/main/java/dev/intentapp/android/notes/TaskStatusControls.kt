package dev.intentapp.android.notes

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentColors
import dev.intentapp.android.design.IntentScreen

val checkboxStatuses = listOf("todo", "in-progress", "done")
val taskNoteStatuses = listOf(
    "not_started",
    "waiting",
    "discussion_needed",
    "blocked",
    "in_progress",
    "review_required",
    "complete",
    "cancelled"
)

@Composable
fun TaskStatusMenu(
    status: String,
    choices: List<String>,
    enabled: Boolean,
    onStatus: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AssistChip(
            onClick = { expanded = true },
            enabled = enabled,
            label = { Text(contextStatusLabel(status)) },
            shape = RoundedCornerShape(StatusChipRadius),
            colors = AssistChipDefaults.assistChipColors(
                containerColor = IntentScreen.surface,
                labelColor = IntentScreen.text
            )
        )
        DropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(StatusMenuRadius),
            containerColor = IntentScreen.surface
        ) {
            choices.forEach { choice ->
                DropdownMenuItem(
                    text = {
                        Text(
                            contextStatusLabel(choice),
                            style = MaterialTheme.typography.bodyLarge
                        )
                    },
                    trailingIcon = if (choice == status) {
                        {
                            Icon(
                                painterResource(R.drawable.ic_check),
                                contentDescription = null,
                                modifier = Modifier.size(StatusCheckSize),
                                tint = IntentColors.statusComplete
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        expanded = false
                        onStatus(choice)
                    }
                )
            }
        }
    }
}

private val StatusChipRadius = 12.dp
private val StatusMenuRadius = 20.dp
private val StatusCheckSize = 16.dp
