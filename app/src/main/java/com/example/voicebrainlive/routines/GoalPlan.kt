package com.example.voicebrainlive.routines

import com.example.voicebrainlive.commands.AutomationCommandValidator
import com.google.gson.JsonParser

/** A review is a closed program. Neither a learned phrase nor the model supplies executable text. */
internal object GoalPlan {
    const val TYPE = "reviewed_steps"
    val labels = linkedMapOf(
        "get_battery_status" to "ဘက်ထရီ", "get_wifi_status" to "Wi-Fi ချိတ်ဆက်မှု",
        "get_current_time" to "အချိန်", "get_current_date" to "ရက်စွဲ",
        "storage" to "နေရာလွတ်", "volume" to "မီဒီယာအသံ",
        "battery_below" to "ဘက်ထရီ ဒီထက်နည်းမှ ဆက်လုပ်ရန်",
        "set_volume" to "မီဒီယာအသံ ပြောင်းရန်", "set_focus_mode" to "အာရုံစိုက်ချိန်",
        "end_focus_mode" to "အာရုံစိုက်ချိန် ရပ်ရန်", "set_ringer_normal" to "ဖုန်းမြည်သံ ဖွင့်ရန်",
        "set_ringer_vibrate" to "တုန်ခါမုဒ် ပြောင်းရန်", "set_ringer_silent" to "အသံတိတ်မုဒ် ပြောင်းရန်"
    )
    val reads = setOf("get_battery_status", "get_wifi_status", "get_current_time", "get_current_date", "storage", "volume")
    data class Step(val key: String, val amount: Int? = null) {
        fun label() = labels.getValue(key) + when {
            amount == null -> ""
            key == "set_focus_mode" -> " · $amount မိနစ်"
            else -> " · $amount%"
        }
        fun encode() = key + (amount?.let { ":$it" } ?: "")
    }
    data class Draft(val steps: List<Step>, val clock: RoutineTime? = null, val once: Boolean = true) {
        fun encode() = steps.joinToString(";") { it.encode() }
        fun describe() = steps.mapIndexed { i, s -> "${i+1}    ${s.label()}" }.joinToString("\n")
    }

    fun decode(sequence: String): Draft? {
        if (sequence.length !in 1..512) return null
        val tokens = sequence.split(';')
        if (tokens.size !in 1..AutomationCommandValidator.MAX_STEPS) return null
        return Draft(tokens.mapIndexed { i, token ->
            val key = token.substringBefore(':')
            val n = token.substringAfter(':', "").toIntOrNull()
            val step = Step(key, n)
            if (step.encode() != token || key !in labels) return null
            when (key) {
                "set_volume" -> if (n == null || n !in 0..100) return null
                "battery_below" -> if (i != 0 || tokens.size < 2 || n == null || n !in 1..100) return null
                "set_focus_mode" -> if (n == null || n !in 1..180) return null
                else -> if (n != null) return null
            }
            step
        })
    }

    // Legacy macros store media volume on a 0..150 scale and have no conditional instruction.
    fun macro(text: String): String? {
        val draft = parse(text) ?: return null
        if (draft.clock != null || draft.steps.any { it.key in setOf("battery_below", "storage", "volume") }) return null
        return draft.steps.joinToString(";") {
            if (it.key == "set_volume") "set_volume:${it.amount!! * 150 / 100}" else it.encode()
        }.takeIf { AutomationCommandValidator.validateSequence(it).valid }
    }

    fun fromModel(json: String): Draft? = runCatching {
        val array = JsonParser.parseString(json).asJsonArray
        if (array.size() !in 1..AutomationCommandValidator.MAX_STEPS) return null
        decode(array.joinToString(";") {
            require(it.isJsonPrimitive && it.asJsonPrimitive.isString && ';' !in it.asString)
            it.asString
        })
    }.getOrNull()

