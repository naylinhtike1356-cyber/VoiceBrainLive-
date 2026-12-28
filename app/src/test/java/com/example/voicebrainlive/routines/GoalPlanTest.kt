package com.example.voicebrainlive.routines

import org.junit.Assert.*
import org.junit.Test

class GoalPlanTest {
    @Test fun burmeseScheduleWithTwoReads() {
        val plan = GoalPlan.parse("နေ့တိုင်း မနက် ၇ နာရီမှာ ဘက်ထရီနဲ့ Wi-Fi စစ်ပေး")!!
        assertFalse(plan.once)
        assertEquals(RoutineTime(7,0,RoutineTime.DAILY), plan.clock)
        assertEquals("get_battery_status;get_wifi_status", plan.encode())
    }

    @Test fun singleAndWeekdaySchedulesStayDistinct() {
        val once = GoalPlan.parse("at 22:30 check battery then check storage")!!
        assertEquals(RoutineTime(22,30,RoutineTime.DAILY), once.clock)
        assertTrue(once.once)
        val repeat = GoalPlan.parse("weekdays at 7am check date and time")!!
        assertEquals(RoutineTime.WEEKDAYS, repeat.clock!!.days)
        assertFalse(repeat.once)
        assertNull(GoalPlan.parse("tomorrow at 7am check battery"))
        assertNull(GoalPlan.parse("at 25:90 check wifi"))
    }

    @Test fun conditionalAndVolumeScale() {
        val text = "ဘက်ထရီ ၃၀% အောက်ရင် အသံ ၂၀% ထားပြီး နေရာလွတ်စစ်ပေး"
        assertEquals("battery_below:30;set_volume:20;storage", GoalPlan.parse(text)?.encode())
        assertNull(GoalPlan.macro(text))
        assertEquals("set_volume:30;set_focus_mode:25", GoalPlan.macro("အသံ ၂၀% ထားပြီး အာရုံစိုက် ၂၅ မိနစ်"))
        assertEquals("battery_below:30;set_volume:20;get_wifi_status",
            GoalPlan.parse("if battery below 30% set volume to 20% then check wifi")?.encode())
    }

    @Test fun learnedAliasesOnlySupplyReadSteps() {
        assertEquals("get_battery_status;get_wifi_status",
            GoalPlan.parse("pocket energy gauge then wifi") { "get_battery_status" }?.encode())
        assertNull(GoalPlan.parse("unknown") { "set_ringer_silent" })
        assertNull(GoalPlan.parse("check battery then send a message"))
        assertNull(GoalPlan.parse("do not set volume to 70"))
    }

    @Test fun modelCannotSmuggleUncheckedSteps() {
        val valid = GoalPlan.fromModel("""["get_current_date","set_volume:30"]""")
        assertEquals("get_current_date;set_volume:30", valid?.encode())
        listOf("""["get_current_time","send_sms"]""", """["volume;get_current_time"]""",
            """["set_volume:101"]""", """["battery_below:40"]""", """["volume",{}]""",
            """["get_current_date","battery_below:12","set_volume:10"]""",
            """["set_focus_mode:0"]""", """["set_volume:1:2"]""", "[]",
            List(13) { "\"volume\"" }.joinToString(",", "[", "]")).forEach {
            assertNull(it, GoalPlan.fromModel(it))
        }
    }
}
