package com.dji.gpsstreamer

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import com.dji.gpsstreamer.service.GpsTelemetryService
import com.dji.gpsstreamer.ui.MainScreen
import com.dji.gpsstreamer.ui.theme.DjiOsmoGpsStreamerTheme

class MainActivity : ComponentActivity() {

    companion object {
        private const val TAG = "MainActivity"
    }

    private var gpsService: GpsTelemetryService? = null
    private var isBound by mutableStateOf(false)

    // Service Connection
    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as GpsTelemetryService.LocalBinder
            gpsService = binder.getService()
            isBound = true
            Log.i(TAG, "Service bound successfully")
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            gpsService = null
            isBound = false
            Log.i(TAG, "Service unbound")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Log.i(TAG, "onCreate called")

        // Bind to GpsTelemetryService to get real-time state updates
        val intent = Intent(this, GpsTelemetryService::class.java)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)

        setContent {
            DjiOsmoGpsStreamerTheme {
                // Pass service binder to Compose UI
                MainScreen(
                    service = if (isBound) gpsService else null,
                    onStartService = { startGpsService() },
                    onStopService = { stopGpsService() }
                )
            }
        }
    }

    private fun startGpsService() {
        val startIntent = Intent(this, GpsTelemetryService::class.java).apply {
            action = GpsTelemetryService.ACTION_START
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            startForegroundService(startIntent)
        } else {
            startService(startIntent)
        }
        Log.i(TAG, "Sent ACTION_START to GpsTelemetryService")
    }

    private fun stopGpsService() {
        val stopIntent = Intent(this, GpsTelemetryService::class.java).apply {
            action = GpsTelemetryService.ACTION_STOP
        }
        startService(stopIntent)
        Log.i(TAG, "Sent ACTION_STOP to GpsTelemetryService")
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isBound) {
            unbindService(serviceConnection)
            isBound = false
            gpsService = null
        }
    }
}
