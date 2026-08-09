package com.dji.gpsstreamer.ui

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.dji.gpsstreamer.ble.BleEngine
import com.dji.gpsstreamer.service.GpsTelemetryService
import com.dji.gpsstreamer.ui.theme.*
import java.util.Calendar
import java.util.TimeZone

@Composable
fun MainScreen(
    service: GpsTelemetryService?,
    onStartService: () -> Unit,
    onStopService: () -> Unit
) {
    val context = LocalContext.current

    // Observe State Flows from Service and BLE Engine
    val isStreaming by service?.isStreaming?.collectAsState(initial = false) ?: remember { mutableStateOf(false) }
    val lastLocation by service?.lastLocation?.collectAsState(initial = null) ?: remember { mutableStateOf<Location?>(null) }
    
    val bleEngine = service?.bleEngine
    val connectionState by bleEngine?.connectionState?.collectAsState(initial = BleEngine.ConnectionState.DISCONNECTED) 
        ?: remember { mutableStateOf(BleEngine.ConnectionState.DISCONNECTED) }
    val discoveredDevices by bleEngine?.discoveredDevices?.collectAsState(initial = emptyList()) 
        ?: remember { mutableStateOf(emptyList()) }
    val cameraModel by bleEngine?.cameraModel?.collectAsState(initial = "Unknown") 
        ?: remember { mutableStateOf("Unknown") }
    val packetCount by bleEngine?.packetCount?.collectAsState(initial = 0) 
        ?: remember { mutableStateOf(0) }
    val seqId by bleEngine?.seqId?.collectAsState(initial = 0) 
        ?: remember { mutableStateOf(0) }
    val rssi by bleEngine?.rssi?.collectAsState(initial = -127) 
        ?: remember { mutableStateOf(-127) }

    // Local UI State
    var hasPermissions by remember { mutableStateOf(checkAllPermissions(context)) }
    var isPairingModeLocal by remember { mutableStateOf(false) }

    // Auto-start GpsTelemetryService when protocol handshake is complete
    LaunchedEffect(connectionState) {
        if (connectionState == BleEngine.ConnectionState.PROTOCOL_CONNECTED && !isStreaming) {
            onStartService()
        }
    }

    // Permissions Request Launcher
    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        hasPermissions = results.values.all { it }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = BackgroundDark
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Header Section
            HeaderView()

            Spacer(modifier = Modifier.height(16.dp))

            if (!hasPermissions) {
                // Permissions Required Card
                PermissionCard(onRequestPermissions = {
                    val permissions = mutableListOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        permissions.add(Manifest.permission.BLUETOOTH_SCAN)
                        permissions.add(Manifest.permission.BLUETOOTH_CONNECT)
                    }
                    permissionsLauncher.launch(permissions.toTypedArray())
                })
            } else {
                // Main Dashboard
                TelemetryDashboard(
                    isStreaming = isStreaming,
                    connectionState = connectionState,
                    discoveredDevices = discoveredDevices,
                    cameraModel = cameraModel,
                    packetCount = packetCount,
                    seqId = seqId,
                    rssi = rssi,
                    lastLocation = lastLocation,
                    isPairingMode = isPairingModeLocal,
                    onTogglePairingMode = { enabled ->
                        isPairingModeLocal = enabled
                        bleEngine?.setPairingMode(enabled)
                    },
                    onStartScan = { bleEngine?.startScan() },
                    onStopScan = { bleEngine?.stopScan() },
                    onConnectDevice = { device -> bleEngine?.connect(device) },
                    onDisconnect = { bleEngine?.disconnect() },
                    onStartStream = onStartService,
                    onStopStream = onStopService,
                    onStartRecording = { bleEngine?.startRecording() },
                    onStopRecording = { bleEngine?.stopRecording() }
                )
            }
        }
    }
}

@Composable
fun HeaderView() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "DJI OSMO GPS TELEMETRY",
            fontSize = 22.sp,
            fontWeight = FontWeight.ExtraBold,
            color = PrimaryCyan,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 1.5.sp
        )
        Text(
            text = "Real-time Telemetry Streamer • BLE Port",
            fontSize = 12.sp,
            color = TextSecondary,
            fontFamily = FontFamily.SansSerif
        )
    }
}