    private val timePrefix = Regex("""^(.{0,55}?(?:\d{1,2}:\d\d|\d{1,2}\s*နာရီ(?:ခွဲ|\s*\d{1,2}\s*မိနစ်)?|\d{1,2}\s*[ap]m)(?:\s*[ap]m)?(?:\s*မှာ)?)\s*(.+)$""")
    private val split = Regex("""\s*(?:၊|,|။|ပြီး(?:တော့|ရင်)?|ပီး(?:တော့|ရင်)?|ထို့နောက်|နဲ့|\b(?:and then|and|then)\b)\s*""")
    private val suffix = Regex("""(?:ပေးပါ|ပေး|ပါ|ပေးနော်|ပေးစမ်း|လိုက်ပါ|လိုက်|ချင်တယ်)$""")
    private val verbs = Regex("""(?:ကို)?(?:စစ်ဆေး|ကြည့်|စစ်|ပြောပြ|ပြော|ပြ|ဖတ်ပြ|သိ)$""")
    private val names = mapOf(
        "battery" to "get_battery_status", "batterylevel" to "get_battery_status",
        "ဘက်ထရီ" to "get_battery_status", "ဘက်ထရီအခြေအနေ" to "get_battery_status", "အားဘယ်လောက်ကျန်လဲ" to "get_battery_status",
        "wifi" to "get_wifi_status", "ဝိုင်ဖိုင်" to "get_wifi_status", "ဝိုင်ဖိုင်း" to "get_wifi_status",
        "time" to "get_current_time", "အချိန်" to "get_current_time", "နာရီ" to "get_current_time",
        "date" to "get_current_date", "ရက်စွဲ" to "get_current_date", "နေ့စွဲ" to "get_current_date",
        "storage" to "storage", "freespace" to "storage", "နေရာလွတ်" to "storage",
        "အသံ" to "volume", "volume" to "volume", "မီဒီယာအသံ" to "volume",
        "silentmode" to "set_ringer_silent", "အသံတိတ်ထား" to "set_ringer_silent", "အသံတိတ်" to "set_ringer_silent",
        "vibrate" to "set_ringer_vibrate", "တုန်ခါမုဒ်ပြောင်း" to "set_ringer_vibrate",
        "normalmode" to "set_ringer_normal", "ဖုန်းမြည်သံဖွင့်" to "set_ringer_normal",
        "stopfocus" to "end_focus_mode", "အာရုံစိုက်မုဒ်ပိတ်" to "end_focus_mode"
    )
    fun clean(text: String) = RoutineStorage.normalizeTrigger(text).map {
        if (it in '၀'..'၉') '0' + (it - '၀') else it
    }.joinToString("")
    fun parse(text: String, learned: (String) -> String? = { null }): Draft? {
        if (text.length !in 1..400) return null
        var body = clean(text)
        val m = timePrefix.matchEntire(body)
        val time = if (m == null) null else RoutineTime.parse(m.groupValues[1]) ?: return null
        if (m != null) body = m.groupValues[2]
        val once = m == null || !Regex("""နေ့|တိုင်း|ရက်|တနင်္|အင်္ဂါ|ဗုဒ္ဓဟူး|ကြာသပတေး|သောကြာ|စနေ|[a-z]{3}""")
            .containsMatchIn(m.groupValues[1])
        val steps = mutableListOf<Step>()
        val condition = Regex("""^(?:if battery (?:is )?(?:below|under) |ဘက်ထရီ\s*)(\d{1,3})\s*%(?:\s*(?:အောက်(?:ရောက်)?|ထက်နည်း)ရင်|(?=[ ,]))[ ၊,]*(.+)$""").matchEntire(body)
        if (condition != null) {
            steps += Step("battery_below", condition.groupValues[1].toInt())
            body = condition.groupValues[2]
        }
        for (part in split.split(body)) {
            if (part.isBlank()) return null
            val compact = part.replace("wi-fi","wifi").replace(" ","").replace(suffix,"")
            val volume = Regex("""(?:(?:set)?(?:media)?volume(?:to)?|(?:မီဒီယာ)?အသံ(?:ကို)?)(\d{1,3})(?:%|ရာခိုင်နှုန်း)?(?:ထား|တင်|ချ|ပြောင်း)?""").matchEntire(compact)
            val focus = Regex("""(?:focus(?:for)?|အာရုံစိုက်(?:မုဒ်)?)(\d{1,3})(?:min(?:ute)?s?|မိနစ်)(?:ထား|ဖွင့်)?""").matchEntire(compact)
            val simple = compact.replace(verbs,"").replace(Regex("^(check|tellme|show)(the)?"), "")
            steps += when {
                volume != null -> Step("set_volume", volume.groupValues[1].toInt())
                focus != null -> Step("set_focus_mode", focus.groupValues[1].toInt())
                simple in names -> Step(names.getValue(simple))
                else -> Step(learned(part)?.takeIf { it in reads } ?: return null)
            }
        }
        return decode(Draft(steps).encode())?.copy(clock = time, once = once)
    }
}
