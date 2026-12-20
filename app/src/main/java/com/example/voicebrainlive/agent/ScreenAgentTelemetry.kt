package com.example.voicebrainlive.agent

/**
 * Failure classification for [AutonomousAgentEngine.runIterativeScreenLoop].
 */
enum class ScreenLoopFailureCode {
    NONE,
    ACCESSIBILITY_OFF,
    SAFETY_BLOCKED,
    NEEDS_APPROVAL,
    TARGET_NOT_FOUND,
    ACTION_FAILED,
    NO_SCREEN_CHANGE,
    STUCK_LOOP,
    CANCELLED,
    MAX_STEPS_EXCEEDED
}

/**
 * Per-step Observe -> Reason -> Act -> Verify timing and outcome audit.
 */
data class ScreenStepAudit(
    val stepIndex: Int,
    val title: String,
    val commandType: String,
    val observeMs: Long,
    val reasonMs: Long,
    val actMs: Long,
    val verifyMs: Long,
    val totalStepMs: Long,
    val screenChanged: Boolean,
    val failureCode: ScreenLoopFailureCode,
    val detail: String
)

/**
 * Full-run audit report produced by [AutonomousAgentEngine.runIterativeScreenLoop].
 */
data class ScreenLoopAuditReport(
    val goal: String,
    val success: Boolean,
    val totalLoopMs: Long,
    val stepCount: Int,
    val steps: List<ScreenStepAudit>,
    val failureCode: ScreenLoopFailureCode,
    val summary: String
)
