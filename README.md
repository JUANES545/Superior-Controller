# Superior Controller

Use your Android phone as a Bluetooth gamepad. For touch controls, install **only the APK**. The phone sends HID reports directly to a compatible host. You do not need a desktop bridge, USB debugging or root to play.

## Downloads · 1.9.0

| Download | When to use it |
|---|---|
| [Android app](https://github.com/JUANES545/Superior-Controller/releases/download/v1.9.0/app-release.apk) | Install on Android 9 or later. |
| [Optional CLI and MCP server](https://github.com/JUANES545/Superior-Controller/releases/download/v1.9.0/superior-controller-mcp.zip) | Let a trusted computer send commands to the app over USB. Includes Python source, setup instructions and configuration examples. |

Version 1.9.0 installs independently alongside earlier versions as `io.github.juanes545.superiorcontroller`. It has its own settings, recordings and permissions. Your earlier installation keeps its data. The USB tools target the new app by default.

## Optional computer control

The [USB tools](tools/README.md) work on Windows, macOS and Linux with Python 3.10+ and [Android SDK Platform Tools](https://developer.android.com/tools/releases/platform-tools). Use the CLI directly or connect a compatible Model Context Protocol (MCP) host that launches local stdio servers. No specific editor, model, account or Python package is required.

1. Extract the ZIP. Put `adb` on `PATH`, connect one phone by USB and authorize debugging on the phone. Keep wireless debugging off.
2. In Superior Controller, open **Settings → Developer options → ADB control** and grant access. Choose 15 minutes unless you want the app to remember the grant. Only trust computers you control: ADB itself grants broader access than the controller tools.
3. From the extracted folder, run `python -I superior.py list` and `python -I superior.py status` (`python3` on macOS/Linux). These commands send no game input. The first reads the catalog, the second checks the session.
4. For MCP, follow the [stdio setup examples](tools/README.md#mcp-over-stdio) for `mcpServers` or `servers`. Keep approval prompts enabled. A connected client can send input, change settings and delete recordings. Turn off **ADB control** on the phone to revoke access.

## Features

- **Bluetooth HID Gamepad** — Registers as a standard HID device, recognized natively by Windows, Linux, macOS, and other Bluetooth hosts.
- **11 Digital Buttons + 2 Analog Triggers** — A, B, X, Y, LB, RB, Back, Start, L3, R3, Home + L2/R2 triggers.
- **D-Pad with Diagonals** — Full 8-direction hat switch (N, NE, E, SE, S, SW, W, NW) using standard POV encoding.
- **Dual Analog Joysticks** — Left and right virtual thumbsticks with X/Y axes (0–255).
- **Controller Profiles** — Switch between Xbox and PlayStation button layouts.
- **[Xbox Bluetooth](tools/README.md#xbox-bluetooth)** — Optional BLE HID profile for a paired computer. XInput support depends on the Windows host.
- **Hardware Gamepad Pass-through** — Connect a physical USB/BT controller and relay inputs over Bluetooth HID.
- **Input Recording & Playback** — Capture HID reports and replay saved sessions. Timing depends on Android scheduling and Bluetooth delivery.
- **Assist Tempo** — Configurable temporal quantization for left/right inputs.
- **Device Management** — Save, rename, and quick-connect to known Bluetooth hosts.
- **Foreground Service** — Persistent Bluetooth connection that survives Activity lifecycle.
- **Debug Console** — Real-time log viewer with overlay mode, hex/binary HID report visualization.
- **Haptic & Sound Feedback** — Configurable vibration and click sounds on button press.
- **Onboarding** — First-time setup guide for new users.
- **Spanish Localization** — Full `es` translation.
- **No Root Required** — Uses the official Android `BluetoothHidDevice` API (API 28+).
- **[USB controller commands](tools/README.md)** — Use `superior` or `superior-controller-mcp` over stdio. Control is off by default. On the phone, allow 15 minutes or explicitly remember access until revoked.

**Settings → Developer options → Root diagnostics** is off by default. When enabled, it checks for visible root indicators while Settings is open. It never requests privileges or changes Bluetooth behavior. A negative result does not rule out root.

The `parallel` build defaults **Command log** and **Command latency** to on only during authorized [ADB sessions](tools/README.md). It remembers each switch, including off. Other builds start both off. Pausing control clears the in-memory log, timings and input trace.

With **Command latency** on, `diagnostics` includes `bleTiming`. Each window shows `n` and nearest-rank p50/p95/p99 in microseconds for up to 256 successful notifications: submission to GATT notify (including worker and queue time), notify to Android callback, and callback intervals (including idle gaps). `peakPending` excludes the in-flight notification. `coalesced` counts replaced pending stick samples. These measurements stop at Android, not the PC.

`inputTrace` holds up to 128 live Xbox BLE reports accepted by GATT, oldest first. `seq` starts at 1 each time timing is enabled. `report` contains nine canonical bytes as 18 uppercase hex digits. `traceOrigin: android_ble_submit` means `tNs` uses `System.nanoTime()` at BLE submission after throttling, before the worker runs. Compare it with `clockNs` and `clockWallMs` sampled together when preparing the response. Turning timing off discards the in-memory history.

Xbox BLE submits continuous live stick and trigger motion at most once per 45 ms to limit host backlog. The newest full state replaces any deferred sample without extending its deadline. Button and D-pad changes, trigger starts and releases, stick starts beyond two counts from center, full stick centering and reversals of at least 120° with both vectors at least 16 counts long bypass the wait. A single axis crossing zero during a diagonal move does not count as centering. Recordings capture submitted reports, not superseded samples. Raw playback bypasses this limit. Classic profiles keep their 8 ms target. This pacing does not change the BLE connection interval or screen refresh rate.

## Requirements

| Requirement | Details |
|---|---|
| **Android** | 9.0 (Pie) or higher — API level 28+ |
| **Bluetooth** | Classic HID Device support for Xbox and PlayStation, or BLE peripheral support for Xbox Bluetooth |
| **Host** | Any device that accepts Bluetooth gamepads (PC, laptop, TV, etc.) |

## How to Use

1. **Install** the APK on your Android device.
2. **Grant** Bluetooth permissions when prompted.
3. **Choose a profile.** For Classic Xbox or PlayStation, tap **Register HID**, then **Discoverable**. Pair from the host using the phone's Bluetooth name.
4. For **Xbox Bluetooth**, select the profile in Settings and choose a paired computer in Devices. Wait for its subscription. Windows may need to rediscover the phone after an update. [Compatibility and troubleshooting](tools/README.md#xbox-bluetooth).
5. **Play** once connected. The host and game must support the selected controller profile.

## Architecture

The Kotlin namespace stays the same across builds. The [Android package ID](tools/README.md#check-the-connection) identifies the installation.

```
com.example.superiorcontroller
├── MainActivity.kt                  # Entry point, permissions, hardware event dispatch
├── bluetooth/
│   ├── BluetoothHidManager.kt       # Bluetooth HID Device profile lifecycle
│   ├── XboxBleServer.kt            # Xbox BLE services, input and rumble
│   ├── LiveReports.kt              # Analog pacing and pending reports
│   ├── KnownDevice.kt              # Saved device model
│   └── KnownDevicesRepository.kt   # Persistent known-devices storage
├── control/                        # USB consent, command catalog and Android provider
├── hid/
│   ├── HidDescriptor.kt             # USB HID Report Descriptor
│   ├── GamepadConstants.kt          # Button bitmasks, hat switch, axis/trigger defaults
│   ├── GamepadState.kt              # Immutable gamepad state snapshot
│   └── GamepadReportBuilder.kt      # Builds HID reports from state
├── input/
│   ├── HardwareGamepadManager.kt    # Physical controller event processing
│   ├── InputQuantizer.kt            # Deduplicates redundant axis/trigger events
│   └── TemporalQuantizer.kt         # Assist tempo quantization
├── recording/
│   ├── InputRecorder.kt             # Event-based session recorder
│   ├── HidReportRecorder.kt         # Digital frame-based recorder
│   ├── PlaybackEngine.kt            # Event playback with timing
│   ├── HidReportPlaybackEngine.kt   # Frame playback with nanosecond precision
│   ├── RecordedEvent.kt             # Event/snapshot/meta data models
│   ├── HidReportFrame.kt            # Frame data model
│   └── RecordingRepository.kt       # Persistent recording storage
├── settings/
│   └── SettingsRepository.kt        # DataStore-backed preferences
├── viewmodel/
│   └── GamepadViewModel.kt          # MVVM ViewModel, bridges UI ↔ BT ↔ Recording
└── ui/
    ├── GamepadScreen.kt             # Main gamepad layout (Compose)
    ├── OnboardingScreen.kt          # First-time user guide
    └── components/
        ├── ActionButtons.kt         # A, B, X, Y face buttons
        ├── DPad.kt                  # 8-direction D-Pad
        ├── ShoulderButtons.kt       # LB / RB shoulder buttons
        ├── VirtualJoystick.kt       # Analog thumbstick with touch tracking
        ├── StatusPanel.kt           # Connection status indicators
        ├── DebugLog.kt              # Real-time HID report log (inline + overlay)
        ├── DeviceSelectorSheet.kt   # Known device manager
        ├── RecordButton.kt          # Record toggle with timer
        ├── RecordingsSheet.kt       # Recording list management
        ├── PlaybackBar.kt           # Playback controls
        ├── SettingsSheet.kt         # App settings + profiles + about
        ├── ButtonHaptics.kt         # Vibration feedback
        └── ButtonSoundPlayer.kt     # Audio feedback
```

### Design Decisions

| Layer | Technology | Purpose |
|---|---|---|
| **UI** | Jetpack Compose + Material 3 | Declarative, reactive gamepad interface |
| **State** | Kotlin `StateFlow` + MVVM | Unidirectional data flow from inputs to Bluetooth |
| **Bluetooth** | `BluetoothHidDevice` API | Native HID profile — no drivers needed on the host |
| **HID Protocol** | Custom report descriptor | Maximizes compatibility with Windows, Linux, macOS HID drivers |
| **Persistence** | DataStore + JSON files | Settings, known devices, and recordings survive app restarts |
| **Recording** | Dual-mode (event + frame) | Event-based for editing, frame-based for exact reproduction |

### Data Flow

```
Touch / Hardware Input → Compose UI / HardwareGamepadManager
    → GamepadViewModel → GamepadState
    → GamepadReportBuilder → BluetoothHidManager → Host Device
                          ↘ InputRecorder / HidReportRecorder (if recording)
```

## Tech Stack

- **Language:** Kotlin
- **UI Framework:** Jetpack Compose with Material 3
- **Architecture:** MVVM with StateFlow
- **Bluetooth:** Android BluetoothHidDevice API (API 28+)
- **Build:** Gradle with Version Catalogs
- **Min SDK:** 28 (Android 9.0 Pie)
- **Target SDK:** 36

## Building from Source

```bash
git clone https://github.com/JUANES545/Superior-Controller.git
cd Superior-Controller
./gradlew assembleRelease
```

Use JDK 21 and Android SDK Platform 36.1. On Windows use `.\gradlew.bat :app:assembleRelease`. Without a local `keystore.properties`, the output is `app/build/outputs/apk/release/app-release-unsigned.apk`. Sign it before installation. With release signing configured, Gradle produces `app-release.apk`. An in-place update requires the existing signing identity. Never commit signing material.

## Changelog

See [CHANGELOG.md](CHANGELOG.md) for a detailed version history.

## License

This project is provided as-is for personal and educational use.
