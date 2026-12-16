package dev.intentapp.android.conversation

import dev.intent.core.protocol.models.ConversationMessage
import dev.intentapp.android.assistant.ActionProposal
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonPrimitive

internal fun TranscriptSection.isWork(): Boolean =
    name != null || blocks.all { it.isToolActivity() }

internal class TranscriptTurnFold(val label: String, val hiddenIds: Set<String>)

internal fun transcriptTurnFold(
    message: ConversationMessage,
    sections: List<TranscriptSection>
): TranscriptTurnFold? {
    if (!message.isCompletedReply()) return null

    val lastWork = sections.indexOfLast { it.isWork() }
    val hasReply = sections.drop(lastWork + 1).any { section ->
        section.blocks.any { it.type == "text" && !it.text.isNullOrBlank() }
    }
    val hidden = sections.take(lastWork + 1)
        .filterNot { section -> section.blocks.any { ActionProposal.parse(it) != null } }
        .map { it.id }.toSet()
    return if (hasReply &&
        hidden.isNotEmpty()
    ) {
        TranscriptTurnFold(workLabel(message), hidden)
    } else {
        null
    }
}

private fun ConversationMessage.isCompletedReply(): Boolean {
    val completed = isStreaming != true && error == null
    return role == "assistant" && completed && !wasInterrupted()
}

private fun ConversationMessage.wasInterrupted(): Boolean =
    metadata?.get("interrupted") == JsonPrimitive(true) ||
        (metadata?.get("interruptReason") as? JsonPrimitive)?.isString == true

private fun workLabel(message: ConversationMessage): String {
    val start = message.turnTimestamp("turnStartedAt")
    val end = message.turnTimestamp("turnEndedAt")
    if (start == null || end == null || end < start) return "Worked"

    val duration = Duration.between(start, end)
    val seconds = (
        duration.seconds + if (duration.nano >=
            HALF_SECOND_NANOS
        ) {
            1
        } else {
            0
        }
        ).coerceAtLeast(1)
    val parts = listOf(
        seconds / SECONDS_PER_HOUR to "h",
        seconds / SECONDS_PER_MINUTE % SECONDS_PER_MINUTE to "m",
        seconds % SECONDS_PER_MINUTE to "s"
    )
    return "Worked for " +
        parts.filter { it.first > 0 }.take(2).joinToString(" ") { (value, unit) ->
            "$value$unit"
        }
}

private fun ConversationMessage.turnTimestamp(key: String): Instant? {
    val value = metadata?.get(key) as? JsonPrimitive ?: return null
    return try {
        Instant.parse(value.content)
    } catch (_: DateTimeParseException) {
        null
    }
}

private const val HALF_SECOND_NANOS = 500_000_000
private const val SECONDS_PER_HOUR = 3600
private const val SECONDS_PER_MINUTE = 60
