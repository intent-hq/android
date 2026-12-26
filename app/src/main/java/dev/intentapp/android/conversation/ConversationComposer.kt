package dev.intentapp.android.conversation

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.intent.core.protocol.models.Question
import dev.intent.core.protocol.models.QuestionOption
import dev.intentapp.android.attachments.PhotoAttachmentStore
import dev.intentapp.android.attachments.PhotoAttachments
import dev.intentapp.android.attachments.PhotoPicker
import dev.intentapp.android.design.IntentSpacing
import dev.intentapp.android.design.IntentTextButton as TextButton
import dev.intentapp.android.voice.VoiceComposerState
import dev.intentapp.android.voice.VoiceDictationBar
import dev.intentapp.android.voice.rememberVoiceComposerState
import dev.intentapp.android.voice.voiceFocus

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
        ComposerCard(
            state = state,
            draft = draft,
            photos = photos,
            steerByDefault = steerByDefault,
            clearOnSend = clearOnSend,
            onSend = { finishSend(onSend(draft.text)) },
            onAlternateSend = onAlternateSend?.let { { finishSend(it(draft.text)) } },
            onStop = onStop
        )
    }
}

@Suppress("LongParameterList") // Draft, attachments, and send actions.
@Composable
private fun ComposerCard(
    state: ConversationSendState,
    draft: ComposerDraft,
    photos: PhotoAttachmentStore?,
    steerByDefault: Boolean,
    clearOnSend: Boolean,
    onSend: () -> Unit,
    onAlternateSend: (() -> Unit)?,
    onStop: () -> Unit
) {
    val photoState = photos?.state?.collectAsState()?.value
    val hasPhotos = photoState?.photos?.isNotEmpty() == true
    val hasContent = draft.text.isNotBlank() || hasPhotos
    val hasDraft = draft.text.isNotEmpty() || hasPhotos
    val voice = rememberVoiceComposerState(draft)
    val showsVoiceBar = voice?.showsBar == true
    val canSend = !draft.isDictating &&
        state.canSendDraft(clearOnSend, hasContent, photoState?.ready != false)
    val active = hasContent || state.running || showsVoiceBar
    val shape = if (active) MaterialTheme.shapes.extraLarge else MaterialTheme.shapes.large
    Surface(shape = shape, color = MaterialTheme.colorScheme.surface) {
        Column {
            if (!showsVoiceBar || hasDraft) {
                ComposerLayout(
                    singleLineWidth = singleLineWidth(draft.text),
                    hasNewline = draft.text.lines().size > 1,
                    active = active,
                    editor = { ComposerEditor(draft, voice, shape, it) },
                    controls = {
                        photos?.let { PhotoPicker(it) }
                        voice?.DictateControl(hidden = hasDraft && state.running)
                        if (hasContent) {
                            ComposerSendAction(
                                canSteer = state.canSteer,
                                steerByDefault = steerByDefault,
                                enabled = canSend,
                                onSend = onSend,
                                onAlternateSend = onAlternateSend
                            )
                        }
                        ComposerStopAction(state, onStop)
                    }
                )
            }
            voice?.takeIf { showsVoiceBar }?.let {
                VoiceDictationBar(it, onStop.takeIf { state.canStop && !hasDraft })
            }
        }
    }
}

@Composable
private fun singleLineWidth(text: String): Int = rememberTextMeasurer().measure(
    text,
    MaterialTheme.typography.bodyLarge,
    softWrap = false,
    maxLines = 1
).size.width

@Composable
private fun ComposerEditor(
    draft: ComposerDraft,
    voice: VoiceComposerState?,
    shape: Shape,
    modifier: Modifier
) {
    TextField(
        draft.textField,
        { draft.textField = it },
        modifier.voiceFocus(voice).semantics { contentDescription = "Message" },
        placeholder = { Text("Message") },
        textStyle = MaterialTheme.typography.bodyLarge,
        shape = shape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            cursorColor = MaterialTheme.colorScheme.onSurface
        )
    )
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

private val ConversationSendState.canStop get() = running && !stopping

private fun ConversationSendState.canSendDraft(
    clearOnSend: Boolean,
    hasContent: Boolean,
    ready: Boolean
): Boolean = hasContent &&
    ready &&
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

// TextField adds 16dp; iOS Composer.leadingPadding is 20dp.
private val COMPOSER_EXTRA_INSET = 4.dp
private val COMPOSER_MIN_HEIGHT = 56.dp
private const val COMPOSER_TRANSITION_MS = 200
