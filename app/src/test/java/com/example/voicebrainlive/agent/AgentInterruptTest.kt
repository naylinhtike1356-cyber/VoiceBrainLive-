package com.example.voicebrainlive.agent

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.voicebrainlive.VoiceLiveService
import com.example.voicebrainlive.commands.ConnectionEpoch
import com.example.voicebrainlive.gemini.OrderedVoiceTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AgentInterruptTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        AgentProgressBus.reset()
        TeachModeOverlayController.overlayPresenter = null
        TeachModeOverlayController.dismiss()
    }

    @After
    fun tearDown() {
        AgentExecutionController.requestStop("Test cleanup")
        TeachModeOverlayController.overlayPresenter = null
        TeachModeOverlayController.dismiss()
        AgentProgressBus.reset()
    }

    @Test
    fun recognizesBurmeseAndEnglishStopCommandsWithoutFalsePositives() {
        for (phrase in listOf("ရပ်", "ရပ်ပါ", "ရပ်လိုက်", "ရပ်တော့", "မလုပ်နဲ့", "stop", "cancel", "halt")) {
            assertTrue("Expected stop command for '$phrase'", AgentExecutionController.isStopCommand(phrase))
        }
        for (phrase in listOf("မနက်ခင်း ရာသီဥတု ပြောပြ", "nonstop music", "open desktop")) {
            assertFalse("Unexpected stop command for '$phrase'", AgentExecutionController.isStopCommand(phrase))
        }
    }

    @Test
    fun spokenStopHaltsRunningAgentLoopWithinOneSecond() = runBlocking {
        val stepStarted = CompletableDeferred<Unit>()
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                if (cmd == "read_screen_contents") {
                    "[#1] Loading"
                } else {
                    stepStarted.complete(Unit)
                    delay(5_000L)
                    "done"
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val job = launch(Dispatchers.Default) {
            engine.runIterativeScreenLoop("Long running screen action") { _, _, _, _ ->
                AutonomousAgentEngine.AgentLoopDecision.Act("Wait step", "scroll_screen", target = "down")
            }
        }

        withTimeout(2_000L) { stepStarted.await() }
        assertTrue(AgentExecutionController.hasActiveRuns())

        val startNanos = System.nanoTime()
        val interruptResult = AgentExecutionController.requestStop("ရပ်")
        withTimeout(1_000L) { job.join() }
        val haltMs = (System.nanoTime() - startNanos) / 1_000_000L
        println("INTERRUPT_BENCHMARK haltMs=$haltMs signalMs=${interruptResult.elapsedMs}")

        assertTrue(interruptResult.hadActiveWork)
        assertTrue("Expected haltMs < 1000ms, was $haltMs ms", haltMs < 1_000L)
        assertEquals(AgentProgressBus.AgentPhase.CANCELLED, AgentProgressBus.state.value.phase)
        assertFalse(AgentExecutionController.hasActiveRuns())
    }

    @Test
    fun orderedVoiceTransportCancelAllActiveHaltsInFlightToolWithoutClosingSession() = runBlocking {
        val epochs = ConnectionEpoch()
        val epoch = epochs.open(null)
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        val executions = mutableListOf<String>()
        val results = mutableListOf<String>()
        var cancelledCallbacks = 0

        val transport = OrderedVoiceTransport(
            epochs = epochs,
            epoch = epoch,
            scope = scope,
            processFrame = {},
            executeTool = { call ->
                executions += call.id
                if (call.id == "long_call") awaitCancellation()
                "ok"
            },
            deliverTool = { call, result -> results += "${call.id}:$result" },
            onOverload = {},
            onDrop = {},
            onCancel = { cancelledCallbacks++ }
        )

        try {
            assertTrue(transport.offerTool(OrderedVoiceTransport.Call("long_call", "execute_phone_command", "{}")))
            val cancelledCount = transport.cancelAllActive()
            assertEquals(1, cancelledCount)
            assertEquals(1, cancelledCallbacks)

            assertTrue(transport.offerTool(OrderedVoiceTransport.Call("next_call", "execute_phone_command", "{}")))
            assertEquals(listOf("long_call", "next_call"), executions)
            assertEquals(listOf("next_call:ok"), results)
        } finally {
            epochs.close()
        }
    }

    @Test
    fun voiceLiveServiceNotificationIncludesStopActionAndHaltsActiveAgent() = runBlocking {
        val runningState = AgentProgressBus.AgentExecutionState(
            phase = AgentProgressBus.AgentPhase.EXECUTING,
            goal = "Open settings",
            steps = emptyList()
        )
        val notification = VoiceLiveService.buildServiceNotification(app, runningState)
        val stopAction = notification.actions?.firstOrNull { it.title?.toString()?.contains("ရပ်") == true }
        assertNotNull("Expected notification stop action with Burmese 'ရပ်' label", stopAction)
        val savedIntent = shadowOf(stopAction!!.actionIntent).savedIntent
        assertEquals(VoiceLiveService.ACTION_STOP_AGENT, savedIntent.action)

        val stepStarted = CompletableDeferred<Unit>()
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, _, _ ->
                if (cmd == "read_screen_contents") "[#1] Item"
                else {
                    stepStarted.complete(Unit)
                    delay(5_000L)
                    "done"
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val agentJob = launch(Dispatchers.Default) {
            engine.runIterativeScreenLoop("Notification stop test") { _, _, _, _ ->
                AutonomousAgentEngine.AgentLoopDecision.Act("Scroll", "scroll_screen", target = "down")
            }
        }
        withTimeout(2_000L) { stepStarted.await() }

        val controller = Robolectric.buildService(VoiceLiveService::class.java).create()
        try {
            val startNanos = System.nanoTime()
            controller.get().onStartCommand(
                Intent(app, VoiceLiveService::class.java).setAction(VoiceLiveService.ACTION_STOP_AGENT),
                0,
                1
            )
            withTimeout(1_000L) { agentJob.join() }
            val haltMs = (System.nanoTime() - startNanos) / 1_000_000L
            assertTrue("Expected notification stop haltMs < 1000ms, was $haltMs ms", haltMs < 1_000L)
            assertEquals(AgentProgressBus.AgentPhase.CANCELLED, AgentProgressBus.state.value.phase)
        } finally {
            controller.destroy()
        }
    }
}
