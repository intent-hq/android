package dev.intent.core.protocol.errors

import dev.intent.core.protocol.RpcError
import dev.intent.core.protocol.RpcErrorCode
import dev.intent.core.protocol.session.SessionDisconnectedException
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException

/** Turns protocol and provider errors into sentences a person can act on. */
object UserFacingErrorText {
    const val HOST = "the computer running Intent"
    const val DISCONNECTED = "Not connected to $HOST."
    const val TIMED_OUT = "Intent didn’t hear back from $HOST in time. Try again."

    private val wrapper = Regex(
        "^\\s*(?:internal error|session/prompt failed|json-rpc error\\s*-?\\d+|api error)\\s*:\\s*",
        RegexOption.IGNORE_CASE
    )
    private val httpError = Regex(
        "([a-z][a-z ]*?)\\s+api error\\s*:?\\s*([1-5]\\d\\d)\\b",
        RegexOption.IGNORE_CASE
    )
    private val boilerplate = setOf(
        "", "internal error", "unknown error", "server error", "invalid params",
        "invalid request", "method not found", "parse error", "error"
    )

    fun remote(error: RpcError): String {
        knownText(error.dataCode)?.let { return it }
        val peeled = peelWrappers(error.message)
        val text = EmbeddedError.parse(peeled).humanText(null) ?: peeled
        return httpText(text) ?: when (text.lowercase().trim(::isEdge)) {
            in boilerplate -> protocolText(error.code)
            else -> sentence(text)
        }
    }

    fun peelWrappers(text: String): String {
        var rest = text.trim()
        while (true) rest = wrapper.find(rest)?.let { rest.substring(it.range.last + 1) } ?: break
        return rest.trim()
    }

    private fun isEdge(value: Char) = value.isWhitespace() || value in ".,:;!?-'\"()[]"

    private fun sentence(text: String): String {
        val trimmed = text.trim().replaceFirstChar { it.uppercaseChar() }
        return if (trimmed.lastOrNull()?.isLetterOrDigit() == true) "$trimmed." else trimmed
    }

    private fun knownText(code: String?): String? = when (code) {
        "not-found" -> "This was deleted or moved on $HOST."
        "access-revoked" -> "Your access to this computer was removed."
        "rate-limited" -> "Too many requests. Wait a moment, then try again."
        "source-control-unauthorized" ->
            "Your GitHub or GitLab account needs to be reconnected on $HOST."
        "github-unreachable" ->
            "The computer running Intent couldn’t reach GitHub. " +
                "Check that computer’s internet connection, then try again."
        else -> null
    }

    private fun protocolText(code: Int): String = when (code) {
        RpcErrorCode.METHOD_NOT_FOUND ->
            "This needs a newer version of Intent on $HOST. Update Intent there, then try again."
        RpcErrorCode.INVALID_PARAMS, RpcErrorCode.INVALID_REQUEST, RpcErrorCode.PARSE_ERROR ->
            "The computer running Intent didn’t accept this request. " +
                "Updating Intent on both devices may fix it."
        else -> "Something went wrong on $HOST. Try again."
    }

    @Suppress("MagicNumber") // HTTP status codes.
    private fun httpText(text: String): String? {
        val (name, status) = httpError.find(text)?.destructured ?: return null
        val service = when {
            name.contains("github", true) -> "GitHub"
            name.contains("gitlab", true) -> "GitLab"
            name.contains("source control", true) -> "Your Git host"
            else -> "The service"
        }
        return when (status.toInt()) {
            401, 403 ->
                "$service rejected the request. Reconnect your account on $HOST, " +
                    "then try again."
            404 -> "$service couldn’t find what was requested. It may have been deleted or renamed."
            429 -> "$service is limiting requests right now. Wait a moment, then try again."
            in 500..599 -> "$service is having problems right now. Try again in a few minutes."
            else -> null
        }
    }
}

/** The failure behind future and executor wrappers. */
fun Throwable.rootFailure(): Throwable {
    var failure = this
    while (failure is CompletionException || failure is ExecutionException) {
        failure = failure.cause ?: break
    }
    return failure
}

fun Throwable.isConnectionLoss(): Boolean = rootFailure() is SessionDisconnectedException

fun Throwable.userMessage(fallback: String): String = when (val failure = rootFailure()) {
    is TimeoutException -> UserFacingErrorText.TIMED_OUT
    else -> failure.message?.ifBlank { null } ?: fallback
}
