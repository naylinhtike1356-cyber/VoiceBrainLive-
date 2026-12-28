package com.example.voicebrainlive.routines

import android.app.Application
import android.widget.Button
import com.example.voicebrainlive.agent.ScreenActionSafetyGate
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConditionRuleTest {
    private val state=DeviceState(LocalDateTime.of(2026,12,28,22,0),false,true,true,19)
    private val night=ConditionRule(name="Night",screenOn=false,plugged=true,wifi=true,below=20,
        start=1320,end=360,days=1,enter="get_battery_status;get_current_time",leave="get_current_date")
    private val app get()=RuntimeEnvironment.getApplication()

    @Test fun overnightBelongsToTheStartingWeekdayAndExitOccursOnce() {
        assertEquals(ConditionRule.Change.ENTER,night.transition(state,false))
        assertEquals(ConditionRule.Change.NONE,night.transition(state,true))
        assertTrue(night.matches(state.copy(now=state.now.plusHours(7))))
        val end=state.copy(now=state.now.plusHours(8))
        assertEquals(ConditionRule.Change.LEAVE,night.transition(end,true))
        assertEquals(ConditionRule.Change.NONE,night.transition(end,false))
        assertFalse(night.matches(state.copy(now=state.now.plusDays(1))))
        assertFalse(night.matches(state.copy(now=state.now.minusMinutes(1))))
    }

    @Test fun allFiltersMustMatchAndMissingDataCannotTriggerAnExit() {
        assertFalse(night.matches(state.copy(plugged=false)))
        assertFalse(night.matches(state.copy(screenOn=true)))
        assertFalse(night.matches(state.copy(wifi=false)))
        assertFalse(night.matches(state.copy(battery=20)))
        assertEquals(ConditionRule.Change.NONE,night.transition(state.copy(battery=null),true))
        assertEquals(ConditionRule.Change.NONE,night.transition(state.copy(wifi=null),true))
        assertFalse(night.copy(enabled=false).matches(state))
    }

    @Test fun invalidOrSensitiveInstructionsCannotBeSaved() {
        assertEquals(night,ConditionRule.decode(night.encode()))
        assertFalse(night.copy(days=0).valid())
        assertFalse(night.copy(start=1440).valid())
        assertFalse(ConditionRule(name="always",enter="set_volume:50").valid())
        for (token in listOf("send_sms","make_call","click_text","set_volume:101","battery_below:10;volume","run_macro")) {
            assertFalse(night.copy(enter=token).valid())
            assertFalse(night.copy(leave=token).valid())
        }
        assertNull(ConditionRule.decode("{}"))
    }

    @Test fun persistedClaimBlocksDuplicatesAndStaleEdits() {
        assertTrue(ConditionStore.save(app,null,night))
        assertEquals(ConditionRule.Change.ENTER,ConditionStore.claim(app,night,state))
        assertEquals(ConditionRule.Change.NONE,ConditionStore.claim(app,night,state))
        assertTrue(ConditionStore.active(app,night.id))
        assertEquals(ConditionRule.Change.LEAVE,ConditionStore.claim(app,night,state.copy(screenOn=true)))
        assertTrue(ConditionStore.save(app,night,night.copy(enabled=false)))
        assertFalse(ConditionStore.save(app,night,null))
        assertEquals(ConditionRule.Change.NONE,ConditionStore.claim(app,night,state))
    }

    @Test fun messageAppIsExactAndThrottledAndNeverExecutesExitSteps() {
        val r=night.copy(messageApp="com.whatsapp",leave="")
        assertFalse(r.copy(leave="set_volume:40").valid())
        assertTrue(ConditionStore.save(app,null,r))
        assertEquals(ConditionRule.Change.NONE,ConditionStore.claim(app,r,state.copy(messageApp="other")))
        val incoming=state.copy(messageApp="com.whatsapp")
        assertEquals(ConditionRule.Change.MESSAGE,ConditionStore.claim(app,r,incoming))
        assertEquals(ConditionRule.Change.NONE,ConditionStore.claim(app,r,incoming))
        assertFalse(ConditionStore.active(app,r.id))
    }

    @Test fun templateAndCancelHaveNoEffect() {
        val controller=Robolectric.buildActivity(ConditionActivity::class.java).setup()
        val root=controller.get().window.decorView
        root.findViewWithTag<Button>("condition_template").performClick()
        assertNotNull(root.findViewWithTag<Button>("condition_clock"))
        root.findViewWithTag<Button>("condition_cancel").performClick()
        assertTrue(ConditionStore.rules(app).isEmpty())
        controller.pause().stop().destroy()
    }

    @Test fun sensitiveButtonsStayReviewedEvenWithDirectNavigationEnabled() {
        for (label in listOf("Call","ပို့","အတည်ပြု","전송","Pay","Delete"))
            assertTrue(label, ScreenActionSafetyGate.evaluate("click_text",label).requiresConfirmation)
        assertFalse(ScreenActionSafetyGate.evaluate("click_text","Next").requiresConfirmation)
    }
}
