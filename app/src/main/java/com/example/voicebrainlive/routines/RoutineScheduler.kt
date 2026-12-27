package com.example.voicebrainlive.routines

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.example.voicebrainlive.MainActivity
import java.time.Instant
import java.time.ZoneId

/**
 * Schedules routine alarms via AlarmManager.
 * Supports daily, weekly, and custom multi-day schedules (e.g. Weekdays, Weekends, Mon/Wed/Fri).
 */
object RoutineScheduler {
    enum class Timing { EXACT, APPROXIMATE, UNSCHEDULED }
    data class Schedule(val at: Long, val timing: Timing)

    fun currentSchedule(context: Context, id: Int): Schedule? {
        val prefs = context.getSharedPreferences("routine_schedule_state", Context.MODE_PRIVATE)
        val at = prefs.getLong("at_$id", 0L)
        val timing = Timing.entries.firstOrNull { it.name == prefs.getString("timing_$id", null) }
            ?: return null
        return Schedule(at, timing)
    }

    private fun recordSchedule(context: Context, id: Int, at: Long, timing: Timing) {
        context.getSharedPreferences("routine_schedule_state", Context.MODE_PRIVATE)
            .edit().putLong("at_$id", at).putString("timing_$id", timing.name).apply()
    }

    private const val REQUEST_CODE_BASE = 90000  // Avoid collision with reminder IDs
    private const val REQUEST_CODE_PRE_BASE = 91000

