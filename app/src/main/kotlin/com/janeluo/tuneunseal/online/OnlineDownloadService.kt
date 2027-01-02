package com.janeluo.tuneunseal.online

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.janeluo.tuneunseal.MainActivity
import com.janeluo.tuneunseal.R
import com.janeluo.tuneunseal.core.designsystem.R as DsR
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Foreground `dataSync` service for M5 online downloads (OS-08). Keeps the
 * process alive while a batch continues in the background and shows progress
 * in a persistent notification. When the queue becomes inactive it removes the
 * foreground notification, optionally posts a completion summary, and stops.
 *
 * Every enqueue starts the service again, so overlapping starts increment the
 * start id; [OnlineDownloadServiceLifecycle] records the latest id and the
 * service stops with it (the observer is started once and cancelled when the
 * queue drains).
 *
 * Starting the service is best-effort: if Android rejects the foreground start
 * (e.g. restricted background launch or missing notification permission) the
 * download queue still runs in-process without crashing.
 */
class OnlineDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observeJob: Job? = null
    private val lifecycle = OnlineDownloadServiceLifecycle()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val queue = OnlineHost.get(this).queue
        val initial = queue.state.value
        when (val decision = lifecycle.onStartCommand(startId, initial.active)) {
            OnlineDownloadServiceLifecycle.StartDecision.Inactive -> {
                finish(initial)
                return START_NOT_STICKY
            }
            is OnlineDownloadServiceLifecycle.StartDecision.Active -> {
                val started = runCatching {
                    ServiceCompat.startForeground(
                        this,
                        ONGOING_NOTIFICATION_ID,
                        buildOngoingNotification(initial),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                    )
                }.onFailure { error ->
                    Log.w(TAG, "Unable to start download foreground service", error)
                }.isSuccess
                if (!started) {
                    stopSelf(lifecycle.onForegroundStartFailed())
                    return START_NOT_STICKY
                }
                if (decision.startObserver) {
                    observeJob = scope.launch {
                        queue.state.collect { state ->
                            if (state.active) {
                                notifyOngoing(state)
                            } else {
                                finish(state)
                            }
                        }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    // Permission and channel state are checked inside the lifecycle decision;
    // the notify call is additionally wrapped in runCatching (SecurityException).
    @SuppressLint("MissingPermission")
    private fun finish(state: OnlineDownloadQueueState) {
        observeJob?.cancel()
        observeJob = null
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        val snapshot = downloadNotificationSnapshot(state)
        val decision = lifecycle.finish(snapshot.completion, canPostNotifications())
        if (decision.notifyCompletionSequence != null) {
            runCatching {
                NotificationManagerCompat.from(this).notify(
                    COMPLETION_NOTIFICATION_ID,
                    buildCompletionNotification(snapshot),
                )
            }
        }
        stopSelf(decision.stopId)
    }

    override fun onDestroy() {
        observeJob?.cancel()
        observeJob = null
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.download_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.download_notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun buildOngoingNotification(state: OnlineDownloadQueueState): Notification {
        val snapshot = downloadNotificationSnapshot(state)
        val text = if (snapshot.batch && snapshot.total > 0) {
            getString(R.string.download_notification_progress, snapshot.done, snapshot.total)
        } else {
            getString(
                R.string.download_notification_single,
                snapshot.runningOrQueued.coerceAtLeast(1),
            )
        }
        val progress = downloadNotificationProgress(snapshot)
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tuneunseal)
            .setContentTitle(getString(R.string.download_notification_title))
            .setContentText(text)
            .setContentIntent(openAppIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (progress != null) {
            builder.setProgress(snapshot.total, snapshot.done, false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun buildCompletionNotification(snapshot: DownloadNotificationSnapshot): Notification {
        val title = getString(R.string.download_notification_done_title)
        val text = when (val completion = snapshot.completion) {
            is DownloadCompletion.Batch -> {
                val summary = completion.summary
                val base = if (summary.coverWarnings > 0) {
                    getString(
                        R.string.download_notification_batch_done_cover,
                        summary.success,
                        summary.failure,
                        summary.coverWarnings,
                    )
                } else {
                    getString(
                        R.string.download_notification_batch_done,
                        summary.success,
                        summary.failure,
                    )
                }
                val extra = buildList {
                    summary.firstError?.let {
                        add(getString(DsR.string.online_batch_first_error, it))
                    }
                    summary.firstCoverWarning?.let {
                        add(getString(DsR.string.online_batch_first_cover_warning, it))
                    }
                }
                (listOf(base) + extra).joinToString("\n")
            }
            is DownloadCompletion.Single -> {
                val error = completion.error
                val file = completion.fileName ?: completion.title
                when {
                    error != null -> getString(R.string.download_notification_single_failed, error)
                    completion.coverWarning != null ->
                        getString(DsR.string.online_downloaded, file) + "\n" +
                            getString(DsR.string.online_cover_warning_message, completion.coverWarning)
                    else -> getString(DsR.string.online_downloaded, file)
                }
            }
            null -> title
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_tuneunseal)
            .setContentTitle(title)
            .setContentText(text.lineSequence().firstOrNull().orEmpty())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openAppIntent())
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return NotificationManagerCompat.from(this).areNotificationsEnabled()
    }

    @SuppressLint("MissingPermission")
    private fun notifyOngoing(state: OnlineDownloadQueueState) {
        if (!canPostNotifications()) return
        runCatching {
            NotificationManagerCompat.from(this).notify(
                ONGOING_NOTIFICATION_ID,
                buildOngoingNotification(state),
            )
        }
    }

    companion object {
        const val ACTION_START = "com.janeluo.tuneunseal.action.START_ONLINE_DOWNLOAD"
        const val CHANNEL_ID = "tuneunseal_downloads"
        const val ONGOING_NOTIFICATION_ID = 1002
        const val COMPLETION_NOTIFICATION_ID = 1003
        private const val TAG = "OnlineDownloadService"

        /** Starts (or foreground-promotes) the download service; failures are ignored. */
        fun start(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, OnlineDownloadService::class.java)
                .setAction(ACTION_START)
            runCatching { ContextCompat.startForegroundService(appContext, intent) }
        }
    }
}
