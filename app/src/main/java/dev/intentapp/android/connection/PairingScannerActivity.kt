package dev.intentapp.android.connection

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Size
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import dev.intent.core.protocol.pairing.PairingPayload
import dev.intentapp.android.R
import dev.intentapp.android.design.IntentTheme
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

private const val EXTRA_SCAN_RESULT = "dev.intentapp.android.SCAN_RESULT"
private const val TARGET_ANALYSIS_WIDTH = 1920
private const val TARGET_ANALYSIS_HEIGHT = 1080
private const val ERROR_AUTO_CLEAR_MILLIS = 4_000L
private const val SCRIM_ALPHA = 0.55f
private const val CLOSE_FILL_ALPHA = 0.18f
private const val GUIDE_MAX_HEIGHT_RATIO = 0.5f
private val GUIDE_HORIZONTAL_INSET = 32.dp
private val GUIDE_MAX_SIDE = 320.dp
private val GUIDE_CORNER_RADIUS = 20.dp
private val BRACKET_ARM_LENGTH = 28.dp
private val BRACKET_STROKE_WIDTH = 3.5.dp
private val INSTRUCTION_TOP_PADDING = 28.dp
private val CLOSE_BUTTON_SIZE = 48.dp
private val CLOSE_ICON_SIZE = 20.dp
private val CLOSE_INSET = 16.dp
private const val ARC_TOP_LEFT_START = 180f
private const val ARC_TOP_RIGHT_START = 270f
private const val ARC_BOTTOM_RIGHT_START = 0f
private const val ARC_BOTTOM_LEFT_START = 90f
private const val ARC_SWEEP = 90f

@Suppress("MagicNumber")
private val WARNING_COLOR = Color(0xFFFFB74D)

internal sealed interface PairingScanDecision {
    data class Valid(val code: String) : PairingScanDecision
    data class Invalid(val message: String) : PairingScanDecision
}

internal fun evaluateScannedQrCode(raw: String): PairingScanDecision {
    val trimmed = raw.trim()
    return when {
        PairingPayload.parse(trimmed) != null -> PairingScanDecision.Valid(trimmed)
        trimmed.startsWith("intent://node", ignoreCase = true) ->
            PairingScanDecision.Invalid(NODE_INVITE_QR_ERROR)
        else -> PairingScanDecision.Invalid(INVALID_PAIRING_LINK_ERROR)
    }
}

class ScanPairingCodeContract : ActivityResultContract<Unit, String?>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(context, PairingScannerActivity::class.java)

    override fun parseResult(resultCode: Int, intent: Intent?): String? =
        if (resultCode == Activity.RESULT_OK) intent?.getStringExtra(EXTRA_SCAN_RESULT) else null
}

/** Full-screen CameraX + ML Kit QR scanner supporting light and inverted dark-terminal codes. */
class PairingScannerActivity : ComponentActivity() {
    private var hasCameraPermission by mutableStateOf(false)
    private var permissionRequested by mutableStateOf(false)
    private val delivered = AtomicBoolean(false)

