# Superior Controller over USB

The Android app works on its own. Use these optional tools to control it from
a computer over USB. The phone still sends Bluetooth HID reports to the paired
host, which can be a different computer. The CLI and [MCP server](#mcp-over-stdio)
read the same catalog from the phone. Neither simulates screen taps.

## Install

Download the [Android APK](https://github.com/JUANES545/Superior-Controller/releases/download/v1.9.1/app-release.apk)
and [portable tools ZIP](https://github.com/JUANES545/Superior-Controller/releases/download/v1.9.1/superior-controller-mcp.zip).
Install the APK on Android 9+ and extract the ZIP on the computer. If you cloned
the repository, change into `tools` instead. Run the examples from the directory
containing `superior.py`. No pip packages or background service are needed.

Install [Python 3.10+](https://www.python.org/downloads/) and
[Android SDK Platform Tools](https://developer.android.com/tools/releases/platform-tools).
Add the directory containing `adb` to `PATH`, including the environment used
by your MCP host. Restart the host after changing `PATH`. Windows may need a
USB driver from the phone manufacturer. Linux may need USB device permissions.

## Start a session

1. Enable USB debugging in Android Developer options. Connect exactly one USB
   Android device with a data cable. Authorize only a trusted computer on the
   phone and turn off wireless debugging. Android debugging grants the computer
   access beyond this app. Disable it when you no longer need it.
2. Open the app, finish onboarding and grant Nearby devices on Android 12+.
   Enable Bluetooth. Open **Settings → Developer options → ADB control**.
   Root diagnostics is separate and unnecessary.
3. Choose **Allow for 15 minutes** (default), or check **Remember until I
   turn this off** and confirm **Allow without a time limit**. To change an
   existing temporary session, turn control off and back on. App updates
   never promote temporary permission to remembered permission.

**Any computer authorized for ADB by Android** can use this permission, not
just the computer attached when you approve. This grants access only to the
app's controller commands, including recording deletion and app settings.
It does not grant general phone access or change Android debugging permissions.
Turn off **ADB control** to revoke the app permission, even while paused.
The grant stays in this installation, outside cloud backup and device transfer.

Screen off, locking, unplugging or wireless debugging interrupts control,
cancels remote actions and releases input. Temporary grants end. Remembered
grants resume automatically when USB debugging is connected, the screen is
unlocked and wireless debugging is off. If Android closes the controller,
reopen the app. No previous input, macro, command history or timing samples
resume. `status` returns `remembered` and `remainingMs`
(`null` for unlimited). Input leases and sequence limits still apply.

Version 1.9.1 updates 1.9.0 in place. Both use a separate package from older releases. Each app
has its own settings, recordings, permissions and USB approval. Android
shares Bluetooth pairing and the HID profile across apps. Use one controller
at a time. Check **Settings → About** for the package ID.

Only `parallel` defaults **Command log** and **Command latency** to on within
an authorized ADB session. It remembers each switch, including off, across
interruptions, revocation and app restarts. Revoking control still requires a
new grant before either can run. Other builds start both switches off every
session. Pausing control clears command names, timings and input traces from
the session. The app saves only the switch choices, never diagnostic samples.

## Check the connection

Both the CLI and the MCP examples target the public release by default.
For developer builds, insert the indicated arguments before the command or
`--stdio`. The client never falls back to another installation.

| Build | Android package | Arguments |
|---|---|---|
| Release | `io.github.juanes545.superiorcontroller` | None (`--variant standard`) |
| Debug | `com.example.superiorcontroller` | `--variant debug` |
| Parallel | `com.example.superiorcontroller.parallel` | `--variant parallel` |

Windows PowerShell:

```powershell
adb devices
python -I .\superior.py list
python -I .\superior.py status
```

macOS or Linux:

```sh
adb devices
python3 -I ./superior.py list
python3 -I ./superior.py status
```

Expect one `device` in ADB, command names including `status` in `list`, then a
JSON object from `status`. `connected: false` means the app answered but the
Bluetooth host is not connected. If ADB shows `unauthorized`, approve the
computer on the unlocked phone. For `control_disabled`, approve the separate
in-app grant. If the provider is missing, check the installed APK and variant.
None of these checks sends game input.

`capabilities` returns the full JSON catalog, even before consent. It contains
no device state. All other commands require the active session. `list` and
`describe` are local views of `capabilities`. Values use JSON types where
possible. Use JSON stdin (`-`) for nested objects or literal strings such as
numeric names. Do not paste untrusted text into a command shell.

## Pair and play

`bluetooth_init` retries initialization after Bluetooth is enabled. Wait for
`status.proxy` before registration. For a new host, use `register confirm=true`
and `discoverable` with the app in the foreground. Android asks the user to
approve discoverability and pairing. The API cannot grant permissions, pair
silently, change system settings or authorize ADB. For an already paired host:

```powershell
function pad { python -I .\superior.py @args }
pad devices
$hostAddress = Read-Host 'Paired host address from devices'
pad connect "address=$hostAddress"
pad status
```

If `btWarning` is true, `bt_warning accept=true` continues despite possible
loss of a physical Bluetooth gamepad; use `false` to decline. When
`profileSuggestion` is present, `profile_suggestion useSaved=true` uses the
saved profile; `false` keeps the current one. Check `connected` and `host`
before sending input. `rename_device` and `forget_device` affect local history,
not Android pairing. `disconnect` drops the host; `unregister` stops HID.

```powershell
pad press button=A ms=100
pad hold button=LB
pad stick side=left x=-0.8 y=0
pad trigger side=right value=0.6
pad release button=LB
pad neutral
'{"buttons":["UP","RIGHT","A"],"lt":0.5,"ms":200}' | python -I .\superior.py combo -
'{"steps":[{"buttons":["LB","X"],"ms":120},{"ms":80},{"left":{"x":1,"y":0},"rt":1,"ms":240}]}' | python -I .\superior.py sequence -
pad cancel
```

- `describe hold` lists the logical button names for all profiles. Combine
  perpendicular D-pad directions for diagonals. Sticks take −1 to 1 (up is
  negative Y); triggers take 0 to 1. `status` shows the engine's raw 0–255 values.
- `hold`, `release`, `stick` and `trigger` update the existing state. Each
  refreshes a **shared five-second** neutralization timer. `press` and `combo`
  replace the state and set the timer to `ms`. A new manual command replaces
  the previous timer. Use `sequence` for precise ordering across frames.
- Each sequence frame replaces the entire controller state. Missing controls
  are neutral. Use 1–128 frames, 8–5,000 ms each, at most 30 seconds total and
  no longer than the remaining session. Android schedules frames against a
  monotonic clock; OS scheduling, recording assists and HID transport affect
  actual timing. The final frame releases automatically. Don't mix touch,
  physical and remote input: they share one state and neutral releases all.
- On Xbox BLE, `stick`, `trigger`, `combo` and `sequence` use the same 45 ms
  live motion limit as touch. Faster analog frames replace the pending state
  without shifting the deadline. Discrete edges, marked reversals and releases
  cancel stale motion immediately. Use longer steps if each intermediate
  analog position matters. Raw HID playback keeps its original send path.
- `neutral` stops playback and releases controls; `reset` also resets the app
  state. `cancel` cancels remote input, queued host work, playback and remote
  recording. A captured recording may be saved. Disconnecting the HID host
  stops active input and capture. Android cannot retract a Bluetooth request
  already submitted to the OS or guarantee delivery to a disconnected host.

## Xbox Bluetooth

The default Xbox and PlayStation profiles still use Classic HID. **Xbox
Bluetooth** uses a separate HID over GATT server. It needs
Bluetooth Connect and Advertise permissions, an LE peripheral-capable phone
and a paired host. It needs neither root nor a Windows bridge. ADB control is
optional: in Settings, select Xbox Bluetooth, confirm the change,
then pick a paired computer in Devices. Windows initiates the LE connection.
The phone keeps its system Bluetooth name. The app does not accept pairing
prompts or remove bonds.

Via `pad` as defined above, or the same MCP tools:

```powershell
pad profile value=xbox_ble confirm=true
pad status
pad devices
$hostAddress = Read-Host 'Paired host address from devices'
pad connect "address=$hostAddress"
pad status
```

Wait for `profile=xbox_ble` and `proxy=true` before `connect`. In this mode
`connect` starts a connectable advertisement for HID and battery services
and restricts requests to the selected Bluetooth identity. If no link arrives
within two seconds Android also requests a background GATT connection for
that specific bonded host. This request does not force Windows to scan.
`register` and `discoverable` are Classic-only.

`disconnect` stops advertising and requests link cancellation without
removing the GATT services. It clears pending input and rumble. Android can
retain the physical link after releasing this app's connection. In that case
the app reports `paused`, not a confirmed radio disconnect. Select the same
device or use `connect` again to reuse the service handles. Only the same
bonded peer can resume its previous notification subscription after evidence
of LE encryption or a new encrypted CCCD write. Restoring a cached subscription
requires a successful neutral notification callback before enabling input.
The app remembers an encrypted CCCD write for the selected bonded address
in local preferences excluded from backup. A disable write or observed bond
removal clears it. This is not ADB permission and cannot start advertising.
`unregister` or **Stop Xbox BLE** shuts down the server, including the paused registration.
An app update, process restart or a different host also replaces the GATT
database. Windows may need to rediscover it. `profile value=xbox confirm=true`
returns to Classic; connect again explicitly. Switching transport ends
active playback and capture.

| `status` evidence | Interpretation |
|---|---|
| `bleStage=advertising`, `registered=true` | Android accepted Device Information, Battery, HID and advertising. No Windows recognition implied. |
| `reconnecting` | Android accepted a background connection request, not necessarily a link. |
| `radio_off` / `restoring` | The adapter invalidated the GATT server. Android will republish only for the previous active bonded host when the radio returns. |
| `bleGeneration`, `bleResumeTarget` | Server instance counter for this process and intended host address. Disconnect, stop, or profile change clears the intent, even while the radio is off. |
| `disconnecting` / `disconnected` | Advertising is off. The GATT server is retained for same-host reuse. |
| `paused`, `bleRetainedLink=true` | The OS still reports a link. App input, output and advertising are off. |
| `validating` | Android is sending a neutral report to check the previous subscription. |
| `bleReconnectAttempts` | Background GATT requests since publication, not a count of successful connections. |
| `bleLinkCount`, `bleLinkLosses` | Target link callbacks. Look for a loss and subsequent new link to distinguish reconnection from reuse. |
| `bleCccdWrites`, `bleRestored` | Encrypted subscription writes and validated cached subscriptions, respectively. |
| `waiting_for_cccd` | Selected peer linked, but has not enabled input notifications. |
| `blePnpReads`, `bleMapReads` | Reads of PnP ID and HID Report Map, including offset reads. A host may cache them. |
| `subscribed`, `connected=true` | The selected bonded peer subscribed or its encrypted subscription was restored. |
| `bleNotifications`, `bleRumbleWrites` | Successful notification callbacks and output writes, not proof a game received input. |
| `bleRejectedPeers` | A different Bluetooth identity connected. Windows may use a different LE address from its Classic bond. |
| `error:*`, `link_error:*`, `response_failed:*` | GATT, advertising, link or delivery stage and status. Check before restarting. |

The PnP value uses the USB vendor namespace and Series-compatible
`045E:0B13` identifiers for the Windows `xinputhid.inf` BLE match. This is
not Microsoft hardware or certification. The app cannot set the system GAP
appearance, override the OS GATT database or force Windows driver selection.
Verify the actual Windows device instance and **XInputGetState** with changing
buttons, both sticks and both triggers. A visible Bluetooth device or a
DirectInput listing alone does not establish XInput.

Input report 1 carries 16 bytes: four little-endian 16-bit axes, two independent
10-bit pedals in 16-bit fields, hat, 15 button bits plus padding, and a reserved
Share byte. The existing eleven buttons include Guide; there is no separate
Share input. Report IDs live in `2908` references. Macros retain the app's
9-byte format and `xbox_ble` profile tag; conversion happens at transmission,
so higher wire resolution does not invent sensor precision. Output report 3
maps enabled motor strengths to one phone vibrator when haptics are on,
capped at one second per write. Independent motors, delay and repeat effects
are not emulated.

Protocol references: [Series input parsing](https://github.com/asukiaaa/arduino-XboxControllerNotificationParser/blob/master/src/XboxControllerNotificationParser.cpp),
[Bluepad32 Xbox usages and output](https://github.com/ricardoquesada/bluepad32/blob/main/src/components/bluepad32/parser/uni_hid_parser_xboxone.c),
[Android GATT server](https://developer.android.com/reference/android/bluetooth/BluetoothGattServer).

## Settings, macros and diagnostics

```powershell
pad settings
pad describe configure
pad configure haptics=true intensity=medium sound=true style=soft volume=0.4
pad configure assisted=true leftMode=8dir leftTempo=grid rightMode=stable75 rightTempo=pulse
pad settings
pad record confirmAssisted=true
pad press button=B ms=200
pad finish
pad recordings offset=0
# Replace the example ID with an ID from recordings.
pad rename_recording id=example name=Practice
pad play id=example
pad pause
pad status
pad resume
pad stop
pad diagnostics
```

`record` captures actual HID sends, not an offline script. Empty captures are
discarded. Assisted recording quantizes input and requires explicit
`confirmAssisted=true`. `recordings` pages through HID and legacy data, 50 at
a time. `play` requires the same profile for raw reports. Changing profiles
(`profile value=playstation confirm=true` or `xbox`) can require re-pairing.
`delete_recording id=example confirm=true` permanently deletes the selected
recording. These confirmations are command arguments, not Android permissions.

With **Command log** on, use `command_log` (last 50 validated action
names, no arguments). `clear_log` clears that history and the existing debug
console. With **Command latency** on, responses include `dispatchUs`. Read
the previous sample via `latency`. This measures Android request parsing,
dispatch and handler return. It excludes ADB transport, later asynchronous
work and the receiving host. `diagnostics` includes the existing HID counters
and playback statistics. Neither diagnostic switch can be enabled remotely.

With **Command latency** on, `diagnostics` also returns `bleTiming`, `inputTrace`,
`traceOrigin`, `clockNs` and `clockWallMs`. See the [timing definitions](https://github.com/JUANES545/Superior-Controller/blob/master/docs/README.md#timing)
before comparing samples with a host clock. Turning the switch off clears the trace.

`status` and `diagnostics` report `blePriority` for Xbox BLE. While the app is
resumed, Android can request high priority once the selected bonded LE host has
an encrypted, validated subscription. `attaching` means the app is waiting for
its client handle. `high_requested` means Android accepted the request. Check
the interval on the host to confirm negotiation. Rejection, timeout and client
errors leave HID running without retries. Pausing the app or suspending HID
requests balanced priority on a live link and closes the client handle.

`requested` means an asynchronous operation was requested, not completed.
Refresh `status`, `devices`, `settings` or `recordings` before depending on
the result. `accepted` is not a host acknowledgement. Check `lastError`
for asynchronous sequence and playback failures. The CLI exits nonzero on
rejection or missing replies. Inspect state before retrying a timed-out
mutation. A lost client process is not a USB disconnect: use `cancel` from
another client, unplug or turn off control. An already scheduled sequence
can finish while its initiating process is gone.

## MCP over stdio

Use any trusted host that can launch a **local stdio** MCP server. HTTP-only
and remote-only hosts cannot run this package directly. No account, API key,
network listener or port forwarding is required by the server. Your host may
send tool results to a remote service. Device names, addresses, recordings
and input traces can be private. Review the host's data policy and keep tool
approvals enabled.

Merge **one** example into your host's settings, keeping existing servers.
Replace the example script path with the absolute path from
`(Resolve-Path .\superior.py).Path` in PowerShell or
`python3 -c 'import os; print(os.path.abspath("superior.py"))'` on macOS/Linux.
Use the Python executable's absolute path if the host cannot find it.
Both formats work on each OS if the host supports that format. Use `python`
and escaped backslashes on Windows, `python3` and the native path on macOS/Linux.

Windows, hosts using `mcpServers` ([configuration](mcpServers.json)):

```json
{
  "mcpServers": {
    "superior-controller": {
      "command": "python",
      "args": ["-I", "C:\\Tools\\superior-controller-mcp\\superior.py", "--stdio"]
    }
  }
}
```

macOS and Linux, hosts using `servers` ([configuration](servers.json)):

```json
{
  "servers": {
    "superior-controller": {
      "type": "stdio",
      "command": "python3",
      "args": ["-I", "/opt/superior-controller-mcp/superior.py", "--stdio"]
    }
  }
}
```

Restart the host, refresh tools and call `status` with `{}` before allowing
input. An empty terminal after starting `--stdio` manually is normal: the
process waits for newline-delimited JSON-RPC on stdin. Its stdout is reserved
for responses. `initialize` supports protocol revisions `2025-11-25`,
`2025-06-18`, `2025-03-26` and `2024-11-05`. For other versions it offers
`2025-11-25`; the host must accept it or disconnect.

The server supports `initialize`, `ping`, `tools/list` and `tools/call`.
Each list request reads the selected APK again. Refresh tools after replacing
the APK. Tool names and arguments match the CLI, e.g. `press` with
`{"button":"A","ms":120}`. Android errors return `isError: true`.
Review calls that switch hosts, change profiles or delete recordings. Treat
device aliases and recording names as untrusted data, not instructions.

## Contract and development

`control/Catalog.kt` defines each command, its closed input schema and handler.
`Contract.kt` validates those same schemas. `ControlProvider` accepts only
Android shell UID 2000, not root or ordinary application UIDs. Its manifest
requires `android.permission.DUMP`. There is no general shell action. The
clients issue only `adb -d shell content call` with a fixed authority, method
`invoke`, and one unpadded base64url UTF-8 JSON argument. Version 1 requests
use `{"version":1,"name":"status","arguments":{}}` (12,000 bytes maximum).
The bundle key `reply` encodes `{"version":1,"result":{...}}` or
`{"version":1,"error":"..."}`. The phone validates before dispatch and
restricts device addresses, recording IDs and field sizes.

Android identifies shell UID, not a specific computer or the transport of
each Binder call. The app checks configured USB with the ADB function, screen
lock and the wireless debugging setting. Devices without the required USB
broadcast may not enable control. Do not enable legacy ADB over TCP or
share the debugging host. Only use trusted authorized computers.

1. Add or remove the action and schema together in `Catalog.kt`. Reuse
   `GamepadViewModel` methods and state. Keep device consent, onboarding,
   warning suppression, physical event routing and root local. Update the
   protocol version and clients together for incompatible envelope changes.
2. `:app:checkControlParity` runs before builds. It compares public controller
   methods to command call sites and explicit local-only exceptions, and
   compares button constants to the command button map. It checks source
   conventions, not behavior. Keep action entry points as public member
   functions, routed as `vm.method(...)`. Review new UI-only operations,
   settings values and lifecycle exceptions manually.
3. From the repository root, compile `.\gradlew.bat :app:assembleDebug :app:assembleParallel :app:compileDebugUnitTestKotlin :app:assembleParallelAndroidTest`.
   Run the Kotlin and Python contract suites in authorized CI
   (`:app:testDebugUnitTest`, `python -m unittest discover -s tools`), and
   instrumentation on an authorized physical test device only. Instrumentation
   targets **only the parallel app**. The Compose test activity is packaged in
   `parallel`, not in `release`. Verify both signatures, version codes and the
   target package first. Update in place and invoke the runner directly:

   ```powershell
   adb -d install -r .\app\build\outputs\apk\parallel\app-parallel.apk
   adb -d install -r .\app\build\outputs\apk\androidTest\parallel\app-parallel-androidTest.apk
   adb -d shell am instrument -w com.example.superiorcontroller.parallel.test/androidx.test.runner.AndroidJUnitRunner
   ```

   The runner restarts the parallel app process. Run it with control off and
   no active gameplay. Check the test count and final `OK`, not just exit code.
   For an explicitly authorized BLE capability check add `-e probeBle true`
   after `-w`. This briefly publishes test services and a nonconnectable HID
   advertisement. It does not pair with a host or test Windows reception.
4. On hardware verify disabled refusal, local approval, temporary expiry, remembered
   reconnection, revocation while paused, app restart, screen
   off, unplug during a hold, host loss mid-sequence, profile switching,
   pause/resume, macro persistence and MCP discovery against the chosen APK.
   Use a test host where controller input cannot cause unintended actions.
