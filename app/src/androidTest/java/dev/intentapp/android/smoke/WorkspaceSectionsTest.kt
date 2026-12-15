package dev.intentapp.android.smoke

import android.content.Context
import android.content.pm.ActivityInfo
import android.view.KeyEvent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.intent.core.protocol.pairing.PairingPayload
import dev.intentapp.android.connection.ConnectionController
import dev.intentapp.android.connection.ConnectionRoot
import dev.intentapp.android.connection.createConnectionSession
import dev.intentapp.android.testing.IntentTestTheme
import dev.intentapp.android.testing.createIntentComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceSectionsTest {
    @get:Rule val compose = createIntentComposeRule()
    private val dark = mutableStateOf(false)

    @Test
    fun sectionsKeepScrollAndSelectionAcrossRotationAndTheme() = connected {
        openWorkspace()
        compose.onNodeWithText("Agents").assertIsSelected()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Agent 35"))
        compose.onNodeWithText("Agent 35").assertIsDisplayed()
        val agentAnchor = firstVisibleRow("Agent ")
        compose.onNodeWithText("Context").performClick()
        waitForVisibleText("Plan 1")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Plan 35"))
        compose.onNodeWithText("Plan 35").assertIsDisplayed()
        val noteAnchor = firstVisibleRow("Plan ")
        compose.onNodeWithText("Changes").performClick()
        compose.onNodeWithText("Changes").assertIsSelected()
        waitForText("COMMITS (40)")
        waitForText("Commit 1")
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Commit 35"))
        val commitAnchor = firstVisibleRow("Commit ")
        rotate()
        compose.recreateActivity()
        compose.runOnIdle { dark.value = true }
        compose.onNodeWithText("Changes").assertIsSelected()
        waitForVisibleText(commitAnchor)
        compose.onNodeWithText(commitAnchor).assertIsDisplayed()
        compose.onNodeWithText("Context").performClick()
        waitForVisibleText(noteAnchor)
        compose.onNodeWithText(noteAnchor).assertIsDisplayed()
        compose.onNodeWithText("Agents").performClick()
        waitForVisibleText(agentAnchor)
        compose.onNodeWithText(agentAnchor).assertIsDisplayed()
        back()
        compose.onNodeWithText("Workspaces").assertIsDisplayed()
    }

    @Test
    fun createBrowserFromContext() = connected {
        openWorkspace()
        compose.onNodeWithText("Context").performClick()
        waitForText("Plan 1")
        compose.onNodeWithContentDescription("Create").performClick()
        compose.onNodeWithTag("launcher.tiles").performScrollToIndex(2)
        compose.onNodeWithText("New browser").assertIsDisplayed()
        captureMenu("workspace-create-browser")
        compose.onNodeWithText("New browser").performClick()
        waitForVisibleText("Address")
        compose.onNodeWithContentDescription("Cancel").performClick()
        back()
        compose.onNodeWithText("Context").assertIsSelected()
    }

    @Test
    fun childrenReturnToTheirSectionAndSectionBackExitsWorkspace() = connected {
        openWorkspace()
        compose.onNodeWithText("Agent 1").performClick()
        compose.onNodeWithContentDescription("Message").assertIsDisplayed()
        waitForVisibleText("Linked plan")
        compose.onNodeWithText("Linked plan").performTouchInput { click(Offset(20f, center.y)) }
        waitForVisibleText("Note body")
        compose.onNodeWithText("Note body").assertIsDisplayed()
        back()
        compose.onNodeWithContentDescription("Message").assertIsDisplayed()
        waitForVisibleText("Linked plan")
        compose.onNodeWithText("Linked plan").assertIsDisplayed()
        back()
        compose.onNodeWithText("Agents").assertIsSelected()
        compose.onNodeWithText("Context").performClick()
        waitForText("Plan 1")
        compose.onNodeWithText("Plan 1").performClick()
        waitForVisibleText("Note body")
        compose.onNodeWithText("Note body").assertIsDisplayed()
        back()
        compose.onNodeWithText("Context").assertIsSelected()
        compose.onNodeWithText("Changes").performClick()
        waitForVisibleText("app.kt")
        compose.onNodeWithText("app.kt").performClick()
        waitForVisibleText("Unstaged diff")
        compose.onNodeWithText("Unstaged diff").assertIsDisplayed()
        back()
        compose.onNodeWithText("Changes").assertIsSelected()
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.onNodeWithText("Terminals").performClick()
        waitForVisibleText("No terminal sessions")
        compose.onNodeWithText("No terminal sessions").assertIsDisplayed()
        back()
        compose.onNodeWithText("Changes").assertIsSelected()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Workspaces").assertIsDisplayed()
        waitForVisibleText("Android smoke workspace")
        compose.onNodeWithText("Android smoke workspace").performClick()
        compose.onNodeWithText("Changes").assertIsSelected()
        compose.onNodeWithText("Context").performClick()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Workspaces").assertIsDisplayed()
    }

    @Test
    fun notificationOpensAgentsWithSectionSwitcher() = connected(notification = true) {
        compose.onNodeWithText("Agents").assertIsSelected()
        compose.onNodeWithText("Context").assertIsDisplayed()
        compose.onNodeWithText("Changes").assertIsDisplayed()
        back()
        compose.onNodeWithText("Workspaces").assertIsDisplayed()
    }

    @Test
    fun menusOnlyContainActionsForTheCurrentPage() = connected {
        screenshot("workspaces-header")
        compose.onNodeWithContentDescription("Open app launcher").performClick()
        compose.onNodeWithText("Connections").assertIsDisplayed()
        captureMenu("workspaces-menu")
        compose.onNodeWithContentDescription("Close app launcher").performClick()
        openWorkspace()
        screenshot("agents-header")
        menu(
            listOf("Transfer workspace", "Rename", "Archive", "Delete"),
            listOf("Settings", "Connections", "Disconnect"),
            "agents-menu"
        )
        compose.onNodeWithText("Agent 1").performClick()
        waitForVisibleText("Linked plan")
        screenshot("conversation-header")
        menu(
            listOf("Select Model", "Rename", "Delete Agent"),
            listOf("Transfer workspace", "Settings", "Connections", "Terminals"),
            "conversation-menu"
        )
        back()
        compose.onNodeWithText("Context").performClick()
        waitForVisibleText("Plan 1")
        screenshot("context-header")
        menu(
            listOf("Transfer workspace", "Rename"),
            listOf("Settings", "Disconnect", "Select Model")
        )
        waitForVisibleText("Plan 1")
        compose.onNodeWithText("Plan 1").performClick()
        waitForVisibleText("Note body")
        screenshot("note-header")
        menu(listOf("Refresh", "Comments"), listOf("Transfer workspace", "Settings", "Connections"))
        back()
        compose.onNodeWithText("Changes").performClick()
        waitForVisibleText("app.kt")
        screenshot("changes-header")
        menu(
            listOf("Transfer workspace", "Rename"),
            listOf("Settings", "Disconnect", "Select Model")
        )
        waitForVisibleText("app.kt")
        compose.onNodeWithText("app.kt").performClick()
        waitForVisibleText("Unstaged diff")
        screenshot("diff-header")
        menu(listOf("Refresh diff"), listOf("Transfer workspace", "Settings", "Connections"))
        back()
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.onNodeWithText("Terminals").performClick()
        waitForVisibleText("No terminal sessions")
        screenshot("terminals-header")
        compose.onNodeWithContentDescription("More actions").assertDoesNotExist()
    }

    @Test
    fun sessionNoteOpensCommentsAndReturnsWithoutParentActions() = connected {
        openWorkspace()
        compose.onNodeWithText("Context").performClick()
        waitForText("Plan 1")
        compose.onNodeWithText("Plan 1").performClick()
        waitForVisibleText("Note body")
        compose.onNodeWithText("Note body").assertIsDisplayed()
        menu(
            listOf("Refresh", "Comments"),
            listOf("Transfer workspace", "Settings", "Connections", "Disconnect")
        )
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.onNodeWithText("Comments").performClick()
        waitForText("No comment threads for this note.")
        compose.onNodeWithText("Comments").assertIsDisplayed()
        compose.onNodeWithContentDescription("More actions").assertDoesNotExist()
        screenshot("note-comments-route")
        back()
        waitForVisibleText("Note body")
        compose.onNodeWithText("Note body").assertIsDisplayed()
        menu(
            listOf("Refresh", "Comments"),
            listOf("Transfer workspace", "Settings", "Connections")
        )
    }

    private fun menu(present: List<String>, absent: List<String>, shot: String? = null) {
        compose.onNodeWithContentDescription("More actions").performClick()
        present.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        shot?.let(::captureMenu)
        absent.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    }

    private fun captureMenu(name: String) {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().uiAutomation.waitForIdle(200, 5_000)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = InstrumentationRegistry.getArguments()
            .getString("additionalTestOutputDir")?.let { java.io.File(it) }
            ?: java.io.File(instrumentation.targetContext.cacheDir, "screenshots")
        directory.mkdirs()
        val bitmap = instrumentation.uiAutomation.takeScreenshot()
        java.io.File(directory, "$name.png").outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
    }

    private fun screenshot(name: String) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.let { java.io.File(it) }
            ?: java.io.File(instrumentation.targetContext.cacheDir, "screenshots")
        check(directory.mkdirs() || directory.isDirectory)
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        java.io.File(directory, "$name.png").outputStream().use {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }

    private fun firstVisibleRow(prefix: String): String {
        val rows = compose.onAllNodes(hasText(prefix, substring = true)).fetchSemanticsNodes()
            .filter { it.boundsInRoot.height > 0 }
            .mapNotNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull {
                    it.text.startsWith(prefix) && it.text.removePrefix(prefix).toIntOrNull() != null
                }?.let { node.boundsInRoot.top to it.text }
            }
        return rows.minBy { it.first }.second
    }

    private fun waitForVisibleText(text: String) {
        compose.waitUntil(TIMEOUT) {
            runCatching { compose.onNodeWithText(text).assertIsDisplayed() }.isSuccess
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun openWorkspace() {
        waitForVisibleText("Android smoke workspace")
        compose.onNodeWithText("Android smoke workspace").performClick()
        compose.waitUntil(TIMEOUT) {
            compose.onAllNodes(hasText("Agent 1")).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun back() = compose.onNodeWithContentDescription("Back").performClick()

    private fun rotate() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .single().requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        compose.waitForIdle()
    }

    private fun connected(notification: Boolean = false, test: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences(
                "workspace-sections",
                Context.MODE_PRIVATE
            ).edit().clear().commit()
        val repository = MemoryConnections()
        val saved = repository.add(
            PairingPayload(listOf("desktop.test"), 443, "smoke-token", "AB".repeat(32))
        )
        repository.select(saved.id)
        ConnectionController(repository, { connection, callback ->
            createConnectionSession(connection, callback, transport = {
                SmokeServer(it, responses)
            })
        }).use { controller ->
            controller.restore()
            compose.setContent {
                IntentTestTheme(dark.value) {
                    ConnectionRoot(
                        controller,
                        {},
                        notificationWorkspace = if (notification) saved.id to "workspace" else null
                    )
                }
            }
            compose.waitUntil(TIMEOUT) {
                compose.onAllNodes(hasText("Android smoke workspace"))
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            test()
        }
    }

    private companion object {
        const val TIMEOUT = 10_000L
        val responses = mapOf(
            "agent.list" to """{"agents":[${(1..40).joinToString {
                """{"id":"agent-$it","name":"Agent $it"}"""
            }}]}""",
            "note.list" to """{"notes":[${(1..40).joinToString {
                """{"id":"note-$it","title":"Plan $it"}"""
            }}]}""",
            "note.get" to
                """{"note":{"id":"note-1","title":"Plan 1","content":"Note body"}}""",
            "note.listTasks" to "[]",
            "comment.list" to """{"threads":[],"totalThreads":0,"totalComments":0}""",
            "comment.subscribe" to """{"subscriptionId":"comments"}""",
            "comment.unsubscribe" to "{}",
            "agent.getQueue" to """{"success":true,"queue":[]}""",
            "agent.get" to """{"agent":{"id":"agent-1","name":"Agent 1"}}""",
            "agent.getConversation" to """{"agentId":"agent-1","messages":[
                {"id":"message-1","role":"assistant","contentBlocks":[
                {"type":"text","text":"[Linked plan](intent://local/note/note-1)"}]}]}""",
            "chat.subscribe" to """{"subscriptionId":"chat"}""",
            "chat.snapshot" to """{"subscriptionId":"chat","kind":"snapshot","seq":0,
                "snapshot":{"agentId":"agent-1","messages":[
                {"id":"message-1","role":"assistant","contentBlocks":[
                {"type":"text","text":"[Linked plan](intent://local/note/note-1)"}]}]}}""",
            "chat.unsubscribe" to "{}",
            "git.status" to """{"branch":"main","files":[
                {"path":"app.kt","status":"M","staged":false}]}""",
            "file-tracking.loadCommits" to """{"commits":[${(1..40).joinToString {
                """{"hash":"commit-$it","message":"Commit $it"}"""
            }}]}""",
            "git.diffs" to "[]",
            "terminal.list" to """{"terminals":[],"daemonBootId":"smoke-boot"}"""
        )
    }
}
