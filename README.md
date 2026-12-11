# Trailwatch Hiker Phone App

The Android app for the hiker end of **Trailwatch**, our PUP Computer Engineering thesis: a two-way LoRa GPS tracking and geofence warning system for eco-trail hikers. It works alongside the [base camp dashboard](https://github.com/kenchihilario/lora-hiker-geofence-dashboard).

The phone does the GPS. It records each position, keeps a local log, and hands the position to the hiker's ESP32 board over Bluetooth or USB. The board sends it over LoRa to Base Camp, and the dashboard shows it on the map. The phone never talks to the dashboard directly, and the app has no Internet permission.

```
phone (GPS) --Bluetooth SPP or USB serial--> hiker ESP32 --LoRa--> base camp ESP32 --> dashboard
```

## What it does

- **GPS tracking** in a foreground service: coordinates, accuracy, satellites used, phone battery, timestamp and the current safety flags. The GPS provider is polled every 5 seconds.
- **Fix quality.** The screen says "Waiting for GPS fix…" until a fresh fix with accuracy of 500 m or better arrives, then switches to "Tracking". Weak fixes are still saved and labelled GOOD, FAIR or POOR. Fix age is measured with the phone's monotonic clock, so a wrong phone clock (common with no signal) cannot make good fixes look stale.
- **Estimated position fallback.** If GPS has been silent for 20 seconds and Google Play services is available, the app shows an amber position estimated from Wi-Fi and the mobile network. It is saved as an estimate and is never sent to the board as a GPS fix. Without any network it gives nothing, so this does not replace real GPS.
- **Sky status.** Shows satellites visible and used, plus the best signal strength, so you can see why a fix is slow. After 60 seconds without a fix the screen says so and tells you to go to open sky.
- **ESP32 link** over Classic Bluetooth SPP (the paired board, advertised as `TrailHike` or `ESP32_Tracker`) or USB-C OTG serial (115200 8N1, CP210x, CH340, FTDI and CDC adapters). A link only counts as connected after a `PING` / `PONG` handshake. A heartbeat every 4 seconds drops the link after two missed replies, then retries with backoff up to 30 seconds.
- **SOS.** Hold the SOS control for 2 seconds. The app sets the emergency flag and sends the latest position (not older than 30 seconds). With no real board it says **SOS NOT SENT**, so use your normal emergency procedure.
- **Base messages.** Shows and alerts on `OFF TRAIL - TURN BACK`, `STORM - TURN BACK` and `SOS RECEIVED` when the board passes them on.
- **Link lost.** After three reply slots in a row go unanswered, the app marks `LINK LOST` and vibrates once. For the SF10 profile, each announced TX opens a 4-second reply window.
- **Inactivity check.** After 30 minutes without movement (both timings are editable), the app asks `ARE YOU OK?`. With no answer in 15 seconds it sets the emergency flag. You must enter a movement threshold in meters; leaving it blank turns the check off.
- **TEST / LIVE modes.** TEST is the default and tags every record TEST. A simulator panel in TEST mode exercises alerts, link loss, low battery and the inactivity prompt without hardware.
- **Battery help.** Warns under 20% phone battery. When you press Start, it offers to open battery settings so Android is less likely to stop tracking. A **Keep CPU awake while tracking** switch holds a partial wake lock (up to 24 hours) so GPS and Bluetooth keep running with the screen off. It costs battery, so you can turn it off.
- **Local log.** Every fix and safety event is saved as JSON Lines in app-private storage and can be exported through Android's file picker.

## Phone-to-board message format

One ASCII line per message, ending in a newline.

Phone to board:

```
GPS,node,lat,lon,accuracy_m,satellites,battery_pct,quality,flags
```

`flags` is five digits: link lost, low battery, emergency, turn-back received, test mode. A line is under 100 characters including the newline. Estimated positions and invalid values are never sent.

Board uplink announcement, sent by the hiker board after each LoRa uplink:

```
TX,sequence
```

The app starts a 4-second reply window for the SF10 radio profile. A matching sequence in a base reply closes that window. Board debug lines beginning with `#` are ignored.

Base reply, forwarded by the board:

```
D,node,sequence,type
```

`type` is one of `ACK`, `OFF_TRAIL_ALERT`, `SOS_ACK` or `STORM_TURN_BACK`.

A successful write only means the line reached the board. Delivery is confirmed only by a base `D` reply. The node ID must match the dashboard's hiker node ID exactly (it is case-sensitive).

The JSONL file on the phone is a local record. It is not this wire format.

## Build and run

The project uses Android Gradle Plugin 9.5, Gradle 9.6, compile SDK 37, target SDK 35 and min SDK 26. Dependencies: `usb-serial-for-android` (via JitPack) and Google Play services location.

1. Open the project in Android Studio and let Gradle sync.
2. Run it on a phone, or on the **Medium Phone API 37** emulator. On the emulator, set a location in Extended Controls. You can use the TEST-mode simulator panel without any hardware.
3. Build from the command line with `./gradlew assembleDebug`. The APK is `app/build/outputs/apk/debug/app-debug.apk`.
4. Run the unit tests with `./gradlew testDebugUnitTest`. They cover the line protocol, the transport handshake, the GPS smoother, the safety state and the inactivity monitor.

## Getting a GPS fix

- Phone GPS needs open sky. It does not work indoors or under a roof, and the Sky row will show only a few satellites visible and none used.
- A cold start with no signal and no internet can take several minutes. Start tracking at the trailhead while you still have signal, and let it find a fix before you walk off.
- On Xiaomi, POCO and TECNO phones, open the app's battery settings and choose **No restrictions** (Xiaomi: Battery saver). Also turn on autostart. The app can open the settings page but cannot check these vendor options.

## Local data and privacy

The app writes `gps-samples.jsonl` to app-private storage. GPS rows carry a `flags` object, and safety rows use `record_type: safety_event`. Export copies the log to a place you choose. Nothing is uploaded.

## Status and known limits

- The app builds and passes JVM unit tests. Hardware status is **NOT VERIFIED**: no real ESP32 over Bluetooth or USB, LoRa reply timing, firmware conformance, or full phone-to-dashboard path has been tested. The SF10 4-second reply window and ignored `#` debug lines are implemented from the stated contract.
- Any `SOS_ACK` clears a pending SOS without matching sequence numbers.
- GPS lines are written on the main thread from the location callback, so a slow Bluetooth write can briefly block the UI.
- Manufacturer battery behaviour and background GPS need testing on each target phone.
