package dev.intentapp.android.attachments

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentScreen
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class LightboxImage(val file: File, val bitmap: Bitmap, val width: Int, val height: Int)

/**
 * iOS ImageLightboxView: black full-screen pages with only image actions and close in the corner.
 * Pinch, double tap and pan zoom. Swipe pages while unzoomed; swipe down or tap outside to close.
 */
@Composable
fun ImageLightbox(
    file: File,
    reference: MediaReference,
    gallery: List<MediaReference> = emptyList(),
    source: MediaSource? = null,
    onDismiss: () -> Unit
) {
    val pages = remember(reference, gallery, source) {
        if (source == null) listOf(reference) else galleryPages(reference, gallery)
    }
    val pager = rememberPagerState(pages.indexOf(reference)) { pages.size }
    val images = remember(pages) { mutableStateMapOf<Int, LightboxImage>() }
    val zoomed = remember(pages) { mutableStateMapOf<Int, Boolean>() }
    Dialog(
        onDismiss,
        DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            HorizontalPager(
                pager,
                Modifier.fillMaxSize().testTag("media.pager"),
                pageSpacing = PAGE_SPACING,
                beyondViewportPageCount = 1,
                userScrollEnabled = zoomed[pager.currentPage] != true
            ) { index ->
                LightboxPage(
                    reference = pages[index],
                    initialFile = file.takeIf { pages[index] == reference },
                    source = source,
                    pageCount = pages.size,
                    onLoaded = { images[index] = it },
                    onZoomedChange = { zoomed[index] = it },
                    onPage = { target ->
                        if (target in pages.indices) {
                            pager.requestScrollToPage(target)
                        }
                    },
                    index = index,
                    current = index == pager.currentPage,
                    onDismiss = onDismiss
                )
            }
            Row(
                Modifier.align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(ACTION_CONTAINER_PADDING),
                horizontalArrangement = Arrangement.spacedBy(ACTION_SPACING)
            ) {
                images[pager.currentPage]?.let { LightboxActions(it, pages[pager.currentPage]) }
                LightboxButton(R.drawable.intent_close, "Close image", onDismiss)
            }
        }
    }
}

