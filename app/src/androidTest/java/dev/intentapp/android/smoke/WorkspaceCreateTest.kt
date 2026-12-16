package dev.intentapp.android.smoke

import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.intentapp.android.attachments.PhotoAttachmentSource
import dev.intentapp.android.attachments.PhotoAttachmentStore
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.testing.createIntentComposeRule
import dev.intentapp.android.workspaces.CreationAgentChoice
import dev.intentapp.android.workspaces.CreationAgentMemory
import dev.intentapp.android.workspaces.CreationDraftStore
import dev.intentapp.android.workspaces.CreationMedia
import dev.intentapp.android.workspaces.CreationRepository
import dev.intentapp.android.workspaces.CreationStep
import dev.intentapp.android.workspaces.CreationWorkflow
import dev.intentapp.android.workspaces.WorkspaceCreateScreen
import dev.intentapp.android.workspaces.WorkspaceDraft
import dev.intentapp.android.workspaces.WorkspaceOperations
import java.io.Closeable
import java.io.File
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WorkspaceCreateTest {
    @get:Rule val compose = createIntentComposeRule()

    @Test fun reopeningPickerReusesListsAndPreservesSearchedSelection() {
        val fake = CreateChoices()
        val workflow = CreationWorkflow(fake)
        var visible by mutableStateOf(true)
        compose.setContent {
            IntentTheme { if (visible) WorkspaceCreateScreen(workflow, {}, {}) }
        }
        waitText("android")
        compose.runOnIdle { visible = false }
        compose.waitForIdle()
        compose.runOnIdle { visible = true }
        compose.onNodeWithText("android").assertExists()
        compose.onNodeWithText("Loading repositories…").assertDoesNotExist()
        screenshot("creation-cached-repositories")
        compose.onNodeWithContentDescription("Search repositories").performClick()
        compose.onNodeWithText("Search repositories").performTextInput("other")
        waitText("other-project")
        compose.onNodeWithText("android").assertDoesNotExist()
        compose.onNodeWithText("other-project").performClick()
        waitText("feature")
        tap("feature")
        compose.onNodeWithContentDescription("Back").performClick()
        waitText("other-project")
        compose.onNodeWithText("other-project").performClick()
        waitText("feature")
        assertEquals("feature", workflow.draft.value.baseRef)
        assertEquals(1, fake.branchLoads.get())
        assertEquals(1, fake.listLoads.get())
    }

    @Test fun repositoryBranchAndAgentStepsCreateWithReasoning() {
        val fake = CreateChoices()
        val workflow = CreationWorkflow(fake)
        var created = ""
        compose.setContent { IntentTheme { WorkspaceCreateScreen(workflow, {}, { created = it }) } }
        waitText("android")
        screenshot("creation-repositories")
        compose.onNodeWithText("android").performClick()
        waitText("main")
        screenshot("creation-branches")
        tap("Next")
        waitText("Provider A")
        choose("Model", "Model A")
        choose("Reasoning", "high")
        compose.onNodeWithContentDescription("Initial prompt").performTextInput("Build a feature")
        screenshot("creation-agent-form")
        tap("Create")
        compose.waitUntil { created == "created" }
        assertEquals(
            "high",
            fake.created!!.getValue("initialAgent").let {
                it as JsonObject
            }["reasoningEffort"]?.let { it.toString().trim('"') }
        )
    }

    @Test fun newRepositoryRejectsExistingFolderThenRecovers() {
        val fake = CreateChoices().apply { exists = true }
        val workflow = CreationWorkflow(fake)
        compose.setContent { IntentTheme { WorkspaceCreateScreen(workflow, {}, {}) } }
        compose.onNodeWithContentDescription("New repository").performClick()
        compose.onNodeWithText("Repository name").performTextInput("new-project")
        tap("Next")
        waitText("This folder exists or could not be checked. Choose another name or retry.")
        screenshot("creation-new-repository-error")
        fake.exists = false
        tap("Next")
        waitText("Provider A")
        tap("Create")
        compose.waitUntil { fake.created != null }
        assertEquals("true", fake.created!!["isNewRepo"].toString())
    }

    @Test fun providerFailureRetryAndDurableDraft() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val persistence = CreationDraftStore(context, UUID.randomUUID().toString())
        val initial = WorkspaceDraft(step = CreationStep.AGENT, prompt = "Keep my draft")
        persistence.save(initial)
        val fake = CreateChoices().apply { failProviders = true }
        val workflow = CreationWorkflow(fake, persistence.load(), persistence::save)
        compose.setContent { IntentTheme { WorkspaceCreateScreen(workflow, {}, {}) } }
        waitText("Agent choices could not load. Check provider sign-in on the host, then retry.")
        compose.onNodeWithText("Create").assertIsNotEnabled()
        fake.failProviders = false
        tap("Retry")
        waitText("Provider A")
        compose.waitUntil { workflow.draft.value.provider == "a" }
        compose.onNodeWithText("Create").assertIsEnabled()
        screenshot("creation-provider-recovery")
        assertEquals("Keep my draft", persistence.load().prompt)
        assertEquals("a", persistence.load().provider)
    }

    @Test fun noSpecialistSurvivesReloadAndIsOmittedFromCreation() {
        val fake = CreateChoices()
        val workflow = CreationWorkflow(fake, WorkspaceDraft(step = CreationStep.AGENT))
        compose.setContent { IntentTheme { WorkspaceCreateScreen(workflow, {}, {}) } }
        waitText("Provider A")
        choose("Specialist", "Specialist B")
        choose("Specialist", "None")
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("New repository").performClick()
        compose.onNodeWithText("Repository name").performTextInput("plain-agent")
        tap("Next")
        waitText("Provider A")
        assertEquals("", workflow.draft.value.specialist)
        assertEquals(
            0,
            compose.onAllNodesWithText("Retry").fetchSemanticsNodes().size
        )
        screenshot("creation-no-specialist")
        tap("Create")
        compose.waitUntil { fake.created != null }
        assertEquals(null, (fake.created!!["initialAgent"] as JsonObject)["specialist"])
    }

    @Test fun mediaPromptStagesBeforeCreateAndSendsAfterPlacement() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "creation-test.txt").apply { writeText("test") }
        val photos = PhotoAttachmentStore(object : PhotoAttachmentSource {
            override fun prepare(uri: String) =
                java.util.concurrent.CompletableFuture.completedFuture(file)
            override fun describe(file: File) =
                dev.intentapp.android.attachments.AttachmentDescription(
                    "creation-test.txt",
                    "text/plain",
                    false
                )
            override fun upload(
                file: File,
                key: String,
                progress: (dev.intent.core.protocol.attachments.TransferProgress) -> Unit
            ) = java.util.concurrent.CompletableFuture.completedFuture(
                dev.intent.core.protocol.attachments.PlacedAttachment(
                    key,
                    "creation-test.txt",
                    file.path,
                    file.length(),
                    "text/plain"
                )
            )
        })
        val fake = CreateChoices()
        val workflow =
            CreationWorkflow(
                fake,
                WorkspaceDraft(
                    step = CreationStep.AGENT,
                    prompt = "Read this"
                ),
                upload = { workspace ->
                    dev.intent.core.protocol.attachments.AttachmentUploadService({ method, params ->
                        assertEquals("created", workspace)
                        assertEquals("file.placeAttachment", method)
                        java.util.concurrent.CompletableFuture.completedFuture(
                            Json.parseToJsonElement(
                                """
{"ok":true,
"attachmentId":"placed",
"fileName":"creation-test.txt",
"path":".intent/attachments/test.txt",
"size":4,
"mimeType":"text/plain"}
"""
                            ) as JsonObject
                        )
                    }, workspace)
                }
            )
        var created = ""
        compose.setContent {
            IntentTheme { WorkspaceCreateScreen(workflow, {}, { created = it }, photos) }
        }
        waitText("Provider A")
        compose.runOnIdle { photos.addFiles(listOf("fixture")) }
        waitText("creation-test.txt")
        compose.waitUntil { workflow.draft.value.media.size == 1 }
        compose.onNodeWithText("creation-test.txt").performScrollTo()
        screenshot("creation-media-prompt")
        tap("Create")
        compose.waitUntil(10_000) { created == "created" }
        assertEquals(null, (fake.created!!["initialAgent"] as JsonObject)["prompt"])
        assertEquals("Read this", fake.sent!!["content"].toString().trim('"'))
        assertEquals(0, workflow.draft.value.media.size)
    }

    @Test fun agentFormMatchesIosInBothThemes() {
        var dark by mutableStateOf(false)
        val workflow = CreationWorkflow(
            CreateChoices(),
            WorkspaceDraft(
                step = CreationStep.AGENT,
                repository = CreationRepository("intent-hq", "android", "main"),
                baseRef = "main"
            )
        )
        compose.setContent { IntentTheme(dark) { WorkspaceCreateScreen(workflow, {}, {}) } }
        waitText("Provider A")
        screenshot("creation-agent-empty-light")
        compose.onNodeWithContentDescription("Initial prompt")
            .performTextInput("Fix the second page of the form.\nUse select menus.\nMatch iOS.")
        androidx.test.espresso.Espresso.closeSoftKeyboard()
        compose.onNodeWithContentDescription("Model").performScrollTo().performClick()
        waitText("Model A")
        screenshot("creation-agent-menu-light")
        compose.onAllNodesWithText("Model A").onLast().performClick()
        compose.runOnIdle { dark = true }
        compose.waitForIdle()
        screenshot("creation-agent-filled-dark")
        compose.onNodeWithContentDescription("Specialist").performScrollTo().performClick()
        waitText("Specialist B")
        screenshot("creation-agent-menu-dark")
        compose.onAllNodesWithText("Specialist B").onLast().performClick()
        compose.onNodeWithText("intent-hq/android").performScrollTo().performClick()
        compose.waitUntil { workflow.draft.value.step == CreationStep.BRANCH }
    }

    @Test fun defaultsToDeveloperAndRemembersLastSelectedSpecialist() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val persistence = CreationDraftStore(context, UUID.randomUUID().toString())
        val fake = CreateChoices()
        val firstWorkflow = CreationWorkflow(
            fake,
            WorkspaceDraft(step = CreationStep.AGENT),
            persistence::save,
            initialLastSpecialist = persistence.loadLastSpecialist(),
            persistLastSpecialist = persistence::saveLastSpecialist
        )
        var workflow by mutableStateOf(firstWorkflow)
        compose.setContent { IntentTheme { WorkspaceCreateScreen(workflow, {}, {}) } }
        waitText("Developer")
        assertEquals("developer", workflow.draft.value.specialist)
        choose("Specialist", "Specialist B")
        assertEquals("b", workflow.draft.value.specialist)
        assertEquals("b", persistence.loadLastSpecialist())
        tap("Create")
        compose.waitUntil { fake.created != null }
        assertEquals(
            "b",
            (fake.created!!["initialAgent"] as JsonObject)["specialist"]
                ?.toString()?.trim('"')
        )
        compose.runOnIdle {
            workflow = CreationWorkflow(
                fake,
                WorkspaceDraft(step = CreationStep.AGENT),
                persistence::save,
                initialLastSpecialist = persistence.loadLastSpecialist(),
                persistLastSpecialist = persistence::saveLastSpecialist
            )
        }
        waitText("Specialist B")
        assertEquals("b", workflow.draft.value.specialist)
    }

    @Test fun sendsHostProviderAndModelIdsAndRemembersThem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val persistence = CreationDraftStore(context, UUID.randomUUID().toString())
        val fake = CreateChoices()
        fun reopen() = CreationWorkflow(
            fake,
            WorkspaceDraft(step = CreationStep.AGENT),
            persistence::save,
            lastAgent = CreationAgentMemory(persistence.loadLastAgent(), persistence::saveLastAgent)
        )
        var workflow by mutableStateOf(reopen())
        compose.setContent { IntentTheme { WorkspaceCreateScreen(workflow, {}, {}) } }
        waitText("Provider A")
        choose("Provider", "Codex")
        choose("Model", "GPT Codex")
        choose("Reasoning", "low")
        screenshot("creation-agent-codex")
        tap("Create")
        compose.waitUntil { fake.created != null }
        val first = fake.created!!["initialAgent"] as JsonObject
        assertEquals("\"codex\"", first["provider"].toString())
        assertEquals("\"gpt-codex\"", first["model"].toString())
        assertEquals("\"low\"", first["reasoningEffort"].toString())
        assertEquals(CreationAgentChoice("codex", "gpt-codex", "low"), persistence.loadLastAgent())
        fake.created = null
        compose.runOnIdle { workflow = reopen() }
        waitText("GPT Codex")
        screenshot("creation-agent-remembered")
        tap("Create")
        compose.waitUntil { fake.created != null }
        assertEquals(first, fake.created!!["initialAgent"])
    }

    @Test fun failedCreateStaysEditableAndRetriesWithSameKeyLikeIos() {
        val fake = CreateChoices().apply { failCreate = true }
        val workflow = CreationWorkflow(
            fake,
            WorkspaceDraft(
                step = CreationStep.AGENT,
                repository = CreationRepository("intent-hq", "android", "main"),
                baseRef = "main",
                prompt = "Fix the creation flow"
            )
        )
        var created = ""
        var dark by mutableStateOf(false)
        compose.setContent {
            IntentTheme(dark) { WorkspaceCreateScreen(workflow, {}, { created = it }) }
        }
        waitText("Provider A")
        tap("Create")
        waitText("Connection lost before the host replied.")
        settleWindow()
        screenshot("creation-failed-alert")
        compose.runOnIdle { dark = true }
        settleWindow()
        screenshot("creation-failed-alert-dark")
        compose.runOnIdle { dark = false }
        compose.onNodeWithText("OK").performClick()
        compose.waitUntil { compose.onAllNodesWithText("OK").fetchSemanticsNodes().isEmpty() }
        settleWindow()
        compose.onNodeWithText("Create").assertIsEnabled()
        compose.onNodeWithContentDescription("Back").assertIsEnabled()
        assertEquals(0, compose.onAllNodesWithText("Retry").fetchSemanticsNodes().size)
        screenshot("creation-failed-editable")
        fake.failCreate = false
        tap("Create")
        compose.waitUntil(10_000) { created == "created" }
        assertEquals(2, fake.createKeys.size)
        assertEquals(fake.createKeys[0], fake.createKeys[1])
    }

    @Test fun attachmentSubmissionStaysLockedLikeIosVideoSubmission() {
        var closed = false
        val workflow = CreationWorkflow(
            CreateChoices(),
            WorkspaceDraft(
                step = CreationStep.AGENT,
                repository = CreationRepository("intent-hq", "android", "main"),
                baseRef = "main",
                prompt = "Read this",
                provider = "a",
                submitted = JsonObject(emptyMap()),
                workspaceId = "created",
                agentId = "agent",
                media = listOf(
                    CreationMedia("key", "/unused", "clip.mp4", "video/mp4", false)
                )
            )
        )
        compose.setContent {
            IntentTheme { WorkspaceCreateScreen(workflow, {}, {}, onClose = { closed = true }) }
        }
        waitText("Retry")
        compose.onNodeWithText("Retry").assertIsEnabled()
        screenshot("creation-attachments-locked")
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitUntil { closed }
    }

    // Dialog window fades are outside the Compose clock.
    private fun settleWindow() {
        Thread.sleep(WINDOW_ANIMATION_MS)
        compose.waitForIdle()
    }

    private fun choose(field: String, option: String) {
        compose.onNodeWithContentDescription(field).performScrollTo().performClick()
        waitText(option)
        compose.onAllNodesWithText(option).onLast().performClick()
    }

    private fun tap(text: String) {
        val node = compose.onNodeWithText(text)
        if (text != "Create" && text != "Next") node.performScrollTo()
        node.performClick()
    }
    private fun waitText(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }
    private fun screenshot(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?.let(::File) ?: File(instrumentation.targetContext.cacheDir, "screenshots")
        directory.mkdirs()
        instrumentation.uiAutomation.takeScreenshot().useBitmap { bitmap ->
            File(directory, "$name.png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
    }
}

private const val WINDOW_ANIMATION_MS = 600L

private inline fun Bitmap.useBitmap(block: (Bitmap) -> Unit) {
    try {
        block(this)
    } finally {
        recycle()
    }
}

private class CreateChoices : WorkspaceOperations {
    val listLoads = java.util.concurrent.atomic.AtomicInteger()
    val branchLoads = java.util.concurrent.atomic.AtomicInteger()

    @Volatile var exists = false

    @Volatile var failProviders = false

    @Volatile var created: JsonObject? = null

    @Volatile var sent: JsonObject? = null

    @Volatile var failCreate = false
    val createKeys = java.util.concurrent.CopyOnWriteArrayList<String>()
    override fun request(method: String, params: JsonObject): JsonObject {
        if (method == "github.repos.list") {
            listLoads.incrementAndGet()
        }
        if (method == "github.branches.list") branchLoads.incrementAndGet()
        if (method == "github.repos.search" && params["query"] == JsonPrimitive("other")) {
            return Json.parseToJsonElement(
                """{"repos":[{"owner":"intent-hq","name":"other-project"}]}"""
            ) as JsonObject
        }
        if (method == "providers.catalog" && failProviders) error("Disconnected")
        if (method == "workspace.create") {
            createKeys += params["idempotencyKey"].toString()
            if (failCreate) error("Connection lost before the host replied.")
            created = params
        }
        if (method == "agent.sendMessage") sent = params
        return Json.parseToJsonElement(
            when (method) {
                "agent.sendMessage" -> """{"success":true,"messageId":"message"}"""
                "repo.list" -> """{"repos":[]}"""
                "github.repos.list", "github.repos.search" ->
                    """
{"repos":[{"owner":"intent-hq",
"name":"android",
"defaultBranch":"main"}]}
"""
                "github.branches.list" -> """{"branches":["main","feature"]}"""
                "host.directoryStatus" -> """{"exists":$exists}"""
                "providers.catalog" ->
                    """
{"providers":[{"id":"a",
"shortName":"Provider A",
"visible":true,
"canBeDisabled":false},
{"id":"codex",
"visible":true,
"canBeDisabled":false}]}
"""
                "settings.get" -> """{"path":"providers.enabled","value":null}"""
                "host.providerAuthStatus" ->
                    """{"providers":[{"id":"a","authenticated":true},{"id":"codex"}]}"""
                "specialist.list" ->
                    """
{"specialists":[{"id":"architect","name":"Architect"},
{"id":"developer","name":"Developer"},
{"id":"b","name":"Specialist B"}]}
"""
                "models.list" -> if (params["providerId"] == JsonPrimitive("codex")) {
                    """{"models":[{"id":"gpt-codex","name":"GPT Codex","provider":"codex",
"effortLevels":["low"]}]}"""
                } else {
                    """
{"models":[{"id":"model",
"name":"Model A",
"provider":"a",
"effortLevels":["high",
"low"]}]}
"""
                }
                "workspace.create" ->
                    """
{"workspace":{"id":"created"},
"initialAgent":{"id":"agent"}}
"""
                else -> error("Unexpected request: $method")
            }
        ) as JsonObject
    }
    override fun events(workspaceId: String, receive: (JsonObject) -> Unit): Closeable =
        Closeable {}
}
