package com.example.voicebrainlive.weather

import android.content.Context
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.example.voicebrainlive.OfflineCommandMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class MorningLocationWeatherTest {

    @Test
    fun weatherAppReaderParsesSamsungAndGoogleNotifications() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val reader = WeatherAppReader(context)
        reader.clearCache()

        val parsed = reader.parseAndCacheNotification(
            title = "19° Suwon-si",
            text = "Light rain · High 23° Low 14°"
        )
        assertTrue(parsed)

        val cached = reader.getCachedWeatherData()
        assertNotNull(cached)
        assertEquals("Suwon-si", cached!!.locationName)
        assertEquals(19, cached.currentTemperature)
        assertEquals(23, cached.maxTemp)
        assertEquals(14, cached.minTemp)
        assertTrue(cached.isRainExpected)
    }

    @Test
    fun morningNarrativeFormatsStructuredDataWithProgressionAndFeelsLike() {
        val progression = WeatherNarrative.summarizeMorningProgression(
            hourlyTemps = listOf(6 to 11, 8 to 13, 10 to 15, 13 to 22, 15 to 24, 19 to 16, 21 to 14),
            currentHour = 7
        )
        assertTrue(progression.contains("မနက်ခင်းပိုင်း"))
        assertTrue(progression.contains("24°C"))
        assertTrue(progression.contains("ညနေပြန်ချိန်"))

        val structured = "WEATHER_DATA|Incheon|12|9|24|1|true|62|14.0|တိမ်အနည်းငယ်ရှိ|မိုးက ဒီနေ့ ညနေ 4 နာရီ လောက် မှာ ရွာနိုင်ချေမြင့်တယ်။|8|$progression"
        val spoken = WeatherNarrative.formatIfStructured(structured)
        assertFalse(spoken.startsWith("WEATHER_DATA|"))
        assertTrue(spoken.contains("Incheon"))
        assertTrue(spoken.contains("8°C"))
        assertTrue(spoken.contains("24°C"))
        assertTrue(spoken.contains("ညနေ 4 နာရီ"))
    }

    @Test
    fun phoneLocationResolverPrefersFreshAccurateFixOverStaleFix() {
        val now = System.currentTimeMillis()
        val staleGps = Location("gps").apply {
            latitude = 37.5665
            longitude = 126.9780
            accuracy = 8f
            time = now - 3 * 3600_000L
        }
        val freshNetwork = Location("network").apply {
            latitude = 37.2636
            longitude = 127.0286
            accuracy = 25f
            time = now - 60_000L
        }

        val chosen = PhoneLocationResolver.selectBestLocation(listOf(staleGps, freshNetwork))
        assertNotNull(chosen)
        assertEquals(37.2636, chosen!!.latitude, 0.0001)
    }

    @Test
    fun offlineWeatherMatcherPreservesCurrentLocationAndMorningPeriod() {
        val morningCurrent = OfflineCommandMatcher.match("မနက်ခင်းမှာ လက်ရှိတည်နေရာ ရာသီဥတု စစ်ပေးပါ")
        assertNotNull(morningCurrent)
        assertEquals("get_weather", morningCurrent!!.first)
        assertNull(morningCurrent.second)
        assertEquals("morning", morningCurrent.third)

        val tomorrow = OfflineCommandMatcher.match("မနက်ဖြန် ရာသီဥတု ဘယ်လိုလဲ")
        assertNotNull(tomorrow)
        assertEquals("get_weather", tomorrow!!.first)
        assertNull(tomorrow.second)
        assertEquals("tomorrow", tomorrow.third)

        val suwon = OfflineCommandMatcher.match("ဆူဝမ် ရာသီဥတု ပြောပြပါ")
        assertNotNull(suwon)
        assertEquals("get_weather", suwon!!.first)
        assertEquals("Suwon", suwon.second)
    }
}
