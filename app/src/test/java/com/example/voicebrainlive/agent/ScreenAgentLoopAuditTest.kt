package com.example.voicebrainlive.agent

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicLong

class ScreenAgentLoopAuditTest {

    @Before
    fun setUp() {
        AgentProgressBus.reset()
    }

    @Test
    fun recordsExactPhaseTimingsAcrossObserveReasonActVerify() = runBlocking {
        val fakeNanos = AtomicLong(0L)
        fun advanceMs(ms: Long) {
            fakeNanos.addAndGet(ms * 1_000_000L)
        }

        var screen = "Screen A: [#1] Settings"
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                when (cmd) {
                    "read_screen_contents" -> {
                        advanceMs(12)
                        screen
                    }
                    "click_text" -> {
                        advanceMs(45)
                        screen = "Screen B: Wi-Fi ON"
                        "Clicked Settings"
                    }
                    else -> ""
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L,
            elapsedNanos = { fakeNanos.get() }
        )

        val outcome = engine.runIterativeScreenLoop("Open Settings") { _, dump, _, _ ->
            advanceMs(18)
            if (dump.contains("Screen B")) {
                AutonomousAgentEngine.AgentLoopDecision.Finish("Settings opened")
            } else {
                AutonomousAgentEngine.AgentLoopDecision.Act("Tap Settings", "click_text", target = "Settings")
            }
        }

        assertTrue(outcome.success)
        val audit = outcome.audit
        assertNotNull(audit)
        assertEquals(ScreenLoopFailureCode.NONE, audit!!.failureCode)
        assertEquals(1, audit.stepCount)

        val step = audit.steps.single()
        assertEquals(12L, step.observeMs)
        assertEquals(18L, step.reasonMs)
        assertEquals(45L, step.actMs)
        assertEquals(12L, step.verifyMs)
        assertEquals(87L, step.totalStepMs)
        assertTrue(step.screenChanged)
        assertEquals(ScreenLoopFailureCode.NONE, step.failureCode)
        // Loop also did a final Observe (12ms) + Reason (18ms) to decide Finish -> 87 + 30 = 117ms
        assertEquals(117L, audit.totalLoopMs)
    }

    @Test
    fun detectsAccessibilityOffImmediately() = runBlocking {
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                if (cmd == "read_screen_contents") {
                    "အသံထိန်းချုပ်မှု လုပ်ဆောင်ချက်ကို သုံးနိုင်ရန် ဖုန်း Settings > Accessibility တွင် Voice Brain - Voice Access Service ကို ဖွင့်ပေးပါ။"
                } else ""
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runIterativeScreenLoop("Tap Next") { _, _, _, _ ->
            AutonomousAgentEngine.AgentLoopDecision.Finish("unreachable")
        }

        assertFalse(outcome.success)
        assertEquals(ScreenLoopFailureCode.ACCESSIBILITY_OFF, outcome.audit?.failureCode)
        assertEquals(0, outcome.audit?.stepCount)
    }

    @Test
    fun detectsSafetyBlockedUiAction() = runBlocking {
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                when (cmd) {
                    "read_screen_contents" -> "[#1] Next"
                    "click_text" -> "BLOCKED: Exact target, destination or scope မရှင်းလင်းပါ။"
                    else -> ""
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runIterativeScreenLoop("Tap Next") { _, _, _, _ ->
            AutonomousAgentEngine.AgentLoopDecision.Act("Tap Next", "click_text", target = "Next")
        }

        assertFalse(outcome.success)
        assertEquals(ScreenLoopFailureCode.SAFETY_BLOCKED, outcome.audit?.failureCode)
        assertEquals(1, outcome.audit?.stepCount)
        assertEquals(AgentProgressBus.StepStatus.BLOCKED, AgentProgressBus.state.value.steps.single().status)
    }

    @Test
    fun detectsBurmeseTargetNotFoundAndAbortsStuckLoop() = runBlocking {
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, target, _ ->
                when (cmd) {
                    "read_screen_contents" -> "[#1] Home\n[#2] Back"
                    "click_text" -> "စခရင်ပေါ်တွင် \"$target\" ကို တိုက်ရိုက် ရှာမတွေ့ပါ။ စခရင်ပေါ်ရှိ လက်ရှိအရာများ:\n[#1] Home"
                    else -> ""
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runIterativeScreenLoop("Tap Missing") { _, _, _, _ ->
            AutonomousAgentEngine.AgentLoopDecision.Act("Tap MissingButton", "click_text", target = "MissingButton")
        }

        assertFalse(outcome.success)
        val audit = outcome.audit!!
        assertEquals(ScreenLoopFailureCode.STUCK_LOOP, audit.failureCode)
        assertEquals(2, audit.stepCount)
        assertEquals(ScreenLoopFailureCode.TARGET_NOT_FOUND, audit.steps[0].failureCode)
        assertEquals(ScreenLoopFailureCode.STUCK_LOOP, audit.steps[1].failureCode)
        assertTrue(audit.steps.all { !it.screenChanged })
        assertEquals(AgentProgressBus.AgentPhase.FAILED, AgentProgressBus.state.value.phase)
    }

    @Test
    fun measuresRealWallClockBaselineWithDefaultSettleDelay() = runBlocking {
        var screen = "Page 1"
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                when (cmd) {
                    "read_screen_contents" -> {
                        delay(5)
                        screen
                    }
                    "click_text" -> {
                        delay(15)
                        screen = "Page 2"
                        "Clicked Next"
                    }
                    else -> ""
                }
            },
            publishProgress = false,
            stepDelayMillis = 350L
        )

        val outcome = engine.runIterativeScreenLoop("Benchmark 1-step") { _, dump, _, _ ->
            if (dump == "Page 2") {
                AutonomousAgentEngine.AgentLoopDecision.Finish("Done")
            } else {
                AutonomousAgentEngine.AgentLoopDecision.Act("Next", "click_text", target = "Next")
            }
        }

        assertTrue(outcome.success)
        val audit = outcome.audit!!
        println("AUDIT_BENCHMARK totalLoopMs=${audit.totalLoopMs} step0TotalMs=${audit.steps[0].totalStepMs} observeMs=${audit.steps[0].observeMs} actMs=${audit.steps[0].actMs} verifyMs=${audit.steps[0].verifyMs}")
        assertTrue("Expected default 350ms settle delay inside totalLoopMs (${audit.totalLoopMs})", audit.totalLoopMs >= 350L)
    }
}
