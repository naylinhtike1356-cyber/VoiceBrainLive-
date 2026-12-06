package com.example.voicebrainlive.health

import com.example.voicebrainlive.OfflineCommandMatcher
import com.example.voicebrainlive.commands.CommandSafetyPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GarminHealthInspectorTest {

    @Test
    fun parsesMultiNodeGarminConnectAccessibilityDump() {
        val sampleGarminDump = """
            📱 [Active App: com.garmin.android.apps.connectmobile]
            [#1] My Day (TextView) [Selected] [Pos: 240,180]
            [#2] Heart Rate (TextView) [Clickable] [Pos: 240,510]
            [#3] 64 (TextView) [Pos: 240,570]
            [#4] bpm (TextView) [Pos: 310,570]
            [#5] 52 Resting (TextView) [Pos: 240,620]
            [#6] Body Battery (TextView) [Clickable] [Pos: 780,510]
            [#7] 84 (TextView) [Pos: 780,570]
            [#8] +51 Charged (TextView) [Pos: 780,620]
            [#9] Stress (TextView) [Clickable] [Pos: 240,850]
            [#10] 23 (TextView) [Pos: 240,910]
            [#11] Low (TextView) [Pos: 240,960]
            [#12] Steps (TextView) [Clickable] [Pos: 780,850]
            [#13] 9,140 (TextView) [Pos: 780,910]
            [#14] 10,000 Goal (TextView) [Pos: 780,960]
            [#15] Sleep (TextView) [Clickable] [Pos: 240,1200]
            [#16] 7h 30m (TextView) [Pos: 240,1260]
            [#17] Score 86 (TextView) [Pos: 240,1310]
            [#18] Good (TextView) [Pos: 320,1310]
        """.trimIndent()

        val metrics = GarminHealthInspector.parseScreenText(sampleGarminDump)
        assertTrue(metrics.hasAnyMetric)
        assertEquals(64, metrics.heartRate)
        assertEquals(52, metrics.restingHeartRate)
        assertEquals(84, metrics.bodyBattery)
        assertEquals(23, metrics.stressScore)
        assertEquals(9140, metrics.steps)
        assertEquals(7.5, metrics.sleepHours ?: 0.0, 0.05)
        assertEquals(86, metrics.sleepScore)
        assertEquals("Good", metrics.sleepQuality)
    }

    @Test
    fun mergesScrolledGarminCardsAcrossMultipleScreens() {
        val topScreen = GarminHealthInspector.parseScreenText(
            """
            [#1] Body Battery (TextView) [Pos: 200,300]
            [#2] 32 (TextView) [Pos: 200,350]
            [#3] Stress (TextView) [Pos: 600,300]
            [#4] 78 (TextView) [Pos: 600,350]
            """.trimIndent()
        )
        val bottomScreen = GarminHealthInspector.parseScreenText(
            """
            [#1] Calories (TextView) [Pos: 200,400]
            [#2] 480 kcal (TextView) [Pos: 200,450]
            [#3] Intensity Minutes (TextView) [Pos: 600,400]
            [#4] 45 (TextView) [Pos: 600,450]
            [#5] HRV Status (TextView) [Pos: 200,700]
            [#6] Unbalanced (TextView) [Pos: 200,750]
            [#7] Pulse Ox (TextView) [Pos: 600,700]
            [#8] 96% (TextView) [Pos: 600,750]
            """.trimIndent()
        )

        val merged = topScreen.mergeWith(bottomScreen)
        assertEquals(32, merged.bodyBattery)
        assertEquals(78, merged.stressScore)
        assertEquals(480, merged.activeCalories)
        assertEquals(45, merged.workoutMinutes)
        assertEquals("Unbalanced", merged.hrvStatus)
        assertEquals(96, merged.spo2)
    }

    @Test
    fun adviceEngineGeneratesCoachingForBodyBatteryStressAndHrv() {
        val fatigueAdvice = HealthAdviceEngine.generateGarminAwareAdvice(
            sleepHours = 5.5,
            steps = 3200,
            activeCalories = 140,
            workoutMinutes = 0,
            avgHeartRate = 78,
            bodyBattery = 28,
            stressScore = 81,
            sleepScore = 54,
            restingHeartRate = 82,
            hrvStatus = "Unbalanced",
            spo2 = 92
        )

        assertTrue(fatigueAdvice.contains("Body Battery"))
        assertTrue(fatigueAdvice.contains("28/100"))
        assertTrue(fatigueAdvice.contains("Stress"))
        assertTrue(fatigueAdvice.contains("HRV Status"))
        assertTrue(fatigueAdvice.contains("Pulse Ox"))
    }

    @Test
    fun offlineMatcherRoutesGarminAndGerminHealthQueriesToInspector() {
        val m1 = OfflineCommandMatcher.match("Germin connect App ထဲကို ဝင်စစ်ပြီး ကျန်းမာရေးဒေတာတွေကို စစ်ဆေးပေးပါ")
        assertNotNull(m1)
        assertEquals("inspect_garmin_connect", m1!!.first)

        val m2 = OfflineCommandMatcher.match("Garmin ကျန်းမာရေး စစ်ပြီး အကြံပေးပါ")
        assertNotNull(m2)
        assertEquals("inspect_garmin_connect", m2!!.first)

        val m3 = OfflineCommandMatcher.match("Body battery ဘယ်လောက်ရှိလဲ")
        assertNotNull(m3)
        assertEquals("inspect_garmin_connect", m3!!.first)

        val openOnly = OfflineCommandMatcher.matchDirectAction("Garmin Connect ကို ဖွင့်ပေးပါ")
        assertEquals(Triple("open_app", "garmin_connect", null), openOnly)
    }

    @Test
    fun agentAndGarminCommandsAreClassifiedSafeInPolicy() {
        assertFalse(CommandSafetyPolicy.requiresConfirmation("inspect_garmin_connect"))
        assertFalse(CommandSafetyPolicy.requiresConfirmation("get_morning_brief"))
        assertFalse(CommandSafetyPolicy.requiresConfirmation("run_agent_goal"))
        assertFalse(CommandSafetyPolicy.requiresConfirmation("research_to_notion"))
    }
}
