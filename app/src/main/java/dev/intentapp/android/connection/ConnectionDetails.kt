package dev.intentapp.android.connection

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton as TextButton
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConnectionDetails(
    connection: SavedConnection,
    state: ConnectionState,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = IntentScreen.canvas,
        contentColor = IntentScreen.text,
        shape = RoundedCornerShape(topStart = DetailsSheetRadius, topEnd = DetailsSheetRadius)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = IntentSpacing.page, vertical = IntentSpacing.content),
            verticalArrangement = Arrangement.spacedBy(IntentSpacing.content)
        ) {
            Text("Connection details", style = MaterialTheme.typography.headlineSmall)
            val active = state.pathInUse(connection.id)
            DetailsCard {
                Text(connection.displayName, style = MaterialTheme.typography.titleMedium)
                Text(
                    "Path in use: ${active?.badge ?: "Not connected"}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = IntentScreen.secondaryText
                )
                Text(
                    "Last connected: " + (
                        connection.metadata.lastConnectedAt?.let {
                            DateFormat.getDateTimeInstance().format(Date(it))
                        } ?: "Not yet connected"
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = IntentScreen.secondaryText
                )
            }
            SettingsSection("Known paths") {
                KnownPathsCard(connection, active)
            }
            SettingsSection("Certificate fingerprint (SHA-256)") {
                FingerprintDetails(connection.payload.certFingerprint)
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Done")
            }
        }
    }
}

@Composable
private fun KnownPathsCard(connection: SavedConnection, active: ConnectionPath?) {
    DetailsCard {
        SelectionContainer {
            Column(verticalArrangement = Arrangement.spacedBy(IntentSpacing.row)) {
                val paths = connection.knownPaths()
                paths.forEachIndexed { index, path ->
                    Text(
                        "${path.type} · ${path.address}" +
                            if (path == active) " · In use" else "",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (index < paths.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailsCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(DetailsCardRadius))
            .background(IntentScreen.surface)
            .padding(DetailsCardPadding),
        verticalArrangement = Arrangement.spacedBy(IntentSpacing.medium),
        content = content
    )
}

private const val FINGERPRINT_EDGE_LENGTH = 12
private val DetailsSheetRadius = 28.dp
private val DetailsCardRadius = 20.dp
private val DetailsCardPadding = 20.dp

@Suppress("DEPRECATION")
@Composable
private fun FingerprintDetails(fingerprint: String?) {
    val clipboard = LocalClipboardManager.current
    val normalized = fingerprint?.replace(":", "")
    DetailsCard {
        Text(
            normalized?.let {
                "${it.take(FINGERPRINT_EDGE_LENGTH)}…${it.takeLast(FINGERPRINT_EDGE_LENGTH)}"
            } ?: "Unavailable",
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace
        )
        if (fingerprint != null) {
            TextButton(onClick = { clipboard.setText(AnnotatedString(fingerprint)) }) {
                Text("Copy fingerprint")
            }
        }
    }
}

@Composable
internal fun ConnectionPathBadge(state: ConnectionState, id: String) {
    state.pathInUse(id)?.let { path ->
        Text(
            path.badge,
            style = MaterialTheme.typography.bodySmall,
            color = IntentScreen.secondaryText
        )
    }
}
