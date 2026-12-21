package com.htmlvaultlite

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder

/**
 * Media notification for a page that plays audio (AppHost.nowPlaying / stopPlaying).
 *
 * Shows one line of text, the page's current lyric line for example, with previous / play-pause / next.
 * The buttons go back to the page as window.appHostMedia("prev" | "play" | "pause" | "next").
 * While it runs, the app counts as playing media, so Android doesn't freeze it with the screen off.
 * Started from the open AppActivity; stopped when the page says so or the activity closes.
 */
class PlaybackService : Service() {

    companion object {
        private const val CHANNEL = "playback"
        private const val NOTE_ID = 7
        private const val ACTION_CMD = "com.htmlvaultlite.media."   // + prev / play / pause / next

        /** Set by the open AppActivity: forwards a button press to its page. Main thread only. */
        var onCommand: ((String) -> Unit)? = null
        private var instance: PlaybackService? = null

        /** Shows or updates the notification. Call on the main thread, while the app is in front for the first call. */
        fun update(c: Context, app: String, path: String, text: String, playing: Boolean) {
            val t = text.replace(Regex("\\s+"), " ").trim().take(200)
            instance?.let { it.show(app, path, t, playing); return }
            c.startForegroundService(Intent(c, PlaybackService::class.java)
                .putExtra("app", app).putExtra("path", path).putExtra("text", t).putExtra("playing", playing))
        }

        fun stop() { instance?.stopSelf() }
    }

    private lateinit var session: MediaSession

    override fun onCreate() {
        super.onCreate()
        instance = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        session = MediaSession(this, "htmlvaultlite").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = send("play")
                override fun onPause() = send("pause")
                override fun onStop() = send("pause")
                override fun onSkipToNext() = send("next")
                override fun onSkipToPrevious() = send("prev")
            })
            isActive = true
        }
    }

    private fun send(cmd: String) { onCommand?.invoke(cmd) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val a = intent?.action
        if (a != null && a.startsWith(ACTION_CMD)) send(a.removePrefix(ACTION_CMD))
        else if (intent != null) show(intent.getStringExtra("app") ?: "", intent.getStringExtra("path") ?: "",
            intent.getStringExtra("text") ?: "", intent.getBooleanExtra("playing", false))
        else stopSelf()   // restarted by the system without a page: nothing to show
        return START_NOT_STICKY
    }

    private var app = ""
    private var path = ""

    fun show(app: String, path: String, text: String, playing: Boolean) {
        this.app = app; this.path = path
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, text.ifEmpty { app }).build())
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
            .build())
        // Calling startForeground again just replaces the notification.
        val n = note(text, playing)
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(NOTE_ID, n)
    }

    private fun button(icon: Int, label: String, cmd: String) = Notification.Action.Builder(
        Icon.createWithResource(this, icon), label,
        PendingIntent.getService(this, 0, Intent(this, PlaybackService::class.java).setAction(ACTION_CMD + cmd),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()

    private fun note(text: String, playing: Boolean): Notification {
        // Tapping it brings the open app back (REORDER_TO_FRONT reuses the running AppActivity).
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, AppActivity::class.java).putExtra(AppActivity.EXTRA_PATH, path).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(if (playing) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause)
            .setContentTitle(text.ifEmpty { app })
            .setSubText(app)                  // which vault app wrote the text
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(button(android.R.drawable.ic_media_previous, "Previous line", "prev"))
            .addAction(if (playing) button(android.R.drawable.ic_media_pause, "Pause", "pause")
                       else button(android.R.drawable.ic_media_play, "Play", "play"))
            .addAction(button(android.R.drawable.ic_media_next, "Next line", "next"))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    override fun onTaskRemoved(rootIntent: Intent?) { stopSelf() }   // app swiped away: stop with it

    override fun onDestroy() {
        instance = null
        session.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
