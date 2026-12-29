package com.example.voicebrainlive.routines

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.*
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.example.voicebrainlive.messenger.UnifiedNotificationListenerService
import com.example.voicebrainlive.usecases.AutomationCommandRunner
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Only the editor writes rules. Events supply device state and never contribute executable text. */
internal object ConditionStore {
    private fun prefs(c: Context) = c.getSharedPreferences("local_conditions_v1", Context.MODE_PRIVATE)
    fun rules(c: Context) = prefs(c).all.filterKeys { it.startsWith("rule_") }.values
        .mapNotNull { (it as? String)?.let(ConditionRule::decode) }.sortedBy { it.name }
    fun report(c: Context, id: String) = prefs(c).getString("report_"+id,null)
    fun active(c: Context, id: String) = prefs(c).getBoolean("active_"+id,false)
    @Synchronized fun save(c: Context, old: ConditionRule?, next: ConditionRule?): Boolean {
        val id = old?.id ?: next?.id ?: return false
        val all = rules(c)
        if (all.find { it.id == id } != old || (old == null && all.size >= 24)) return false
        if (next != null && (!next.valid() || next.id != id ||
                all.any { it.id != id && it.name.equals(next.name,true) })) return false
        val edit = prefs(c).edit().putString("rule_"+id,next?.encode()).remove("active_"+id)
        if (next == null || old?.copy(enabled=next.enabled) != next) edit.remove("report_"+id)
        return edit.commit()
    }

    @Synchronized fun claim(c: Context, rule: ConditionRule, state: DeviceState): ConditionRule.Change {
        val p = prefs(c)
        if (p.getString("rule_"+rule.id,null)?.let(ConditionRule::decode) != rule) return ConditionRule.Change.NONE
        val key = "active_"+rule.id
        val change = rule.transition(state,p.getBoolean(key,false))
        if (change == ConditionRule.Change.NONE) return change
        val edit = p.edit().putBoolean(key,change == ConditionRule.Change.ENTER)
        if (change == ConditionRule.Change.MESSAGE) {
            val stamp = "last_"+rule.id
            val now = System.currentTimeMillis()
            if (now - p.getLong(stamp,0) < 60_000L) return ConditionRule.Change.NONE
            edit.putLong(stamp,now)
        }
        return if (edit.commit()) change else ConditionRule.Change.NONE
    }
    @Synchronized fun record(c: Context, rule: ConditionRule, result: String) {
        if (rules(c).contains(rule)) prefs(c).edit().putString("report_"+rule.id,
            LocalDateTime.now().format(DateTimeFormatter.ofPattern("MM/dd HH:mm"))+"  ·  "+result.take(600)).apply()
    }
}

internal class ConditionMonitor(private val host: UnifiedNotificationListenerService) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = Channel<DeviceState>(32)
    private val network = host.getSystemService(ConnectivityManager::class.java)
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            signal()
            if (intent.action in setOf(Intent.ACTION_TIME_CHANGED,Intent.ACTION_TIMEZONE_CHANGED)) schedule()
        }
    }
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { signal() }
        override fun onLost(network: Network) { signal() }
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { signal() }
    }
    private val runner by lazy { AutomationCommandRunner(host.applicationContext) }
    fun start() {
        scope.launch {
            for (state in events) {
                try {
                    for (rule in ConditionStore.rules(host)) {
                        ensureActive()
                        val change = ConditionStore.claim(host,rule,state)
                        if (change == ConditionRule.Change.NONE) continue
                        val exiting = change == ConditionRule.Change.LEAVE
                        val steps = if (exiting) rule.leave else rule.enter
                        if (steps.isEmpty()) continue
                        val item = RoutineStorage.RoutineItem(0,GoalPlan.TYPE,0,0,actionsSequence=steps,useLiveAgent=false)
                        val result = try { runner.run(item) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { "လုပ်ဆောင်မရပါ။" }
                        ConditionStore.record(host,rule,(if (exiting) "ပြီးချိန်" else "စချိန်")+"\n"+result)
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { android.util.Log.w("ConditionMonitor","Device state unavailable") }
            }
        }
        val filter = IntentFilter().apply {
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        ContextCompat.registerReceiver(host,receiver,filter,ContextCompat.RECEIVER_NOT_EXPORTED)
        runCatching { network.registerDefaultNetworkCallback(callback) }
        signal()
        schedule()
    }

    fun stop() {
        scope.cancel()
        events.close()
        runCatching { host.unregisterReceiver(receiver) }
        runCatching { network.unregisterNetworkCallback(callback) }
        host.getSystemService(AlarmManager::class.java).cancel(tick())
    }

    fun signal(messageApp: String? = null) {
        if (!scope.isActive) return
        runCatching { events.trySend(snapshot(host).copy(messageApp=messageApp)) }
    }
    private fun tick() = PendingIntent.getBroadcast(host,0,Intent(host,ConditionBoundary::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun schedule() {
        val now = LocalDateTime.now()
        val minute = now.hour*60 + now.minute
        val alarm = host.getSystemService(AlarmManager::class.java)
        val next = ConditionStore.rules(host).filter { it.enabled && it.messageApp == null }
            .flatMap { if (it.start != it.end) listOf(it.start,it.end) else if (it.days != 127) listOf(0) else emptyList() }
            .map { if (it <= minute) it + 1440 else it }.minOrNull() ?: return
        val due = now.toLocalDate().atStartOfDay().plusMinutes(next.toLong())
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        runCatching {
            if (ExactAlarmPermissionHelper.canScheduleExactAlarms(host))
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,due,tick())
            else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,due,tick())
        }.onFailure { android.util.Log.w("ConditionMonitor","Time boundary unavailable") }
    }

    companion object {
        fun snapshot(c: Context): DeviceState {
            val battery = c.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL,-1) ?: -1
            val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE,-1) ?: -1
            val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED,-1)?.takeIf { it >= 0 }
            val manager = c.getSystemService(ConnectivityManager::class.java)
            val wifi = runCatching {
                val active = manager.activeNetwork
                if (active == null) false else manager.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }.getOrNull()
            return DeviceState(LocalDateTime.now(),c.getSystemService(PowerManager::class.java).isInteractive,
                plugged?.let { it != 0 },wifi,if (scale > 0 && level in 0..scale) level*100/scale else null,
                saving=c.getSystemService(PowerManager::class.java).isPowerSaveMode)
        }
    }
}

class ConditionBoundary : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        UnifiedNotificationListenerService.instance?.conditions?.let { it.signal(); it.schedule() }
    }
}
