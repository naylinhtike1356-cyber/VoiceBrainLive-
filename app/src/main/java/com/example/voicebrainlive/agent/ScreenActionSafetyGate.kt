package com.example.voicebrainlive.agent

import com.example.voicebrainlive.commands.CommandSafetyPolicy
import java.util.Locale

enum class SafetyRiskCategory {
    NONE,
    SEND,
    DELETE,
    PAY
}

data class SafetyGateDecision(
    val requiresConfirmation: Boolean,
    val category: SafetyRiskCategory,
    val burmeseConfirmationMessage: String
)

/**
 * Safety gate for screen-agent and plan actions covering Send / Delete / Pay.
 * Produces a clear Burmese confirmation explaining exactly what will happen before acting.
 */
object ScreenActionSafetyGate {

    private val READ_OR_TEACH_COMMANDS = setOf(
        "read_screen_contents",
        "teach_tap",
        "show_tap_guide",
        "teach_click",
        "dismiss_teach_guide"
    )

    private val DIRECT_SEND_COMMANDS = setOf(
        "send_sms",
        "send_messenger",
        "send_whatsapp",
        "send_email",
        "send_to_notion",
        "send_last_note_to_notion"
    )

    private val DIRECT_DELETE_COMMANDS = setOf(
        "delete_note",
        "clear_notes",
        "delete_contact",
        "delete_notion_note",
        "delete_calendar_event",
        "delete_scheduled_routine",
        "clear_memory",
        "forget_memory",
        "clear_text"
    )

    private val DIRECT_PAY_COMMANDS = setOf(
        "pay",
        "transfer_money",
        "purchase",
        "checkout",
        "confirm_payment"
    )

    private val UI_ACTION_COMMANDS = setOf(
        "click_text",
        "click_at",
        "long_click",
        "double_click",
        "input_text",
        "perform_system_action"
    )

    private val PAY_ENGLISH_REGEX = Regex(
        """\b(pay|payment|buy\s+now|buy|purchase|checkout|place\s+order|confirm\s+order|transfer|subscribe|donate)\b""",
        RegexOption.IGNORE_CASE
    )
    private val PAY_BURMESE_KEYWORDS = listOf(
        "ငွေပေးချေ", "ငွေလွှဲ", "ဝယ်မည်", "မှာယူမည်", "ပေးချေ", "ငွေချေ", "အတည်ပြု ဝယ်ယူ"
    )

    private val DELETE_ENGLISH_REGEX = Regex(
        """\b(delete|remove|trash|erase|uninstall|clear\s+all|reset|destroy)\b""",
        RegexOption.IGNORE_CASE
    )
    private val DELETE_BURMESE_KEYWORDS = listOf(
        "ဖျက်", "ပယ်ဖျက်", "ရှင်းပစ်", "အကုန်ဖျက်"
    )

    private val SEND_ENGLISH_REGEX = Regex(
        """\b(send|post|publish|submit|reply|forward|share\s+now|call|dial|sms|confirm|approve|allow)\b""",
        RegexOption.IGNORE_CASE
    )
    private val SEND_BURMESE_KEYWORDS = listOf(
        "ပို့", "တင်မည်", "ဖုန်းခေါ်", "ခေါ်ဆို", "အတည်ပြု", "ခွင့်ပြု", "보내기", "전송", "통화", "삭제", "결제"
    )

    /** Commands already routed through [com.example.voicebrainlive.commands.ActionTargetResolver] in executePlan. */
    internal val GUARD_BACKED_DIRECT_COMMANDS = setOf(
        "send_sms",
        "send_messenger",
        "send_whatsapp",
        "send_email",
        "send_to_notion",
        "delete_note",
        "clear_notes",
        "delete_contact"
    )

    fun evaluate(
        commandType: String,
        target: String? = null,
        value: String? = null,
        screenContext: String? = null
    ): SafetyGateDecision {
        val canonical = CommandSafetyPolicy.canonical(commandType)
        if (canonical in READ_OR_TEACH_COMMANDS) {
            return SafetyGateDecision(false, SafetyRiskCategory.NONE, "")
        }

        val resolvedLabel = resolveElementLabelFromDump(target, screenContext)
        val effectiveTarget = resolvedLabel ?: target

        val category = when {
            canonical in DIRECT_PAY_COMMANDS -> SafetyRiskCategory.PAY
            canonical in DIRECT_DELETE_COMMANDS -> SafetyRiskCategory.DELETE
            canonical in DIRECT_SEND_COMMANDS -> SafetyRiskCategory.SEND
            canonical in UI_ACTION_COMMANDS -> classifyUiTarget(effectiveTarget, value)
            else -> SafetyRiskCategory.NONE
        }

        if (category == SafetyRiskCategory.NONE) {
            return SafetyGateDecision(false, SafetyRiskCategory.NONE, "")
        }

        val msg = buildBurmeseConfirmation(
            category = category,
            commandType = canonical,
            target = effectiveTarget,
            value = value
        )
        return SafetyGateDecision(true, category, msg)
    }

