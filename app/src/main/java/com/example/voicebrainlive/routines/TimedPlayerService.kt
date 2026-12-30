package com.example.voicebrainlive.routines

import android.app.*
import android.content.*
import android.media.*
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.*
import androidx.core.app.NotificationCompat
import com.example.voicebrainlive.AutomationActivity
import com.example.voicebrainlive.R
import com.example.voicebrainlive.routines.AutomationExecutionLedger.Result

/** Own one player. Never send a global pause to a different app when this deadline expires. */
class TimedPlayerService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var session: MediaSession? = null
    private var routineId = 0
    private var title = ""
    private var checkOnly = false
    private var lastId = 0
    private var startup=0L
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) finish(Result.INTERRUPTED)
        }
    }

    companion object {
        private const val CHANNEL = "timed_local_playback"
        private const val NOTICE = 96428
        data class Status(val title: String, val deadline: Long, val id: Int, val testing: Boolean)
        @Volatile var active: Status? = null
            private set
        fun remaining(at: Long, now: Long, minutes: Int): Long =
            minutes * 60_000L - if (at > 0L) (now - at).coerceAtLeast(0L) else 0L
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "သီချင်းပိတ်ချိန်", NotificationManager.IMPORTANCE_LOW))
        androidx.core.content.ContextCompat.registerReceiver(this, noisy,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastId = startId
        if (intent == null || intent.action == "stop") {
            finish(Result.INTERRUPTED)
            return START_NOT_STICKY
        }
        val handoff=intent.getLongExtra("startup",0L)
        if (player != null && intent.getBooleanExtra("check", false)) {
            PlaybackStartup.release(handoff)
            return START_NOT_STICKY
        }
        if (player != null) release(Result.INTERRUPTED)
        startup=handoff
        routineId = intent.getIntExtra("id", 0)
        title = intent.getStringExtra("title").orEmpty().take(80)
        checkOnly = intent.getBooleanExtra("check", false)
        val minutes = intent.getIntExtra("minutes", 0)
        val at = intent.getLongExtra("at", 0L)
        val uri = intent.getStringExtra("uri").orEmpty()
        try {
            startForeground(NOTICE, notification("ပြင်ဆင်နေပါတယ်…"))
            require(minutes in 1..180)
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val p = MediaPlayer()
            player = p
            p.setAudioAttributes(attrs)
            p.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            p.setOnErrorListener { mp, _, _ ->
                if (mp === player) finish(Result.FAILED)
                true
            }
            p.setOnPreparedListener { mp ->
                if (mp !== player) return@setOnPreparedListener
                main.removeCallbacksAndMessages(null)
                try {
                    val ms = if (checkOnly) 12_000L else remaining(at, System.currentTimeMillis(), minutes)
                    require(ms > 0)
                    if (!checkOnly) {
                        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(attrs)
                            .setOnAudioFocusChangeListener { change ->
                                if (change < 0 && player === mp) finish(Result.INTERRUPTED)
                            }.build()
                        focus = request
                        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                            finish(Result.BLOCKED)
                            return@setOnPreparedListener
                        }
                        session = MediaSession(this, "VoiceBrainLive timer").apply {
                            setCallback(object : MediaSession.Callback() {
                                override fun onStop() { if (mp === player) finish(Result.INTERRUPTED) }
                                override fun onPause() = onStop()
                            })
                            setPlaybackState(PlaybackState.Builder()
                                .setActions(PlaybackState.ACTION_STOP or PlaybackState.ACTION_PAUSE)
                                .setState(PlaybackState.STATE_PLAYING, 0, 1f).build())
                            isActive = true
                        }
                    }
                    mp.isLooping = true
                    val volume = if (checkOnly) 0f else 0.65f
                    mp.setVolume(volume, volume)
                    mp.start()
                    PlaybackStartup.release(startup)
                    startup=0L
                    // Some OEMs report isPlaying=false transiently while the output route wakes.
                    main.postDelayed({
                        if (mp===player && !runCatching { mp.isPlaying }.getOrDefault(false)) finish(Result.FAILED)
                    },1500L)
                    val status = Status(title, SystemClock.elapsedRealtime() + ms, routineId, checkOnly)
                    active = status
                    val muted=audio.getStreamVolume(AudioManager.STREAM_MUSIC)==0
                    TimedMusic.preferences(this).edit()
                        .putBoolean("last_screen_off",!getSystemService(PowerManager::class.java).isInteractive)
                        .putString("last", when {
                            checkOnly -> "အသံမထွက်ဘဲ စမ်းနေပါတယ်"
                            muted -> "ဖွင့်ထားပါတယ်။ မီဒီယာအသံ 0 ဖြစ်နေပါတယ်။"
                            else -> "သီချင်းဖွင့်ထားပါတယ်"
                        }).apply()
                    startForeground(NOTICE, notification(if (checkOnly) "စမ်းသပ်နေပါတယ်" else "အလိုအလျောက် ပိတ်ရန်", ms))
                    main.postDelayed({
                        if (mp === player) finish(if (runCatching { mp.isPlaying }.getOrDefault(false)) Result.COMPLETED else Result.FAILED)
                    }, ms)
                } catch (_: Exception) { finish(Result.FAILED) }
            }
            main.postDelayed({ if (player === p) finish(Result.FAILED) }, 20_000L)
            if (uri.isEmpty()) resources.openRawResourceFd(R.raw.night_glass).use {
                p.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            } else {
                val selected = Uri.parse(uri)
                require(selected.scheme == "content")
                p.setDataSource(this, selected)
            }
            p.prepareAsync()
        } catch (_: Exception) { finish(Result.FAILED) }
        return START_NOT_STICKY
    }

    private fun notification(text: String, millis: Long = 0): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, NOTICE, Intent(this, AutomationActivity::class.java), flags)
        val stop = PendingIntent.getService(this, NOTICE, Intent(this, TimedPlayerService::class.java).setAction("stop"), flags)
        return NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title).setContentText(text).setContentIntent(open).setOngoing(true)
            .setOnlyAlertOnce(true).setSilent(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setWhen(System.currentTimeMillis() + millis).setUsesChronometer(millis > 0)
            .setChronometerCountDown(true).addAction(android.R.drawable.ic_media_pause,"ရပ်မယ်", stop).build()
    }

    private fun release(result: Result) {
        main.removeCallbacksAndMessages(null)
        PlaybackStartup.release(startup)
        startup=0L
        active = null
        player?.release()
        player = null
        session?.release()
        session = null
        focus?.let { audio.abandonAudioFocusRequest(it) }
        focus = null
        if (!checkOnly) AutomationExecutionLedger.record(this, routineId, result)
        val status = when (result) {
            Result.COMPLETED -> if (checkOnly) "စမ်းသပ်ပြီး • ၁၂ စက္ကန့် ဖွင့်ပြီး အလိုအလျောက် ရပ်သွားပါတယ်" else "အချိန်ပြည့်လို့ သီချင်းရပ်ပြီးပါပြီ"
            Result.INTERRUPTED -> "သီချင်းရပ်ထားပါတယ်"
            Result.BLOCKED -> "ဖွင့်ခွင့် မရပါ။ အခြား player ကို စစ်ပါ"
            else -> "အသံဖိုင် မဖွင့်နိုင်ပါ။ ဖိုင်ပြန်ရွေးပါ"
        }
        val prefs=TimedMusic.preferences(this)
        val prefix=if (result==Result.COMPLETED && prefs.getBoolean("last_screen_off",false))
            "စကရင်ပိတ်ချိန် စတင်ခဲ့သည် • " else ""
        prefs.edit().putString("last",prefix+status).apply()
    }
    private fun finish(result: Result) {
        release(result)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelfResult(lastId)
    }
    override fun onDestroy() {
        if (player != null) release(Result.INTERRUPTED)
        unregisterReceiver(noisy)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?) = null
}
