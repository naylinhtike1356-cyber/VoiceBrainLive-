package com.example.voicebrainlive

import android.app.Application
import android.app.NotificationManager
import android.content.ContextWrapper
import android.content.Intent
import com.example.voicebrainlive.routines.RoutineReceiver
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RoutineBackgroundRestrictionTest {
    @Test fun deniedStartDoesNotCrashOrRetryAndOffersReview() {
        val app = RuntimeEnvironment.getApplication()
        listOf(IllegalStateException("blocked"), SecurityException("denied")).forEach { failure ->
            var attempts = 0
            val context = object : ContextWrapper(app) {
                override fun startForegroundService(service: Intent): android.content.ComponentName? {
                    attempts++
                    throw failure
                }
            }
            RoutineReceiver().onReceive(context, Intent(RoutineReceiver.ACTION_ROUTINE)
                .putExtra(MainActivity.EXTRA_AUTOMATION_ID, -1)
                .putExtra(MainActivity.EXTRA_AUTOMATION_MESSAGE, "private routine"))
            assertEquals(1, attempts)
            val notice = shadowOf(app.getSystemService(NotificationManager::class.java)).getNotification(94640)
            assertNotNull(notice)
            assertFalse(notice.extras.toString().contains("private routine"))
            assertNotNull(notice.contentIntent)
        }
    }

    @Test fun savedSilentRoutineExecutesViaFallbackWhenBackgroundFgsBlocked() {
        val app = RuntimeEnvironment.getApplication()
        val saved = com.example.voicebrainlive.routines.RoutineStorage.add(
            context = app,
            type = "command",
            hour = 9,
            minute = 0,
            message = "turn_on_flashlight",
            useLiveAgent = false
        )
        val context = object : ContextWrapper(app) {
            override fun startForegroundService(service: Intent): android.content.ComponentName? {
                throw IllegalStateException("background FGS blocked")
            }
        }
        RoutineReceiver().onReceive(
            context,
            Intent(RoutineReceiver.ACTION_ROUTINE)
                .putExtra(MainActivity.EXTRA_AUTOMATION_ID, saved.id)
                .putExtra(MainActivity.EXTRA_AUTOMATION_TYPE, saved.type)
                .putExtra(MainActivity.EXTRA_AUTOMATION_MESSAGE, saved.message)
                .putExtra(MainActivity.EXTRA_AUTOMATION_SPEAK, false)
        )
        // Wait briefly for goAsync coroutine to record outcome
        val deadline = System.currentTimeMillis() + 3_000L
        var lastResult: com.example.voicebrainlive.routines.AutomationExecutionLedger.Result? = null
        while (System.currentTimeMillis() < deadline) {
            lastResult = com.example.voicebrainlive.routines.AutomationExecutionLedger.lastResult(app, saved.id)
            if (lastResult != null) break
            Thread.sleep(50)
        }
        assertNotNull(lastResult)
        assertNotEquals(com.example.voicebrainlive.routines.AutomationExecutionLedger.Result.BLOCKED, lastResult)
    }
}