    @Synchronized
    fun schedule(context: Context, item: RoutineStorage.RoutineItem) {
        if (!item.enabled || item.hour !in 0..23 || item.minute !in 0..59) {
            cancel(context, item.id)
            return
        }
        // Replacing a schedule must retire its old pre-reminder, including when it was removed.
        cancel(context, item.id)
        // A backwards clock change can make an already executed occurrence look upcoming again.
        var triggerTime = item.onceAt.takeIf { it > 0 } ?: nextTriggerTime(item.hour, item.minute, item.repeatDays, item.dayOfWeek)
        if (item.onceAt > 0 && (triggerTime <= System.currentTimeMillis() ||
                AutomationExecutionLedger.wasClaimed(context, item.id, item.type, false, triggerTime))) {
            RoutineStorage.setEnabled(context, item.id, false)
            return
        }
        while (AutomationExecutionLedger.wasClaimed(context, item.id, item.type, false, triggerTime)) {
            triggerTime = nextOccurrence(item.hour, item.minute, item.repeatDays, item.dayOfWeek, triggerTime)
        }
        val intent = Intent(context, RoutineReceiver::class.java).apply {
            action = RoutineReceiver.ACTION_ROUTINE
            putExtra(RoutineReceiver.EXTRA_OCCURRENCE, triggerTime)
            putExtra(MainActivity.EXTRA_AUTOMATION_ID, item.id)
        }
        val pending = PendingIntent.getBroadcast(
            context, REQUEST_CODE_BASE + item.id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val timing = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (alarmManager.canScheduleExactAlarms()) {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pending)
                    Timing.EXACT
                } else {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pending)
                    Timing.APPROXIMATE
                }
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerTime, pending)
                Timing.EXACT
            }
        } catch (_: RuntimeException) {
            runCatching { alarmManager.set(AlarmManager.RTC_WAKEUP, triggerTime, pending) }
                .fold({ Timing.APPROXIMATE }, { Timing.UNSCHEDULED })
        }
        recordSchedule(context, item.id, triggerTime, timing)
        if (timing == Timing.UNSCHEDULED) return

        // Optional pre-reminder (verbal) before the main trigger.
        if (item.reminderMinutesBefore > 0 && item.reminderText.isNotBlank()) {
            val preTime = triggerTime - item.reminderMinutesBefore * 60_000L
            if (preTime <= System.currentTimeMillis() ||
                AutomationExecutionLedger.wasClaimed(context, item.id, item.type, true, triggerTime)) return
            val preIntent = Intent(context, RoutineReceiver::class.java).apply {
                action = RoutineReceiver.ACTION_ROUTINE_PRE
                putExtra(RoutineReceiver.EXTRA_OCCURRENCE, triggerTime)
                putExtra(MainActivity.EXTRA_AUTOMATION_ID, item.id)
            }
            val prePending = PendingIntent.getBroadcast(
                context, REQUEST_CODE_PRE_BASE + item.id, preIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (alarmManager.canScheduleExactAlarms()) {
                        alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, preTime, prePending)
                    } else {
                        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, preTime, prePending)
                    }
                } else {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, preTime, prePending)
                }
            } catch (_: RuntimeException) {
                runCatching { alarmManager.set(AlarmManager.RTC_WAKEUP, preTime, prePending) }
            }
        }
    }

    @Synchronized
    fun cancel(context: Context, id: Int) {
        recordSchedule(context, id, 0L, Timing.UNSCHEDULED)
        val intent = Intent(context, RoutineReceiver::class.java).apply {
            action = RoutineReceiver.ACTION_ROUTINE
            putExtra(MainActivity.EXTRA_AUTOMATION_ID, id)
        }
        val pending = PendingIntent.getBroadcast(
            context, REQUEST_CODE_BASE + id, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val alarmManager = (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager)
        alarmManager.cancel(pending)

        val preIntent = Intent(context, RoutineReceiver::class.java).apply {
            action = RoutineReceiver.ACTION_ROUTINE_PRE
            putExtra(MainActivity.EXTRA_AUTOMATION_ID, id)
        }
        val prePending = PendingIntent.getBroadcast(
            context, REQUEST_CODE_PRE_BASE + id, preIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(prePending)
    }

    /** dayOfWeek: 0 = daily, 1-7 = Calendar.SUNDAY..SATURDAY */
    fun nextTriggerTime(hour: Int, minute: Int, dayOfWeek: Int = 0): Long =
        nextTriggerTime(hour, minute, emptyList(), dayOfWeek)

    /**
     * Calculates the nearest upcoming trigger time across multiple repeat days.
     * repeatDays: list of Calendar.SUNDAY..SATURDAY (1..7).
     * If repeatDays is empty, falls back to single dayOfWeek or daily.
     */
    fun nextTriggerTime(hour: Int, minute: Int, repeatDays: List<Int>, fallbackDow: Int = 0): Long =
        nextOccurrence(hour, minute, repeatDays, fallbackDow, System.currentTimeMillis())

    internal fun nextOccurrence(
        hour: Int, minute: Int, repeatDays: List<Int>, fallbackDow: Int, after: Long,
        zone: ZoneId = ZoneId.systemDefault()
    ): Long {
        val days = RoutineTime.repeatDays(repeatDays, fallbackDow)
        val today = Instant.ofEpochMilli(after).atZone(zone).toLocalDate()
        // Resolve each date independently. A spring DST gap moves only that run forward,
        // and a repeated autumn hour uses its first occurrence exactly once.
        for (offset in 0L..7L) {
            val day = today.plusDays(offset)
            if (day.dayOfWeek.value % 7 + 1 !in days) continue
            val candidate = day.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
            if (candidate > after) return candidate
        }
        error("No next routine day")
    }

    /** Android clears an app's exact alarms when access is revoked. Repair on return to the Hub. */
    fun repairIfNeeded(context: Context, item: RoutineStorage.RoutineItem, canScheduleExact: Boolean) {
        if (!item.enabled) return
        val current = currentSchedule(context, item.id)
        if (current == null || current.timing == Timing.UNSCHEDULED ||
            current.timing == Timing.EXACT && !canScheduleExact ||
            current.timing == Timing.APPROXIMATE && canScheduleExact && current.at > System.currentTimeMillis()
        ) schedule(context, item)
    }

    fun rescheduleAll(context: Context) {
        RoutineStorage.getAll(context).forEach { schedule(context, it) }
    }
}
