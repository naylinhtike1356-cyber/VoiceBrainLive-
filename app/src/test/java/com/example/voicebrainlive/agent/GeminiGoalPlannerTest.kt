package com.example.voicebrainlive.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiGoalPlannerTest {

    @Test
    fun planGoalUsesApiKeyHeaderAndNotQueryString() {
        var capturedUrl = ""
        var capturedHeaders: Map<String, String> = emptyMap()
        val planner = GeminiGoalPlanner { url, headers, _ ->
            capturedUrl = url
            capturedHeaders = headers
            """
            {
              "candidates": [{
                "content": {
                  "parts": [{
                    "text": "[{\"command\":\"open_app\",\"target\":\"Spotify\",\"description\":\"Open Spotify\"}]"
                  }]
                }
              }]
            }
            """.trimIndent()
        }

        val steps = planner.planGoal("Open Spotify", "secret-gemini-key")
        assertNotNull(steps)
        assertEquals(1, steps!!.size)
        assertEquals("open_app", steps[0].command)
        assertEquals("Spotify", steps[0].target)
        assertFalse(capturedUrl.contains("key="))
        assertFalse(capturedUrl.contains("secret-gemini-key"))
        assertEquals("secret-gemini-key", capturedHeaders["x-goog-api-key"])
    }

    @Test
    fun planGoalFiltersOutMetaCommandsAndCapsToMaxSteps() {
        val rawSteps = buildString {
            append("[")
            append("""{"command":"run_agent_goal","target":"loop"},""")
            append("""{"command":"research_to_notion","target":"nested"},""")
            append("""{"command":"get_morning_brief"},""")
            for (i in 1..12) {
                if (i > 1) append(",")
                append("""{"command":"get_current_time","description":"Step $i"}""")
            }
            append("]")
        }
        val parsed = GeminiGoalPlanner.parseStepsJson(rawSteps)
        assertNotNull(parsed)
        assertEquals(AutonomousAgentEngine.MAX_STEPS, parsed!!.size)
        assertTrue(parsed.none { it.command in GeminiGoalPlanner.AGENT_META_COMMANDS })
    }

    @Test
    fun parseStepsJsonHandlesMarkdownFencesAndWrapperObject() {
        val fenced = """
            ```json
            {
              "steps": [
                {"command": "web_search", "target": "Myanmar weather", "optional": false, "description": "Search weather"},
                {"command": "save_note", "target": "Weather", "value": "summary", "optional": true}
              ]
            }
            ```
        """.trimIndent()

        val steps = GeminiGoalPlanner.parseStepsJson(fenced)
        assertNotNull(steps)
        assertEquals(2, steps!!.size)
        assertEquals("web_search", steps[0].command)
        assertEquals("Myanmar weather", steps[0].target)
        assertFalse(steps[0].optional)
        assertTrue(steps[1].optional)
        assertEquals("Save note", steps[1].description)
    }

    @Test
    fun missingApiKeyOrMalformedResponseReturnsNullGracefully() {
        var called = false
        val planner = GeminiGoalPlanner { _, _, _ ->
            called = true
            "{not valid json"
        }

        assertNull(planner.planGoal("Do something", null))
        assertNull(planner.planGoal("Do something", "   "))
        assertFalse(called)

        assertNull(planner.planGoal("Do something", "valid-key"))
        assertTrue(called)
    }

    @Test
    fun networkExceptionReturnsNullGracefully() {
        val planner = GeminiGoalPlanner { _, _, _ ->
            throw RuntimeException("Offline")
        }
        assertNull(planner.planGoal("Check weather", "valid-key"))
        assertNull(planner.planNextScreenAction("Tap OK", "[#1] OK", emptyList(), "valid-key"))
    }

    @Test
    fun parseNextActionJsonSupportsAllAllowedActions() {
        val clickText = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"click_text","target":"Sleep","reason":"Tap sleep"}"""
        )
        assertTrue(clickText is GeminiGoalPlanner.ScreenActionDecision.ClickText)
        assertEquals("Sleep", (clickText as GeminiGoalPlanner.ScreenActionDecision.ClickText).target)

        val clickAt = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"click_at","target":"540,1200","reason":"Tap coords"}"""
        )
        assertTrue(clickAt is GeminiGoalPlanner.ScreenActionDecision.ClickAt)

        val inputText = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"input_text","target":"Search","value":"Lo-fi","reason":"Type query"}"""
        )
        assertTrue(inputText is GeminiGoalPlanner.ScreenActionDecision.InputText)
        assertEquals("Lo-fi", (inputText as GeminiGoalPlanner.ScreenActionDecision.InputText).value)

        val scroll = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"scroll_screen","target":"down"}"""
        )
        assertTrue(scroll is GeminiGoalPlanner.ScreenActionDecision.ScrollScreen)

        val openApp = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"open_app","target":"Garmin Connect"}"""
        )
        assertTrue(openApp is GeminiGoalPlanner.ScreenActionDecision.OpenApp)

        val webSearch = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"web_search","target":"latest AI news"}"""
        )
        assertTrue(webSearch is GeminiGoalPlanner.ScreenActionDecision.WebSearch)

        val pressBack = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"press_back","reason":"Return"}"""
        )
        assertTrue(pressBack is GeminiGoalPlanner.ScreenActionDecision.PressBack)

        val done = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"done","reason":"Completed"}"""
        )
        assertTrue(done is GeminiGoalPlanner.ScreenActionDecision.Done)

        val failed = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"failed","reason":"Target missing"}"""
        )
        assertTrue(failed is GeminiGoalPlanner.ScreenActionDecision.Failed)

        val unknown = GeminiGoalPlanner.parseNextActionJson(
            """{"action":"delete_everything","target":"all"}"""
        )
        assertNull(unknown)
    }

    @Test
    fun toLoopDecisionMapsPressBackToPerformSystemAction() {
        val decision = GeminiGoalPlanner.ScreenActionDecision.PressBack("Go back").toLoopDecision()
        assertTrue(decision is AutonomousAgentEngine.AgentLoopDecision.Act)
        val act = decision as AutonomousAgentEngine.AgentLoopDecision.Act
        assertEquals("perform_system_action", act.commandType)
        assertEquals("back", act.target)
    }
}
