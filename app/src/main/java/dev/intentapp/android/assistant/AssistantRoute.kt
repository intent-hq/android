package dev.intentapp.android.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.intent.core.protocol.attachments.AttachmentUploadService
import dev.intent.core.protocol.attachments.RpcAttachmentClient
import dev.intent.core.protocol.session.RpcSession
import dev.intent.core.protocol.session.SubscriptionSpec
import dev.intentapp.android.agents.LocalConversationAgent
import dev.intentapp.android.attachments.AndroidAttachmentSource
import dev.intentapp.android.attachments.AttachmentMedia
import dev.intentapp.android.attachments.LocalAttachmentMedia
import dev.intentapp.android.attachments.PhotoAttachmentStore
import dev.intentapp.android.conversation.ComposerDraft
import dev.intentapp.android.conversation.ConversationDraftStore
import dev.intentapp.android.conversation.ConversationRoute
import dev.intentapp.android.conversation.ConversationSeen
import dev.intentapp.android.conversation.ConversationSendStore
import dev.intentapp.android.conversation.ConversationStore
import dev.intentapp.android.conversation.RpcConversationCommands
import dev.intentapp.android.conversation.RpcConversationSession
import dev.intentapp.android.conversation.condensedView
import dev.intentapp.android.conversation.conversationDisplay
import dev.intentapp.android.conversation.markConversationSeen
import dev.intentapp.android.conversation.scheduleSeen
import dev.intentapp.android.conversation.supportsAgentSteer
import dev.intentapp.android.markdown.LocalMarkdownNoteLink
import dev.intentapp.android.navigation.CancelPendingLinkOnLeave
import dev.intentapp.android.navigation.LocalChromeBack
import dev.intentapp.android.notes.NoteReaderRoute
import dev.intentapp.android.notes.SessionNoteSource
import dev.intentapp.android.settings.LocalAppPreferences
import java.io.File

@Suppress("LongParameterList") // Navigation callbacks and a linked thread.
@Composable
fun AssistantRoute(
    session: RpcSession,
    connectionScope: String,
    onBack: () -> Unit,
    openThread: String? = null,
    onThreadOpened: () -> Unit = {},
    onWorkspace: (String) -> Unit
) {
    val store =
        remember(session) {
            AssistantStore({ method, params ->
                session.request(method, params)
            }, { session.serverCapabilities })
        }
    DisposableEffect(store) { onDispose { store.close() } }
    val state by store.state.collectAsState()
    DisposableEffect(session, state.owner) {
        val lease = if (state.owner) {
            session.subscribe(
                SubscriptionSpec("events.subscribe", scope(), notificationMethod = "events.event"),
                onMessage = { payload ->
                    val event = (payload["event"] ?: payload).objectValue()
                    if (event.text("type") in
                        setOf(
                            "agent:created",
                            "agent:deleted",
                            "agent:renamed",
                            "agent:retired",
                            "agent:restored"
                        )
                    ) {
                        store.refresh()
                    }
                },
                onSubscribed = { store.refresh() }
            )
        } else {
            null
        }
        onDispose { lease?.close() }
    }
    AssistantScreen(store, onBack, openThread, onThreadOpened) { id ->
        CompositionLocalProvider(
            LocalConversationAgent provides state.threads.firstOrNull { it.id == id }
        ) {
            AssistantConversation(session, id, connectionScope, onWorkspace)
        }
    }
}

@Composable
@Suppress("LongMethod") // Owns conversation resources for one thread.
private fun AssistantConversation(
    session: RpcSession,
    agentId: String,
    connectionScope: String,
    onWorkspace: (String) -> Unit
) {
    CancelPendingLinkOnLeave(agentId)
    val context = LocalContext.current.applicationContext
    val conversation =
        remember(session, agentId) {
            ConversationStore(
                RpcConversationSession(session, ASSISTANT_WORKSPACE, agentId),
                agentId
            ).apply { setCondensed(context.conversationDisplay().condensedView) }
        }
    val appPreferences = LocalAppPreferences.current
    val sends =
        remember(session, agentId, appPreferences) {
            ConversationSendStore(
                RpcConversationCommands(session, ASSISTANT_WORKSPACE, agentId),
                agentId,
                supportsAgentSteer = { session.serverCapabilities.supportsAgentSteer() },
                steerByDefault = { appPreferences?.steerByDefault?.value ?: true }
            )
        }
    val photos = remember(session, agentId) {
        PhotoAttachmentStore(
            AndroidAttachmentSource(
                context,
                AttachmentUploadService(RpcAttachmentClient(session), ASSISTANT_WORKSPACE)
            )
        )
    }
    val media =
        remember(session, connectionScope) {
            AttachmentMedia(
                RpcAttachmentClient(session),
                ASSISTANT_WORKSPACE,
                File(context.cacheDir, "attachments"),
                connectionScope,
                mediaClient = session.mediaStreamClient
            )
        }
    val draft = remember(connectionScope, agentId) {
        if (connectionScope.isBlank()) {
            ComposerDraft()
        } else {
            ConversationDraftStore(
                context,
                connectionScope
            ).draft(ASSISTANT_WORKSPACE, agentId)
        }
    }
    val proposals =
        remember(session, agentId) {
            ProposalStore(proposalRequest(session), ASSISTANT_WORKSPACE, agentId, {
                session.serverCapabilities
            })
        }
    val seen =
        remember(session, agentId) {
            ConversationSeen({
                markConversationSeen(session, ASSISTANT_WORKSPACE, agentId, it)
            }, ::scheduleSeen)
        }
    DisposableEffect(conversation) {
        onDispose {
            conversation.close()
            sends.close()
            photos.close()
            proposals.close()
        }
    }
    var linkedNote by rememberSaveable(session, agentId) { mutableStateOf<String?>(null) }
    CompositionLocalProvider(
        LocalAttachmentMedia provides media,
        LocalProposalStore provides proposals,
        LocalOpenProposalWorkspace provides onWorkspace,
        LocalMarkdownNoteLink provides { linkedNote = it }
    ) {
        ConversationRoute(conversation, sends, photos = photos, draft = draft, seen = seen)
        linkedNote?.let { noteId ->
            AssistantNote(session, noteId, { linkedNote = it }) { linkedNote = null }
        }
    }
}

@Composable
private fun AssistantNote(
    session: RpcSession,
    noteId: String,
    onNote: (String) -> Unit,
    onClose: () -> Unit
) {
    val source = remember(session) { SessionNoteSource(session) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalChromeBack provides onClose) {
            NoteReaderRoute(source, ASSISTANT_WORKSPACE, noteId, onNoteSelected = onNote)
        }
    }
}
