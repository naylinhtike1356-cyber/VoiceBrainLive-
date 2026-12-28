package com.example.voicebrainlive.routines

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.graphics.Typeface
import android.text.InputFilter
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.voicebrainlive.SettingsActivity
import com.example.voicebrainlive.agent.GeminiGoalPlanner
import com.example.voicebrainlive.learning.IntentPatternLearner
import com.example.voicebrainlive.learning.PersonalClassifier
import com.example.voicebrainlive.routines.RoutineStorage.RoutineItem
import com.example.voicebrainlive.usecases.AutomationCommandRunner
import com.google.android.material.button.MaterialButton
import java.text.DateFormat
import java.util.*
import kotlinx.coroutines.*

/** No changes are committed by parsing, previewing, or asking the remote planner. */
internal class GoalComposer(private val host: AppCompatActivity, private val saved: () -> Unit,
                            private val handoff: (String) -> Unit) {
    private val dp get() = host.resources.displayMetrics.density
    private fun column() = LinearLayout(host).apply {
        orientation = LinearLayout.VERTICAL
        val x = (20 * dp).toInt()
        setPadding(x,x/2,x,x/2)
    }
    private fun LinearLayout.note(copy: String, heading: Boolean = false) = TextView(host).also {
        it.text = copy
        it.textSize = if (heading) 17f else 14f
        if (heading) it.setTypeface(null, Typeface.BOLD)
        it.setPadding(0,(9*dp).toInt(),0,(8*dp).toInt())
        addView(it)
    }
    private fun LinearLayout.input(key: String, example: String, start: String, max: Int) = EditText(host).also {
        it.tag = key
        it.hint = example
        it.filters = arrayOf(InputFilter.LengthFilter(max))
        it.isSaveEnabled = false
        it.setText(start)
        it.minHeight = (50*dp).toInt()
        addView(it)
    }
    private fun LinearLayout.button(copy: String, key: String, filled: Boolean = false, action: (MaterialButton) -> Unit) =
        MaterialButton(host, null, if (filled) com.google.android.material.R.attr.materialButtonStyle
            else com.google.android.material.R.attr.materialButtonOutlinedStyle).also {
            it.text = copy
            it.tag = key
            it.isAllCaps = false
            it.cornerRadius = (16*dp).toInt()
            it.minHeight = (54*dp).toInt()
            it.setOnClickListener { _ -> action(it) }
            addView(it, -1, -2)
        }
    private fun dialog(title: String, body: LinearLayout) = AlertDialog.Builder(host)
        .setTitle(title).setView(ScrollView(host).apply { addView(body) })
        .setNegativeButton("ပိတ်မယ်", null).create()

    fun open(original: RoutineItem? = null, initial: String = original?.message.orEmpty()) {
        val body = column()
        val sheet = dialog("ဘာလုပ်ပေးရမလဲ", body)
        body.note("လုပ်ချင်တာ ရေးပါ။ အချိန်ကို အခုရေးလို့ရသလို နောက်တစ်ဆင့်မှာလည်း ရွေးနိုင်ပါတယ်။")
        val edit = body.input("goal_input", "ဥပမာ  မနက် ၇ နာရီမှာ ဘက်ထရီနဲ့ Wi-Fi စစ်ပေး", initial, 400)
        edit.minLines = 2
        val hint = body.note("").apply { visibility = View.GONE; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        var job: Job? = null
        val model = SettingsActivity.getPlannerModel(host)
        lateinit var cloud: MaterialButton
        lateinit var more: MaterialButton
        fun check(remote: Boolean) {
            val text = edit.text.toString().trim()
            if (text.isEmpty()) { edit.error = "လုပ်ချင်တာ ရေးပေးပါ"; return }
            job?.cancel()
            hint.visibility = View.VISIBLE
            hint.text = if (remote) "Gemini နဲ့ စစ်နေပါတယ်…" else "အဆင့်တွေ စစ်နေပါတယ်…"
            cloud.visibility = View.GONE
            more.visibility = View.GONE
            job = host.lifecycleScope.launch {
                var source = "ဖုန်းထဲမှာ စစ်ပြီး"
                val music = if (original == null && !remote) TimedMusic.parse(text, TimedMusic.duration(host)) else null
                val plan = withContext(Dispatchers.IO) {
                    when {
                        music != null -> null
                        remote -> {
                            source = "Gemini မူကြမ်း · ကိုယ်တိုင် ပြန်စစ်ပါ"
                            if (model == SettingsActivity.getPlannerModel(host) && model != "local")
                                GeminiGoalPlanner(model).draftAutomation(text, SettingsActivity.getGeminiApiKey(host).orEmpty())
                            else null
                        }
                        original?.message == text -> GoalPlan.decode(original.actionsSequence)
                        else -> {
                            val named = RoutineStorage.matchingVoiceRoutines(host, text).singleOrNull()
                            if (named?.type == GoalPlan.TYPE) {
                                source = "သိမ်းထားတဲ့ စကားတို"
                                GoalPlan.decode(named.actionsSequence)
                            } else GoalPlan.parse(text) { part ->
                                if (!IntentPatternLearner.enabled(host)) null else {
                                    val exact = IntentPatternLearner.getIntentForPhrase(host, part)?.takeIf {
                                        it.confirmed && GoalPlan.clean(it.phrase) == GoalPlan.clean(part)
                                    }
                                    val prediction = exact?.commandType ?: PersonalClassifier.train(host)?.predict(part)?.tool
                                    if (prediction != null) source = "ကိုယ်ပိုင်စကားပုံစံနဲ့ ခန့်မှန်းထားပါတယ်"
                                    prediction
                                }
                            }
                        }
                    }
                }
                if (!sheet.isShowing || edit.text.toString().trim() != text) {
                    hint.text = "စာပြောင်းထားလို့ ပြန်စစ်ပါ။"
                    return@launch
                }
                if (plan == null && music == null) {
                    hint.text = if (remote) "Gemini မူကြမ်း စစ်မရပါ။ မော်ဒယ်နဲ့ API key ကို စစ်ပါ။"
                    else "အဆင့်အားလုံး မရှင်းသေးပါ။ တစ်ခုချင်းစီကို “ပြီး” နဲ့ ခွဲရေးပါ။ App ဖွင့်တာနဲ့ အခြားအလုပ်တွေကို Agent မှာ ဆက်စီစဉ်နိုင်ပါတယ်။"
                    if (!remote && model != "local") cloud.visibility = View.VISIBLE
                    if (original == null) more.visibility = View.VISIBLE
                    return@launch
                }
                sheet.dismiss()
                review(original, text, plan, music, source)
            }
        }
        body.button("အဆင့်တွေ စစ်မယ်  →", "goal_check", true) { check(false) }
        cloud = body.button("ဒီစာကို Gemini ($model) ထံပို့ပြီး စစ်မယ်", "goal_cloud") { check(true) }
        more = body.button("Agent အလုပ်မူကြမ်း ဆက်ရေးမယ်", "goal_agent") {
            sheet.dismiss()
            handoff(edit.text.toString().trim())
        }
        cloud.visibility = View.GONE
        more.visibility = View.GONE
        body.note("နမူနာကို နှိပ်ပြီး ပြင်ရေးပါ", true)
        val examples = mutableListOf("နေ့တိုင်း မနက် ၇ နာရီမှာ ဘက်ထရီနဲ့ Wi-Fi စစ်ပေး",
            "ဘက်ထရီ ၃၀% အောက်ရင် အသံ ၂၀% ထားပြီး နေရာလွတ်စစ်ပေး", "အသံ ၃၀% ထားပြီး အာရုံစိုက် ၂၅ မိနစ်")
        if (original == null) examples.add("ည ၁၀ နာရီမှာ သီချင်းဖွင့်ပြီး ၁၅ မိနစ်နေရင် ပိတ်ပေး")
        examples.forEachIndexed { i, example ->
            body.button(example, "goal_example_$i") { edit.setText(example); edit.setSelection(example.length) }
        }
        sheet.setOnDismissListener { job?.cancel() }
        sheet.show()
    }

    private fun review(old: RoutineItem?, text: String, plan: GoalPlan.Draft?, music: TimedMusic.Plan?, source: String) {
        val body = column()
        val sheet = dialog("အဆင့်တွေ ပြန်စစ်ပါ", body)
        body.note(text)
        body.note(source, true)
        val player = music?.let { TimedMusic.item(host, it) }
        body.note(plan?.describe() ?: "1    ${player?.musicQuery} ဖွင့်မယ်\n2    ${music?.minutes} မိနစ်ကြာရင် ရပ်မယ်", true).tag = "goal_preview"
        body.note("စကရင်ပိတ်ချိန်မှာ နောက်ခံကနေ လုပ်ပါမယ်။ အချိန်ဇယားမှာ ရလဒ်ကို ကြည့်နိုင်ပါတယ်။")
        if (plan?.steps?.any { it.key.startsWith("set_ringer") } == true)
            body.note("ဖုန်းမြည်သံ ပြောင်းဖို့ Android ရဲ့ Do Not Disturb ခွင့် လိုနိုင်ပါတယ်။")
        val clock = music?.time ?: plan?.clock
        val now = Calendar.getInstance().apply { add(Calendar.MINUTE, 5) }
        var h = clock?.hour ?: old?.hour ?: now.get(Calendar.HOUR_OF_DAY)
        var m = clock?.minute ?: old?.minute ?: now.get(Calendar.MINUTE)
        var days = clock?.days ?: old?.repeatDays ?: RoutineTime.DAILY
        var once = if (clock != null) music?.once ?: plan!!.once else old == null || old.onceAt > 0
        var due = 0L
        val run = body.button("အခု တစ်ခါလုပ်မယ်", "goal_run", clock == null && old == null) {}
        body.note(if (old?.enabled == false) "သိမ်းရင် ပြန်ဖွင့်ပါမယ်" else "အချိန်သတ်မှတ်မယ်", true)
        val next = body.note("").apply { tag = "goal_next" }
        val time = body.button("", "goal_clock") {}
        val repeat = body.button("", "goal_repeat") {}
        fun refresh() {
            due = RoutineScheduler.nextTriggerTime(h, m, days, 0)
            next.text = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(due)) +
                if (ExactAlarmPermissionHelper.canScheduleExactAlarms(host)) "" else "\nအချိန်နောက်ကျနိုင်ပါတယ်။ Alarms & reminders ကို စစ်ပါ။"
            time.text = "အချိန်   %02d:%02d".format(h,m)
            repeat.text = if (once) "တစ်ကြိမ်" else RoutineTime.label(days)
        }
        refresh()
        time.setOnClickListener { TimePickerDialog(host, { _, hour, minute -> h = hour; m = minute; refresh() }, h, m, true).show() }
        repeat.setOnClickListener {
            val choices = listOf(RoutineTime.DAILY, RoutineTime.DAILY, RoutineTime.WEEKDAYS, RoutineTime.WEEKENDS) +
                (1..7).map { listOf(it) }
            AlertDialog.Builder(host).setItems(choices.mapIndexed { index, d ->
                if (index == 0) "တစ်ကြိမ်" else RoutineTime.label(d)
            }.toTypedArray()) { _, i -> once = i == 0; days = choices[i]; refresh() }.show()
        }
        val name = body.input("goal_name", "အမည်", old?.name ?: player?.name ?: text.take(48), 64)
        val phrase = body.input("goal_phrase", "ခေါ်ချင်တဲ့ စကားတို (မထည့်လည်း ရပါတယ်)", old?.triggerPhrase.orEmpty(), 60)
        body.note("သိမ်းထားတဲ့ အချိန်ဇယား ဖွင့်ထားစဉ် စကားတိုနဲ့လည်း ခေါ်နိုင်ပါတယ်။")
        fun item() = (player ?: RoutineItem(old?.id ?: 0, GoalPlan.TYPE, h, m,
            message = text, actionsSequence = plan!!.encode(), useLiveAgent = false)).copy(
                hour = h, minute = m, repeatDays = days, onceAt = if (once) due else 0L,
                name = name.text.toString().trim().ifBlank { text.take(48) }, triggerPhrase = phrase.text.toString().trim())
        fun result(copy: String) {
            sheet.dismiss()
            AlertDialog.Builder(host).setTitle("အလုပ်ရလဒ်").setMessage(copy).setPositiveButton(android.R.string.ok,null).show()
        }
        run.setOnClickListener {
            val current = item().copy(id = 0)
            sheet.dismiss()
            host.lifecycleScope.launch {
                val output = AutomationCommandRunner(host).run(current)
                if (!host.isFinishing && !host.isDestroyed) result(output)
            }
        }
        body.button("အချိန်ဇယား သိမ်းမယ်", "goal_save", true) {
            if (due <= System.currentTimeMillis()) {
                refresh()
                next.error = "အချိန်လွန်သွားလို့ နောက်အချိန်ကို ပြန်စစ်ပါ။"
                return@button
            }
            val entry = item()
            if (player != null) {
                result(TimedMusic.save(host, entry))
            } else {
                val stored = RoutineStorage.storeGoal(host, entry, old)
                if (stored == null) {
                    phrase.error = "စကားတို ထပ်နေခြင်း၊ စာရင်းပြည့်ခြင်း သို့မဟုတ် မူလအလုပ် ပြောင်းထားခြင်း ရှိမရှိ စစ်ပါ။"
                    return@button
                }
                RoutineScheduler.schedule(host, stored)
                val state = RoutineScheduler.currentSchedule(host, stored.id)
                result(if (state == null || state.timing == RoutineScheduler.Timing.UNSCHEDULED)
                    "သိမ်းပြီးပါပြီ။ နှိုးစက်သတ်မှတ်မရလို့ အချိန်ဇယားကို ပြန်စစ်ပါ။"
                    else "သိမ်းပြီးပါပြီ။\n${next.text}")
            }
            saved()
        }
        body.button("စာပြန်ပြင်မယ်", "goal_edit") { sheet.dismiss(); open(old, text) }
        sheet.show()
    }
}
