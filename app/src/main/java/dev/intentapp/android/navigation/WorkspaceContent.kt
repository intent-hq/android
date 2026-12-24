package dev.intentapp.android.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import dev.intent.core.protocol.session.RpcSession
import dev.intentapp.android.R
import dev.intentapp.android.browser.WorkspaceBrowserLinks
import dev.intentapp.android.browser.WorkspaceBrowsersRoute
import dev.intentapp.android.cache.OfflineCache
import dev.intentapp.android.conversation.WorkspaceConversations
import dev.intentapp.android.git.WorkspaceGitRoute
import dev.intentapp.android.markdown.LocalMarkdownNoteLink
import dev.intentapp.android.notes.NoteListRoute
import dev.intentapp.android.notes.NoteReaderRoute
import dev.intentapp.android.notes.SessionNoteSource
import dev.intentapp.android.scripts.WorkspaceScriptsRoute
import dev.intentapp.android.terminals.WorkspaceTerminals
import dev.intentapp.android.workspaces.LocalOpenRecentWorkspaceAgent
import dev.intentapp.android.workspaces.WorkspaceDetailScreen

// Workspace destinations share the session and Markdown link handler.
@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
fun WorkspaceContent(
    session: RpcSession,
    workspaceId: String,
    cache: OfflineCache,
    onBack: () -> Unit,
    sectionScope: String = ""
) {
    val context = LocalContext.current.applicationContext
    val connectionId = savedBrowserConnectionId(sectionScope)
    val openAgent = LocalOpenWorkspaceAgent.current
    val preferences = remember(context, sectionScope) {
        WorkspaceSectionPreferences(context, sectionScope)
    }
    val initialSection = initialWorkspaceSection(session, workspaceId, preferences)
    var destination by rememberSaveable(
        session,
        workspaceId,
        stateSaver = workspaceDestinationSaver
    ) {
        mutableStateOf(initialSection)
    }
    var section by rememberSaveable(session, workspaceId, stateSaver = workspaceDestinationSaver) {
        mutableStateOf(initialSection)
    }
    val historyAgent = dev.intentapp.android.history.LocalHistoryAgent.current
    LaunchedEffect(historyAgent, dev.intentapp.android.history.LocalHistorySelection.current) {
        if (historyAgent != null) {
            destination = WorkspaceDestination.Conversations
            section = WorkspaceDestination.Conversations
        }
    }
    val linkedNote = LocalLinkedNote.current?.takeIf { it.workspaceId == workspaceId }
    var openedNote by rememberSaveable(session, workspaceId) { mutableStateOf(0L) }
    LaunchedEffect(linkedNote) {
        if (linkedNote != null && linkedNote.selection != openedNote) {
            openedNote = linkedNote.selection
            destination = WorkspaceDestination.Note(linkedNote.noteId)
        }
    }
    var createAgent by remember(session, workspaceId) { mutableStateOf(false) }
    var createBrowser by remember(session, workspaceId) { mutableStateOf(false) }
    var createTerminal by remember(session, workspaceId) { mutableStateOf(false) }
    var openTerminal by remember(session, workspaceId) { mutableStateOf<String?>(null) }
    val newTerminal = {
        createTerminal = true
        destination = WorkspaceDestination.Terminals
    }
    val savedState = rememberSaveableStateHolder()
    val source = remember(session) { SessionNoteSource(session) }
    val back = {
        createTerminal = false
        val parent = destination.parent(section)
        if (parent == null) onBack() else destination = parent
    }
    BackHandler { back() }
    CompositionLocalProvider(
        LocalChromeBack provides back,
        LocalWorkspaceSectionHeader provides { actions ->
            WorkspaceDetailScreen(LocalWorkspaceDetails.current, section, actions) {
                section = it
                destination = it
                preferences.save(workspaceId, it)
            }
        },
        LocalCreateActions provides listOf(
            ChromeAction("New agent", icon = R.drawable.ic_message_list) {
                createAgent = true
                section = WorkspaceDestination.Conversations
                destination = section
                preferences.save(workspaceId, section)
            },
            ChromeAction("New terminal", icon = R.drawable.ic_terminal, run = newTerminal),
            ChromeAction("New browser", icon = R.drawable.ic_globe) {
                createBrowser = true
                destination = WorkspaceDestination.Browser
            }
        ),
        LocalChromeActions provides (
            listOf(
                ChromeAction("Terminals", icon = R.drawable.ic_terminal) {
                    destination = WorkspaceDestination.Terminals
                },
                ChromeAction("Browsers", icon = R.drawable.ic_globe) {
                    destination = WorkspaceDestination.Browser
                },
                ChromeAction("Scripts", icon = R.drawable.ic_play) {
                    destination = WorkspaceDestination.Scripts
                }
            ) + LocalChromeActions.current
            ),
        LocalMarkdownNoteLink provides { id ->
            destination = WorkspaceDestination.Note(id)
        }
    ) {
        WorkspaceBrowserLinks(session, workspaceId) {
            val openBrowser = dev.intentapp.android.browser.LocalWorkspaceBrowserLink.current
            savedState.SaveableStateProvider(destination.routeKey()) {
                when (val current = destination) {
                    WorkspaceDestination.Browser -> WorkspaceBrowsersRoute(
                        session,
                        connectionId,
                        workspaceId,
                        back,
                        onCreateHandled = if (createBrowser) ({ createBrowser = false }) else null
                    )
                    WorkspaceDestination.Scripts -> WorkspaceScriptsRoute(
                        session,
                        workspaceId,
                        back,
                        onOpenBrowser = { openBrowser?.invoke(it) }
                    )
                    WorkspaceDestination.Git -> WorkspaceGitRoute(session, workspaceId, back)
                    WorkspaceDestination.Terminals -> WorkspaceTerminals(
                        session,
                        workspaceId,
                        back,
                        createTerminal,
                        onCreateHandled = { createTerminal = false },
                        openTerminal = openTerminal,
                        onOpenHandled = { openTerminal = null }
                    )
                    WorkspaceDestination.Conversations -> WorkspaceConversations(
                        session,
                        workspaceId,
                        back,
                        connectionScope = sectionScope,
                        browserConnectionId = connectionId,
                        createAgent = createAgent,
                        onCreateHandled = { createAgent = false },
                        onOpenTerminal = {
                            openTerminal = it
                            destination = WorkspaceDestination.Terminals
                        }
                    )
                    else -> Column(Modifier.fillMaxSize()) {
                        when (current) {
                            WorkspaceDestination.Notes -> NoteListRoute(
                                session,
                                workspaceId,
                                { destination = WorkspaceDestination.Note(it) },
                                Modifier.weight(1f)
                            )
                            is WorkspaceDestination.Note -> NoteReaderRoute(
                                source,
                                workspaceId,
                                current.id,
                                Modifier.weight(1f),
                                cache,
                                onNoteSelected = { destination = WorkspaceDestination.Note(it) },
                                onAgentSelected = noteAgentSelection(workspaceId, openAgent)
                            )
                            else -> Unit
                        }
                    }
                }
            }
        }
    }
}

private fun noteAgentSelection(
    workspaceId: String,
    open: ((String, String) -> Unit)?
): ((String) -> Unit)? = open?.let { navigate ->
    { agentId -> navigate(workspaceId, agentId) }
}

@Composable
private fun savedBrowserConnectionId(fallback: String): String =
    dev.intentapp.android.history.LocalHistoryNavigation.current?.connectionId ?: fallback

@Composable
private fun initialWorkspaceSection(
    session: RpcSession,
    workspaceId: String,
    preferences: WorkspaceSectionPreferences
): WorkspaceDestination {
    val openRecent =
        LocalOpenRecentWorkspaceAgent.current ||
            dev.intentapp.android.history.LocalHistoryAgent.current != null
    return remember(session, workspaceId, openRecent, preferences) {
        if (openRecent) WorkspaceDestination.Conversations else preferences.load(workspaceId)
    }
}
