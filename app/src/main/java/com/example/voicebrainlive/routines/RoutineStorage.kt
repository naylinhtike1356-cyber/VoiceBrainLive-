package com.example.voicebrainlive.routines

import android.content.Context
import android.util.Log
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale

/**
 * Routines Engine: Scheduled daily tasks (weather at 7am, reminder at noon, etc.)
 * Enhanced with Samsung Modes & Routines multi-action support (Bedtime, Work, Focus, Audio, Sleep Timer).
 */
object RoutineStorage {

    private const val FILE_NAME = "scheduled_routines.json"
    private const val MAX_ROUTINES = 50

    private fun nextId(context: Context, items: List<RoutineItem>): Int {
        val prefs = context.getSharedPreferences("routine_identity", Context.MODE_PRIVATE)
        val id = maxOf(items.maxOfOrNull { it.id } ?: 0, prefs.getInt("last_id", 0)) + 1
        check(prefs.edit().putInt("last_id", id).commit()) { "Could not allocate routine identity" }
        return id
    }

    /** dayOfWeek: 0 = daily, 1-7 = Calendar.SUNDAY..SATURDAY */
    data class RoutineItem(
        val id: Int,
        val type: String,  // "weather", "reminder", "music", "bedtime", "work", "focus", "command"
        val hour: Int,
        val minute: Int,
        val message: String = "",  // reminder text (reminder type) OR legacy storage field
        val dayOfWeek: Int = 0,    // 0 = daily, 1=Sun..7=Sat
        val musicQuery: String = "", // for music type (genre/mood/artist/song)
        val reminderText: String = "", // spoken reminder (optional, before main trigger)
        val reminderMinutesBefore: Int = 0, // 0 disables
        val enabled: Boolean = true,
        val useLiveAgent: Boolean = true,
        val name: String = "", // Custom name (e.g. "အလုပ်ချိန် မုဒ်", "အိပ်ရာဝင်ချိန်")
        val triggerPhrase: String = "", // Voice trigger phrase (e.g. "အလုပ်ဝင်တော့မယ်")
        val ringerMode: String = "", // "silent", "vibrate", "normal", ""
        val volumePercent: Int = -1, // -1 = unchanged, 0..100
        val sleepTimerMinutes: Int = 0, // 0 = none, e.g. 15, 30, 45, 60
        val repeatDays: List<Int> = emptyList(), // e.g. [Calendar.MONDAY, Calendar.TUESDAY, ...]
        val actionsSequence: String = "", // Custom command sequence if any
        val audioUri: String = "",
        val onceAt: Long = 0L
    ) {
        fun timeLabel(): String = String.format("%02d:%02d", hour, minute)
        fun isWeekly(): Boolean = repeatDays.isNotEmpty() || dayOfWeek in 1..7
    }

    private fun getFile(context: Context) = File(context.filesDir, FILE_NAME)

