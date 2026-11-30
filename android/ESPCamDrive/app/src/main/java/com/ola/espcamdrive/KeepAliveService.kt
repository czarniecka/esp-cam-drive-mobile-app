package com.ola.espcamdrive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.os.Build
import androidx.core.location.LocationManagerCompat
import android.location.LocationManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Utrzymuje aplikację przy życiu po zgaszeniu ekranu (usługa pierwszoplanowa + blokady
 * CPU i WiFi), dzięki czemu pętla zdjęć dalej działa. Odpowiednik BackgroundKeeper z iOS.
 */
class KeepAliveService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            val model = (application as EspApp).model
            if (model.recording) model.stopRecording()
            if (model.autoRunning) model.stopAuto()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Kamera i nagrywanie", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, KeepAliveService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("ESP Cam Drive")
            .setContentText(intent?.getStringExtra(EXTRA_TEXT) ?: "Cykl działa")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(android.R.drawable.ic_media_pause, "Zatrzymaj", stop)
            .build()
        val model = (application as EspApp).model
        val trackLocation = intent?.getBooleanExtra(EXTRA_LOCATION, false) == true &&
            model.geotagPhotos && model.photoLocation.hasPermission &&
            LocationManagerCompat.isLocationEnabled(getSystemService(LocationManager::class.java))
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (trackLocation && Build.VERSION.SDK_INT >= 29) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        ServiceCompat.startForeground(this, 1, n, types)
        model.setLocationServiceActive(trackLocation)

        if (wake == null) {
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "espcamdrive:cycle").apply { acquire() }
            @Suppress("DEPRECATION")
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "espcamdrive:wifi").apply { acquire() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        (application as EspApp).model.setLocationServiceActive(false)
        wake?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
        wake = null; wifi = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "cycle"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_LOCATION = "location"
        private const val ACTION_STOP = "com.ola.espcamdrive.STOP"

        fun start(c: Context, text: String, trackLocation: Boolean = false) {
            c.startForegroundService(Intent(c, KeepAliveService::class.java)
                .putExtra(EXTRA_TEXT, text).putExtra(EXTRA_LOCATION, trackLocation))
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, KeepAliveService::class.java))
        }
    }
}
