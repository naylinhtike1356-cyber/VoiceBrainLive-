package com.example.voicebrainlive.routines

import java.text.Normalizer
import java.util.Locale

/** Closed two-step music recipe, never a generic command-sequence interpreter. */
object SleepWakePhrases {
    private val no=Regex("[?？\"“”'\n\r]|မဖွင့်|မပိတ်|မလုပ်|မရပ်|မနက်ဖြန်|နေ့တိုင်း|လား|\\b(?:not|don't|tomorrow|daily)\\b")
    private val suffix=Regex("(?:ပေး(?:ပါ)?(?:ဦး|ဦး|နော်)?|လိုက်(?:ပါ)?|ပါ(?:ဦး|ဦး|နော်)?|ခိုင်းတာ|ခိုင်းတယ်|လုပ်ပေးပါ|ဦး|ဦး|နော်)$")
    private val duration="([0-9]{1,3})(?:မိနစ်|မီနစ်|minutes?)(?:လောက်)?(?:ကြာရင်|နေရင်|အကြာမှာ|ပြီးရင်|ပီးရင်|ပြည့်ရင်|ကြာမှ|ကြာခါမှ|later)?"
    private val stop="(?:ပြန်)?(?:ပိတ်|ရပ်)(?:ထား)?"
    private val music="(?:သီချင်း|သီးချင်း|မီဒီယာ)(?:လေး)?(?:ကို)?"
    private val after=Regex("(?:(?:$music)?$duration(?:$music)?$stop|(?:$music)?$stop(?:$music)?$duration)")
    private val bedtime=Regex("(?:အိပ်တော့မယ်(?:ဆိုရင်)?)?(?:အိပ်ရာဝင်|အိပ်ချိန်)?$music(?:လေး)?ဖွင့်(?:ပေး)?(?:ပြီး|ပီး)$duration(?:$music)?$stop")
    private val englishPlayThenStop = Regex("^(?:please\\s+)?play\\s+(?:bedtime\\s+)?(?:music|song|songs)\\s+(?:for\\s+)?([0-9]{1,3})\\s*(?:min(?:ute)?s?)\\s*(?:(?:and\\s+)?then|and)\\s*(?:stop|pause)(?:\\s+(?:music|it|playback))?$")
    private val englishStopAfter = Regex("^(?:please\\s+)?(?:stop|pause)\\s+(?:the\\s+)?(?:music|playback)\\s+(?:in|after)\\s+([0-9]{1,3})\\s*(?:min(?:ute)?s?)$")
    private fun normalizeEnglishNumberWords(raw: String): String {
        val words = mapOf(
            "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
            "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
            "fifteen" to "15", "twenty" to "20", "thirty" to "30", "forty-five" to "45",
            "forty five" to "45", "sixty" to "60"
        )
        var out = raw
        words.forEach { (w, d) -> out = out.replace(Regex("\\b$w\\b"), d) }
        return out
    }
    fun match(text:String):Triple<String,String?,String?>? {
        if(text.length !in 1..300)return null
        var s=Normalizer.normalize(text,Normalizer.Form.NFC).lowercase(Locale.ROOT).trim()
        if(no.containsMatchIn(s))return null
        val englishNormalized = normalizeEnglishNumberWords(s).replace(Regex("[.!]+$"), "").replace(Regex("\\s+"), " ").trim()
        englishPlayThenStop.matchEntire(englishNormalized)?.let {
            val n = it.groupValues[1].toIntOrNull() ?: return null
            if (n !in 1..180) return null
            return Triple("start_bedtime_music", if (englishNormalized.contains("bedtime")) "bedtime" else "resume", n.toString())
        }
        englishStopAfter.matchEntire(englishNormalized)?.let {
            val n = it.groupValues[1].toIntOrNull() ?: return null
            if (n !in 1..180) return null
            return Triple("set_music_sleep_timer", null, n.toString())
        }
        s=s.removePrefix("ကျေးဇူးပြုပြီး").trim().trimEnd('။','.','!').trim()
            .replace("သိချင်း", "သီချင်း")
        s=suffix.replace(s,"").replace(Regex("\\s+"),"")
            .map{if(it in '၀'..'၉')'0'+(it-'၀')else it}.joinToString("")
            .replace("၊","").replace("။","").removePrefix("ငါ").removePrefix("ကျွန်တော်").removePrefix("ကျွန်မ")
            .replace("နှိုးစက်ကို","နှိုးစက်").replace("နိုးစက်ကို","နိုးစက်")
        s=SpokenTime.normalize(s)
        if(s in setOf("နှိုးစက်ရပ်","နှိုးစက်ပိတ်","နိုးစက်ရပ်","နိုးစက်ပိတ်","နှိုးစက်ဖျက်","နိုးစက်ဖျက်","နှိုးစက်ပယ်ဖျက်","နိုးစက်ပယ်ဖျက်","နှိုးစက်ဖျက်သိမ်း","နိုးစက်ဖျက်သိမ်း","နှိုးစက်နဲ့အသံရပ်","အသံရောနှိုးစက်ရောရပ်","နှိုးစက်ရောအသံရောရပ်"))return Triple("stop_wake_alarm",null,null)
        if(s in setOf("ရပ်","ရပ်တော့","ရပ်လိုက်တော့","နိုးပြီ","နိုးပါပြီ"))return Triple("stop_wake_alarm",null,null)
        if(s in setOf("သီချင်းပိတ်ချိန်ပယ်ဖျက်","သီချင်းပိတ်မယ့်အချိန်ပယ်ဖျက်","သီချင်းတိုင်မာပယ်ဖျက်"))return Triple("cancel_music_sleep_timer",null,null)
        bedtime.matchEntire(s)?.let{
            val n=it.groupValues[1].toInt();if(n !in 1..180)return null
            return Triple("start_bedtime_music",if(s.contains("အိပ်"))"bedtime"else "resume",n.toString())
        }
        after.matchEntire(s)?.let{
            if(!s.contains("သီချင်း")&&!s.contains("သီးချင်း")&&!s.contains("မီဒီယာ"))return null
            val rawNum = it.groupValues[1].ifBlank { it.groupValues.getOrNull(2) ?: "" }
            val n = rawNum.toIntOrNull() ?: return null
            if(n !in 1..180)return null
            return Triple("set_music_sleep_timer",null,n.toString())
        }
        return null
    }
    fun isWakeStop(text:String)=match(text)?.first=="stop_wake_alarm"
    fun blocksClockTimer(recipe:Triple<String,String?,String?>?,tool:String)=
        recipe?.first in setOf("set_music_sleep_timer","start_bedtime_music") &&
            tool in setOf("set_timer","set_reminder","add_scheduled_routine","add_routine")
    fun requiresUserRecipe(tool:String)=tool in setOf("set_music_sleep_timer","start_bedtime_music","cancel_music_sleep_timer","set_alarm","stop_wake_alarm","cancel_wake_alarm")
    fun matchesUserRecipe(recipe:Triple<String,String?,String?>?,tool:String,target:String?,value:String?):Boolean {
        if(recipe==null||recipe.first!=tool)return false
        return when(tool){
            "set_alarm"->recipe.second!=null&&target==recipe.second
            "set_music_sleep_timer","start_bedtime_music"->target==recipe.second&&value==recipe.third
            else->target.isNullOrBlank()&&value.isNullOrBlank()
        }
    }
}

