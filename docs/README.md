# Superior Controller guide

[Download the app](../README.md) · [Pairing](#pairing) · [Timing](#timing) · [Build from source](#building-from-source) · [USB, CLI and MCP](mcp/README.md)

[![Superior Controller in landscape mode with two thumbsticks, shoulder triggers, a D-pad and Xbox buttons. The center panel shows an active Bluetooth connection.](images/superior-controller.png)](images/superior-controller.png)

## Pairing

<p align="center">
  <a href="images/connection.svg"><img src="images/connection.svg" width="480" alt="Your phone sends gamepad inputs directly to your PC over Bluetooth."></a>
</p>

Use Android 9 or later and a host that accepts Bluetooth gamepads. Grant Bluetooth permissions when prompted. On Android 12 or later, look for **Nearby devices**.

| Profile | Phone support | How to connect |
|---|---|---|
| Xbox or PlayStation | Classic Bluetooth HID Device | Tap **Register HID**, then **Discoverable**. Find the phone by its Bluetooth name on the host and confirm pairing. |
| Xbox Bluetooth | BLE peripheral mode | Pair the phone and computer in Bluetooth settings. Select **Xbox Bluetooth** in the app, choose the computer under **Devices** and wait for input notifications. |

Windows may need to rediscover the phone after an update. XInput support depends on the host and game. See [Xbox Bluetooth troubleshooting](mcp/README.md#xbox-bluetooth).

## Features

- **11 Digital Buttons + 2 Analog Triggers** — A, B, X, Y, LB, RB, Back, Start, L3, R3, Home + L2/R2 triggers.
- **D-Pad with Diagonals** — Full 8-direction hat switch (N, NE, E, SE, S, SW, W, NW) using standard POV encoding.
- **Dual Analog Joysticks** — Left and right virtual thumbsticks with X/Y axes (0–255).
- **Controller Profiles** — Switch between Xbox and PlayStation button layouts.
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

**Settings → Developer options → Root diagnostics** is off by default. When enabled, it checks for visible root indicators while Settings is open. It never requests privileges or changes Bluetooth behavior. A negative result does not rule out root.

## Timing

For [USB diagnostics](mcp/README.md#settings-macros-and-diagnostics), enable **Command latency** in an authorized ADB session.

With **Command latency** on, `diagnostics` includes `bleTiming`. Each window shows `n` and nearest-rank p50/p95/p99 in microseconds for up to 256 successful notifications: submission to GATT notify (including worker and queue time), notify to Android callback, and callback intervals (including idle gaps). `peakPending` excludes the in-flight notification. `coalesced` counts replaced pending stick samples. These measurements stop at Android, not the PC.

`inputTrace` holds up to 128 live Xbox BLE reports accepted by GATT, oldest first. `seq` starts at 1 each time timing is enabled. `report` contains nine canonical bytes as 18 uppercase hex digits. `traceOrigin: android_ble_submit` means `tNs` uses `System.nanoTime()` at BLE submission after throttling, before the worker runs. Compare it with `clockNs` and `clockWallMs` sampled together when preparing the response. Turning timing off discards the in-memory history.

Xbox BLE submits continuous live stick and trigger motion at most once per 45 ms to limit host backlog. The newest full state replaces any deferred sample without extending its deadline. Button and D-pad changes, trigger starts and releases, stick starts beyond two counts from center, full stick centering and reversals of at least 120° with both vectors at least 16 counts long bypass the wait. A single axis crossing zero during a diagonal move does not count as centering. Recordings capture submitted reports, not superseded samples. Raw playback bypasses this limit. Classic profiles keep their 8 ms target. This pacing does not change the BLE connection interval or screen refresh rate.

## Architecture

The Kotlin namespace stays the same across builds. The [Android package ID](mcp/README.md#check-the-connection) identifies the installation.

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
│   ├── HidDescriptor.kt             # Classic HID report descriptor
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
│   ├── HidReportPlaybackEngine.kt   # Schedules recorded HID frames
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

### Data Flow

```
Touch / Hardware Input → Compose UI / HardwareGamepadManager
    → GamepadViewModel → GamepadState
    → GamepadReportBuilder → BluetoothHidManager → Host Device
                          ↘ InputRecorder / HidReportRecorder (if recording)
```

The Kotlin app uses Jetpack Compose, Material 3 and `StateFlow`. DataStore and local files retain settings, known devices and recordings. The app targets Android API 36.

## Building from Source

```bash
git clone https://github.com/JUANES545/Superior-Controller.git
cd Superior-Controller
./gradlew assembleRelease
```

Use JDK 21 and Android SDK Platform 36.1. On Windows use `.\gradlew.bat :app:assembleRelease`. Without a local `keystore.properties`, the output is `app/build/outputs/apk/release/app-release-unsigned.apk`. Sign it before installation. With release signing configured, Gradle produces `app-release.apk`. An in-place update requires the existing signing identity. Never commit signing material.
