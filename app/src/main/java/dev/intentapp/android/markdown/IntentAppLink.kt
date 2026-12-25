package dev.intentapp.android.markdown

import androidx.compose.runtime.staticCompositionLocalOf
import java.net.URI
import java.net.URLDecoder

/** An `intent://local/…` route that leaves the current page. */
sealed interface IntentAppLink {
    data class Agent(val workspaceId: String?, val agentId: String, val messageId: String? = null) :
        IntentAppLink

    data class Note(val workspaceId: String, val noteId: String) : IntentAppLink

    data class Workspace(val id: String) : IntentAppLink

    companion object {
        fun parse(url: String): IntentAppLink? = runCatching {
            val uri = URI(url)
            val local = uri.scheme.equals("intent", true) && uri.host.equals("local", true)
            if (!local || !uri.rawPath.startsWith('/')) return null
            route(
                uri.rawPath.drop(1).removeSuffix("/").split('/').map {
                    decode(it) ?: return null
                }
            )
        }.getOrNull()

        @Suppress("ReturnCount") // One rule for each link shape.
        private fun route(parts: List<String>): IntentAppLink? {
            if (parts.size == 2 && parts[0] == "workspace") {
                return parts[1].takeUnless { it in reservedWorkspaces }?.let(::Workspace)
            }
            if (parts[0] == "agent") return agent(null, parts)
            if (parts[0] in nonAgentWorkspaces || parts.size < QUALIFIED_SIZE) return null
            val rest = parts.drop(1)
            return when (rest[0]) {
                "agent" -> agent(parts[0], rest)
                "note", "task" -> Note(parts[0], rest[1]).takeIf { rest.size == 2 }
                else -> null
            }
        }

        private fun agent(workspaceId: String?, parts: List<String>): Agent? = when {
            parts.size == 2 -> Agent(workspaceId, parts[1])
            parts.size == MESSAGE_SIZE && parts[2] == "message" ->
                Agent(workspaceId, parts[1], parts[MESSAGE_ID])
            else -> null
        }

        private fun decode(raw: String): String? =
            URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8").takeUnless {
                it.isBlank() || it == "." || it == ".." || '/' in it || '\\' in it
            }

        private val nonAgentWorkspaces = setOf("file", "new")
        private val reservedWorkspaces = setOf("__chief__", "new")
        private const val QUALIFIED_SIZE = 3
        private const val MESSAGE_SIZE = 4
        private const val MESSAGE_ID = 3
    }
}

val LocalOpenAppLink = staticCompositionLocalOf<((IntentAppLink) -> Unit)?> { null }
