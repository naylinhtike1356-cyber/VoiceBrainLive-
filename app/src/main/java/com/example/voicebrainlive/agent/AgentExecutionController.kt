package com.example.voicebrainlive.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Global coordinator for active [AutonomousAgentEngine] runs.
 * Enables < 1s cancellation from spoken "ရပ်" transcripts, notification Stop button,
 * or HUD Stop controls.
 */
object AgentExecutionController {

    data class ActiveRun(
        val token: Long,
        val engine: AutonomousAgentEngine,
        val job: Job?,
        val onCancel: (() -> Unit)? = null
    )

    data class InterruptResult(
        val hadActiveWork: Boolean,
        val cancelledRuns: Int,
        val elapsedMs: Long
    )

    private val nextToken = AtomicLong(1L)
    private val activeRuns = CopyOnWriteArrayList<ActiveRun>()
    private val stopListeners = CopyOnWriteArrayList<Pair<Long, (String) -> Unit>>()

    private val BURMESE_STOP_PHRASES = listOf(
        "ရပ်လိုက်တော့",
        "ရပ်လိုက်",
        "ရပ်တော့",
        "ရပ်ပါ",
        "ခဏရပ်",
        "အေးဂျင့်ရပ်",
        "မလုပ်တော့နဲ့",
        "မလုပ်နဲ့",
        "တော်ပြီ",
        "ပယ်ဖျက်",
        "ရပ်"
    )

    private val ENGLISH_STOP_PHRASES = setOf(
        "stop",
        "stop now",
        "stop agent",
        "halt",
        "abort",
        "cancel"
    )

    private val ENGLISH_STOP_WORD_REGEX = Regex("""\b(stop|halt|abort|cancel)\b""", RegexOption.IGNORE_CASE)

    fun register(
        engine: AutonomousAgentEngine,
        job: Job?,
        onCancel: (() -> Unit)? = null
    ): Long {
        val token = nextToken.getAndIncrement()
        activeRuns += ActiveRun(token, engine, job, onCancel)
        return token
    }

    fun unregister(token: Long) {
        activeRuns.removeAll { it.token == token }
    }

    fun hasActiveRuns(): Boolean = activeRuns.isNotEmpty()

    fun addStopListener(listener: (String) -> Unit): Long {
        val id = nextToken.getAndIncrement()
        stopListeners += id to listener
        return id
    }

    fun removeStopListener(id: Long) {
        stopListeners.removeAll { it.first == id }
    }

    /**
     * Immediately halts all active agent loops, cancels coroutine jobs, dismisses any Teach overlay,
     * and notifies registered voice/tool transports.
     */
    fun requestStop(
        reason: String = "AI Agent လုပ်ငန်းစဉ်ကို ရပ်တန့်လိုက်ပါပြီ။"
    ): InterruptResult {
        val startNanos = System.nanoTime()
        val snapshot = activeRuns.toList()
        var cancelledCount = 0

        for (run in snapshot) {
            runCatching { run.engine.cancel() }
            runCatching { run.job?.cancel(CancellationException(reason)) }
            runCatching { run.onCancel?.invoke() }
            cancelledCount++
        }

        val hadBusWork = AgentProgressBus.state.value.isRunning
        val hadTeachOverlay = TeachModeOverlayController.isShowing()
        runCatching { TeachModeOverlayController.dismiss() }

        if (hadBusWork) {
            AgentProgressBus.finish(AgentProgressBus.AgentPhase.CANCELLED, reason)
        }

        for ((_, listener) in stopListeners) {
            runCatching { listener(reason) }
        }

        val elapsedMs = ((System.nanoTime() - startNanos).coerceAtLeast(0L)) / 1_000_000L
        return InterruptResult(
            hadActiveWork = cancelledCount > 0 || hadBusWork || hadTeachOverlay,
            cancelledRuns = cancelledCount,
            elapsedMs = elapsedMs
        )
    }

    /**
     * Detects explicit spoken or typed stop commands without false-triggering on normal sentences
     * (e.g. "nonstop", "desktop", or weather queries).
     */
    fun isStopCommand(transcript: String): Boolean {
        val cleaned = transcript.trim()
            .lowercase()
            .trim('.', ',', '!', '?', '။', '၊', '"', '\'')
            .replace(Regex("\\s+"), " ")
        if (cleaned.isBlank()) return false

        if (cleaned in ENGLISH_STOP_PHRASES) return true
        if (BURMESE_STOP_PHRASES.any { cleaned == it }) return true

        // Short spoken command tolerance (e.g. "agent ရပ်", "ရပ်လိုက်ပါ", "please stop")
        if (cleaned.length <= 24) {
            if (BURMESE_STOP_PHRASES.any { cleaned.contains(it) }) return true
            if (ENGLISH_STOP_WORD_REGEX.containsMatchIn(cleaned)) return true
        }
        return false
    }
}
