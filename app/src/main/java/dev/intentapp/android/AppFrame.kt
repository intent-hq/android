package dev.intentapp.android

import android.graphics.Color
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp

/**
 * Root chrome shared by [MainActivity] and UI tests. Content reaches the bottom edge so
 * floating controls and their shadows can sit over the gesture bar; screens that need
 * clearance use [aboveNavigationBar].
 */
@Composable
internal fun IntentAppFrame(darkTheme: Boolean, content: @Composable (Modifier) -> Unit) {
    val activity = LocalContext.current as ComponentActivity
    SideEffect {
        val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { darkTheme }
        activity.enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        // The system otherwise tints the gesture bar, which shows as a light strip.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            activity.window.isNavigationBarContrastEnforced = false
        }
    }
    val direction = LocalLayoutDirection.current
    Scaffold { padding ->
        content(
            Modifier.fillMaxSize().padding(
                start = padding.calculateStartPadding(direction),
                top = padding.calculateTopPadding(),
                end = padding.calculateEndPadding(direction)
            )
        )
    }
}

internal val navigationBarHeight: Dp
    @Composable get() = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** Clears the gesture bar without consuming insets, so nested IME padding stays unchanged. */
@Composable
internal fun Modifier.aboveNavigationBar(): Modifier = padding(bottom = navigationBarHeight)
