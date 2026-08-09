# DJI Osmo GPS Telemetry Streamer Implementation Checklist

- [x] **Phase 1: Project Setup & Build Configurations**
  - [x] Initialize Android gradle project structure in `C:\Users\M0rty\.gemini\antigravity\scratch\DjiOsmoGpsStreamer`
  - [x] Write Project-level `settings.gradle.kts` and `build.gradle.kts`
  - [x] Write App-level `app/build.gradle.kts` with dependencies (Jetpack Compose, Play Services Location)
  - [x] Write `AndroidManifest.xml` declaring necessary permissions and the Foreground Service of type `location`

- [x] **Phase 2: Protocol Layer (DJI R SDK Port)**
  - [x] Port the reflected CRC-16 algorithm from `custom_crc16.c` using initial value `0x3aa3`
  - [x] Port the reflected CRC-32 algorithm from `custom_crc32.c` using initial value `0x3aa3` (no final XOR)
  - [x] Write `DjiRSdkProtocol` class containing byte-packing methods:
    - [x] `createFrame(cmdSet, cmdId, cmdType, payload, seq)`: Assembles SOF, Ver/Length, CmdType, ENC, RES, SEQ, CRC-16, DATA payload, and CRC-32.
    - [x] `serializeConnectionRequest(deviceId, macAddress, verifyMode, verifyData)`: Packs payload bytes according to the `connection_request_command_frame` structure (33 bytes)
    - [x] `serializeGpsToDjiFrame(location)`: Converts coordinates to scaled integers ($10^7$), altitude in mm, computes speed to north/east in cm/s from bearing, horizontal/vertical accuracy in mm, and packages into a 48-byte payload

- [x] **Phase 3: BLE Engine & Handshake Logic**
  - [x] Write `BleEngine` class wrapping Android BLE operations:
    - [x] Scanning logic filtering for device names containing `"Osmo"`
    - [x] Connection callback (`BluetoothGattCallback`) for connection and GATT discovery
    - [x] MTU negotiation (requesting 500 bytes payload size)
    - [x] Notification registration on notify characteristic `0000FFF4-0000-1000-8000-00805F9B34FB` (writing 0x0001 to CCCD descriptor)
    - [x] Protocol connection handshake implementation (`CmdSet = 0x00, CmdID = 0x19`):
      - [x] Send connection request with sequence ID and configured verify mode (0 or 1)
      - [x] Listen for response and verify result code
      - [x] Wait for camera to actively send connection request command (`verify_mode = 2`, `verify_data = 0`)
      - [x] Respond with confirmation response frame (injecting camera index parameter)
    - [x] Implement a 3-strike reconnection handler if connection is dropped
    - [x] Characteristic write logic targeting write characteristic `0000FFF5-0000-1000-8000-00805F9B34FB`

- [x] **Phase 4: Foreground Service & Fused Location Provider**
  - [x] Write `GpsTelemetryService` class extending Android `Service`:
    - [x] Build and bind persistent system notification for foreground state
    - [x] Configure location request loop with `FusedLocationProviderClient` for strict 1000ms updates
    - [x] Implement Location callback:
      - [x] Serialize Location object into a DJI protocol packet
      - [x] Push the formatted frame instantly to the BLE engine write characteristic
    - [x] Acquire `PARTIAL_WAKE_LOCK` to keep CPU and location radios active when device is locked

- [x] **Phase 5: Jetpack Compose UI & Theme**
  - [x] Implement theme values (HSL colors, typography, glassmorphic card styles) in `Theme.kt`
  - [x] Create `MainScreen.kt` featuring:
    - [x] Runtime permission request interface for location and Bluetooth (scanning, connecting)
    - [x] Toggle for connection mode (Normal Re-connect vs. First-time Pairing)
    - [x] Discovered devices list with connection triggers
    - [x] Real-time telemetry dashboard (coordinates, speed, bearing, packet count, sequence ID, active satellites, connection state)
  - [x] Bind `MainActivity.kt` to load Compose content and coordinate service start/stop

- [x] **Phase 6: Verification & Validation**
  - [x] Write and run local JUnit tests validating the custom CRC-16 and CRC-32 calculations against known DJI test packets
  - [x] Manually verify connection handshake, BLE reconnection handling, and foreground 1Hz telemetry updates