/** Ephemeral bounded input-transcription buffer; never accepts model/tool output or persists text.
 * Only a closed recipe is copied onto the queued call, and it can only reject a wrong Clock tool.
 */
class SleepWakeTranscript(private val now:()->Long = { System.nanoTime()/1_000_000 }) {
    private var musicQuestionAt:Long? = null
    private var alarmQuestionAt:Long? = null
    private var ambiguousHour: String? = null
    private fun recent(at:Long?) = at != null && now()-at in 0..45_000L
    private fun effectiveInput() = if (recent(musicQuestionAt)) SpokenTime.musicAnswer(text) ?: text else text
    private var text=""
    private var newTurn=false
    private var overflow=false
    private var toolQueued = false
    private var automationQueued = false
    fun input(fragment:String){
        if(newTurn){text="";overflow=false;newTurn=false;toolQueued=false;automationQueued=false}
        if(overflow)return
        val next=when{ text.isEmpty()->fragment;fragment.startsWith(text)->fragment;text.endsWith(fragment)->text;else->text+fragment }
        if(next.length>300){text="";overflow=true}else text=next
    }
    fun finish(){
        if (!newTurn) {
            musicQuestionAt = if (!overflow && SpokenTime.needsDuration(text)) now() else null
            alarmQuestionAt = if (!overflow && com.example.voicebrainlive.OfflineCommandMatcher.matchDirectAction(text)
                == Triple("set_alarm",null,null)) now() else null
            ambiguousHour = if (alarmQuestionAt != null)
                Regex("""([0-9]{1,2})နာရီ""").find(SpokenTime.compact(text))?.groupValues?.get(1) else null
        }
        newTurn=true
    }
    fun currentText() = text.takeUnless { newTurn || overflow }
    fun firstToolPhrase(): String? =
        text.trim().takeIf { !newTurn && !overflow && !toolQueued && it.length in 2..60 }
    fun hasMusicPlan() = !newTurn && !overflow && !toolQueued && TimedMusic.parse(effectiveInput()) != null
    fun takeAutomationInput(): String? {
        if (newTurn || overflow || toolQueued || text.isBlank()) return null
        toolQueued = true
        automationQueued = true
        return effectiveInput()
    }
    fun admitNormalTool(): Boolean {
        if (newTurn) return true
        if (automationQueued) return false
        toolQueued = true
        return true
    }
    fun recipe():Triple<String,String?,String?>? {
        if (overflow || newTurn) return null
        SleepWakePhrases.match(effectiveInput())?.let { return it }
        val answer = SpokenTime.compact(text)
        val alarm = com.example.voicebrainlive.OfflineCommandMatcher.matchDirectAction(text)
            ?.takeIf { it.first=="set_alarm" }
        if (alarm != null && (answer.contains("နှိုး") || answer.contains("နိုးစက်") || answer.contains("အလားမ်") || recent(alarmQuestionAt))) return alarm
        if (recent(alarmQuestionAt) && Regex("(?:မနက်|နံနက်|နေ့လယ်|ညနေ|ည)[0-9]{1,2}").matches(answer))
            return com.example.voicebrainlive.OfflineCommandMatcher.matchDirectAction(answer+"နာရီနှိုးစက်ထား")
        if (recent(alarmQuestionAt) && ambiguousHour != null && answer in setOf("မနက်","နံနက်","နေ့လယ်","ညနေ","ည"))
            return com.example.voicebrainlive.OfflineCommandMatcher.matchDirectAction(answer+ambiguousHour+"နာရီနှိုးစက်ထား")
        return null
    }
}
