# Architecture

Light Car is a Light SDK tool that implements the phone side of Android Auto.
It connects to a head unit over USB or Wi-Fi, renders its own driving interface,
encodes it as H.264 video, and carries touch, steering-wheel input and phone
media audio over the Android Auto channels.

The projected screen is not a mirror of the phone. The phone draws a small
launcher with one page per app that speaks the Light Car app protocol, and uses
the same UI model (`DriveUiState`) for the phone-side Compose screens and the
car canvas.

## Code map

### Tool (`tool/src/main/kotlin/dev/jbrio/lightcar/`)

| Path | Responsibility |
| --- | --- |
| `car/AaFrame.kt` | AA frame header/flags, FIRST/MIDDLE/LAST/BULK splitting, stream reader and per-channel reassembly |
| `car/Proto.kt` | Small hand-written protobuf reader/writer (the SDK dependency allowlist has no protobuf runtime) |
| `car/AaDefinitions.kt` | Channel ids, control/media/sensor/input ids, enums and discovery/media data models |
| `car/AaMessages.kt` | Control and per-channel message codecs; input and sensor codecs are delegated to the files below |
| `car/AaInputMessages.kt` | Input-channel codecs: key binding and touch/key event parsing |
| `car/AaSensorMessages.kt` | Sensor-channel codecs |
| `car/AaTls.kt` | TLS 1.2 `SSLEngine` server (phone) and client (tests/head unit), record buffering and PKCS#12 loading |
| `car/HeadUnitPinStore.kt` | Learned Wi-Fi head-unit certificate pins and the trust manager that enforces them |
| `car/AaTransport.kt` | `AaLink` interface and the TCP link on port `5277` |
| `car/UsbAaLink.kt` | `AaLink` over an open USB accessory connection |
| `car/HeadUnitScanner.kt` | Probes the phone's `/24` subnets for a head unit listening on TCP `5277` |
| `car/AaSession.kt` | Session lifecycle, framing/TLS loop, sends and public API over the collaborators below |
| `car/CarSessionState.kt` | Session state, log line and video frame models |
| `car/AaHandshakePolicy.kt` | Pre-TLS stale-frame limit, pre-handshake timeout and retryable failure rules |
| `car/AaTimeouts.kt` | Named session timeouts shared by session, handler, table and watchdog |
| `car/AaMessageHandler.kt` | Incoming control, input, sensor and media message decoding/routing |
| `car/AaChannelTable.kt` | Service-discovery channels, media config/start handshake, channel open responses and sensor requests |
| `car/AaAudioSender.kt` | Media audio pacing/conversion and timestamped audio DATA sends |
| `car/AaVideoPump.kt` | Video frame queue, codec config and ACK-paced DATA drain |
| `car/AaWatchdog.kt` | Ping keepalive and silence watchdog |
| `car/HeadUnitTouchMapper.kt` | Maps head-unit touch-panel coordinates into the scaled video frame |
| `car/ProjectionLayout.kt` | Calculates the visible content rectangle from the head unit's video config |
| `car/PhoneCertificate.kt` | Loads the bundled or imported phone certificate |
| `CarSessionController.kt` | Process-wide session owner, retry hook, UI state cleanup, touch/key dispatch and lifecycle |
| `CarVideoController.kt` | Projection video pipeline lifecycle and refresh token |
| `ProjectedAppRouter.kt` | Open app/map state, map stream start/stop, gestures and app commands |
| `CarLog.kt`, `CarLogRing.kt` | Shared live/persisted connection and diagnostic log |
| `SessionRetry.kt` | One-shot retry hook for a session that failed before the handshake |
| `UsbConnector.kt` | Serialized USB open/start/retry flow |
| `LightCarThreads.kt` | Named daemon thread factory and bounded stop policy |
| `apps/CarAppRegistry.kt` | Runtime discovery, binding, polling and commands for Light Car protocol apps |
| `UsbAutoConnect.kt` | Process-wide handler that opens a newly attached USB accessory and starts a session from any screen |
| `DriveUi.kt` | Shared UI model, projected metrics, hit zones and keyboard geometry |
| `DriveScreenLogic.kt` | Pure preview page, car-audio row, error and transport-control decisions |
| `ProjectedMapInput.kt` | Map pan/pinch/double-tap gesture recognition and visible map viewport calculation |
| `Components.kt` | Shared Light styles: screen scaffold, menu/info rows, primary action row and pager |
| `HomeScreen.kt` | Centered connection status and bottom bar for Wi-Fi, USB and Settings |
| `SetupScreen.kt` | First-run checklist with Wi-Fi/USB connection choices |
| `WifiScreen.kt` | Wireless-only settings: head unit address/port, scan and connect |
| `UsbScreen.kt` | USB-only accessory status and connect action |
| `DriveScreen.kt` | Projected app pages, scrollable session status and actions |
| `SettingsScreen.kt` | Settings list: Setup, Connection log, Certificate, About |
| `AboutScreen.kt`, `LogScreen.kt`, `CertificateScreen.kt` | Info, recent connection log and certificate management |
| `video/CarCanvasRenderer.kt` | Reusable bitmap/canvas/paint and page routing for the projected UI |
| `video/CarCanvasCache.kt` | Shared map, icon, text wrap/ellipsis, clock and speed caches and scratch buffers |
| `video/CarCanvasTextLayer.kt` | Header, launcher, app pages, progress and text helpers |
| `video/CarCanvasControlLayer.kt` | Bottom bars, controls and vector icons |
| `video/CarCanvasMapLayer.kt` | Navigation map, guidance glyph, speed pill, search keyboard and results |
| `video/H264Encoder.kt` | MediaCodec H.264 encoder fed with ARGB frames in the encoder's I420/NV12 layout; SPS/PPS cache and IDR config attachment |
| `video/AvcCodec.kt` | Narrow codec interface plus the production MediaCodec adapter, letting the encoder run under host tests |
| `video/H264AnnexB.kt` | AVCC-to-Annex-B conversion, SPS/PPS handling and IDR detection |
| `video/YuvConverter.kt` | ARGB to I420 and I420 to NV12/NV21 conversion |
| `video/VideoPipeline.kt` | Render → convert → encode loop that hands access units to the session |
| `ToolEntryPoint.kt` | SDK entry point: audio listener, capture guard, session cleanup hook and app registry startup |

