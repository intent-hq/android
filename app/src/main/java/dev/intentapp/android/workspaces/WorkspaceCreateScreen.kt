package dev.intentapp.android.workspaces

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.intentapp.android.attachments.PhotoAttachmentStore
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.intentPageInsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Route state, independent creation gates, and transport failure presentation.
@Suppress("LongMethod", "CyclomaticComplexMethod", "TooGenericExceptionCaught")
@Composable
fun WorkspaceCreateScreen(
    workflow: CreationWorkflow,
    onBusy: (Boolean) -> Unit,
    onCreated: (String) -> Unit,
    photos: PhotoAttachmentStore? = null,
    onClose: () -> Unit = {}
) {
    val draft by workflow.draft.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    var createReady by remember(draft.step) { mutableStateOf(false) }
    val submit: () -> Unit = {
        error = null
        if (draft.submitted == null) {
            val media = photos?.state?.value?.photos.orEmpty().mapNotNull { photo ->
                val description = photo.description ?: return@mapNotNull null
                val file = photo.file ?: return@mapNotNull null
                if (photo.placed == null) return@mapNotNull null
                CreationMedia(
                    photo.key,
                    file.path,
                    description.name,
                    description.mimeType,
                    description.image
                )
            }
            workflow.update(draft.copy(media = (draft.media + media).distinctBy { it.key }))
        }
        busy = true
        onBusy(true)
        scope.launch {
            try {
                val id =
                    withContext(NonCancellable + Dispatchers.IO) { workflow.create() }
                photos?.consume()
                onCreated(id)
            } catch (failure: Exception) {
                workflow.update(workflow.draft.value.retryable())
                error = failure.message ?: "An unknown error occurred."
            } finally {
                busy = false
                onBusy(false)
            }
        }
    }
    androidx.compose.runtime.DisposableEffect(photos) {
        onDispose {
            photos?.state?.value?.photos?.filter { it.placed == null }?.forEach {
                photos.remove(it.key)
            }
        }
    }
    // Like an iOS video submission: a create with attachments continues until it is confirmed.
    val continuing = draft.submitted != null && draft.media.isNotEmpty()
    BackHandler(draft.step != CreationStep.REPOSITORY || busy) {
        when {
            busy -> Unit
            continuing -> onClose()
            draft.submitted == null -> workflow.update(draft.back())
        }
    }
    var next by remember { mutableStateOf<CreationNext?>(null) }
    val repositoryStep = draft.step == CreationStep.REPOSITORY
    // iOS CreateWorkspaceView: a titled page per step over Close/Back and Next/Create controls.
    Surface(
        Modifier.fillMaxSize(),
        color = IntentScreen.canvas,
        contentColor = IntentScreen.text
    ) {
        Column(Modifier.fillMaxSize().imePadding()) {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).intentPageInsets(),
                verticalArrangement = Arrangement.spacedBy(CREATION_SECTION_SPACING)
            ) {
                when (draft.step) {
                    CreationStep.REPOSITORY -> CreationRepositories(workflow, !busy) { next = it }
                    CreationStep.BRANCH -> CreationBranches(workflow, !busy) { next = it }
                    CreationStep.NEW_REPOSITORY -> CreationNewRepository(workflow, !busy) {
                        next = it
                    }
                    CreationStep.AGENT -> {
                        CreationHeading("Create Workspace")
                        CreationAgent(
                            workflow,
                            photos,
                            !busy && draft.submitted == null,
                            { createReady = it }
                        )
                    }
                }
                if (continuing && !busy) {
                    Text(CONTINUE_SUBMISSION, style = MaterialTheme.typography.bodyMedium)
                }
            }
            val action = when {
                draft.step != CreationStep.AGENT -> next
                busy -> CreationNext("Creating…", false, submit)
                continuing -> CreationNext(
                    if (draft.messageId.isBlank()) "Retry" else "Check status",
                    true,
                    submit
                )
                else -> CreationNext("Create", createReady, submit)
            }
            CreationBottomBar(
                back = if (repositoryStep || continuing) {
                    CreationNext("Close", !busy, onClose)
                } else {
                    CreationNext("Back", !busy && draft.submitted == null) {
                        workflow.update(draft.back())
                    }
                },
                backIsClose = repositoryStep || continuing,
                next = action
            )
        }
    }
    error?.let {
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text("Error") },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } }
        )
    }
}

private val CREATION_SECTION_SPACING = 32.dp
private const val CONTINUE_SUBMISSION =
    "Your prompt and attachments are saved. " +
        "Continue this submission before starting another workspace."