@Composable
fun PermissionCard(onRequestPermissions: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp)
            .shadow(12.dp, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, SurfaceBorderDark)
    ) {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = "Permissions Required",
                color = AccentRose,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = "This application requires Bluetooth Scan/Connect and Location permissions to communicate with your DJI Osmo camera and gather GPS telemetry.",
                color = TextSecondary,
                fontSize = 14.sp,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(20.dp))
            Button(
                onClick = onRequestPermissions,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryCyan),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text("Grant Permissions", color = Color.Black, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
fun TelemetryDashboard(
    isStreaming: Boolean,
    connectionState: BleEngine.ConnectionState,
    discoveredDevices: List<BluetoothDevice>,
    cameraModel: String,
    packetCount: Int,
    seqId: Int,
    rssi: Int,
    lastLocation: Location?,
    isPairingMode: Boolean,
    onTogglePairingMode: (Boolean) -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnectDevice: (BluetoothDevice) -> Unit,
    onDisconnect: () -> Unit,
    onStartStream: () -> Unit,
    onStopStream: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Connection Status Card
        item {
            ConnectionStatusCard(
                connectionState = connectionState,
                cameraModel = cameraModel,
                packetCount = packetCount,
                seqId = seqId,
                rssi = rssi,
                onDisconnect = onDisconnect
            )
        }

        // 2. Scan and Connect Section (if not Protocol Connected)
        if (connectionState != BleEngine.ConnectionState.PROTOCOL_CONNECTED) {
            item {
                ScanSectionCard(
                    connectionState = connectionState,
                    discoveredDevices = discoveredDevices,
                    isPairingMode = isPairingMode,
                    onTogglePairingMode = onTogglePairingMode,
                    onStartScan = onStartScan,
                    onStopScan = onStopScan,
                    onConnectDevice = onConnectDevice
                )
            }
        }

        // 3. Telemetry Stream Control
        if (connectionState == BleEngine.ConnectionState.PROTOCOL_CONNECTED) {
            item {
                StreamControlCard(
                    isStreaming = isStreaming,
                    onStartStream = onStartStream,
                    onStopStream = onStopStream,
                    onStartRecording = onStartRecording,
                    onStopRecording = onStopRecording
                )
            }
        }

        // 4. GPS Live Readings Card
        item {
            GpsReadingsCard(
                lastLocation = lastLocation,
                isStreaming = isStreaming
            )
        }
    }
}

@Composable
fun ConnectionStatusCard(
    connectionState: BleEngine.ConnectionState,
    cameraModel: String,
    packetCount: Int,
    seqId: Int,
    rssi: Int,
    onDisconnect: () -> Unit
) {
    val statusColor = when (connectionState) {
        BleEngine.ConnectionState.PROTOCOL_CONNECTED -> StatusSuccess
        BleEngine.ConnectionState.CONNECTING,
        BleEngine.ConnectionState.CONNECTED,
        BleEngine.ConnectionState.SERVICES_DISCOVERED,
        BleEngine.ConnectionState.HANDSHAKING -> Color(0xFFFFB300) // Orange
        BleEngine.ConnectionState.SCANNING -> PrimaryCyan
        BleEngine.ConnectionState.RECONNECTING -> AccentRose
        else -> TextSecondary
    }

    val statusText = when (connectionState) {
        BleEngine.ConnectionState.PROTOCOL_CONNECTED -> "TELEMETRY ACTIVE"
        BleEngine.ConnectionState.CONNECTING -> "BLE CONNECTING"
        BleEngine.ConnectionState.CONNECTED -> "BLE CONNECTED"
        BleEngine.ConnectionState.SERVICES_DISCOVERED -> "SERVICES DISCOVERED"
        BleEngine.ConnectionState.HANDSHAKING -> "HANDSHAKING"
        BleEngine.ConnectionState.SCANNING -> "SCANNING FOR CAMERAS"
        BleEngine.ConnectionState.RECONNECTING -> "RECONNECTING"
        else -> "DISCONNECTED"
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, SurfaceBorderDark)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            // Status bar indicator
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(statusColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = statusText,
                        color = statusColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                if (connectionState == BleEngine.ConnectionState.PROTOCOL_CONNECTED ||
                    connectionState == BleEngine.ConnectionState.HANDSHAKING) {
                    Text(
                        text = "RSSI: ${if (rssi == -127) "--" else "$rssi dBm"}",
                        color = TextSecondary,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Details
            if (connectionState == BleEngine.ConnectionState.PROTOCOL_CONNECTED) {
                Text(
                    text = "Camera: $cameraModel",
                    color = TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(text = "Seq ID: $seqId", color = TextSecondary, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                    Text(text = "Packets Streamed: $packetCount", color = TextSecondary, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                }
                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = onDisconnect,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRose),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Disconnect Link", color = Color.White, fontWeight = FontWeight.Bold)
                }
            } else {
                Text(
                    text = "Connect to an Osmo Camera to begin real-time GPS injection.",
                    color = TextSecondary,
                    fontSize = 13.sp
                )
            }
        }
    }
}

@Composable
fun ScanSectionCard(
    connectionState: BleEngine.ConnectionState,
    discoveredDevices: List<BluetoothDevice>,
    isPairingMode: Boolean,
    onTogglePairingMode: (Boolean) -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnectDevice: (BluetoothDevice) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, SurfaceBorderDark)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "DISCOVER CAMERAS",
                color = PrimaryCyan,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )

            Spacer(modifier = Modifier.height(12.dp))

            // Pairing Mode Switch Row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0F172A))
                    .padding(12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(text = "Pairing Mode", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text(text = "Enable for first time connection pop-up", color = TextSecondary, fontSize = 11.sp)
                }
                Switch(
                    checked = isPairingMode,
                    onCheckedChange = onTogglePairingMode,
                    colors = SwitchDefaults.colors(checkedThumbColor = PrimaryCyan)
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Scan Action Button
            if (connectionState == BleEngine.ConnectionState.SCANNING) {
                Button(
                    onClick = onStopScan,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRose),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Stop Scanning", color = Color.White, fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = onStartScan,
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryCyan),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = connectionState != BleEngine.ConnectionState.CONNECTING
                ) {
                    Text("Scan for Cameras", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Devices list
            if (discoveredDevices.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp)
                        .border(BorderStroke(1.dp, Color(0x22FFFFFF)), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (connectionState == BleEngine.ConnectionState.SCANNING) "Searching..." else "No cameras scanned",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                }
            } else {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                ) {
                    discoveredDevices.forEach { device ->
                        DeviceItem(device = device, onConnect = { onConnectDevice(device) })
                    }
                }
            }
        }
    }
}

