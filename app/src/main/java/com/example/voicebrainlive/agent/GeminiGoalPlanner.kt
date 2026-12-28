package com.example.voicebrainlive.agent

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * LLM-powered dynamic multi-step goal planner and screen-action reasoner backed by Gemini REST API.
 * Uses pure Gson parsing and an optional [httpPost] hook so unit tests run cleanly without network access.
 *
 * Returns `null` on missing API key, offline/network errors, timeouts, or malformed JSON so
 * [AutonomousAgentEngine] falls back gracefully to deterministic planning.
 */
class GeminiGoalPlanner(
    private val model: String = DEFAULT_MODEL,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val httpPost: ((url: String, headers: Map<String, String>, body: String) -> String?)? = null
) {
    companion object {
        const val DEFAULT_MODEL = "gemini-3.8-flash"
        const val DEFAULT_ENDPOINT =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent"
        const val DEFAULT_TIMEOUT_MS = 10_000

        // Goal planning never grants remote screen control or permission to contact a person.
        private val goalTools = setOf(
            "get_current_time", "get_current_date", "get_battery_status", "get_weather",
            "open_app", "web_search", "search_news", "list_reminders", "get_calendar_events",
            "play_music", "play_youtube", "save_note", "set_reminder", "set_alarm"
        )

        /**
         * Meta/recursive agent commands that must never be emitted inside an LLM-generated plan
         * to prevent infinite recursion or bypassing agent orchestration limits.
         */
        val AGENT_META_COMMANDS: Set<String> = setOf(
            "run_agent_goal",
            "research_to_notion",
            "get_morning_brief",
            "garmin_health",
            "check_garmin_health",
            "inspect_garmin_connect",
            "run_macro",
            "run_routine"
        )

        val ALLOWED_SCREEN_ACTIONS: Set<String> = setOf(
            "click_text",
            "click_at",
            "input_text",
            "scroll_screen",
            "open_app",
            "web_search",
            "press_back",
            "done",
            "failed"
        )

        private val JSON_MEDIA_TYPE = "application/json; charset=UTF-8".toMediaType()
        private val COMMAND_NAME_REGEX = Regex("^[a-z][a-z0-9_]{1,63}$")

        fun extractGeminiText(rawApiResponse: String): String? {
            if (rawApiResponse.isBlank()) return null
            return try {
                val root = JsonParser.parseString(rawApiResponse).asJsonObject
                val candidates = root.getAsJsonArray("candidates") ?: return null
                if (candidates.size() == 0) return null
                val content = candidates[0]?.asJsonObject?.getAsJsonObject("content") ?: return null
                val parts = content.getAsJsonArray("parts") ?: return null
                if (parts.size() == 0) return null
                parts[0]?.asJsonObject?.get("text")?.takeIf { !it.isJsonNull }?.asString?.trim()
            } catch (_: Exception) {
                null
            }
        }

        fun stripMarkdownFences(text: String): String {
            val trimmed = text.trim()
            if (!trimmed.startsWith("```")) return trimmed
            val withoutOpening = trimmed.removePrefix("```").substringAfter('\n', trimmed.removePrefix("```"))
            return withoutOpening.substringBeforeLast("```").trim()
        }

        fun isValidPlanCommand(command: String): Boolean {
            val normalized = command.trim().lowercase(Locale.ROOT)
            if (normalized.isBlank()) return false
            if (normalized in AGENT_META_COMMANDS) return false
            return COMMAND_NAME_REGEX.matches(normalized)
        }

        fun parsePlanResponse(
            rawApiResponse: String,
            maxSteps: Int = AutonomousAgentEngine.MAX_STEPS
        ): List<AgentStep>? {
            val text = extractGeminiText(rawApiResponse) ?: return null
            return parseStepsJson(text, maxSteps)
        }

        fun parseStepsJson(
            jsonText: String,
            maxSteps: Int = AutonomousAgentEngine.MAX_STEPS
        ): List<AgentStep>? {
            val cleaned = stripMarkdownFences(jsonText)
            if (cleaned.isBlank()) return null
            val limit = maxSteps.coerceIn(1, AutonomousAgentEngine.MAX_STEPS)
            return try {
                val parsed = JsonParser.parseString(cleaned)
                val array: JsonArray = when {
                    parsed.isJsonArray -> parsed.asJsonArray
                    parsed.isJsonObject && parsed.asJsonObject.has("steps") &&
                        parsed.asJsonObject.get("steps").isJsonArray ->
                        parsed.asJsonObject.getAsJsonArray("steps")
                    else -> return null
                }
                val steps = mutableListOf<AgentStep>()
                for (element in array) {
                    if (steps.size >= limit) break
                    if (!element.isJsonObject) continue
                    val obj = element.asJsonObject
                    val rawCmd = obj.get("command")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: obj.get("commandType")?.takeIf { it.isJsonPrimitive }?.asString
                        ?: continue
                    val cmd = rawCmd.trim().lowercase(Locale.ROOT)
                    if (!isValidPlanCommand(cmd)) continue

                    val target = obj.get("target")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString
                        ?.trim()?.takeIf { it.isNotEmpty() }
                    val value = obj.get("value")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString
                        ?.trim()?.takeIf { it.isNotEmpty() }
                    val optional = obj.get("optional")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }
                        ?.asBoolean ?: false
                    val description = obj.get("description")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString
                        ?.trim().orEmpty()
                        .ifBlank { cmd.replace('_', ' ').replaceFirstChar { it.uppercase() } }

                    steps += AgentStep(
                        command = cmd,
                        target = target,
                        value = value,
                        optional = optional,
                        description = description
                    )
                }
                steps.takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        }

        fun parseNextActionResponse(rawApiResponse: String): ScreenActionDecision? {
            val text = extractGeminiText(rawApiResponse) ?: return null
            return parseNextActionJson(text)
        }

        fun parseNextActionJson(jsonText: String): ScreenActionDecision? {
            val cleaned = stripMarkdownFences(jsonText)
            if (cleaned.isBlank()) return null
            return try {
                val obj = JsonParser.parseString(cleaned).asJsonObject
                val action = obj.get("action")?.takeIf { it.isJsonPrimitive }?.asString
                    ?.trim()?.lowercase(Locale.ROOT) ?: return null
                if (action !in ALLOWED_SCREEN_ACTIONS) return null

                val target = obj.get("target")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString
                    ?.trim()?.takeIf { it.isNotEmpty() }
                val value = obj.get("value")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString
                    ?.trim()?.takeIf { it.isNotEmpty() }
                val reason = obj.get("reason")?.takeIf { it.isJsonPrimitive && !it.isJsonNull }?.asString
                    ?.trim().orEmpty()

                when (action) {
                    "click_text" -> target?.let { ScreenActionDecision.ClickText(it, reason) }
                    "click_at" -> target?.let { ScreenActionDecision.ClickAt(it, reason) }
                    "input_text" -> value?.let { ScreenActionDecision.InputText(target, it, reason) }
                    "scroll_screen" -> ScreenActionDecision.ScrollScreen(target ?: "down", reason)
                    "open_app" -> target?.let { ScreenActionDecision.OpenApp(it, reason) }
                    "web_search" -> target?.let { ScreenActionDecision.WebSearch(it, reason) }
                    "press_back" -> ScreenActionDecision.PressBack(reason)
                    "done" -> ScreenActionDecision.Done(
                        reason.ifBlank { value ?: "လုပ်ဆောင်ချက် ပြီးဆုံးပါပြီ။" }
                    )
                    "failed" -> ScreenActionDecision.Failed(
                        reason.ifBlank { value ?: "လုပ်ဆောင်ချက် မအောင်မြင်ပါ။" }
                    )
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    data class AgentStep(
        val command: String,
        val target: String? = null,
        val value: String? = null,
        val optional: Boolean = false,
        val description: String = ""
    ) {
        fun toPlannedStep(): AutonomousAgentEngine.PlannedStep =
            AutonomousAgentEngine.PlannedStep(
                title = description.ifBlank { command.replace('_', ' ').replaceFirstChar { it.uppercase() } },
                commandType = command,
                target = target,
                value = value,
                optional = optional
            )
    }

    sealed interface ScreenActionDecision {
        data class ClickText(val target: String, val reason: String = "") : ScreenActionDecision
        data class ClickAt(val target: String, val reason: String = "") : ScreenActionDecision
        data class InputText(val target: String?, val value: String, val reason: String = "") : ScreenActionDecision
        data class ScrollScreen(val target: String = "down", val reason: String = "") : ScreenActionDecision
        data class OpenApp(val target: String, val reason: String = "") : ScreenActionDecision
        data class WebSearch(val target: String, val reason: String = "") : ScreenActionDecision
        data class PressBack(val reason: String = "") : ScreenActionDecision
        data class Done(val summary: String) : ScreenActionDecision
        data class Failed(val reason: String) : ScreenActionDecision

        fun toLoopDecision(): AutonomousAgentEngine.AgentLoopDecision = when (this) {
            is ClickText -> AutonomousAgentEngine.AgentLoopDecision.Act(
                title = reason.ifBlank { "Tap $target" },
                commandType = "click_text",
                target = target
            )
            is ClickAt -> AutonomousAgentEngine.AgentLoopDecision.Act(
                title = reason.ifBlank { "Tap at $target" },
                commandType = "click_at",
                target = target
            )
            is InputText -> AutonomousAgentEngine.AgentLoopDecision.Act(
                title = reason.ifBlank { "Type text" },
                commandType = "input_text",
                target = target,
                value = value
            )
            is ScrollScreen -> AutonomousAgentEngine.AgentLoopDecision.Act(
                title = reason.ifBlank { "Scroll $target" },
                commandType = "scroll_screen",
                target = target
            )
            is OpenApp -> AutonomousAgentEngine.AgentLoopDecision.Act(
                title = reason.ifBlank { "Open $target" },
                commandType = "open_app",
                target = target
            )
            is WebSearch -> AutonomousAgentEngine.AgentLoopDecision.Act(
                title = reason.ifBlank { "Search $target" },
                commandType = "web_search",
                target = target
            )
            is PressBack -> AutonomousAgentEngine.AgentLoopDecision.Act(
                title = reason.ifBlank { "Press Back" },
                commandType = "perform_system_action",
                target = "back"
            )
            is Done -> AutonomousAgentEngine.AgentLoopDecision.Finish(summary)
            is Failed -> AutonomousAgentEngine.AgentLoopDecision.Abort(reason)
        }
    }

    private val client: OkHttpClient by lazy {
        val boundedMs = timeoutMs.coerceIn(1_000, 30_000).toLong()
        OkHttpClient.Builder()
            .connectTimeout(boundedMs, TimeUnit.MILLISECONDS)
            .readTimeout(boundedMs, TimeUnit.MILLISECONDS)
            .writeTimeout(boundedMs, TimeUnit.MILLISECONDS)
            .callTimeout(boundedMs, TimeUnit.MILLISECONDS)
            .build()
    }

    private val endpointUrl: String
        get() = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"

    /**
     * Decomposes an open-ended user goal into a bounded list of executable [AgentStep]s.
     * Returns `null` if the API key is missing, the call fails, or the output cannot be validated.
     */
    fun planGoal(
        goal: String,
        apiKey: String?,
        maxSteps: Int = AutonomousAgentEngine.MAX_STEPS,
        goalTextOnly: Boolean = false
    ): List<AgentStep>? {
        val cleanGoal = goal.trim()
        val cleanKey = apiKey?.trim()
        if (cleanGoal.isBlank() || cleanKey.isNullOrBlank()) return null

        val limit = maxSteps.coerceIn(1, AutonomousAgentEngine.MAX_STEPS)
        val prompt = buildGoalPlanPrompt(cleanGoal, limit, goalTextOnly)
        val requestBody = buildGenerateContentRequest(prompt)
        val rawResponse = postJson(cleanKey, requestBody) ?: return null
        if (!goalTextOnly) return parsePlanResponse(rawResponse, limit)
        // Reject a mixed or truncated plan as a whole, before executing its first action.
        val json = extractGeminiText(rawResponse) ?: return null
        val count = runCatching { JsonParser.parseString(json).asJsonArray.size() }.getOrNull() ?: return null
        if (count !in 1..limit) return null
        return parseStepsJson(json, limit)?.takeIf { steps ->
            steps.size == count && steps.all { step ->
                step.command in goalTools && (step.target?.length ?: 0) <= 256 && (step.value?.length ?: 0) <= 512
            }
        }
    }

    /**
     * Reasons over the current screen dump and action history to pick the single next screen action.
     * Returns `null` on missing key, network failure, or malformed output.
     */
    fun planNextScreenAction(
        goal: String,
        currentScreenDump: String,
        history: List<String>,
        apiKey: String?
    ): ScreenActionDecision? {
        val cleanGoal = goal.trim()
        val cleanKey = apiKey?.trim()
        if (cleanGoal.isBlank() || cleanKey.isNullOrBlank()) return null

        val prompt = buildNextActionPrompt(cleanGoal, currentScreenDump, history)
        val requestBody = buildGenerateContentRequest(prompt)
        val rawResponse = postJson(cleanKey, requestBody) ?: return null
        return parseNextActionResponse(rawResponse)
    }

    /** Draft only. The caller separately parses time and asks the user to review every step. */
    internal fun draftAutomation(text: String, key: String): com.example.voicebrainlive.routines.GoalPlan.Draft? {
        if (key.isBlank() || text.length !in 1..400) return null
        val prompt = """
            Translate a Burmese or English request into a JSON array of 1-12 strings in execution order.
            Allowed strings: get_current_time, get_current_date, get_battery_status, get_wifi_status,
            storage (free space), volume (read), set_volume:N (0-100 percent), set_focus_mode:N (1-180 minutes),
            end_focus_mode, set_ringer_silent, set_ringer_normal, set_ringer_vibrate.
            Optional first step battery_below:N (1-100) only if explicitly conditional on battery below N percent.
            Return [] for schedules, delays, unsupported steps, uncertainty, negation, or missing arguments.
            Do not omit or add actions. No markdown. Request: ${com.google.gson.JsonPrimitive(text)}
        """.trimIndent()
        val raw = postJson(key, buildGenerateContentRequest(prompt)) ?: return null
        val json = extractGeminiText(raw) ?: return null
        return com.example.voicebrainlive.routines.GoalPlan.fromModel(stripMarkdownFences(json))
    }

    private fun postJson(apiKey: String, body: String): String? {
        if (model == "local" || model !in com.example.voicebrainlive.gemini.AssistantOptions.planners) return null
        val headers = mapOf(
            "x-goog-api-key" to apiKey,
            "Content-Type" to "application/json; charset=UTF-8"
        )
        return try {
            if (httpPost != null) {
                httpPost.invoke(endpointUrl, headers, body)
            } else {
                val request = Request.Builder()
                    .url(endpointUrl)
                    .addHeader("x-goog-api-key", apiKey)
                    .addHeader("Content-Type", "application/json; charset=UTF-8")
                    .post(body.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) null else response.body?.string()
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildGenerateContentRequest(prompt: String): String {
        val part = JsonObject().apply { addProperty("text", prompt) }
        val content = JsonObject().apply { add("parts", JsonArray().apply { add(part) }) }
        val generationConfig = JsonObject().apply {
            addProperty("responseMimeType", "application/json")
            if (model.startsWith("gemini-4-")) {
                add("thinkingConfig", JsonObject().apply {
                    addProperty("thinkingLevel", if (model == "gemini-4-neon") "MEDIUM" else "LOW")
                })
            }
        }
        val root = JsonObject().apply {
            add("contents", JsonArray().apply { add(content) })
            add("generationConfig", generationConfig)
        }
        return root.toString()
    }

    private fun buildGoalPlanPrompt(goal: String, maxSteps: Int, goalTextOnly: Boolean): String = """
        You are the autonomous task planner for VoiceBrainLive (an Android voice assistant supporting Burmese and English).
        Decompose the user's goal into at most $maxSteps concrete, executable steps.
        Return ONLY a JSON array of objects matching this exact schema:
        [
          {
            "command": "snake_case_tool_name",
            "target": "optional string or null",
            "value": "optional string or null",
            "optional": false,
            "description": "short human-readable description"
          }
        ]
        Allowed tools: ${goalTools.joinToString(", ")}${if (goalTextOnly) "" else ", read_screen_contents, click_text, click_at, input_text, scroll_screen, perform_system_action, send_to_notion, get_health_summary, turn_on_flashlight, turn_off_flashlight"}.
        Return [] if any requested step cannot be represented. Never add unrequested actions or infer permission.
        NEVER emit meta/recursive commands: ${AGENT_META_COMMANDS.joinToString(", ")}.
        User goal: ${com.google.gson.JsonPrimitive(goal)}
    """.trimIndent()

    private fun buildNextActionPrompt(
        goal: String,
        currentScreenDump: String,
        history: List<String>
    ): String {
        val truncatedScreen = currentScreenDump.take(3_500)
        val historyBlock = if (history.isEmpty()) {
            "(none yet)"
        } else {
            history.takeLast(8).joinToString("\n") { "- $it" }
        }
        return """
            You are an Android Screen Co-Pilot executing one step at a time (Observe -> Reason -> Act -> Verify).
            Return ONLY a single JSON object matching this exact schema:
            {
              "action": "click_text | click_at | input_text | scroll_screen | open_app | web_search | press_back | done | failed",
              "target": "element text, coordinates 'x,y', scroll direction 'up'/'down', app name, or query (or null)",
              "value": "text to input for input_text (or null)",
              "reason": "short Burmese or English explanation or final summary/failure reason"
            }
            Goal: "$goal"
            Action history:
            $historyBlock
            Current screen elements:
            $truncatedScreen
        """.trimIndent()
    }
}
