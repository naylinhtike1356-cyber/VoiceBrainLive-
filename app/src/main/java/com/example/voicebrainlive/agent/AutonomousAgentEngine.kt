package com.example.voicebrainlive.agent

import com.example.voicebrainlive.health.GarminHealthInspector
import com.example.voicebrainlive.health.HealthAdviceEngine
import com.example.voicebrainlive.weather.WeatherNarrative
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Autonomous multi-step AI Agent orchestrator.
 * Executes bounded Plan -> Observe -> Act -> Verify workflows across VoiceBrainLive's
 * ToolRegistry & Accessibility Screen Co-Pilot while publishing live progress to [AgentProgressBus].
 */
class AutonomousAgentEngine(
    private val executeTool: suspend (commandType: String, target: String?, value: String?) -> String?,
    private val publishProgress: Boolean = true,
    private val stepDelayMillis: Long = 350L,
    private val elapsedNanos: () -> Long = System::nanoTime,
    private val geminiApiKeyProvider: () -> String? = { null },
    private val goalPlanner: GeminiGoalPlanner = GeminiGoalPlanner(),
    private val goalTextOnly: Boolean = false
) {
    companion object {
        const val MAX_STEPS = 8
    }

    data class PlannedStep(
        val title: String,
        val commandType: String,
        val target: String? = null,
        val value: String? = null,
        val optional: Boolean = false
    )

    data class AgentOutcome(
        val success: Boolean,
        val summary: String,
        val stepOutputs: List<String>,
        val audit: ScreenLoopAuditReport? = null
    )

    sealed interface AgentLoopDecision {
        data class Act(
            val title: String,
            val commandType: String,
            val target: String? = null,
            val value: String? = null
        ) : AgentLoopDecision
        data class Teach(
            val title: String,
            val target: String,
            val burmeseLabel: String
        ) : AgentLoopDecision
        data class Finish(val summary: String) : AgentLoopDecision
        data class Abort(val reason: String) : AgentLoopDecision
    }

    private val cancelled = AtomicBoolean(false)
    private val lastAuditRef = AtomicReference<ScreenLoopAuditReport?>(null)
    val lastScreenLoopAudit: ScreenLoopAuditReport?
        get() = lastAuditRef.get()

    fun cancel() {
        cancelled.set(true)
        if (publishProgress) {
            AgentProgressBus.finish(AgentProgressBus.AgentPhase.CANCELLED, "Agent task cancelled by user.")
        }
    }

    private suspend inline fun <T> withRegisteredRun(block: () -> T): T {
        val token = AgentExecutionController.register(this, currentCoroutineContext()[Job])
        return try {
            block()
        } finally {
            AgentExecutionController.unregister(token)
        }
    }

    suspend fun runGoal(goal: String, explicitStepsSpec: String? = null): AgentOutcome = withRegisteredRun {
        cancelled.set(false)
        val cleanGoal = goal.trim()
        if (cleanGoal.isBlank() && explicitStepsSpec.isNullOrBlank()) {
            return AgentOutcome(false, "လုပ်ဆောင်ရမည့် AI Agent အလုပ်ကို ပြောပေးပါ။", emptyList())
        }

        if (publishProgress) {
            AgentProgressBus.beginPlanning(cleanGoal.ifBlank { "Autonomous Task" })
        }

        val lower = cleanGoal.lowercase()
        return when {
            !explicitStepsSpec.isNullOrBlank() -> {
                val parsed = parseExplicitSteps(explicitStepsSpec)
                executePlan(cleanGoal.ifBlank { "Custom Agent Plan" }, parsed)
            }
            isMorningBriefGoal(lower) -> runMorningBrief(cleanGoal)
            isGarminHealthGoal(lower) -> runGarminHealthCopilot(cleanGoal)
            isResearchToNotionGoal(lower) -> runResearchToNotion(cleanGoal)
            isScreenCopilotGoal(lower) -> {
                val apiKey = geminiApiKeyProvider()?.trim().takeIf { !it.isNullOrBlank() }
                if (!goalTextOnly && apiKey != null && needsDynamicScreenReasoning(lower)) {
                    val loopOutcome = runLlmScreenLoop(cleanGoal, apiKey)
                    if (loopOutcome != null) return loopOutcome
                }
                runScreenCopilot(cleanGoal)
            }
            else -> {
                val apiKey = geminiApiKeyProvider()?.trim().takeIf { !it.isNullOrBlank() }
                if (apiKey != null) {
                    val llmSteps = withContext(Dispatchers.IO) {
                        goalPlanner.planGoal(cleanGoal, apiKey, MAX_STEPS, goalTextOnly)
                    }
                        ?.filter { GeminiGoalPlanner.isValidPlanCommand(it.command) }
                        ?.take(MAX_STEPS)
                        ?.map { it.toPlannedStep() }
                        .orEmpty()
                    if (llmSteps.isNotEmpty()) {
                        val plannedOutcome = executePlan(cleanGoal, llmSteps)
                        if (!goalTextOnly && !plannedOutcome.success &&
                            !isApprovalOrBlocked(plannedOutcome.summary) &&
                            !cancelled.get() &&
                            llmSteps.any { isScreenInteractionCommand(it.commandType) }
                        ) {
                            val loopOutcome = runLlmScreenLoop(cleanGoal, apiKey)
                            if (loopOutcome != null) return loopOutcome
                        }
                        return plannedOutcome
                    }
                }
                val inferred = inferMultiStepPlan(cleanGoal)
                if (inferred.isNotEmpty()) {
                    executePlan(cleanGoal, inferred)
                } else if (goalTextOnly) {
                    val message = "အလုပ်အဆင့်တွေ မသတ်မှတ်နိုင်သေးပါ။ လုပ်စေချင်တာကို တစ်ဆင့်ချင်း ပြောပေးပါ။"
                    if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, message)
                    AgentOutcome(false, message, emptyList())
                } else {
                    // Fallback: single-step screen observation if asking about screen, or web search
                    val fallbackSteps = listOf(
                        PlannedStep("Checking current context", "read_screen_contents", optional = true),
                        PlannedStep("Searching web info", "web_search", target = cleanGoal)
                    )
                    executePlan(cleanGoal, fallbackSteps)
                }
            }
        }
    }

    /**
     * Iterative Observe -> Reason -> Act -> Verify loop for cross-app UI navigation.
     * Halts immediately on cancellation, stuck loops, or any NEEDS_APPROVAL / BLOCKED safety boundary.
     */
    suspend fun runIterativeScreenLoop(
        goal: String,
        maxSteps: Int = MAX_STEPS,
        teachMode: Boolean = false,
        decideNextAction: suspend (goal: String, screenDump: String, stepIndex: Int, history: List<String>) -> AgentLoopDecision
    ): AgentOutcome = withRegisteredRun {
        cancelled.set(false)
        val boundedSteps = maxSteps.coerceIn(1, MAX_STEPS)
        if (publishProgress) AgentProgressBus.beginPlanning(goal)
        val history = mutableListOf<String>()
        val outputs = mutableListOf<String>()
        val uiSteps = mutableListOf<AgentProgressBus.AgentStepProgress>()
        val stepAudits = mutableListOf<ScreenStepAudit>()
        val loopStartNanos = elapsedNanos()
        var lastNoChangeSignature: String? = null

        fun publishAudit(success: Boolean, failureCode: ScreenLoopFailureCode, summary: String): ScreenLoopAuditReport {
            val report = ScreenLoopAuditReport(
                goal = goal,
                success = success,
                totalLoopMs = nanosToMs(elapsedNanos() - loopStartNanos),
                stepCount = stepAudits.size,
                steps = stepAudits.toList(),
                failureCode = failureCode,
                summary = summary
            )
            lastAuditRef.set(report)
            return report
        }

        try {
            for (stepIdx in 0 until boundedSteps) {
                currentCoroutineContext().ensureActive()
                if (cancelled.get()) {
                    val outcome = cancelledOutcome(outputs)
                    return outcome.copy(audit = publishAudit(false, ScreenLoopFailureCode.CANCELLED, outcome.summary))
                }

                val stepStartNanos = elapsedNanos()
                val obsStart = elapsedNanos()
                val screenDump = executeTool("read_screen_contents", null, null).orEmpty()
                val observeMs = nanosToMs(elapsedNanos() - obsStart)

                if (isAccessibilityUnavailable(screenDump)) {
                    if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, screenDump)
                    val audit = publishAudit(false, ScreenLoopFailureCode.ACCESSIBILITY_OFF, screenDump)
                    return AgentOutcome(false, screenDump, outputs, audit)
                }

                currentCoroutineContext().ensureActive()
                if (cancelled.get()) {
                    val outcome = cancelledOutcome(outputs)
                    return outcome.copy(audit = publishAudit(false, ScreenLoopFailureCode.CANCELLED, outcome.summary))
                }

                val reasonStart = elapsedNanos()
                val decision = decideNextAction(goal, screenDump, stepIdx, history.toList())
                val reasonMs = nanosToMs(elapsedNanos() - reasonStart)

                // Normalize Teach decisions and redirect tap commands when teachMode is active
                val normalizedDecision: AgentLoopDecision = when (decision) {
                    is AgentLoopDecision.Teach -> AgentLoopDecision.Act(
                        title = decision.title,
                        commandType = "teach_tap",
                        target = decision.target,
                        value = decision.burmeseLabel
                    )
                    is AgentLoopDecision.Act if teachMode && decision.commandType.lowercase() in setOf("click_text", "click_at", "long_click", "double_click") -> {
                        val tapTarget = decision.target ?: decision.value ?: ""
                        val label = "ဒီနေရာကို နှိပ်ပါ: ${tapTarget.take(24)}"
                        AgentLoopDecision.Act(
                            title = "Teach: ${decision.title}",
                            commandType = "teach_tap",
                            target = tapTarget,
                            value = label
                        )
                    }
                    else -> decision
                }

                when (normalizedDecision) {
                    is AgentLoopDecision.Finish -> {
                        if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.COMPLETED, normalizedDecision.summary)
                        val audit = publishAudit(true, ScreenLoopFailureCode.NONE, normalizedDecision.summary)
                        return AgentOutcome(true, normalizedDecision.summary, outputs, audit)
                    }
                    is AgentLoopDecision.Abort -> {
                        if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, normalizedDecision.reason)
                        val audit = publishAudit(false, ScreenLoopFailureCode.ACTION_FAILED, normalizedDecision.reason)
                        return AgentOutcome(false, normalizedDecision.reason, outputs, audit)
                    }
                    is AgentLoopDecision.Teach -> error("Normalized above")
                    is AgentLoopDecision.Act -> {
                        val actDecision = normalizedDecision
                        uiSteps += AgentProgressBus.AgentStepProgress(stepIdx, actDecision.title, actDecision.commandType, AgentProgressBus.StepStatus.RUNNING)
                        if (publishProgress) AgentProgressBus.startSteps(goal, uiSteps.toList())

                        val gate = ScreenActionSafetyGate.evaluate(
                            actDecision.commandType,
                            actDecision.target,
                            actDecision.value,
                            screenDump
                        )
                        if (gate.requiresConfirmation) {
                            stepAudits += ScreenStepAudit(
                                stepIndex = stepIdx,
                                title = actDecision.title,
                                commandType = actDecision.commandType,
                                observeMs = observeMs,
                                reasonMs = reasonMs,
                                actMs = 0L,
                                verifyMs = 0L,
                                totalStepMs = nanosToMs(elapsedNanos() - stepStartNanos),
                                screenChanged = false,
                                failureCode = ScreenLoopFailureCode.NEEDS_APPROVAL,
                                detail = gate.burmeseConfirmationMessage.take(120)
                            )
                            if (publishProgress) {
                                AgentProgressBus.updateStep(stepIdx, AgentProgressBus.StepStatus.BLOCKED, gate.burmeseConfirmationMessage.take(120))
                                AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, gate.burmeseConfirmationMessage)
                            }
                            outputs += gate.burmeseConfirmationMessage
                            val audit = publishAudit(false, ScreenLoopFailureCode.NEEDS_APPROVAL, gate.burmeseConfirmationMessage)
                            return AgentOutcome(false, gate.burmeseConfirmationMessage, outputs, audit)
                        }

                        val actStart = elapsedNanos()
                        val result = executeTool(actDecision.commandType, actDecision.target, actDecision.value).orEmpty()
                        val actMs = nanosToMs(elapsedNanos() - actStart)

                        if (cancelled.get()) {
                            val outcome = cancelledOutcome(outputs)
                            return outcome.copy(audit = publishAudit(false, ScreenLoopFailureCode.CANCELLED, outcome.summary))
                        }

                        if (isApprovalOrBlocked(result)) {
                            val code = if (result.startsWith("NEEDS_APPROVAL", ignoreCase = true)) {
                                ScreenLoopFailureCode.NEEDS_APPROVAL
                            } else {
                                ScreenLoopFailureCode.SAFETY_BLOCKED
                            }
                            stepAudits += ScreenStepAudit(
                                stepIndex = stepIdx,
                                title = actDecision.title,
                                commandType = actDecision.commandType,
                                observeMs = observeMs,
                                reasonMs = reasonMs,
                                actMs = actMs,
                                verifyMs = 0L,
                                totalStepMs = nanosToMs(elapsedNanos() - stepStartNanos),
                                screenChanged = false,
                                failureCode = code,
                                detail = result.take(120)
                            )
                            if (publishProgress) {
                                AgentProgressBus.updateStep(stepIdx, AgentProgressBus.StepStatus.BLOCKED, result.take(120))
                                AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, result)
                            }
                            outputs += result
                            val audit = publishAudit(false, code, result)
                            return AgentOutcome(false, result, outputs, audit)
                        }

                        val actionFailed = isActionFailure(result)
                        outputs += result
                        val conciseResult = result.lineSequence().firstOrNull().orEmpty().take(160)
                        history += "${actDecision.title}: $conciseResult"

                        // Verify phase: check post-action screen state and detect stuck loops
                        var verifyMs = 0L
                        var screenChanged = false
                        val skipVerify = actDecision.commandType.equals("teach_tap", ignoreCase = true) ||
                            actDecision.commandType.equals("dismiss_teach_guide", ignoreCase = true)

                        if (!skipVerify) {
                            if (stepDelayMillis > 0) delay(stepDelayMillis)
                            currentCoroutineContext().ensureActive()
                            if (cancelled.get()) {
                                val outcome = cancelledOutcome(outputs)
                                return outcome.copy(audit = publishAudit(false, ScreenLoopFailureCode.CANCELLED, outcome.summary))
                            }
                            val verifyStart = elapsedNanos()
                            val afterDump = executeTool("read_screen_contents", null, null).orEmpty()
                            verifyMs = nanosToMs(elapsedNanos() - verifyStart)
                            screenChanged = normalizeScreenFingerprint(afterDump) != normalizeScreenFingerprint(screenDump)
                        }

                        val stepFailureCode = when {
                            actionFailed && result.contains("ရှာမတွေ့ပါ") -> ScreenLoopFailureCode.TARGET_NOT_FOUND
                            actionFailed -> ScreenLoopFailureCode.ACTION_FAILED
                            !skipVerify && !screenChanged -> ScreenLoopFailureCode.NO_SCREEN_CHANGE
                            else -> ScreenLoopFailureCode.NONE
                        }

                        val signature = "${actDecision.commandType.lowercase()}:${actDecision.target.orEmpty().trim()}"
                        val isStuck = !skipVerify && !screenChanged && lastNoChangeSignature == signature
                        lastNoChangeSignature = if (!skipVerify && !screenChanged) signature else null

                        val finalStepCode = if (isStuck) ScreenLoopFailureCode.STUCK_LOOP else stepFailureCode
                        val stepStatus = if (actionFailed || isStuck) {
                            AgentProgressBus.StepStatus.FAILED
                        } else {
                            AgentProgressBus.StepStatus.DONE
                        }

                        stepAudits += ScreenStepAudit(
                            stepIndex = stepIdx,
                            title = actDecision.title,
                            commandType = actDecision.commandType,
                            observeMs = observeMs,
                            reasonMs = reasonMs,
                            actMs = actMs,
                            verifyMs = verifyMs,
                            totalStepMs = nanosToMs(elapsedNanos() - stepStartNanos),
                            screenChanged = screenChanged,
                            failureCode = finalStepCode,
                            detail = conciseResult.take(120)
                        )

                        uiSteps[stepIdx] = uiSteps[stepIdx].copy(status = stepStatus, detail = conciseResult.take(120))
                        if (publishProgress) AgentProgressBus.updateStep(stepIdx, stepStatus, conciseResult.take(120))

                        if (isStuck) {
                            val stuckMsg = "လုပ်ဆောင်ချက် (${actDecision.title}) ကြောင့် စခရင် မပြောင်းလဲဘဲ ထပ်နေသဖြင့် AI Agent ကို ရပ်တန့်လိုက်ပါပြီ။"
                            if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, stuckMsg)
                            val audit = publishAudit(false, ScreenLoopFailureCode.STUCK_LOOP, stuckMsg)
                            return AgentOutcome(false, stuckMsg, outputs, audit)
                        }

                        // Teach Mode presents the visual circle and immediately stops so the user can tap
                        if (actDecision.commandType.equals("teach_tap", ignoreCase = true) && !actionFailed) {
                            if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.COMPLETED, conciseResult)
                            val audit = publishAudit(true, ScreenLoopFailureCode.NONE, conciseResult)
                            return AgentOutcome(true, result, outputs, audit)
                        }
                    }
                }
            }
            val summary = history.lastOrNull() ?: "Reached max agent steps ($boundedSteps)."
            if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.COMPLETED, summary)
            val audit = publishAudit(true, ScreenLoopFailureCode.MAX_STEPS_EXCEEDED, summary)
            return AgentOutcome(true, summary, outputs, audit)
        } catch (ce: CancellationException) {
            if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.CANCELLED, "Cancelled")
            publishAudit(false, ScreenLoopFailureCode.CANCELLED, "Cancelled")
            throw ce
        }
    }

    suspend fun runMorningBrief(goalLabel: String = "Morning Executive Brief"): AgentOutcome = withRegisteredRun {
        val steps = listOf(
            PlannedStep("Checking Weather", "get_weather", value = "morning", optional = true),
            PlannedStep("Reading Today's Calendar", "get_calendar_events", value = "today", optional = true),
            PlannedStep("Checking Pending Reminders", "list_reminders", optional = true),
            PlannedStep("Reading Health Summary", "get_health_summary", optional = true)
        )
        return executePlan(goalLabel, steps, aggregateBrief = true)
    }

    suspend fun runGarminHealthCopilot(goalLabel: String = "Garmin Health Inspection"): AgentOutcome = withRegisteredRun {
        val steps = listOf(
            PlannedStep("Opening Garmin Connect", "open_app", target = "Garmin Connect"),
            PlannedStep("Reading Garmin Health Screen", "read_screen_contents", optional = true),
            PlannedStep("Checking Health Connect Summary", "get_health_summary", optional = true)
        )
        val baseOutcome = executePlan(goalLabel, steps, aggregateBrief = true)
        if (!baseOutcome.success) return baseOutcome

        // Enrich summary with parsed Garmin screen metrics & Burmese health coaching if not already included
        val screenOutput = baseOutcome.stepOutputs.getOrNull(1).orEmpty()
        val parsed = GarminHealthInspector.parseScreenText(screenOutput)
        if (parsed.hasAnyMetric && !baseOutcome.summary.contains("အကြံပြုချက်")) {
            val advice = HealthAdviceEngine.generateGarminAwareAdvice(
                sleepHours = parsed.sleepHours ?: 0.0,
                steps = parsed.steps ?: 0,
                activeCalories = parsed.activeCalories ?: 0,
                workoutMinutes = parsed.workoutMinutes ?: 0,
                avgHeartRate = parsed.heartRate ?: parsed.restingHeartRate ?: 0,
                bodyBattery = parsed.bodyBattery ?: 0,
                stressScore = parsed.stressScore ?: 0,
                sleepScore = parsed.sleepScore ?: 0,
                restingHeartRate = parsed.restingHeartRate ?: 0,
                hrvStatus = parsed.hrvStatus.orEmpty(),
                spo2 = parsed.spo2 ?: 0
            )
            val enriched = "${baseOutcome.summary}\n\n💡 [Garmin ကျန်းမာရေး အကြံပြုချက်]:\n• $advice"
            if (publishProgress) {
                AgentProgressBus.finish(AgentProgressBus.AgentPhase.COMPLETED, enriched)
            }
            return baseOutcome.copy(summary = enriched)
        }
        return baseOutcome
    }

    suspend fun runResearchToNotion(topicQuery: String): AgentOutcome = withRegisteredRun {
        val cleanedTopic = extractTopic(topicQuery)
        if (publishProgress) {
            AgentProgressBus.startSteps(
                topicQuery,
                listOf(
                    AgentProgressBus.AgentStepProgress(0, "Searching: $cleanedTopic", "search_news"),
                    AgentProgressBus.AgentStepProgress(1, "Saving summary to Notion / Notes", "send_to_notion")
                )
            )
        }
        val outputs = mutableListOf<String>()
        try {
            currentCoroutineContext().ensureActive()
            if (cancelled.get()) return cancelledOutcome(outputs)

            if (publishProgress) AgentProgressBus.updateStep(0, AgentProgressBus.StepStatus.RUNNING)
            val searchTool = if (topicQuery.contains("သတင်း") || topicQuery.contains("news", true)) "search_news" else "web_search"
            val searchResult = executeTool(searchTool, cleanedTopic, null).orEmpty()
            if (searchResult.isBlank() || isApprovalOrBlocked(searchResult) || isActionFailure(searchResult)) {
                val blocked = isApprovalOrBlocked(searchResult)
                if (publishProgress) {
                    AgentProgressBus.updateStep(
                        0,
                        if (blocked) AgentProgressBus.StepStatus.BLOCKED else AgentProgressBus.StepStatus.FAILED,
                        searchResult.take(140)
                    )
                    AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, searchResult.ifBlank { "Search failed" })
                }
                if (searchResult.isNotBlank()) outputs += searchResult
                return AgentOutcome(false, searchResult.ifBlank { "အချက်အလက် ရှာမတွေ့ပါ။" }, outputs)
            }
            outputs += searchResult
            if (publishProgress) AgentProgressBus.updateStep(0, AgentProgressBus.StepStatus.DONE, searchResult.take(120))

            if (stepDelayMillis > 0) delay(stepDelayMillis)
            currentCoroutineContext().ensureActive()
            if (cancelled.get()) return cancelledOutcome(outputs)

            if (publishProgress) AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.RUNNING)
            val title = "AI Research: ${cleanedTopic.take(40)}"
            val notionResult = executeTool("send_to_notion", title, searchResult).orEmpty()
            if (isApprovalOrBlocked(notionResult)) {
                outputs += notionResult
                if (publishProgress) {
                    AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.BLOCKED, notionResult.take(140))
                    AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, notionResult)
                }
                return AgentOutcome(false, notionResult, outputs)
            }
            val savedMsg = if (notionResult.isNotBlank() && !isActionFailure(notionResult) && !notionResult.contains("Token", true)) {
                notionResult
            } else {
                // Graceful fallback to local Notes if Notion isn't connected
                executeTool("save_note", title, searchResult).orEmpty()
            }
            if (isApprovalOrBlocked(savedMsg)) {
                outputs += savedMsg
                if (publishProgress) {
                    AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.BLOCKED, savedMsg.take(140))
                    AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, savedMsg)
                }
                return AgentOutcome(false, savedMsg, outputs)
            }
            if (savedMsg.isBlank() || isActionFailure(savedMsg)) {
                if (savedMsg.isNotBlank()) outputs += savedMsg
                val failMsg = savedMsg.ifBlank { "မှတ်စု သိမ်းဆည်းမှု မအောင်မြင်ပါ။" }
                if (publishProgress) {
                    AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.FAILED, failMsg.take(140))
                    AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, failMsg)
                }
                return AgentOutcome(false, failMsg, outputs)
            }
            outputs += savedMsg
            if (publishProgress) {
                AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.DONE, savedMsg.take(120))
                val summary = "[$cleanedTopic] အချက်အလက်များကို ရှာဖွေပြီး သိမ်းဆည်းလိုက်ပါပြီ။\n$savedMsg"
                AgentProgressBus.finish(AgentProgressBus.AgentPhase.COMPLETED, summary)
            }
            return AgentOutcome(true, "[$cleanedTopic] ရှာဖွေပြီး သိမ်းဆည်းလိုက်ပါပြီ။\n${searchResult.take(240)}", outputs)
        } catch (ce: CancellationException) {
            if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.CANCELLED, "Cancelled")
            throw ce
        }
    }

    suspend fun runScreenCopilot(goal: String): AgentOutcome = withRegisteredRun {
        val steps = mutableListOf(
            PlannedStep("Inspecting active screen", "read_screen_contents")
        )
        val lower = goal.lowercase()
        when {
            lower.contains("scroll down") || lower.contains("အောက်") ->
                steps += PlannedStep("Scrolling down", "scroll_screen", target = "down")
            lower.contains("scroll up") || lower.contains("အပေါ်") ->
                steps += PlannedStep("Scrolling up", "scroll_screen", target = "up")
            lower.contains("back") || lower.contains("နောက်ဆုတ်") ->
                steps += PlannedStep("Navigating back", "perform_system_action", target = "back")
            lower.contains("home") || lower.contains("မူလ") ->
                steps += PlannedStep("Going Home", "perform_system_action", target = "home")
            lower.contains("notion") || lower.contains("သိမ်း") || lower.contains("save") -> {
                if (publishProgress) {
                    AgentProgressBus.startSteps(
                        goal,
                        listOf(
                            AgentProgressBus.AgentStepProgress(0, "Reading screen contents", "read_screen_contents"),
                            AgentProgressBus.AgentStepProgress(1, "Saving screen summary", "send_to_notion")
                        )
                    )
                }
                if (publishProgress) AgentProgressBus.updateStep(0, AgentProgressBus.StepStatus.RUNNING)
                val screenText = executeTool("read_screen_contents", null, null).orEmpty()
                if (screenText.isBlank() || isAccessibilityUnavailable(screenText) || screenText.contains("Accessibility", true) || isActionFailure(screenText)) {
                    if (publishProgress) {
                        AgentProgressBus.updateStep(0, AgentProgressBus.StepStatus.BLOCKED, screenText.take(140))
                        AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, screenText)
                    }
                    return AgentOutcome(false, screenText.ifBlank { "Accessibility Service ဖွင့်ရန် လိုအပ်ပါသည်။" }, listOf(screenText))
                }
                if (publishProgress) AgentProgressBus.updateStep(0, AgentProgressBus.StepStatus.DONE, "Screen captured")
                if (publishProgress) AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.RUNNING)
                val title = "Screen Capture Note"
                val notionRes = executeTool("send_to_notion", title, screenText.take(1500)).orEmpty()
                if (isApprovalOrBlocked(notionRes)) {
                    if (publishProgress) {
                        AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.BLOCKED, notionRes.take(140))
                        AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, notionRes)
                    }
                    return AgentOutcome(false, notionRes, listOf(screenText, notionRes))
                }
                val saved = if (notionRes.isNotBlank() && !isActionFailure(notionRes) && !notionRes.contains("Token", true)) {
                    notionRes
                } else {
                    executeTool("save_note", title, screenText.take(1500)).orEmpty()
                }
                if (isApprovalOrBlocked(saved)) {
                    if (publishProgress) {
                        AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.BLOCKED, saved.take(140))
                        AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, saved)
                    }
                    return AgentOutcome(false, saved, listOf(screenText, saved))
                }
                if (saved.isBlank() || isActionFailure(saved)) {
                    val failMsg = saved.ifBlank { "စခရင် မှတ်စု သိမ်းဆည်းမှု မအောင်မြင်ပါ။" }
                    if (publishProgress) {
                        AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.FAILED, failMsg.take(140))
                        AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, failMsg)
                    }
                    return AgentOutcome(false, failMsg, listOf(screenText, saved))
                }
                if (publishProgress) {
                    AgentProgressBus.updateStep(1, AgentProgressBus.StepStatus.DONE, saved.take(120))
                    AgentProgressBus.finish(AgentProgressBus.AgentPhase.COMPLETED, saved)
                }
                return AgentOutcome(true, "စခရင်ပေါ်ရှိ အချက်အလက်များကို သိမ်းဆည်းပြီးပါပြီ။\n$saved", listOf(screenText, saved))
            }
        }
        return executePlan(goal, steps)
    }

    suspend fun executePlan(
        goal: String,
        steps: List<PlannedStep>,
        aggregateBrief: Boolean = false
    ): AgentOutcome = withRegisteredRun {
        val bounded = steps.take(MAX_STEPS)
        if (bounded.isEmpty()) {
            if (publishProgress) AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, "No steps planned")
            return AgentOutcome(false, "လုပ်ဆောင်ရန် အဆင့်များ မရှိပါ။", emptyList())
        }

        if (publishProgress) {
            AgentProgressBus.startSteps(
                goal,
                bounded.mapIndexed { idx, s ->
                    AgentProgressBus.AgentStepProgress(idx, s.title, s.commandType)
                }
            )
        }

        val outputs = mutableListOf<String>()
        val summaryLines = mutableListOf<String>()
        var allOk = true

        try {
            for ((idx, step) in bounded.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (cancelled.get()) return cancelledOutcome(outputs)

                if (publishProgress) {
                    AgentProgressBus.updateStep(idx, AgentProgressBus.StepStatus.RUNNING)
                }

                val canonicalStepCmd = com.example.voicebrainlive.commands.CommandSafetyPolicy.canonical(step.commandType)
                if (canonicalStepCmd !in ScreenActionSafetyGate.GUARD_BACKED_DIRECT_COMMANDS) {
                    val gate = ScreenActionSafetyGate.evaluate(step.commandType, step.target, step.value)
                    if (gate.requiresConfirmation) {
                        if (publishProgress) {
                            AgentProgressBus.updateStep(idx, AgentProgressBus.StepStatus.BLOCKED, gate.burmeseConfirmationMessage.take(140))
                            AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, gate.burmeseConfirmationMessage)
                        }
                        outputs += gate.burmeseConfirmationMessage
                        return AgentOutcome(false, gate.burmeseConfirmationMessage, outputs)
                    }
                }

                var rawResult = executeTool(step.commandType, step.target, step.value).orEmpty()
                if (cancelled.get()) return cancelledOutcome(outputs)
                var raw = WeatherNarrative.formatIfStructured(rawResult)
                var blocked = isApprovalOrBlocked(raw)
                var failed = !blocked && isActionFailure(raw)

                // Bounded retry: 1 retry on transient action failure after a short wait
                if (failed && isTransientFailure(raw) && !cancelled.get()) {
                    val retryWaitMs = stepDelayMillis.coerceIn(0L, 300L)
                    if (retryWaitMs > 0L) delay(retryWaitMs)
                    currentCoroutineContext().ensureActive()
                    if (cancelled.get()) return cancelledOutcome(outputs)
                    rawResult = executeTool(step.commandType, step.target, step.value).orEmpty()
                    if (cancelled.get()) return cancelledOutcome(outputs)
                    raw = WeatherNarrative.formatIfStructured(rawResult)
                    blocked = isApprovalOrBlocked(raw)
                    failed = !blocked && isActionFailure(raw)
                }

                if (blocked) {
                    if (publishProgress) {
                        AgentProgressBus.updateStep(idx, AgentProgressBus.StepStatus.BLOCKED, raw.take(140))
                        AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, raw)
                    }
                    outputs += raw
                    return AgentOutcome(false, raw, outputs)
                }

                if ((failed || raw.isBlank()) && !step.optional) {
                    allOk = false
                    val failDetail = raw.ifBlank { "${step.title} မအောင်မြင်ပါ။" }
                    if (publishProgress) {
                        AgentProgressBus.updateStep(idx, AgentProgressBus.StepStatus.FAILED, failDetail.take(140))
                        AgentProgressBus.finish(AgentProgressBus.AgentPhase.FAILED, failDetail)
                    }
                    if (raw.isNotBlank()) outputs += raw
                    return AgentOutcome(false, failDetail, outputs)
                }

                if (raw.isNotBlank()) {
                    outputs += raw
                    summaryLines += "• ${step.title}: ${raw.take(360)}"
                } else if (!step.optional) {
                    allOk = false
                }

                if (publishProgress) {
                    AgentProgressBus.updateStep(
                        idx,
                        if (failed || raw.isBlank()) AgentProgressBus.StepStatus.FAILED else AgentProgressBus.StepStatus.DONE,
                        raw.take(120)
                    )
                }

                if (stepDelayMillis > 0 && idx < bounded.lastIndex) {
                    val isGarminLaunch = step.commandType.equals("open_app", ignoreCase = true) &&
                        (step.target?.contains("garmin", ignoreCase = true) == true ||
                            step.target?.contains("germin", ignoreCase = true) == true)
                    delay(if (isGarminLaunch) 2_400L else stepDelayMillis)
                }
            }

            val hasRequiredSteps = bounded.any { !it.optional }
            val overallSuccess = if (hasRequiredSteps) allOk else outputs.isNotEmpty()
            val finalSummary = if (aggregateBrief) {
                buildExecutiveSummary(summaryLines)
            } else {
                summaryLines.joinToString("\n").ifBlank {
                    if (overallSuccess) "AI Agent လုပ်ငန်းစဉ် ပြီးဆုံးပါပြီ။" else "AI Agent လုပ်ငန်းစဉ် မအောင်မြင်ပါ။"
                }
            }

            if (publishProgress) {
                AgentProgressBus.finish(
                    if (overallSuccess) AgentProgressBus.AgentPhase.COMPLETED else AgentProgressBus.AgentPhase.FAILED,
                    finalSummary
                )
            }
            return AgentOutcome(overallSuccess, finalSummary, outputs)
        } catch (ce: CancellationException) {
            if (publishProgress) {
                AgentProgressBus.finish(AgentProgressBus.AgentPhase.CANCELLED, "Cancelled")
            }
            throw ce
        }
    }

    internal fun parseExplicitSteps(spec: String): List<PlannedStep> {
        return spec.split(";")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .take(MAX_STEPS)
            .map { entry ->
                val parts = entry.split(":", limit = 3).map { it.trim() }
                val cmd = parts[0]
                val target = parts.getOrNull(1)?.takeIf { it.isNotBlank() }
                val value = parts.getOrNull(2)?.takeIf { it.isNotBlank() }
                PlannedStep(
                    title = cmd.replace('_', ' ').replaceFirstChar { it.uppercase() },
                    commandType = cmd,
                    target = target,
                    value = value
                )
            }
    }

    internal fun inferMultiStepPlan(goal: String): List<PlannedStep> {
        val lower = goal.lowercase()
        val steps = mutableListOf<PlannedStep>()
        // Example: "YouTube ဖွင့်ပြီး Myanmar lo-fi ရှာ" or "open youtube and search lofi"
        val youtubeMatch = Regex("""(?:youtube|ယူကျု)\s*(?:ဖွင့်(?:ပေး)?(?:ပြီး|ပီး)?|open)?\s*(?:and\s*)?(?:search|play|ရှာ)?\s*(.+)""", RegexOption.IGNORE_CASE).find(goal)
        if (youtubeMatch != null && (lower.contains("youtube") || lower.contains("ယူကျု"))) {
            val query = youtubeMatch.groupValues[1].trim()
            if (query.isNotBlank() && query.length > 2) {
                steps += PlannedStep("Opening YouTube & searching", "play_youtube", target = query)
                return steps
            }
        }
        return steps
    }

    private fun isMorningBriefGoal(lower: String): Boolean =
        lower.contains("morning brief") ||
            lower.contains("daily brief") ||
            lower.contains("brief me") ||
            lower.contains("executive brief") ||
            lower.contains("မနက်ခင်း အစီအစဉ်") ||
            lower.contains("ဒီနေ့ အစီအစဉ်") ||
            lower.contains("အစီရင်ခံ")

    private fun isResearchToNotionGoal(lower: String): Boolean =
        (lower.contains("notion") || lower.contains("မှတ်စု") || lower.contains("save")) &&
            (lower.contains("search") || lower.contains("news") || lower.contains("research") ||
                lower.contains("ရှာ") || lower.contains("သတင်း"))

    private fun isGarminHealthGoal(lower: String): Boolean =
        lower.contains("garmin") ||
            lower.contains("germin") ||
            lower.contains("ဂါမင်") ||
            lower.contains("body battery") ||
            lower.contains("ဘော်ဒီဘက်ထရီ") ||
            (lower.contains("health") && lower.contains("open")) ||
            (lower.contains("ကျန်းမာရေး") && (lower.contains("ဖွင့်") || lower.contains("စစ်")))

    private fun isScreenCopilotGoal(lower: String): Boolean =
        lower.contains("screen") || lower.contains("စခရင်") || lower.contains("ဖန်သားပြင်")

    private fun extractTopic(goal: String): String {
        return goal
            .replace(Regex("""(?i)\b(search|news|research|and|save|to|notion|please|about|for)\b"""), " ")
            .replace(Regex("""(သတင်း|ရှာပြီး|ရှာပီး|ရှာပေး|မှတ်စု|သိမ်းပေး|သိမ်း|ထဲ|ကို|အကြောင်း)"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .ifBlank { "today world technology news" }
    }

    private fun buildExecutiveSummary(lines: List<String>): String {
        if (lines.isEmpty()) return "လက်ရှိ အစီအစဉ် အချက်အလက် မရှိသေးပါ။"
        return "📋 J.A.R.V.I.S. Executive Brief:\n" + lines.joinToString("\n")
    }

    private suspend fun runLlmScreenLoop(goal: String, apiKey: String): AgentOutcome? {
        var plannerUnavailable = false
        val outcome = runIterativeScreenLoop(goal = goal, maxSteps = MAX_STEPS) { g, screenDump, _, history ->
            val decision = withContext(Dispatchers.IO) {
                goalPlanner.planNextScreenAction(g, screenDump, history, apiKey)
            }
            if (decision == null) {
                plannerUnavailable = history.isEmpty()
                AgentLoopDecision.Abort("AI Agent သည် လက်ရှိ စခရင်ပေါ်ရှိ နောက်တစ်ဆင့်ကို မဆုံးဖြတ်နိုင်ပါ။")
            } else {
                decision.toLoopDecision()
            }
        }
        return if (plannerUnavailable && !outcome.success) null else outcome
    }

    private fun needsDynamicScreenReasoning(lower: String): Boolean {
        val isSimpleScroll = lower.contains("scroll down") || lower.contains("အောက်") ||
            lower.contains("scroll up") || lower.contains("အပေါ်")
        val isSimpleNav = lower.contains("back") || lower.contains("နောက်ဆုတ်") ||
            lower.contains("home") || lower.contains("မူလ")
        val isSimpleSave = lower.contains("notion") || lower.contains("သိမ်း") || lower.contains("save")
        return !isSimpleScroll && !isSimpleNav && !isSimpleSave
    }

    private fun isScreenInteractionCommand(cmd: String): Boolean =
        cmd.lowercase() in setOf(
            "click_text",
            "click_at",
            "input_text",
            "scroll_screen",
            "read_screen_contents",
            "long_click",
            "double_click"
        )

    private fun isTransientFailure(output: String): Boolean =
        isActionFailure(output) &&
            !isApprovalOrBlocked(output) &&
            !isAccessibilityUnavailable(output) &&
            !output.startsWith("Invalid coordinates", ignoreCase = true) &&
            !output.contains("Token", ignoreCase = true) &&
            !output.contains("permission", ignoreCase = true)

    private fun isApprovalOrBlocked(output: String): Boolean =
        output.startsWith("NEEDS_APPROVAL", ignoreCase = true) ||
            output.startsWith("BLOCKED", ignoreCase = true)

    private fun isBlockedOrFailed(output: String): Boolean =
        output.startsWith("FAILED", ignoreCase = true) ||
            output.startsWith("Error", ignoreCase = true)

    private fun isActionFailure(output: String): Boolean =
        isBlockedOrFailed(output) ||
            output.contains("ရှာမတွေ့ပါ") ||
            output.contains("မတွေ့ပါ") ||
            output.contains("မအောင်မြင်ပါ") ||
            output.startsWith("Failed to", ignoreCase = true) ||
            output.startsWith("Invalid coordinates", ignoreCase = true)

    private fun isAccessibilityUnavailable(screenDump: String): Boolean =
        (screenDump.contains("Accessibility", ignoreCase = true) && screenDump.contains("Settings", ignoreCase = true)) ||
            screenDump.contains("Accessibility Service ခွင့်ပြုချက် ပိတ်ထား")

    private fun normalizeScreenFingerprint(screenDump: String): String =
        screenDump.trim().replace(Regex("\\s+"), " ")

    private fun nanosToMs(nanos: Long): Long = (nanos.coerceAtLeast(0L)) / 1_000_000L

    private fun cancelledOutcome(outputs: List<String>) =
        AgentOutcome(false, "AI Agent လုပ်ငန်းစဉ်ကို ရပ်တန့်လိုက်ပါပြီ။", outputs)
}
