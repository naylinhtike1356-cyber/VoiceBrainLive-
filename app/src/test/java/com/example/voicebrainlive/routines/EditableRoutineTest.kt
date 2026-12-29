package com.example.voicebrainlive.routines

import android.app.Application
import android.app.Notification
import android.net.Uri
import android.os.Bundle
import com.example.voicebrainlive.commands.ActionTargetResolver
import com.example.voicebrainlive.commands.ReviewedCallInput
import com.example.voicebrainlive.commands.ReviewedMessageInput
import com.example.voicebrainlive.notifications.MessageActions
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28],application=Application::class)
class EditableRoutineTest {
    private val state=DeviceState(LocalDateTime.of(2026,12,30,23,55),false,true,false,86,saving=true)
    private val rule=ConditionRule(name="Study",start=1435,end=ModeValues.end(1435,37),saving=true,
        atLeast=85,below=95,enter="set_volume:17;set_focus_mode:37",leave="end_focus_mode")

    @Test fun singleTapScopeIsLimitedToReviewedCommunications() {
        val guard=com.example.voicebrainlive.commands.SensitiveActionGuard
        listOf("make_call","send_sms","send_messenger","send_whatsapp").forEach { assertTrue(guard.tapOnly(it)) }
        listOf("send_email","send_to_notion","click_text","delete_contact","pay","unknown","").forEach {
            assertFalse(guard.tapOnly(it))
        }
    }

    @Test fun minuteInputAndMidnight() {
        assertEquals(37,ModeValues.minutes(" ၃၇ "))
        assertEquals(180,ModeValues.minutes("180"))
        listOf("","-3","181","0","3.5","+7","၁၅ မိနစ်").forEach { assertNull(ModeValues.minutes(it)) }
        assertEquals(32,rule.end)
        assertEquals(37,ModeValues.duration(rule.start,rule.end))
        assertTrue(rule.matches(state.copy(now=state.now.plusMinutes(36))))
        assertFalse(rule.matches(state.copy(now=state.now.plusMinutes(37))))
    }

    @Test fun saveEditReloadAndDelete() {
        val c=RuntimeEnvironment.getApplication()
        assertTrue(ConditionStore.save(c,null,rule))
        assertEquals(rule,ConditionStore.rules(c).single())
        val edited=rule.copy(end=ModeValues.end(1435,13),enter="set_focus_mode:13;set_volume:33")
        assertTrue(ConditionStore.save(c,rule,edited))
        assertEquals(edited,ConditionStore.rules(c).single())
        assertFalse(ConditionStore.save(c,rule,null))
        assertTrue(ConditionStore.save(c,edited,null))
        assertTrue(ConditionStore.rules(c).isEmpty())
    }

    @Test fun batteryBandAndPowerSavingMustAgree() {
        assertTrue(rule.matches(state.copy(battery=85)))
        assertFalse(rule.matches(state.copy(battery=95)))
        assertFalse(rule.matches(state.copy(saving=false)))
        assertFalse(rule.copy(below=85).valid())
        assertEquals(ConditionRule.Change.NONE,rule.transition(state.copy(saving=null),true))
        assertEquals(ConditionRule.Change.LEAVE,rule.transition(state.copy(saving=false),true))
    }

    @Test fun numberAndNamedRecipient() {
        val number=ReviewedCallInput.target("ဖုန်းနံပါတ် ၀၉ ၁၂၃ ၄၅၆၇၈ ကို ဖုန်းခေါ်ပေးပါ")
        assertEquals("0912345678",ActionTargetResolver.phone(number!!))
        assertEquals("မေမေ",ReviewedCallInput.target("အမြန်ကွန်တက် မေမေကို ဖုန်းဆက်ပေးပါ"))
        assertEquals("နံပါတ် ၂",ReviewedCallInput.target("နံပါတ် ၂ ကို ဖုန်းခေါ်ပေး"))
        assertNull(ReviewedCallInput.target("မေမေကို ဖုန်းမခေါ်နဲ့"))
    }

    @Test fun voiceSmsPreservesTextAndRecipient() {
        assertEquals(Triple("send_sms","ကိုအောင်","ရောက်ပြီ"),
            ReviewedMessageInput.parse("အမြန်ကွန်တက် ကိုအောင်ဆီကို ရောက်ပြီလို့ စာပို့ပေးပါ"))
        assertEquals(Triple("send_sms","၀၉၁၂၃၄၅၆၇၈","OK"),
            ReviewedMessageInput.parse("နံပါတ် ၀၉၁၂၃၄၅၆၇၈ ကို OK လို့ SMS ပို့လိုက်ပါ"))
        assertNull(ReviewedMessageInput.parse("မေမေကို ရောက်ပြီလို့ စာမပို့နဲ့"))
    }

    @Test fun attachmentsOnlyFromLatestMessageAndOnlyContentUris() {
        fun message(mime:String,uri:String)=Bundle().apply {
            putString("type",mime);putParcelable("uri",Uri.parse(uri))
        }
        val n=Notification()
        val audio=message("audio/ogg","content://app/audio/7")
        n.extras.putParcelableArray(Notification.EXTRA_MESSAGES,arrayOf(audio,message("image/png","content://app/picture/2")))
        assertEquals("image/png",MessageActions.media(n)?.mime)
        n.extras.putParcelableArray(Notification.EXTRA_MESSAGES,arrayOf(audio,Bundle()))
        assertNull(MessageActions.media(n))
        n.extras.putParcelableArray(Notification.EXTRA_MESSAGES,arrayOf(audio))
        assertEquals("audio/ogg",MessageActions.media(n)?.mime)
        assertFalse(MessageActions.supported("audio/ogg","https"))
        assertFalse(MessageActions.supported("image/png","file"))
        assertFalse(MessageActions.supported("application/zip","content"))
    }
}
