package dev.intentapp.android.terminals

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import dev.intent.core.protocol.session.RpcSession
import dev.intentapp.android.design.IntentScreen
import dev.intentapp.android.design.IntentTheme
import dev.intentapp.android.navigation.ChromeAction
import dev.intentapp.android.navigation.CompactAppBar

@Suppress("LongParameterList", "LongMethod") // Create and open requests from the workspace.
@Composable
fun WorkspaceTerminals(
    session: RpcSession,
    workspaceId: String,
    onBack: () -> Unit,
    createOnOpen: Boolean = false,
    onCreateHandled: () -> Unit = {},
    openTerminal: String? = null,
    onOpenHandled: () -> Unit = {}
) {
    val context = LocalContext.current
    val store = remember(session, workspaceId) {
        TerminalStore(
            RpcTerminalSession(session, workspaceId),
            SavedTerminalNames(context.getSharedPreferences("terminal-names", 0), workspaceId)
        )
    }
    DisposableEffect(store) {
        store.start()
        onDispose { store.close() }
    }
    val state by store.state.collectAsState()
    TerminalCreationEffect(store, state, createOnOpen, onCreateHandled)
    // A terminal opened from the Agents page closes straight back to it.
    var direct by remember(store) { mutableStateOf(openTerminal != null) }
    LaunchedEffect(store, openTerminal, state.loading, state.terminals) {
        val listed = state.terminals.any { it.id == openTerminal }
        if (openTerminal != null && !state.loading && listed) {
            store.select(openTerminal)
            onOpenHandled()
        }
    }
    val back = {
        if (state.selected != null && !direct) store.select(null) else onBack()
        direct = false
    }
    BackHandler(onBack = back)
    Column(
        Modifier.fillMaxSize().then(
            if (state.selected == null) Modifier else Modifier.clearAndSetSemantics {}
        )
    ) {
        CompactAppBar("Terminals", back)
        TerminalListScreen(
            state,
            store::refresh,
            store::select,
            TerminalListActions(store::create, store::delete, store::rename)
        )
    }
    if (state.selected != null) TerminalPage(store, state, back)
}

/** Like the iOS full-screen terminal cover: one dark canvas from the status bar to the keys. */
@Composable
private fun TerminalPage(store: TerminalStore, state: TerminalState, onBack: () -> Unit) {
    Dialog(
        onDismissRequest = onBack,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        val view = LocalView.current
        val window = (view.parent as DialogWindowProvider).window
        SideEffect {
            window.setWindowAnimations(android.R.style.Animation_InputMethod)
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
        IntentTheme(darkTheme = true) {
            Surface(
                Modifier.fillMaxSize(),
                color = TerminalAppearance.canvas,
                contentColor = TerminalAppearance.foreground
            ) {
                Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                    CompactAppBar(
                        state.terminals.firstOrNull { it.id == state.selected }?.let(state::title)
                            ?: "Terminal",
                        onBack,
                        listOf(ChromeAction("Refresh", run = store::refresh))
                    )
                    Column(
                        Modifier.padding(horizontal = TERMINAL_INSET),
                        verticalArrangement = Arrangement.spacedBy(IntentScreen.itemSpacing)
                    ) {
                        val muted = TerminalAppearance.muted
                        state.error?.let { Text(it, color = IntentScreen.error) }
                        state.actionError?.let { Text(it, color = IntentScreen.error) }
                        state.notice?.let { Text(it, color = muted) }
                        if (state.loading) Text("Loading terminals…", color = muted)
                        if (state.ended) Text("This terminal has ended.", color = muted)
                    }
                    TerminalSurface(store, state, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun TerminalCreationEffect(
    store: TerminalStore,
    state: TerminalState,
    createOnOpen: Boolean,
    onCreateHandled: () -> Unit
) {
    var createHandled by remember(store, createOnOpen) { mutableStateOf(false) }
    LaunchedEffect(createOnOpen, state.loading) {
        if (createOnOpen && !createHandled && !state.loading) {
            createHandled = true
            onCreateHandled()
            if (state.connected) store.create()
        }
    }
}

@Composable
internal fun TerminalSurface(store: TerminalStore, state: TerminalState, modifier: Modifier) {
    val context = LocalContext.current
    val canvas = remember(store, state.selected) {
        TerminalCanvas(context).apply {
            terminal = store.terminal
            send = store::send
            resize = store::resize
        }
    }
    var control by remember(canvas) { mutableStateOf(false) }
    var arrows by remember(canvas) { mutableStateOf(false) }
    Column(modifier) {
        AndroidView(
            factory = { canvas },
            modifier = Modifier.weight(1f).padding(horizontal = TERMINAL_INSET),
            update = {
                it.inputEnabled = state.ready
                it.control = control
                it.controlChanged = { control = false }
                // Reading revision makes Compose invalidate the Canvas for every output batch.
                state.revision.let { _ -> it.invalidate() }
            }
        )
        TerminalKeyBar(
            canvas,
            state.ready,
            control,
            onControl = { control = !control },
            arrows = arrows,
            onArrows = { arrows = !arrows }
        )
    }
}

private val TERMINAL_INSET = 12.dp
