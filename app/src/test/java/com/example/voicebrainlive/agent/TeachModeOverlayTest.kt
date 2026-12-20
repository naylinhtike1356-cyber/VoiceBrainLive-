package com.example.voicebrainlive.agent

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.voicebrainlive.commands.CommandSafetyPolicy
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class TeachModeOverlayTest {

    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        AgentProgressBus.reset()
        TeachModeOverlayController.overlayPresenter = null
        TeachModeOverlayController.dismiss()
    }

    @After
    fun tearDown() {
        TeachModeOverlayController.overlayPresenter = null
        TeachModeOverlayController.dismiss()
    }

    @Test
    fun teachTapIsClassifiedAsSafeAndNeverMutates() {
        assertEquals(CommandSafetyPolicy.Classification.SAFE, CommandSafetyPolicy.classify("teach_tap"))
        assertEquals(CommandSafetyPolicy.Classification.SAFE, CommandSafetyPolicy.classify("show_tap_guide"))
        assertEquals(CommandSafetyPolicy.Classification.SAFE, CommandSafetyPolicy.classify("dismiss_teach_guide"))
        assertFalse(CommandSafetyPolicy.requiresConfirmation("teach_tap"))
    }

    @Test
    fun iterativeScreenLoopInTeachModeRedirectsClicksToTeachTapAndNeverTaps() = runBlocking {
        val executedCommands = mutableListOf<String>()
        var capturedTarget: TeachTarget? = null
        TeachModeOverlayController.overlayPresenter = { _, target ->
            capturedTarget = target
            true
        }

        val engine = AutonomousAgentEngine(
            executeTool = { cmd, target, value ->
                executedCommands += "$cmd:${target.orEmpty()}:${value.orEmpty()}"
                when (cmd) {
                    "read_screen_contents" -> "[#1] Save Draft (Button) [Pos: 540,1200]"
                    "teach_tap" -> {
                        TeachModeOverlayController.show(
                            app,
                            TeachTarget(
                                x = 540f,
                                y = 1200f,
                                burmeseLabel = value ?: "ဒီနေရာကို နှိပ်ပါ",
                                targetElementText = target.orEmpty()
                            )
                        )
                        "\"$target\" နေရာကို စခရင်ပေါ်မှာ စက်ဝိုင်းဝိုင်းပြီး ပြပေးထားပါပြီ။"
                    }
                    else -> error("Should never tap directly in Teach Mode: $cmd")
                }
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runIterativeScreenLoop(
            goal = "Show where to tap Save Draft",
            teachMode = true
        ) { _, _, _, _ ->
            AutonomousAgentEngine.AgentLoopDecision.Act(
                title = "Tap Save Draft",
                commandType = "click_text",
                target = "Save Draft"
            )
        }

        assertTrue(outcome.success)
        assertTrue(executedCommands.none { it.startsWith("click_text:") || it.startsWith("click_at:") })
        assertTrue(executedCommands.any { it.startsWith("teach_tap:Save Draft:") })
        assertNotNull(capturedTarget)
        assertEquals(540f, capturedTarget!!.x)
        assertEquals(1200f, capturedTarget!!.y)
        assertTrue(capturedTarget!!.burmeseLabel.contains("Save Draft"))
        assertTrue(TeachModeOverlayController.isShowing())
    }

    @Test
    fun controllerUpdatesActiveTargetWithExactCoordsAndClearsOnDismiss() {
        var presented: TeachTarget? = null
        TeachModeOverlayController.overlayPresenter = { _, target ->
            presented = target
            true
        }

        val target = TeachTarget(
            x = 320f,
            y = 880f,
            burmeseLabel = "ဒီခလုတ်ကို နှိပ်ပါ",
            targetElementText = "Confirm"
        )
        assertTrue(TeachModeOverlayController.show(app, target))
        assertEquals(target, presented)
        assertEquals(target, TeachModeOverlayController.activeTarget.value)
        assertTrue(TeachModeOverlayController.isShowing())

        TeachModeOverlayController.dismiss()
        assertNull(TeachModeOverlayController.activeTarget.value)
        assertFalse(TeachModeOverlayController.isShowing())
    }
}
