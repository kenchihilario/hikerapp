# Trailwatch Hiker Phone App — Project Status

## Update 2026-12-06

### Home screen polish

- The status card now uses compact rows with colored dots and a collapsed Details section. It includes a Location settings shortcut, GPS and connection summaries, and a Sky row while tracking.
- The dock footer and connected-link warning are shorter. An invalid Node ID shows helper text; tapping the visually disabled Track button scrolls to and focuses the Node ID field.
- `assembleDebug` and `testDebugUnitTest` passed. `clean installDebug` passed and installed on `M2101K6G` (Android 11).
- The app was installed but not launched for a visual check. Git showed a clean working tree at `35d0248` (`light mode and made it better`); that commit includes the UI and theme files.

- **Committed fixes:** Commit `3238fde` syncs service TEST/LIVE mode on bind, limits UI node IDs to 1–16 characters, updates the node hint and LIVE handoff wording, and adds six emergency-observation-age tests using a `currentTimeMillis()` test seam.
- **Build and tests:** `assembleDebug` and `testDebugUnitTest` passed today. Gradle reported deprecated API/features and a Gradle 10 compatibility warning.
- **Protocol:** The supplied phone-to-ESP32 line is `GPS,node,lat,lon,accuracy_m,satellites,battery_pct,quality,flags` (eight commas, printable ASCII, under 120 characters). A successful write is not delivery; only a base `D` reply confirms. Firmware source is not in this repository, so firmware conformance is **NOT VERIFIED**. The app line builder currently has a stricter 100-character limit including the newline.
- **Node ID:** The app preserves the entered case after trimming; it must match the dashboard `hiker node_id` exactly and case-sensitively. DEMO H1/H2 and reported LIVE N1/N2 are **NOT VERIFIED** in this repository; N1/N2 were operator-observed. The app defaults to TEST. The claim that LIVE dashboard sessions reject TEST packets with HTTP 422 is **NOT VERIFIED** here. Match app mode to session type.
- **Reply slots:** Each board `TX,<sequence>` announcement opens a 4-second app reply window for the SF10 profile; board debug lines beginning with `#` are ignored. Older firmware without TX opens no slots and retains prior behavior.
- **Hardware test:** App + hiker + base + bridge on COM6: **NOT RUN**. Real board TX lines, missed-reply behavior over Bluetooth/USB, SF10 radio timing, and end-to-end hardware behavior are **NOT VERIFIED**.

### Known limitations

- Any `SOS_ACK` clears pending SOS without sequence matching. This is confirmed by app code. The hiker firmware counter visibility and whether fixing this requires firmware changes are **NOT VERIFIED** here.
- Dashboard handling of repeated sequence numbers after hiker reboot is **NOT VERIFIED** in this repository.
- GPS writes run synchronously on the main thread from a callback requested every 1 second. Actual fix/write rate depends on Android; UI blocking is a limitation.
- Checkpoint relay support in firmware is **NOT VERIFIED** here.

### Next steps

- [ ] Test app + hiker + base + bridge on COM6 in TEST with node H1 on a DEMO session.
- [ ] Test LIVE with node N1 only after confirming the exact dashboard `node_id`.
- [ ] Push only after the hardware test passes.

**Reviewed:** 2026-12-03  
**Project:** `D:\Projects for PC\Thesis\HikerPhoneApp`  
**Branch:** `mydays/ui-redesign` (working tree has uncommitted changes; historical snapshot, superseded, see Update 2026-12-06)  
**Scope:** Current source and debug-build status. The app was not run for this update; no physical-phone, GPS field, Bluetooth, USB, ESP32 firmware, LoRa or dashboard test is claimed.

## Current implementation update — 2026-12-03

This section is the authoritative status for the current working tree. The November sections below are retained as historical notes and predate the latest transport and GPS changes. (superseded, see Update 2026-12-06).