### SDK fork (`sdk/client/` and `plugin/`)

| Path | Responsibility |
| --- | --- |
| `sdk/client/.../LightUsb.kt` | USB accessory permission and open wrapper available to tools |
| `sdk/client/.../LightUsbAttachActivity.kt`, `res/xml/accessory_filter.xml` | Receives `USB_ACCESSORY_ATTACHED` and brings the tool forward |
| `sdk/client/.../LightProjectionAudio.kt` | MediaProjection playback-capture service, foreground notification, phone volume mute/restore, diagnostics sink |
| `sdk/client/.../LightCallAudio.kt` | Routes active phone calls to the loudspeaker while projecting, with diagnostics sink |
| `sdk/client/.../LightPushManager.kt` | Persists UnifiedPush endpoint, registration date and public key set (pubKey/auth) in DataStore |
| `sdk/client/.../car/LightCarProtocol.kt` | Wire constants and `LightCarAppState` |
| `sdk/client/.../car/LightCarAppService.kt` | Exported bound service, `LightCarAppHandler` and registry |
| `sdk/client/.../car/LightCarApps.kt` | Host-side discovery, binding, state polling, commands and rebind handling |
| `sdk/client/.../audio/LightAudio.kt` | Headless `Context.lightAudio()` factory used by apps without an open Activity |
| `plugin/.../LightToolMetadata.kt`, `ManifestGenerator.kt` | `light-car` capability, `lightCarKind` and generated exported service |

## Session lifecycle

`CarSessionController` owns one `AaSession` at a time. `AaSession` exposes
`StateFlow<CarSessionState>` and `StateFlow<List<CarLogLine>>`:

```
Idle -> Connecting -> Handshaking -> Discovering -> ConnectingChannels -> Projecting
                                  \-> Connected (no supported channels)
any state -> Stopped | Failed
```

`AaSession` notes:

