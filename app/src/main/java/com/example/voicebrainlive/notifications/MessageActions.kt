package com.example.voicebrainlive.notifications

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import com.example.voicebrainlive.SettingsActivity
import com.example.voicebrainlive.agent.nativeapps.NativeAgentSettings
import com.example.voicebrainlive.messenger.UnifiedNotificationListenerService as Listener
import java.util.UUID

/** In-memory handles only. No incoming message, URI, or address in the notification intent. */
internal object MessageActions {
    const val TTL = 180_000L
    private const val NOTICE = 94638
    data class Media(val mime: String, val uri: Uri)
    data class Ticket(val key: String, val pkg: String, val posted: Long, val sender: String,
        val body: String, val media: Media?, val action: Listener.Companion.ExactReplyTarget?,
        val open: PendingIntent?, val expires: Long, val token: String = UUID.randomUUID().toString())

    @Volatile private var latest: Ticket? = null
    fun supported(type: String?, scheme: String?) = scheme == "content" &&
        type in setOf("image/jpeg","image/png","image/webp","image/gif","audio/ogg","audio/opus",
            "audio/aac","audio/mp4","audio/mpeg","audio/x-m4a","audio/amr","audio/wav","audio/3gpp","audio/webm")

    @Suppress("DEPRECATION")
    fun media(n: Notification): Media? = runCatching {
        val bundle = n.extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? android.os.Bundle
            ?: return null
        val mime = bundle.getString("type")?.lowercase() ?: return null
        val uri = bundle.getParcelable<Uri>("uri") ?: return null
        if (supported(mime, uri.scheme)) Media(mime,uri) else null
    }.getOrNull()

    private fun reply(sbn: StatusBarNotification, sender: String): Listener.Companion.ExactReplyTarget? {
        val n = sbn.notification
        if (sender.isBlank() || n.extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION) ||
            !n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE).isNullOrBlank()) return null
        return Listener.resolveExactReply(sender,sbn.packageName)?.takeIf { target ->
            target.key == sbn.key && target.postTime == sbn.postTime &&
                target.actionIntent.creatorUid == Listener.instance?.packageManager?.getApplicationInfo(sbn.packageName,0)?.uid &&
                (Build.VERSION.SDK_INT < 28 || n.actions[target.actionIndex].semanticAction in
                    setOf(Notification.Action.SEMANTIC_ACTION_NONE, Notification.Action.SEMANTIC_ACTION_REPLY))
        }
    }

    @Synchronized fun offer(c:Context, sbn:StatusBarNotification) {
        runCatching {
            if (!NativeAgentSettings.enabled(c) || !AgentNotificationAudio.visible(c) ||
                sbn.packageName !in Listener.MESSAGING_PKGS) return
            if (sbn.notification.visibility==Notification.VISIBILITY_SECRET ||
                sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            val sender=Listener.extractSender(sbn)
            val body=Listener.extractMessageText(sbn)
            val open=sbn.notification.contentIntent?.takeIf {
                it.creatorPackage==sbn.packageName && it.creatorUid==c.packageManager.getApplicationInfo(sbn.packageName,0).uid && (Build.VERSION.SDK_INT<31 || it.isActivity)
            }
            val t=Ticket(sbn.key,sbn.packageName,sbn.postTime,sender,body,media(sbn.notification),
                reply(sbn,sender),open,SystemClock.elapsedRealtime()+TTL)
            if (t.open==null && t.action==null && t.media==null) return
            val nm=c.getSystemService(NotificationManager::class.java)
            val channel="message_controls_v1"
            nm.createNotificationChannel(NotificationChannel(channel,"ပြန်စာနှင့် မီဒီယာ",NotificationManager.IMPORTANCE_LOW))
            val tap = PendingIntent.getActivity(c,0,Intent(c,MessageReviewActivity::class.java).setAction(t.token),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            val description=when {
                t.media?.mime?.startsWith("audio/")==true -> "အသံဖိုင် နားထောင်ရန်"
                t.media!=null -> "ပုံကြည့်ပြီး မြန်မာလို ရှင်းပြရန်"
                t.action!=null -> "အသံနဲ့ စာပြန်ရန်"
                else -> "မူလစကားဝိုင်း ဖွင့်ရန်"
            }
            latest=t
            val token=t.token
            val app=c.applicationContext
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (latest?.token==token) remove(app)
            },TTL)
            nm.notify(NOTICE, NotificationCompat.Builder(c,channel)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now).setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setContentTitle("Luma  ·  စာအသစ်").setContentText(description)
                .setContentIntent(tap).setAutoCancel(true).setTimeoutAfter(TTL).build())
        }
    }

    @Synchronized fun remove(c:Context, key:String?=null) {
        if (key!=null && latest?.key!=key) return
        latest=null
        c.getSystemService(NotificationManager::class.java).cancel(NOTICE)
    }

    fun current(c:Context,token:String?): Ticket? = runCatching {
        val t=latest?.takeIf { it.token==token && SystemClock.elapsedRealtime()<it.expires } ?: return null
        if (AgentNotificationAudio.screenPrivate(c) || !NativeAgentSettings.enabled(c) ||
            t.pkg !in SettingsActivity.getSelectedNotificationApps(c)) return null
        val sbn=Listener.instance?.activeNotifications?.singleOrNull { it.key==t.key } ?: return null
        if (sbn.packageName!=t.pkg || sbn.postTime!=t.posted || sbn.notification.visibility==Notification.VISIBILITY_SECRET ||
            Listener.extractSender(sbn)!=t.sender || Listener.extractMessageText(sbn)!=t.body ||
            media(sbn.notification)!=t.media || (t.open!=null && sbn.notification.contentIntent!=t.open) ||
            (t.action!=null && reply(sbn,t.sender)!=t.action)) return null
        t.takeIf { latest===it }
    }.getOrNull()

    /** A physical send tap in the unlocked editor is required. Never called from an agent tool. */
    @Synchronized fun submit(c:MessageReviewActivity,t:Ticket,text:String):Boolean {
        val target=t.action ?: return false
        if (text.isBlank() || text.length>1600 || !c.hasWindowFocus() || current(c,t.token)!==t) return false
        val remote=RemoteInput.Builder(target.resultKey).setAllowFreeFormInput(true).build()
        val fill=Intent()
        RemoteInput.addResultsToIntent(arrayOf(remote),fill,android.os.Bundle().apply { putCharSequence(target.resultKey,text) })
        if (Build.VERSION.SDK_INT>=28) RemoteInput.setResultsSource(fill,RemoteInput.SOURCE_FREE_FORM_INPUT)
        remove(c,t.key)
        return runCatching { target.actionIntent.send(c,0,fill); true }.getOrDefault(false)
    }
}