- **GPS capture and position display:** The foreground service requests primary `GPS_PROVIDER` updates every 1,000 ms with a 0 m minimum distance. Raw GPS coordinates remain stored; GPS fixes also pass through `GpsSmoother` for separate filtered fields shown on screen. `GpsSample` includes accuracy, speed, bearing, altitude, provider, quality, stale/mock markers, satellites, battery, and filtered-position fields.
- **Fused fallback:** When Google Play services is available, the service also requests balanced-power fused updates every 5 seconds. Fused fixes are saved as estimated records with provider `fused`; they do not replace raw GPS coordinates or enter `GpsSmoother`. If no GPS fix has arrived for 20 seconds and a recent fused fix exists, the home screen shows an amber estimated position. It labels the source as fused; Android does not tell this app which underlying signals contributed to a particular result.
- **Stationary GPS jitter and inactivity settings:** `InactivityMonitor` ignores stale (>10 s), mock, and over-50 m accuracy GPS fixes for movement detection. Movement must exceed the configured threshold plus the compared fixes’ combined accuracy uncertainty. The distance threshold remains operator-set; blank disables the check. Operators can now set minutes before the prompt and seconds to respond, saved as `inactivity_stillness_minutes` and `inactivity_response_seconds` (defaults 30 and 15). Timing settings take effect when tracking starts. Filtering reduces false movement resets; it does not guarantee stationary raw GPS coordinates.
- **ESP32 connection:** `BluetoothEsp32Transport` uses Classic Bluetooth SPP and `UsbEsp32Transport` uses USB host serial (115200 8N1 by default). `TransportManager` persists the selected type and last Bluetooth address. The UI exposes paired Bluetooth devices, detected supported USB serial devices, and connection state.
- **Connection verification:** A physical link is reported CONNECTED only after `PING\n` / `PONG\n` succeeds within two seconds. A four-second heartbeat marks the link disconnected after two missed replies and retries with exponential backoff up to 30 seconds. User disconnect stops retries.
- **Firmware boundary (superseded, see Update 2026-12-06):** The supplied sketch only implements PING/PONG; its other command handler is still TODO. The real transports therefore do not send GPS or SOS payloads (`supportsPayloadTransfer()` is false) (superseded, see Update 2026-12-06). “CONNECTED” means the serial/Bluetooth link passed the handshake; it does not mean an SOS or GPS record reached an ESP32 or Base Camp (superseded, see Update 2026-12-06).
- **USB setup:** The manifest declares USB host as optional and handles device attach; `device_filter.xml` lists CP210x, CH340, FTDI and CDC devices. Bluetooth Classic permissions are present, with Android 12+ runtime requests. The app still has no Internet permission. The serial library and JitPack repository are configured in the Gradle files.
- **Manufacturer battery settings:** `MainActivity` routes Xiaomi/Redmi/POCO devices (including POCO by brand) to Trailwatch's app-specific settings with a hint to select Battery saver → No restrictions. TECNO devices route to app-specific settings with a HiOS-specific background-activity hint. Other manufacturers retain Android's battery-optimization settings route. This is navigation assistance only; the app cannot inspect these vendor-specific choices through a standard Android API.
- **Build:** `assembleDebug` completed successfully after the latest battery-settings routing change. Deprecated Android API and Gradle feature warnings remain. The app was not run on the POCO X8 Pro 5G or TECNO Pova 6 Pro 5G; vendor settings navigation and background GPS behavior remain unverified on both phones.
- **Tests:** JUnit test sources are present from earlier work, but no unit-test result is claimed for this update (superseded, see Update 2026-12-06).

### Current feature status

| Area | Current status | Limit |
|---|---|---|
| GPS capture, smoothing, fused fallback and JSONL storage | Implemented; debug build passes | Position quality and fallback need stationary/walking phone tests; fused input signals are not individually exposed |
| Inactivity movement detection and configurable timing | Implemented; defaults remain 30 minutes / 15 seconds | Requires on-device stationary and walking validation; settings apply on tracking start |
| Battery-settings guidance for Xiaomi/POCO and TECNO | Implemented in `MainActivity` | Opens app details; user must select vendor battery options manually. Not device-tested. |
| Bluetooth Classic SPP / USB serial connection | Implemented through PING/PONG handshake | No physical ESP32 verification |
| GPS/SOS transport payloads | Not implemented (superseded, see Update 2026-12-06) | Supplied firmware defines no payload commands (superseded, see Update 2026-12-06) |
| TEST/LIVE and local safety state | Existing functionality retained | LIVE remains local-only; connection does not prove delivery (superseded, see Update 2026-12-06) |
| Dashboard / Base Camp delivery | Not implemented (superseded, see Update 2026-12-06) | No app upload or confirmed end-to-end path (superseded, see Update 2026-12-06) |

