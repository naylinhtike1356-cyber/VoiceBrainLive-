package com.example.voicebrainlive

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.telephony.SmsManager
import com.example.voicebrainlive.commands.*
import com.example.voicebrainlive.routines.*
import com.example.voicebrainlive.security.ShadowSecureSettingsStorage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** JVM shadows only. No device calls, SMS, microphone or provider access. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class)
class DirectAndSleepingTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private val power get()=shadowOf(app.getSystemService(PowerManager::class.java))
    private lateinit var executor:PhoneCommandExecutor
    @Before fun setup(){
        ShadowSecureSettingsStorage.reset()
        SettingsActivity.getSecurePrefs(app).edit().clear().commit()
        power.setIsInteractive(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(false)
        shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE,Manifest.permission.SEND_SMS)
        executor=PhoneCommandExecutor(app)
    }
    @After fun finish(){
        executor.invalidateApprovals()
        ShadowSecureSettingsStorage.reset()
    }
    @Test fun optInAndTypedSmsUseOneExactQuickContact()=runBlocking<Unit>{
        assertFalse(DirectCommunication.enabled(app))
        assertTrue(DirectCommunication.configure(app,true,true))
        app.getSharedPreferences("quick_contacts",Context.MODE_PRIVATE).edit()
            .putString("မေမေ","0991234567").commit()
        val phrase="မေမေကို ရောက်ပြီ လို့ စာပို့ပေးပါ"
        val result=ReviewedMessageInput.execute(phrase,dispatch=executor::executeExplicit)!!
        assertTrue(result,result.startsWith("SMS request submitted"))
        val sms=shadowOf(SmsManager.getDefault()).lastSentTextMessageParams
        assertEquals("0991234567",sms.destinationAddress)
        assertEquals("ရောက်ပြီ",sms.text)
        assertTrue(ReviewedMessageInput.execute(phrase,dispatch=executor::executeExplicit)!!.startsWith("BLOCKED"))
        assertTrue(AutomationApprovalQueue.list(app).isEmpty())
    }
    @Test fun clearCallRunsOnceWithoutPendingNotice()=runBlocking<Unit>{
        assertTrue(DirectCommunication.configure(app,true,false))
        while(shadowOf(app).nextStartedActivity!=null){}
        val result=ReviewedCallInput.execute("၀၉၉၁၂၃၄၅၆၇ ကို ဖုန်းခေါ်ပေးပါ",dispatch=executor::executeExplicit)!!
        assertTrue(result,result.startsWith("Call requested"))
        val call=shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_CALL,call.action)
        assertEquals("tel:0991234567",call.dataString)
        assertTrue(AutomationApprovalQueue.list(app).isEmpty())
    }
    @Test fun lockedCancelledAndTestModeCannotPlaceCalls()=runBlocking<Unit>{
        assertTrue(DirectCommunication.configure(app,true,true))
        assertTrue(executor.executeExplicit("make_call","0990000001",null).startsWith("SIMULATED_CALL"))
        power.setIsInteractive(false)
        assertFalse(DirectCommunication.configure(app,true,false))
        assertTrue(executor.executeExplicit("make_call","0990000002",null).startsWith("BLOCKED"))
        power.setIsInteractive(true)
        executor.invalidateApprovals()
        assertTrue(executor.executeExplicit("make_call","0990000003",null).startsWith("BLOCKED"))
        assertTrue(AutomationApprovalQueue.list(app).isEmpty())
    }
    @Test fun rawToolArgumentsCannotUseDirectPath()=runBlocking<Unit>{
        assertTrue(DirectCommunication.configure(app,true,false))
        val result=executor.executeAsync("make_call","0990000004")
        assertTrue(result,result.startsWith("NEEDS_APPROVAL") || result.startsWith("BLOCKED"))
        assertNull(DirectCommunication.parse("မေမေကို ဖုန်းမခေါ်နဲ့"))
        assertNull(DirectCommunication.parse("မေမေကို နေကောင်းလားလို့ စာမပို့ပါနဲ့"))
    }
    @Test fun startOnlyUsesLocalDurationAndRejectsVagueRequests(){
        val plan=TimedMusic.parse("ည ၉ နာရီမှာ သီးချင်းဖွင့်ပေးပါ",37)!!
        assertEquals(21,plan.time!!.hour)
        assertEquals(37,plan.minutes)
        assertEquals(23,TimedMusic.parse("at 9 pm play music",23)!!.minutes)
        assertNull(TimedMusic.parse("သီချင်းဖွင့်"))
        assertNull(TimedMusic.parse("ည ၉ နာရီမှာ သီချင်းမဖွင့်ပါနဲ့"))
    }
    @Test fun displayOffAlarmTransfersToLocalServiceOnlyOnce(){
        val plan=TimedMusic.parse("at 8:30 pm play music for 12 minutes")!!
        val item=TimedMusic.item(app,plan)
        TimedMusic.save(app,item)
        val saved=RoutineStorage.getAll(app).single()
        power.setIsInteractive(false)
        val trigger=Intent(RoutineReceiver.ACTION_ROUTINE)
            .putExtra(MainActivity.EXTRA_AUTOMATION_ID,saved.id)
            .putExtra(RoutineReceiver.EXTRA_OCCURRENCE,saved.onceAt)
        RoutineReceiver().onReceive(app,trigger)
        RoutineReceiver().onReceive(app,trigger)
        val service=shadowOf(app).nextStartedService
        assertEquals(TimedPlayerService::class.java.name,service.component!!.className)
        assertEquals(12,service.getIntExtra("minutes",0))
        val token=service.getLongExtra("startup",0L)
        assertTrue(token>0)
        PlaybackStartup.release(token)
        PlaybackStartup.release(token)
        assertNull(shadowOf(app).nextStartedService)
        assertFalse(app.getSystemService(PowerManager::class.java).isInteractive)
    }
    @Test fun genericLegacyMusicUsesLocalFileAndNamedRequestsStayIntact(){
        val saved=RoutineStorage.RoutineItem(42,"music",20,10,sleepTimerMinutes=27)
        val music=TimedMusic.localSchedule(app,saved)!!
        assertEquals(TimedMusic.TYPE,music.type)
        assertEquals(27,music.sleepTimerMinutes)
        assertNull(TimedMusic.localSchedule(app,saved.copy(musicQuery="chosen playlist")))
        assertNull(TimedMusic.localSchedule(app,saved.copy(type="work")))
    }
}
