package app.mediacollector.android.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import app.mediacollector.android.CollectorApp
import app.mediacollector.android.MainActivity
import app.mediacollector.android.data.DownloadTask
import app.mediacollector.android.data.Stage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val app get() = application as CollectorApp
    private val manager get() = getSystemService(NotificationManager::class.java)
    private var scheduler: Job? = null
    private var latestStart = 0
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "媒体下载", NotificationManager.IMPORTANCE_LOW))
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:downloads").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        startForeground(NOTIFICATION, notification(emptyList()))
        if (intent?.action == CANCEL) intent.getStringExtra("task")?.let { id ->
            scope.launch {
                try {
                    app.restored.await()
                    app.downloads.cancel(id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The task remains retryable if restoration could not finish.
                }
            }
        }
        if (scheduler?.isActive != true) scheduler = scope.launch { runQueue() }
        return START_NOT_STICKY
    }

    private suspend fun runQueue() {
        try {
            app.restored.await()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Do not leave an unattended foreground service alive forever when
            // the initial database restore cannot complete.
            stopSelfResult(latestStart)
            return
        }
        val repo = app.downloads
        val workers = mutableMapOf<Pair<String, Int>, Job>()
        var previous = emptyList<DownloadTask>()
        while (scope.isActive) {
            try {
                val tasks = repo.dao.active()
                val byKey = tasks.associateBy { it.id to it.attempt }
                workers.values.removeAll { it.isCompleted }
                val stale = mutableListOf<Pair<String, Int>>()
                for ((key, worker) in workers) {
                    val task = byKey[key]
                    if (task == null || !task.state.active) {
                        worker.cancel()
                        stale.add(key)
                    }
                }
                stale.forEach { workers.remove(it) }
                val limit = repo.dao.preferences()?.concurrency ?: 2
                val waiting = tasks.filter { it.state == Stage.waiting && (it.id to it.attempt) !in workers }
                for (task in waiting.take((limit - workers.size).coerceAtLeast(0))) {
                    workers[task.id to task.attempt] = scope.launch { repo.execute(task) }
                }
                if (workers.isEmpty() && tasks.isEmpty()) {
                    stopSelfResult(latestStart)
                    return
                }
                if (previous != tasks) {
                    manager.notify(NOTIFICATION, notification(tasks))
                    previous = tasks
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Transient database/engine failures must not kill the queue
                // scheduler while active tasks still exist.
                delay(1000)
            }
            delay(400)
        }
    }

    private fun notification(tasks: List<DownloadTask>): Notification {
        val current = tasks.firstOrNull { it.state != Stage.waiting } ?: tasks.firstOrNull()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).putExtra("open_tasks", true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val progress = current?.progress?.let { (it * 100).toInt() }
        val content = if (current == null) "正在准备下载" else buildString {
            append(current.state.label)
            if (progress != null) append(" · $progress%")
            if (tasks.size > 1) append(" · ${tasks.size} 个任务")
        }
        val builder = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(current?.title ?: "Media Collector").setContentText(content).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true).setProgress(100, progress ?: 0, progress == null)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (current != null) {
            val intent = Intent(this, DownloadService::class.java).setAction(CANCEL).putExtra("task", current.id)
            val cancel = PendingIntent.getService(this, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(Notification.Action.Builder(null, "取消当前任务", cancel).build())
        }
        return builder.build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.let { if (it.isHeld) it.release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "media_downloads"
        private const val NOTIFICATION = 11
        private const val CANCEL = "app.mediacollector.android.CANCEL_DOWNLOAD"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, DownloadService::class.java))
        }
    }
}
