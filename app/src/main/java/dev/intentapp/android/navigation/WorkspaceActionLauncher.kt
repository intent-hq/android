package dev.intentapp.android.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.performMenuToggle

@Composable
internal fun WorkspaceActionLauncher(actions: LauncherActions, modifier: Modifier = Modifier) {
    val haptics = LocalHapticFeedback.current
    var open by rememberSaveable { mutableStateOf(false) }
    val setOpen: (Boolean) -> Unit = { next ->
        if (next != open) {
            open = next
            haptics.performMenuToggle(next)
        }
    }
    var anchor by remember { mutableStateOf<Rect?>(null) }
    val transition = updateTransition(open, label = "Intent launcher")
    val progress by transition.animateFloat(
        transitionSpec = {
            spring(dampingRatio = LAUNCHER_DAMPING, stiffness = LAUNCHER_STIFFNESS)
        },
        label = "Intent button morph"
    ) { if (it) 1f else 0f }
    val modal = transition.currentState || transition.targetState
    BackHandler(open) { setOpen(false) }
    Box(
        modifier.size(80.dp).onGloballyPositioned { anchor = it.boundsInWindow() }
            .graphicsLayer { alpha = if (modal) 0f else 1f }
            .then(if (modal) Modifier.clearAndSetSemantics {} else Modifier)
    ) {
        IntentLauncherButton(0f, false) { setOpen(true) }
    }
    val bounds = anchor
    if (modal && bounds != null) {
        Dialog(
            onDismissRequest = { setOpen(false) },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            LauncherOverlay(actions, bounds, progress, open, setOpen)
        }
    }
}

@Composable
private fun LauncherOverlay(
    actions: LauncherActions,
    anchor: Rect,
    progress: Float,
    open: Boolean,
    onOpen: (Boolean) -> Unit
) {
    val close = { onOpen(false) }
    val window = (LocalView.current.parent as DialogWindowProvider).window
    SideEffect {
        window.setDimAmount(0f)
        window.setWindowAnimations(0)
    }
    val density = LocalDensity.current
    val fraction = progress.coerceIn(0f, 1f)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val bottom = (maxHeight - with(density) { anchor.bottom.toDp() }).coerceAtLeast(0.dp)
        val end = (maxWidth - with(density) { anchor.right.toDp() }).coerceAtLeast(0.dp)
        Box(
            Modifier.matchParentSize().graphicsLayer { alpha = LAUNCHER_SHADE * fraction }
                .background(LauncherShade).clickable(onClick = close)
                .semantics { contentDescription = "Dismiss app launcher" }
        )
        Column(
            Modifier.align(Alignment.BottomEnd).padding(bottom = bottom + 8.dp * fraction),
            verticalArrangement = Arrangement.spacedBy(23.dp),
            horizontalAlignment = Alignment.End
        ) {
            Box(
                Modifier.graphicsLayer {
                    alpha = fraction
                    translationY = with(density) { 20.dp.toPx() } * (1 - fraction)
                }
            ) { LauncherTiles(actions, open, close) }
            Box(Modifier.padding(end = end)) {
                IntentLauncherButton(progress, open) { onOpen(!open) }
            }
        }
    }
}

@Suppress("LongMethod")
@Composable
private fun LauncherTiles(actions: LauncherActions, enabled: Boolean, close: () -> Unit) {
    val deviceWord = if (actions.connectionCount == 1) "Device" else "Devices"
    val appearanceLabel = when (actions.appearance) {
        dev.intentapp.android.settings.Appearance.Light -> "Light Mode"
        dev.intentapp.android.settings.Appearance.Dark -> "Dark Mode"
        dev.intentapp.android.settings.Appearance.System -> "System"
    }
    val tiles = buildList {
        actions.onAssistant?.let { add(LauncherTile("assistant", "Chat With\nAssistant", it)) }
        actions.onCreate?.let { add(LauncherTile("workspace", "New\nWorkspace", it)) }
        add(
            LauncherTile(
                "connections",
                "Connections:\n${actions.connectionCount} $deviceWord",
                actions.onConnections,
                badge = actions.connectionCount.takeIf { it > 0 }?.toString()
            )
        )
        add(
            LauncherTile(
                "appearance",
                "Appearance:\n$appearanceLabel",
                actions.onAppearance,
                staysOpen = true
            )
        )
        add(LauncherTile("settings", "Settings", actions.onSettings))
    }
    LazyRow(
        modifier = Modifier.testTag("launcher.tiles"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 24.dp)
    ) {
        items(tiles, key = { it.id }) { tile ->
            val accessibleLabel = tile.label.replace('\n', ' ')
            Card(
                enabled = enabled,
                onClick = {
                    if (!tile.staysOpen) close()
                    tile.run()
                },
                shape = RoundedCornerShape(TILE_CORNER_RADIUS),
                colors = CardDefaults.cardColors(
                    containerColor = IntentScreen.surface,
                    contentColor = IntentScreen.text,
                    disabledContainerColor = IntentScreen.surface,
                    disabledContentColor = IntentScreen.text
                ),
                modifier = Modifier.width(192.dp).height(240.dp)
                    .semantics { contentDescription = accessibleLabel }
            ) {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    // iOS HomeActionTiles: 24dp template icons at 30% of the foreground.
                    LauncherTileIcon(tile, actions.appearance)
                    Spacer(Modifier.weight(1f))
                    Text(tile.label, style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }
}

@Composable
private fun LauncherTileIcon(
    tile: LauncherTile,
    appearance: dev.intentapp.android.settings.Appearance
) {
    Box {
        Icon(
            painterResource(launcherIcon(tile.id, appearance)),
            null,
            Modifier.size(24.dp),
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = ICON_ALPHA)
        )
        tile.badge?.let { count ->
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 8.dp, y = (-6).dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape)
                    .border(2.dp, IntentScreen.surface, CircleShape)
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    count,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
    }
}

private data class LauncherTile(
    val id: String,
    val label: String,
    val run: () -> Unit,
    val badge: String? = null,
    val staysOpen: Boolean = false
)

private fun launcherIcon(id: String, appearance: dev.intentapp.android.settings.Appearance): Int =
    when (id) {
        "assistant" -> R.drawable.intent_dandelion
        "connections" -> R.drawable.ic_connection_laptop
        "appearance" -> when (appearance) {
            dev.intentapp.android.settings.Appearance.Light -> R.drawable.ic_brightness_full
            dev.intentapp.android.settings.Appearance.Dark -> R.drawable.ic_night
            dev.intentapp.android.settings.Appearance.System -> R.drawable.ic_brightness_rise
        }
        "settings" -> R.drawable.ic_settings
        else -> R.drawable.ic_add
    }

private val TILE_CORNER_RADIUS = 20.dp
private const val ICON_ALPHA = 0.3f
private const val LAUNCHER_DAMPING = 0.85f
private const val LAUNCHER_STIFFNESS = 322f

// iOS WorkspaceActionLauncher shade: DesignPalette.homeMenuFade at 80%.
private const val LAUNCHER_SHADE = 0.8f

@Suppress("MagicNumber") // iOS DesignPalette.homeMenuFade.
private val LauncherShade = Color(0xFF1A1A19)
