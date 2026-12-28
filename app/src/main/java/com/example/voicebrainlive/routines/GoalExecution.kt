package com.example.voicebrainlive.routines

import android.content.Context
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.text.format.DateFormat
import android.text.format.Formatter
import java.util.Date
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object GoalExecution {
    private fun battery(c: Context) = c.getSystemService(BatteryManager::class.java)
        .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }

    fun read(c: Context, key: String): String? = when (key) {
        "get_battery_status" -> battery(c)?.let { "$it%" }
        "get_wifi_status" -> c.getSystemService(ConnectivityManager::class.java).run {
            if (getNetworkCapabilities(activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true)
                "Wi-Fi သုံးနေသည်" else "လက်ရှိကွန်ရက်က Wi-Fi မဟုတ်ပါ"
        }
        "get_current_time" -> DateFormat.getTimeFormat(c).format(Date())
        "get_current_date" -> DateFormat.getLongDateFormat(c).format(Date())
        "storage" -> Formatter.formatFileSize(c, c.filesDir.usableSpace)
        "volume" -> c.getSystemService(AudioManager::class.java).run {
            val max = getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max > 0) "${getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max}%" else null
        }
        else -> null
    }

    suspend fun execute(c: Context, sequence: String, control: suspend (String, String?) -> Boolean): String {
        val draft = GoalPlan.decode(sequence) ?: return "BLOCKED: သိမ်းထားတဲ့အဆင့်တွေ ပြန်စစ်ပါ။"
        val report = mutableListOf<String>()
        fun stop(reason: String): String = (if (report.isEmpty()) "FAILED: " else "PARTIAL: ") +
            (report + reason).joinToString("\n")
        for (step in draft.steps) {
            currentCoroutineContext().ensureActive()
            val label = step.label()
            val value = try {
                when (step.key) {
                    in GoalPlan.reads -> read(c, step.key) ?: return stop("$label မဖတ်နိုင်ပါ။")
                    "battery_below" -> {
                        val level = battery(c) ?: return stop("ဘက်ထရီ မဖတ်နိုင်ပါ။")
                        if (level >= step.amount!!) return "ဘက်ထရီ $level% · သတ်မှတ်ချက် မကိုက်လို့ ကျန်အဆင့်တွေ ကျော်ထားပါတယ်။"
                        "$level%"
                    }
                    else -> {
                        val number = if (step.key == "set_volume") step.amount!! * 150 / 100 else step.amount
                        if (!control(step.key, number?.toString())) return stop("$label · ရလဒ် မသေချာလို့ ဒီမှာ ရပ်ထားပါတယ်။")
                        "ပြီးပါပြီ"
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { return stop("$label · လုပ်ဆောင်မရပါ။") }
            report += "$label  ·  $value"
        }
        return report.joinToString("\n")
    }
}
