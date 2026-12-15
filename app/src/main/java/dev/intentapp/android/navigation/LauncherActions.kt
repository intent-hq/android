package dev.intentapp.android.navigation

import androidx.compose.runtime.staticCompositionLocalOf

internal data class LauncherActions(
    val onConnections: () -> Unit,
    val onSettings: () -> Unit,
    val onCreate: (() -> Unit)? = null,
    val onAssistant: (() -> Unit)? = null,
    val onWorkspaces: (() -> Unit)? = null,
    val listActions: List<ChromeAction> = emptyList()
)

internal val LocalLauncherActions = staticCompositionLocalOf<LauncherActions?> { null }

internal val LocalCreateActions = staticCompositionLocalOf { emptyList<ChromeAction>() }
