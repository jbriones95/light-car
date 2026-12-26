# Testing and troubleshooting

## Automated tests

The protocol core (`tool/.../car/`) is plain Kotlin with no Android imports, so
most of it runs as host tests. The suite covers framing, bounded per-channel
message reassembly, protobuf, TLS, Wi-Fi certificate pinning, message encoding,
discovery parsing, touch mapping, app discovery and polling, drive state, H.264
encoder input/config handling, video pipeline frame gating and recovery, session
controller lifecycle, and full loopback projection sessions over both TCP and a
USB accessory pipe.

```powershell
.\gradlew.bat :tool:testDebugUnitTest
```

Build the APK with:

```powershell
.\gradlew.bat :tool:assembleDebug
```

The result is `tool/build/outputs/apk/debug/tool-debug.apk`.

### Rendering guard

The projected canvas was checked before and after the map/control/text split by
rendering 13 representative pages on the device (empty launcher, launcher,
media now playing/library/empty, map, map loading, nav search empty/typing, nav
results/empty, other app, navigation app page) with a pinned clock and hashing
the 1920x1080 ARGB pixels. All 13 SHA-256 hashes were identical. The probe
itself was temporary and is not in the tree.

### Release checks

Release APKs are built and published by `.github/workflows/release.yml` on
GitHub Actions, not on a local machine. Pushing a `v<version>` tag or manually
dispatching the workflow with that tag runs the plugin, tool and SDK client
tests, release lint and `:tool:assembleRelease`, then uploads
`light-car-<version>.apk` to the GitHub release. The tag must match
`versionName` in `tool/lighttool.toml`; release notes live in
`.github/release-notes/<version>.md`.

Release signing comes from repository secrets: `LIGHTCAR_KEYSTORE_BASE64`
(base64 of the release keystore), `LIGHTCAR_KEYSTORE_PASSWORD`,
`LIGHTCAR_KEY_ALIAS` and `LIGHTCAR_KEY_PASSWORD`. The workflow decodes the
keystore to a temporary runner file, passes `-PlightCar.requireReleaseSigning=true`
so a missing secret fails the build, removes the file afterward, and only then
publishes the APK.

The same checks can be run locally before tagging:

```powershell
.\gradlew.bat :tool:lintRelease :tool:assembleRelease
```

Without the `LIGHTCAR_*` environment variables, a local release build falls
back to the public Light SDK dev key for verification only. To exercise the CI
signing path locally, set all four `LIGHTCAR_*` variables and pass
`-PlightCar.requireReleaseSigning=true`.

- Lint: 0 errors, 7 warnings. The warnings are the generated manifest's
  portrait orientation (2), the generated manifest missing an application icon,
  `UseCompatLoadingForDrawables` in the canvas icon loader,
  `CustomX509TrustManager` on the USB trust-all and Wi-Fi pinning paths (2),
  and `UseKtx` on `Bitmap.createBitmap`.
- R8 release build succeeds. R8 prints "An error occurred when parsing kotlin
  metadata" because AGP 8.12.3's bundled R8 is older than Kotlin 2.3.20; there
  are no missing-class or resource errors.
- Release APK signing: CI requires the `LIGHTCAR_*` secrets above. Local debug
  and unsigned-secret fallback release builds use the public Light SDK dev key
  (`CN=LightSDK Dev`, `sdk/keys/lightsdk-dev.jks`, password `android`). Do not
  treat a locally built release APK as production-signed. The APK contains the
  dev TLS certificate asset (`assets/lightcar-tls.p12`) and no keystore.
- Manifest backup check: the generated release manifest has
  `allowBackup="false"`, `fullBackupContent` and `dataExtractionRules`, and the
  SDK's rules exclude app-private files, databases and preferences from both
  cloud backup and device-to-device transfer.

## Audio path measurements

Measured on the Light Phone III against a temporary fake head unit advertising
the VW MIB3 audio config: media audio 48 kHz stereo 16-bit, guidance 16 kHz
mono. A temporary probe fed synthetic 20 ms chunks (silence or a 440 Hz tone)
directly into the media-audio sender; 20-second windows; percentages are of one
CPU core from `/proc/<pid>/task/*/stat`.

| Build / config | Input | Media DATA / 20s | PCM bytes / 20s | ACKs / 20s | TLS records in / out | DefaultDispatch threads | Probe thread | lightcar-video |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Debug, default (gate off, 20 ms) | silence | 1026 | 3,939,840 | 1026 | 1047 / 1047 | 12.93% + 2.00% | 14.73% | 1.00% |
| Debug, `SILENCE_GATE_CHUNKS=2` | silence | 0 media (7 guidance chime) | 0 media | 7 | 28 / 28 | 2.20% | 2.25% | 1.20% |
| Debug, `PACK_CHUNKS=2` | tone | 510 | 3,916,800 | 510 | 531 / 531 | 7.65% + 2.05% | 9.44% | 1.50% |
| Release, default | tone | 1028 | 3,947,520 | 1028 | 1049 / 1049 | 3.60% + 0.50% | 5.80% | 0.50% |

Results:

- The silence gate stops continuous silence forwarding (1026 to 0 media frames
  in 20 s) and cuts `DefaultDispatch` from about 14.9% to 2.2% in debug.
- 40 ms packing halves audio DATA messages and ACKs (1026 to 510) for the same
  PCM payload, cutting `DefaultDispatch` from about 14.9% to 9.7% in debug.
- Release is much cheaper than debug for the default path: about 4.1% vs 14.9%
  `DefaultDispatch`, 5.8% vs 14.7% probe thread, 0.5% vs 1.0% video thread.
- The probe fed PCM directly instead of through MediaProjection playback
  capture, so the capture thread's own cost is not in the probe column. Earlier
  live-capture device runs put the audio thread at 11-15% in debug.
- Both switches remain off in `CarAudioTuning`, pending a VW-recorded check
  that the head unit accepts 40 ms audio DATA and that gating does not clip
  speech or music starts. The guidance channel's connection chime produced 7
  frames and is counted separately from media audio.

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
**Connection log** from **Settings** or from the Drive session page). Touch
coordinates, steering-wheel presses, pings, acknowledgements and audio chunks
are not persisted; touch actions are only logged to logcat in debug builds.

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