    private fun classifyUiTarget(target: String?, value: String?): SafetyRiskCategory {
        val combined = listOfNotNull(target, value).joinToString(" ").trim()
        if (combined.isBlank()) return SafetyRiskCategory.NONE

        if (PAY_ENGLISH_REGEX.containsMatchIn(combined) || PAY_BURMESE_KEYWORDS.any { combined.contains(it) }) {
            return SafetyRiskCategory.PAY
        }
        if (DELETE_ENGLISH_REGEX.containsMatchIn(combined) || DELETE_BURMESE_KEYWORDS.any { combined.contains(it) }) {
            return SafetyRiskCategory.DELETE
        }
        if (SEND_ENGLISH_REGEX.containsMatchIn(combined) || SEND_BURMESE_KEYWORDS.any { combined.contains(it) }) {
            return SafetyRiskCategory.SEND
        }
        return SafetyRiskCategory.NONE
    }

    private fun resolveElementLabelFromDump(target: String?, screenContext: String?): String? {
        if (target.isNullOrBlank() || screenContext.isNullOrBlank()) return null
        val indexMatch = Regex("""^(?:#|နံပါတ်\s*|element\s*|အမှတ်\s*)?([၀-၉0-9]+)$""", RegexOption.IGNORE_CASE)
            .find(target.trim()) ?: return null
        val asciiDigits = indexMatch.groupValues[1]
            .replace("၀", "0").replace("၁", "1").replace("၂", "2").replace("၃", "3").replace("၄", "4")
            .replace("၅", "5").replace("၆", "6").replace("၇", "7").replace("၈", "8").replace("၉", "9")
        val idx = asciiDigits.toIntOrNull() ?: return null
        val marker = "[#$idx]"
        val matchingLine = screenContext.lineSequence().firstOrNull { it.contains(marker) } ?: return null
        val afterMarker = matchingLine.substringAfter(marker).trim()
        // Strip trailing metadata like "(Button) [Clickable] [Pos: x,y]" while keeping the label
        val labelOnly = afterMarker.substringBefore(" (").trim()
        return labelOnly.ifBlank { afterMarker }
    }

    private fun buildBurmeseConfirmation(
        category: SafetyRiskCategory,
        commandType: String,
        target: String?,
        value: String?
    ): String {
        val (titleMy, consequenceMy) = when (category) {
            SafetyRiskCategory.PAY ->
                "ငွေပေးချေခြင်း (Pay)" to "ငွေပေးချေမှု သို့မဟုတ် ငွေလွှဲမှု ဖြစ်ပေါ်ပါမည်။"
            SafetyRiskCategory.DELETE ->
                "ဖျက်သိမ်းခြင်း (Delete)" to "ဒေတာ သို့မဟုတ် စာသားများ အပြီးအပိုင် ဖျက်သိမ်းခံရနိုင်ပါသည်။"
            SafetyRiskCategory.SEND ->
                "ပေးပို့ခြင်း (Send)" to "ပြင်ပသို့ စာ သို့မဟုတ် အချက်အလက် ပေးပို့သွားပါမည်။"
            SafetyRiskCategory.NONE -> "" to ""
        }
        val cleanTarget = target?.trim().takeIf { !it.isNullOrBlank() } ?: "(မသတ်မှတ်ရသေး)"
        val cleanValue = value?.trim().takeIf { !it.isNullOrBlank() }
        return buildString {
            append("NEEDS_APPROVAL: [$titleMy] အတွက် အတည်ပြုချက် လိုအပ်ပါသည်။\n")
            append("• လုပ်ဆောင်ချက်: $commandType → \"$cleanTarget\"\n")
            if (cleanValue != null) {
                append("• အကြောင်းအရာ: \"${cleanValue.take(120)}\"\n")
            }
            append("• ဖြစ်ပေါ်မည့်အကျိုးဆက်: $consequenceMy\n")
            append("ဆက်လုပ်လိုပါက ကိုယ်တိုင်စစ်ဆေးပြီး အတည်ပြုပေးပါ။")
        }
    }
}
