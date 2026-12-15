package dev.intentapp.android.workspaces

import androidx.compose.runtime.Composable
import dev.intentapp.android.R
import dev.intentapp.android.drawers.DrawerButtons
import dev.intentapp.android.navigation.ChromeAction

@Composable
internal fun workspaceListMenu(
    showArchived: Boolean,
    drawers: DrawerButtons?,
    toggleArchived: () -> Unit
): List<ChromeAction> = listOfNotNull(
    drawers?.let {
        ChromeAction(
            "Recent agents",
            icon = R.drawable.ic_message_list,
            run = it.history
        )
    },
    drawers?.let {
        ChromeAction(
            "Recent connections",
            icon = R.drawable.ic_connection_laptop,
            run = it.connections
        )
    },
    ChromeAction(
        if (showArchived) "Hide archived" else "Show archived",
        icon = R.drawable.ic_archive,
        run = toggleArchived
    )
)
