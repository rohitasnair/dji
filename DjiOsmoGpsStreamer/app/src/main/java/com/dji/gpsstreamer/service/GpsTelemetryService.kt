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
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Foreground Service that handles 1Hz GPS location gathering and feeds it to BleEngine.
 * Holds CPU and Location radios active via persistent notification and WakeLocks.
 */
class GpsTelemetryService : Service() {

    companion object {
        private const val TAG = "GpsTelemetryService"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "gps_telemetry_channel"

        const val ACTION_START = "ACTION_START_GPS"
        const val ACTION_STOP = "ACTION_STOP_GPS"
    }

    private val binder = LocalBinder()
    
    // Core engines
    lateinit var bleEngine: BleEngine
        private set
        
    private lateinit var fusedLocationClient: FusedLocationProviderClient
    private var wakeLock: PowerManager.WakeLock? = null
    private var isServiceRunning = false

    // State flows for UI binding
    private val _isStreaming = MutableStateFlow(false)
    val isStreaming: StateFlow<Boolean> = _isStreaming

    private val _lastLocation = MutableStateFlow<Location?>(null)
    val lastLocation: StateFlow<Location?> = _lastLocation

    inner class LocalBinder : Binder() {
        fun getService(): GpsTelemetryService = this@GpsTelemetryService
    }

    override fun onCreate() {
        super.onCreate();
        Log.i(TAG, "Service onCreate called")
        bleEngine = BleEngine(applicationContext)
        fusedLocationClient = LocationServices.getFusedLocationProviderClient(this)
    }

    override fun onBind(intent: Intent?): IBinder {
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (!isServiceRunning) {
                    startForegroundService()
                }
            }
            ACTION_STOP -> {
                if (isServiceRunning) {
                    stopForegroundService()
                }
            }
        }
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startForegroundService() {
        Log.i(TAG, "Starting GPS Foreground Service...")
        isServiceRunning = true
        _isStreaming.value = true

        // 1. Create Notification Channel
        createNotificationChannel()

        // 2. Start Foreground with persistent notification
        val notification = buildNotification("Waiting for GPS signal...")
        startForeground(NOTIFICATION_ID, notification)

        // 3. Acquire CPU WakeLock
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GpsTelemetry::WakeLock").apply {
            acquire(3600*1000L) // 1 hour safety timeout
        }

        // 4. Start 1Hz Location Updates
        val locationRequest = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1000L).apply {
            setMinUpdateIntervalMillis(1000L)
            setMaxUpdateDelayMillis(0L) // Deliver instantly without buffering
        }.build()

        fusedLocationClient.requestLocationUpdates(locationRequest, locationCallback, mainLooper)
    }

    private fun stopForegroundService() {
        Log.i(TAG, "Stopping GPS Foreground Service...")
        isServiceRunning = false
        _isStreaming.value = false

        // Stop updates
        fusedLocationClient.removeLocationUpdates(locationCallback)

        // Release WakeLock
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        wakeLock = null

        // Disconnect BLE connection
        bleEngine.disconnect()

        // Stop foreground
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(locationResult: LocationResult) {
            Log.d(TAG, "onLocationResult received. Size: ${locationResult.locations.size}")
            val location = locationResult.lastLocation
            if (location == null) {
                Log.w(TAG, "onLocationResult: lastLocation is null!")
                return
            }
            _lastLocation.value = location
            Log.i(TAG, "onLocationResult: New location Lat: ${location.latitude}, Lon: ${location.longitude}, Acc: ${location.accuracy}m")

            // Update Foreground Notification with live info
            updateNotification("Telemetry streaming actively at 1Hz\nLat: %.5f, Lon: %.5f".format(location.latitude, location.longitude))

            // Forward to BLE Engine
            bleEngine.streamLocation(location)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "GPS Telemetry Streamer Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps GPS telemetry transmission active when locked or backgrounded"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DJI Osmo Telemetry Service")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification(text: String) {
        if (!isServiceRunning) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.i(TAG, "Service onDestroy called")
        if (isServiceRunning) {
            stopForegroundService()
        }
    }
}