@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod") // One page's gestures.
@Composable
private fun LightboxPage(
    reference: MediaReference,
    initialFile: File?,
    source: MediaSource?,
    pageCount: Int,
    onLoaded: (LightboxImage) -> Unit,
    onZoomedChange: (Boolean) -> Unit,
    onPage: (Int) -> Unit,
    index: Int,
    current: Boolean,
    onDismiss: () -> Unit
) {
    val position = if (pageCount > 1) "Image ${index + 1} of $pageCount" else null
    val store = remember(reference, source) {
        if (initialFile == null) source?.let { MediaLoadStore(it, reference) } else null
    }
    val load = store?.state?.collectAsState(Dispatchers.Main.immediate)?.value
    val file = initialFile ?: load?.file
    var image by remember(reference) { mutableStateOf<LightboxImage?>(null) }
    var failed by remember(reference) { mutableStateOf(false) }
    DisposableEffect(store) {
        store?.load()
        onDispose { store?.close() }
    }
    LaunchedEffect(file) {
        // Keep state publication on main even when the effect dispatcher is unconfined.
        withContext(Dispatchers.Main.immediate) {
            if (file == null) return@withContext
            val result = withContext(Dispatchers.IO) { runCatching { decodeLightboxImage(file) } }
            result.getOrNull()?.let {
                image = it
                onLoaded(it)
            }
            failed = result.isFailure
        }
    }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissThreshold = with(density) { DISMISS_DRAG_THRESHOLD.toPx() }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember(reference) { mutableStateOf(1f) }
    val offset = remember(reference) { Animatable(Offset.Zero, Offset.VectorConverter) }
    val pull = remember(reference) { Animatable(0f) }
    val fitted = image?.let {
        fittedSize(Size(it.bitmap.width.toFloat(), it.bitmap.height.toFloat()), viewport)
    }
    fun clamp(proposed: Offset, zoom: Float = scale): Offset {
        val size = fitted?.takeIf { zoom > 1f } ?: return Offset.Zero
        val maxX = maxOf(0f, (size.width * zoom - viewport.width) / 2)
        val maxY = maxOf(0f, (size.height * zoom - viewport.height) / 2)
        return Offset(proposed.x.coerceIn(-maxX, maxX), proposed.y.coerceIn(-maxY, maxY))
    }
    fun animateZoom(target: Float) {
        scale = target
        onZoomedChange(target > 1f)
        scope.launch { offset.animateTo(clamp(offset.value, target), spring()) }
    }
    val transform = rememberTransformableState { zoomChange, pan, _ ->
        if (image == null) return@rememberTransformableState
        scale = (scale * zoomChange).coerceIn(MIN_SCALE, MAX_SCALE)
        onZoomedChange(scale > 1f)
        scope.launch { offset.snapTo(clamp(offset.value + pan)) }
    }
    val drag = rememberDraggableState { delta ->
        scope.launch { pull.snapTo(maxOf(0f, pull.value + delta)) }
    }
    Box(
        Modifier.fillMaxSize()
            .onSizeChanged { viewport = it }
            .pointerInput(reference, fitted) {
                detectTapGestures(
                    onDoubleTap = {
                        if (image !=
                            null
                        ) {
                            animateZoom(if (scale > 1f) 1f else DOUBLE_TAP_SCALE)
                        }
                    },
                    onTap = { point ->
                        val size = fitted
                        val bounds = size?.let {
                            Rect(
                                Offset(
                                    (viewport.width - it.width * scale) / 2 + offset.value.x,
                                    (viewport.height - it.height * scale) / 2 + offset.value.y
                                ),
                                Size(it.width * scale, it.height * scale)
                            )
                        }
                        if (bounds == null || !bounds.contains(point)) onDismiss()
                    }
                )
            }
            .transformable(transform, canPan = { scale > 1f })
            .draggable(
                drag,
                Orientation.Vertical,
                enabled = scale <= 1f,
                onDragStopped = {
                    if (pull.value > dismissThreshold) onDismiss() else pull.animateTo(0f, spring())
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        val loaded = image
        when {
            loaded != null -> Image(
                loaded.bitmap.asImageBitmap(),
                null,
                Modifier.fillMaxSize()
                    .testTag("file.image")
                    .then(
                        if (current) {
                            Modifier.semantics {
                                contentDescription = "Image preview"
                                stateDescription =
                                    listOfNotNull(
                                        position,
                                        "${(scale * PERCENT).toInt()} percent zoom"
                                    )
                                        .joinToString(", ")
                                customActions = lightboxActions(index, pageCount, scale, onPage) {
                                    animateZoom(1f)
                                }
                            }
                        } else {
                            Modifier.clearAndSetSemantics {}
                        }
                    )
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.value.x
                        translationY = offset.value.y + pull.value
                    },
                contentScale = ContentScale.Fit
            )
            failed || load?.error != null -> Text(
                "Cannot load image.",
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium
            )
            else -> CircularProgressIndicator(color = Color.White)
        }
    }
}

@Composable
private fun LightboxActions(image: LightboxImage, reference: MediaReference) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by remember { mutableStateOf(false) }
    val save =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("image/*")
        ) { uri ->
            if (uri != null) {
                scope.launch {
                    val result =
                        withContext(Dispatchers.IO) {
                            runCatching { writeImage(context, image.file, uri) }
                        }
                    val message = if (result.isSuccess) "Image saved." else "Cannot save image."
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    Box {
        LightboxButton(R.drawable.ic_more, "Image actions") { expanded = true }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(MENU_RADIUS),
            containerColor = IntentScreen.surface
        ) {
            LightboxMenuItem("Save Image", R.drawable.ic_download) {
                expanded = false
                save.launch(reference.path?.substringAfterLast('/') ?: reference.name)
            }
            LightboxMenuItem("Copy Image", R.drawable.ic_copy) {
                expanded = false
                scope.launch {
                    val result =
                        withContext(Dispatchers.IO) {
                            runCatching { copyImage(context, image.file) }
                        }
                    // Android 13+ confirms clipboard writes itself.
                    val systemConfirms = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                    if (result.isFailure || !systemConfirms) {
                        val message =
                            if (result.isSuccess) "Image copied." else "Cannot copy image."
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            LightboxMenuItem("Share Image", R.drawable.ic_upload) {
                expanded = false
                runCatching { shareImage(context, image.file) }
            }
            HorizontalDivider()
            LightboxInfo("${image.width} × ${image.height}")
            LightboxInfo(Formatter.formatShortFileSize(context, image.file.length()))
        }
    }
}

@Composable
private fun LightboxMenuItem(label: String, icon: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = {
            Text(label, style = MaterialTheme.typography.bodyLarge, color = IntentScreen.text)
        },
        trailingIcon = {
            Icon(
                painterResource(icon),
                null,
                Modifier.size(MENU_ICON_SIZE),
                tint = IntentScreen.text
            )
        },
        onClick = onClick
    )
}

@Composable
private fun LightboxInfo(text: String) {
    Text(
        text,
        Modifier.padding(horizontal = MENU_INFO_HORIZONTAL, vertical = MENU_INFO_VERTICAL),
        style = MaterialTheme.typography.bodyMedium,
        color = IntentScreen.secondaryText
    )
}

@Composable
private fun LightboxButton(icon: Int, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(TAP_TARGET).clickable(onClick = onClick).semantics {
            contentDescription =
                label
        },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.clip(CircleShape)
                .background(Color.White.copy(alpha = ACTION_BACKGROUND_ALPHA))
                .padding(ACTION_BUTTON_PADDING)
        ) {
            Icon(painterResource(icon), null, Modifier.size(ACTION_ICON_SIZE), tint = Color.White)
        }
    }
}

private fun lightboxActions(
    index: Int,
    pageCount: Int,
    scale: Float,
    onPage: (Int) -> Unit,
    onResetZoom: () -> Unit
): List<CustomAccessibilityAction> = listOfNotNull(
    CustomAccessibilityAction("Previous Image") {
        onPage(index - 1)
        true
    }.takeIf { index > 0 },
    CustomAccessibilityAction("Next Image") {
        onPage(index + 1)
        true
    }.takeIf {
        index <
            pageCount - 1
    },
    CustomAccessibilityAction("Reset Zoom") {
        onResetZoom()
        true
    }.takeIf { scale > 1f }
)

private fun decodeLightboxImage(file: File): LightboxImage {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    return LightboxImage(
        file,
        decodePhoto(file, LIGHTBOX_MAX_EDGE),
        bounds.outWidth,
        bounds.outHeight
    )
}

private fun fittedSize(image: Size, viewport: IntSize): Size? {
    if (image.isEmpty() || viewport.width <= 0 || viewport.height <= 0) return null
    val ratio = minOf(viewport.width / image.width, viewport.height / image.height)
    return Size(image.width * ratio, image.height * ratio)
}

private fun shareImage(context: android.content.Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.attachments", file)
    val intent = Intent(Intent.ACTION_SEND).setType("image/*")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Share image"))
}

// iOS ImageLightboxView and Constants.Conversation.ImageLightbox.
private const val MIN_SCALE = 1f
private const val MAX_SCALE = 5f
private const val DOUBLE_TAP_SCALE = 2.5f
private const val PERCENT = 100
private const val LIGHTBOX_MAX_EDGE = 2048
private const val ACTION_BACKGROUND_ALPHA = 0.15f
private val DISMISS_DRAG_THRESHOLD = 120.dp
private val PAGE_SPACING = 24.dp
private val ACTION_SPACING = 8.dp
private val ACTION_CONTAINER_PADDING = 12.dp
private val ACTION_BUTTON_PADDING = 10.dp
private val ACTION_ICON_SIZE = 17.dp
private val TAP_TARGET = 48.dp
private val MENU_RADIUS = 20.dp
private val MENU_ICON_SIZE = 20.dp
private val MENU_INFO_HORIZONTAL = 12.dp
private val MENU_INFO_VERTICAL = 8.dp