## Historical UI redesign handoff — 2026-11-05 (superseded)

- Current branch: `codex/ui-redesign` (no commit made).
- The dark forest home screen redesign is in `app/src/main/java/ph/trailwatch/hikerphone/MainActivity.java` with reusable color, dimension, style and drawable resources. Detailed change and verification notes are in `docs/UI_REDESIGN_REPORT.md`.
- Final `assembleDebug` passed after the last code and resource edits. The final APK was installed on `emulator-5554`; the dark confirmation dialog and TEST-to-LIVE selection were visually checked, and the emulator was returned to TEST.
- The page uses a scroll view and pinned dock. Emulator inspection showed the utility row partly behind the dock at the tested viewport; smaller screen and larger-font fit remain to be checked and tuned.
- This is presentation work; no permission, Gradle dependency, preference key or `Esp32Transport` change was made. Pre-existing uncommitted edits already existed in GPS/log model files; see the redesign report for that scope caveat.
- The detailed status sections below were written before the UI rewrite. Their `MainActivity.java` line references are historical and should be rechecked against the current file; use `docs/UI_REDESIGN_REPORT.md` for current UI evidence.

## Historical handoff snapshot — 2026-11-05 (superseded)

- `assembleDebug` completed successfully after the home screen redesign. The current APK is at `app/build/outputs/apk/debug/app-debug.apk`.
- TEST is the default. LIVE is a persistent app preference represented by turning off the existing `test_mode` flag. Selecting LIVE asks for confirmation, hides the simulator and shows a local-only warning (`app/src/main/java/ph/trailwatch/hikerphone/MainActivity.java:156-178,625-637,950-976`).
- LIVE is **not** a hardware connection or a separate database/network profile. The app has no ESP32 adapter implementation or dashboard upload. Phone GPS observations and SOS events remain local (`README.md:21-25`; `AndroidManifest.xml:1-28`). (Superseded, see Update 2026-12-06.)
- The app’s logical adapter interface deliberately leaves BLE services/characteristics, USB serial framing and message serialization undefined (`Esp32Transport.java:3-20`). No packet sizes, bytes, UUIDs or framing were added.
- The project has no checked-in automated UI test directory or UI test files. Emulator inspection confirmed the home screen and TEST/LIVE confirmation rendered, but the most recent dialog-theme change was only compile-checked. See `docs/UI_REDESIGN_REPORT.md` for exact limits and remaining visual checks.

## Status labels

- **IMPLEMENTED AND TESTED** — present and exercised by a passing build or automated test in this session.
- **IMPLEMENTED BUT UNTESTED** — code exists, but a test was not found or was not run for that behavior.
- **PARTIAL** — some behavior exists but has a known limitation or missing element.
- **NOT IMPLEMENTED** — not found in the project.
- **BLOCKED (waiting on hardware/firmware/site data)** — needs hardware, firmware specification, or field decisions/data.

## Historical status snapshot — 2026-11-05 (superseded by the current update above)

The following sections preserve the earlier project review. Their implementation claims and line references describe the November snapshot and may not match current source.

**IMPLEMENTED AND TESTED — Android build foundation.** This is a native Android application written in Java, using the Android SDK and Gradle. It has no third-party app library declared in the app module. Gradle uses Android Gradle Plugin 9.5.0, Gradle 9.6.0, compile SDK 37, target SDK 35, and min SDK 26 (`build.gradle:1-3`; `app/build.gradle:1-16`; `gradle/wrapper/gradle-wrapper.properties:1-9`). The debug APK build passed with `33 actionable tasks` and `BUILD SUCCESSFUL`; Gradle reported deprecated-feature warnings, not build errors.

**PARTIAL — current LIVE mode meaning.** The visible TEST/LIVE selector persists through the existing `test_mode` preference. LIVE means “TEST flag off” for locally recorded observations. It does not select a server/database or transmit data (superseded, see Update 2026-12-06). The UI explicitly says “LIVE mode · local GPS only. ESP32 not connected. Nothing sent to Base Camp” when there is no adapter (`MainActivity.java:625-637,950-976`). (Superseded, see Update 2026-12-06.)

### Important project files

