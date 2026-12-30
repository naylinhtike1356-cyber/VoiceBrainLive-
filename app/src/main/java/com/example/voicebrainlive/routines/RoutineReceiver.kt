package com.example.voicebrainlive.routines

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import com.example.voicebrainlive.MainActivity
import com.example.voicebrainlive.usecases.AutomationCommandRunner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * When routine alarm fires: start RoutineSpeakerService to execute actions / speak message.
 */
class RoutineReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_ROUTINE && intent.action != ACTION_ROUTINE_PRE) return

        val id = intent.getIntExtra(MainActivity.EXTRA_AUTOMATION_ID, -1)
        val occurrence = intent.getLongExtra(EXTRA_OCCURRENCE, 0L)
        val isPre = intent.action == ACTION_ROUTINE_PRE
        val routine = if (id >= 0) RoutineStorage.getById(context, id)?.takeIf { it.enabled } ?: return else null
        if (occurrence > 0 && RoutineScheduler.currentSchedule(context, id)?.at != occurrence) return
        // Fetch current data by ID. An outdated pre-reminder cannot trigger the main task.
        if (isPre && routine != null && (routine.reminderMinutesBefore <= 0 || routine.reminderText.isBlank() ||
                occurrence in 1L..System.currentTimeMillis())) return
        val type = routine?.type ?: intent.getStringExtra(MainActivity.EXTRA_AUTOMATION_TYPE) ?: "reminder"
        val message = routine?.message ?: intent.getStringExtra(MainActivity.EXTRA_AUTOMATION_MESSAGE) ?: ""
        val musicQuery = routine?.musicQuery ?: intent.getStringExtra(MainActivity.EXTRA_AUTOMATION_MUSIC_QUERY) ?: ""
        val reminderText = routine?.reminderText ?: intent.getStringExtra(MainActivity.EXTRA_AUTOMATION_REMINDER_TEXT) ?: ""
        val routineName = routine?.name ?: intent.getStringExtra("extra_automation_name") ?: ""
        val ringerMode = routine?.ringerMode ?: intent.getStringExtra("extra_automation_ringer_mode") ?: ""
        val volumePercent = routine?.volumePercent ?: intent.getIntExtra("extra_automation_volume_percent", -1)
        val sleepTimerMinutes = routine?.sleepTimerMinutes ?: intent.getIntExtra("extra_automation_sleep_timer_minutes", 0)
        val actionsSequence = routine?.actionsSequence ?: intent.getStringExtra("extra_automation_actions_sequence") ?: ""
        
        if (occurrence > 0 && !AutomationExecutionLedger.tryClaim(context, id, type, isPre, occurrence)) return
        val music=if (routine!=null && !isPre) TimedMusic.localSchedule(context,routine) else null
        if (routine != null && music!=null) {
            // The start alarm is the foreground-service exemption. Do not chain through another service.
            val late = occurrence > 0 && System.currentTimeMillis() - occurrence >= music.sleepTimerMinutes * 60_000L
            if (late || !TimedMusic.start(context, music, occurrence)) {
                TimedMusic.preferences(context).edit().putString("last",
                    if (late) "ဖွင့်ချိန် လွန်သွားပါတယ်" else "နောက်ခံဖွင့်ခွင့် မရပါ။ Alarms & reminders ကို စစ်ပါ").apply()
                onStartBlocked(context, id, false)
            }
            if (routine.onceAt > 0) {
                if (routine.type==TimedMusic.TYPE && routine.message == TimedMusic.TEST) RoutineStorage.delete(context, id)
                else RoutineStorage.setEnabled(context, id, false)
                RoutineScheduler.cancel(context, id)
            } else RoutineScheduler.schedule(context, routine)
            return
        }
        if (routine != null && type == GoalPlan.TYPE && !isPre && occurrence > 0) {
            // Short, reviewed device operations never need voice, overlay or a foreground service.
            try {
                executeFallbackInReceiver(context, routine)
            } finally {
                RoutineScheduler.schedule(context, routine)
            }
            return
        }
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "VoiceBrain:RoutineWakeLock"
        )
        wakeLock.acquire(30_000L)

        try {
            val shouldSpeak = routine?.useLiveAgent ?: intent.getBooleanExtra(MainActivity.EXTRA_AUTOMATION_SPEAK, true)
            val announceText = if (isPre) reminderText else intent.getStringExtra(MainActivity.EXTRA_AUTOMATION_ANNOUNCE).orEmpty().ifBlank {
                com.example.voicebrainlive.usecases.AssistantAutomationPayload.buildCalmAnnounce(type, message, musicQuery, isPre)
            }

            // Speak in background via RoutineSpeakerService without forcing MainActivity to pop up full-screen
            val serviceIntent = Intent(context, RoutineSpeakerService::class.java).apply {
                putExtra(MainActivity.EXTRA_AUTOMATION_ID, id)
                putExtra(MainActivity.EXTRA_AUTOMATION_TYPE, type)
                putExtra(MainActivity.EXTRA_AUTOMATION_MESSAGE, message)
                putExtra(MainActivity.EXTRA_AUTOMATION_MUSIC_QUERY, musicQuery)
                putExtra(MainActivity.EXTRA_AUTOMATION_REMINDER_TEXT, reminderText)
                putExtra(MainActivity.EXTRA_AUTOMATION_ANNOUNCE, announceText)
                putExtra(MainActivity.EXTRA_AUTOMATION_IS_PRE, isPre)
                putExtra(MainActivity.EXTRA_AUTOMATION_SPEAK, shouldSpeak)
                putExtra(EXTRA_OCCURRENCE, occurrence)
                putExtra("extra_automation_name", routineName)
                putExtra("extra_automation_ringer_mode", ringerMode)
                putExtra("extra_automation_volume_percent", volumePercent)
                putExtra("extra_automation_sleep_timer_minutes", sleepTimerMinutes)
                putExtra("extra_automation_actions_sequence", actionsSequence)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
        } catch (blocked: IllegalStateException) {
            // Android 12+ may reject an inexact alarm's background FGS start.
            if (routine != null && !isPre) {
                executeFallbackInReceiver(context, routine)
            } else {
                onStartBlocked(context, id, isPre)
            }
        } catch (blocked: SecurityException) {
            onStartBlocked(context, id, isPre)
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
            if (routine != null && !isPre) {
                runCatching { RoutineScheduler.schedule(context, routine) }
                    .onFailure { android.util.Log.w("RoutineReceiver", "Could not schedule next routine occurrence", it) }
            }
        }
    }

    private fun executeFallbackInReceiver(context: Context, routine: RoutineStorage.RoutineItem) {
        // Silent commands can still run in-process. An interactive reminder needs a live broadcast.
        val pending = goAsync()
        if (pending == null && routine.useLiveAgent) return onStartBlocked(context, routine.id, false)
        val appContext = context.applicationContext ?: context
        val lock = appContext.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceBrain:RoutineDispatch")
        runCatching { lock.acquire(9_000) }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val result = withTimeout(8_000L) {
                    AutomationCommandRunner(appContext).run(routine)
                }
                if (AutomationExecutionLedger.classify(result) in setOf(
                        AutomationExecutionLedger.Result.BLOCKED,
                        AutomationExecutionLedger.Result.FAILED,
                        AutomationExecutionLedger.Result.PARTIAL
                    )
                ) {
                    RoutineNotice.review(appContext, routine.id, AutomationExecutionLedger.classify(result))
                }
            } catch (_: Exception) {
                AutomationExecutionLedger.record(appContext, routine.id, AutomationExecutionLedger.Result.BLOCKED)
                RoutineNotice.review(appContext, routine.id)
            } finally {
                runCatching { if (lock.isHeld) lock.release() }
                pending?.finish()
            }
        }
    }

    private fun onStartBlocked(context: Context, id: Int, isPre: Boolean) {
        android.util.Log.w("RoutineReceiver", "Routine start blocked; user review required")
        if (!isPre) AutomationExecutionLedger.record(context, id, AutomationExecutionLedger.Result.BLOCKED)
        if (id > 0) RoutineNotice.review(context, id)
        else com.example.voicebrainlive.voice.AgentSpeech.showOpenNotification(context)
    }

    companion object {
        const val ACTION_ROUTINE = "com.example.voicebrainlive.ROUTINE"
        const val ACTION_ROUTINE_PRE = "com.example.voicebrainlive.ROUTINE_PRE"
        const val EXTRA_OCCURRENCE = "routine_occurrence_at"
    }
}
