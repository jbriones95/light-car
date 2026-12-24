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
| `car/AaMessages.kt` | Message ids, enums and codecs for discovery, control, media, input and sensors |
| `car/AaTls.kt` | TLS 1.2 `SSLEngine` server (phone) and client (tests/head unit), record buffering and PKCS#12 loading |
| `car/AaTransport.kt` | `AaLink` interface and the TCP link on port `5277` |
| `car/UsbAaLink.kt` | `AaLink` over an open USB accessory connection |
| `car/HeadUnitScanner.kt` | Probes the phone's `/24` subnets for a head unit listening on TCP `5277` |
| `car/AaSession.kt` | Session state machine: version, TLS, auth, discovery, channel setup, media streaming, input, keepalive |
| `car/HeadUnitTouchMapper.kt` | Maps head-unit touch-panel coordinates into the scaled video frame |
| `car/ProjectionLayout.kt` | Calculates the visible content rectangle from the head unit's video config |
| `car/PhoneCertificate.kt` | Loads the bundled or imported phone certificate |
| `CarSessionController.kt` | Process-wide session owner, UI state cleanup, touch/key dispatch and app navigation state |
| `apps/CarAppRegistry.kt` | Runtime discovery, binding, polling and commands for Light Car protocol apps |
| `DriveUi.kt` | Shared UI model, projected metrics, hit zones and keyboard geometry |
| `ProjectedMapInput.kt` | Map pan/pinch/double-tap gesture recognition and visible map viewport calculation |
| `Components.kt` | Shared Light styles: screen scaffold, menu rows, section labels, primary action row and pager |
| `HomeScreen.kt` | Status, primary action and navigation hub |
| `SetupScreen.kt` | Compact first-run status screen for apps, connection and audio |
| `ConnectScreen.kt` | USB and wireless connection options, certificate entry and Bluetooth settings |
| `DriveScreen.kt` | Projected app pages, session controls and video pipeline lifetime |
| `AboutScreen.kt`, `LogScreen.kt`, `CertificateScreen.kt` | Info, persisted connection log and certificate management |
| `video/CarCanvasRenderer.kt` | Draws the projected launcher, media, library, navigation and other-app pages |
| `video/H264Encoder.kt` | MediaCodec H.264 encoder fed with I420 frames |
| `video/H264AnnexB.kt` | AVCC-to-Annex-B conversion, SPS/PPS handling and IDR detection |
| `video/YuvConverter.kt` | ARGB to I420 and I420 to NV12/NV21 conversion |
| `video/VideoPipeline.kt` | Render → convert → encode loop that hands access units to the session |
| `ToolEntryPoint.kt` | SDK entry point: audio listener, capture guard, session cleanup hook and app registry startup |

### SDK fork (`sdk/client/` and `plugin/`)

| Path | Responsibility |
| --- | --- |
| `sdk/client/.../LightUsb.kt` | USB accessory permission and open wrapper available to tools |
| `sdk/client/.../LightUsbAttachActivity.kt`, `res/xml/accessory_filter.xml` | Receives `USB_ACCESSORY_ATTACHED` and brings the tool forward |
| `sdk/client/.../LightProjectionAudio.kt` | MediaProjection playback-capture service, foreground notification, phone volume mute/restore |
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
  after TLS overhead).
- TLS is pinned to 1.2, requests the head unit's certificate and runs as a
  server inside `SSL_HANDSHAKE` control messages.
- The media handshake is `SETUP -> CONFIG -> START`, followed by a video focus
  request. SPS/PPS are sent in `CODEC_CONFIG`; `DATA` is paced by ACK counts.
- A watchdog pings on Wi-Fi and stops the session when the head unit goes
  silent. On USB the phone answers the head unit's pings instead.
- Writes from the reader thread, watchdog, video thread and audio thread are
  serialized by a send lock. A failed write ends the session instead of leaving
  it stuck until the watchdog fires.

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

## Transport and authentication

- **USB:** the phone is an Android Open Accessory; the car is the USB host.
  `LightUsb` requests permission and opens the accessory, then `UsbAaLink`
  exposes it as a stream. `UsbAaLink` buffers reads to at least one bulk
  transfer (64 KB) to avoid losing the tail of USB packets.
