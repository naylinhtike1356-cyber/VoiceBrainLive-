package com.example.voicebrainlive.commands.handlers

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AppHandlerTest {

    private fun registerLaunchableApp(app: Application, packageName: String, label: String) {
        val pm = shadowOf(app.packageManager)
        val launchIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(packageName)
        }
        val resolveInfo = ResolveInfo().apply {
            nonLocalizedLabel = label
            activityInfo = ActivityInfo().apply {
                this.packageName = packageName
                this.name = "$packageName.MainActivity"
                this.applicationInfo = ApplicationInfo().apply {
                    this.packageName = packageName
                }
            }
        }
        pm.addResolveInfoForIntent(launchIntent, resolveInfo)
    }

    @Test
    fun openApp_youtubeMusic_opensYoutubeMusicInsteadOfYoutube() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        registerLaunchableApp(app, "com.google.android.youtube", "YouTube")
        registerLaunchableApp(app, "com.google.android.apps.youtube.music", "YouTube Music")

        val result = AppHandler(app).execute("open_app", "youtube music", null)

        assertTrue(result, result.startsWith("Opened"))
        val launched = shadowOf(app).nextStartedActivity
        assertEquals("com.google.android.apps.youtube.music", launched.`package`)
    }

    @Test
    fun openApp_samsungCalendarAlternative_opensWhenGoogleCalendarMissing() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        registerLaunchableApp(app, "com.samsung.android.calendar", "Calendar")

        val result = AppHandler(app).execute("open_app", "calendar", null)

        assertTrue(result, result.startsWith("Opened"))
        val launched = shadowOf(app).nextStartedActivity
        assertEquals("com.samsung.android.calendar", launched.`package`)
    }
}
