package dev.intentapp.android.conversation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.intentapp.android.voice.VoiceDictationController
import dev.intentapp.android.voice.VoiceRouter
import dev.intentapp.android.voice.VoiceServices

/** Composer text stays independent of suggestions and changes made during a send. */
class ComposerDraft(
    initialText: String = "",
    private val workspaceId: String? = null,
    private val save: (String) -> Unit = {}
) {
    private var value by mutableStateOf(TextFieldValue(initialText, TextRange(initialText.length)))
    private var revision = 0L
    private var voice: VoiceDictationController? = null

    var text: String
        get() = value.text
        set(text) {
            textField = TextFieldValue(text, TextRange(text.length))
        }

    /** The text with its caret. */
    var textField: TextFieldValue
        get() = value
        set(next) {
            val changed = next.text != value.text
            value = next
            if (changed) {
                revision++
                save(next.text)
            }
        }

    val isDictating: Boolean get() = voice?.isBusy == true
    val holdsRecording: Boolean get() = voice?.holdsRecording == true

    fun voice(services: VoiceServices): VoiceDictationController =
        voice?.takeIf { it.services === services }
            ?: VoiceDictationController(services, VoiceRouter(services, workspaceId), ::insert)
                .also { voice = it }

    /** Inserts at the caret of the current text, with a space where words would touch. */
    fun insert(transcript: String) {
        val caret = value.selection.max
        val before = value.text.substring(0, caret)
        val after = value.text.substring(caret)
        val leading = if (before.lastOrNull()?.isWhitespace() == false) " " else ""
        val trailing = if (after.firstOrNull()?.isWhitespace() == false) " " else ""
        val head = before + leading + transcript
        textField = TextFieldValue(head + trailing + after, TextRange(head.length))
    }

    fun confirmation(): () -> Unit {
        val sentRevision = revision
        return { if (revision == sentRevision) text = "" }
    }
}
