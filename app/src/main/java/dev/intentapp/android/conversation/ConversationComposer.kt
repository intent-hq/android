package dev.intentapp.android.conversation

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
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
    questionPhotos: PhotoAttachmentStore? = null,
    steerByDefault: Boolean = true,
    onAlternateSend: ((String) -> Boolean)? = null,
    onSteerQueued: (String) -> Unit = {}
) {
    val photoState = photos?.state?.collectAsState()?.value
    val hasContent = draft.text.isNotBlank() || photoState?.photos?.isNotEmpty() == true
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val finishSend = { accepted: Boolean ->
        if (accepted) {
            if (clearOnSend) draft.text = ""
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.heightIn(max = 120.dp).verticalScroll(rememberScrollState())) {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            SendAttempts(state, onRetry, onCheckDelivery)
            QueuedConversationMessages(state, onRetract, onEditQueued, onSendNow, onSteerQueued)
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
            val style = MaterialTheme.typography.bodyLarge
            val textMeasurer = rememberTextMeasurer()
            val text = draft.text
            val singleLineWidth = textMeasurer.measure(
                text,
                style,
                softWrap = false,
                maxLines = 1
            ).size.width
            ComposerLayout(
                singleLineWidth = singleLineWidth,
                hasNewline = '\n' in text || '\r' in text,
                active = active,
                editor = { modifier ->
                    TextField(
                        draft.text,
                        { draft.text = it },
                        modifier
                            .semantics { contentDescription = "Message" },
                        placeholder = { Text("Message") },
                        textStyle = style,
                        shape = composerShape,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            cursorColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                },
                controls = {
                    photos?.let { PhotoPicker(it) }
                    if (hasContent) {
                        val sendEnabled = state.canSendDraft(
                            clearOnSend,
                            hasContent,
                            photoState?.ready != false
                        )
                        ComposerSendAction(
                            canSteer = state.canSteer,
                            steerByDefault = steerByDefault,
                            enabled = sendEnabled,
                            onSend = { finishSend(onSend(draft.text)) },
                            onAlternateSend = onAlternateSend?.let {
                                { finishSend(it(draft.text)) }
                            }
                        )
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
            )
        }
    }
}

@Composable
private fun ComposerLayout(
    singleLineWidth: Int,
    hasNewline: Boolean,
    active: Boolean,
    editor: @Composable (Modifier) -> Unit,
    controls: @Composable () -> Unit
) {
    Layout(
        content = {
            editor(Modifier.padding(start = COMPOSER_EXTRA_INSET))
            Row(
                horizontalArrangement = Arrangement.spacedBy(IntentSpacing.small),
                verticalAlignment = Alignment.CenterVertically,
                content = { controls() }
            )
        },
        modifier = Modifier.animateContentSize(tween(COMPOSER_TRANSITION_MS), Alignment.BottomEnd)
    ) { (textField, actions), constraints ->
        val width = constraints.maxWidth
        val trailing = (if (active) IntentSpacing.medium else IntentSpacing.small).roundToPx()
        val buttons = actions.measure(
            Constraints(
                maxWidth = (width - trailing).coerceAtLeast(0),
                maxHeight = constraints.maxHeight
            )
        )
        val gap = if (buttons.width > 0) IntentSpacing.small.roundToPx() else 0
        // Measure the compact slot even while stacked, so the wider editor cannot change the decision.
        val compactWidth = (width - trailing - buttons.width - gap).coerceAtLeast(0)
        val compactTextWidth =
            compactWidth - COMPOSER_EXTRA_INSET.roundToPx() - 2 * 16.dp.roundToPx()
        val stacked = hasNewline || singleLineWidth > compactTextWidth.coerceAtLeast(0)
        val stackedWidth = (width - COMPOSER_EXTRA_INSET.roundToPx()).coerceAtLeast(0)
        val editorWidth = if (stacked) stackedWidth else compactWidth
        val availableHeight = constraints.maxHeight - if (stacked) buttons.height else 0
        val editorConstraints = Constraints(
            minWidth = editorWidth,
            maxWidth = editorWidth,
            maxHeight = minOf(120.dp.roundToPx(), availableHeight)
        )
        val field = textField.measure(editorConstraints)
        val contentHeight =
            if (stacked) field.height + buttons.height else maxOf(field.height, buttons.height)
        val height = maxOf(contentHeight, COMPOSER_MIN_HEIGHT.roundToPx())
            .coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            val fieldTop =
                if (stacked) height - contentHeight else (height - field.height) / 2
            field.placeRelative(0, fieldTop)
            buttons.placeRelative(
                width - trailing - buttons.width,
                if (stacked) height - buttons.height else (height - buttons.height) / 2
            )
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

@Composable
private fun ComposerSendAction(
    canSteer: Boolean,
    steerByDefault: Boolean,
    enabled: Boolean,
    onSend: () -> Unit,
    onAlternateSend: (() -> Unit)?
) {
    val willSteer = canSteer && steerByDefault
    val alternate = onAlternateSend.takeIf { canSteer }
    var showSendMenu by remember { mutableStateOf(false) }
    Box {
        ComposerActionButton(
            label = if (willSteer) "Steer" else "Send",
            enabled = enabled,
            onClick = onSend,
            onLongClick = alternate?.let { { showSendMenu = true } }
        ) {
            Icon(
                painterResource(R.drawable.ic_arrow_right),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onPrimary
            )
        }
        if (alternate != null) {
            DropdownMenu(
                expanded = showSendMenu,
                onDismissRequest = { showSendMenu = false }
            ) {
                DropdownMenuItem(
                    text = { Text(if (willSteer) "Queue message" else "Steer") },
                    onClick = {
                        showSendMenu = false
                        alternate()
                    },
                    enabled = enabled
                )
            }
        }
    }
}

// iOS WorkspaceComposerAction: 48x40dp lime tile with 16dp radius.
@Composable
private fun ComposerActionButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val interactionModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            enabled = enabled,
            role = Role.Button,
            onClick = onClick,
            onLongClick = onLongClick
        )
    } else {
        Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    }
    Box(
        Modifier
            .size(width = COMPOSER_ACTION_WIDTH, height = COMPOSER_ACTION_HEIGHT)
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.primary)
            .alpha(if (enabled) 1f else COMPOSER_DISABLED_ALPHA)
            .then(interactionModifier)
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
private const val COMPOSER_TRANSITION_MS = 200
