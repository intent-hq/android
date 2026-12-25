package dev.intentapp.android.conversation

import dev.intent.core.protocol.models.ConversationMessage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun ConversationMessage.turnFailureText(): String? = contentBlocks.firstOrNull()
    ?.takeIf { role == "system" && it.metadata?.get("kind") == JsonPrimitive("turn-failure") }
    ?.text

private fun String.usageLimitTexts(): Set<String> {
    val payload = substringAfter('{', "").substringBeforeLast('}', "")
    val failure = runCatching { Json.parseToJsonElement("{$payload}") }.getOrNull() as? JsonObject
    val message = (failure?.get("message") as? JsonPrimitive)?.takeIf { it.isString }?.content
    val category = failure?.get("codexErrorInfo")
    if (category != JsonPrimitive("usageLimitExceeded") &&
        !contains("you've hit your usage limit", ignoreCase = true)
    ) {
        return emptySet()
    }
    return setOfNotNull(trim(), message?.trim()?.takeIf { it.isNotEmpty() })
}

internal fun visibleTranscriptMessages(
    messages: List<ConversationMessage>
): List<ConversationMessage> {
    val hidden = mutableSetOf<Int>()
    messages.forEachIndexed { index, notice ->
        val texts = notice.turnFailureText()?.usageLimitTexts().orEmpty()
        if (texts.isNotEmpty()) {
            val turn = notice.metadata?.get("turnNumber")
            for (neighbor in listOf(index - 1, index + 1)) {
                val candidate = messages.getOrNull(neighbor) ?: continue
                val candidateTurn = candidate.metadata?.get("turnNumber")
                val sameTurn = turn == null || candidateTurn == null || turn == candidateTurn
                if (sameTurn && candidate.echoText() in texts) {
                    hidden += neighbor
                }
            }
        }
    }
    return messages.filterIndexed { index, _ -> index !in hidden }
}

private fun ConversationMessage.echoText(): String? {
    if (role !in setOf("assistant", "error") || error != null || isStreaming == true) return null
    return contentBlocks.takeIf { blocks -> blocks.all { it.type == "text" } }
        ?.joinToString("\n") { it.text.orEmpty() }?.trim()
}

/** The raw error a failure card shows, or null for any other message. */
internal fun ConversationMessage.failureDetails(): String? = turnFailureText() ?: when (role) {
    "error" -> error ?: contentBlocks.mapNotNull { it.text }.joinToString("\n")
    else -> null
}
