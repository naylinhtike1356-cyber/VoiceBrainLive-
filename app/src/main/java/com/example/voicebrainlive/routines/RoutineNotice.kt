package com.example.voicebrainlive.routines

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.example.voicebrainlive.AutomationActivity

internal object RoutineNotice {
    fun open(c: Context) = Intent(c, AutomationActivity::class.java).putExtra("review_routines", true)
    fun review(c: Context, id: Int, status: AutomationExecutionLedger.Result = AutomationExecutionLedger.Result.BLOCKED) {
        val reason = when (status) {
            AutomationExecutionLedger.Result.PARTIAL -> "အဆင့်အားလုံး ပြီးမပြီး မသေချာပါ။ ထပ်မလုပ်ခင် မှတ်တမ်းစစ်ပါ။"
            AutomationExecutionLedger.Result.BLOCKED -> "နောက်ခံအလုပ် စတင်ခွင့် မရပါ။ အချိန်ဇယားကို စစ်ပါ။"
            else -> "အလုပ်မပြီးပါ။ အချိန်ဇယားမှာ ရလဒ်စစ်နိုင်ပါတယ်။"
        }
        runCatching {
            val manager = c.getSystemService(NotificationManager::class.java)
            val channel = "routine_status"
            manager.createNotificationChannel(NotificationChannel(channel, "အချိန်ဇယား ရလဒ်", NotificationManager.IMPORTANCE_DEFAULT))
            val pending = PendingIntent.getActivity(c, id, open(c), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            manager.notify(channel, id, NotificationCompat.Builder(c, channel)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle("အော်တိုမေးရှင်း အခြေအနေ")
                .setContentText(reason).setStyle(NotificationCompat.BigTextStyle().bigText(reason))
                .setContentIntent(pending).setAutoCancel(true).setOnlyAlertOnce(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).build())
        }
    }
}