- Version requests are answered with `1.7` for head units up to 1.7, and `6.2`
  for newer ones.
- Frames are capped at the official 16128-byte size (16091 plaintext bytes
  after TLS overhead). Reassembly is per channel, validates the declared total
  size against the frames, and rejects one logical message above 4 MiB.
- TLS is pinned to 1.2, requests the head unit's certificate and runs as a
  server inside `SSL_HANDSHAKE` control messages.
- The media handshake is `SETUP -> CONFIG -> START`, followed by a video focus
  request. SPS/PPS are sent in `CODEC_CONFIG`; `DATA` is paced by ACK counts.
- A watchdog pings on Wi-Fi and stops the session when the head unit goes
  silent. On USB the phone answers the head unit's pings instead.
- Writes from the reader thread, watchdog, video thread and audio thread are
  serialized by a send lock. A failed write ends the session instead of leaving
  it stuck until the watchdog fires.

### Pre-TLS links

`AaHandshakePolicy` owns the rules between opening a link and the head unit's
TLS handshake:

- Encrypted frames can arrive before TLS from an earlier accessory session.
  They are skipped with one warning up to 16 frames; past that the link is
  treated as stale.
- If the head unit does not send its version request within 8 seconds, the
  link is treated as silent.
- Both failures are retryable. A TLS error or a disconnected accessory is not.

`UsbAutoConnect` serializes accessory opens with a mutex and waits up to two
seconds for the previous session's reader to exit before opening the next
accessory. A retryable failure closes the accessory, waits one second, reopens
it once, and never arms another retry. `SessionRetry` holds that one-shot hook
for the current session only, so a stale session cannot fire a newer retry and
a disconnect clears it.

### Locking and shared state

`AaSession` is driven by the reader loop, the video thread, the audio capture
thread, the controller, and the ping watchdog. Lock order is:

```
audioConvertLock -> mediaLock -> sendLock
```

- `audioConvertLock` (in `AaAudioSender`) guards the media PCM pacer, converter,
  and converter cache.
- `mediaLock` (in `AaChannelTable`) guards `mediaChannels`, the video queue and
  its ACK window, channel config, and `videoChannel`.
- `sendLock` (in `AaSession`) serializes frame writes and TLS record order.
- `lifecycleLock` and `resourceLock` are leaf locks: no other lock is taken
  while either is held.
- `channels` is a `ConcurrentHashMap`; scalar channel IDs read across threads
  (`mediaAudioChannelId`, `mediaAudioConfig`, `videoChannel`, `inputChannelId`,
  `sensorChannelId`) are volatile.

On disconnect — by button, leaving the Drive screen, USB unplug or a dead link
— the controller:

- stops the session and releases the link/TLS resources from any thread,
- cancels the per-session state/log collectors,
- sends `project_stop` to an open navigation app and `pause` to playing media
  apps,
- clears the open app, library and navigation sub-page state,
- calls the SDK to stop playback capture, which restores the phone's media
  volume.

Sessions that end on their own go through the same cleanup path, so a
background link loss does not leave capture running or the UI stuck on an old
page.

### Connection log

`CarLog` owns the shared log. It keeps the latest 200 lines in a fixed-size
ring for the UI, mirrors them to logcat, and writes them through one
background thread to `files/connection.log` (capped at 512 KB). Session lines
and non-session diagnostics (USB open failures, playback capture and phone
volume restore failures, call-routing failures, failed app or map commands)
use the same path, so a bug report shows them without a logcat capture.

`files/connection.log` persists session lifecycle, protocol negotiation,
channel configuration, TLS and certificate details, and errors. Touch
coordinates, key presses, pings, per-frame acknowledgements and audio chunks
are not written to it; debug builds log touch actions to logcat from the
controller instead.

## Transport and authentication

- **Wi-Fi:** TCP to the head unit or wireless adapter on port `5277`. On the
  first connection to a host:port, Light Car accepts the head unit's TLS
  certificate and saves its SHA-256 fingerprint in `files/headunit-pins.txt`.
  Later connections to that address must present the same certificate or the
  TLS handshake is rejected. A head unit that presents no certificate still
  connects, but the session log warns that its identity is not pinned. Pins can
  be cleared from **Settings → Certificate**.
