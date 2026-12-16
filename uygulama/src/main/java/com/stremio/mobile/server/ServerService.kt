package com.stremio.mobile.server

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.stremio.mobile.MainApplication
import com.stremio.mobile.R
import com.stremio.mobile.download.StreamDownloader

class ServerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val useForeground = intent?.getBooleanExtra(EXTRA_FOREGROUND, true) ?: true
        if (useForeground) {
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.server_notification_title))
                .setContentText(getString(R.string.server_notification_text))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setOngoing(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setShowWhen(false)
                .build()

            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, foregroundServiceType())
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
        return START_STICKY
    }

    /**
     * Uygulama "son kullanilanlar"dan kaydirilip kapatilinca cagrilir. Bu servis on planda
     * (medya oynatma turunde) calistigi icin surec olmuyordu: video arkada calmaya devam ediyor,
     * durdurmanin da bir yolu kalmiyordu. Artik oynatici kapatilir; devam eden bir indirme yoksa
     * motor ve uygulama sureci de tamamen kapatilir.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        runCatching { (application as? MainApplication)?.container?.playbackManager?.release() }
        // Izleme bitti: bekletilen indirmeler devam etsin.
        runCatching { StreamDownloader.onPlaybackStopped() }
        val downloading = runCatching {
            StreamDownloader.active.any { it.isRunning }
        }.getOrDefault(false)
        super.onTaskRemoved(rootIntent)
        if (downloading) {
            // Indirme motoru kullaniyor; sureci simdi oldurme. Ekran kapandigi icin arka plan
            // kontrolu de calismiyor: indirmeler bitince sureci burada kapat.
            shutdownPending = true
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            handler.postDelayed(object : Runnable {
                override fun run() {
                    // Uygulama bu arada yeniden acildiysa kapatma.
                    if (!shutdownPending) return
                    val still = runCatching { StreamDownloader.active.any { it.isRunning } }
                        .getOrDefault(false)
                    if (still) {
                        handler.postDelayed(this, 15_000)
                    } else {
                        shutDownProcess()
                    }
                }
            }, 15_000)
            return
        }
        shutDownProcess()
    }

    private fun shutDownProcess() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    override fun onDestroy() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return
        }

        val manager = getSystemService(NotificationManager::class.java)
        // Kanal onemi sonradan degistirilemez: eski (LOW) kanali sil, sessiz/kucuk (MIN) kanal ac.
        // MIN: durum cubugunda simge yok, bildirim listesinin altinda kucuk tek satir.
        runCatching { manager.deleteNotificationChannel(OLD_CHANNEL_ID) }
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.server_notification_channel),
            NotificationManager.IMPORTANCE_MIN,
        ).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun foregroundServiceType(): Int {
        return if (Build.VERSION.SDK_INT >= 29) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else {
            0
        }
    }

    companion object {
        const val EXTRA_FOREGROUND = "com.stremio.mobile.server.EXTRA_FOREGROUND"

        /** Kaydirip kapatma sonrasi "indirmeler bitince kapan" bekleniyor mu. */
        @Volatile private var shutdownPending = false

        /** Uygulama yeniden acildi: bekleyen kapatmayi iptal et. */
        fun cancelPendingShutdown() {
            shutdownPending = false
        }
        private const val CHANNEL_ID = "streaming_server_min"
        private const val OLD_CHANNEL_ID = "streaming_server"
        private const val NOTIFICATION_ID = 11470
    }
}

