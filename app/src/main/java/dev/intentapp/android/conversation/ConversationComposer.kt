package dev.intentapp.android.conversation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.models.Question
import dev.intent.core.protocol.models.QuestionOption
import dev.intentapp.android.R
import dev.intentapp.android.attachments.PhotoAttachmentStore
import dev.intentapp.android.attachments.PhotoAttachments
import dev.intentapp.android.attachments.PhotoPicker
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton as TextButton

@Suppress("LongParameterList", "LongMethod") // Shared composer layout.
@Composable
fun ConversationComposer(
    state: ConversationSendState,
    onSend: (String) -> Boolean,
    onRetract: (String) -> Unit,
    onAnswer: (String, Map<String, QuestionAnswer>) -> Boolean,
    photos: PhotoAttachmentStore? = null,
    draft: ComposerDraft = remember { ComposerDraft() },
    onRetry: (String) -> Unit = {},
    onCheckDelivery: () -> Unit = {},
    clearOnSend: Boolean = true,
    onStop: () -> Unit = {},
    onEditQueued: (String, String) -> Unit = { _, _ -> },
    onSendNow: (String) -> Unit = {},
    onDismissQuestions: (String) -> Unit = {},
    questionPhotos: PhotoAttachmentStore? = null
) {
    val photoState = photos?.state?.collectAsState()?.value
    val hasContent = draft.text.isNotBlank() || photoState?.photos?.isNotEmpty() == true
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.heightIn(max = 120.dp).verticalScroll(rememberScrollState())) {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            SendAttempts(state, onRetry, onCheckDelivery)
            QueuedConversationMessages(state, onRetract, onEditQueued, onSendNow)
        }
        state.questions?.let {
            QuestionComposer(
                it,
                onAnswer,
                onDismissQuestions,
                state.dismissing != null,
                questionPhotos
            )
        }
        photos?.let { PhotoAttachments(it) }
        val active = hasContent || state.running
        val composerShape =
            if (active) MaterialTheme.shapes.extraLarge else MaterialTheme.shapes.large
        Surface(
            shape = composerShape,
            color = MaterialTheme.colorScheme.surface
        ) {
            Row(
                Modifier
                    .heightIn(min = COMPOSER_MIN_HEIGHT)
                    .padding(end = if (active) IntentSpacing.medium else IntentSpacing.small),
                horizontalArrangement = Arrangement.spacedBy(IntentSpacing.small),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextField(
                    draft.text,
                    { draft.text = it },
                    Modifier.weight(1f).padding(start = COMPOSER_EXTRA_INSET)
                        .semantics { contentDescription = "Message" },
                    placeholder = { Text("Message") },
                    textStyle = MaterialTheme.typography.bodyLarge,
                    maxLines = 4,
                    shape = composerShape,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = MaterialTheme.colorScheme.onSurface
                    )
                )
                photos?.let { PhotoPicker(it) }
                if (hasContent) {
                    ComposerActionButton(
                        label = "Send",
                        enabled = state.canSendDraft(
                            clearOnSend,
                            hasContent,
                            photoState?.ready != false
                        ),
                        onClick = {
                            if (onSend(draft.text)) {
                                if (clearOnSend) draft.text = ""
                                focusManager.clearFocus()
                                keyboard?.hide()
                            }
                        }
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_arrow_right),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                            tint = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
                if (state.running) {
                    ComposerActionButton(
                        label = "Stop",
                        enabled = !state.stopping,
                        onClick = onStop
                    ) {
                        Box(
                            Modifier.size(COMPOSER_STOP_SIZE)
                                .background(
                                    MaterialTheme.colorScheme.onPrimary,
                                    RoundedCornerShape(4.dp)
                                )
                        )
                    }
                }
            }
        }
    }
}

private fun ConversationSendState.canSendDraft(
    clearOnSend: Boolean,
    hasContent: Boolean,
    attachmentsReady: Boolean
): Boolean = hasContent &&
    attachmentsReady &&
    (
        clearOnSend ||
            attempts.all { it.status == SendStatus.ACCEPTED || it.status == SendStatus.QUEUED }
        )

@Composable
private fun SendAttempts(
    state: ConversationSendState,
    onRetry: (String) -> Unit,
    onCheckDelivery: () -> Unit
) {
    state.attempts.filter { attempt ->
        state.queue.none { it.id == attempt.confirmedId }
    }.forEach { attempt ->
        Text(attempt.content)
        val attachmentCount = attempt.images.size + attempt.files.size
        if (attachmentCount > 0) {
            Text("$attachmentCount attachments")
        }
        Text(
            when (attempt.status) {
                SendStatus.SENDING -> "Sending…"
                SendStatus.NOT_SENT -> "Not sent"
                SendStatus.UNCONFIRMED -> "Delivery unconfirmed"
                SendStatus.ACCEPTED -> "Sent · Waiting for the transcript"
                SendStatus.QUEUED -> "Queued. Pull down to refresh."
            }
        )
        if (attempt.status == SendStatus.NOT_SENT) {
            TextButton(onClick = { onRetry(attempt.id) }) { Text("Retry send") }
        } else if (attempt.status == SendStatus.UNCONFIRMED) {
            TextButton(onClick = onCheckDelivery, enabled = !state.checking) {
                Text("Check delivery")
            }
        }
    }
}

@Suppress("UnusedPrivateMember")
@Preview(showBackground = true)
@Composable
private fun ComposerPreview() {
    MaterialTheme {
        ConversationComposer(
            ConversationSendState(
                questions = QuestionSet(
                    "question",
                    listOf(
                        Question(
                            "q",
                            "Theme",
                            "Which theme?",
                            listOf(QuestionOption("Light"), QuestionOption("Dark"))
                        )
                    )
                )
            ),
            { true },
            {},
            { _, _ -> true }
        )
    }
}

// iOS WorkspaceComposerAction: 48x40dp lime tile with 16dp radius.
@Composable
private fun ComposerActionButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(
        Modifier
            .size(width = COMPOSER_ACTION_WIDTH, height = COMPOSER_ACTION_HEIGHT)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.primary)
            .alpha(if (enabled) 1f else COMPOSER_DISABLED_ALPHA)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

// TextField adds 16dp; iOS Composer.leadingPadding is 20dp.
private val COMPOSER_EXTRA_INSET = 4.dp
private val COMPOSER_MIN_HEIGHT = 56.dp
private val COMPOSER_ACTION_WIDTH = 48.dp
private val COMPOSER_ACTION_HEIGHT = 40.dp
private val COMPOSER_STOP_SIZE = 18.dp
private const val COMPOSER_DISABLED_ALPHA = 0.4f
