package com.example.voicebrainlive.routines

/** Only rewrite number words immediately before a time unit. */
internal object SpokenTime {
    private val units = listOf("", "တစ်", "နှစ်", "သုံး", "လေး", "ငါး", "ခြောက်", "ခုနစ်", "ရှစ်", "ကိုး")
    private val words = buildMap {
        for (i in 1..9) {
            put(units[i], i)
            val tens = (if (i == 1) "" else units[i]) + "ဆယ်"
            put(tens, i * 10)
            for (j in 1..9) {
                put(tens + "့" + units[j], i * 10 + j)
                put(java.text.Normalizer.normalize(tens + "့" + units[j], java.text.Normalizer.Form.NFC), i * 10 + j)
                put(tens + units[j], i * 10 + j)
            }
        }
        put("တ", 1)
        put("ခုနှစ်", 7)
        put("တစ်ရာ", 100)
    }
    private val number = Regex("(?:" + words.keys.sortedByDescending { it.length }.joinToString("|") + ")(?=နာရီ|မိနစ်)")
    fun normalize(s: String): String {
        val compact = s.replace("မီနစ်","မိနစ်").replace("နာရီ ဝက်","နာရီဝက်")
            .replace(Regex("""(?:တစ်|တ)?နာရီဝက်"""),"30မိနစ်")
        return number.replace(compact) { words.getValue(it.value).toString() }
    }

    private val musicQuestion = Regex("""(?:အခု)?(?:သီချင်း|သီးချင်း|သိချင်း)(?:လေး)?(?:ကို)?ဖွင့်(?:ပေး)?(?:ပြီး|ပီး)(?:တော့)?(?:အချိန်သတ်မှတ်(?:ပြီး|ပီး)|အချိန်တန်ရင်|ခဏနေရင်)?(?:ပြန်)?(?:ပိတ်|ရပ်)(?:ပေး|လိုက်)?(?:ပါ)?""")
    private val duration = Regex("""([0-9]{1,3})(နာရီ|မိနစ်)(?:လောက်)?(?:ကြာရင်|နေရင်|ကြာအောင်)?(?:ပြန်)?(?:ပိတ်|ရပ်)?(?:ပေး)?(?:ပါ)?""")
    fun compact(raw:String) = normalize(raw.trim().trimEnd('။','.','!').replace(Regex("[ \\t၊]+"), "")
        .map { if (it in '၀'..'၉') '0' + (it - '၀') else it }.joinToString(""))
    fun needsDuration(text:String) = musicQuestion.matches(compact(text))
    fun musicAnswer(text:String):String? {
        val (amount, unit) = duration.matchEntire(compact(text))?.destructured ?: return null
        val minutes = amount.toInt() * if (unit=="နာရီ") 60 else 1
        return if (minutes in 1..180) "သီချင်းဖွင့်ပြီး " + minutes + " မိနစ်ကြာရင် ပိတ်ပေးပါ" else null
    }
}
