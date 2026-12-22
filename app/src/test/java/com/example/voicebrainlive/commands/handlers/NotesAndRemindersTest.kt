package com.example.voicebrainlive.commands.handlers

import android.app.AlarmManager
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.voicebrainlive.ReminderHelper
import com.example.voicebrainlive.memory.NoteRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class NotesAndRemindersTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.getSharedPreferences("voice_reminders", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        app.getSharedPreferences("voice_reminders", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun saveNote_acceptsValueOnlyAndTitlePlusBody_andReadsBack() = runBlocking {
        NoteRepository(app).clearAll()
        val prefs = app.getSharedPreferences("quick_contacts", Context.MODE_PRIVATE)
        val handler = UtilityHandler(app, prefs)

        val r1 = handler.execute("save_note", null, "Synthetic grocery note")
        assertTrue(r1, r1.contains("Synthetic grocery note"))

        val r2 = handler.execute("save_note", "WorkPlan", "Finish unit tests")
        assertTrue(r2, r2.contains("WorkPlan: Finish unit tests"))

        val notes = NoteRepository(app).getAllNotes()
        assertEquals(2, notes.size)
        val readResult = handler.execute("read_notes", null, null)
        assertTrue(readResult.contains("Synthetic grocery note"))
        assertTrue(readResult.contains("WorkPlan: Finish unit tests"))
    }

    @Test
    fun setReminder_parsesEnglishPmTime_andHonorsExactAlarmState() = runBlocking {
        val prefs = app.getSharedPreferences("quick_contacts", Context.MODE_PRIVATE)
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        val handler = UtilityHandler(app, prefs)
        val result = handler.execute("set_reminder", "Synthetic standup", "5pm")

        assertTrue(result, result.contains("Synthetic standup"))
        if (!alarmManager.canScheduleExactAlarms()) {
            assertTrue(result, result.contains("Exact Alarm"))
        }
        val reminders = ReminderHelper.getReminders(app)
        assertEquals(1, reminders.size)
        val cal = Calendar.getInstance().apply { timeInMillis = reminders.single().triggerTime }
        assertEquals(17, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, cal.get(Calendar.MINUTE))
    }
}
