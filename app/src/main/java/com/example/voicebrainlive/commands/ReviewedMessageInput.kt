package com.example.voicebrainlive.commands

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** User-entered messages use an explicit app, recipient and delimiter. Parsing supplies fields only. Authorization belongs to the dispatcher. */
object ReviewedMessageInput {
    private val pattern = Regex(
        """^(sms|whatsapp|messenger)\s+([^:：\r\n]{1,80})[:：] ?(.+)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    private val spokenSms = Regex(
        """^((?:ကို)?[^၊။:?!？\n\r]{1,80}?)\s*(?:ဆီကို|ဆီ|ကို)\s*(.+?)\s*လို့\s*(?:sms|(?:ရိုးရိုး\s*)?(?:စာတို|စာ|မက်ဆေ့ချ်|မက်စေ့|မက်ဆေ့))\s*ပို့(?:ပေး(?:လိုက်)?|လိုက်(?:ပေး)?)?(?:ပါ)?(?:နော်)?[။.!]?$""",
        RegexOption.IGNORE_CASE
    )

    internal fun parse(text: String): Triple<String, String, String>? {
        if (text.length !in 1..4096) return null
        val typed = pattern.matchEntire(text.trimStart())
        val (app, raw, body) = if (typed != null) typed.destructured.let { (a,r,b) -> Triple(a,r,b) }
        else {
            val (name, message) = spokenSms.matchEntire(text.trim().replaceFirst(Regex("^(?:အမြန်\\s*(?:ကွန်တက်|အဆက်အသွယ်)|quick\\s+contacts?)\\s*",RegexOption.IGNORE_CASE),""))?.destructured ?: return null
            if (Regex("မပို့|နောက်မှ|ပြီးရင်|မနက်ဖြန်|နဲ့").containsMatchIn(name)) return null
            if (message.isBlank() || message.startsWith("မပို့")) return null
            Triple("sms", ReviewedCallInput.recipient(name), message)
        }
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
