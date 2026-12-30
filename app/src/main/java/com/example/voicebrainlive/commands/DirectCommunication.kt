package com.example.voicebrainlive.commands

import android.content.Context
import android.os.SystemClock
import com.example.voicebrainlive.SettingsActivity
import com.example.voicebrainlive.notifications.AgentNotificationAudio
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Only an exact local user instruction or a contact button may enter this path.
 * Model fields, notification text and automation steps never supply an authorization flag.
 */
internal object DirectCommunication {
    private const val KEY="explicit_unlocked_phone_sms"
    fun enabled(c:Context)=runCatching { SettingsActivity.getSecurePrefs(c).getBoolean(KEY,false) }.getOrDefault(false)
    fun configure(c:Context,enable:Boolean,test:Boolean):Boolean {
        if (AgentNotificationAudio.screenPrivate(c)) return false
        return runCatching {
            SettingsActivity.getSecurePrefs(c).edit().putBoolean(KEY,enable)
                .putBoolean(SettingsActivity.KEY_TEST_CALL_MODE,test).commit()
        }.getOrDefault(false)
    }

    fun parse(text:String):Triple<String,String,String?>? {
        ReviewedMessageInput.parse(text)?.let { return it }
        return ReviewedCallInput.target(text)?.let { Triple("make_call",it,null) }
    }

    // Dedupe a repeated recognition result without persisting any content.
    private var recent:ActionSnapshot?=null
    private var until=0L
    @Synchronized private fun claim(s:ActionSnapshot):Boolean {
        val now=SystemClock.elapsedRealtime()
        if (now<until && recent==s) return false
        recent=s
        until=now+6000
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            synchronized(this) { if (SystemClock.elapsedRealtime()>=until) recent=null }
        },6100L)
        return true
    }

    suspend fun dispatch(c:Context,cmd:String,target:String?,value:String?,current:()->Boolean,
                         fallback:suspend ()->String):String=withContext(Dispatchers.IO) {
        if (!current()) return@withContext "BLOCKED: Session closed."
        if (!enabled(c)) return@withContext fallback()
        if (cmd !in setOf("make_call","send_sms","send_messenger","send_whatsapp")) return@withContext fallback()
        if (AgentNotificationAudio.screenPrivate(c)) return@withContext "BLOCKED: ဖုန်းကို လော့ခ်ဖွင့်ပြီး ပြန်ခိုင်းပါ။"
        try {
            val operation=ActionTargetResolver.prepare(c.applicationContext,cmd,target,value,allowAlias=false)
                ?:return@withContext "BLOCKED: လက်ခံသူအမည် သို့မဟုတ် နံပါတ်ကို တိတိကျကျ ပြောပေးပါ။"
            // Learned aliases are suggestions. Direct operations require a concrete number or exact contact.
            if (!operation.isCurrent() || !enabled(c) || !current() || AgentNotificationAudio.screenPrivate(c))
                return@withContext "BLOCKED: ဖုန်းခွင့်ပြုချက်၊ လက်ခံသူနဲ့ လော့ခ်အခြေအနေကို စစ်ပါ။"
            ensureActive()
            if (!claim(operation.snapshot)) return@withContext "BLOCKED: ထပ်နေတဲ့ အမိန့်ကို ရပ်ထားပါတယ်။"
            operation.perform()
        } catch (e:CancellationException) { throw e }
        catch (_:Exception) { "FAILED: လုပ်ဆောင်မှုကို စစ်ပါ။ အလိုအလျောက် ထပ်မလုပ်ပါ။" }
    }
}
