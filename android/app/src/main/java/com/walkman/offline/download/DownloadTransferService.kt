package com.walkman.offline.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.walkman.offline.WalkmanActivity
import com.walkman.offline.WalkmanApplication
import kotlinx.coroutines.*

class DownloadTransferService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val downloads get() = (application as WalkmanApplication).trackDownloader
    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as? NotificationManager
            nm?.createNotificationChannel(
                NotificationChannel(CHANNEL, "Offline downloads", NotificationManager.IMPORTANCE_LOW)
            )
        }
        show("Preparing downloads")
        scope.launch {
            downloads.tasks.collect { tasks ->
                val pending = tasks.count { it.status in setOf(DownloadStatus.QUEUED,DownloadStatus.DOWNLOADING) }
                if (pending>0) show("$pending transfer(s) · audio is verified before saving")
                else { delay(500); if(!downloads.tasks.value.any { it.status in setOf(DownloadStatus.QUEUED,DownloadStatus.DOWNLOADING) }) stopSelf() }
            }
        }
    }
    private fun show(text: String) {
        val open = PendingIntent.getActivity(this,11,Intent(this,WalkmanActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification=NotificationCompat.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Walkman downloads").setContentText(text).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).build()
        ServiceCompat.startForeground(this,711,notification,if(Build.VERSION.SDK_INT>=29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int { downloads.resumePending(); return START_NOT_STICKY }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onTimeout(startId: Int, fgsType: Int) { downloads.pauseAll(); stopSelf() }
    override fun onDestroy() { downloads.pauseAll(); scope.cancel(); super.onDestroy() }
    companion object { private const val CHANNEL="walkman_downloads" }
}