| Path | Purpose |
|---|---|
| `app/src/main/java/ph/trailwatch/hikerphone/MainActivity.java` | Main UI, TEST/LIVE selector, GPS/SOS controls, hardware-free simulator, JSONL export. |
| `app/src/main/java/ph/trailwatch/hikerphone/LocationTrackingService.java` | Foreground GPS service, local sample/event storage, phone battery and inactivity handling, future transport injection point (superseded, see Update 2026-12-06). |
| `app/src/main/java/ph/trailwatch/hikerphone/GpsSample.java` | Logical local GPS observation and JSON representation. |
| `app/src/main/java/ph/trailwatch/hikerphone/LocalSampleStore.java` | App-private JSON Lines append/read-count/file access. |
| `app/src/main/java/ph/trailwatch/hikerphone/HikerSafetyState.java` | Logical safety flags, downlink reactions, battery and reply-slot state. |
| `app/src/main/java/ph/trailwatch/hikerphone/HikerFlags.java` | Logical flags; does not define wire encoding. |
| `app/src/main/java/ph/trailwatch/hikerphone/HikerDownlink.java` | Logical reply types and fields for a future approved adapter. (Superseded, see Update 2026-12-06.) |
| `app/src/main/java/ph/trailwatch/hikerphone/Esp32Transport.java` | Interface for a future board adapter; no concrete BLE/USB implementation. (Superseded, see Update 2026-12-06.) |
| `app/src/main/java/ph/trailwatch/hikerphone/InactivityMonitor.java` | Stillness and response timeout state machine. |
| `app/src/main/java/ph/trailwatch/hikerphone/AlertFeedback.java` | Local tone and vibration behavior. |
| `app/src/main/AndroidManifest.xml` | Android permissions, app entry point and location foreground service. No Internet permission is declared. |
| `app/build.gradle`, `build.gradle`, `settings.gradle` | Android SDK/plugin configuration and single app module. |
| `README.md` | Feature, hardware boundary, build and local-data notes. |
| `docs/PROJECT_STATUS.md` | This implementation and handoff report. |

## 2. Architecture and behavior

**IMPLEMENTED BUT UNTESTED — GPS capture and local persistence.** The activity validates the hiker ID and requests Android location permissions, then starts the foreground location service (`MainActivity.java:286-311,600-616`). The service receives GPS locations, reads satellite and phone battery values, builds a `GpsSample`, appends it to local JSONL, updates the screen, and advances the inactivity monitor (`LocationTrackingService.java:241-268`). The file is `gps-samples.jsonl` in app-private storage; each record is one JSON object per line (`LocalSampleStore.java:11-29`).

**IMPLEMENTED BUT UNTESTED — phone safety behavior.** `HikerSafetyState` tracks emergency pending, low battery, turn-back receipt, link-lost, and test flags (`HikerSafetyState.java:9-17,38-91`). Three adapter-reported unanswered reply slots trigger LINK LOST; an acknowledged slot clears it (`HikerSafetyState.java:38-52`). Phone battery below 20% creates a low-battery event (`HikerSafetyState.java:54-61`). Logical downlinks support acknowledgement, alert, SOS received and storm turn-back (`HikerDownlink.java:3-17`; `HikerSafetyState.java:70-87`). This behavior has not been verified with decoded messages from firmware.

**IMPLEMENTED BUT UNTESTED — inactivity prompt.** Stillness is measured using a positive, operator-entered movement threshold. After 30 minutes without threshold movement, the app prompts; after 15 seconds without an answer, the service sets emergency pending (`InactivityMonitor.java:5-24,26-65`; `LocationTrackingService.java:274-285`). The threshold is not provided by project requirements; leaving it blank disables the check (`MainActivity.java:189-200,313-326`).

**PARTIAL — SOS (superseded, see Update 2026-12-06).** Holding SOS for two seconds validates and saves the hiker ID and sets the local emergency flag. Without a connected adapter, the app records SOS locally and displays that it was not sent, with instructions to use the normal emergency procedure (`MainActivity.java:244-284`). The currently exposed service method sets the emergency state and persists flags; successful radio delivery is not implemented (`LocationTrackingService.java:153-157`) (superseded, see Update 2026-12-06).

