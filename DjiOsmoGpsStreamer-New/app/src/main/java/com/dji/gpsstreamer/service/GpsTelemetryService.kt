package com.dji.gpsstreamer.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.dji.gpsstreamer.MainActivity
import com.dji.gpsstreamer.ble.BleEngine
import com.dji.gpsstreamer.protocol.CameraStatus
import com.dji.gpsstreamer.protocol.VersionInfo
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Foreground Service that handles GPS location gathering (1 Hz default) and
 * feeds it to BleEngine, while exposing all camera state flows to the UI.
 */
class GpsTelemetryService : Service() {

    companion object {
        private const val TAG = "GpsTelemetryService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "gps_telemetry_channel"

        const val ACTION_START = "ACTION_START_GPS"
        const val ACTION_STOP  = "ACTION_STOP_GPS"
    }

    private val binder = LocalBinder()

    // Core engines
    lateinit var bleEngine: BleEngine
        private set

    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var wakeLock: PowerManager.WakeLock? = null
    private var isServiceRunning = false

    // ── State flows (own + mirrors from BleEngine for UI convenience) ─────────

    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming

    private val _lastLocation = MutableStateFlow<Location?>(null)
    val lastLocation: StateFlow<Location?> = _lastLocation

    /** Proxied from BleEngine — live camera status push. */
    val cameraStatus: StateFlow<CameraStatus?> get() = bleEngine.cameraStatus

    /** Proxied from BleEngine — version query result. */
    val versionInfo: StateFlow<VersionInfo?> get() = bleEngine.versionInfo

    /** Proxied from BleEngine — recording state derived from status push. */
    val isRecording: StateFlow<Boolean> get() = bleEngine.isRecording

    inner class LocalBinder : Binder() {
        fun getService(): GpsTelemetryService = this@GpsTelemetryService
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Service onCreate")
        bleEngine = BleEngine(applicationContext)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!isServiceRunning) startForegroundService()
            ACTION_STOP  -> if (isServiceRunning)  stopForegroundService()
        }
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startForegroundService() {
        Log.i(TAG, "Starting foreground GPS service…")
        isServiceRunning = true
        _isStreaming.value = true

        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Acquiring GPS fix…"))

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GpsTelemetry::WakeLock").apply {
            acquire(3600 * 1000L)
        }

        val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).apply {
            setMinUpdateIntervalMillis(1000L)
            setMaxUpdateDelayMillis(0L)
        }.build()

        fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, mainLooper)
    }

    private fun stopForegroundService() {
        Log.i(TAG, "Stopping foreground GPS service…")
        isServiceRunning = false
        _isStreaming.value = false
        fusedLocationClient.removeLocationUpdates(locationCallback)
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
        bleEngine.disconnect()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val location = result.lastLocation ?: return
            _lastLocation.value = location
            Log.i(TAG, "Location: Lat=${location.latitude} Lon=${location.longitude} Acc=${location.accuracy}m")

            // Update notification text
            val status = cameraStatus.value
            val notifText = if (status != null && status.isRecording) {
                "🔴 REC ${status.recordTimeSec}s • Bat ${status.batPercent}% • %.5f, %.5f"
                    .format(location.latitude, location.longitude)
            } else {
                "Streaming 1Hz • Lat %.5f, Lon %.5f".format(location.latitude, location.longitude)
            }
            updateNotification(notifText)

            bleEngine.streamLocation(location)
        }
    }

    // ── Notification helpers ──────────────────────────────────────────────────

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, "GPS Telemetry Streamer Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = "Keeps GPS telemetry transmission active in background" }
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DJI Osmo Telemetry Service")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pi)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification(text: String) {
        if (!isServiceRunning) return
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.i(TAG, "Service onDestroy")
        if (isServiceRunning) stopForegroundService()
    }
}
