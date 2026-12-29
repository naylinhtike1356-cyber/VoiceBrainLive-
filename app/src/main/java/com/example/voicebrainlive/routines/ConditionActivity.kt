package com.example.voicebrainlive.routines

import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.example.voicebrainlive.R
import com.example.voicebrainlive.SettingsActivity
import com.example.voicebrainlive.agent.connected.ConnectedUi
import com.example.voicebrainlive.messenger.UnifiedNotificationListenerService as Listener
import java.util.Locale

/** Explicitly reviewed local device rules. Editing and preview never dispatch actions. */
class ConditionActivity : AppCompatActivity() {
    private lateinit var body: LinearLayout
    private var editing = false
    private fun dp(n:Int) = ConnectedUi.dp(this,n)
    private fun LinearLayout.note(copy:String, title:Boolean=false) {
        addView(ConnectedUi.text(this@ConditionActivity,copy,if (title) 17f else 14f).apply {
            if (title) {
                setTypeface(null,Typeface.BOLD)
                background=null
                setPadding(0,ConnectedUi.dp(context,8),0,ConnectedUi.dp(context,8))
            }
        })
    }
    private fun LinearLayout.action(label:String,key:String,click:()->Unit) =
        ConnectedUi.button(this@ConditionActivity,label,key,click).also {
            addView(it)
        }
    private fun LinearLayout.card():LinearLayout = LinearLayout(this@ConditionActivity).also {
        it.orientation=LinearLayout.VERTICAL
        it.setBackgroundResource(R.drawable.bg_automation_panel)
        it.setPadding(dp(14),dp(10),dp(14),dp(12))
        addView(it,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(12) })
    }
    private fun clock(min:Int) = "%02d:%02d".format(Locale.ROOT,min/60,min%60)
    private val week = listOf("တနင်္လာ","အင်္ဂါ","ဗုဒ္ဓဟူး","ကြာသပတေး","သောကြာ","စနေ","တနင်္ဂနွေ")
    private fun days(mask:Int) = when(mask) {
        127 -> "နေ့တိုင်း"
        31 -> "တနင်္လာ – သောကြာ"
        96 -> "စနေ၊ တနင်္ဂနွေ"
        else -> week.filterIndexed { i,_ -> mask and (1 shl i) != 0 }.joinToString("၊ ")
    }
    private fun appName(pkg:String) = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg,0)).toString()
    }.getOrDefault(pkg)
    private fun summary(r:ConditionRule) = buildList {
        add(days(r.days) + if (r.start==r.end) " • တစ်နေ့လုံး" else " • "+clock(r.start)+" – "+clock(r.end))
        r.screenOn?.let { add(if(it) "စကရင်ဖွင့်ထား" else "စကရင်ပိတ်ထား") }
        r.plugged?.let { add(if(it) "အားသွင်းကြိုးတပ်ထား" else "အားသွင်းကြိုးဖြုတ်ထား") }
        r.wifi?.let { add(if(it) "Wi-Fi သုံးနေ" else "Wi-Fi မသုံးပါ") }
        r.saving?.let { add(if (it) "အားချွေတာနေသည်" else "အားချွေတာမှု ပိတ်ထားသည်") }
        r.atLeast?.let { add("ဘက်ထရီ $it% နှင့်အထက်") }
        r.below?.let { add("ဘက်ထရီ $it% အောက်") }
        r.messageApp?.let { add(appName(it)+" မှ စာဝင်ချိန်") }
    }.joinToString("  •  ")
    private fun plan(s:String) = GoalPlan.decode(s)?.describe() ?: "မသတ်မှတ်ရသေးပါ"
    private fun preview(r:ConditionRule) = summary(r)+"\n\nလုပ်ဆောင်ရန်\n"+plan(r.enter)+
        if(r.leave.isEmpty()) "" else "\n\nအခြေအနေပြီးလျှင်\n"+plan(r.leave)

    override fun onCreate(savedInstanceState:Bundle?) {
        ConnectedUi.theme(this)
        super.onCreate(savedInstanceState)
        body=ConnectedUi.page(this,"အခြေအနေအလိုက် အလုပ်များ")
    }
    override fun onResume() {
        super.onResume()
        if (!editing) listRules()
    }
    private fun commit(old:ConditionRule?,next:ConditionRule?) {
        if (!ConditionStore.save(this,old,next)) {
            Toast.makeText(this,"အမည်ထပ်နေခြင်း၊ စာရင်း ၂၄ ခု ပြည့်ခြင်း သို့မဟုတ် မူလအလုပ် ပြောင်းထားခြင်း ရှိမရှိ စစ်ပါ။",Toast.LENGTH_LONG).show()
            return
        }
        Listener.instance?.refreshConditions()
        listRules()
    }
    private fun listRules() {
        editing=false
        body.removeAllViews()
        val service = Listener.instance
        val all = ConditionStore.rules(this)
        body.action("＋   အလုပ်အသစ် သတ်မှတ်မယ်","condition_new") { edit(null,ConditionRule()) }
        if (service==null) {
            body.note("နောက်ခံစစ်ဆေးဖို့ Notification access ဖွင့်ထားရပါမယ်။ လောလောဆယ် ချိတ်ဆက်မထားပါ။")
            body.action("ဖတ်ခွင့် စစ်မယ်","condition_access") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        } else body.note("ချိတ်ဆက်ထားသည်   •   ဖွင့်ထားတဲ့အလုပ် ${all.count { it.enabled }} ခု")
        if (!ExactAlarmPermissionHelper.canScheduleExactAlarms(this)) {
            body.action("အချိန်နောက်ကျနိုင်သည် • နှိုးစက်ခွင့် စစ်မယ်","condition_alarm") {
                startActivity(ExactAlarmPermissionHelper.openExactAlarmSettings(this))
            }
        }
        for (r in all) with(body.card()) {
            val active=ConditionStore.active(this@ConditionActivity,r.id)
            note(r.name+"   ·   "+when { !r.enabled -> "ပိတ်ထားသည်"; active -> "ကိုက်ညီနေသည်"; else -> "စောင့်နေသည်" },true)
            note(preview(r))
            ConditionStore.report(this@ConditionActivity,r.id)?.let { note("နောက်ဆုံးရလဒ် • $it") }
            action("ပြင်ဆင်မယ်","condition_edit") { edit(r,r) }
            action("မိတ္တူယူပြီး ပြင်မယ်","condition_copy") {
                edit(null,r.copy(id=java.util.UUID.randomUUID().toString(),name=r.name.take(38)+" (၂)",enabled=true))
            }
            action(if(r.enabled) "ခဏပိတ်မယ်" else "ပြန်ဖွင့်မယ်","condition_toggle") {
                commit(r,r.copy(enabled=!r.enabled))
            }
            action("ဖျက်မယ်","condition_delete") {
                AlertDialog.Builder(this@ConditionActivity).setTitle(r.name).setMessage("ဒီအလုပ်ကို ဖျက်မလား။")
                    .setPositiveButton("ဖျက်မယ်") { _,_ -> commit(r,null) }.setNegativeButton("မဖျက်ပါ",null).show()
            }
        }
        with(body.card()) {
            note("နမူနာကနေ စမယ်",true)
            note("ကိုယ်နဲ့ကိုက်အောင် ပြင်ပြီး စစ်ဆေးသိမ်းမှသာ အလုပ်လုပ်ပါမယ်။")
            listOf(
                ConditionRule(name="ညအိပ်ချိန်",screenOn=false,plugged=true,start=1320,end=360,
                    enter="set_volume:15;get_battery_status",leave="set_volume:40"),
                ConditionRule(name="အလုပ်ချိန်",days=31,start=540,end=1020,wifi=true,
                    enter="set_ringer_vibrate;get_current_time",leave="set_ringer_normal"),
                ConditionRule(name="စာလေ့လာချိန်",days=31,start=1140,end=1185,
                    enter="set_focus_mode:45;set_volume:20",leave="end_focus_mode"),
                ConditionRule(name="အားပြည့်ခါနီး",plugged=true,atLeast=85,enter="get_battery_status"),
                ConditionRule(name="အားနည်းချိန်",below=20,plugged=false,enter="get_battery_status;set_volume:25")
            ).forEach { r -> action(r.name,"condition_template") { edit(null,r) } }
        }
        body.action("ရလဒ် ပြန်ကြည့်မယ်","condition_refresh") { listRules() }
        (body.parent as ScrollView).scrollTo(0,0)
    }

    private fun edit(old:ConditionRule?,initial:ConditionRule) {
        editing=true
        body.removeAllViews()
        var r=initial
        val name=ConnectedUi.input(this,"အလုပ်အမည်","condition_name",48).apply { setText(r.name) }
        body.addView(name)
        val conditions=body.card()
        val actions=body.card()
        val ending=body.card()
        fun choose(title:String,items:List<String>,selected:(Int)->Unit) {
            AlertDialog.Builder(this).setTitle(title).setItems(items.toTypedArray()){ _,i -> selected(i) }.show()
        }
        fun number(title:String,initial:Int,range:IntRange,save:(Int)->Unit) {
            val field=ConnectedUi.input(this,"$range","condition_value",4).apply {
                inputType=android.text.InputType.TYPE_CLASS_NUMBER
                setText(initial.toString())
                selectAll()
            }
            val dialog=AlertDialog.Builder(this).setTitle(title).setView(field)
                .setPositiveButton("သတ်မှတ်မယ်",null).setNegativeButton("ပြန်သွားမယ်",null).show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n=ModeValues.number(field.text.toString(),range)
                if (n==null) field.error="${range.first} မှ ${range.last} အတွင်း ထည့်ပါ"
                else { dialog.dismiss(); save(n) }
            }
        }
        fun render() {
            conditions.removeAllViews()
            actions.removeAllViews()
            ending.removeAllViews()
            fun flag(title:String,key:String,current:Boolean?,yes:String,no:String,apply:(Boolean?)->Unit) {
                val labels=listOf("မစစ်ပါ",yes,no)
                val values=listOf(null,true,false)
                conditions.action(title+"   ·   "+labels[values.indexOf(current)],key) {
                    choose(title,labels) { apply(values[it]); render() }
                }
            }
            with(conditions) {
                note("၁   ဘယ်အချိန်မှာ လုပ်မလဲ",true)
                note("ရွေးထားသမျှ အားလုံးကိုက်ညီမှ စပါမယ်။")
                flag("စကရင်","condition_screen",r.screenOn,"ဖွင့်ထား","ပိတ်ထား") { r=r.copy(screenOn=it) }
                flag("အားသွင်းခြင်း","condition_power",r.plugged,"တပ်ထား","ဖြုတ်ထား") { r=r.copy(plugged=it) }
                flag("Wi-Fi","condition_wifi",r.wifi,"သုံးနေသည်","မသုံးပါ") { r=r.copy(wifi=it) }
                flag("အားချွေတာမုဒ်","condition_saving",r.saving,"ဖွင့်ထား","ပိတ်ထား") { r=r.copy(saving=it) }
                action("ဘက်ထရီ   ·   "+(r.below?.let { "$it% အောက်" } ?: "အပေါ်ကန့်သတ်ချက် မရှိ"),"condition_battery") {
                    number("ရာခိုင်နှုန်းအောက် • 0 ဆိုရင် ဖြုတ်မယ်",r.below ?: 0,0..100) {
                        r=r.copy(below=it.takeIf { n -> n>0 }); render()
                    }
                }
                action("ဘက်ထရီ   ·   "+(r.atLeast?.let { "$it% နှင့်အထက်" } ?: "အောက်ကန့်သတ်ချက် မရှိ"),"condition_minimum") {
                    number("ရာခိုင်နှုန်းနှင့်အထက် • 0 ဆိုရင် ဖြုတ်မယ်",r.atLeast ?: 0,0..100) {
                        r=r.copy(atLeast=it.takeIf { n -> n>0 }); render()
                    }
                }
                action("စာဝင်ချိန်   ·   "+(r.messageApp?.let(::appName) ?: "မစစ်ပါ"),"condition_message") {
                    val apps=SettingsActivity.getSelectedNotificationApps(this@ConditionActivity).intersect(Listener.MESSAGING_PKGS).sorted()
                    choose("ဖတ်ခွင့်ပေးထားတဲ့ စာပို့ App",listOf("မစစ်ပါ")+apps.map(::appName)+"Settings မှာ App ရွေးမယ်") {
                        if (it>apps.size) startActivity(Intent(this@ConditionActivity,SettingsActivity::class.java))
                        else { r=r.copy(messageApp=apps.getOrNull(it-1),leave=if(it>0) "" else r.leave); render() }
                    }
                }
                action(days(r.days),"condition_days") {
                    val picked=BooleanArray(7){r.days and (1 shl it)!=0}
                    AlertDialog.Builder(this@ConditionActivity).setTitle("နေ့ရက်").setMultiChoiceItems(week.toTypedArray(),picked) { _,i,v -> picked[i]=v }
                        .setPositiveButton("ရွေးမယ်"){ _,_ ->
                            val mask=picked.indices.filter { picked[it] }.sumOf { 1 shl it }
                            if (mask>0) r=r.copy(days=mask)
                            render()
                        }.show()
                }
                action(if (r.start==r.end) "တစ်နေ့လုံး   ·   အချိန်ရွေးမယ်" else clock(r.start)+" – "+clock(r.end),"condition_clock") {
                    TimePickerDialog(this@ConditionActivity,{ _,h,m ->
                        TimePickerDialog(this@ConditionActivity,{ _,eh,em ->
                            r=r.copy(start=60*h+m,end=60*eh+em); render()
                        },r.end/60,r.end%60,true).apply { setTitle("ပြီးချိန်"); show() }
                    },r.start/60,r.start%60,true).apply { setTitle("စချိန်"); show() }
                }
                val length=ModeValues.duration(r.start,r.end)
                action("ကြာချိန်   ·   "+if(length==0) "မိနစ်နဲ့ သတ်မှတ်မယ်" else "$length မိနစ်","condition_length") {
                    TimePickerDialog(this@ConditionActivity,{ _,h,m ->
                        number("ကြာချိန် • မိနစ်",length.takeIf { it>0 } ?: 30,1..1439) {
                            val start=60*h+m
                            r=r.copy(start=start,end=ModeValues.end(start,it)); render()
                        }
                    },r.start/60,r.start%60,true).apply { setTitle("စချိန်"); show() }
                }
                if(r.start!=r.end) action("တစ်နေ့လုံး ပြန်ထားမယ်","condition_reset_time"){r=r.copy(start=0,end=0);render()}
            }
            fun steps(panel:LinearLayout,heading:String,sequence:String,change:(String)->Unit) {
                panel.note(heading,true)
                val selected=sequence.split(';').filter(String::isNotBlank)
                selected.forEachIndexed { index, token ->
                    val key=token.substringBefore(':')
                    val amount=token.substringAfter(':',"").toIntOrNull()
                    panel.action("${index+1}   "+GoalPlan.decode(token)?.steps?.firstOrNull()?.label().orEmpty()+"   ›","condition_step_$index") {
                        val choices=buildList {
                            if(amount!=null) add("တန်ဖိုးပြင်မယ်")
                            if(index>0) add("အပေါ်ရွှေ့မယ်")
                            if(index<selected.lastIndex) add("အောက်ရွှေ့မယ်")
                            add("ဖြုတ်မယ်")
                        }
                        choose("အဆင့် ${index+1}",choices) { which ->
                            val list=selected.toMutableList()
                            fun save(){change(list.joinToString(";"));render()}
                            when(choices[which]) {
                                "တန်ဖိုးပြင်မယ်" -> {
                                    val focus=key=="set_focus_mode"
                                    number(if(focus) "အာရုံစိုက်ချိန် • မိနစ်" else "မီဒီယာအသံ %",amount!!,if(focus) 1..180 else 0..100) {
                                        list[index]="$key:$it";save()
                                    }
                                }
                                "ဖြုတ်မယ်" -> {list.removeAt(index);save()}
                                else -> {java.util.Collections.swap(list,index,index+if(choices[which]=="အပေါ်ရွှေ့မယ်") -1 else 1);save()}
                            }
                        }
                    }
                }
                if (selected.size < com.example.voicebrainlive.commands.AutomationCommandValidator.MAX_STEPS) {
                    panel.action("＋   အဆင့်ထည့်မယ်","condition_add") {
                        val keys=GoalPlan.labels.keys.filter { it!="battery_below" }
                        choose("လုပ်ဆောင်ချက်",keys.map { GoalPlan.labels.getValue(it) }) { i ->
                            val key=keys[i]
                            fun add(token:String) { change((selected+token).joinToString(";")); render() }
                            when (key) {
                                "set_volume" -> number("မီဒီယာအသံ %",40,0..100) { add("set_volume:$it") }
                                "set_focus_mode" -> number("အာရုံစိုက်ချိန် • မိနစ်",25,1..180) { add("set_focus_mode:$it") }
                                else -> add(key)
                            }
                        }
                    }
                }
                if(selected.isNotEmpty()) panel.action("နောက်ဆုံးအဆင့် ဖြုတ်မယ်","condition_remove") {
                    change(selected.dropLast(1).joinToString(";")); render()
                }
            }
            steps(actions,"၂   ဘာလုပ်မလဲ",r.enter){r=r.copy(enter=it)}
            if (r.messageApp==null) {
                steps(ending,"၃   အခြေအနေပြီးရင် (ရွေးချယ်နိုင်)",r.leave){r=r.copy(leave=it)}
                ending.note("မထည့်ရင် လက်ရှိအတိုင်း ထားပါမယ်။ အလုပ်ကို ကိုယ်တိုင်ပိတ်ရင် ဒီအဆင့် မလုပ်ပါ။")
            } else ending.note("စာဝင်ရင် တစ်မိနစ်မှာ တစ်ကြိမ်အထိ လုပ်ပါမယ်။ စာသားကို ဒီအလုပ်မှာ မသုံးပါ။")
        }
        render()
        body.action("စစ်ဆေးပြီး သိမ်းမယ်","condition_review") {
            r=r.copy(name=name.text.toString().trim())
            if ((r.atLeast ?: 0) >= (r.below ?: 101)) {
                Toast.makeText(this,"ဘက်ထရီ အနိမ့်ဆုံးက အမြင့်ဆုံးထက် နည်းရပါမယ်။",Toast.LENGTH_LONG).show()
                return@action
            }
            if (!r.valid()) {
                Toast.makeText(this,"အမည်၊ အခြေအနေတစ်ခုနဲ့ လုပ်ဆောင်ချက် ထည့်ပါ။",Toast.LENGTH_LONG).show()
                return@action
            }
            val matches=r.matches(ConditionMonitor.snapshot(this))
            val info=when {
                !r.enabled -> "လောလောဆယ် ပိတ်ထားပါတယ်။"
                Listener.instance==null -> "Notification access ရမှ အလုပ်လုပ်ပါမယ်။"
                matches -> "ယခုကိုက်ညီနေပါတယ်။ သိမ်းတာနဲ့ စလုပ်ပါမယ်။"
                else -> "သတ်မှတ်ချက်ကိုက်ညီချိန် စလုပ်ပါမယ်။"
            }
            AlertDialog.Builder(this).setTitle(r.name).setMessage(preview(r)+"\n\n"+info)
                .setPositiveButton("သိမ်းမယ်"){ _,_ -> commit(old,r) }.setNegativeButton("ပြန်ပြင်မယ်",null).show()
        }
        body.action("မသိမ်းဘဲ ပြန်သွားမယ်","condition_cancel") { listRules() }
        (body.parent as ScrollView).scrollTo(0,0)
    }
}
