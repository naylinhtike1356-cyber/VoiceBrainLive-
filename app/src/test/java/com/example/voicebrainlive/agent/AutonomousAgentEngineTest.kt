package com.example.voicebrainlive.agent

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AutonomousAgentEngineTest {

    @Before
    fun setUp() {
        AgentProgressBus.reset()
    }

    @Test
    fun morningBriefAggregatesToolsAndPublishesCompletedState() = runBlocking {
        val called = mutableListOf<String>()
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                called += cmd
                when (cmd) {
                    "get_weather" -> "28°C Sunny"
                    "get_calendar_events" -> "10:00 Design Review"
                    "list_reminders" -> "Buy coffee"
                    "get_health_summary" -> "6,200 steps"
                    else -> ""
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runMorningBrief()
        assertTrue(outcome.success)
        assertEquals(listOf("get_weather", "get_calendar_events", "list_reminders", "get_health_summary"), called)
        assertTrue(outcome.summary.contains("28°C Sunny"))
        assertTrue(outcome.summary.contains("Design Review"))
        assertEquals(AgentProgressBus.AgentPhase.COMPLETED, AgentProgressBus.state.value.phase)
        assertTrue(AgentProgressBus.state.value.steps.all { it.status == AgentProgressBus.StepStatus.DONE })
    }

    @Test
    fun researchToNotionFallsBackToLocalNoteWhenNotionTokenMissing() = runBlocking {
        val calls = mutableListOf<String>()
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, target, _ ->
                calls += "$cmd:$target"
                when (cmd) {
                    "search_news" -> "AI agents advance rapidly in 2026."
                    "send_to_notion" -> "Notion Token မထည့်ရသေးပါ"
                    "save_note" -> "Saved locally"
                    else -> ""
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runResearchToNotion("AI technology news")
        assertTrue(outcome.success)
        assertTrue(calls.any { it.startsWith("search_news:") })
        assertTrue(calls.any { it.startsWith("send_to_notion:") })
        assertTrue(calls.any { it.startsWith("save_note:") })
    }

    @Test
    fun blockedApprovalStopsAutonomousContinuation() = runBlocking {
        val executed = mutableListOf<String>()
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                executed += cmd
                if (cmd == "send_sms") "NEEDS_APPROVAL: approval required" else "ok"
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runGoal("Custom", "get_current_time ; send_sms:Mom:Hi ; turn_on_flashlight")
        assertFalse(outcome.success)
        assertEquals(listOf("get_current_time", "send_sms"), executed)
        assertEquals(AgentProgressBus.AgentPhase.FAILED, AgentProgressBus.state.value.phase)
    }

    @Test
    fun explicitStepsBoundedToMaxSteps() = runBlocking {
        val executed = mutableListOf<String>()
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                executed += cmd
                "done"
            },
            publishProgress = false,
            stepDelayMillis = 0L
        )

        val tenSteps = (1..10).joinToString(" ; ") { "get_current_time" }
        val outcome = engine.runGoal("Ten step cap", tenSteps)
        assertTrue(outcome.success)
        assertEquals(AutonomousAgentEngine.MAX_STEPS, executed.size)
    }

    @Test
    fun cancelHaltsBeforeNextStep() = runBlocking {
        val executed = mutableListOf<String>()
        lateinit var engine: AutonomousAgentEngine
        engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                executed += cmd
                engine.cancel()
                "ok"
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runGoal("Cancel mid-run", "get_current_time ; get_battery_status")
        assertFalse(outcome.success)
        assertEquals(listOf("get_current_time"), executed)
        assertEquals(AgentProgressBus.AgentPhase.CANCELLED, AgentProgressBus.state.value.phase)
    }

    @Test
    fun garminHealthCopilotOpensAppAndReadsScreenAndHealth() = runBlocking {
        val calls = mutableListOf<String>()
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, target, _ ->
                calls += "$cmd:${target.orEmpty()}"
                when (cmd) {
                    "open_app" -> "Opened Garmin Connect"
                    "read_screen_contents" -> "Steps: 8,420 | HR: 68 bpm | Sleep: 7h 15m"
                    "get_health_summary" -> "Active today"
                    else -> ""
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runGoal("Garmin ဖွင့်ပြီး ကျန်းမာရေး စစ်ပေး")
        assertTrue(outcome.success)
        assertEquals(
            listOf("open_app:Garmin Connect", "read_screen_contents:", "get_health_summary:"),
            calls
        )
        assertTrue(outcome.summary.contains("8,420"))
    }

    @Test
    fun iterativeScreenLoopObservesActsAndFinishes() = runBlocking {
        var screenState = 0
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, target, _ ->
                when (cmd) {
                    "read_screen_contents" -> if (screenState == 0) "[#1] Sleep" else "Sleep: 7h 45m | Score: 86"
                    "click_text" -> {
                        if (target == "Sleep") screenState = 1
                        "Clicked $target"
                    }
                    else -> ""
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runIterativeScreenLoop("Check Garmin Sleep") { _, screen, _, _ ->
            if (screen.contains("Score: 86")) {
                AutonomousAgentEngine.AgentLoopDecision.Finish("Sleep score is 86 (7h 45m).")
            } else {
                AutonomousAgentEngine.AgentLoopDecision.Act("Tap Sleep Tab", "click_text", target = "Sleep")
            }
        }

        assertTrue(outcome.success)
        assertTrue(outcome.summary.contains("Score is 86", ignoreCase = true))
        assertEquals(AgentProgressBus.AgentPhase.COMPLETED, AgentProgressBus.state.value.phase)
    }

    @Test
    fun executePlanDetectsBurmeseFailureAndReturnsFalse() = runBlocking {
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                when (cmd) {
                    "get_current_time" -> "10:00 AM"
                    "click_text" -> "ခလုတ်ကို ရှာမတွေ့ပါ။"
                    else -> "ok"
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runGoal("Tap button", "get_current_time ; click_text:Next ; get_battery_status")
        assertFalse(outcome.success)
        assertTrue(outcome.summary.contains("ရှာမတွေ့ပါ"))
        assertEquals(AgentProgressBus.AgentPhase.FAILED, AgentProgressBus.state.value.phase)
        assertEquals(AgentProgressBus.StepStatus.FAILED, AgentProgressBus.state.value.steps[1].status)
    }

    @Test
    fun executePlanDetectsInvalidCoordinatesAndFailedTo() = runBlocking {
        val engine = AutonomousAgentEngine(
            executeTool = { _, _, _ -> "Invalid coordinates: x=-1" },
            publishProgress = true,
            stepDelayMillis = 0L
        )
        val outcome = engine.executePlan(
            "Tap coords",
            listOf(AutonomousAgentEngine.PlannedStep("Tap", "click_at", target = "-1,0"))
        )
        assertFalse(outcome.success)
        assertEquals(AgentProgressBus.StepStatus.FAILED, AgentProgressBus.state.value.steps[0].status)
    }

    @Test
    fun executePlanReturnsFalseWhenRequiredStepReturnsBlank() = runBlocking {
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                if (cmd == "get_current_time") "10:00 AM" else ""
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.executePlan(
            "Required blank step",
            listOf(
                AutonomousAgentEngine.PlannedStep("Time", "get_current_time"),
                AutonomousAgentEngine.PlannedStep("Weather", "get_weather", optional = false)
            )
        )
        assertFalse(outcome.success)
        assertEquals(AgentProgressBus.AgentPhase.FAILED, AgentProgressBus.state.value.phase)
        assertEquals(AgentProgressBus.StepStatus.FAILED, AgentProgressBus.state.value.steps[1].status)
    }

    @Test
    fun executePlanRetriesOnceOnTransientFailureThenSucceeds() = runBlocking {
        var attempts = 0
        val engine = AutonomousAgentEngine(
            executeTool = { _, _, _ ->
                attempts++
                if (attempts == 1) "Failed to reach server" else "Success on retry"
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.executePlan(
            "Transient retry",
            listOf(AutonomousAgentEngine.PlannedStep("Fetch", "web_search", target = "news"))
        )
        assertTrue(outcome.success)
        assertEquals(2, attempts)
        assertEquals(AgentProgressBus.StepStatus.DONE, AgentProgressBus.state.value.steps[0].status)
    }

    @Test
    fun researchToNotionPreservesNeedsApprovalAndReportsFailure() = runBlocking {
        val calls = mutableListOf<String>()
        val approvalMsg = "NEEDS_APPROVAL [id=apr-991]: Confirm sending summary to Notion"
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                calls += cmd
                when (cmd) {
                    "search_news" -> "Latest AI update"
                    "send_to_notion" -> approvalMsg
                    "save_note" -> "Should NOT fall back when approval required"
                    else -> ""
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runResearchToNotion("AI news")
        assertFalse(outcome.success)
        assertEquals(listOf("search_news", "send_to_notion"), calls)
        assertTrue(outcome.summary.contains("apr-991"))
        assertEquals(AgentProgressBus.StepStatus.BLOCKED, AgentProgressBus.state.value.steps[1].status)
        assertEquals(AgentProgressBus.AgentPhase.FAILED, AgentProgressBus.state.value.phase)
    }

    @Test
    fun screenCopilotPreservesNeedsApprovalAndReportsFailure() = runBlocking {
        val calls = mutableListOf<String>()
        val approvalMsg = "NEEDS_APPROVAL [id=scr-42]: Confirm Notion write"
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                calls += cmd
                when (cmd) {
                    "read_screen_contents" -> "[#1] Dashboard Revenue"
                    "send_to_notion" -> approvalMsg
                    "save_note" -> "Should NOT execute"
                    else -> ""
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runScreenCopilot("Save screen to Notion")
        assertFalse(outcome.success)
        assertEquals(listOf("read_screen_contents", "send_to_notion"), calls)
        assertTrue(outcome.summary.contains("scr-42"))
        assertEquals(AgentProgressBus.StepStatus.BLOCKED, AgentProgressBus.state.value.steps[1].status)
        assertEquals(AgentProgressBus.AgentPhase.FAILED, AgentProgressBus.state.value.phase)
    }

    @Test
    fun runGoalUsesGeminiGoalPlannerWhenApiKeyConfigured() = runBlocking {
        val calledTools = mutableListOf<String>()
        val fakePlanner = GeminiGoalPlanner { _, _, _ ->
            """
            {
              "candidates": [{
                "content": {
                  "parts": [{
                    "text": "[{\"command\":\"get_current_time\",\"description\":\"Check time\"},{\"command\":\"get_battery_status\",\"description\":\"Check battery\"}]"
                  }]
                }
              }]
            }
            """.trimIndent()
        }

        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                calledTools += cmd
                if (cmd == "get_current_time") "09:30" else "85%"
            },
            publishProgress = true,
            stepDelayMillis = 0L,
            geminiApiKeyProvider = { "test-key" },
            goalPlanner = fakePlanner
        )

        val outcome = engine.runGoal("Tell me the time and battery level")
        assertTrue(outcome.success)
        assertEquals(listOf("get_current_time", "get_battery_status"), calledTools)
    }

    @Test
    fun runGoalFallsBackToIterativeScreenLoopWhenPlannedScreenStepFails() = runBlocking {
        var stepIdx = 0
        var screenState = 0
        val fakePlanner = GeminiGoalPlanner { _, _, body ->
            if (body.contains("Decompose the user's goal")) {
                """
                {
                  "candidates": [{
                    "content": {
                      "parts": [{
                        "text": "[{\"command\":\"click_text\",\"target\":\"MissingBtn\",\"description\":\"Tap target\"}]"
                      }]
                    }
                  }]
                }
                """.trimIndent()
            } else {
                stepIdx++
                val actionJson = if (screenState == 0) {
                    "{\\\"action\\\":\\\"click_text\\\",\\\"target\\\":\\\"Details\\\",\\\"reason\\\":\\\"Open details\\\"}"
                } else {
                    "{\\\"action\\\":\\\"done\\\",\\\"reason\\\":\\\"Found details screen\\\"}"
                }
                """{"candidates":[{"content":{"parts":[{"text":"$actionJson"}]}}]}"""
            }
        }

        val engine = AutonomousAgentEngine(
            executeTool = { cmd, target, _ ->
                when (cmd) {
                    "click_text" -> {
                        if (target == "MissingBtn") {
                            "ခလုတ်ကို ရှာမတွေ့ပါ။"
                        } else {
                            screenState = 1
                            "Clicked $target"
                        }
                    }
                    "read_screen_contents" -> if (screenState == 0) "[#1] Details" else "Details Loaded"
                    else -> "ok"
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L,
            geminiApiKeyProvider = { "test-key" },
            goalPlanner = fakePlanner
        )

        val outcome = engine.runGoal("Open the details panel")
        assertTrue(outcome.success)
        assertTrue(outcome.summary.contains("Found details screen"))
        assertTrue(stepIdx >= 1)
    }
}
