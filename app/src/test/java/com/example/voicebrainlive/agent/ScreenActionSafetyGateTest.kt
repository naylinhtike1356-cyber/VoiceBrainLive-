package com.example.voicebrainlive.agent

import com.example.voicebrainlive.commands.CommandSafetyPolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ScreenActionSafetyGateTest {

    @Before
    fun setUp() {
        AgentProgressBus.reset()
    }

    @Test
    fun gatesSendActionsWithBurmeseConfirmation() {
        val direct = ScreenActionSafetyGate.evaluate("send_sms", "0912345678", "Hello")
        assertTrue(direct.requiresConfirmation)
        assertEquals(SafetyRiskCategory.SEND, direct.category)
        assertTrue(direct.burmeseConfirmationMessage.startsWith("NEEDS_APPROVAL:"))
        assertTrue(direct.burmeseConfirmationMessage.contains("ပေးပို့ခြင်း"))

        val uiEn = ScreenActionSafetyGate.evaluate("click_text", "Send")
        assertTrue(uiEn.requiresConfirmation)
        assertEquals(SafetyRiskCategory.SEND, uiEn.category)

        val uiMy = ScreenActionSafetyGate.evaluate("click_text", "ပို့မည်")
        assertTrue(uiMy.requiresConfirmation)
        assertEquals(SafetyRiskCategory.SEND, uiMy.category)

        val indexed = ScreenActionSafetyGate.evaluate(
            commandType = "click_text",
            target = "#2",
            screenContext = "[#1] Cancel (Button)\n[#2] Send (Button) [Clickable] [Pos: 900,1800]"
        )
        assertTrue(indexed.requiresConfirmation)
        assertEquals(SafetyRiskCategory.SEND, indexed.category)
        assertTrue(indexed.burmeseConfirmationMessage.contains("Send"))
    }

    @Test
    fun gatesDeleteActionsWithBurmeseConfirmation() {
        val direct = ScreenActionSafetyGate.evaluate("delete_note", "Shopping list")
        assertTrue(direct.requiresConfirmation)
        assertEquals(SafetyRiskCategory.DELETE, direct.category)
        assertTrue(direct.burmeseConfirmationMessage.contains("ဖျက်သိမ်းခြင်း"))

        val uiEn = ScreenActionSafetyGate.evaluate("click_text", "Delete")
        assertTrue(uiEn.requiresConfirmation)
        assertEquals(SafetyRiskCategory.DELETE, uiEn.category)

        val uiMy = ScreenActionSafetyGate.evaluate("click_text", "ဖျက်မည်")
        assertTrue(uiMy.requiresConfirmation)
        assertEquals(SafetyRiskCategory.DELETE, uiMy.category)
    }

    @Test
    fun gatesPayActionsWithBurmeseConfirmationAndClassifiesPolicySensitive() {
        for (cmd in listOf("pay", "transfer_money", "purchase", "checkout", "confirm_payment")) {
            assertEquals(CommandSafetyPolicy.Classification.SENSITIVE, CommandSafetyPolicy.classify(cmd))
            val direct = ScreenActionSafetyGate.evaluate(cmd, "50000 Ks")
            assertTrue(direct.requiresConfirmation)
            assertEquals(SafetyRiskCategory.PAY, direct.category)
            assertTrue(direct.burmeseConfirmationMessage.contains("ငွေပေးချေခြင်း"))
        }

        for (label in listOf("Pay 50,000 Ks", "ငွေပေးချေမည်", "Buy Now", "Checkout")) {
            val ui = ScreenActionSafetyGate.evaluate("click_text", label)
            assertTrue("Expected PAY gate for $label", ui.requiresConfirmation)
            assertEquals(SafetyRiskCategory.PAY, ui.category)
        }
    }

    @Test
    fun safeNavigationReadAndTeachModeDoNotFalseTrigger() {
        assertFalse(ScreenActionSafetyGate.evaluate("read_screen_contents", null).requiresConfirmation)
        assertFalse(ScreenActionSafetyGate.evaluate("teach_tap", "Pay Now").requiresConfirmation)
        assertFalse(ScreenActionSafetyGate.evaluate("click_text", "Next").requiresConfirmation)
        assertFalse(ScreenActionSafetyGate.evaluate("click_text", "Display Settings").requiresConfirmation)
        assertFalse(ScreenActionSafetyGate.evaluate("scroll_screen", "down").requiresConfirmation)
    }

    @Test
    fun iterativeScreenLoopHaltsBeforeExecutingGatedAction() = runBlocking {
        val executedTools = mutableListOf<String>()
        val engine = AutonomousAgentEngine(
            executeTool = { cmd, target, _ ->
                executedTools += "$cmd:${target.orEmpty()}"
                if (cmd == "read_screen_contents") "[#1] Order Summary\n[#2] Pay 50,000 Ks (Button)" else "ok"
            },
            publishProgress = true,
            stepDelayMillis = 0L
        )

        val outcome = engine.runIterativeScreenLoop("Pay order") { _, _, _, _ ->
            AutonomousAgentEngine.AgentLoopDecision.Act("Tap Pay", "click_text", target = "#2")
        }

        assertFalse(outcome.success)
        assertTrue(outcome.summary.startsWith("NEEDS_APPROVAL:"))
        assertTrue(outcome.summary.contains("ငွေပေးချေခြင်း"))
        assertEquals(listOf("read_screen_contents:"), executedTools)
        assertEquals(ScreenLoopFailureCode.NEEDS_APPROVAL, outcome.audit?.failureCode)
        assertEquals(AgentProgressBus.StepStatus.BLOCKED, AgentProgressBus.state.value.steps.single().status)
    }
}
