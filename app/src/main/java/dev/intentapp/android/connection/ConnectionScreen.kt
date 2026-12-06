package dev.intentapp.android.connection

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentColors
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton as TextButton

@Composable
fun ConnectionScreen(
    state: ConnectionState,
    onSelect: (String) -> Unit,
    onForget: (String) -> Unit,
    onAdd: () -> Unit,
    modifier: Modifier = Modifier
) {
    var forgetId by rememberSaveable { mutableStateOf<String?>(null) }
    var detailsId by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(
        modifier.fillMaxSize().background(IntentScreen.canvas),
        contentPadding = IntentScreen.pageInsets,
        verticalArrangement = Arrangement.spacedBy(ConnectionCardSpacing)
    ) {
        if (state.connections.isEmpty()) {
            item(key = "connections.empty") {
                Text(
                    "No saved connections. Add a connection below to get started.",
                    modifier = Modifier.fillMaxWidth().padding(vertical = IntentSpacing.page),
                    style = MaterialTheme.typography.bodyMedium,
                    color = IntentScreen.secondaryText,
                    textAlign = TextAlign.Center
                )
            }
        } else {
            items(state.connections, key = { it.id }) { connection ->
                SavedConnectionCard(
                    connection = connection,
                    state = state,
                    onSelect = { onSelect(connection.id) },
                    onDetails = { detailsId = connection.id },
                    onForget = { forgetId = connection.id }
                )
            }
        }
        item(key = "connections.add") {
            Column {
                Spacer(Modifier.height(IntentSpacing.row))
                SettingsSection("New connection") {
                    AddConnectionRow(enabled = !state.busy, onClick = onAdd)
                }
            }
        }
    }
    state.connections.firstOrNull { it.id == detailsId }?.let { connection ->
        ConnectionDetails(connection, state) { detailsId = null }
    }
    state.connections.firstOrNull { it.id == forgetId }?.let { connection ->
        ForgetConnectionDialog(
            connection = connection,
            onConfirm = {
                forgetId = null
                onForget(connection.id)
            },
            onDismiss = { forgetId = null }
        )
    }
}

