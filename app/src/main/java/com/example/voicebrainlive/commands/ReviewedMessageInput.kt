package com.example.voicebrainlive.commands

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** User-entered messages use an explicit app, recipient and delimiter. Only the guard may authorize them. */
object ReviewedMessageInput {
    private val pattern = Regex(
        """^(sms|whatsapp|messenger)\s+([^:：\r\n]{1,80})[:：] ?(.+)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private fun parse(text: String): Triple<String, String, String>? {
        if (text.length !in 1..4096) return null
        val (app, raw, body) = pattern.matchEntire(text.trimStart())?.destructured ?: return null
        val recipient = raw.trim()
        if (recipient.isEmpty() || body.isBlank() ||
            recipient.any { it in ";?？<>{}[]/\\\"&" || it.isISOControl() }) return null
        return Triple("send_" + app.lowercase(), recipient, body)
    }

    fun target(text: String): String? = parse(text)?.second

    suspend fun execute(
        text: String,
        current: () -> Boolean = { true },
        dispatch: suspend (String, String?, String?) -> String
    ): String? {
        val (command, target, body) = parse(text) ?: return null
        currentCoroutineContext().ensureActive()
        if (!current()) return "BLOCKED:STALE_MESSAGE_INPUT"
        return try {
            dispatch(command, target, body)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "FAILED:MESSAGE_REQUEST_UNAVAILABLE"
        }
    }
}
