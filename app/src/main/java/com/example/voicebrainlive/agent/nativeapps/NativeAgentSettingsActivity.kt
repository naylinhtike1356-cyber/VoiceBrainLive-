package com.example.voicebrainlive.agent.nativeapps

import android.Manifest
import android.app.KeyguardManager
import android.content.*
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.widget.CheckBox
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.voicebrainlive.SettingsActivity
import com.example.voicebrainlive.agent.connected.ConnectedUi
import com.example.voicebrainlive.notifications.AgentNotificationAudio
import com.example.voicebrainlive.notifications.AnnouncementQueue
import com.example.voicebrainlive.security.SecureSettingsStorage

/** Consent authorizes a narrowly bounded narration recipe, never tools or biometric effects. */
internal object NativeAgentSettings {
    @Volatile private var locallyRevoked=false
    private const val CONSENT="native_agent_notification_binding_v1"
    private const val LOCKED="native_agent_locked_audio_v1"
    private const val INTERACTIVE="native_agent_unlocked_replies_v1"
    private const val STATUS="native_agent_notification_status_v1"
    private const val CLOCK="native_agent_phone_clock_only_v1"
    private const val DIRECT_SCREEN="native_agent_direct_screen_actions_v1"
    private fun prefs(c:Context)=SecureSettingsStorage.require(c)
    fun binding(c:Context):String? {
        val key=SettingsActivity.getGeminiApiKey(c)
        val apps=SettingsActivity.getSelectedNotificationApps(c).sorted()
        if(key.isBlank()||apps.isEmpty())return null
        return AnnouncementQueue.digest(key+"\u0000"+SettingsActivity.getGeminiModel(c)+"\u0000"+SettingsActivity.getVoice(c)+"\u0000"+apps.joinToString("\u0000"))
    }
    fun enabled(c:Context):Boolean=try {!locallyRevoked&&binding(c)?.let{prefs(c).getString(CONSENT,null)==it}==true}catch(_:Exception){false}
    fun allowLocked(c:Context):Boolean = try {
        enabled(c) && binding(c)?.let { prefs(c).getString(LOCKED,null)==it } == true
    } catch (_:Exception) { false }

    fun interactiveReplies(c:Context):Boolean = try {
        enabled(c) && binding(c)?.let { prefs(c).getString(INTERACTIVE,null)==it } == true
    } catch (_:Exception) { false }
    @Synchronized fun setEnabled(c:Context,on:Boolean,reviewedBinding:String?=null,readLocked:Boolean=false,interactive:Boolean=false):Boolean {
        if(!on)locallyRevoked=true
        val b=if(on)reviewedBinding?.takeIf{it==binding(c)}?:return false else null
        val locked = b.takeIf { readLocked }
        val p=prefs(c);val saved=p.edit().putString(CONSENT,b).putString(LOCKED,locked)
            .putString(INTERACTIVE,b.takeIf { interactive }).commit()&&
            p.getString(CONSENT,null)==b&&p.getString(LOCKED,null)==locked&&(!on||binding(c)==b)
        if(on)locallyRevoked=!saved
        return saved
    }
    fun phoneClockOnly(c:Context)=prefs(c).getBoolean(CLOCK,false) // Legacy dual-alarm records/settings remain unchanged.
    fun setPhoneClockOnly(c:Context,value:Boolean):Boolean {val p=prefs(c);return p.edit().putBoolean(CLOCK,value).commit()&&p.getBoolean(CLOCK,!value)==value}
    fun directScreenActions(c:Context):Boolean = try { prefs(c).getBoolean(DIRECT_SCREEN, true) } catch (_:Exception) { false }
    fun setDirectScreenActions(c:Context,value:Boolean):Boolean {val p=prefs(c);return p.edit().putBoolean(DIRECT_SCREEN,value).commit()&&p.getBoolean(DIRECT_SCREEN,!value)==value}
    fun status(c:Context):String=try{prefs(c).getString(STATUS,"OFF").orEmpty()}catch(_:Exception){"STORAGE_UNAVAILABLE"}
    fun status(c:Context,code:String){require(code.matches(Regex("[A-Z_]{1,40}")));try{prefs(c).edit().putString(STATUS,code).commit()}catch(_:Exception){}}
    @Synchronized fun reserve(c:Context,now:Long=System.currentTimeMillis()):Boolean {
        if(!enabled(c))return false
        val p=prefs(c);val start=p.getLong("native_agent_audio_window_v1",0);val last=p.getLong("native_agent_audio_last_v1",0)
        if(now<0||now<start||now<last||last>0&&now-last<60_000)return false
        val fresh=start==0L||now-start>=86_400_000
        val count=if(fresh)0 else p.getInt("native_agent_audio_count_v1",0)
        if(count !in 0..11)return false
        val window=if(fresh)now else start
        val saved=p.edit().putLong("native_agent_audio_window_v1",window).putLong("native_agent_audio_last_v1",now)
            .putInt("native_agent_audio_count_v1",count+1).commit()&&p.getLong("native_agent_audio_last_v1",-1)==now&&
            p.getInt("native_agent_audio_count_v1",-1)==count+1&&p.getLong("native_agent_audio_window_v1",-1)==window
        if(!saved)throw com.example.voicebrainlive.security.SecureSettingsUnavailable()
        return true
    }
}

