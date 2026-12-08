package dev.intentapp.android.smoke

import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intent.core.protocol.pairing.PairingPayload
import dev.intentapp.android.IntentAppFrame
import dev.intentapp.android.connection.ConnectionController
import dev.intentapp.android.connection.ConnectionRoot
import dev.intentapp.android.connection.createConnectionSession
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.testing.createIntentComposeRule
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SystemBarsTest {
    @get:Rule val compose = createIntentComposeRule()
    private val dark = mutableStateOf(false)

    @Test
    fun navigationBarShowsTheCanvasAndTheLauncherShadow() {
        val repository = MemoryConnections()
        val saved = repository.add(
            PairingPayload(listOf("desktop.test"), 443, "smoke-token", "AB".repeat(32))
        )
        ConnectionController(
            repository,
            { connection, callback ->
                createConnectionSession(connection, callback, transport = { SmokeServer(it) })
            },
            probe = { _, _ -> "AB".repeat(32) }
        ).use { controller ->
            compose.setContent {
                IntentTheme(dark.value) {
                    IntentAppFrame(dark.value) { ConnectionRoot(controller, {}, modifier = it) }
                }
            }
            controller.select(saved.id)
            compose.waitUntil(TIMEOUT) {
                compose.onAllNodes(hasText("Android smoke workspace"))
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            listOf(false, true).forEach { night ->
                compose.runOnIdle { dark.value = night }
                compose.onNodeWithContentDescription("Open app launcher").assertExists()
                val screen = screenshot("system-bars-${if (night) "dark" else "light"}")
                val canvas = screen.getPixel(screen.width / 8, screen.height / 2)
                // The far left of the gesture bar is clear of the handle and the launcher.
                assertEquals(
                    Integer.toHexString(canvas),
                    Integer.toHexString(screen.getPixel(screen.width / 8, screen.height - 2))
                )
                screen.recycle()
            }
        }
    }

    private fun screenshot(name: String): Bitmap {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation.waitForIdle(100, 5_000)
        val root = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?: File(instrumentation.targetContext.cacheDir, "screenshots").path
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        File(File(root).apply { mkdirs() }, "$name.png").outputStream().use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        return image
    }

    private companion object {
        const val TIMEOUT = 10_000L
    }
}
