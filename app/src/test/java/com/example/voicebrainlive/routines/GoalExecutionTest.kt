package com.example.voicebrainlive.routines

import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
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
class GoalExecutionTest {
    private val app = RuntimeEnvironment.getApplication()
    private fun task() = RoutineStorage.RoutineItem(0, GoalPlan.TYPE, 8, 0,
        message = "time then date", actionsSequence = "get_current_time;get_current_date",
        onceAt = System.currentTimeMillis()+60_000L, useLiveAgent = false, triggerPhrase = "morning check")

    @Test fun lockedAlarmRunsEntireReportWithoutVoiceOrTapAndRetiresOnce() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceLocked(true)
        val item = RoutineStorage.storeGoal(app,task(),null)!!
        RoutineScheduler.schedule(app,item)
        val alarm = Intent(RoutineReceiver.ACTION_ROUTINE)
            .putExtra(MainActivity.EXTRA_AUTOMATION_ID, item.id)
            .putExtra(RoutineReceiver.EXTRA_OCCURRENCE, item.onceAt)
        RoutineReceiver().onReceive(app,alarm)
        val end = System.currentTimeMillis()+4000
        while (RoutineStorage.report(app,item.id) == null && System.currentTimeMillis() < end) Thread.sleep(20)
        val report = RoutineStorage.report(app,item.id).orEmpty()
        assertTrue(report, report.contains("အချိန်") && report.contains("ရက်စွဲ"))
        assertEquals(AutomationExecutionLedger.Result.COMPLETED, AutomationExecutionLedger.lastResult(app,item.id))
        assertFalse(RoutineStorage.getById(app,item.id)!!.enabled)
        assertEquals(RoutineScheduler.Timing.UNSCHEDULED, RoutineScheduler.currentSchedule(app,item.id)?.timing)
        assertNull(shadowOf(app).nextStartedService)
        assertNull(shadowOf(app).nextStartedActivity)
        assertTrue(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
        RoutineReceiver().onReceive(app,alarm)
        assertEquals(report, RoutineStorage.report(app,item.id))
    }

    @Test fun approvedPhraseAndStorageGuards() = runBlocking<Unit> {
        val saved = RoutineStorage.storeGoal(app, task(), null)!!
        assertNull(RoutineStorage.storeGoal(app,task(),null))
        assertTrue(AutomationCommandRunner(app).runVoiceRoutine("Morning check")!!.contains("ရက်စွဲ"))
        assertNotNull(RoutineStorage.report(app,saved.id))
        RoutineStorage.delete(app,saved.id)
        assertNull(RoutineStorage.report(app,saved.id))
        assertNull(RoutineStorage.storeGoal(app,saved,saved))
    }

    @Test fun conditionSkipsAndFailedControlStopsRemainingSteps() = runBlocking<Unit> {
        shadowOf(app.getSystemService(BatteryManager::class.java)).setIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY, 60)
        val calls = mutableListOf<String>()
        suspend fun run(sequence: String) = GoalExecution.execute(app,sequence) { key, value ->
            calls.add("$key:$value")
            false
        }
        assertTrue(run("battery_below:60;set_volume:20").contains("60%"))
        assertTrue(calls.isEmpty())
        assertTrue(run("set_volume:20;send_sms").startsWith("BLOCKED:"))
        assertTrue(calls.isEmpty())
        assertTrue(run("battery_below:61;set_volume:20;end_focus_mode").startsWith("PARTIAL:"))
        assertEquals(listOf("set_volume:30"), calls)
    }
}
