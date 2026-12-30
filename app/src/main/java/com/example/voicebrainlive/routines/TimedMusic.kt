package com.example.voicebrainlive.routines

import android.content.Context
import android.content.Intent
import java.util.Locale
import java.text.DateFormat
import java.util.Date

/** Only an explicit, complete music request may become a schedule. No arbitrary tool strings. */
internal object TimedMusic {
    const val TYPE = "timed_local_music"
    const val DEFAULT = "Night Glass"
    const val TEST = "silent_check"
    data class Plan(val time: RoutineTime?, val minutes: Int, val once: Boolean = true)
    fun preferences(c: Context) = c.getSharedPreferences("local_music_defaults", Context.MODE_PRIVATE)
    fun duration(c: Context) = preferences(c).getInt("minutes", 15).coerceIn(1,180)
    fun source(c: Context) = preferences(c).getString("uri", "").orEmpty()
    fun title(c: Context) = preferences(c).getString("title", DEFAULT).orEmpty().ifBlank { DEFAULT }
    fun remember(c: Context, item: RoutineStorage.RoutineItem) {
        preferences(c).edit().putString("uri", item.audioUri).putString("title", item.musicQuery)
            .putInt("minutes", item.sleepTimerMinutes).apply()
    }

    private val rejected = Regex("""[?？"“”\n\r;]|မဖွင့်|မပိတ်|မလုပ်|မရပ်|လား|မနက်ဖြန်|\b(?:never|not|tomorrow|don't)\b""")
    private val play = Regex("""(?:အိပ်ရာဝင်)?သီချင်း(?:လေး)?(?:ကို)?ဖွင့်(?:ပေး)?(?:ပြီး(?:တော့)?|ပီး(?:တော့)?)?([0-9]{1,3})(မိနစ်|နာရီ)(?:လောက်)?(?:ကြာရင်|ပြည့်ရင်|အကြာမှာ|နေရင်|ကြာပြီးရင်|ကြာပီးရင်|ကြာမှ|ပြီးရင်|ပီးရင်)?(?:သီချင်း)?(?:ပြန်)?(?:ပိတ်|ရပ်)(?:ထား)?""")
    private val durationFirst = Regex("""သီချင်း(?:ကို)?([0-9]{1,3})(မိနစ်|နာရီ)(?:လောက်)?(?:ကြာ)?ဖွင့်(?:ပေး)?(?:(?:ပြီး|ပီး)(?:ရင်)?(?:ပြန်)?(?:ပိတ်|ရပ်))?""")
    private val english = Regex("""(?:(.{1,60}?)\s+)?play (?:my |local )?music for ([0-9]{1,3}) (mins?|minutes?|hours?)(?: (?:and |then )?(?:stop|pause))?""")
    private val repeats = Regex("""နေ့တိုင်း|နေ့စဉ်|တိုင်း|ရုံးဖွင့်ရက်|အလုပ်ရက်|စနေတနင်္ဂနွေ|တနင်္|အင်္ဂါ|ဗုဒ္ဓဟူး|ကြာသပတေး|သောကြာ|စနေ|daily|every|weekday|weekend|mon|tue|wed|thu|fri|sat|sun""")
    fun parse(raw: String, usual: Int = 15, now: java.time.LocalTime = java.time.LocalTime.now()): Plan? {
        if (raw.length !in 1..200) return null
        var s = RoutineStorage.normalizeTrigger(raw).replace("သိချင်း","သီချင်း").replace("သီးချင်း","သီချင်း")
            .replace("မီနစ်","မိနစ်").map { if (it in '၀'..'၉') '0' + (it - '၀') else it }.joinToString("")
        if (rejected.containsMatchIn(s)) return null
        if (s in setOf("play my usual music", "ပုံမှန်သီချင်းဖွင့်ပေး", "အရင်လိုသီချင်းဖွင့်ပေး")) return Plan(null, usual)
        // A start time alone uses the user's last local duration. Never infer an immediate start.
        val startOnly=Regex("""(.+?)\s+play (?:my |local )?music""").matchEntire(s)?.groupValues?.get(1)
        if (startOnly!=null && usual in 1..180 && (':' in startOnly || startOnly.endsWith("am") || startOnly.endsWith("pm"))) {
            val at=RoutineTime.parse(startOnly) ?: return null
            return Plan(at,usual,!repeats.containsMatchIn(startOnly))
        }
        val en = english.matchEntire(s)
        val prefix: String
        val minutes: Int
        if (en != null) {
            prefix = en.groupValues[1]
            minutes = en.groupValues[2].toInt() * if (en.groupValues[3].startsWith("hour")) 60 else 1
        } else {
            val pos = s.indexOf("သီချင်း")
            if (pos < 0) return null
            s = s.removeSuffix("နော်").trim().replace(Regex("""(?:ပေးပါ|ပေး|လိုက်ပါ|ပါ)$"""), "").trim()
            s = SpokenTime.normalize(s.replace(Regex(""" +(?=မိနစ်|နာရီ)"""),""))
            prefix = s.substringBefore("သီချင်း").trim().removeSuffix("အိပ်ရာဝင်").trim()
            val body = SpokenTime.normalize(s.substring(s.indexOf("သီချင်း")).replace(" ", "").replace("၊",""))
                .replace("ဖွင့်ပေးပြီးတော့","ဖွင့်ပြီး").replace("ကြာတဲ့အခါ","ကြာရင်")
                .replace("အလိုအလျောက်","").replace("ပြန်ပိတ်လိုက်","ပြန်ပိတ်")
            val m = play.matchEntire(body) ?: durationFirst.matchEntire(body)
            if (prefix.isNotBlank() && body in setOf("သီချင်းဖွင့်","သီချင်းလေးဖွင့်","သီချင်းကိုဖွင့်","သီချင်းဖွင့်လိုက်"))
                minutes = usual
            else if (m != null) minutes = m.groupValues[1].toInt() * if (m.groupValues[2] == "နာရီ") 60 else 1
            else {
                val until = Regex("""သီချင်း(?:ကို)?ဖွင့်(?:ပြီး|ပီး)(.+?)(?:မှာ)?(?:ပြန်)?ပိတ်""").matchEntire(body) ?: return null
                val explicitEnd = until.groupValues[1]
                if (':' !in explicitEnd && "နာရီ" !in explicitEnd) return null
                val start = if (prefix in setOf("", "အခု", "ယခု")) {
                    if (':' !in explicitEnd && !Regex("^(?:မနက်|နံနက်|ညနေ|နေ့လယ်|ည)").containsMatchIn(explicitEnd)) return null
                    RoutineTime(now.hour, now.minute, RoutineTime.DAILY)
                } else RoutineTime.parse(prefix) ?: return null
                val end = RoutineTime.parse(explicitEnd) ?: return null
                minutes = ((end.hour - start.hour) * 60 + end.minute - start.minute + 1440) % 1440
            }
        }
        if (minutes !in 1..180) return null
        if (prefix in setOf("", "အခု", "ယခု", "now")) return Plan(null, minutes)
        if (!prefix.contains(':') && !prefix.contains("နာရီ") && !prefix.endsWith("am") && !prefix.endsWith("pm")) return null
        val time = RoutineTime.parse(prefix) ?: return null
        return Plan(time, minutes, !repeats.containsMatchIn(prefix))
    }

