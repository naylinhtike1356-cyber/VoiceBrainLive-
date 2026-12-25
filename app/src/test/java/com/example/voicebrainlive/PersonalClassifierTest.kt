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
}
