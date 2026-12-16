package dev.intentapp.android.smoke

import android.view.KeyEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.models.Workspace
import dev.intentapp.android.navigation.LauncherActions
import dev.intentapp.android.navigation.LocalLauncherActions
import dev.intentapp.android.testing.IntentTestTheme
import dev.intentapp.android.testing.createIntentComposeRule
import dev.intentapp.android.workspaces.WorkspaceListScreen
import dev.intentapp.android.workspaces.WorkspaceListState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppLauncherTest {
    @get:Rule val compose = createIntentComposeRule()

    @Test
    fun launcherTilesNavigateAndKeepTheUnderlyingPage() {
        var dark by mutableStateOf(false)
        var selected = ""
        var activityRoot: View? = null
        compose.setContent {
            val root = LocalView.current.rootView
            SideEffect { activityRoot = root }
            IntentTestTheme(darkTheme = dark) {
                CompositionLocalProvider(
                    LocalLauncherActions provides LauncherActions(
                        { selected = "connections" },
                        { selected = "settings" },
                        { selected = "create" },
                        onAssistant = { selected = "assistant" }
                    )
                ) {
                    Box(Modifier.fillMaxSize()) {
                        WorkspaceListScreen(
                            WorkspaceListState(listOf(Workspace("a", "Alpha")), false),
                            {},
                            {}
                        )
                    }
                }
            }
        }
        screenshot("workspace-split-controls")
        compose.onNodeWithContentDescription("Open app launcher").performClick()
        compose.onNodeWithContentDescription("Workspaces").assertDoesNotExist()
        screenshot("app-launcher")
        tile("Assistant")
        compose.runOnIdle { assertEquals("assistant", selected) }
        awaitLauncherClosed()
        compose.onNodeWithText("Alpha").assertIsDisplayed()
        compose.onNodeWithContentDescription("New workspace").performClick()
        compose.runOnIdle { assertEquals("create", selected) }
        awaitLauncherClosed()
        compose.onNodeWithText("Alpha").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open app launcher").performClick()
        tile("Connections")
        compose.runOnIdle { assertEquals("connections", selected) }
        awaitLauncherClosed()
        compose.runOnIdle { dark = true }
        compose.onNodeWithContentDescription("Open app launcher").performClick()
        screenshot("app-launcher-dark")
        tile("Settings")
        compose.runOnIdle { assertEquals("settings", selected) }
        awaitLauncherClosed()
        compose.onNodeWithContentDescription("Open app launcher").performClick()
        compose.onNodeWithContentDescription("Close app launcher").assertIsDisplayed()
        // Wait for the dialog window to receive focus before dispatching system Back.
        var initiallyFocused = false
        compose.runOnIdle {
            initiallyFocused = WindowInspector.getGlobalWindowViews().any {
                it !== activityRoot && it.hasWindowFocus()
            }
        }
        android.util.Log.i("LauncherFocus", "Dialog focused before wait: $initiallyFocused")
        try {
            compose.waitUntil(5_000) {
                var focused = false
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    focused = WindowInspector.getGlobalWindowViews().any {
                        it !== activityRoot && it.hasWindowFocus()
                    }
                }
                focused
            }
        } catch (error: androidx.compose.ui.test.ComposeTimeoutException) {
            screenshot("launcher-focus-failure")
            val descriptor = InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("dumpsys window windows")
            val windows = android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)
                .bufferedReader().use { it.readText() }
            android.util.Log.e("LauncherFocus", windows)
            throw error
        }
        android.util.Log.i("LauncherFocus", "Dialog focused; sending real Back key")
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        awaitLauncherClosed()
        compose.onNodeWithContentDescription("Open app launcher").performClick()
        compose.onNodeWithContentDescription("Dismiss app launcher").performTouchInput {
            click(Offset(center.x, height / 4f))
        }
        awaitLauncherClosed()
        compose.onNodeWithContentDescription("Search workspaces").performClick()
        compose.onNodeWithContentDescription("Open app launcher").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.onNodeWithContentDescription("Open app launcher").assertIsDisplayed()
    }

    private fun awaitLauncherClosed() {
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasContentDescription("Close app launcher"))
                .fetchSemanticsNodes().isEmpty()
        }
        compose.onNodeWithContentDescription("Close app launcher").assertDoesNotExist()
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.waitForIdle(150, 5_000)
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.let { java.io.File(it) }
            ?: java.io.File(instrumentation.targetContext.cacheDir, "screenshots")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        java.io.File(directory, "$name.png").outputStream().use {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }

    private fun tile(label: String) {
        compose.onNodeWithTag("launcher.tiles").performScrollToNode(hasContentDescription(label))
        compose.onNodeWithContentDescription(label).performClick()
    }
}
