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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.dji.gpsstreamer.ble.BleEngine
import com.dji.gpsstreamer.protocol.CameraMode
import com.dji.gpsstreamer.protocol.CameraStatus
import com.dji.gpsstreamer.protocol.VersionInfo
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

    // Observe state flows
    val isStreaming     by service?.isStreaming?.collectAsState(false)   ?: remember { mutableStateOf(false) }
    val lastLocation    by service?.lastLocation?.collectAsState(null)   ?: remember { mutableStateOf<Location?>(null) }
    val cameraStatus    by service?.cameraStatus?.collectAsState(null)   ?: remember { mutableStateOf<CameraStatus?>(null) }
    val versionInfo     by service?.versionInfo?.collectAsState(null)    ?: remember { mutableStateOf<VersionInfo?>(null) }
    val isRecording     by service?.isRecording?.collectAsState(false)   ?: remember { mutableStateOf(false) }

    val bleEngine = service?.bleEngine
    val connectionState by bleEngine?.connectionState?.collectAsState(BleEngine.ConnectionState.DISCONNECTED)
        ?: remember { mutableStateOf(BleEngine.ConnectionState.DISCONNECTED) }
    val discoveredDevices by bleEngine?.discoveredDevices?.collectAsState(emptyList())
        ?: remember { mutableStateOf(emptyList()) }
    val cameraModel     by bleEngine?.cameraModel?.collectAsState("Unknown")
        ?: remember { mutableStateOf("Unknown") }
    val packetCount     by bleEngine?.packetCount?.collectAsState(0)
        ?: remember { mutableStateOf(0) }
    val seqId           by bleEngine?.seqId?.collectAsState(0)
        ?: remember { mutableStateOf(0) }
    val rssi            by bleEngine?.rssi?.collectAsState(-127)
        ?: remember { mutableStateOf(-127) }

    // Local UI state
    var hasPermissions    by remember { mutableStateOf(checkAllPermissions(context)) }
    var isPairingModeLocal by remember { mutableStateOf(false) }

    // Auto-start streaming when protocol connected
    LaunchedEffect(connectionState) {
        if (connectionState == BleEngine.ConnectionState.PROTOCOL_CONNECTED && !isStreaming) {
            onStartService()
        }
    }

    val permissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results -> hasPermissions = results.values.all { it } }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = BackgroundDark
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(12.dp))
            HeaderView()
            Spacer(Modifier.height(14.dp))

            if (!hasPermissions) {
                PermissionCard(onRequestPermissions = {
                    val perms = mutableListOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        perms += Manifest.permission.BLUETOOTH_SCAN
                        perms += Manifest.permission.BLUETOOTH_CONNECT
                    }
                    permissionsLauncher.launch(perms.toTypedArray())
                })
            } else {
                TelemetryDashboard(
                    isStreaming = isStreaming,
                    connectionState = connectionState,
                    discoveredDevices = discoveredDevices,
                    cameraModel = cameraModel,
                    packetCount = packetCount,
                    seqId = seqId,
                    rssi = rssi,
                    lastLocation = lastLocation,
                    cameraStatus = cameraStatus,
                    versionInfo = versionInfo,
                    isRecording = isRecording,
                    isPairingMode = isPairingModeLocal,
                    onTogglePairingMode = { bleEngine?.setPairingMode(it); isPairingModeLocal = it },
                    onStartScan = { bleEngine?.startScan() },
                    onStopScan  = { bleEngine?.stopScan() },
                    onConnectDevice = { bleEngine?.connect(it) },
                    onDisconnect = { bleEngine?.disconnect() },
                    onStartStream = onStartService,
                    onStopStream  = onStopService,
                    onStartRecording = { bleEngine?.startRecording() },
                    onStopRecording  = { bleEngine?.stopRecording() },
                    onSwitchMode     = { bleEngine?.switchCameraMode(it) },
                    onKeyQs          = { bleEngine?.reportKeyQs() },
                    onKeySnapshot    = { bleEngine?.reportKeySnapshot() },
                    onQueryVersion   = { bleEngine?.queryVersion() },
                    onSleep          = { bleEngine?.setPowerMode(true) },
                    onWake           = { bleEngine?.setPowerMode(false) }
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  Header
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun HeaderView() {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "DJI OSMO GPS TELEMETRY",
            fontSize = 20.sp,
            fontWeight = FontWeight.ExtraBold,
            color = PrimaryCyan,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 1.5.sp
        )
        Text(
            text = "Real-time Telemetry Streamer • BLE Port",
            fontSize = 11.sp,
            color = TextSecondary,
            fontFamily = FontFamily.SansSerif
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  Permissions card
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun PermissionCard(onRequestPermissions: () -> Unit) {
    DjiCard {
        Column(
            modifier = Modifier.padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Permissions Required", color = AccentRose, fontSize = 18.sp,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                "This application requires Bluetooth Scan/Connect and Location permissions to communicate with your DJI Osmo camera and stream GPS telemetry.",
                color = TextSecondary, fontSize = 14.sp, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onRequestPermissions,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryCyan),
                shape = RoundedCornerShape(8.dp)
            ) { Text("Grant Permissions", color = Color.Black, fontWeight = FontWeight.Bold) }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  Dashboard
// ─────────────────────────────────────────────────────────────────────────────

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
    cameraStatus: CameraStatus?,
    versionInfo: VersionInfo?,
    isRecording: Boolean,
    isPairingMode: Boolean,
    onTogglePairingMode: (Boolean) -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnectDevice: (BluetoothDevice) -> Unit,
    onDisconnect: () -> Unit,
    onStartStream: () -> Unit,
    onStopStream: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onSwitchMode: (CameraMode) -> Unit,
    onKeyQs: () -> Unit,
    onKeySnapshot: () -> Unit,
    onQueryVersion: () -> Unit,
    onSleep: () -> Unit,
    onWake: () -> Unit
) {
    val isConnected = connectionState == BleEngine.ConnectionState.PROTOCOL_CONNECTED
    LazyColumn(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 24.dp)
    ) {
        // 1. Connection Status
        item {
            ConnectionStatusCard(
                connectionState = connectionState,
                cameraModel = cameraModel,
                packetCount = packetCount,
                seqId = seqId,
                rssi = rssi,
                versionInfo = versionInfo,
                onDisconnect = onDisconnect,
                onQueryVersion = onQueryVersion
            )
        }

        // 2. Scan & Connect (only when not connected)
        if (!isConnected) {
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

        // 3. Camera Status (live push data — shown once connected)
        if (isConnected) {
            item { CameraStatusCard(cameraStatus = cameraStatus, isRecording = isRecording) }
        }

        // 4. Camera Controls (mode switch, keys, power, recording, stream)
        if (isConnected) {
            item {
                CameraControlCard(
                    isStreaming = isStreaming,
                    isRecording = isRecording,
                    onStartStream = onStartStream,
                    onStopStream = onStopStream,
                    onStartRecording = onStartRecording,
                    onStopRecording = onStopRecording,
                    onSwitchMode = onSwitchMode,
                    onKeyQs = onKeyQs,
                    onKeySnapshot = onKeySnapshot,
                    onSleep = onSleep,
                    onWake = onWake
                )
            }
        }

        // 5. GPS Readings
        item {
            GpsReadingsCard(lastLocation = lastLocation, isStreaming = isStreaming)
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  Connection Status Card
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun ConnectionStatusCard(
    connectionState: BleEngine.ConnectionState,
    cameraModel: String,
    packetCount: Int,
    seqId: Int,
    rssi: Int,
    versionInfo: VersionInfo?,
    onDisconnect: () -> Unit,
    onQueryVersion: () -> Unit
) {
    val statusColor = when (connectionState) {
        BleEngine.ConnectionState.PROTOCOL_CONNECTED -> StatusSuccess
        BleEngine.ConnectionState.CONNECTING,
        BleEngine.ConnectionState.CONNECTED,
        BleEngine.ConnectionState.SERVICES_DISCOVERED,
        BleEngine.ConnectionState.HANDSHAKING -> Color(0xFFFFB300)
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

    // Pulse animation for scanning/connecting
    val infiniteTransition = rememberInfiniteTransition(label = "dot_pulse")
    val dotAlpha by if (connectionState == BleEngine.ConnectionState.SCANNING ||
        connectionState == BleEngine.ConnectionState.HANDSHAKING ||
        connectionState == BleEngine.ConnectionState.RECONNECTING) {
        infiniteTransition.animateFloat(0.2f, 1f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "alpha")
    } else remember { mutableStateOf(1f) }

    DjiCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(statusColor.copy(alpha = dotAlpha))
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(statusText, color = statusColor,
                        fontWeight = FontWeight.Bold, fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace)
                }
                if (rssi != -127 && connectionState == BleEngine.ConnectionState.PROTOCOL_CONNECTED) {
                    Text("$rssi dBm", color = TextSecondary, fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace)
                }
            }

            if (connectionState == BleEngine.ConnectionState.PROTOCOL_CONNECTED) {
                Spacer(Modifier.height(12.dp))
                Text(cameraModel, color = TextPrimary, fontSize = 17.sp,
                    fontWeight = FontWeight.ExtraBold)

                // Version info row
                if (versionInfo != null) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${versionInfo.productId.ifBlank { "?" }} • ${versionInfo.sdkVersion.take(32)}",
                        color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace
                    )
                }

                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Seq: $seqId", color = TextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                    Text("Packets: $packetCount", color = TextSecondary, fontSize = 12.sp, fontFamily = FontFamily.Monospace)
                }
                Spacer(Modifier.height(14.dp))

                // Action row: version query + disconnect
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = onQueryVersion,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, SurfaceBorderDark)
                    ) { Text("Query Version", color = PrimaryCyan, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                    Button(
                        onClick = onDisconnect,
                        colors = ButtonDefaults.buttonColors(containerColor = AccentRose),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f)
                    ) { Text("Disconnect", color = Color.White, fontWeight = FontWeight.Bold) }
                }
            } else {
                Spacer(Modifier.height(8.dp))
                Text("Connect to an Osmo Camera to begin real-time GPS injection.",
                    color = TextSecondary, fontSize = 13.sp)
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  Camera Status Card (live 1D/02 push data)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun CameraStatusCard(cameraStatus: CameraStatus?, isRecording: Boolean) {
    val recColor = if (isRecording) Color(0xFFDC2626) else TextSecondary
    val recAnim = rememberInfiniteTransition(label = "rec")
    val recAlpha by if (isRecording)
        recAnim.animateFloat(0.3f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), "rec_a")
    else remember { mutableStateOf(1f) }

    DjiCard {
        Column(modifier = Modifier.padding(16.dp)) {
            // Header row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("CAMERA STATUS", color = PrimaryCyan, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                if (cameraStatus != null) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (isRecording) {
                            Box(modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(recColor.copy(alpha = recAlpha)))
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(
                            text = cameraStatus.statusLabel,
                            color = if (isRecording) recColor else StatusSuccess,
                            fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            if (cameraStatus == null) {
                Box(modifier = Modifier.fillMaxWidth().height(60.dp),
                    contentAlignment = Alignment.Center) {
                    Text("Waiting for camera status push…", color = TextSecondary, fontSize = 13.sp)
                }
            } else {
                // Row 1: Mode + Resolution + FPS
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusItem("MODE", cameraStatus.modeName, Modifier.weight(1.5f))
                    StatusItem("RESOLUTION", cameraStatus.resolutionLabel, Modifier.weight(1f))
                    StatusItem("FPS", cameraStatus.fpsLabel, Modifier.weight(1f))
                }
                Spacer(Modifier.height(8.dp))
                // Row 2: EIS + Battery + SD
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusItem("EIS", cameraStatus.eisLabel, Modifier.weight(1f))
                    StatusItem("BATTERY", "${cameraStatus.batPercent}%",
                        modifier = Modifier.weight(1f),
                        valueColor = when {
                            cameraStatus.batPercent > 50 -> StatusSuccess
                            cameraStatus.batPercent > 20 -> Color(0xFFFFB300)
                            else -> AccentRose
                        }
                    )
                    StatusItem("SD FREE", "${cameraStatus.remainCapacityMb} MB", Modifier.weight(1f))
                }
                if (isRecording) {
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatusItem("REC TIME",
                            "%02d:%02d".format(cameraStatus.recordTimeSec / 60, cameraStatus.recordTimeSec % 60),
                            Modifier.weight(1f), valueColor = recColor)
                        StatusItem("REMAINING",
                            "%02d:%02d".format(cameraStatus.remainTimeSec / 60, cameraStatus.remainTimeSec % 60),
                            Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
fun StatusItem(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = TextPrimary
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF0F172A))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(label, color = TextSecondary, fontSize = 8.sp,
            fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(3.dp))
        Text(value, color = valueColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  Camera Control Card (mode switch, key report, power, stream, recording)
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun CameraControlCard(
    isStreaming: Boolean,
    isRecording: Boolean,
    onStartStream: () -> Unit,
    onStopStream: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onSwitchMode: (CameraMode) -> Unit,
    onKeyQs: () -> Unit,
    onKeySnapshot: () -> Unit,
    onSleep: () -> Unit,
    onWake: () -> Unit
) {
    var selectedMode by remember { mutableStateOf(CameraMode.VIDEO) }
    var modeMenuExpanded by remember { mutableStateOf(false) }

    DjiCard {
        Column(modifier = Modifier.padding(16.dp)) {

            // ── GPS Stream ──────────────────────────────────────────────────
            SectionLabel("GPS TELEMETRY STREAM")
            Spacer(Modifier.height(8.dp))
            Text(
                "Foreground GPS injector. Acquires location radio lock at 1 Hz and delivers frames to camera.",
                color = TextSecondary, fontSize = 12.sp
            )
            Spacer(Modifier.height(12.dp))
            if (isStreaming) {
                Button(onClick = onStopStream,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRose),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text("Stop Telemetry Stream", color = Color.White, fontWeight = FontWeight.Bold)
                }
            } else {
                Button(onClick = onStartStream,
                    colors = ButtonDefaults.buttonColors(containerColor = SecondaryTeal),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text("Start Live 1 Hz Telemetry", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(16.dp))
            DjiDivider()
            Spacer(Modifier.height(16.dp))

            // ── Recording Control ──────────────────────────────────────────
            SectionLabel("RECORDING CONTROL")
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onStartRecording,
                    enabled = !isRecording,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFDC2626),
                        disabledContainerColor = Color(0xFF7F1D1D)
                    ),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.weight(1f)) {
                    Text("● START REC", color = Color.White, fontWeight = FontWeight.Bold)
                }
                Button(onClick = onStopRecording,
                    enabled = isRecording,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF475569),
                        disabledContainerColor = Color(0xFF1E293B)
                    ),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.weight(1f)) {
                    Text("■ STOP REC", color = Color.White, fontWeight = FontWeight.Bold)
                }
            }

            Spacer(Modifier.height(16.dp))
            DjiDivider()
            Spacer(Modifier.height(16.dp))

            // ── Mode Switch ────────────────────────────────────────────────
            SectionLabel("CAMERA MODE SWITCH")
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                // Dropdown
                Box(modifier = Modifier.weight(1f)) {
                    OutlinedButton(
                        onClick = { modeMenuExpanded = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, SurfaceBorderDark)
                    ) {
                        Text(selectedMode.label, color = TextPrimary, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f))
                        Text("▾", color = PrimaryCyan, fontWeight = FontWeight.Bold)
                    }
                    DropdownMenu(
                        expanded = modeMenuExpanded,
                        onDismissRequest = { modeMenuExpanded = false },
                        modifier = Modifier.background(Color(0xFF1E293B))
                    ) {
                        CameraMode.values().forEach { mode ->
                            DropdownMenuItem(
                                text = {
                                    Text(mode.label, color = if (mode == selectedMode) PrimaryCyan else TextPrimary,
                                        fontWeight = if (mode == selectedMode) FontWeight.Bold else FontWeight.Normal)
                                },
                                onClick = { selectedMode = mode; modeMenuExpanded = false }
                            )
                        }
                    }
                }
                Button(
                    onClick = { onSwitchMode(selectedMode) },
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryCyan),
                    shape = RoundedCornerShape(8.dp)
                ) { Text("Switch", color = Color.Black, fontWeight = FontWeight.Bold) }
            }

            Spacer(Modifier.height(16.dp))
            DjiDivider()
            Spacer(Modifier.height(16.dp))

            // ── Key Reports ────────────────────────────────────────────────
            SectionLabel("VIRTUAL KEY CONTROLS")
            Spacer(Modifier.height(4.dp))
            Text("Simulate physical button presses on the camera.", color = TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = onKeyQs,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF6D28D9)),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.weight(1f)) {
                    Text("QS Cycle", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
                Button(onClick = onKeySnapshot,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0369A1)),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.weight(1f)) {
                    Text("Snapshot", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }

            Spacer(Modifier.height(16.dp))
            DjiDivider()
            Spacer(Modifier.height(16.dp))

            // ── Power Mode ─────────────────────────────────────────────────
            SectionLabel("POWER MODE")
            Spacer(Modifier.height(4.dp))
            Text("Sleep: camera screen off, BLE stays alive. Wake: return to preview.",
                color = TextSecondary, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onWake,
                    modifier = Modifier.weight(1f), shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, StatusSuccess)) {
                    Text("☀ Wake", color = StatusSuccess, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(onClick = onSleep,
                    modifier = Modifier.weight(1f), shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, TextSecondary)) {
                    Text("☽ Sleep", color = TextSecondary, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  Scan Section Card
// ─────────────────────────────────────────────────────────────────────────────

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
    DjiCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("DISCOVER CAMERAS", color = PrimaryCyan, fontSize = 13.sp,
                fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(12.dp))

            // Pairing toggle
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
                    Text("Pairing Mode", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("Enable for first-time connection popup on camera", color = TextSecondary, fontSize = 11.sp)
                }
                Switch(checked = isPairingMode, onCheckedChange = onTogglePairingMode,
                    colors = SwitchDefaults.colors(checkedThumbColor = PrimaryCyan))
            }
            Spacer(Modifier.height(12.dp))

            // Scan button
            if (connectionState == BleEngine.ConnectionState.SCANNING) {
                Button(onClick = onStopScan,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentRose),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text("Stop Scanning", color = Color.White, fontWeight = FontWeight.Bold)
                }
            } else {
                Button(onClick = onStartScan,
                    enabled = connectionState != BleEngine.ConnectionState.CONNECTING,
                    colors = ButtonDefaults.buttonColors(containerColor = PrimaryCyan),
                    shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Text("Scan for DJI Cameras", color = Color.Black, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.height(12.dp))

            // Device list
            if (discoveredDevices.isEmpty()) {
                Box(modifier = Modifier
                    .fillMaxWidth().height(90.dp)
                    .border(BorderStroke(1.dp, Color(0x22FFFFFF)), RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center) {
                    Text(
                        if (connectionState == BleEngine.ConnectionState.SCANNING) "Searching…"
                        else "No cameras found yet",
                        color = TextSecondary, fontSize = 13.sp
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp)) {
                    discoveredDevices.forEach { device ->
                        DeviceItem(device = device) { onConnectDevice(device) }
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
            Text(device.name ?: "Osmo Camera", color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(device.address, color = TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
        }
        Text("CONNECT →", color = PrimaryCyan, fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold, fontFamily = FontFamily.Monospace)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  GPS Readings Card
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun GpsReadingsCard(lastLocation: Location?, isStreaming: Boolean) {
    var lastNonZeroBearing by remember { mutableStateOf(0) }
    LaunchedEffect(lastLocation) {
        lastLocation?.let { if (it.hasBearing() && it.bearing > 0f) lastNonZeroBearing = it.bearing.toInt() }
    }

    DjiCard {
        Column(modifier = Modifier.padding(16.dp)) {
            Text("LIVE GNSS TELEMETRY", color = PrimaryCyan, fontSize = 13.sp,
                fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(12.dp))

            if (lastLocation == null) {
                Box(modifier = Modifier.fillMaxWidth().height(100.dp),
                    contentAlignment = Alignment.Center) {
                    Text(if (isStreaming) "Acquiring GPS fix…" else "Telemetry engine idle",
                        color = TextSecondary, fontSize = 13.sp)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReadingItem("LATITUDE",  "%.6f°".format(lastLocation.latitude),  Modifier.weight(1f))
                        ReadingItem("LONGITUDE", "%.6f°".format(lastLocation.longitude), Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReadingItem("ALTITUDE", "%.1f m".format(lastLocation.altitude), Modifier.weight(1f))
                        ReadingItem("SPEED",    "%.1f km/h".format(lastLocation.speed * 3.6f), Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ReadingItem("HEADING",
                            if (lastLocation.hasBearing()) "${lastLocation.bearing.toInt()}°"
                            else "$lastNonZeroBearing° (idle)", Modifier.weight(1f))
                        ReadingItem("ACCURACY", "±%.1fm".format(lastLocation.accuracy), Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val sats = lastLocation.extras?.getInt("satellites") ?: 10
                        ReadingItem("SATELLITES", "$sats Active", Modifier.weight(1f))
                        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply { timeInMillis = lastLocation.time }
                        ReadingItem("UTC TIME", "%02d:%02d:%02d".format(
                            cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND)
                        ), Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
fun ReadingItem(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier
        .clip(RoundedCornerShape(8.dp))
        .background(Color(0xFF0F172A))
        .padding(12.dp)) {
        Text(label, color = TextSecondary, fontSize = 9.sp, fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace)
        Spacer(Modifier.height(4.dp))
        Text(value, color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
//  Shared helpers / mini-components
// ─────────────────────────────────────────────────────────────────────────────

@Composable
fun DjiCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().shadow(8.dp, RoundedCornerShape(16.dp)),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, SurfaceBorderDark)
    ) { content() }
}

@Composable
fun DjiDivider() {
    Divider(color = Color(0x11FFFFFF), thickness = 1.dp)
}

@Composable
fun SectionLabel(text: String) {
    Text(text, color = PrimaryCyan, fontSize = 12.sp,
        fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
}

// ─────────────────────────────────────────────────────────────────────────────
//  Permission check helper
// ─────────────────────────────────────────────────────────────────────────────

private fun checkAllPermissions(context: Context): Boolean {
    val loc = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
              PackageManager.PERMISSION_GRANTED
    val btOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    else true
    return loc && btOk
}
