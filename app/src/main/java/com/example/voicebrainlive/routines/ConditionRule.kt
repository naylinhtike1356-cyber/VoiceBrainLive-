package com.example.voicebrainlive.routines

import org.json.JSONObject
import java.time.LocalDateTime
import java.util.UUID

/** All conditions must hold together. After midnight, the selected day is the start day. */
internal data class DeviceState(
    val now: LocalDateTime, val screenOn: Boolean, val plugged: Boolean?,
    val wifi: Boolean?, val battery: Int?, val messageApp: String? = null
)

internal data class ConditionRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val enabled: Boolean = true,
    val screenOn: Boolean? = null, val plugged: Boolean? = null, val wifi: Boolean? = null,
    val below: Int? = null, val messageApp: String? = null,
    val days: Int = 127, val start: Int = 0, val end: Int = 0,
    val enter: String = "", val leave: String = ""
) {
    enum class Change { ENTER, LEAVE, MESSAGE, NONE }

    fun valid(): Boolean {
        fun allowed(sequence: String) = GoalPlan.decode(sequence)?.steps?.all {
            it.key in GoalPlan.reads || it.key in setOf("set_volume", "set_focus_mode", "end_focus_mode",
                "set_ringer_vibrate", "set_ringer_normal", "set_ringer_silent")
        } == true
        return id == runCatching { UUID.fromString(id).toString() }.getOrNull() &&
            name.isNotBlank() && name.length <= 48 && days in 1..127 &&
            start in 0..1439 && end in 0..1439 && (below == null || below in 1..100) &&
            (messageApp == null || (messageApp.length in 1..160 && leave.isEmpty())) &&
            (screenOn != null || plugged != null || wifi != null || below != null ||
                messageApp != null || start != end || days != 127) &&
            allowed(enter) && (leave.isEmpty() || allowed(leave))
    }

    fun matches(s: DeviceState): Boolean {
        val minute = s.now.hour * 60 + s.now.minute
        val day = if (end < start && minute < end) s.now.minusDays(1) else s.now
        val inWindow = when {
            start == end -> true
            start < end -> minute in start until end
            else -> minute >= start || minute < end
        }
        return enabled && inWindow && days and (1 shl (day.dayOfWeek.value - 1)) != 0 &&
            (screenOn == null || screenOn == s.screenOn) &&
            (plugged == null || plugged == s.plugged) && (wifi == null || wifi == s.wifi) &&
            (below == null || s.battery != null && s.battery < below) &&
            (messageApp == null || messageApp == s.messageApp)
    }

    fun transition(s: DeviceState, active: Boolean): Change {
        if (!enabled || !valid() || (below != null && s.battery == null) ||
            (plugged != null && s.plugged == null) || (wifi != null && s.wifi == null)) return Change.NONE
        val match = matches(s)
        return when {
            messageApp != null -> if (match) Change.MESSAGE else Change.NONE
            match && !active -> Change.ENTER
            !match && active -> Change.LEAVE
            else -> Change.NONE
        }
    }

    fun encode() = JSONObject().put("id",id).put("name",name).put("enabled",enabled)
        .put("screen",screenOn).put("power",plugged).put("wifi",wifi).put("below",below)
        .put("app",messageApp).put("days",days).put("start",start).put("end",end)
        .put("enter",enter).put("leave",leave).toString()

    companion object {
        fun decode(raw: String): ConditionRule? = runCatching {
            val obj = JSONObject(raw)
            fun flag(key: String) = if (obj.has(key)) obj.getBoolean(key) else null
            ConditionRule(obj.getString("id"),obj.getString("name"),obj.getBoolean("enabled"),
                flag("screen"),flag("power"),flag("wifi"),if (obj.has("below")) obj.getInt("below") else null,
                if (obj.has("app")) obj.getString("app") else null,obj.getInt("days"),obj.getInt("start"),
                obj.getInt("end"),obj.getString("enter"),obj.getString("leave")).takeIf { it.valid() }
        }.getOrNull()
    }
}
