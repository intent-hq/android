package dev.intentapp.android.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.intentapp.android.design.IntentSpacing

internal val LocalWorkspaceSectionHeader =
    staticCompositionLocalOf<(@Composable (List<ChromeAction>) -> Unit)?> { null }

@Composable
internal fun WorkspaceSectionAppBar(title: String, actions: List<ChromeAction> = emptyList()) {
    val header = LocalWorkspaceSectionHeader.current
    val menu = actions + LocalChromeActions.current
    if (header == null) CompactAppBar(title, actions = menu) else header(menu)
}

@Composable
internal fun WorkspaceSection(modifier: Modifier, content: @Composable () -> Unit) {
    val actions = LocalCreateActions.current
    Box(modifier) {
        Column { content() }
        if (actions.isNotEmpty()) {
            ActionLauncher(
                actions,
                true,
                Modifier.align(Alignment.BottomEnd)
                    .padding(end = IntentSpacing.page, bottom = 16.dp)
            )
        }
    }
}

internal val sectionPadding
    @Composable get() = PaddingValues(
        start = IntentSpacing.page,
        end = IntentSpacing.page,
        top = IntentSpacing.medium,
        bottom = if (LocalCreateActions.current.isEmpty()) IntentSpacing.medium else 112.dp
    )