    private val requestPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasCameraPermission = granted
            permissionRequested = true
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        hasCameraPermission = hasPermission()
        if (!hasCameraPermission) requestPermission.launch(Manifest.permission.CAMERA)
        setContent {
            IntentTheme(darkTheme = true) {
                PairingScannerScreen(
                    hasPermission = hasCameraPermission,
                    permissionRequested = permissionRequested,
                    onRequestPermission = { requestPermission.launch(Manifest.permission.CAMERA) },
                    onOpenSettings = ::openAppSettings,
                    onValidCode = ::deliverResult,
                    onClose = ::cancelScan
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hasCameraPermission = hasPermission()
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
        )
    }

    private fun deliverResult(code: String) {
        if (!delivered.compareAndSet(false, true)) return
        setResult(RESULT_OK, Intent().putExtra(EXTRA_SCAN_RESULT, code))
        finish()
    }

    private fun cancelScan() {
        setResult(RESULT_CANCELED)
        finish()
    }
}

@Suppress("LongParameterList")
@Composable
private fun PairingScannerScreen(
    hasPermission: Boolean,
    permissionRequested: Boolean,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onValidCode: (String) -> Unit,
    onClose: () -> Unit
) {
    var invalidError by remember { mutableStateOf<Pair<Long, String>?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(invalidError?.first) {
        if (invalidError != null) {
            delay(ERROR_AUTO_CLEAR_MILLIS)
            invalidError = null
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        when {
            hasPermission && cameraError == null -> {
                QrCameraView(
                    onCodeDetected = { raw ->
                        when (val decision = evaluateScannedQrCode(raw)) {
                            is PairingScanDecision.Valid -> onValidCode(decision.code)
                            is PairingScanDecision.Invalid ->
                                invalidError = System.nanoTime() to decision.message
                        }
                    },
                    onCameraError = { cameraError = it }
                )
                ScannerGuideOverlay(errorMessage = invalidError?.second)
            }
            cameraError != null -> ScannerMessageView(
                message = cameraError ?: "Camera unavailable.",
                actionLabel = null,
                onAction = {}
            )
            permissionRequested -> ScannerMessageView(
                message = "Camera access is needed to scan the pairing QR code.",
                actionLabel = "Open Settings",
                onAction = onOpenSettings
            )
            else -> ScannerMessageView(
                message = "Allow camera access to scan the pairing QR code.",
                actionLabel = "Allow Camera",
                onAction = onRequestPermission
            )
        }
        ScannerCloseButton(
            onClose = onClose,
            modifier = Modifier
                .align(Alignment.TopStart)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(CLOSE_INSET)
        )
    }
}

@SuppressLint("ClickableViewAccessibility")
@Composable
private fun QrCameraView(onCodeDetected: (String) -> Unit, onCameraError: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember(context) {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    DisposableEffect(lifecycleOwner, previewView) {
        val executor = Executors.newSingleThreadExecutor()
        val scanner = BarcodeScanning.getClient(
            BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build()
        )
        val cameraProviderFuture = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        var disposed = false

        cameraProviderFuture.addListener(
            {
                if (disposed) return@addListener
                try {
                    val boundProvider = cameraProviderFuture.get()
                    provider = boundProvider
                    val camera = bindScannerCamera(
                        boundProvider,
                        lifecycleOwner,
                        previewView,
                        executor,
                        scanner,
                        onCodeDetected
                    )
                    installTapToFocus(previewView, camera)
                } catch (_: ExecutionException) {
                    onCameraError("Unable to start the camera. Try manual entry instead.")
                } catch (_: InterruptedException) {
                    onCameraError("Unable to start the camera. Try manual entry instead.")
                } catch (_: IllegalStateException) {
                    onCameraError("Unable to start the camera. Try manual entry instead.")
                } catch (_: IllegalArgumentException) {
                    onCameraError("No camera available on this device.")
                }
            },
            ContextCompat.getMainExecutor(context)
        )

        onDispose {
            disposed = true
            previewView.setOnTouchListener(null)
            provider?.unbindAll()
            scanner.close()
            executor.shutdown()
        }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}

@Suppress("LongParameterList")
private fun bindScannerCamera(
    provider: ProcessCameraProvider,
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    previewView: PreviewView,
    executor: java.util.concurrent.ExecutorService,
    scanner: BarcodeScanner,
    onCodeDetected: (String) -> Unit
): Camera {
    val preview = Preview.Builder().build().also {
        it.surfaceProvider = previewView.surfaceProvider
    }
    val resolutionSelector = ResolutionSelector.Builder()
        .setResolutionStrategy(
            ResolutionStrategy(
                Size(TARGET_ANALYSIS_WIDTH, TARGET_ANALYSIS_HEIGHT),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
            )
        )
        .build()
    val analysis = ImageAnalysis.Builder()
        .setResolutionSelector(resolutionSelector)
        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
        .build()
        .also { useCase ->
            useCase.setAnalyzer(executor) { imageProxy ->
                analyzeQrFrame(imageProxy, scanner, onCodeDetected)
            }
        }
    val selector = if (provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
        CameraSelector.DEFAULT_BACK_CAMERA
    } else {
        CameraSelector.Builder().build()
    }
    provider.unbindAll()
    return provider.bindToLifecycle(lifecycleOwner, selector, preview, analysis)
}

@OptIn(ExperimentalGetImage::class)
private fun analyzeQrFrame(
    imageProxy: ImageProxy,
    scanner: BarcodeScanner,
    onCodeDetected: (String) -> Unit
) {
    val mediaImage = imageProxy.image
    if (mediaImage == null) {
        imageProxy.close()
        return
    }
    val input = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
    scanner.process(input)
        .addOnSuccessListener { barcodes ->
            barcodes.firstNotNullOfOrNull { it.rawValue }?.let(onCodeDetected)
        }
        .addOnCompleteListener { imageProxy.close() }
}

@SuppressLint("ClickableViewAccessibility")
private fun installTapToFocus(previewView: PreviewView, camera: Camera) {
    previewView.setOnTouchListener { view, event ->
        when (event.action) {
            MotionEvent.ACTION_DOWN -> true
            MotionEvent.ACTION_UP -> {
                view.performClick()
                val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                camera.cameraControl.startFocusAndMetering(
                    FocusMeteringAction.Builder(point).build()
                )
                true
            }
            else -> false
        }
    }
}

@Composable
private fun ScannerGuideOverlay(errorMessage: String?) {
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sideDp = minOf(
            maxWidth - GUIDE_HORIZONTAL_INSET * 2,
            maxHeight * GUIDE_MAX_HEIGHT_RATIO,
            GUIDE_MAX_SIDE
        ).coerceAtLeast(0.dp)
        val topDp = (maxHeight - sideDp) / 2
        val sidePx = with(density) { sideDp.toPx() }
        val cornerPx = with(density) { GUIDE_CORNER_RADIUS.toPx() }
        val armPx = with(density) { BRACKET_ARM_LENGTH.toPx() }
        val strokePx = with(density) { BRACKET_STROKE_WIDTH.toPx() }

        Canvas(Modifier.fillMaxSize()) {
            val left = (size.width - sidePx) / 2f
            val top = (size.height - sidePx) / 2f
            val window = Rect(left, top, left + sidePx, top + sidePx)
            val scrimPath = Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, size))
                addRoundRect(RoundRect(window, CornerRadius(cornerPx, cornerPx)))
            }
            drawPath(scrimPath, Color.Black.copy(alpha = SCRIM_ALPHA))
            drawPath(
                cornerBracketsPath(window, armPx, cornerPx),
                color = Color.White,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )
        }

        Text(
            text = errorMessage
                ?: "Point the camera at the QR code from Settings \u2192 Mobile or intentd pair.",
            color = if (errorMessage != null) WARNING_COLOR else Color.White,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = topDp + sideDp + INSTRUCTION_TOP_PADDING,
                    start = GUIDE_HORIZONTAL_INSET,
                    end = GUIDE_HORIZONTAL_INSET
                )
        )
    }
}

