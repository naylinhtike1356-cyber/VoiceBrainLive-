package com.example.voicebrainlive.routines

import android.app.Application
import android.content.Intent
import com.example.voicebrainlive.MainActivity
import com.example.voicebrainlive.usecases.AutomationCommandRunner
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class TimedMusicTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun burmeseClockAndDuration() {
        val p = TimedMusic.parse("ည ၉ နာရီမှာ သီချင်းဖွင့်ပြီး ၁၅ မိနစ်ကြာရင် ပိတ်ပေးပါ")!!
        assertTrue(p.once)
        assertEquals(21,p.time!!.hour)
        assertEquals(15,p.minutes)
        assertEquals(15,TimedMusic.parse("ညကိုးနာရီမှာ သိချင်းဖွင့်ပီး ဆယ့်ငါးမိနစ်ကြာရင် ပိတ်ပေးပါနော်")!!.minutes)
        assertEquals(30,TimedMusic.parse("ည ၁၁ နာရီခွဲမှာ သီချင်းဖွင့်ပြီး ည ၁၂ နာရီမှာပိတ်ပေးပါ")!!.minutes)
        assertEquals(60,TimedMusic.parse("သီချင်း တစ်နာရီ ဖွင့်ပေးပါ")!!.minutes)
    }

    @Test fun noGuessingIncompleteCommands() {
        for (s in listOf("သီချင်းဖွင့်ပြီး ၅ မိနစ်ကြာရင် မပိတ်နဲ့","သီချင်းပြန်ပိတ်ပေး",
            "play music for 0 minutes", "တစ်နေ့နေ့ သီချင်း ၁၅ မိနစ် ဖွင့်ပေး", "play music for 181 minutes",
            "tomorrow play music for 15 minutes", "play music for 5 minutes and call bob",
            "မနက် ၈ နာရီ သီချင်းဖွင့်ပြီး ညနေ ၆ နာရီမှာပိတ်")) assertNull(s,TimedMusic.parse(s))
    }

    @Test fun repeatRequiresExplicitDayAndTimerDoesNotOverrun() {
        val p = TimedMusic.parse("weekdays at 7:30 am play music for 25 minutes")!!
        assertEquals(RoutineTime.WEEKDAYS, p.time!!.days)
        assertFalse(p.once)
        assertEquals(25, p.minutes)
        assertEquals(50_000L, TimedPlayerService.remaining(1000,11000,1))
        assertEquals(60_000L, TimedPlayerService.remaining(0,11000,1))
        assertTrue(TimedPlayerService.remaining(1000,61001,1)<0)
    }

    @Test fun phoneInputRemembersDurationAndUsesSinglePlayer() = runBlocking<Unit> {
        val runner = AutomationCommandRunner(app)
        val custom = TimedMusic.item(app, TimedMusic.Plan(null, 19)).copy(audioUri = "content://test/one", musicQuery = "Evening")
        TimedMusic.remember(app, custom)
        assertNotNull(runner.runVoiceRoutine("play my usual music"))
        val service = shadowOf(app).nextStartedService
        assertEquals(TimedPlayerService::class.java.name, service.component!!.className)
        assertEquals(19,service.getIntExtra("minutes", 0))
        assertEquals(custom.audioUri,service.getStringExtra("uri"))
        assertEquals(0,RoutineStorage.getAll(app).size)
        val voice = SleepWakeTranscript()
        voice.input("at 10 pm play music for 20 minutes")
        assertTrue(voice.hasMusicPlan())
        assertNotNull(voice.takeAutomationInput())
        assertFalse(voice.admitNormalTool())
    }

    @Test fun oneShotIsDurableAndDoesNotRepeatOrRestart() {
        val plan = TimedMusic.parse("at 8:30 pm play music for 15 minutes")!!
        val item = TimedMusic.item(app,plan).copy(triggerPhrase = "night garden",audioUri = "content://test/one")
        assertFalse(TimedMusic.save(app,item).startsWith("FAILED"))
        TimedMusic.save(app,item)
        val stored = RoutineStorage.getAll(app).single()
        assertEquals(stored,RoutineStorage.findVoiceRoutine(app,"night garden"))
        assertEquals(item.onceAt,RoutineScheduler.currentSchedule(app,stored.id)!!.at)
        assertEquals(item.audioUri, stored.audioUri)
        val trigger = Intent(RoutineReceiver.ACTION_ROUTINE)
            .putExtra(MainActivity.EXTRA_AUTOMATION_ID, stored.id)
            .putExtra(RoutineReceiver.EXTRA_OCCURRENCE, stored.onceAt)
        RoutineReceiver().onReceive(app,trigger)
        RoutineReceiver().onReceive(app,trigger)
        assertEquals(TimedPlayerService::class.java.name,shadowOf(app).nextStartedService.component!!.className)
        assertNull(shadowOf(app).nextStartedService)
        assertFalse(RoutineStorage.getById(app, stored.id)!!.enabled)
        RoutineScheduler.rescheduleAll(app)
        assertEquals(RoutineScheduler.Timing.UNSCHEDULED,RoutineScheduler.currentSchedule(app,stored.id)?.timing)
    }
}