    fun item(c: Context, plan: Plan): RoutineStorage.RoutineItem {
        val t = plan.time ?: RoutineTime(0,0,RoutineTime.DAILY)
        return RoutineStorage.RoutineItem(0, TYPE, t.hour, t.minute, name = "သီချင်းအချိန်ဇယား",
            musicQuery = title(c), useLiveAgent = false, audioUri = source(c), repeatDays = t.days,
            sleepTimerMinutes = plan.minutes, onceAt = if (plan.once && plan.time != null)
                RoutineScheduler.nextTriggerTime(t.hour, t.minute, t.days, 0) else 0)
    }

    @Synchronized fun save(c: Context, item: RoutineStorage.RoutineItem): String {
        if (item.triggerPhrase.isNotBlank() && RoutineStorage.getAll(c).any { it.id != item.id &&
                RoutineStorage.normalizeTrigger(it.triggerPhrase) == RoutineStorage.normalizeTrigger(item.triggerPhrase) })
            return "BLOCKED: ဒီစကားကို အခြားအစီအစဉ်မှာ သုံးထားပါတယ်။"
        val previous = RoutineStorage.getAll(c).find { (item.id <= 0 || it.id == item.id) && it.enabled && it.copy(id = item.id) == item }
        val stored = previous ?: RoutineStorage.storePlayer(c, item) ?: return "FAILED: အချိန်ဇယား မသိမ်းနိုင်ပါ။"
        RoutineScheduler.schedule(c, stored)
        val state = RoutineScheduler.currentSchedule(c, stored.id)
        if (state == null || state.timing == RoutineScheduler.Timing.UNSCHEDULED) return "FAILED: နှိုးစက် မသတ်မှတ်နိုင်ပါ။"
        val note = if (state.timing == RoutineScheduler.Timing.EXACT) "" else
            "\nအချိန်နောက်ကျနိုင်ပါတယ်။ Alarms & reminders ခွင့်ပြုပါ။"
        val days = if (stored.onceAt > 0) "တစ်ကြိမ်" else RoutineTime.label(stored.repeatDays)
        return "$days • ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(state.at))}\n${stored.musicQuery} • ${stored.sleepTimerMinutes} မိနစ်ဖွင့်ပြီး ပိတ်ပါမယ်။$note"
    }

