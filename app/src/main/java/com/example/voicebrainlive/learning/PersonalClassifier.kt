package com.example.voicebrainlive.learning

import android.content.Context
import java.util.Locale
import kotlin.math.exp
import kotlin.math.sqrt

/** A small multinomial logistic regression. Only examples persist, never a stale copy of weights. */
internal object PersonalClassifier {
    enum class Label(val tool: String, val mode: String?, val title: String, val exactOnly: Boolean = false) {
        TIME("get_current_time", "time", "အချိန်"),
        DATE("get_current_date", "date", "ရက်စွဲ"),
        BATTERY("get_battery_status", null, "ဘက်ထရီ"),
        WIFI("get_wifi_status", null, "Wi-Fi အခြေအနေ"),
        BLUETOOTH("get_bluetooth_status", null, "Bluetooth အခြေအနေ"),
        LIGHT_ON("turn_on_flashlight", null, "ဓာတ်မီးဖွင့်", true),
        LIGHT_OFF("turn_off_flashlight", null, "ဓာတ်မီးပိတ်", true),
        LOUDER("volume_up", null, "အသံတိုးမြှင့်", true),
        QUIETER("volume_down", null, "အသံလျှော့", true),
        APP("open_app", null, "App ဖွင့်", true),
        PAUSE("pause_music", null, "သီချင်းခဏရပ်", true),
        RESUME("resume_music", null, "သီချင်းဆက်ဖွင့်", true),
        NEXT("next_track", null, "နောက်သီချင်း", true),
        PREVIOUS("previous_track", null, "အရင်သီချင်း", true)
    }
    data class Sample(val text: String, val label: Label, val target: String = "")
    private val seeds = mapOf(
        Label.TIME to "what time is it|time now|ဘယ်နှနာရီရှိပြီလဲ|အချိန်ပြောပြပါ",
        Label.DATE to "what date is it|today date|ဒီနေ့ဘယ်နေ့လဲ|ရက်စွဲပြောပြပါ",
        Label.BATTERY to "battery level|remaining battery|ဘက်ထရီဘယ်လောက်ကျန်လဲ|ဘတ်ထရီလက်ကျန်",
        Label.WIFI to "wifi status|wifi connected|ဝိုင်ဖိုင်အခြေအနေ|ဝိုင်ဖိုင်ရလား",
        Label.BLUETOOTH to "bluetooth status|bluetooth enabled|ဘလူးတုသ်အခြေအနေ"
    ).flatMap { (label, group) -> group.split('|').map { Sample(it, label) } }
    private val excluded = Regex("""[\d၀-၉:/@]|ဖုန်း|ပို့|ခေါ်|မပြော|မေးလ်|ဖွင့်|ပိတ်|သတိပေး|နှိုး|(?:alarm|timer|remind|message|dial|text |phone|stop|cancel|never|don't|do not|schedule|open |turn |delete|email)""", RegexOption.IGNORE_CASE)
    fun valid(text: String, label: Label? = null): Boolean {
        if (!IntentPatternLearner.safeExample(text) || text.none { it.isLetter() }) return false
        val checked = if (label?.exactOnly == true)
            text.replace("ဖွင့်", "").replace("ပိတ်", "").replace(Regex("(?i)^(open|turn) "), "")
        else text
        return !excluded.containsMatchIn(checked) && !text.contains("မပိတ်")
    }

    fun labelFor(tool: String) = when (tool) {
        "get_time" -> Label.TIME
        "get_date" -> Label.DATE
        else -> Label.entries.find { it.tool == tool }
    }

    private fun features(text: String): Set<String> {
        val clean = text.lowercase(Locale.ROOT).filter { it.isLetter() || it.category in marks }
        return (clean.windowed(2) + clean.windowed(3)).toSet()
    }
    private val marks = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK)

    class Model(val examples: List<Sample>) {
        private val weights = mutableMapOf<String, DoubleArray>()
        private val personal = examples.map { features(it.text) to it.label }
        private fun probabilities(x: Set<String>): DoubleArray {
            val logits = DoubleArray(Label.entries.size)
            val scale = sqrt(x.size.toDouble())
            for (key in x) {
                val w = weights[key] ?: continue
                for (i in logits.indices) logits[i] += w[i] / scale
            }
            val top = logits.max()
            val sum = logits.indices.sumOf { exp(logits[it] - top) }
            return DoubleArray(logits.size) { exp(logits[it] - top) / sum }
        }

        init {
            val rows = (seeds.map { features(it.text) to it.label } + personal).filter { it.first.isNotEmpty() }
            // Stochastic gradient descent on cross-entropy with unit-length character n-grams.
            repeat(28) { epoch ->
                for ((x, y) in rows) {
                    val p = probabilities(x)
                    val step = 0.85 / (1 + epoch * 0.05) / sqrt(x.size.toDouble())
                    for (key in x) {
                        val w = weights.getOrPut(key) { DoubleArray(p.size) }
                        for (i in p.indices) w[i] += step * ((if (i == y.ordinal) 1.0 else 0.0) - p[i])
                    }
                }
            }
        }

        fun predict(text: String): Label? = recognize(text)?.takeUnless { it.exactOnly }

        /** The preview can explain a likely control, but only exact, reviewed shortcuts may run it. */
        fun recognize(text: String): Label? {
            if (!valid(text) || personal.isEmpty()) return null
            val x = features(text)
            if (x.size < 5) return null
            val p = probabilities(x)
            val best = Label.entries.maxBy { p[it.ordinal] }
            if (p[best.ordinal] < 0.80) return null
            // Require evidence from the owner's examples, reject mixed and out-of-domain input.
            val matches = personal.filter { (row, _) ->
                val overlap = x.count { it in row }
                overlap >= 0.60 * x.size && overlap >= 0.60 * row.size
            }
            return best.takeIf { matches.isNotEmpty() && matches.all { it.second == best } }
        }
    }

    @Volatile private var cached: Model? = null
    fun reset() { cached = null }

    /** Call from a worker thread. Refit after corrections, approvals, deletion or process restart. */
    fun train(context: Context, force: Boolean = false): Model? = synchronized(IntentPatternLearner) {
        if (!IntentPatternLearner.enabled(context)) return null
        val samples = IntentPatternLearner.getAllPatterns(context).mapNotNull {
            val label = labelFor(it.commandType) ?: return@mapNotNull null
            if (!it.confirmed && (it.hits < 3 || label.exactOnly)) return@mapNotNull null
            if (label == Label.APP) {
                if (!it.lastTarget.startsWith("package:")) return@mapNotNull null
            } else if (it.lastTarget.isNotBlank()) return@mapNotNull null
            if (!valid(it.phrase, label)) return@mapNotNull null
            Sample(it.phrase, label, it.lastTarget)
        }.sortedBy { it.text }
        if (samples.isEmpty()) { reset(); return null }
        if (!force) cached?.takeIf { it.examples == samples }?.let { return it }
        Model(samples).also { cached = it }
    }
}
