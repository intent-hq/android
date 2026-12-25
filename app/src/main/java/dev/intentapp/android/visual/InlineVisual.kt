package dev.intentapp.android.visual

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.intentapp.android.assistant.LocalProposalMessage
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton
import java.io.ByteArrayInputStream
import kotlin.math.abs
import org.commonmark.node.FencedCodeBlock

/** True while the surrounding message is still arriving. */
val LocalMarkdownStreaming = staticCompositionLocalOf { false }

private val sessions = VisualSessionStore()

/** False leaves an empty or unfinished block to the literal code fallback. */
@Composable
internal fun InlineVisualFence(node: FencedCodeBlock): Boolean {
    val closed = node.closingFenceLength != null
    val source = node.literal
    return when {
        closed && source.isNotBlank() -> {
            val message = LocalProposalMessage.current
            key(source) { InlineVisual(source, "$message\u0000$source".takeIf { message != "" }) }
            true
        }
        !closed && LocalMarkdownStreaming.current -> {
            GeneratingVisual()
            true
        }
        else -> false
    }
}

@Composable
private fun GeneratingVisual() {
    Row(
        Modifier.visualFrame().padding(IntentSpacing.content),
        horizontalArrangement = Arrangement.spacedBy(IntentSpacing.medium),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(
            Modifier.size(16.dp),
            strokeWidth = 2.dp,
            color = IntentScreen.secondaryText
        )
        Text(
            "Generating visual",
            style = MaterialTheme.typography.bodySmall,
            color = IntentScreen.secondaryText
        )
    }
}

@Composable
private fun InlineVisual(source: String, stateKey: String?) {
    val dark = IntentScreen.canvas.luminance() < DARK_LUMINANCE
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember(attempt) { mutableStateOf(false) }
    var measured by remember { mutableStateOf<Int?>(null) }
    val height = (measured ?: sessions.height(source) ?: VISUAL_MIN_HEIGHT)
        .coerceIn(VISUAL_MIN_HEIGHT, VISUAL_MAX_HEIGHT)
    if (failed) {
        Column(Modifier.visualFrame().padding(IntentSpacing.content)) {
            Text(
                "Unable to show this visual.",
                style = MaterialTheme.typography.bodySmall,
                color = IntentScreen.secondaryText
            )
            IntentTextButton(onClick = {
                measured = null
                attempt++
            }) { Text("Try again") }
        }
        return
    }
    Box(Modifier.visualFrame().height(height.dp), contentAlignment = Alignment.Center) {
        key(attempt) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    VisualWebView(
                        context,
                        dark,
                        stateKey,
                        onHeight = {
                            sessions.recordHeight(source, it)
                            measured = it
                        },
                        onFailure = { failed = true }
                    ).apply { show(source) }
                },
                update = { it.setDark(dark) },
                onRelease = VisualWebView::release
            )
        }
        if (measured == null) {
            CircularProgressIndicator(Modifier.size(24.dp), color = IntentScreen.secondaryText)
        }
    }
}

@Composable
private fun Modifier.visualFrame(): Modifier {
    val shape = MaterialTheme.shapes.medium
    return fillMaxWidth()
        .testTag("inline-visual")
        .clip(shape)
        .background(IntentScreen.canvas)
        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
}

/** Runs one untrusted document with no network, file, storage, or navigation access. */
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
private class VisualWebView(
    context: Context,
    private var dark: Boolean,
    private val stateKey: String?,
    private val onHeight: (Int) -> Unit,
    private val onFailure: () -> Unit
) : WebView(context) {
    private val main = Handler(Looper.getMainLooper())
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var released = false
    private var downX = 0f
    private var downY = 0f

    init {
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.blockNetworkLoads = true
        settings.domStorageEnabled = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
        settings.setSupportZoom(false)
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        setBackgroundColor(Color.TRANSPARENT)
        addJavascriptInterface(Host(), "IntentVisualHost")
        webViewClient = Client()
    }

    fun show(source: String) {
        val styles = context.assets.open("visual/visual.css").bufferedReader().use {
            it.readText()
        }
        val state = stateKey?.let(sessions::state)
        loadDataWithBaseURL(
            null,
            visualDocument(source, styles, dark, state),
            "text/html",
            "UTF-8",
            null
        )
    }

    fun setDark(value: Boolean) {
        if (dark == value) return
        dark = value
        evaluateJavascript("document.documentElement.classList.toggle('dark', $value)", null)
    }

    fun release() {
        released = true
        stopLoading()
        removeJavascriptInterface("IntentVisualHost")
        destroy()
    }

    /** A sideways drag belongs to a slider here, not to the drawer around the transcript. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_MOVE -> {
                val across = abs(event.x - downX)
                if (across > slop / 2 && across > abs(event.y - downY)) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun post(action: () -> Unit) {
        main.post { if (!released) action() }
    }

    private inner class Host {
        @JavascriptInterface
        fun size(height: Double) {
            if (height.isFinite() && height > 0) post { onHeight(height.toInt()) }
        }

        @JavascriptInterface
        fun state(json: String) {
            stateKey?.let { sessions.recordState(it, json) }
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest
        ): WebResourceResponse? = if (request.url.scheme in setOf("about", "data")) {
            null
        } else {
            WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (!released) view.evaluateJavascript(measureVisualScript, null)
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError
        ) {
            if (request.isForMainFrame) post(onFailure)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            post(onFailure)
            return true
        }
    }
}

private const val DARK_LUMINANCE = 0.5f
