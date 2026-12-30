package dev.intentapp.android.attachments

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.files.FilePreviewContent
import dev.intentapp.android.files.PreviewContent
import dev.intentapp.android.files.PreviewState
import dev.intentapp.android.files.VideoPlaybackSource
import dev.intentapp.android.files.WorkspacePreviewKind
import dev.intentapp.android.files.WorkspaceVideoPreview
import dev.intentapp.android.files.officeMimeTypes
import dev.intentapp.android.files.previewContent
import dev.intentapp.android.files.workspacePreviewKind
import dev.intentapp.android.navigation.CompactAppBar
import dev.intentapp.android.navigation.LocalChromeActions
import java.io.File
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun mediaPreviewKind(reference: MediaReference): WorkspacePreviewKind =
    mimePreviewKind(reference.mimeType)
        ?: reference.asset?.let { asset ->
            val assetKind = workspacePreviewKind(asset.assetId)
            when {
                assetKind == WorkspacePreviewKind.VIDEO -> WorkspacePreviewKind.VIDEO
                reference.image -> WorkspacePreviewKind.IMAGE
                else -> assetKind
            }
        }
        ?: workspacePreviewKind(reference.path ?: reference.name).let {
            if (reference.image && it == WorkspacePreviewKind.TEXT) {
                WorkspacePreviewKind.IMAGE
            } else {
                it
            }
        }

private fun mimePreviewKind(mimeType: String?): WorkspacePreviewKind? = when {
    mimeType == "application/pdf" -> WorkspacePreviewKind.PDF
    mimeType == "text/html" -> WorkspacePreviewKind.HTML
    mimeType in officeMimeTypes.values -> WorkspacePreviewKind.DOCUMENT
    mimeType?.startsWith("video/") == true -> WorkspacePreviewKind.VIDEO
    mimeType?.startsWith("image/") == true -> WorkspacePreviewKind.IMAGE
    else -> null
}

/** Reuses the Files renderers. The attachment cache retains the file across dismissal. */
@Composable
fun MediaViewerRoute(file: File, reference: MediaReference, onBack: () -> Unit) {
    val context = LocalContext.current
    var state by remember(file, reference) { mutableStateOf(PreviewState(file)) }
    var attempt by remember(file, reference) { mutableStateOf(0) }
    var openError by remember { mutableStateOf(false) }
    LaunchedEffect(file, reference, attempt) {
        // Keep state publication on main even when the effect dispatcher is unconfined.
        withContext(Dispatchers.Main.immediate) {
            state = PreviewState(file)
            val result = withContext(Dispatchers.IO) {
                runCatching { previewContent(file, mediaPreviewKind(reference)) }
            }
            state =
                PreviewState(
                    file,
                    result.getOrNull(),
                    result.exceptionOrNull()?.let {
                        "Cannot preview file."
                    }
                )
        }
    }
    Dialog(onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalChromeActions provides emptyList()) {
            Surface(Modifier.fillMaxSize()) {
                Column {
                    CompactAppBar(reference.name, onBack)
                    if (mediaPreviewKind(reference) != WorkspacePreviewKind.DOCUMENT) {
                        TextButton(onClick = {
                            runCatching { openMedia(context, file, reference) }
                                .onFailure { openError = true }
                        }) { Text("Open in another app") }
                    }
                    if (openError) Text("No app can open this file.")
                    if (state.content is FilePreviewContent.ImageFile) {
                        ImageFileActions(
                            file,
                            reference
                        )
                    }
                    PreviewContent(state, reference) { attempt++ }
                }
            }
        }
    }
}

/** Streams a video directly over `/media/<ticket>` with optional on-demand export download. */
@Composable
fun MediaViewerRoute(
    stream: VideoPlaybackSource.RemoteStream,
    reference: MediaReference,
    onDownload: (() -> CompletableFuture<File>)? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }
    var openError by remember { mutableStateOf<String?>(null) }
    Dialog(onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalChromeActions provides emptyList()) {
            Surface(Modifier.fillMaxSize()) {
                Column {
                    CompactAppBar(reference.name, onBack)
                    if (onDownload != null) {
                        TextButton(
                            onClick = {
                                openError = null
                                exporting = true
                                scope.launch {
                                    val downloaded = withContext(Dispatchers.IO) {
                                        runCatching { onDownload().join() }
                                    }
                                    exporting = false
                                    val file = downloaded.getOrNull()
                                    if (file == null) {
                                        openError = "Cannot download video."
                                    } else {
                                        runCatching { openMedia(context, file, reference) }
                                            .onFailure { openError = "No app can open this file." }
                                    }
                                }
                            },
                            enabled = !exporting
                        ) { Text(if (exporting) "Downloading…" else "Open in another app") }
                    }
                    openError?.let { Text(it) }
                    WorkspaceVideoPreview(stream, Modifier.weight(1f))
                }
            }
        }
    }
}