@Composable
fun DeviceItem(device: BluetoothDevice, onConnect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x11FFFFFF))
            .border(BorderStroke(0.5.dp, Color(0x22FFFFFF)), RoundedCornerShape(8.dp))
            .clickable(onClick = onConnect)
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column {
            Text(text = device.name ?: "Osmo Camera", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(text = device.address, color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
        Text(
            text = "CONNECT",
            color = PrimaryCyan,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
fun StreamControlCard(
    isStreaming: Boolean,
    onStartStream: () -> Unit,
    onStopStream: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, SurfaceBorderDark)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "STREAM ENGINE CONTROL",
                color = PrimaryCyan,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Enable foreground GPS injector. The engine maintains location radio lock (1Hz updates) and locks the CPU to guarantee zero frame drops.",
                color = TextSecondary,
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.height(16.dp))

            if (isStreaming) {
                Button(
                    onClick = onStopStream,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRose),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Stop Telemetry Stream", color = Color.White, fontWeight = FontWeight.Bold)
                }
            } else {
                Button(
                    onClick = onStartStream,
                    colors = ButtonDefaults.buttonColors(containerColor = SecondaryTeal),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Start Live 1Hz Telemetry", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            Divider(color = Color(0x11FFFFFF))
            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "CAMERA RECORDING CONTROL",
                color = PrimaryCyan,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Trigger video recording start and stop directly on the Osmo camera.",
                color = TextSecondary,
                fontSize = 12.sp
            )
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onStartRecording,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)), // Red
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("START REC", color = Color.White, fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = onStopRecording,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF475569)), // Slate
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("STOP REC", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun GpsReadingsCard(
    lastLocation: Location?,
    isStreaming: Boolean
) {
    var lastNonZeroBearing by remember { mutableStateOf(0) }

    LaunchedEffect(lastLocation) {
        lastLocation?.let { loc ->
            if (loc.hasBearing() && loc.bearing > 0.0f) {
                lastNonZeroBearing = loc.bearing.toInt()
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(8.dp, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, SurfaceBorderDark)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "LIVE GNSS TELEMETRY",
                color = PrimaryCyan,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace
            )

            Spacer(modifier = Modifier.height(12.dp))

            if (lastLocation == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(120.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (isStreaming) "Acquiring GPS Fix..." else "Telemetry engine idle",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                }
            } else {
                // Display GPS Readings in clean Grid
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReadingItem(label = "Latitude", value = "%.6f°".format(lastLocation.latitude), modifier = Modifier.weight(1f))
                        ReadingItem(label = "Longitude", value = "%.6f°".format(lastLocation.longitude), modifier = Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReadingItem(label = "Altitude", value = "%.1f m".format(lastLocation.altitude), modifier = Modifier.weight(1f))
                        ReadingItem(
                            label = "Speed",
                            value = "%.1f km/h".format(lastLocation.speed * 3.6f),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReadingItem(
                            label = "Heading",
                            value = if (lastLocation.hasBearing()) {
                                "${lastLocation.bearing.toInt()}°"
                            } else {
                                "$lastNonZeroBearing° (Idle)"
                            },
                            modifier = Modifier.weight(1f)
                        )
                        ReadingItem(
                            label = "Accuracy",
                            value = "±%.1fm".format(lastLocation.accuracy),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val satellites = lastLocation.extras?.getInt("satellites") ?: 10
                        ReadingItem(label = "Satellites", value = "$satellites Active", modifier = Modifier.weight(1f))
                        val calendar = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                            timeInMillis = lastLocation.time
                        }
                        val timeStr = "%02d:%02d:%02d".format(calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), calendar.get(Calendar.SECOND))
                        ReadingItem(label = "UTC Time", value = "$timeStr", modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
fun ReadingItem(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0F172A))
            .padding(12.dp)
    ) {
        Text(text = label.uppercase(), color = TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = value, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

// Helpers
private fun checkAllPermissions(context: Context): Boolean {
    val fineLocation = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val coarseLocation = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    
    val bluetoothOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

    return fineLocation && coarseLocation && bluetoothOk
}
