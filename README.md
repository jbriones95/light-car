# Light Car

Light Car turns a **Light Phone III** into the phone side of Android Auto. It
projects a quiet, Light-style driving screen to a car head unit and takes touch
and steering-wheel input back, over a USB cable or Wi-Fi.

It is built as a [Light SDK](https://github.com/lightphone/light-sdk) tool. The
Light Car tool lives in `tool/`, with small additions to the SDK in
`plugin/` and `sdk/client/` to support USB accessories, car audio capture and
the Light Car app protocol.

> Light Car is an independent project, not affiliated with Google or Light
> Phone. Android Auto is a trademark of Google LLC.

## What it does

- Projects a small launcher and app pages to an Android Auto head unit.
- Finds installed apps that implement the **Light Car app protocol** at runtime.
  Nothing is bundled inside Light Car: install an app such as Amp and it shows
  up automatically, including while Light Car is already running in the
  background.
- Handles media pages with transport controls and a tappable library, and
  navigation pages with a live map, address search and turn guidance.
- Plays phone media through the car speakers using Android's playback capture.
  The phone's media volume is muted while projecting and restored on
  disconnect.
- Sends the UI inside the head unit's visible content area, so margins on
  cars with wide dash screens are respected.

The first launch opens a short setup screen showing app, connection and audio
status. It can be reopened later from **Settings → Setup**.

New to Light Car? The [easy guide](docs/USER_GUIDE.md) walks through
installing, connecting and everyday use without the technical details.

Confirmed working cars are listed in [Confirmed cars](docs/COMPATIBILITY.md).

## Download

The latest APK is attached to the [Releases](https://github.com/jbriones95/light-car/releases/latest)
page. Release builds are signed by the GitHub Actions release workflow with the
project's release key held in repository secrets. If the phone already has a
differently signed copy of Light Car, uninstall it before installing a release
built with a different key.

## Quick start

1. Install Light Car and at least one compatible app on the phone. Amp is the
   media app today.
2. On the Light Car home screen, tap the connection you want:
   - **USB:** plug the phone into the car's Android Auto USB port. Light Car
     opens it automatically; you can also tap **USB** on Home and then
     **CONNECT**. Accept the accessory prompt if one appears.
   - **Wi-Fi:** join the head unit's Wi-Fi network (or a wireless Android Auto
     adapter), tap **Wi-Fi** on Home, find or enter the head unit address, and
     tap **CONNECT**. The default port is `5277`.
3. The first time projection starts, allow microphone access and Android's
   screen-capture prompt. Light Car needs these to send playback audio to the
   car.
4. On the car screen, pick an app from the launcher and use its on-screen or
   steering-wheel controls.
5. Tap **END** on the phone's Drive screen, or leave the Drive screen, to
   disconnect. Navigation projection stops and playing media apps are paused
   so sound does not jump back to the phone speaker.

## Transports

- **USB accessory (wired):** the phone acts as the Android Open Accessory and
  the car is the USB host. `LightUsb` in `sdk/client` handles the accessory
  permission and open call.
- **Wi-Fi (wireless):** a direct TCP connection to a head unit or wireless
  Android Auto adapter on port `5277`.

For a car with only wired Android Auto, a wireless adapter (including the
open-source [WirelessAndroidAutoDongle](https://github.com/nisargjhaveri/WirelessAndroidAutoDongle))
can bridge the phone to the car.

Bluetooth discovery and pairing are not exposed by the Light SDK, and Light
Car cannot mirror other LightOS apps. It projects its own interface, built
around apps that support the Light Car protocol.

## Project layout

- `tool/` — the Light Car tool
  - `src/main/kotlin/dev/jbrio/lightcar/` — UI screens, session controller and
    app registry
    - `car/` — Android Auto protocol core (framing, protobuf, TLS, session)
    - `video/` — canvas renderer, YUV conversion, H.264 encoding and pipeline
    - `apps/` — protocol app discovery, binding and polling
  - `src/test/kotlin/` — unit tests, including loopback sessions over TCP and
    USB
  - `lighttool.toml` — tool metadata (`dev.jbrio.lightcar`)
- `sdk/client/`, `sdk/ui/`, `sdk/shared/` — the Light SDK modules needed by
  the tool. `sdk/client` includes the USB accessory wrapper, playback audio
  capture service and Light Car app protocol host/service
- `sdk/keys/` — the public Light SDK debug keystore used for local builds
- `plugin/` — Gradle plugin and manifest generator, including the optional
  `light-car` tool capability
- `lint-rules/` — SDK lint checks used by `sdk/client`
- `docs/` — installing, architecture, testing, protocol and research notes

## Build and test

You need JDK 17 or 21 and Android SDK 36. Point Gradle at the SDK with either
`ANDROID_HOME` or a `local.properties` file containing `sdk.dir=...`.

On Windows:

```powershell
.\gradlew.bat :tool:testDebugUnitTest
.\gradlew.bat :tool:assembleDebug
```

On Linux or macOS, use `./gradlew` instead.

The debug APK is written to `tool/build/outputs/apk/debug/tool-debug.apk`. To
install it on a connected phone:

```powershell
adb install -r tool\build\outputs\apk\debug\tool-debug.apk
```

See [docs/INSTALLING.md](docs/INSTALLING.md) for installing through the LightOS
Tool Manager or uploading from Gradle.

## App protocol

Any installed Light tool can appear on the projected launcher by declaring the
`light-car` capability in its `lighttool.toml`, picking a kind (`MEDIA`,
`NAVIGATION` or `OTHER`) and registering a `LightCarAppHandler`. Light Car
discovers the app's exported service, polls its state and sends commands over
Messenger; the SDK handles the Android service and manifest details.

See [Integrating an app with Light Car](docs/INTEGRATING_LIGHT_CAR_APPS.md)
for the developer guide and [Light Car app protocol v1](docs/LIGHT_CAR_APP_PROTOCOL.md)
for the wire contract.

## Known limitations

Light Car has been tested on a Light Phone III with a Volkswagen MIB3 head unit
over USB. Other cars may behave differently, especially around certificate
checks and media timing.

- Most factory head units expect a Google-issued certificate. Light Car ships
  with a self-signed one for open head units and some cars. If your car refuses
  the connection, import a Google-signed PKCS#12 from **Settings → Certificate**.
- Wireless projection uses TCP port 5277 and is covered by loopback tests; it
  has not been verified against a wireless head unit or adapter here yet.
  Light Car learns and pins a Wi-Fi head unit certificate after the first
  connection, but the first connection is unverified and a head unit that
  presents no certificate stays unpinned.
- The app protocol is unauthenticated and intended for local, trusted Light
  tools. Any app on the phone can bind to a protocol service.
- Only apps that implement the Light Car protocol appear in the projected
  launcher.
- Mobile data, calls and notifications are not projected.

## Development credentials

Nothing in this repository is a personal secret. Local development builds are
signed with the public Light SDK debug keystore in `sdk/keys/` (password
`android`), and the bundled `tool/src/main/assets/lightcar-tls.p12` is a
self-signed development certificate for open head units. Do not reuse either
for a production release. Published releases are signed by the GitHub Actions
release workflow using the private keystore stored in repository secrets. Any
imported Google-signed certificate you add under `files/phone-cert.p12` on the
phone stays on the phone and is not part of this repo.

## Credits and license

Light Car is built on the Light SDK (MIT, see `LICENSE`) and is released under
GPL-3.0 (see `tool/LICENSE`). Its Android Auto implementation was written from
the protocol documentation and reference projects listed in `NOTICE`, without
copying AASDK or OpenAuto source into the app:

- [AASDK](https://github.com/f1xpl/aasdk) and
  [OpenAuto](https://github.com/f1xpl/openauto) — head-unit reference
- [AARE](https://github.com/prototux/AARE) — phone-side reference
- [WirelessAndroidAutoDongle](https://github.com/nisargjhaveri/WirelessAndroidAutoDongle)
  — wireless adapter bridge

More detail is in [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md),
[docs/TESTING.md](docs/TESTING.md) and
[docs/ANDROID_AUTO_RESEARCH.md](docs/ANDROID_AUTO_RESEARCH.md).
