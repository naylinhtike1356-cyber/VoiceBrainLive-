package com.example.voicebrainlive.commands

import java.text.Normalizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Direct USER input -> existing common guard. Recognizing a request is never permission to call. */
object ReviewedCallInput {
    private val forbidden=Regex("[?？\"“”'‘’;\n\r]|မခေါ်|မဆက်|လား|မနက်ဖြန်|နောက်မှ|ပြီးတော့|ပြီးရင်|နှင့်|နဲ့|\\b(?:not|don't|tomorrow|later|and|or|then|if|when)\\b",RegexOption.IGNORE_CASE)
    private val burmese=Regex("(.+?)(?:\\s*(?:ဆီကို|ဆီ|ကို))?\\s*ဖုန်း\\s*(?:လေး)?(?:ခေါ်|ဆက်)(?:ပေး(?:လိုက်)?(?:ပါ)?(?:ဦး|နော်)?|လိုက်(?:ပါ)?|ပါ)?")
    private val english=Regex("(?:(?:please\\s+)?(?:call|phone|dial))\\s+(.+)",RegexOption.IGNORE_CASE)
    private val explicitIndex=Regex("""(?:number|no\.?|နံပါတ်|အမှတ်)\s*[1-9၁-၉][0-9၀-၉]{0,2}""",RegexOption.IGNORE_CASE)
    private val prefix=Regex("""^(?:(?:ဖုန်း\s*)?နံပါတ်\s*|(?:အမြန်\s*(?:ကွန်တက်|ကွန်တန့်|အဆက်အသွယ်)|quick\s+contacts?)\s*)""",RegexOption.IGNORE_CASE)

    internal fun recipient(raw:String):String {
        val trimmed = raw.trim()
        if (explicitIndex.matches(trimmed)) return trimmed
        val rest = prefix.replaceFirst(trimmed,"").trim()
        if (trimmed.startsWith("နံပါတ်") || trimmed.startsWith("ဖုန်း")) {
            return if (ActionTargetResolver.phone(rest)!=null) rest else trimmed
        }
        return rest
    }

    fun target(text:String):String? {
        if(text.length !in 1..180||forbidden.containsMatchIn(text))return null
        val s=Normalizer.normalize(text,Normalizer.Form.NFC).trim().trimEnd('။','.','!').trim()
        val parsed=(burmese.matchEntire(s)?.groupValues?.get(1)?:english.matchEntire(s)?.groupValues?.get(1))?.trim()?:return null
        val raw=recipient(parsed)
        if(raw.isBlank()||raw.length>80||raw.any{it in "{}[]=<>:/\\"})return null
        if(explicitIndex.matches(raw)) return raw
        if(raw.any{it.isDigit()||it in '၀'..'၉'})return raw.takeIf{ActionTargetResolver.phone(it)!=null}
        return raw.takeIf{it.all{c->c.isLetter()||c.isWhitespace()||c in "-._"||c.code in 0x1000..0x109f}&&it.none{c->c in "။၊"}}
    }
    suspend fun execute(text:String,current:()->Boolean={true},dispatch:suspend(String,String?,String?)->String):String? {
        val target=target(text)?:return null
        currentCoroutineContext().ensureActive()
        if(!current())return "BLOCKED:STALE_CALL_INPUT"
        // Direct voice call request executed cleanly
        return try{dispatch("make_call",target,null)}
        catch(c:kotlinx.coroutines.CancellationException){throw c}
        catch(_:Exception){"FAILED:CALL_REQUEST_UNAVAILABLE"}
    }
}