- **USB:** the phone is an Android Open Accessory; the car is the USB host.
  `LightUsb` requests permission and opens the accessory, then `UsbAaLink`
  exposes it as a stream. `UsbAaLink` buffers reads to at least one bulk
  transfer (64 KB) to avoid losing the tail of USB packets. USB relies on the
  cable as its trust boundary and does not pin the head unit certificate.
- **Backups:** Light Car opts out of Android backup and device-to-device
  transfer (`allowBackup = false` in `lighttool.toml`) so the imported
  certificate, its password, Wi-Fi pins and connection log do not leave the
  phone.
- **Certificate:** the bundled certificate is self-signed and works with open
  head units and some cars. Most factory cars validate the phone certificate
  against Google's Automotive Link root, so the tool can import a PKCS#12 file
  (`files/phone-cert.p12` with `files/phone-cert.password`). The Certificate
  screen can download one from the community certificate repository after
  checking Google's CA, with a note about its terms of use.

## Video and UI

The phone and car screens share `DriveUiState`:

- **Launcher:** centered clock, `Apps` heading with connection/count and plain
  rows with kind icon, mixed-case name, one-line status/now-playing summary
  and chevron.
- **Media:** now-playing page with large mixed-case title, artist/album,
  status and a timeline anchored just above the transport bar (with a playhead
  dot and hour-aware times when an episode runs past an hour), plus a five-zone
  bar: `BACK`, `PREV`, a filled primary `PLAY/PAUSE` button, `NEXT`,
  `LIBRARY/PLAYER`. Empty and starting pages use the app's own name. The
  library page lists up to the visible rows of the app's items with the active
  row highlighted; tapping a row sends `play_item`.
- **Navigation:** full-bleed app-supplied JPEG map with a soft top scrim,
  centered clock, large turn glyph/instruction/detail, attribution and speed
  pill, plus a four-zone bar (`BACK`, `SEARCH`, a filled primary `START/STOP`,
  `NEXT`); an on-car address search page with a QWERTY keyboard (number row
  plus staggered letter rows on rounded keycaps) and a results page whose rows
  select a destination. Drags, pinch and double-tap send map commands, and the
  visible viewport is calculated from the projection layout. Map frames are
  capped at 512 KiB before being placed in a Binder reply; an oversized frame
  is dropped and reported through the app state's error line.
- **Other apps:** title, subtitle and status text with a Back control.

Everything is drawn inside the content rectangle from the head unit's selected
video configuration (margins and insets are excluded). `ProjectedMetrics` and
`NavLayout` are shared by the canvas renderer and touch hit-testing. Touch
coordinates first go through `HeadUnitTouchMapper` to convert the head unit's
touch panel coordinates into video frame coordinates.

`CarSessionController` owns the video pipeline for the duration of a projection
session, not for the lifetime of a screen, so moving to Setup, Settings or the
log does not freeze the car display. The pipeline redraws when `DriveUiState`
or the clock minute changes, or when a video refresh is requested (video
start, focus regain, encoder restart), so identical frames are not converted
and encoded every tick. ARGB pixels are converted with integer
BT.601 math directly into the encoder's layout using one reusable YUV buffer. `project_start` is sent only while the map
page is visible and retried as the app becomes bound and ready; leaving the map
page sends `project_stop`. Map-frame decode failures drop the cached frame,
and renderer or encoder errors fall back to a safe frame and recreate the
encoder instead of ending projection. Pipeline errors are kept in
`DriveUiState.videoError` and shown on the Session page. `DriveScreen` mirrors
the shared UI state and requests car-audio consent when projection starts.

The encoder input path stays on the reusable ARGB→YUV `ByteArray` copied into
MediaCodec's input `ByteBuffer`. Writing directly into `getInputImage()` planes
or using an input surface would remove that copy, but it needs plane-layout
validation across encoders and a VW regression pass, so it is not enabled yet.
The phone map preview decodes on `Dispatchers.Default` with a long-side cap of
720 px; `produceState` keyed by revision cancels the previous decode when a new
frame arrives. Skipping decode while the phone screen is off or the app is
paused is blocked by the Light SDK (no lifecycle owner/screen-state API).

