package dev.intent.core.protocol.errors

enum class TurnFailureCategory(
    val title: String,
    internal val replacement: String? = null,
    internal val fallback: String? = null
) {
    UsageLimit("Usage limit reached", fallback = "The provider’s usage limit was reached."),
    Authentication("Sign-in required", fallback = "The provider needs you to sign in again."),
    Network("Connection lost", fallback = "The connection to the provider was interrupted."),
    Unreachable(
        "Can’t reach the provider",
        replacement = "The computer running Intent couldn’t connect to the provider. " +
            "Check that computer’s internet connection, then send your message again."
    ),
    Generic("Turn failed")
}

class TurnFailureSummary(val details: String) {
    val category: TurnFailureCategory
    val message: String?
    val link: String?

    init {
        val embedded = EmbeddedError.parse(UserFacingErrorText.peelWrappers(details))
        category = classify(details.lowercase(), embedded.hints.map { it.lowercase() })
        message = category.replacement ?: embedded.humanText(category.fallback)
        link = message?.let(webLink::find)?.value?.trimEnd('.', ',', ')', ';', ':', '!', '?')
    }

    private companion object {
        val webLink = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)
        val limitHints =
            setOf("usagelimitexceeded", "ratelimitexceeded", "rate_limit", "billing_error")
        val limitText = Regex(
            "usage limit|usagelimitexceeded|ratelimitexceeded|" +
                "hit your (?:session |weekly )?limit|\\b5-hour limit|\\bweekly limit|·\\s*resets\\b"
        )
        val authentication = listOf(
            "authentication_failed",
            "authentication failed",
            "authentication required",
            "not authenticated",
            "unauthorized",
            "invalid api key",
            "please log in",
            "please sign in"
        )
        val unreachable = listOf(
            "enotfound",
            "eai_again",
            "getaddrinfo",
            "can't reach the api server",
            "can’t reach the api server",
            "unable to connect to api"
        )
        val network = listOf(
            "econnreset", "connection reset", "econnrefused", "connection refused", "etimedout",
            "connection timed out", "timed out connecting", "network timeout", "socket hang up",
            "network error", "network is unreachable", "connection closed", "connection lost"
        )

        fun classify(text: String, hints: List<String>): TurnFailureCategory = when {
            hints.any { it in limitHints } -> TurnFailureCategory.UsageLimit
            "authentication_failed" in hints -> TurnFailureCategory.Authentication
            limitText.containsMatchIn(text) -> TurnFailureCategory.UsageLimit
            authentication.any { it in text } -> TurnFailureCategory.Authentication
            unreachable.any { it in text } -> TurnFailureCategory.Unreachable
            network.any { it in text } -> TurnFailureCategory.Network
            else -> TurnFailureCategory.Generic
        }
    }
}
