package dev.intentapp.android.attachments

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.files.FilePreviewContent
import dev.intentapp.android.files.PreviewContent
import dev.intentapp.android.files.PreviewState
import dev.intentapp.android.files.WorkspacePreviewKind
import dev.intentapp.android.files.previewContent
import dev.intentapp.android.files.workspacePreviewKind
import dev.intentapp.android.navigation.CompactAppBar
import dev.intentapp.android.navigation.LocalChromeActions
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

fun mediaPreviewKind(reference: MediaReference): WorkspacePreviewKind = when {
    reference.asset != null && reference.image -> WorkspacePreviewKind.IMAGE
    reference.mimeType == "application/pdf" -> WorkspacePreviewKind.PDF
    reference.mimeType == "text/html" -> WorkspacePreviewKind.HTML
    reference.mimeType?.startsWith("video/") == true -> WorkspacePreviewKind.VIDEO
    reference.mimeType?.startsWith("image/") == true -> WorkspacePreviewKind.IMAGE
    else -> workspacePreviewKind(reference.path ?: reference.name).let {
        if (reference.image && it == WorkspacePreviewKind.TEXT) WorkspacePreviewKind.IMAGE else it
    }
}

/** Reuses the Files renderers. The attachment cache retains the file across dismissal. */
@Composable
fun MediaViewerRoute(
    file: File,
    reference: MediaReference,
    gallery: List<MediaReference> = emptyList(),
    source: MediaSource? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val pages = remember(reference, gallery, source) {
        if (source == null) listOf(reference) else galleryPages(reference, gallery)
    }
    val pager = rememberPagerState(pages.indexOf(reference)) { pages.size }
    val states = remember(pages) { mutableStateMapOf<MediaReference, PreviewState>() }
    val zoomed = remember(pages) { mutableStateMapOf<Int, Boolean>() }
    var openError by remember { mutableStateOf(false) }
    val current = pages[pager.currentPage]
    val state = states[current]
    LaunchedEffect(pager.currentPage) { openError = false }
    Dialog(onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalChromeActions provides emptyList()) {
            Surface(Modifier.fillMaxSize()) {
                Column {
                    CompactAppBar(current.name, onBack)
                    val currentFile = state?.file
                    TextButton(
                        onClick = {
                            currentFile?.let {
                                runCatching { openMedia(context, it, current) }
                                    .onFailure { openError = true }
                            }
                        },
                        enabled = currentFile != null
                    ) { Text("Open in another app") }
                    if (openError) Text("No app can open this file.")
                    if (currentFile != null && state?.content is FilePreviewContent.ImageFile) {
                        key(current) { ImageFileActions(currentFile, current) }
                    }
                    HorizontalPager(
                        pager,
                        Modifier.weight(1f).testTag("media.pager"),
                        userScrollEnabled = zoomed[pager.currentPage] != true,
                        beyondViewportPageCount = 1
                    ) { index ->
                        val page = pages[index]
                        MediaViewerPage(
                            page,
                            file.takeIf { page == reference },
                            source,
                            onState = { states[page] = it },
                            onZoomedChange = { zoomed[index] = it }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaViewerPage(
    reference: MediaReference,
    initialFile: File?,
    source: MediaSource?,
    onState: (PreviewState) -> Unit,
    onZoomedChange: (Boolean) -> Unit
) {
    val store = remember(reference, source) {
        if (initialFile == null) source?.let { MediaLoadStore(it, reference) } else null
    }
    val load = store?.state?.collectAsState(Dispatchers.Main.immediate)?.value
    val file = initialFile ?: load?.file
    var state by remember(reference) { mutableStateOf(PreviewState(file)) }
    var attempt by remember(reference) { mutableStateOf(0) }
    DisposableEffect(store) {
        store?.load()
        onDispose { store?.close() }
    }
    LaunchedEffect(reference, file, load?.error, attempt) {
        // Keep state publication on main even when the effect dispatcher is unconfined.
        withContext(Dispatchers.Main.immediate) {
            state = PreviewState(file, error = load?.error)
            onState(state)
            if (file == null) return@withContext
            val result = withContext(Dispatchers.IO) {
                runCatching { previewContent(file, mediaPreviewKind(reference)) }
            }
            state = PreviewState(
                file,
                result.getOrNull(),
                result.exceptionOrNull()?.let { "Cannot preview file." }
            )
            onState(state)
        }
    }
    Column(Modifier.fillMaxSize()) {
        PreviewContent(state, onZoomedChange) {
            if (file == null) store?.load() else attempt++
        }
    }
}