## Car audio

`LightProjectionAudioService` captures phone media playback with Android's
`MediaProjection` playback capture at 48 kHz stereo 16-bit. The captured PCM
is passed to `AaSession.sendMediaAudioPcm`, which sends timestamped Android Auto
audio `DATA` frames on the media audio channel, paced by the head unit's ACK
window. Navigation guidance uses media speech on the phone side, so spoken
prompts mix into the same captured stream and are converted if the head unit's
audio config differs. Short system sounds use the first available system,
guidance or media stream and are converted to its PCM format.

Capture needs `RECORD_AUDIO` and screen-capture consent once per projection
session. While capture is active the service saves the phone's media volume and
mutes `STREAM_MUSIC`. Playback capture taps the app mix before volume is
applied, so the car keeps playing while the phone goes quiet. On stop the
saved volume is restored; it is also restored on the next service start if the
process was killed while muted. A manual volume change by the user wins.

The capture service checks a predicate supplied by `ToolEntryPoint`: capture is
only allowed while the session is actually projecting. This closes the race
where the user accepts the capture prompt after disconnecting. The listener
drops audio when there is no active session.

`CarAudioTuning` keeps the 48 kHz stereo passthrough path with no silence gate
and 20 ms DATA messages by default. A silence gate and optional 40 ms packing
are implemented in `CarAudioPacer` behind that switch; they stay off until
verified on the VW head unit. The media audio sender reuses one payload-free
buffer per message and resolves the media-audio channel once per session.

## Light Car app protocol

Light Car does not bundle third-party apps. `CarAppRegistry` is started in
`ToolEntryPoint.onToolCreate` and therefore runs whenever the Light Car process
is alive, even if no screen is open. It:

- queries the package manager for exported services with
  `dev.jbrio.lightcar.action.APP` and protocol version `1` (the SDK client
  manifest declares the matching `<queries>` intent),
- binds each app with a Messenger client and polls each tool at its own
  cadence (140 ms for an active map, 500 ms for media while projecting,
  1.5 s for other tools and when idle),
- rescans installed apps every 5 s, so apps installed later appear and removed
  apps unbind automatically, and
- republishes a sorted list of `ProjectedApp` snapshots to the controller.

The SDK client handles reconnect attempts if an app's service process dies.
See [LIGHT_CAR_APP_PROTOCOL.md](LIGHT_CAR_APP_PROTOCOL.md) and
[INTEGRATING_LIGHT_CAR_APPS.md](INTEGRATING_LIGHT_CAR_APPS.md) for the wire
contract and developer steps.

## UI organisation

- **Home** is one centered status view: Wi-Fi/connection icon, state headline
  (with an arrow to the Drive screen when a session is active), and one detail
  line. Its three-icon bottom bar opens **Wi-Fi**, **USB** and **Settings**.
- **Settings** lists Setup, Connection log, Certificate and About.
- **Setup** opens once on a fresh install with live Apps, Connection and Audio
  rows. Its bottom bar offers **Wi-Fi** and **USB** (or **Open Drive** if a
  session is already active). Back returns to Home. Completing or dismissing it
  records `setup_version` in DataStore, and the screen stays available from
  Settings.
- **Wi-Fi** is wireless-only: head unit address, port, local address, network
  scan and Connect. **USB** is USB-only: accessory status and Connect. Plugging
  a USB accessory in from any screen still auto-connects and opens Drive.
- **Drive** has two pages: the projected app preview (scrollable launcher and
  library, navigation preview) and a Session page with status, the car-audio
  state, test chime, Connect/Disconnect and the connection log. Audio consent
  is requested when projection starts, not every time the page is shown.
- **Certificate** and **Log** are single-purpose pages; the log keeps only the
  most recent lines.

## Further reading

- [Testing and troubleshooting](TESTING.md)
- [Light Car app protocol v1](LIGHT_CAR_APP_PROTOCOL.md)
- [Integrating an app with Light Car](INTEGRATING_LIGHT_CAR_APPS.md)
- [Android Auto research notes](ANDROID_AUTO_RESEARCH.md)
