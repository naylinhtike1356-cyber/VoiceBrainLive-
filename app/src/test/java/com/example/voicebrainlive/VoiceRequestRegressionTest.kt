package com.example.voicebrainlive

import com.example.voicebrainlive.commands.*
import com.example.voicebrainlive.routines.*
import org.junit.Assert.*
import org.junit.Test

class VoiceRequestRegressionTest {
    @Test fun resolvePeriodAndStopClockWithoutRepeatingTheWholeCommand() {
        val voice = SleepWakeTranscript()
        voice.input("၇ နာရီ နှိုးစက်ချပေးပါ")
        voice.finish()
        voice.input("ညနေ")
        assertEquals("19:00",voice.recipe()?.second)
        val now = java.time.LocalTime.of(23,35)
        assertEquals(25, TimedMusic.parse("သီချင်းဖွင့်ပီး ည ၁၂ နာရီမှာ ပြန်ပိတ်ပေးပါ",now=now)?.minutes)
        assertNull(TimedMusic.parse("သီချင်းဖွင့်ပီး မနက် ၈ နာရီမှာ ပိတ်ပေးပါ",now=now))
    }
    @Test fun spokenAlarmAndOneFollowUpUseSameClock() {
        val voice = SleepWakeTranscript()
        voice.input("နာရီနှိုးစက်ချပေးပါ")
        assertEquals(Triple("set_alarm",null,null), voice.recipe())
        voice.finish()
        voice.input("မနက် ခုနစ်")
        voice.input("နာရီခွဲ")
        assertEquals(Triple("set_alarm","07:30",null),voice.recipe())
        voice.finish()
        assertNull(voice.recipe())
        voice.input("မနက် ၇ နာရီ")
        assertNull(voice.recipe())
        assertEquals("06:45", OfflineCommandMatcher.matchDirectAction("မနက်ခြောက်နာရီလေးဆယ့်ငါးမိနစ်မှာ နှိုးစက်ချပေးပါ")?.second)
        assertNull(OfflineCommandMatcher.matchDirectAction("မနက် ၇ နာရီ နှိုးစက်မချနဲ့"))
    }

    @Test fun spokenDurationOwnsBothPlaybackAndStopOnlyOnce() {
        val voice = SleepWakeTranscript()
        voice.input("သီးချင်းဖွင့်ပီး အချိန်သတ်မှတ်ပီး ပိတ်ပေးပါ")
        voice.finish()
        voice.input("နှစ်ဆယ့်ငါး မိနစ်")
        assertTrue(voice.hasMusicPlan())
        assertEquals(25,TimedMusic.parse(voice.takeAutomationInput()!!)!!.minutes)
        assertNull(voice.takeAutomationInput())
        assertFalse(voice.admitNormalTool())
    }

    @Test fun unrelatedExpiredOrNegativeAnswerDoesNotStartMusic() {
        var time = 0L
        val voice = SleepWakeTranscript { time }
        voice.input("သီချင်းဖွင့်ပြီး ပြန်ပိတ်ပေး")
        voice.finish()
        time = 46000
        voice.input("၁၅ မိနစ်")
        assertFalse(voice.hasMusicPlan())
        for (s in listOf("သီချင်းဖွင့်ပြီး မိနစ် ၂၀ မပိတ်နဲ့", "သီချင်းဖွင့်ပြီး ၂၀၀ မိနစ်ကြာရင်ပိတ်")) {
            assertNull(TimedMusic.parse(s))
        }
    }

    @Test fun exactBodyAndRecipientSurviveBurmeseCommandWords() {
        assertEquals("အမေ",ReviewedCallInput.target("အမေဆီကို ဖုန်းဆက်ပေးပါ"))
        assertEquals(Triple("send_sms","ကိုမောင်","ဟုတ်ကဲ့ ၇ နာရီလာမယ်"),
            ReviewedMessageInput.parse("ကိုမောင်ကို ဟုတ်ကဲ့ ၇ နာရီလာမယ် လို့ SMS ပို့ပေးပါ"))
        assertEquals("ဟုတ်ကဲ့ လာမယ်", ActionDispatcher.cleanReplyMessage("ဟုတ်ကဲ့ လာမယ်လို့ စာပြန်ပို့ပေးပါ။"))
        assertNull(ActionDispatcher.cleanReplyMessage("စာပြန်ပို့ပေးပါ"))
        assertNull(ReviewedMessageInput.parse("မေကို သွားမယ် လို့ SMS မပို့ပါနဲ့"))
    }

    @Test fun oneReviewIsScopedBySessionRecipientContentAndLifetime() {
        var time = 0L
        val store = ActionApprovalStore({ time },100)
        val exact = ActionSnapshot("send_sms","May","SMS","test","မင်္ဂလာပါ","one message")
        val first = store.request("voice",exact)
        assertEquals(first,store.awaitingReview("voice",exact))
        assertNull(store.awaitingReview("other",exact))
        assertNull(store.awaitingReview("voice",exact.copy(payload="Hi")))
        assertNull(store.awaitingReview("voice",exact.copy(targetId="another")))
        time = 100
        assertNull(store.awaitingReview("voice",exact))
    }
}