**IMPLEMENTED BUT UNTESTED — hardware-free simulator.** TEST-only controls simulate off-trail alert, storm turn-back, SOS received, missed/recovered replies, low battery and inactivity countdown. Events are marked SIMULATION and stay separate from the phone service state (`MainActivity.java:209-220,499-552`). They do not test radio, GPS geofencing, firmware or Base Camp delivery.

## 3. Modes and data

**IMPLEMENTED BUT UNTESTED — TEST/LIVE selector.** TEST starts enabled by default (`MainActivity.java:126`; `HikerSafetyState.java:16`). Switching to LIVE prompts the operator, turns off the `test_mode` preference and hides the simulator; switching back restores TEST (`MainActivity.java:131-145,441-474`). Mode selection is disabled while GPS tracking is active (`MainActivity.java:457-472`). The selected value persists in Android SharedPreferences via `test_mode`; there is not a separate live profile or mode database.

**PARTIAL — source labels.** GPS records use source `TEST` when the test flag is true and `REAL` when false (`GpsSample.java:28-49`). Safety events use the same TEST/REAL convention, while simulated events explicitly use `SIMULATION` (`LocationTrackingService.java:319-330`; `MainActivity.java:510-515,555-572`). In LIVE mode, REAL means TEST is off for a locally captured phone record; it does **not** prove transmission, Base Camp receipt, an actual trail session or research eligibility. Treat exported data accordingly.

**IMPLEMENTED BUT UNTESTED — local export.** The activity exports the combined GPS/safety JSONL file using Android’s document picker (`MainActivity.java:574-598`). It does not upload the file. The app declares location, foreground-location, notification and vibration permissions; no Internet permission is present (`AndroidManifest.xml:1-28`). The manifest also disables Android backup (`AndroidManifest.xml:11-15`).

## 4. Hardware and dashboard integration

**NOT IMPLEMENTED — BLE/USB communication (superseded, see Update 2026-12-06).** The UI allows choosing a planned BLE or USB-C OTG design, but only saves that selection; hardware status remains not connected until a concrete service is added (`MainActivity.java:156-180`; `README.md:21-25`). (Superseded, see Update 2026-12-06.) `Esp32Transport` defines logical method signatures and expressly does not define UUIDs, serialization, bytes, line endings or USB framing (`Esp32Transport.java:3-20`).

**NOT IMPLEMENTED — dashboard/API upload.** There is no app HTTP client and no Internet permission. The intended data path remains phone → ESP32/LoRa → Base Camp/dashboard, but no phone-to-board sending is currently available (superseded, see Update 2026-12-06; `README.md:21-25`; `AndroidManifest.xml:1-28`).

**BLOCKED (waiting on hardware/firmware/site data) — real link (superseded, see Update 2026-12-06).** Implementing and validating the adapter depends on the approved phone-to-board design and firmware-owned message contract (superseded, see Update 2026-12-06). No radio, BLE or USB communication is claimed or tested (superseded, see Update 2026-12-06).

## 5. Build and verification

**IMPLEMENTED AND TESTED — debug APK compilation.** Command run from the project root:

```powershell
& '.\gradlew.bat' --no-daemon assembleDebug --console=plain
```

Result: `BUILD SUCCESSFUL`; 33 actionable tasks. Output artifact: `app/build/outputs/apk/debug/app-debug.apk`. The compiler noted some deprecated Android APIs; Gradle warned that deprecated features may not work with Gradle 10.

**NOT IMPLEMENTED — automated test suite (superseded, see Update 2026-12-06).** A project file scan found no test files or test directory. No unit, instrumentation, emulator, or physical-phone tests were run in this session (superseded, see Update 2026-12-06). The successful build verifies compilation and APK packaging only, not runtime behavior.

**IMPLEMENTED BUT UNTESTED — emulator instructions.** README says to open the project in Android Studio, select the Medium Phone API 37 emulator, and Run (`README.md:27-33`). No emulator launch was performed during this review.

## 6. Known issues and risks

