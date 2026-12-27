package com.zuwwiks.downloader

import android.app.Service
import android.app.job.JobParameters
import android.app.job.JobService
import android.app.NotificationManager
import android.content.Intent
import android.os.IBinder
import kotlinx.coroutines.*

class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    private val core get() = (application as DownloaderApplication).core

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(CoreRepository.NOTIFICATION_ID, core.notification())
        if (work?.isActive != true) {
            work = scope.launch {
                try {
                    core.monitor { notification ->
                        getSystemService(NotificationManager::class.java)
                            .notify(CoreRepository.NOTIFICATION_ID, notification)
                    }
                } finally {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.launch {
            core.suspendTransfers(true)
            stopSelf()
        }
    }
}

class DownloadJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    private val core get() = (application as DownloaderApplication).core

    override fun onStartJob(params: JobParameters): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            setNotification(params, CoreRepository.NOTIFICATION_ID, core.notification(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        }
        work?.cancel()
        work = scope.launch {
            core.monitor { notification ->
                getSystemService(NotificationManager::class.java)
                    .notify(CoreRepository.NOTIFICATION_ID, notification)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        val stoppedByUser = android.os.Build.VERSION.SDK_INT >= 31 && params.stopReason == JobParameters.STOP_REASON_USER
        scope.launch { core.suspendTransfers(stoppedByUser) }
        return !stoppedByUser
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