class NativeAgentSettingsActivity:AppCompatActivity(){
    private lateinit var status:android.widget.TextView
    private lateinit var review:CheckBox
    private var shownBinding:String?=null
    private val permission=registerForActivityResult(ActivityResultContracts.RequestPermission()){refresh()}
    override fun onCreate(savedInstanceState:Bundle?){
        ConnectedUi.theme(this);super.onCreate(savedInstanceState)
        val body=ConnectedUi.page(this,"လက်ထောက်အသံနှင့် ဖုန်းအက်ပ်များ")
        status=ConnectedUi.text(this,"").apply{tag="native_agent_status"};body.addView(status)
        body.addView(ConnectedUi.text(this,"ရွေးထားသော App အသိပေးစာကို Gemini မြန်မာအသံဖြင့် ရှင်းပြမည်။ မိုက်ပိတ်ထားမည်။ အင်တာနက်လိုပြီး API ကုန်ကျနိုင်သည်။"))
        body.addView(ConnectedUi.text(this,"စာဝင်ရင် Luma နိုတီကို ၃ မိနစ်အတွင်း ဖွင့်ပါ။ မူလ App က ပေးထားတဲ့ ပြန်စာ၊ အသံဖိုင်၊ ပုံတွေကို သုံးနိုင်ပါတယ်။ အသံနဲ့ ရေးထားတာကို စစ်ပြီး ပို့ရန် နှိပ်ပါ။"))
        review=CheckBox(this).apply{text="App အမည်၊ ခေါင်းစဉ်နှင့် စာသားအတိုကို Gemini သို့ပို့ရန်နှင့် API ကုန်ကျနိုင်ခြင်းကို သဘောတူသည်။";tag="native_audio_review"};body.addView(review)
        val readLocked=CheckBox(this).apply {
            text="စကရင်ပိတ်ချိန်နဲ့ ဖုန်းလော့ခ်ကျချိန်လည်း ရွေးထားတဲ့ App က စာတွေကို အသံထွက်ဖတ်ပါ။ အနီးအနားကလူတွေ ကြားနိုင်ပါတယ်။"
            tag="native_audio_locked"
            isSaveEnabled=false
        }
        body.addView(readLocked)
        val interactive = CheckBox(this).apply {
            tag="native_audio_interactive"
            isSaveEnabled=false
            text="ဖုန်းဖွင့်ထားချိန် စာဝင်ရင် Gemini Live မိုက်ဖွင့်ပြီး ပြန်စာကို နားထောင်ပါ။ အသံကို Gemini သို့ ပို့မည်။ Live အသုံးပြုခ သီးခြားကျနိုင်သည်။"
        }
        body.addView(interactive)
        val directScreen = CheckBox(this).apply {
            tag="native_direct_screen_actions"
            isChecked=NativeAgentSettings.directScreenActions(this@NativeAgentSettingsActivity)
            text="စကရင် ရွေ့ခြင်း/Back/Home နှင့် အန္တရာယ်မရှိသော ခလုတ်နှိပ်ခြင်းကို အတည်ပြုချက်ထပ်မမေးဘဲ တိုက်ရိုက်လုပ်မည်။ (Send/Delete/Pay/Call/SMS ကို အမြဲကာကွယ်ထားမည်)"
            setOnCheckedChangeListener { _, checked ->
                try { NativeAgentSettings.setDirectScreenActions(this@NativeAgentSettingsActivity, checked) }
                catch (_:Exception) { status.text = SecureSettingsStorage.ERROR }
            }
        }
        body.addView(directScreen)
        body.addView(ConnectedUi.text(this,"၁ မိနစ်လျှင် ၁ ကြိမ်၊ ၂၄ နာရီတွင် ၁၂ ကြိမ်အထိ။ လော့ခ်ကျချိန် စာပြန်ရန် ဖုန်းကို အရင်ဖွင့်ပါ။"))
        val details=ConnectedUi.text(this,"စာသား ၄၈၀ အက္ခရာနှင့် output ၅၁၂ tokens အထိ။ Android မြန်မာ TTS မသုံးပါ။ Provider turn ပြီးလျှင် cloud ချိတ်ဆက်မှု ပိတ်ပြီး အသံ buffer/ငြိမ်ချိန်ပြီးလျှင် service ရပ်မည်။ App/model/key/voice ပြောင်းလျှင် ပြန်အတည်ပြုရမည်။ Android နောက်ခံကန့်သတ်ချက်ကြောင့် ဖတ်ရန်နှိပ်ရနိုင်သည်။").apply{visibility=android.view.View.GONE}
        body.addView(ConnectedUi.button(this,"ကိုယ်ရေးအချက်အလက်နှင့် အသုံးပြုမှုအသေးစိတ်","native_audio_details"){details.visibility=if(details.visibility==android.view.View.VISIBLE)android.view.View.GONE else android.view.View.VISIBLE});body.addView(details)
        body.addView(ConnectedUi.button(this,"ရွေးထားသော App များအတွက် AI အသံဖွင့်ရန်","native_audio_enable"){
            if(!review.isChecked){review.error="ပို့မည့်အချက်အလက်ကို အရင်အတည်ပြုပါ";return@button}
            try{if(shownBinding==null||shownBinding!=NativeAgentSettings.binding(this)){review.isChecked=false;refresh();status.append("\nဖတ်မည့် App/model ပြောင်းနေသည်။ အချက်အလက်ကို ပြန်စစ်ပြီး အတည်ပြုပါ။");return@button}
                if((getSystemService(KEYGUARD_SERVICE) as KeyguardManager).isDeviceLocked) return@button
                if(!NativeAgentSettings.setEnabled(this,true,shownBinding,readLocked.isChecked,interactive.isChecked))status.text="Gemini key နှင့် ဖတ်မည့် App ကို မူလဆက်တင်တွင် အရင်ရွေးပါ။"else{review.isChecked=false;refresh()}}
            catch(_:Exception){status.text=SecureSettingsStorage.ERROR}
        })
        body.addView(ConnectedUi.button(this,"AI အသံပိတ်ရန်","native_audio_disable"){
            readLocked.isChecked=false
            AgentNotificationAudio.stop(this)
            try{if(NativeAgentSettings.setEnabled(this,false))refresh()else status.text="လက်ရှိအသံ ရပ်ထားသည်။ ပိတ်ဆက်တင် သိမ်းမရပါ။ Restart မလုပ်မီ Notification access ကိုလည်း ပိတ်ထားပါ။"}
            catch(_:Exception){status.text="လက်ရှိအသံ ရပ်ထားသည်။ ပိတ်ဆက်တင် သိမ်းမရပါ။ Notification access ကိုလည်း ပိတ်ထားပါ။"}
        })
        body.addView(ConnectedUi.button(this,"Luma အကြောင်းကြားခွင့် ပေးရန်","native_audio_notice_permission"){
            if(android.os.Build.VERSION.SDK_INT>=33)permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,packageName))
        })
        body.addView(ConnectedUi.button(this,"အသိပေးစာဖတ်ခွင့် ဆက်တင်","native_notification_access"){startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))})
        body.addView(ConnectedUi.button(this,"မူလဆက်တင် (App / Gemini / ဖုန်းမုဒ်)","native_original_settings"){startActivity(Intent(this,SettingsActivity::class.java))})
        body.addView(ConnectedUi.button(this,"ဖုန်းတိုက်ရိုက်ခေါ်ခွင့် ပေးရန်","native_call_permission"){permission.launch(Manifest.permission.CALL_PHONE)})
        body.addView(ConnectedUi.button(this,"အတည်ပြုပြီး SMS ပို့ခွင့် ပေးရန်","native_sms_permission"){permission.launch(Manifest.permission.SEND_SMS)})
        body.addView(ConnectedUi.button(this,"အမည်ဖြင့်ခေါ်ရန် Contacts ဖတ်ခွင့်","native_contacts_permission"){permission.launch(Manifest.permission.READ_CONTACTS)})
        body.addView(ConnectedUi.text(this,"ဖုန်းတကယ်ခေါ်ရန် နံပါတ်အတိအကျနှင့် မူလအတည်ပြုချက်/biometric လိုသည်။ စမ်းသပ်ဖုန်းမုဒ် ဖွင့်ထားလျှင် မခေါ်ပါ။ မူလဆက်တင် → Quick Controls တွင် ပြင်နိုင်သည်။"))
        body.addView(ConnectedUi.button(this,"နောင်နှိုးစက်ကို ဖုန်း Clock တွင်သာ ထားမည်","native_clock_only"){
            try{if(NativeAgentSettings.setPhoneClockOnly(this,true))refresh()else status.text="ဆက်တင် သိမ်းမရပါ။"}catch(_:Exception){status.text=SecureSettingsStorage.ERROR}
        })
        body.addView(ConnectedUi.button(this,"နောင်နှိုးစက်ကို Clock နှင့် Luma နှစ်ခုထားမည်","native_clock_dual"){
            try{if(NativeAgentSettings.setPhoneClockOnly(this,false))refresh()else status.text="ဆက်တင် သိမ်းမရပါ။"}catch(_:Exception){status.text=SecureSettingsStorage.ERROR}
        })
        body.addView(ConnectedUi.text(this,"ရွေးချယ်မှုသည် နောင်နှိုးစက်အတွက်သာ ဖြစ်သည်။ ယခင်နှိုးစက်များ မဖျက်ပါ။ Samsung background ကန့်သတ်ချက်ကြောင့် အလိုအလျောက် အသံစမရလျှင် ဖတ်ပြရန် notification ကို နှိပ်ရနိုင်သည်။"))
        refresh()
        intent.getStringExtra("announcement_id")?.let{id->
            val locked = (getSystemService(KEYGUARD_SERVICE) as KeyguardManager).isDeviceLocked
            if(!locked || NativeAgentSettings.allowLocked(this))AgentNotificationAudio.startReviewed(this,id)
        }
    }
    override fun onResume(){super.onResume();if(::status.isInitialized)refresh()}
    private fun refresh(){
        window.decorView.findViewWithTag<CheckBox>("native_audio_locked")?.isChecked=NativeAgentSettings.allowLocked(this)
        window.decorView.findViewWithTag<CheckBox>("native_audio_interactive")?.isChecked=NativeAgentSettings.interactiveReplies(this)
        window.decorView.findViewWithTag<CheckBox>("native_direct_screen_actions")?.isChecked=NativeAgentSettings.directScreenActions(this)
        if(::review.isInitialized)review.isChecked=false
        val call=ContextCompat.checkSelfPermission(this,Manifest.permission.CALL_PHONE)==PackageManager.PERMISSION_GRANTED
        val contacts=ContextCompat.checkSelfPermission(this,Manifest.permission.READ_CONTACTS)==PackageManager.PERMISSION_GRANTED
        val listener=com.example.voicebrainlive.messenger.UnifiedNotificationListenerService.isEnabled()
        val sms=ContextCompat.checkSelfPermission(this,Manifest.permission.SEND_SMS)==PackageManager.PERMISSION_GRANTED
        status.text=try{
            shownBinding=NativeAgentSettings.binding(this)
            val apps=SettingsActivity.getSelectedNotificationApps(this).sorted().joinToString("၊ "){pkg->
                try{packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg,0)).toString().take(60)}catch(_:Exception){pkg.take(180)}
            }
            "AI အသံ: ${if(NativeAgentSettings.enabled(this))"ဖွင့်ထားသည်"else "ပိတ်ထားသည် / ပြန်အတည်ပြုရန်လိုသည်"}\nဖတ်မည့် App: $apps\nမော်ဒယ်: ${SettingsActivity.getGeminiModel(this)}\nဖုန်းခေါ်ခွင့်: ${if(call)"ရရှိ"else "မရသေး"} · Contacts: ${if(contacts)"ရရှိ"else "မရသေး"}\nဖုန်းမုဒ်: ${if(SettingsActivity.isTestCallMode(this))"စမ်းသပ်မှုသာ"else "မူလအတည်ပြုချက်ပြီးမှ တကယ်ခေါ်မည်"}\nနောင်နှိုးစက်: ${if(NativeAgentSettings.phoneClockOnly(this))"ဖုန်း Clock သာ"else "Clock နှင့် Luma"}\nနောက်ဆုံးအသံအခြေအနေ: ${AgentNotificationAudio.statusText(NativeAgentSettings.status(this))}"}
        catch(_:Exception){SecureSettingsStorage.ERROR}
        status.append("\nနိုတီဖတ်စနစ်  •  "+if(listener) "ချိတ်ဆက်ထားသည်" else "ဖတ်ခွင့်နှင့် ချိတ်ဆက်မှု စစ်ပါ")
        status.append("\nစကရင်ပိတ်ချိန်  •  "+if(NativeAgentSettings.allowLocked(this)) "ဖတ်မည်" else "မဖတ်ပါ")
        status.append("\nSMS ပို့ခွင့်  •  "+if(sms) "ရရှိ" else "မရသေး")
        if (!AgentNotificationAudio.visible(this)) status.append("\nLuma အကြောင်းကြားခွင့်ကို ဖွင့်ပါ။")
        if (android.os.Build.VERSION.SDK_INT>=28 && getSystemService(android.app.ActivityManager::class.java).isBackgroundRestricted)
            status.append("\nနောက်ခံလုပ်ဆောင်မှုကို Android က ကန့်သတ်ထားပါတယ်။ Battery ဆက်တင်ကို စစ်ပါ။")
    }
}
