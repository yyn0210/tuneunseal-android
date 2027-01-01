package com.janeluo.tuneunseal.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.janeluo.tuneunseal.MainActivity
import com.janeluo.tuneunseal.R

/**
 * Foreground media service hosting the single [MediaSession] for
 * [PlaybackController]. It exists so playback continues with a media
 * notification/lock-screen controls and an active `mediaPlayback` foreground
 * service (required on Android 14+).
 *
 * The Compose UI talks to [PlaybackController] directly; this service only
 * publishes the session and lets Media3 drive notification, lock-screen
 * metadata and media-button/lock-screen commands back through
 * [EnginePlayer].
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private lateinit var controller: PlaybackController
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        controller = PlaybackControllerHolder.get(this)
        controller.onServiceCreated()
        ensureNotificationChannel()
        setMediaNotificationProvider(TuneUnsealNotificationProvider(this))

        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val session = MediaSession.Builder(this, controller.player)
            .setId(SESSION_ID)
            .setSessionActivity(sessionActivity)
            .build()
        mediaSession = session
        addSession(session)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        // Never trust controllerInfo.packageName (client ConnectionRequest
        // data) nor controllerInfo.isTrusted (Media3 1.8.0 derives it through
        // MediaSessionManager.isTrustedForMediaControl, whose enabled
        // notification-listener branch compares only the client-reported
        // package name). Identity is checked through the kernel-supplied uid
        // and PackageManager's authoritative packages-for-uid mapping.
        val allowed = PlaybackControllerAccess.isAllowed(
            callerUid = controllerInfo.uid,
            trusted = controllerInfo.isTrusted,
            ownUid = Process.myUid(),
            packagesForUid = { uid -> packageManager.getPackagesForUid(uid) },
            ownPackage = packageName,
        )
        if (!allowed) {
            Log.w(
                TAG,
                "Rejected media session controller: uid=${controllerInfo.uid} trusted=${controllerInfo.isTrusted}",
            )
            return null
        }
        return mediaSession
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_START_PLAYBACK) {
            val snapshot = controller.snapshot.value
            if (!snapshot.isPlaying) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            // Guarantee startForeground within the 5s startForegroundService
            // window; Media3 replaces this minimal notification with the full
            // media notification (same id/channel) as soon as its internal
            // controller is connected.
            if (mediaSession?.let { !isPlaybackOngoing() } == true) {
                postMinimalForegroundNotification(snapshot)
            }
            mediaSession?.let { onUpdateNotification(it, true) }
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            TuneUnsealNotificationProvider.CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notification_channel_name)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun postMinimalForegroundNotification(snapshot: com.janeluo.tuneunseal.playback.PlaybackSnapshot) {
        val current = snapshot.current ?: return
        val notification: Notification = NotificationCompat.Builder(this, TuneUnsealNotificationProvider.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tuneunseal)
            .setContentTitle(controller.displayTitle(current))
            .setContentText(current.artist.ifBlank { controller.unknownArtist() })
            .setContentIntent(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        ServiceCompat.startForeground(
            this,
            TuneUnsealNotificationProvider.DEFAULT_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
        )
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!controller.snapshot.value.isPlaying) {
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        mediaSession?.let { session ->
            runCatching { removeSession(session) }
            runCatching { session.release() }
        }
        mediaSession = null
        controller.onServiceDestroyed()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_PLAYBACK = "com.janeluo.tuneunseal.action.START_PLAYBACK"
        private const val SESSION_ID = "TuneUnseal"
        private const val TAG = "PlaybackService"

        /** Starts (or foreground-promotes) the service when playback is ongoing. */
        fun start(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, PlaybackService::class.java)
                .setAction(ACTION_START_PLAYBACK)
            // A background FGS start (e.g. from a system media key while the
            // app is in the background) can be rejected by Android 12+; fail
            // soft so playback state stays consistent instead of crashing.
            runCatching { ContextCompat.startForegroundService(appContext, intent) }
        }
    }
}