1. **High — LIVE could be mistaken for connected/live telemetry (superseded, see Update 2026-12-06).** The app labels LIVE as selected but has no adapter or upload. Keep the visible “local GPS only / not connected” notice and do not treat the log as received by Base Camp (`MainActivity.java:457-474`; `Esp32Transport.java:3-20`) (superseded, see Update 2026-12-06).
2. **High — no automated/runtime tests (superseded, see Update 2026-12-06).** The current evidence is a successful Gradle build only; alert timers, permissions, background service behavior and UI transitions still need emulator/device verification (superseded, see Update 2026-12-06).
3. **High — hardware protocol unresolved (superseded, see Update 2026-12-06).** BLE characteristics or USB interface and the logical-to-firmware mapping remain unspecified. Do not invent packet bytes, serial framing or BLE UUIDs (`Esp32Transport.java:3-20`) (superseded, see Update 2026-12-06).
4. **Medium — movement threshold is operator supplied.** Inactivity logic is disabled until a positive threshold is entered; the threshold value itself is not prescribed (`InactivityMonitor.java:19-24`; `MainActivity.java:313-326`).
5. **Medium — mode uses `test_mode`, not a distinct environment profile.** LIVE turns off the TEST flag; it does not switch database, node configuration, or destination (`MainActivity.java:447-474`). This can make local records appear as REAL in exports even without transmission (`GpsSample.java:28-49`).
6. **Low — deprecated Android/Gradle APIs.** Build succeeds, but deprecation warnings should be reviewed before upgrading Gradle/Android tooling.

## 7. Not finished / blocked

**BLOCKED (waiting on hardware/firmware/site data)**

- Concrete ESP32 transport for the agreed BLE or USB-C OTG design. (Superseded, see Update 2026-12-06.)
- Firmware-approved mapping of app GPS, flags and SOS into the phone-to-board logical interface. (Superseded, see Update 2026-12-06.)
- Actual decoded downlink delivery and reply-slot results from firmware.
- Physical phone GPS, vibration, audio, notification and background/battery behavior on target devices.
- End-to-end data delivery through ESP32/LoRa to the dashboard and validation that records are logged correctly.
- Field validation of inactivity distance threshold and all alert behaviors.

## 8. Suggested next steps

1. Run the APK in the API 37 emulator and verify TEST/LIVE confirmation, simulator visibility, GPS permission flow, local log and export.
2. Decide whether LIVE should remain a local-recording state or become selectable only after a verified adapter connects; keep the warning visible until then (superseded, see Update 2026-12-06).
3. Agree the actual ESP32 phone interface and logical message mapping with the firmware owner; then implement the adapter without guessing packet/framing details (superseded, see Update 2026-12-06).
4. Add unit tests for `HikerSafetyState` and `InactivityMonitor`, plus Android UI/instrumentation checks if practical (superseded, see Update 2026-12-06).
5. Test the installed APK on the target phone models for location, notification, sound/vibration, background execution and battery restrictions.
6. Only after the link is implemented, run end-to-end tests for GPS/SOS transmission, received SOS/turn-back messages, and dashboard observation (superseded, see Update 2026-12-06).

## One-page status summary

| Area | Status | Note |
|---|---|---|
| Android project and debug build | **IMPLEMENTED AND TESTED** | APK assembled successfully; runtime not exercised. |
| Local GPS capture and JSONL storage | **IMPLEMENTED BUT UNTESTED** | Foreground service stores local observations. |
| TEST/LIVE mode selector | **IMPLEMENTED BUT UNTESTED** | Persistent flag switch; LIVE is still local-only (superseded, see Update 2026-12-06). |
| Hardware-free safety simulator | **IMPLEMENTED BUT UNTESTED** | Local simulation controls; no ESP32 traffic. |
| Phone safety state and inactivity checks | **IMPLEMENTED BUT UNTESTED** | Logical behaviors exist; no automated tests or device verification (superseded, see Update 2026-12-06). |
| SOS delivery to Base Camp | **NOT IMPLEMENTED** (superseded, see Update 2026-12-06) | Local SOS pending only; explicitly reports not sent (superseded, see Update 2026-12-06). |
| BLE/USB-C ESP32 adapter | **BLOCKED (waiting on hardware/firmware/site data)** (superseded, see Update 2026-12-06) | Interface and firmware contract must be agreed. |
| Dashboard upload / end-to-end path | **NOT IMPLEMENTED** | No direct app upload; expected path passes through ESP32/LoRa. |
| Automated app tests | **NOT IMPLEMENTED** (superseded, see Update 2026-12-06) | No test files found; build is the only verification (superseded, see Update 2026-12-06). |
| Offline/privacy baseline | **IMPLEMENTED BUT UNTESTED** | No Internet permission; records remain app-private unless exported. |