/** iOS SavedConnectionCard: tappable 20dp surface card with laptop icon, status dot, and menu. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SavedConnectionCard(
    connection: SavedConnection,
    state: ConnectionState,
    onSelect: () -> Unit,
    onDetails: () -> Unit,
    onForget: () -> Unit
) {
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    val active = state.activeId == connection.id
    val connected = active && state.status == "Connected"
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = ConnectionCardMinHeight)
            .clip(RoundedCornerShape(ConnectionCardRadius))
            .background(IntentScreen.surface)
            .combinedClickable(
                enabled = !state.busy,
                role = Role.Button,
                onClick = onSelect,
                onLongClick = { menuOpen = true }
            )
            .padding(
                start = ConnectionCardPadding,
                end = IntentSpacing.medium,
                top = IntentSpacing.content,
                bottom = IntentSpacing.content
            ),
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.content),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painterResource(R.drawable.ic_connection_laptop),
            contentDescription = null,
            modifier = Modifier.size(ConnectionIconSize),
            tint = IntentScreen.text
        )
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(IntentSpacing.small)
        ) {
            Text(
                connection.displayName,
                style = MaterialTheme.typography.titleSmall,
                color = IntentScreen.text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            ConnectionMetadataLine(connection, state, active, connected)
            ConnectionPathBadge(state, connection.id)
        }
        ConnectionOverflowMenu(
            displayName = connection.displayName,
            expanded = menuOpen,
            onOpen = { menuOpen = true },
            onDismiss = { menuOpen = false },
            onDetails = onDetails,
            onForget = onForget
        )
    }
}

@Composable
private fun ConnectionMetadataLine(
    connection: SavedConnection,
    state: ConnectionState,
    active: Boolean,
    connected: Boolean
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.medium),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (active) {
            val statusColor = if (connected) {
                IntentColors.statusComplete
            } else {
                IntentScreen.secondaryText
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(StatusDotSpacing),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(StatusDotSize).background(statusColor, CircleShape))
                Text(
                    connectionStatus(connection.id, state),
                    style = MaterialTheme.typography.bodySmall,
                    color = statusColor,
                    maxLines = 1
                )
            }
            Box(
                Modifier
                    .size(width = 1.dp, height = MetadataDividerHeight)
                    .background(MaterialTheme.colorScheme.outlineVariant)
            )
        }
        Text(
            connection.displayAddress,
            style = MaterialTheme.typography.bodySmall,
            color = IntentScreen.secondaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Suppress("LongParameterList") // Menu label, expansion state, and action callbacks.
@Composable
private fun ConnectionOverflowMenu(
    displayName: String,
    expanded: Boolean,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
    onDetails: () -> Unit,
    onForget: () -> Unit
) {
    Box {
        Box(
            Modifier
                .size(OverflowButtonSize)
                .clip(RoundedCornerShape(OverflowButtonRadius))
                .clickable(role = Role.Button, onClick = onOpen)
                .semantics { contentDescription = "Manage $displayName" },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painterResource(R.drawable.ic_more),
                contentDescription = null,
                modifier = Modifier.size(ConnectionIconSize),
                tint = IntentScreen.secondaryText
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = onDismiss,
            shape = RoundedCornerShape(ConnectionCardRadius),
            containerColor = IntentScreen.surface
        ) {
            ConnectionMenuAction("Connection details", R.drawable.ic_connection) {
                onDismiss()
                onDetails()
            }
            ConnectionMenuAction(
                "Forget connection",
                R.drawable.ic_delete,
                destructive = true
            ) {
                onDismiss()
                onForget()
            }
        }
    }
}

@Composable
private fun ConnectionMenuAction(
    label: String,
    icon: Int,
    destructive: Boolean = false,
    onClick: () -> Unit
) {
    val color = if (destructive) IntentScreen.error else IntentScreen.text
    DropdownMenuItem(
        text = { Text(label, style = MaterialTheme.typography.bodyLarge, color = color) },
        trailingIcon = {
            Icon(
                painterResource(icon),
                contentDescription = null,
                modifier = Modifier.size(MenuIconSize),
                tint = color
            )
        },
        onClick = onClick
    )
}

@Composable
private fun AddConnectionRow(enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = AddRowMinHeight)
            .clip(RoundedCornerShape(ConnectionCardRadius))
            .background(IntentScreen.surface)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else DISABLED_ROW_ALPHA)
            .padding(horizontal = IntentSpacing.page, vertical = IntentSpacing.content),
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.content),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painterResource(R.drawable.ic_qr_code),
            contentDescription = null,
            modifier = Modifier.size(ConnectionIconSize),
            tint = IntentScreen.text
        )
        Text(
            "Add connection",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            color = IntentScreen.text
        )
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            modifier = Modifier.size(ChevronSize),
            tint = IntentScreen.secondaryText
        )
    }
}

@Composable
private fun ForgetConnectionDialog(
    connection: SavedConnection,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = IntentScreen.surface,
        shape = RoundedCornerShape(ConnectionCardRadius),
        title = { Text("Forget ${connection.displayName}?") },
        text = {
            Text(
                "${connection.displayAddress}\n\n" +
                    "This removes the saved connection from this device. " +
                    "You must pair again to reconnect."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Forget connection", color = IntentScreen.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private val ConnectionCardSpacing = 12.dp
private val ConnectionCardRadius = 20.dp
private val ConnectionCardMinHeight = 80.dp
private val ConnectionCardPadding = 20.dp
private val ConnectionIconSize = 24.dp
private val StatusDotSize = 6.dp
private val StatusDotSpacing = 6.dp
private val MetadataDividerHeight = 12.dp
private val OverflowButtonSize = 48.dp
private val OverflowButtonRadius = 16.dp
private val MenuIconSize = 18.dp
private val AddRowMinHeight = 56.dp
private val ChevronSize = 16.dp
private const val DISABLED_ROW_ALPHA = 0.4f
