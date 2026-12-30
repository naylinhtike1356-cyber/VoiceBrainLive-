package com.example.voicebrainlive

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.EditText
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ChatLayoutTest {
    @Test fun chatInputInflatesInBothMainThemes() {
        for (theme in listOf(R.style.Theme_VoiceBrainLive, R.style.Theme_VoiceBrainLive_Light)) {
            val host = ContextThemeWrapper(RuntimeEnvironment.getApplication(), theme)
            val view = LayoutInflater.from(host).inflate(R.layout.fragment_chat, null)
            val input = view.findViewById<EditText>(R.id.etMessageInput)
            assertNotEquals(input.currentTextColor, input.currentHintTextColor)
        }
    }
}
