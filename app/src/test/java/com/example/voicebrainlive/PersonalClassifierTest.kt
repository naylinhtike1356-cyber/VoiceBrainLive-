package com.example.voicebrainlive

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.voicebrainlive.learning.IntentPatternLearner as Memory
import com.example.voicebrainlive.learning.PersonalClassifier as AI
import com.example.voicebrainlive.learning.PersonalClassifier.Label
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PersonalClassifierTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private val example = "how much juice remains"
    @Before fun prepare() {
        Memory.clearPatterns(app)
        Memory.setEnabled(app, true)
    }

    @Test fun fitsPersonalWordingAndRelearnsCorrections() {
        val variant = "how much juice remain"
        assertNull(AI.train(app))
        Memory.recordPattern(app, example, "get_battery_status", confirmedByUser = true)
        val first = AI.train(app)!!
        assertEquals(Label.BATTERY, first.predict(variant))
        assertSame(first, AI.train(app))
        assertNotSame(first, AI.train(app, force = true))
        Memory.recordPattern(app, example, "get_time", confirmedByUser = true)
        assertEquals(Label.TIME, AI.train(app)?.predict(variant))
        Memory.deletePattern(app, example)
        assertNull(AI.train(app))
    }

    @Test fun burmeseGeneralizationAndOptOut() {
        val phrase = "အားလက်ကျန် ဘယ်လောက်ရှိလဲ"
        Memory.recordPattern(app, phrase, "get_battery_status", confirmedByUser = true)
        val model = AI.train(app)!!
        assertEquals(Label.BATTERY, model.predict("အားလက်ကျန် ဘယ်လောက်ရှိလဲနော်"))
        assertNull(model.predict("အားလက်ကျန် ဘယ်လောက်ရှိလဲ စာပို့"))
        assertNull(model.predict("call mum"))
        assertNull(model.predict("book a train"))
        Memory.setEnabled(app, false)
        assertNull(AI.train(app))
    }

    @Test fun successfulExamplesOnlyAndNoOtherTools() {
        Memory.recordPattern(app, "launch maps", "open_app", "Maps", true)
        repeat(2) { Memory.observe(app, example, "get_current_time", null, "date", "ဒီနေ့က Monday") }
        assertNull(AI.train(app))
        Memory.observe(app, example, "get_current_time", null, "date", "ဒီနေ့က Monday")
        assertEquals(Label.DATE, AI.train(app)?.predict("how much juice remain"))
        assertEquals(1, AI.train(app)?.examples?.size)
    }

    @Test fun statusQuestionsLearnFromSuccessAndRejectUnknownState() {
        repeat(4) {
            Memory.observe(app, "blue radio check", "get_bluetooth_status", null, null, "Bluetooth အခြေအနေ မသိပါ။")
            Memory.observe(app, "cobalt link check", "get_wifi_status", null, null, "WiFi ဖွင့်ပြီး ချိတ်ဆက်ပြီးပါပြီ။")
        }
        assertEquals(1, AI.train(app)!!.examples.size)
        assertEquals(Label.WIFI, AI.train(app)?.predict("cobalt link checks"))
        Memory.recordPattern(app, "blue radio check", "get_bluetooth_status", confirmedByUser = true)
        assertEquals(Label.BLUETOOTH, AI.train(app)?.predict("blue radio checks"))
        assertNull(AI.train(app)?.predict("cobalt link check and call"))
    }

    @Test fun controlsRequireExplicitTeachingAndExactRecall() {
        val phrase = "glowing lantern"
        for (label in Label.entries.filter { it.exactOnly }) {
            assertTrue(label.tool, Memory.supportsShortcut(label.tool))
            val target = if (label == Label.APP) "package:com.example.notes" else ""
            Memory.recordPattern(app, phrase, label.tool, target)
            assertNull(Memory.getIntentForPhrase(app, phrase))
            Memory.recordPattern(app, phrase, label.tool, target, true)
            assertEquals(label.tool, Memory.getIntentForPhrase(app, phrase, 80)?.commandType)
            val model = AI.train(app)!!
            assertEquals(label, model.recognize("glowing lanterns"))
            assertNull(model.predict("glowing lanterns"))
            assertNull(Memory.getIntentForPhrase(app, "glowing lanterns", 80))
            assertEquals("", Memory.getPatternContextString(app))
            Memory.clearPatterns(app)
        }
    }

    @Test fun controlVariantsNeverDispatchAndPrivateCommandsCannotBeTaught() {
        val label = Label.LIGHT_ON
        assertTrue(AI.valid("အလင်းဖွင့်ပေး", label))
        assertFalse(AI.valid("အလင်းမဖွင့်ပေး", label))
        Memory.recordPattern(app, "glowing lantern", label.tool, confirmedByUser = true)
        val response = kotlinx.coroutines.runBlocking {
            com.example.voicebrainlive.learning.LearnedIntentExecutor.tryExecute(app, "glowing lanterns",
                com.example.voicebrainlive.commands.PhoneCommandExecutor(app))
        }
        assertTrue(response!!.resultMessage.contains("မလုပ်ရသေးပါ"))
        for (tool in listOf("make_call", "send_sms", "send_messenger", "delete_contact")) {
            assertNull(AI.labelFor(tool))
            assertFalse(Memory.supportsShortcut(tool))
        }
        assertEquals(1, Memory.getAllPatterns(app).single().hits)
    }
}
