# Testing and troubleshooting

## Automated tests

The protocol core (`tool/.../car/`) is plain Kotlin with no Android imports, so
most of it runs as host tests. The suite covers framing, protobuf, TLS, message
encoding, discovery parsing, touch mapping, app discovery and polling, drive
state, and full loopback projection sessions over both TCP and a USB accessory
pipe.

```powershell
.\gradlew.bat :tool:testDebugUnitTest
```

Build the APK with:

```powershell
.\gradlew.bat :tool:assembleDebug
```

The result is `tool/build/outputs/apk/debug/tool-debug.apk`.

## Testing on a phone and car

1. Install the debug APK:

   ```powershell
   adb install -r tool\build\outputs\apk\debug\tool-debug.apk
   ```

2. Install a compatible app, such as Amp, that has the `light-car` capability.
   Open Light Car once. The Setup screen appears on a fresh install; on later
   launches, Home shows the app name under the connection status.

3. Connect to the car:
   - **USB:** plug into the car's Android Auto USB port. The system may ask to
     allow USB accessory access and Light Car opens it automatically, or tap
     **USB** on Home and **CONNECT**.
   - **Wi-Fi:** join the head unit's Wi-Fi network or adapter, tap **Wi-Fi** on
     Home, find or enter the head unit address, and tap **CONNECT**.

   Note: `adb` over USB is unavailable while the phone is in USB accessory
   mode. Restart the adb server after unplugging if the device disappears:

   ```powershell
   adb kill-server
   adb start-server
   ```

4. When projection starts, grant microphone access and accept Android's
   screen-capture prompt. These let Light Car capture media playback and send
   it to the car. Check the Drive session page (swipe up) shows **Car audio on**.

5. On the car display:
   - open an app from the launcher
   - for a media app, open **LIBRARY** and tap a track
   - use **BACK**, **PREV**, **PLAY/PAUSE**, **NEXT** and **LIBRARY/PLAYER**
   - for a navigation app, test the map, search keyboard, result selection,
     pan/pinch/double-tap and the **START/STOP** control

6. Disconnect with **END** or **Disconnect** on the Drive session page. Confirm:
   - the phone's media volume returns to its previous level
   - navigation projection stops and playing media pauses
   - the next connection attempt works without restarting the app

## Logs

Filter the useful tags with:

```powershell
adb logcat -s LightCar:V LightCarApps:V LightProjectionAudio:V AmpCar:V
```

Useful lines:

- `state: Projecting Video session …` — the session reached projection
- `Discovered Light Car app: …` / `Light Car app connected: …` — runtime app
  discovery and binding
- `Input touchscreen 1354x666` / `Touch raw(...) panel ... -> frame(...)` —
  head-unit touch geometry and mapping
- `Sending audio PCM on channel …` — audio frames are going to the head unit
- `LightProjectionAudio: audio capture started` / `captured chunk=… rms=…` —
  phone playback capture is running
- `LightProjectionAudio: phone media volume muted while car audio is active` —
  phone speaker mute is active

The connection log is written to `files/connection.log` inside the app (open
**Connection log** from **Settings** or from the Drive session page).

## Common issues

**The app is not listed on the launcher**

- Rebuild and reinstall the app after adding `"light-car"` to its
  `lighttool.toml`.
- Check the merged manifest contains
  `com.thelightphone.sdk.car.LightCarAppService` with action
  `dev.jbrio.lightcar.action.APP`, protocol `1` and `android:exported="true"`.
- Light Car rescans every 5 seconds while its process is running, so a newly
  installed app should appear without restarting.

**The car refuses the connection**

Most production head units expect a Google-signed phone certificate. Open
**Settings → Certificate** to download or remove an imported certificate, or
check the connection log for TLS/auth messages.

**Audio still plays on the phone**

- Make sure `RECORD_AUDIO` was granted and the Android screen-capture consent
  was accepted.
- Check for `audio capture started` in logcat.
- The app must play with `USAGE_MEDIA` (or `GAME` / `UNKNOWN`) and must not opt
  out of playback capture.

**The phone stays muted**

Stop projection from the phone if it is still running. If the process was
killed while muted, starting Light Car's capture service again restores the
saved volume. Closing the app normally restores it on disconnect.
