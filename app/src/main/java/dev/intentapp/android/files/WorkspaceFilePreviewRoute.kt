package dev.intentapp.android.files

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import dev.intentapp.android.attachments.MediaReference
import dev.intentapp.android.attachments.decodePhoto
import dev.intentapp.android.attachments.openMedia
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.navigation.CompactAppBar
import dev.intentapp.android.navigation.LocalChromeActions
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** Full-screen child route; the Context composition retains its scroll and tree state. */
@Composable
fun WorkspaceFilePreviewRoute(source: WorkspaceFileSource, path: String, onBack: () -> Unit) {
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        CompositionLocalProvider(LocalChromeActions provides emptyList()) {
            Surface(Modifier.fillMaxSize(), color = IntentScreen.canvas) {
                Column {
                    CompactAppBar(path.substringAfterLast('/'), onBack)
                    FilePreviewBody(source, path, Modifier.weight(1f))
                }
            }
        }
    }
}

internal sealed interface FilePreviewContent {
    data class TextFile(val text: String, val path: String = "") : FilePreviewContent
    data class ImageFile(val bitmap: Bitmap) : FilePreviewContent
    data class PdfFile(val file: File) : FilePreviewContent
    data class VideoFile(val file: File) : FilePreviewContent
    data class VideoStream(val stream: VideoPlaybackSource.RemoteStream) : FilePreviewContent
    data class HtmlFile(val text: String) : FilePreviewContent
    data class DocumentFile(val file: File) : FilePreviewContent
    data object Unsupported : FilePreviewContent
}

internal data class PreviewState(
    val file: File? = null,
    val content: FilePreviewContent? = null,
    val error: String? = null
)

@Suppress("TooGenericExceptionCaught") // RPC, file, and decoder failures share the retry state.
@Composable
private fun FilePreviewBody(source: WorkspaceFileSource, path: String, modifier: Modifier) {
    val context = LocalContext.current
    var attempt by remember(path, source) { mutableStateOf(0) }
    var state by remember(path, source) { mutableStateOf(PreviewState()) }
    var openError by remember(path) { mutableStateOf<String?>(null) }
    var exportDirectory by remember(path, source) { mutableStateOf<File?>(null) }
    LaunchedEffect(path, source, attempt) {
        state = PreviewState()
        val directory = Files.createTempDirectory(
            File(context.cacheDir, "attachments").apply {
                mkdirs()
            }.toPath(),
            "preview-"
        ).toFile()
        exportDirectory = directory
        try {
            state = runInterruptible(Dispatchers.IO) { loadPreview(source, path, directory) }
            awaitCancellation()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            state = PreviewState(error = previewError(path))
        } finally {
            exportDirectory = null
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                directory.deleteRecursively()
            }
        }
    }
    Column(modifier.fillMaxSize()) {
        val localFile = state.file
        if (localFile != null && state.content !is FilePreviewContent.DocumentFile) {
            OpenPreviewButton(localFile, path, state.content is FilePreviewContent.PdfFile) {
                openError = it
            }
        } else if (state.content is FilePreviewContent.VideoStream) {
            OpenStreamButton(source, path, exportDirectory) { openError = it }
        }
        openError?.let { Text(it, color = IntentScreen.error) }
        if (state.content is FilePreviewContent.ImageFile) {
            state.file?.let {
                dev.intentapp.android.attachments.ImageFileActions(
                    it,
                    MediaReference(it.name, true, path = path)
                )
            }
        }
        PreviewContent(
            state,
            MediaReference(path.substringAfterLast('/'), false, path = path)
        ) { attempt++ }
    }
}

@Composable
private fun OpenPreviewButton(
    file: File,
    path: String,
    isPdf: Boolean,
    onError: (String?) -> Unit
) {
    val context = LocalContext.current
    TextButton(onClick = {
        onError(null)
        runCatching {
            openMedia(
                context,
                file,
                MediaReference(
                    file.name,
                    false,
                    path = path,
                    mimeType = if (isPdf) "application/pdf" else null
                )
            )
        }.onFailure { onError("No app can open this file.") }
    }) {
        Text(if (isPdf) "Open PDF in another app" else "Open in another app")
    }
}