- **Wi-Fi:** TCP to the head unit or wireless adapter on port `5277`.
- **Certificate:** the bundled certificate is self-signed and works with open
  head units and some cars. Most factory cars validate the phone certificate
  against Google's Automotive Link root, so the tool can import a PKCS#12 file
  (`files/phone-cert.p12` with `files/phone-cert.password`). The Certificate
  screen can download one from the community certificate repository after
  checking Google's CA, with a note about its terms of use.

## Video and UI

The phone and car screens share `DriveUiState`:

- **Launcher:** discovered apps with their kind icon, label and a one-line
  status/now-playing summary.
- **Media:** now-playing page with title, artist/album, progress, and a
  five-zone bar: `BACK`, `PREV`, `PLAY/PAUSE`, `NEXT`, `LIBRARY/PLAYER`.
  The library page lists up to the visible rows of the app's items; tapping a
  row sends `play_item`.
- **Navigation:** map page with an app-supplied JPEG background, guidance band
  and a four-zone bar (`BACK`, `SEARCH`, `START/STOP`, `NEXT`); an on-car
  address keyboard page; and a results page whose rows select a destination.
  Drags, pinch and double-tap send map commands, and the visible viewport is
  calculated from the projection layout.
- **Other apps:** title, subtitle and status text with a Back control.

Everything is drawn inside the content rectangle from the head unit's selected
video configuration (margins and insets are excluded). `ProjectedMetrics` and
`NavLayout` are shared by the canvas renderer and touch hit-testing. Touch
coordinates first go through `HeadUnitTouchMapper` to convert the head unit's
touch panel coordinates into video frame coordinates.

The video pipeline runs on its own thread: Canvas render → YUV conversion →
`MediaCodec` H.264 → `AaSession.offerVideoFrame`. Stopping the pipeline
interrupts and joins it off the main thread; expected disconnect exceptions are
not shown as errors.

## Car audio

`LightProjectionAudioService` captures phone media playback with Android's
`MediaProjection` playback capture at 48 kHz stereo 16-bit. The captured PCM
is passed to `AaSession.sendMediaAudioPcm`, which sends timestamped Android Auto
audio `DATA` frames on the media audio channel, paced by the head unit's ACK
window.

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

## Light Car app protocol

Light Car does not bundle third-party apps. `CarAppRegistry` is started in
`ToolEntryPoint.onToolCreate` and therefore runs whenever the Light Car process
is alive, even if no screen is open. It:

- queries the package manager for exported services with
  `dev.jbrio.lightcar.action.APP` and protocol version `1` (the SDK client
  manifest declares the matching `<queries>` intent),
- binds each app with a Messenger client and polls state every 500 ms
  (140 ms while the interactive map page is visible),
- rescans installed apps every 5 s, so apps installed later appear and removed
  apps unbind automatically, and
- republishes a sorted list of `ProjectedApp` snapshots to the controller.

The SDK client handles reconnect attempts if an app's service process dies.
See [LIGHT_CAR_APP_PROTOCOL.md](LIGHT_CAR_APP_PROTOCOL.md) and
[INTEGRATING_LIGHT_CAR_APPS.md](INTEGRATING_LIGHT_CAR_APPS.md) for the wire
contract and developer steps.

## UI organisation

- **Home** shows the current connection state (or app readiness), one primary
  action (Connect or Open drive screen), and three rows: Setup, Connection log
  and About.
- **Setup** is a single compact screen shown once on a fresh install. It shows
  live Apps, Connection and Audio rows with a Done action. Its
  `setup_version` is stored in DataStore; finishing records the current
  version, and the screen stays available from Home.
- **Connect** lists USB first, then wireless address fields and network scan,
  then Certificate and Bluetooth. After a successful connection attempt it
  opens the Drive screen; it does not bounce back when you return to it after
  disconnecting.
- **Drive** has two pages: the projected app view/launcher and a session page
  with chime, car-audio status, Disconnect and the connection log. Leaving the
  Drive screen with a live session disconnects cleanly.

## Further reading

- [Testing and troubleshooting](TESTING.md)
- [Light Car app protocol v1](LIGHT_CAR_APP_PROTOCOL.md)
- [Integrating an app with Light Car](INTEGRATING_LIGHT_CAR_APPS.md)
- [Android Auto research notes](ANDROID_AUTO_RESEARCH.md)
