package com.example.voicebrainlive.gemini

/** Stable IDs are stored in secure preferences. UI labels can change independently. */
internal object AssistantOptions {
    val voices = linkedMapOf(
        "Aoede" to "Aoede · ပေါ့ပါး",
        "Charon" to "Charon · တည်ငြိမ်",
        "Fenrir" to "Fenrir · တက်ကြွ",
        "Kore" to "Kore · ပြတ်သား",
        "Puck" to "Puck · ရွှင်လန်း",
        "Zephyr" to "Zephyr · လန်းဆန်း",
        "Sulafat" to "Sulafat · နွေးထွေး",
        "Achernar" to "Achernar · နူးညံ့",
        "Algieba" to "Algieba · ချောမွေ့",
        "Despina" to "Despina · ညင်သာ"
    )
    val liveModels = linkedMapOf(
        "models/gemini-live-1" to "Gemini Live 1",
        "models/gemini-4-live" to "Gemini 4 Live",
        "models/gemini-3.1-flash-live-preview" to "3.1 Flash Live Preview"
    )
    val planners = linkedMapOf(
        "local" to "ဖုန်းထဲမှာပဲ စီစဉ်မယ်",
        "gemini-3.5-flash-lite" to "Flash-Lite 3.5 · အမြန်",
        "gemini-4-hydrogen" to "Hydrogen 4 · ဟန်ချက်ညီ",
        "gemini-4-neon" to "Neon 4 · အသေးစိတ်",
        "gemini-3.8-flash" to "Flash 3.8"
    )
    val styles = linkedMapOf(
        "natural" to "သဘာဝကျကျ",
        "warm" to "မိတ်ဆွေလို နွေးနွေးထွေးထွေး",
        "brief" to "မြန်မြန်နဲ့ တိုတိုရှင်းရှင်း",
        "calm" to "ဖြည်းဖြည်းနဲ့ ပီပီသသ"
    )
    val readingModes = linkedMapOf(
        "summary" to "အကျဉ်းချုပ် ဖတ်ပြမယ်",
        "full" to "စာအပြည့် ဖတ်ပြမယ်"
    )
    fun delivery(id: String): String = when (id) {
        "warm" -> "Use a warm, conversational voice with gentle intonation and natural pauses, like a trusted friend."
        "brief" -> "Speak briskly and clearly. Give the result first. Keep routine answers to a single short sentence."
        "calm" -> "Use a calm, slower pace. Articulate names, times and numbers distinctly with short pauses."
        else -> "Speak naturally in the user's language. Match their pace and use idiomatic Burmese when appropriate."
    } + " Keep all requested details and required confirmations. Never speak stage directions."
}