    @Synchronized
    private fun load(context: Context): MutableList<RoutineItem> {
        return try {
            val json = try { AtomicFile(getFile(context)).readFully().toString(Charsets.UTF_8) }
            catch (_: java.io.FileNotFoundException) { return mutableListOf() }
            if (json.isBlank()) return mutableListOf()
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val obj = arr.optJSONObject(i) ?: return@mapNotNull null
                val daysArr = obj.optJSONArray("repeatDays")
                val repeatDaysList = if (daysArr != null) {
                    (0 until daysArr.length()).map { daysArr.getInt(it) }
                } else emptyList()

                RoutineItem(
                    id = obj.optInt("id", 0),
                    type = obj.optString("type", "reminder"),
                    hour = obj.optInt("hour", 7),
                    minute = obj.optInt("minute", 0),
                    message = obj.optString("message", ""),
                    dayOfWeek = obj.optInt("dayOfWeek", 0),
                    musicQuery = obj.optString("musicQuery", ""),
                    reminderText = obj.optString("reminderText", ""),
                    reminderMinutesBefore = obj.optInt("reminderMinutesBefore", 0),
                    enabled = obj.optBoolean("enabled", true),
                    useLiveAgent = obj.optBoolean("useLiveAgent", true),
                    name = obj.optString("name", ""),
                    triggerPhrase = obj.optString("triggerPhrase", ""),
                    ringerMode = obj.optString("ringerMode", ""),
                    volumePercent = obj.optInt("volumePercent", -1),
                    sleepTimerMinutes = obj.optInt("sleepTimerMinutes", 0),
                    repeatDays = repeatDaysList,
                    actionsSequence = obj.optString("actionsSequence", ""),
                    audioUri = obj.optString("audioUri", ""),
                    onceAt = obj.optLong("onceAt", 0L)
                )
            }.toMutableList()
        } catch (e: Exception) {
            Log.e("RoutineStorage", "load", e)
            mutableListOf()
        }
    }

    private fun save(context: Context, items: List<RoutineItem>) {
        try {
            val arr = JSONArray()
            items.take(MAX_ROUTINES).forEach { r ->
                arr.put(JSONObject().apply {
                    put("id", r.id)
                    put("type", r.type)
                    put("hour", r.hour)
                    put("minute", r.minute)
                    put("message", r.message)
                    put("dayOfWeek", r.dayOfWeek)
                    put("musicQuery", r.musicQuery)
                    put("reminderText", r.reminderText)
                    put("reminderMinutesBefore", r.reminderMinutesBefore)
                    put("enabled", r.enabled)
                    put("useLiveAgent", r.useLiveAgent)
                    put("name", r.name)
                    put("triggerPhrase", r.triggerPhrase)
                    put("ringerMode", r.ringerMode)
                    put("volumePercent", r.volumePercent)
                    put("sleepTimerMinutes", r.sleepTimerMinutes)
                    put("actionsSequence", r.actionsSequence)
                    if (r.audioUri.isNotEmpty()) put("audioUri", r.audioUri)
                    if (r.onceAt > 0) put("onceAt", r.onceAt)
                    val daysArr = JSONArray()
                    r.repeatDays.forEach { daysArr.put(it) }
                    put("repeatDays", daysArr)
                })
            }
            val file = getFile(context).toPath()
            val pending = file.resolveSibling("$FILE_NAME.pending")
            try {
                pending.toFile().outputStream().use {
                    it.write(arr.toString().toByteArray(Charsets.UTF_8))
                    it.fd.sync()
                }
                java.nio.file.Files.move(pending, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } finally {
                java.nio.file.Files.deleteIfExists(pending)
            }
        } catch (e: Exception) {
            Log.e("RoutineStorage", "save", e)
        }
    }

    @Synchronized
    fun saveRoutine(context: Context, item: RoutineItem) {
        val items = load(context)
        val idx = items.indexOfFirst { it.id == item.id }
        if (idx >= 0) {
            items[idx] = item
        } else {
            val newId = if (item.id > 0) item.id else nextId(context, items)
            items.add(item.copy(id = newId))
        }
        save(context, items)
    }

    @Synchronized
    fun add(
        context: Context,
        type: String,
        hour: Int,
        minute: Int,
        message: String = "",
        dayOfWeek: Int = 0,
        musicQuery: String = "",
        reminderText: String = "",
        reminderMinutesBefore: Int = 0,
        enabled: Boolean = true,
        useLiveAgent: Boolean = true,
        name: String = "",
        triggerPhrase: String = "",
        ringerMode: String = "",
        volumePercent: Int = -1,
        sleepTimerMinutes: Int = 0,
        repeatDays: List<Int> = emptyList(),
        actionsSequence: String = ""
    ): RoutineItem {
        val items = load(context)
        val id = nextId(context, items)
        val item = RoutineItem(
            id = id,
            type = type,
            hour = hour,
            minute = minute,
            message = message,
            dayOfWeek = dayOfWeek,
            musicQuery = musicQuery,
            reminderText = reminderText,
            reminderMinutesBefore = reminderMinutesBefore,
            enabled = enabled,
            useLiveAgent = useLiveAgent,
            name = name,
            triggerPhrase = triggerPhrase,
            ringerMode = ringerMode,
            volumePercent = volumePercent,
            sleepTimerMinutes = sleepTimerMinutes,
            repeatDays = repeatDays,
            actionsSequence = actionsSequence
        )
        items.add(item)
        save(context, items)
        Log.d("RoutineStorage", "add: $type at $hour:$minute id=$id name=$name")
        return item
    }

    fun getAll(context: Context): List<RoutineItem> = load(context)

    @Synchronized
    internal fun storePlayer(context: Context, item: RoutineItem): RoutineItem? {
        if (item.type != TimedMusic.TYPE || item.sleepTimerMinutes !in 1..180) return null
        return storeChecked(context, item)
    }

    @Synchronized
    internal fun storeGoal(context: Context, item: RoutineItem, original: RoutineItem?): RoutineItem? {
        if (item.type != GoalPlan.TYPE || GoalPlan.decode(item.actionsSequence) == null ||
            item.hour !in 0..23 || item.minute !in 0..59 || (item.id > 0 && getById(context, item.id) != original)) return null
        val phrase = normalizeTrigger(item.triggerPhrase)
        if (phrase.isNotEmpty() && load(context).any { it.id != item.id && normalizeTrigger(it.triggerPhrase) == phrase }) return null
        return storeChecked(context, item)?.also { reports(context).edit().remove(it.id.toString()).apply() }
    }

    private fun reports(context: Context) = context.getSharedPreferences("automation_last_report", Context.MODE_PRIVATE)
    @Synchronized internal fun recordReport(context: Context, item: RoutineItem, text: String) {
        if (getById(context, item.id)?.actionsSequence == item.actionsSequence) {
            reports(context).edit().putString(item.id.toString(), text.take(900)).apply()
        }
    }
    internal fun report(context: Context, id: Int) = reports(context).getString(id.toString(), null)

    private fun storeChecked(context: Context, item: RoutineItem): RoutineItem? {
        val items = load(context)
        val index = items.indexOfFirst { it.id == item.id }
        if (item.id > 0 && (index < 0 || items[index].type != item.type)) return null
        if (index < 0 && items.size >= MAX_ROUTINES) return null
        val saved = if (index < 0) item.copy(id = nextId(context, items)) else item
        if (index < 0) items.add(saved) else items[index] = saved
        save(context, items)
        return saved.takeIf { getById(context, it.id) == it }
    }

    fun findVoiceRoutine(context: Context, input: String): RoutineItem? =
        matchingVoiceRoutines(context, input).singleOrNull()

    internal fun matchingVoiceRoutines(context: Context, input: String): List<RoutineItem> {
        val phrase = normalizeTrigger(input)
        if (phrase.isBlank()) return emptyList()
        val name = when {
            phrase.startsWith("run routine ") -> phrase.removePrefix("run routine ")
            phrase.startsWith("လုပ်ရိုးလုပ်စဉ် ") -> phrase.removePrefix("လုပ်ရိုးလုပ်စဉ် ")
            else -> null
        }
        return getAll(context).filter { item ->
            item.enabled && (normalizeTrigger(item.triggerPhrase) == phrase ||
                (name != null && normalizeTrigger(item.name) == name))
        }
    }

    internal fun normalizeTrigger(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFC).lowercase(Locale.ROOT)
            .replace("\u200b", "").trim().trimEnd('။', '.', '!').trim()
            .replace(Regex("\\s+"), " ")

    @Synchronized
    fun clearAll(context: Context) {
        reports(context).edit().clear().apply()
        AtomicFile(getFile(context)).delete()
        Log.d("RoutineStorage", "clearAll")
    }

    @Synchronized
    fun delete(context: Context, id: Int) {
        reports(context).edit().remove(id.toString()).apply()
        val items = load(context).filter { it.id != id }
        save(context, items)
        Log.d("RoutineStorage", "delete: id=$id")
    }

    @Synchronized
    fun update(
        context: Context,
        id: Int,
        type: String,
        hour: Int,
        minute: Int,
        message: String = "",
        dayOfWeek: Int = 0,
        musicQuery: String = "",
        reminderText: String = "",
        reminderMinutesBefore: Int = 0,
        enabled: Boolean = true,
        useLiveAgent: Boolean = true,
        name: String = "",
        triggerPhrase: String = "",
        ringerMode: String = "",
        volumePercent: Int = -1,
        sleepTimerMinutes: Int = 0,
        repeatDays: List<Int> = emptyList(),
        actionsSequence: String = ""
    ): RoutineItem? {
        val items = load(context)
        val idx = items.indexOfFirst { it.id == id }
        if (idx < 0) return null
        val updated = RoutineItem(
            id = id,
            type = type,
            hour = hour,
            minute = minute,
            message = message,
            dayOfWeek = dayOfWeek,
            musicQuery = musicQuery,
            reminderText = reminderText,
            reminderMinutesBefore = reminderMinutesBefore,
            enabled = enabled,
            useLiveAgent = useLiveAgent,
            name = name,
            triggerPhrase = triggerPhrase,
            ringerMode = ringerMode,
            volumePercent = volumePercent,
            sleepTimerMinutes = sleepTimerMinutes,
            repeatDays = repeatDays,
            actionsSequence = actionsSequence
        )
        items[idx] = updated
        save(context, items)
        Log.d("RoutineStorage", "update: id=$id $type at $hour:$minute")
        return updated
    }

    fun getById(context: Context, id: Int): RoutineItem? = load(context).find { it.id == id }

    @Synchronized
    fun setEnabled(context: Context, id: Int, enabled: Boolean) {
        val items = load(context)
        val idx = items.indexOfFirst { it.id == id }
        if (idx >= 0) {
            items[idx] = items[idx].copy(enabled = enabled)
            save(context, items)
            Log.d("RoutineStorage", "setEnabled id=$id $enabled")
        }
    }
}