    fun handle(c: Context, text: String): String? {
        val clean = RoutineStorage.normalizeTrigger(text)
        if (clean in setOf("stop my music", "stop local music", "သီချင်းပိတ်ပေး", "သီချင်းရပ်တော့", "သီချင်းပိတ်", "သီချင်းပိတ်ပေးပါ")) {
            if (c.stopService(Intent(c, TimedPlayerService::class.java))) return "သီချင်းရပ်လိုက်ပါပြီ။"
            return null
        }
        if (!clean.contains("သီချင်း") && !clean.contains("သိချင်း") && !clean.contains("သီးချင်း") && "music" !in clean) return null
        val plan = parse(text, duration(c)) ?: return null
        val item = item(c, plan)
        return if (plan.time == null) playNow(c, item) else save(c, item)
    }

    fun playNow(c: Context, item: RoutineStorage.RoutineItem): String =
        if (start(c, item, 0L)) "▶ ${item.musicQuery} • ${item.sleepTimerMinutes} မိနစ် ဖွင့်ရန် တောင်းဆိုထားပါတယ်။"
        else "BLOCKED: သီချင်းဖွင့်ရန် Automation ကို ဖွင့်ပါ။"

    fun start(c: Context, item: RoutineStorage.RoutineItem, at: Long): Boolean {
        if (item.sleepTimerMinutes !in 1..180 || item.type != TYPE) return false
        val startup = if (at>0L) PlaybackStartup.acquire(c) else 0L
        val started=runCatching {
            c.startForegroundService(Intent(c, TimedPlayerService::class.java)
                .putExtra("startup",startup)
                .putExtra("id", item.id).putExtra("uri", item.audioUri).putExtra("title", item.musicQuery)
                .putExtra("at", at).putExtra("minutes", item.sleepTimerMinutes)
                .putExtra("check", item.message == TEST)) != null
        }.getOrDefault(false)
        if (!started) PlaybackStartup.release(startup)
        return started
    }

    /** The older generic editor could save a bare music command that tried to launch a UI.
     * Leave named tracks, app requests and compound modes alone. */
    fun localSchedule(c: Context, item: RoutineStorage.RoutineItem): RoutineStorage.RoutineItem? {
        if (item.type==TYPE) return item
        if (item.type !in setOf("music","play_music") || item.actionsSequence.isNotBlank() ||
            item.musicQuery.isNotBlank() || item.message.isNotBlank() ||
            item.volumePercent>=0 || item.ringerMode.isNotBlank()) return null
        return item.copy(type=TYPE,audioUri=source(c),musicQuery=title(c),useLiveAgent=false,
            sleepTimerMinutes=item.sleepTimerMinutes.takeIf { it in 1..180 } ?: duration(c))
    }
}

/** AlarmManager releases its CPU lock when onReceive returns. Bridge only the short gap
 * until MediaPlayer.start acquires its own lock, without switching on the display. */
internal object PlaybackStartup {
    private val pending=mutableMapOf<Long,android.os.PowerManager.WakeLock>()
    private var serial=0L
    @Synchronized fun acquire(c:Context):Long {
        val id=++serial
        return runCatching {
            val lock=c.getSystemService(android.os.PowerManager::class.java)
                .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK,"VoiceBrain:ScheduledAudio")
            lock.acquire(30_000L)
            pending[id]=lock
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({release(id)},30_000L)
            id
        }.getOrDefault(0L)
    }
    @Synchronized fun release(id:Long) {
        val lock=pending.remove(id) ?: return
        runCatching { if (lock.isHeld) lock.release() }
    }
}
