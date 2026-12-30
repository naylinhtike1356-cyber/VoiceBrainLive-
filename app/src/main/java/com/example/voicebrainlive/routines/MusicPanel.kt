package com.example.voicebrainlive.routines

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import com.example.voicebrainlive.AutomationActivity
import com.example.voicebrainlive.databinding.ActivityAutomationBinding
import java.text.SimpleDateFormat
import java.util.*

internal class MusicPanel(private val host: AutomationActivity, private val changed: () -> Unit) {
    private lateinit var ui: ActivityAutomationBinding
    private var fileChosen: ((String, String) -> Unit)? = null
    private val picker = host.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || fileChosen == null) return@registerForActivityResult
        try {
            val resolver = host.contentResolver
            require(uri.scheme == "content" && resolver.getType(uri)?.startsWith("audio/") == true)
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            fileChosen?.invoke(uri.toString(), name?.take(80) ?: "Audio")
        } catch (_: Exception) { tell("ဒီဖိုင်ကို နောက်မှ ပြန်ဖွင့်မရပါ။ ဖုန်းထဲက ဖိုင်တစ်ခု ရွေးပါ။") }
    }
    private fun tell(text: String) = Toast.makeText(host, text, Toast.LENGTH_LONG).show()
    private fun clock(time: Long) = SimpleDateFormat("EEE HH:mm", Locale.getDefault()).format(Date(time))
    private val prefs get() = TimedMusic.preferences(host)
    private var next = ""
    private var lastActive = false

    fun bind(binding: ActivityAutomationBinding) {
        ui = binding
        ui.btnMusicPlan.setOnClickListener { edit(null) }
        ui.btnMusicNow.setOnClickListener {
            if (TimedPlayerService.active != null) host.stopService(Intent(host, TimedPlayerService::class.java))
            else tell(TimedMusic.playNow(host, TimedMusic.item(host, TimedMusic.Plan(null, TimedMusic.duration(host)))))
        }
        ui.btnMusicCheck.setOnClickListener {
            AlertDialog.Builder(host).setTitle("အချိန်ဇယား စမ်းသပ်ရန်")
                .setMessage("၂၅ စက္ကန့်နေရင် အသံမထွက်ဘဲ ဖိုင်ကို ဖွင့်ပြီး ၁၂ စက္ကန့်ကြာရင် ရပ်ပါမယ်။ ဖုန်းအသံအတိုးအကျယ် မပြောင်းပါ။")
                .setPositiveButton("စမ်းမယ်") { _, _ -> test() }.setNegativeButton("မစမ်းတော့ပါ", null).show()
        }
    }

    private fun test() {
        if (TimedPlayerService.active != null || RoutineStorage.getAll(host).any {
                it.type == TimedMusic.TYPE && it.enabled && it.message == TimedMusic.TEST && it.onceAt > System.currentTimeMillis()
            }) { tell("စမ်းသပ်မှု ရှိပြီးသားပါ"); return }
        val due = System.currentTimeMillis() + 25_000L
        val cal = Calendar.getInstance().apply { timeInMillis = due }
        val item = RoutineStorage.RoutineItem(0, TimedMusic.TYPE, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE),
            message = TimedMusic.TEST, name = "အသံမဲ့ စမ်းသပ်မှု", musicQuery = TimedMusic.DEFAULT, useLiveAgent = false,
            sleepTimerMinutes = 1, onceAt = due)
        val status = TimedMusic.save(host, item)
        if (status.startsWith("FAILED") || status.startsWith("BLOCKED")) { tell(status); return }
        prefs.edit().putString("last", "စမ်းသပ်မှု စတင်ရန် စောင့်နေပါတယ်").apply()
        refresh()
        tell(if (ExactAlarmPermissionHelper.canScheduleExactAlarms(host)) "၂၅ စက္ကန့်နေရင် စပါမယ်" else "Alarms & reminders မဖွင့်ရသေးလို့ နောက်ကျနိုင်ပါတယ်")
    }

    fun refresh() {
        val first = RoutineStorage.getAll(host).filter { it.enabled && TimedMusic.localSchedule(host,it)!=null }
            .mapNotNull { RoutineScheduler.currentSchedule(host, it.id)?.at?.takeIf { time -> time > 0 } }.minOrNull()
        next = first?.let { "နောက်တစ်ကြိမ် • ${clock(it)}" }.orEmpty()
        pause()
        tick.run()
    }

    private val tick = object : Runnable {
        override fun run() {
            val playing = TimedPlayerService.active
            if (lastActive && playing == null) {
                lastActive = false
                refresh()
                return
            }
            lastActive = playing != null
            ui.timerTrack.text = playing?.title ?: TimedMusic.title(host)
            ui.btnMusicNow.text = if (playing != null) "■  ရပ်မယ်" else "▶  ဖွင့်မယ်"
            ui.btnMusicCheck.visibility = if (playing == null) View.VISIBLE else View.GONE
            val remaining = playing?.let { ((it.deadline - SystemClock.elapsedRealtime() + 999) / 1000).coerceAtLeast(0L) }
            val line = if (remaining != null) "ရပ်ရန် • %02d:%02d".format(remaining / 60, remaining % 60)
                else "${TimedMusic.duration(host)} မိနစ် • အလိုအလျောက်ပိတ်မယ်"
            ui.timerInfo.text = listOf(line, if (playing == null) next else "", prefs.getString("last", "").orEmpty())
                .filter { it.isNotBlank() }.joinToString("\n")
            ui.timerInfo.postDelayed(this, 1000)
        }
    }
    fun pause() { ui.timerInfo.removeCallbacks(tick) }

    fun edit(existing: RoutineStorage.RoutineItem?) {
        val initial = existing ?: TimedMusic.item(host, TimedMusic.Plan(null, TimedMusic.duration(host)))
        var uri = initial.audioUri
        var title = initial.musicQuery
        val now = Calendar.getInstance().apply { add(Calendar.MINUTE, 5) }
        var hour = existing?.hour ?: now.get(Calendar.HOUR_OF_DAY)
        var minute = existing?.minute ?: now.get(Calendar.MINUTE)
        val pad = (20 * host.resources.displayMetrics.density).toInt()
        val form = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL; setPadding(pad,pad/2,pad,pad/2) }
        fun label(s: String) = TextView(host).apply { text = s; setPadding(0,pad/2,0,pad/3); form.addView(this) }
        fun button(s: String) = Button(host).apply { text = s; isAllCaps = false; form.addView(this) }
        label("ဖုန်းထဲက ဖိုင်ကို မျက်နှာပြင်ပိတ်ထားလည်း ဖွင့်ပါမယ်။ မီဒီယာအသံနဲ့ Bluetooth ကို စစ်ပါ။")
        if (!ExactAlarmPermissionHelper.canScheduleExactAlarms(host)) {
            button("တိကျချိန်အတွက် Alarms & reminders ခွင့်ပေးရန်").setOnClickListener {
                runCatching { host.startActivity(ExactAlarmPermissionHelper.openExactAlarmSettings(host)) }
                    .onFailure { tell("Android Settings မှာ Alarms & reminders ကို စစ်ပါ။") }
            }
        }
        val track = label(title)
        track.textSize = 18f
        fileChosen = { file, name -> uri = file; title = name; track.text = name }
        button("ဖုန်းထဲက သီချင်းရွေးရန်").setOnClickListener {
            runCatching { picker.launch(arrayOf("audio/*")) }.onFailure { tell("ဖိုင်ရွေးစရာ app မရှိပါ") }
        }
        button("မူလတီးလုံး • Night Glass").setOnClickListener { fileChosen?.invoke("", TimedMusic.DEFAULT) }
        label("စတင်ချိန်နဲ့ အကြိမ်ရေ")
        val time = button("")
        val repeats = listOf(emptyList(), RoutineTime.DAILY, RoutineTime.WEEKDAYS, RoutineTime.WEEKENDS) +
            (1..7).map { listOf(it) }
        val repeat = Spinner(host).apply {
            adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item,
                repeats.map { if (it.isEmpty()) "တစ်ကြိမ်သာ" else RoutineTime.label(it) })
            minimumHeight = (48 * resources.displayMetrics.density).toInt()
            setSelection(if (initial.onceAt > 0) 0 else repeats.indexOf(initial.repeatDays).coerceAtLeast(0))
            form.addView(this)
        }
        label("ဖွင့်မယ့်ကြာချိန် • ၁ မှ ၁၈၀ မိနစ်")
        val duration = EditText(host).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(initial.sleepTimerMinutes.toString())
            setSelectAllOnFocus(true)
            form.addView(this)
        }
        fun update() {
            val n = duration.text.toString().toIntOrNull()
            val end = hour * 60 + minute + (n ?: 0)
            time.text = "%02d:%02d".format(hour, minute) + if (n != null && n in 1..180)
                "   →   %02d:%02d".format(end / 60 % 24, end % 60) + if (end >= 1440) " (+1)" else "" else ""
        }
        time.setOnClickListener {
            TimePickerDialog(host, { _, h, m -> hour = h; minute = m; update() }, hour, minute, true).show()
        }
        duration.doAfterTextChanged { update() }
        update()
        val cue = EditText(host).apply {
            hint = "ကိုယ်ပိုင်အမိန့် • ဥပမာ ညနားချိန်"
            setSingleLine()
            setText(initial.triggerPhrase)
            form.addView(this)
        }
        label("ဖိုင်ကို ထပ်ဖွင့်ပြီး အချိန်ပြည့်ရင် ရပ်ပါမယ်။ နောက်တစ်ကြိမ်အတွက် ဖိုင်နဲ့ ကြာချိန်ကို မှတ်ထားပါမယ်။")
        if (!ExactAlarmPermissionHelper.canScheduleExactAlarms(host)) {
            button("အချိန်တိကျဖို့ ခွင့်ပြုရန်").setOnClickListener { ui.btnExactAlarmSettings.performClick() }
        }
        val dialog = AlertDialog.Builder(host).setTitle("သီချင်း အချိန်ဇယား")
            .setView(ScrollView(host).apply { addView(form) })
            .setPositiveButton("သိမ်းမယ်", null).setNegativeButton("ပယ်ဖျက်", null)
            .setNeutralButton("အခုဖွင့်", null).show()
        dialog.setOnDismissListener { fileChosen = null }
        fun submit(immediate: Boolean) {
            val minutes = duration.text.toString().toIntOrNull()
            if (minutes == null || minutes !in 1..180) { duration.error = "၁ မှ ၁၈၀ မိနစ်သာ"; return }
            val days = repeats[repeat.selectedItemPosition]
            val phrase = cue.text.toString().trim()
            if (phrase.isNotBlank() && (!com.example.voicebrainlive.learning.IntentPatternLearner.safeExample(phrase) ||
                    TimedMusic.parse(phrase) != null)) { cue.error = "ကိုယ်ပိုင်စကား ၄ မှ ၆၀ လုံး သုံးပါ"; return }
            val item = initial.copy(hour = hour, minute = minute, musicQuery = title, audioUri = uri, enabled = true,
                sleepTimerMinutes = minutes, triggerPhrase = phrase, repeatDays = days,
                onceAt = if (days.isEmpty()) RoutineScheduler.nextTriggerTime(hour,minute) else 0L)
            val result = if (immediate) TimedMusic.playNow(host, item.copy(id = 0)) else TimedMusic.save(host, item)
            if (result.startsWith("FAILED") || result.startsWith("BLOCKED")) { tell(result); return }
            TimedMusic.remember(host, item)
            dialog.dismiss()
            tell(result)
            if (immediate) refresh()
            if (!immediate) changed()
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit(false) }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { submit(true) }
    }
}