private fun cornerBracketsPath(window: Rect, arm: Float, radius: Float): Path {
    val r = radius.coerceAtMost(arm)
    val d = r * 2f
    return Path().apply {
        // Top-left
        moveTo(window.left, window.top + arm)
        lineTo(window.left, window.top + r)
        arcTo(
            Rect(window.left, window.top, window.left + d, window.top + d),
            ARC_TOP_LEFT_START,
            ARC_SWEEP,
            false
        )
        lineTo(window.left + arm, window.top)
        // Top-right
        moveTo(window.right - arm, window.top)
        lineTo(window.right - r, window.top)
        arcTo(
            Rect(window.right - d, window.top, window.right, window.top + d),
            ARC_TOP_RIGHT_START,
            ARC_SWEEP,
            false
        )
        lineTo(window.right, window.top + arm)
        // Bottom-right
        moveTo(window.right, window.bottom - arm)
        lineTo(window.right, window.bottom - r)
        arcTo(
            Rect(window.right - d, window.bottom - d, window.right, window.bottom),
            ARC_BOTTOM_RIGHT_START,
            ARC_SWEEP,
            false
        )
        lineTo(window.right - arm, window.bottom)
        // Bottom-left
        moveTo(window.left + arm, window.bottom)
        lineTo(window.left + r, window.bottom)
        arcTo(
            Rect(window.left, window.bottom - d, window.left + d, window.bottom),
            ARC_BOTTOM_LEFT_START,
            ARC_SWEEP,
            false
        )
        lineTo(window.left, window.bottom - arm)
    }
}

@Composable
private fun ScannerCloseButton(onClose: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(
        onClick = onClose,
        modifier = modifier
            .size(CLOSE_BUTTON_SIZE)
            .background(Color.White.copy(alpha = CLOSE_FILL_ALPHA), CircleShape)
    ) {
        Icon(
            painter = painterResource(R.drawable.intent_close),
            contentDescription = stringResource(R.string.close_pairing_scanner),
            modifier = Modifier.size(CLOSE_ICON_SIZE),
            tint = Color.White
        )
    }
}

@Composable
private fun ScannerMessageView(message: String, actionLabel: String?, onAction: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(GUIDE_HORIZONTAL_INSET),
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = message,
            color = Color.White,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center
        )
        if (actionLabel != null) {
            Button(onClick = onAction) {
                Text(actionLabel)
            }
        }
    }
}
