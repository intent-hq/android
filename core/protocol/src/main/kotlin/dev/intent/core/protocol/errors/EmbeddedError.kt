package dev.intent.core.protocol.errors

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Finds the human sentence inside provider errors that wrap a JSON payload. */
internal class EmbeddedError private constructor(
    private val candidates: List<String?>,
    private val lastResort: String?,
    val hints: List<String>
) {
    fun humanText(fallback: String?): String? = (candidates + fallback + lastResort)
        .mapNotNull { it?.trim() }.firstOrNull { it.isNotEmpty() }

    companion object {
        private val messageKeys = listOf("message", "details", "detail", "reason", "error")
        private val hintKeys = listOf("codexErrorInfo", "errorKind")

        /** [text] must already have its transport wrappers removed. */
        @Suppress("ReturnCount") // Plain text, broken JSON, then a readable payload.
        fun parse(text: String): EmbeddedError {
            val open = text.indexOf('{')
            if (open < 0) return EmbeddedError(listOf(text), null, emptyList())
            val close = text.lastIndexOf('}')
            val payload = if (close > open) parseObject(text.substring(open, close + 1)) else null
            if (payload == null) {
                val hints = hintKeys.mapNotNull { scan(it, text) }
                return EmbeddedError(listOf(scan("message", text), text), null, hints)
            }
            val leading = text.substring(0, open).trim().trimEnd(':')
            return EmbeddedError(listOf(humanField(payload), leading), text, hints(payload))
        }

        private fun parseObject(source: String): JsonObject? =
            runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull()

        private fun objects(root: JsonObject): List<JsonObject> {
            val found = mutableListOf(root)
            var next = 0
            while (next < found.size) {
                found += found[next++].values.filterIsInstance<JsonObject>()
            }
            return found
        }

        private fun JsonObject.text(key: String): String? =
            (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.ifBlank { null }

        private fun humanField(root: JsonObject): String? {
            val nested = objects(root)
            return messageKeys.firstNotNullOfOrNull { key ->
                nested.firstNotNullOfOrNull { it.text(key) }
            } ?: (root["error"] as? JsonObject)?.text("type")
                ?: root.text("type")?.takeUnless { it == "error" }
        }

        private fun hints(root: JsonObject): List<String> = objects(root).flatMap { row ->
            hintKeys.flatMap { key ->
                listOfNotNull(row.text(key)) + (row[key] as? JsonObject)?.keys?.sorted().orEmpty()
            }
        }

        private fun scan(key: String, text: String): String? {
            val value = Regex("\"$key\"\\s*:\\s*(\"(?:\\\\.|[^\"\\\\])*\")").find(text)
                ?.groupValues?.get(1) ?: return null
            return runCatching { (Json.parseToJsonElement(value) as JsonPrimitive).content }
                .getOrNull()
        }
    }
}