@Composable
private fun OpenStreamButton(
    source: WorkspaceFileSource,
    path: String,
    exportDirectory: File?,
    onError: (String?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember(path, source) { mutableStateOf(false) }
    TextButton(
        onClick = {
            val directory = exportDirectory ?: return@TextButton
            onError(null)
            exporting = true
            scope.launch {
                val downloaded = withContext(Dispatchers.IO) {
                    runCatching {
                        source.download(
                            path,
                            directory,
                            previewByteLimit(WorkspacePreviewKind.VIDEO)
                        )
                    }
                }
                exporting = false
                val file = downloaded.getOrNull()
                if (file == null) {
                    onError("Cannot download video.")
                } else {
                    runCatching {
                        openMedia(context, file, MediaReference(file.name, false, path = path))
                    }.onFailure { onError("No app can open this file.") }
                }
            }
        },
        enabled = !exporting
    ) { Text(if (exporting) "Downloading…" else "Open in another app") }
}

@Composable
internal fun ColumnScope.PreviewContent(
    state: PreviewState,
    reference: MediaReference,
    onRetry: () -> Unit
) {
    when (val content = state.content) {
        is FilePreviewContent.PdfFile -> WorkspacePdfPreview(content.file, Modifier.weight(1f))
        is FilePreviewContent.DocumentFile ->
            WorkspaceDocumentPreview(content.file, reference, Modifier.weight(1f))
        is FilePreviewContent.VideoFile -> WorkspaceVideoPreview(content.file, Modifier.weight(1f))
        is FilePreviewContent.VideoStream ->
            WorkspaceVideoPreview(content.stream, Modifier.weight(1f))
        is FilePreviewContent.HtmlFile -> WorkspaceHtmlPreview(content.text, Modifier.weight(1f))
        is FilePreviewContent.TextFile -> WorkspaceTextPreview(
            content.text,
            Modifier.weight(1f),
            path = content.path
        )
        is FilePreviewContent.ImageFile -> WorkspaceImagePreview(
            content.bitmap,
            Modifier.weight(1f)
        )
        FilePreviewContent.Unsupported -> Text(
            "Preview not available yet for this file.",
            Modifier.padding(IntentScreen.pageInsets)
        )
        null -> if (state.error == null) {
            Text("Loading file…", Modifier.padding(IntentScreen.pageInsets))
        } else {
            Column(Modifier.padding(IntentScreen.pageInsets)) {
                Text(requireNotNull(state.error), color = IntentScreen.error)
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
}

private fun loadPreview(source: WorkspaceFileSource, path: String, directory: File): PreviewState {
    val kind = workspacePreviewKind(path)
    if (kind == WorkspacePreviewKind.VIDEO) {
        source.prepareVideoStream(path)?.let { stream ->
            return PreviewState(content = FilePreviewContent.VideoStream(stream))
        }
    }
    val file = source.download(
        path,
        directory,
        previewByteLimit(kind)
    )
    return PreviewState(file, previewContent(file, kind))
}

internal fun previewContent(file: File, kind: WorkspacePreviewKind): FilePreviewContent {
    check(file.length() <= previewByteLimit(kind))
    return when (kind) {
        WorkspacePreviewKind.PDF -> FilePreviewContent.PdfFile(file)
        WorkspacePreviewKind.DOCUMENT -> FilePreviewContent.DocumentFile(file)
        WorkspacePreviewKind.VIDEO -> FilePreviewContent.VideoFile(file)
        WorkspacePreviewKind.HTML -> FilePreviewContent.HtmlFile(readWorkspaceText(file))
        WorkspacePreviewKind.IMAGE -> FilePreviewContent.ImageFile(
            decodePhoto(file, IMAGE_MAX_EDGE)
        )
        WorkspacePreviewKind.TEXT -> runCatching {
            FilePreviewContent.TextFile(readWorkspaceText(file), file.name)
        }
            .getOrElse { FilePreviewContent.Unsupported }
        WorkspacePreviewKind.UNSUPPORTED -> FilePreviewContent.Unsupported
    }
}

private fun previewError(path: String): String = when (workspacePreviewKind(path)) {
    WorkspacePreviewKind.TEXT ->
        "Cannot load text. Check your connection and retry. " +
            "Text previews support UTF-8 files up to 5 MiB."
    else ->
        "Cannot load file. Check your connection and retry. " +
            "Preview size limit: ${previewByteLimit(
                workspacePreviewKind(path)
            ) / BYTES_PER_MIB} MiB."
}

private const val BYTES_PER_MIB = 1024 * 1024
