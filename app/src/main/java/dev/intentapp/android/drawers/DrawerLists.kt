package dev.intentapp.android.drawers

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.intentapp.android.R
import dev.intentapp.android.connection.ConnectionState
import dev.intentapp.android.connection.displayName
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.design.LocalIntentDarkTheme
import dev.intentapp.android.history.AgentHistoryStore
import dev.intentapp.android.history.AgentVisit
import dev.intentapp.android.history.historyIdentity
import dev.intentapp.android.workspaces.formatRelativeTime
import java.time.Instant

@Composable
fun ConnectionsDrawer(state: ConnectionState, onSelect: (String) -> Unit) {
    // iOS ConnectionSwitcherList: an eyebrow and plain rows, centered in the drawer.
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = IntentSpacing.page,
                end = SWITCHER_TRAILING_INSET,
                top = IntentSpacing.page,
                bottom = IntentSpacing.page
            ),
        verticalArrangement = Arrangement.spacedBy(IntentSpacing.page, Alignment.CenterVertically)
    ) {
        Text(
            "CONNECTIONS",
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.labelSmall,
            color = IntentScreen.secondaryText
        )
        if (state.connections.isEmpty()) {
            Text("No saved connections.")
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(IntentSpacing.small)) {
                state.connections.forEach { connection ->
                    ConnectionSwitcherRow(
                        connection.displayName,
                        connection.id == state.activeId,
                        Modifier.testTag("drawer.connection.${connection.id}")
                    ) { onSelect(connection.id) }
                }
            }
        }
    }
}

@Composable
private fun ConnectionSwitcherRow(
    name: String,
    active: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(SWITCHER_ROW_RADIUS)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = SWITCHER_ROW_HEIGHT)
            .clip(shape)
            .background(if (active) switcherSelection() else Color.Transparent, shape)
            .semantics { selected = active }
            .clickable(onClick = onClick)
            .padding(IntentSpacing.content),
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.content),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painterResource(R.drawable.ic_connection_laptop),
            contentDescription = null,
            modifier = Modifier.size(24.dp)
        )
        Text(
            name,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// iOS ConnectionSwitcherStyle.selection: charcoal in dark mode, white in light mode.
@Composable
private fun switcherSelection(): Color =
    if (LocalIntentDarkTheme.current) CharcoalGrey else Color.White

@Composable
@Suppress("LongMethod") // iOS AgentHistoryList: eyebrow header and selectable switcher rows.
fun AgentHistoryDrawer(
    store: AgentHistoryStore,
    state: ConnectionState,
    onSelect: (AgentVisit) -> Unit
) {
    val currentAgent = LocalCurrentHistoryAgent.current
    val entries by store.entries.collectAsState()
    val titles = dev.intentapp.android.history.LocalHistoryWorkspaceTitles.current
    val saved = state.connections.associateBy { it.id }
    val visible = entries.filter { it.connectionId in saved }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = SWITCHER_TRAILING_INSET,
                end = IntentSpacing.page,
                top = IntentSpacing.page,
                bottom = IntentSpacing.page
            ),
        verticalArrangement = Arrangement.spacedBy(IntentSpacing.page, Alignment.CenterVertically)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "RECENT AGENTS",
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.labelSmall,
                color = IntentScreen.secondaryText
            )
            if (visible.isNotEmpty()) {
                TextButton(
                    onClick = store::clear,
                    modifier = Modifier.semantics { contentDescription = "Clear agent history" }
                ) {
                    Text(
                        "Clear",
                        style = MaterialTheme.typography.bodySmall,
                        color = IntentScreen.secondaryText
                    )
                }
            }
        }
        if (visible.isEmpty()) {
            Text(
                "Agents you open on any device appear here.",
                style = MaterialTheme.typography.bodyLarge
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(IntentSpacing.small)) {
                visible.forEach { visit ->
                    val current = visit.connectionId == state.activeId &&
                        visit.agentId == currentAgent
                    val identity = visit.historyIdentity(
                        state.activeId,
                        titles,
                        saved[visit.connectionId]?.displayName
                    )
                    AgentHistoryRow(
                        title = identity.title,
                        subtitle = identity.subtitle,
                        timestamp = formatRelativeTime(Instant.ofEpochMilli(visit.visitedAt)),
                        active = current,
                        modifier = Modifier.testTag(
                            "history.${visit.connectionId}.${visit.agentId}"
                        )
                    ) { onSelect(visit) }
                }
            }
        }
    }
}

@Suppress("LongParameterList") // Title, subtitle, relative time, active state and tap action.
@Composable
private fun AgentHistoryRow(
    title: String,
    subtitle: String,
    timestamp: String,
    active: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(SWITCHER_ROW_RADIUS)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = SWITCHER_ROW_HEIGHT)
            .clip(shape)
            .background(if (active) switcherSelection() else Color.Transparent, shape)
            .semantics { selected = active }
            .clickable(onClick = onClick)
            .padding(IntentSpacing.content),
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.content),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    color = IntentScreen.secondaryText,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Text(
            timestamp,
            style = MaterialTheme.typography.bodySmall,
            color = IntentScreen.secondaryText,
            maxLines = 1,
            softWrap = false
        )
    }
}

// iOS ConnectionSwitcherStyle geometry.
private val SWITCHER_TRAILING_INSET = 32.dp
private val SWITCHER_ROW_HEIGHT = 56.dp
private val SWITCHER_ROW_RADIUS = 20.dp

@Suppress("MagicNumber") // iOS DesignPalette.charcoalGrey.
private val CharcoalGrey = Color(0xFF3D3D3C)
