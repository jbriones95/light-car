# Android Auto on the Light Phone: research notes

These notes summarize what the FOSS Android Auto ecosystem provides, how the
protocol fits together, and the constraints that shaped Light Car. They were
written while studying the reference projects listed below; none of their
source ships with the tool.

## 1. The two sides of Android Auto

Android Auto is a projection protocol with two roles:

- **Phone (projector)** – renders apps, encodes video/audio, sends them to the car.
- **Head unit (receiver)** – displays video, plays audio, sends touch/button
  input, and provides sensors (GPS, night mode, driving status).

The two long-standing FOSS projects implement the **head-unit** side:

| Project | Role | Language | License | What it gives you |
| --- | --- | --- | --- | --- |
| [AASDK](https://github.com/f1xpl/aasdk) | Head unit | C++ | GPLv3 | AOAP, USB/TCP transport, TLS, framing, protobuf messages, all channel types |
| [OpenAuto](https://github.com/f1xpl/openauto) | Head unit | C++/Qt | GPLv3 | A complete head-unit emulator on AASDK: video 480/720/1080p, audio, touch, Bluetooth, wireless mode |
| [AARE](https://github.com/prototux/AARE) | Phone | Kotlin/Java | GPL-3.0 | A complete phone-side reimplementation: TLS identity handling, modern media flow, focus, ping watchdog, real-car reports |

They are the reference for the head-unit side. A phone that wants to project
must implement the projector side, and AARE is the best open reference for
that.

A further project is the practical bridge for a phone without USB/Bluetooth
access:

| Project | Role | License | What it does |
| --- | --- | --- | --- |
| [WirelessAndroidAutoDongle](https://github.com/nisargjhaveri/WirelessAndroidAutoDongle) | Adapter | MIT | Raspberry Pi USB-gadget + Wi-Fi bridge: phone connects wirelessly, car sees a wired AA device |

Its proxy is a useful protocol reference: the phone-facing side is a **TCP
server on port 5277**, and everything the phone sends is forwarded byte-for-byte
to the car's USB accessory interface (and back). That confirms the projector
side can be talked to over plain TCP, which is what the Light SDK permits.

### AARE: the phone-side reference

AARE is the closest open implementation of the phone side:

- It targets **mutual TLS**: the phone presents a certificate and the head unit
  may validate it against Google's *Automotive Link* root. Most factory units
  do; open-source head units and some cars do not. A self-signed certificate
  therefore works sometimes. AARE can import a certificate chain/key or
  download Android Auto's certificate for cars that insist on Google's.
- TLS is **1.2**, the head unit is the client and the phone the server.
- The phone answers a head unit asking `1.x` (up to 1.7) with **1.7**, and
  anything newer with **6.2**, then gates features on the head unit's version.
- The official phone's largest frame is **16128 bytes including the header**,
  and a TLS 1.2 AES-GCM record adds 29 bytes, so the largest plaintext chunk is
  `16128 - 8 - 29 = 16091`.
- The media handshake is **SETUP → CONFIG → START**, then a focus request; the
  phone sends SPS/PPS as a separate `CODEC_CONFIG` message and paces DATA by
  the head unit's ACKs.
- It pings every second (or the head unit's configured interval) and treats
  silence as a dead link.
- Certificate refusals come back in `AUTH_COMPLETE`: `-3` authentication
  failure, `-23` certificate not yet valid, `-24` expired.

At the time of writing its README reports 78 cars tried: 32 working, 24 with
issues, 22 not working yet.

## 2. Protocol anatomy (from AASDK/OpenAuto)

### Transport

- USB: Android Open Accessory Protocol (AOAP), where the phone is the USB
  accessory and the car is the USB host.
- TCP: port 5277, used by wireless head units and adapters.

### Framing

```
byte 0: channel id
byte 1: frame type (bits 0-1) | message type (bit 2) | encryption (bit 3)
byte 2..: payload size (2 bytes, big endian)
         + total message size (4 bytes) on the FIRST frame of a split message
payload
```

Frame types are `MIDDLE=0`, `FIRST=1`, `LAST=2`, `BULK=FIRST|LAST=3`. Every AA
message begins with a 2-byte big-endian message id. The official phone's
largest whole frame is 16128 bytes; with the 29-byte TLS 1.2 AES-GCM overhead
the largest plaintext chunk is 16091 bytes.

### TLS is inside the AA stream

AASDK's `Cryptor` calls `SSL_set_connect_state()`: the **head unit is the TLS
client** and the **phone is the TLS server**. Handshake bytes are exchanged as
plain `SSL_HANDSHAKE` (0x0003) control messages; once the handshake finishes,
each frame marked "encrypted" carries a TLS application-data record.

OpenAuto ships a fixed certificate/private key for the head unit, and verifies
nothing (`SSL_VERIFY_NONE`). Real head units are less forgiving, and the traffic
is mutual TLS (TLS 1.2): both sides may check the other's certificate. Head
units commonly validate the phone against Google's Automotive Link root. Light
Car runs an `SSLEngine` server with either its bundled self-signed certificate
or a PKCS#12 the user imports, and requests (but does not require) the head
unit's certificate.

### Session sequence (projector side)

1. Head unit sends `VERSION_REQUEST` (2 × uint16). Phone answers
   `VERSION_RESPONSE` (3 × uint16: major, minor, status), replying 1.7 or 6.2
   depending on the head unit's version.
2. TLS handshake inside `SSL_HANDSHAKE` messages.
3. Head unit sends `AUTH_COMPLETE` (`AuthResponse.status`: 0 accepted, -3
   certificate rejected, -23 not yet valid, -24 expired).
4. Phone sends `SERVICE_DISCOVERY_REQUEST` (label text + device name).
5. Head unit answers `SERVICE_DISCOVERY_RESPONSE` with its services
   (video configs, audio configs, input geometry, sensors, Bluetooth, ...).
6. Phone opens channels (`CHANNEL_OPEN_REQUEST`). On a media channel it sends
   `SETUP` (codec type); the head unit answers `CONFIG` (max unacked, config
   indices, ready/wait) and the phone sends `START` (session id, config index).
7. Phone asks for video focus, then streams video (`DATA`, 8-byte timestamp +
   H.264) and audio (raw PCM), respecting `max_unacked` and the head unit's
   `ACK` messages. SPS/PPS go in a separate `CODEC_CONFIG` message.
8. Head unit sends `VIDEO_FOCUS_REQUEST`; the phone answers
   `VIDEO_FOCUS_NOTIFICATION`. Touch/key events arrive on the input channel.
9. Ping, shutdown, audio focus and navigation focus are handled on the
   control channel.

Channel ids (AASDK order): `CONTROL=0, INPUT=1, SENSOR=2, VIDEO=3,
MEDIA_AUDIO=4, SPEECH_AUDIO=5, SYSTEM_AUDIO=6, AV_INPUT=7, BLUETOOTH=8`.

### Media formats

- Video: H.264 access units, Annex B start codes, timestamped.
- Audio: signed 16-bit PCM, per-channel sample rates (typically 48 kHz stereo
  for media, 16 kHz mono for speech).

### Control messages Light Car handles

All IDs below are on `CONTROL` (channel 0). "None" means the message ends the
exchange or is informational; the phone logs it without replying.

| ID | Message | Phone response |
| --- | --- | --- |
| `0x0001` | `VERSION_REQUEST` | `VERSION_RESPONSE` (`0x0002`): 1.7 for head units up to 1.7, else 6.2 |
| `0x0002` | `VERSION_RESPONSE` | None (the head unit sends this message id) |
| `0x0003` | `SSL_HANDSHAKE` | `SSL_HANDSHAKE` bytes from the TLS 1.2 server engine |
| `0x0004` | `AUTH_COMPLETE` | `SERVICE_DISCOVERY_REQUEST` (`0x0005`) on status 0; other statuses end the session |
| `0x0005` | `SERVICE_DISCOVERY_REQUEST` | None (phone sends this message id) |
| `0x0006` | `SERVICE_DISCOVERY_RESPONSE` | None on the control channel; opens channels with `CHANNEL_OPEN_REQUEST` (`0x0007`) |
| `0x0007` | `CHANNEL_OPEN_REQUEST` | None (phone sends this message id) |
| `0x0008` | `CHANNEL_OPEN_RESPONSE` | On success, media `SETUP` (`0x8000`) on the opened media channel, or key binding on the input channel |
| `0x000b` | `PING_REQUEST` | `PING_RESPONSE` (`0x000c`), encrypted once TLS is up |
| `0x000c` | `PING_RESPONSE` | None; clears one in-flight phone ping |
| `0x000d` | `NAVIGATION_FOCUS_REQUEST` | `NAVIGATION_FOCUS_RESPONSE` (`0x000e`) |
| `0x000e` | `NAVIGATION_FOCUS_RESPONSE` | None |
| `0x000f` | `SHUTDOWN_REQUEST` | `SHUTDOWN_RESPONSE` (`0x0010`), then stops the session |
| `0x0010` | `SHUTDOWN_RESPONSE` | Not sent by the head unit; logged as unhandled |
| `0x0011` | `VOICE_SESSION_REQUEST` | None; ignored on purpose because Light Car has no voice assistant |
| `0x0012` | `AUDIO_FOCUS_REQUEST` | `AUDIO_FOCUS_RESPONSE` (`0x0013`) with gain, or loss for a release request |
| `0x0013` | `AUDIO_FOCUS_RESPONSE` | None; logged |
| `0x0014` | `SERVICE_DISCOVERY_UPDATE` | None; logged as unhandled |
| `0x0015` | `CHANNEL_CLOSE_NOTIFICATION` | None; logged as unhandled |
| `0x0016` | `FRAMING_ERROR` | None; logged as unhandled |

The phone also sends `PING_REQUEST` itself only on Wi-Fi (USB answers the head
unit's pings instead) and `AUDIO_FOCUS_REQUEST` after starting the video
stream.

### Connection timeouts

| Constant (`AaTimeouts`) | Value | Applies to |
| --- | ---: | --- |
| `PRE_HANDSHAKE_MS` | 8 s | Fresh link until the head unit's `VERSION_REQUEST` (retryable once on USB) |
| `TLS_HANDSHAKE_MS` | 15 s | `VERSION_REQUEST` until TLS handshake complete |
| `AUTH_AFTER_TLS_MS` | 10 s | TLS complete until `AUTH_COMPLETE` |
| `SERVICE_DISCOVERY_MS` | 10 s | Auth until `SERVICE_DISCOVERY_RESPONSE` |
| `SENSOR_RESPONSE_MS` | 2 s | Each sensor request before trying the next |
| `MEDIA_START_GRACE_MS` | 2 s | A `CONFIG_WAIT` media config before starting anyway |
| `WATCHDOG_TICK_MS` | 250 ms | Watchdog poll cadence |
| `SILENCE_FALLBACK_MS` | 60 s | Silence limit before the head unit shows ping evidence |
| `PING_INTERVAL_MIN_MS` / `MAX_MS` | 250 ms / 5 s | Negotiated ping interval clamp |
| `SILENCE_MIN_MS` | 20 s | Floor for the negotiated silence timeout (3 missed pings) |

A failed pre-handshake timeout or stale-encrypted-frame limit is retryable:
`UsbAutoConnect` closes the accessory, waits 1 s, and reopens it once. The
controller waits up to 2 s for the previous session's reader to exit before
opening the next accessory.

## 3. What the Light SDK permits

The SDK is intentionally restrictive. Relevant facts gathered from the SDK
source in this repository:

- `plugin/src/main/kotlin/.../LightSdkPlugin.kt` blocks imports of
  `android.app.*`, `android.content.Context`, `Intent`, `BroadcastReceiver`,
  `ServiceConnection`, `LocalContext`, `LocalView`, `LocalLifecycleOwner`,
  reflection, and blocks calls such as `getSystemService`, `bindService`,
  `registerReceiver`, `startActivity`.
- `plugin/src/main/kotlin/.../LightToolMetadata.kt` allowlists permissions:
  `INTERNET`, `ACCESS_NETWORK_STATE`, `WAKE_LOCK`, `VIBRATE`,
  `POST_NOTIFICATIONS`, `CAMERA`, `RECORD_AUDIO`, media read permissions,
  `READ_CONTACTS`, fine/coarse location, `NFC`.
- `sdk/client/.../LightActivity.kt` exposes only a sealed context with
  DataStore, files, file sharing, notifications, media, contacts, connectivity,
  text entry and vibration. `SealedLightActivity` exposes only the vibrator.
- The Light Phone III platform declares both `android.hardware.usb.host` and
  `android.hardware.usb.accessory` (`pm list features` on an LP3 confirms
  both), but the stock client has no USB accessory API.

Consequences:

| Need | Available? | How Light Car handles it |
| --- | --- | --- |
| TCP/TLS to a head unit | Yes (`INTERNET`) | Wireless projection on port 5277 |
| USB AOAP to a wired car | Stock SDK: no. This fork: yes via `LightUsb` | Wired projection through the same session |
| Bluetooth discovery/pairing | No (only "open Bluetooth settings") | User enters or scans for the head unit address |
| Capture the LightOS screen | No (no view hierarchy / MediaProjection UI use) | Draws its own car UI with Canvas and encodes it in-app |
| Location for navigation | Yes (Light location service to each tool) | Navigation apps handle their own location; Light Car needs no location permission |
| Media audio for the car | Yes, via Android playback capture | `LightProjectionAudioService` captures 48 kHz stereo PCM for the AA media channel |
| App content on the car screen | Yes, via the Light Car app protocol | Installed apps expose state and commands over a bound service |

## 4. Architecture decision

Given the constraints, Light Car is a wired and wireless projector:

- It connects over TCP 5277 or an Android Open Accessory USB link, implements
  the phone side of the AA session in pure Kotlin, and streams its own
  Light-style UI instead of mirroring arbitrary apps.
- The car gets a real Android Auto session with video, audio, input and sensor
  channels; the phone keeps the Light design language.
- This fork adds a small `LightUsb` wrapper to `sdk/client`, so the tool can
  open the accessory connection a car head unit exposes without touching
  blocked platform APIs itself.
- The projected launcher is filled by installed apps that implement the Light
  Car app protocol. Light Car discovers them through the package manager at
  process start and rescans while running, so apps installed later show up
  without rebuilding Light Car.
- Media audio is captured on the phone with Android's playback capture API and
  sent over the AA media-audio channel. The phone's media stream is muted while
  projecting so audio is only heard in the car.

## 5. Open questions and future work

- **Bluetooth:** needed for fully automatic wireless discovery. For now the
  user enters the head unit's address or uses the network scan.
- **Wireless validation:** TCP projection is covered by the loopback tests and
  the transport implementation; it still needs testing on a real wireless head
  unit or adapter.
- **Navigation protocol:** the map/search/gesture extensions work in v1 but are
  still evolving alongside Light Organic Maps.
- **Audio:** playback capture only covers apps that allow capture and use
  `USAGE_MEDIA`, `USAGE_GAME` or `USAGE_UNKNOWN`. Light Organic Maps uses media
  speech for navigation guidance so prompts mix into the captured car audio;
  apps that opt out of playback capture stay phone-only.

## References

- Light SDK – <https://github.com/lightphone/light-sdk>
- AASDK – <https://github.com/f1xpl/aasdk>
- OpenAuto – <https://github.com/f1xpl/openauto>
- AARE – <https://github.com/prototux/AARE>
- WirelessAndroidAutoDongle – <https://github.com/nisargjhaveri/WirelessAndroidAutoDongle>
- Android Auto developer docs – <https://developer.android.com/training/cars>
- Light Phone – <https://www.thelightphone.com>
