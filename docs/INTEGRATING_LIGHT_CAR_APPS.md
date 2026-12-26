# Integrating an app with Light Car

Light Car can show any installed Light tool on its projected car screen. Your
app opts in through the **Light Car app protocol v1**; Light Car discovers it
at runtime and talks to its exported service. You do not edit Light Car or
bundle your app inside it.

## Files in this repository

| File | Role |
| --- | --- |
| `sdk/client/src/main/kotlin/com/thelightphone/sdk/car/LightCarProtocol.kt` | Wire constants and `LightCarAppState` |
| `sdk/client/src/main/kotlin/com/thelightphone/sdk/car/LightCarAppService.kt` | Exported service, `LightCarAppHandler`, `LightCarAppRegistry` |
| `sdk/client/src/main/kotlin/com/thelightphone/sdk/car/LightCarApps.kt` | Host side used by Light Car: discovery, binding, polling, commands |
| `plugin/src/main/kotlin/com/thelightphone/plugin/LightToolMetadata.kt` and `ManifestGenerator.kt` | `light-car` capability and generated manifest entry |
| `docs/LIGHT_CAR_APP_PROTOCOL.md` | Full wire contract |

If your Light SDK checkout does not have the capability yet, copy these SDK
files and the plugin changes from this repository.

## 1. Declare the capability

In `tool/lighttool.toml`:

```toml
capabilities = ["light-car"]   # keep your existing capabilities too
lightCarKind = "MEDIA"         # MEDIA, NAVIGATION or OTHER
```

- **MEDIA:** now-playing page, transport controls and a tappable library.
- **NAVIGATION:** map page with guidance band, search keyboard and results.
- **OTHER:** simple app page with a title, text and a Back control.

No custom `AndroidManifest.xml` is needed. The SDK plugin generates:

```xml
<service android:name="com.thelightphone.sdk.car.LightCarAppService"
         android:exported="true">
    <intent-filter>
        <action android:name="dev.jbrio.lightcar.action.APP" />
    </intent-filter>
    <meta-data android:name="dev.jbrio.lightcar.protocol" android:value="1" />
    <meta-data android:name="dev.jbrio.lightcar.kind" android:value="MEDIA" />
</service>
```

## 2. Implement a handler

Create one object implementing `LightCarAppHandler`. Its methods run on the
main thread in your app's process.

```kotlin
package com.example.mymusic

import com.thelightphone.sdk.car.LightCarAppHandler
import com.thelightphone.sdk.car.LightCarAppState
import com.thelightphone.sdk.car.LightCarProtocol

object MyLightCarApp : LightCarAppHandler {
    override fun onServiceCreated() {
        // Light Car just bound to your service. Prefer starting headless
        // playback here so the service can work without an open Activity.
        ensurePlaybackReady()
    }

    override fun state(): LightCarAppState {
        val playback = MyPlayback
        val current = playback.currentTrack
        val tracks = playback.library.take(MAX_ITEMS)
        return LightCarAppState(
            ready = playback.ready,
            status = playback.statusLabel,
            title = current?.title.orEmpty(),
            subtitle = current?.artist.orEmpty(),
            album = current?.album.orEmpty(),
            playing = playback.isPlaying,
            buffering = playback.isBuffering,
            hasQueue = current != null,
            positionMs = playback.positionMs,
            durationMs = current?.durationMs ?: 0L,
            itemIds = tracks.map { it.id },
            itemTitles = tracks.map { it.title },
            itemSubtitles = tracks.map { it.artist },
            activeItem = tracks.indexOfFirst { it.id == current?.id },
            shuffle = playback.shuffle,
            // Optional category icon. Use ICON_PODCAST, ICON_AUDIOBOOK, ICON_MAP or ICON_APP.
            // Music is the default for media tools.
            icon = LightCarProtocol.ICON_PODCAST,
        )
    }

    override fun onCommand(command: String, itemIndex: Int) {
        when (command) {
            LightCarProtocol.CMD_TOGGLE -> MyPlayback.togglePlayPause()
            LightCarProtocol.CMD_PLAY -> if (!MyPlayback.isPlaying) MyPlayback.togglePlayPause()
            LightCarProtocol.CMD_PAUSE -> if (MyPlayback.isPlaying) MyPlayback.togglePlayPause()
            LightCarProtocol.CMD_NEXT -> MyPlayback.next()
            LightCarProtocol.CMD_PREVIOUS -> MyPlayback.previous()
            LightCarProtocol.CMD_PLAY_ITEM -> {
                val tracks = MyPlayback.library.take(MAX_ITEMS)
                if (itemIndex in tracks.indices) MyPlayback.play(tracks, itemIndex)
            }
            LightCarProtocol.CMD_SHUFFLE -> MyPlayback.toggleShuffle()
        }
    }

    private const val MAX_ITEMS = 8
}
```

Keep the handler predictable:

- `state()` must be fast and non-blocking. Light Car polls it every 500 ms,
  and faster while an interactive map page is visible.
- Return current state from `state()`; there is no push channel. `ready = false`
  is fine while your app starts up.
- Keep `itemIds`, `itemTitles` and `itemSubtitles` the same length. Indices in
  `play_item` and `select_result` refer to the list you last advertised.
- Keep the item list stable between `state()` and `onCommand()`.

## 3. Register when the process starts

Register before Light Car binds. The entry point runs synchronously when the
SDK starts your application:

```kotlin
@EntryPoint
object ToolEntryPoint : LightEntryPoint {
    init { LightCarAppRegistry.register(MyLightCarApp) }

    override suspend fun onToolCreate(serverData: StateFlow<LightServerData?>) {
        // normal tool setup
    }
}
```

Light Car starts its own discovery as soon as its process starts and rescans
every 5 seconds while running. An installed app does not need Light Car to be
reopened or restarted.

## 4. Headless playback (music apps)

Light Car may bind your service with no Activity in your process. If you use
the Light SDK's detached `LightAudio` player:

1. Add `"detached-audio"` to `capabilities` in `lighttool.toml`. This brings in
   the foreground-service permissions and `MediaSessionService`.
2. Support booting with and without an Activity:

```kotlin
private var headlessAudio: com.thelightphone.sdk.audio.LightAudio? = null

fun boot(sealedActivity: SealedLightActivity, context: SealedLightContext) {
    vibrator = sealedActivity.vibrator
    bootCore(context, DefaultLightAudio(sealedActivity))
}

fun ensureHeadless(): Boolean {
    val app = com.thelightphone.sdk.LightSdkApplication.appContext
    val audio = headlessAudio ?: app.lightAudio().also { headlessAudio = it }
    if (!coreReady) bootCore(SealedLightContext(app), audio)
    else playback.attachIfDetached(audio)
    return coreReady
}
```

Call `ensureHeadless()` from `onServiceCreated()`. `Context.lightAudio()` comes
from `com.thelightphone.sdk.audio.lightAudio` and creates a detached player
without an Activity. When the Activity closes, hand playback back to the
headless handle if Light Car is still bound.

## 5. Navigation apps

A navigation app keeps guidance state in memory and does not need audio. In
`state()`:

- `title`: next maneuver or destination.
- `subtitle`: distance or detail for the next maneuver.
- `album`: ETA or remaining distance; it is shown as a secondary line.
- `status`: `Navigating`, `Ready`, `No route`, etc.
- `playing`: `true` while guidance is active, so the center control reads
  `STOP`.
- `mapImage`, `mapRevision`, `mapMime`: a small JPEG of the map whenever it
  changes. Around 800x450 at a few frames per second stays comfortably under
  Binder limits; frames above 512 KiB are dropped by the SDK and reported in
  `error`. Reuse the byte array while `mapRevision` is unchanged.
- `speedMps` and `speedLimitMps` (optional): drive the speed and limit pills on
  the map.

Handle these commands:

- `project_start` / `project_stop`: the car map page opened or closed. Start or
  stop rendering frames; keep the map engine alive while guidance is running.
- `search` with `text`, and `select_result` with `item_index`. Return up to
  about 8 results in `itemIds` / `itemTitles` / `itemSubtitles`.
- `toggle` / `play` / `pause` to start or stop guidance, and `next` /
  `previous` to move through recent destinations.
- `map_scroll`, `map_scale`, `map_locate` and `map_viewport` for pan, pinch,
  double-tap recenter and the visible rectangle. The `LightCarAppHandler`
  provides `onMapScroll`, `onMapScale`, `onMapLocate` and `onMapViewport`.

The complete working example is the Light Organic Maps tool
(`dev.jbrio.lightmaps`), which runs an off-screen Organic Maps engine and
forwards the gesture commands to it.

## 6. What Light Car renders

| Page | Content |
| --- | --- |
| Launcher | Centered clock, `Apps` heading with connection and app count, and one row per app: kind icon, name, status/now-playing summary and chevron |
| Media now playing | Title, artist/album, status, progress bar and `BACK / PREV / PLAY-PAUSE / NEXT / LIBRARY` |
| Media library | `Library` heading, count, visible rows of `itemIds`; tapping a row sends `play_item`; `PLAYER` returns |
| Navigation map | Full-bleed map frame with clock, turn glyph, instruction and detail; attribution and speed pill; `BACK / SEARCH / START-STOP / NEXT` |
| Navigation search | Query field and QWERTY on-canvas keyboard (number row + `QWERTYUIOP` / `ASDFGHJKL` / `ZXCVBNM`, with `-` and delete flanking the bottom row); `CANCEL / SPACE / SEARCH` |
| Navigation results | Query heading, status when results exist, result rows; tap sends `select_result`; `BACK` returns to search |
| Other app | Title, subtitle, status and a Back control |

All pages stay inside the head unit's visible content area. Text wraps or
truncates to fit, and the active library row has a play marker.

## 7. Car audio

Light Car handles audio for every app, not just yours. A playback app that
uses `AudioAttributes.USAGE_MEDIA` (or `GAME` / `UNKNOWN`) and allows playback
capture is sent to the car automatically. Light SDK's `LightAudioPlayer`
already does this.

On the first projection, Light Car asks for `RECORD_AUDIO` and Android's
screen-capture consent, then captures 48 kHz stereo PCM and sends it over the
Android Auto media-audio channel. While capture is active it mutes the phone's
media volume and restores it when projection stops. Your app does not need to
do anything for this.

Navigation apps do not need audio capture unless they play spoken guidance.

## 8. Testing and troubleshooting

Build and install both Light Car and your app, then filter logs:

```powershell
adb logcat -s LightCarApps:V LightCar:V AmpCar:V
```

A healthy connection looks like:

```text
LightCarApps: Bound to Light Car app com.example.mymusic
LightCarApps: Discovered Light Car app: MyApp (com.example.mymusic, MEDIA)
LightCarApps: Light Car app connected: com.example.mymusic
LightCarApps: Apps: MyApp Playing Track title
```

| Symptom | What to check |
| --- | --- |
| App not listed | Did you rebuild after adding `"light-car"`? Check the merged manifest for the exported `LightCarAppService`, action `dev.jbrio.lightcar.action.APP`, protocol `1`. Light Car rescans every 5 s. |
| Stuck on `Starting…` | `onServiceCreated()` threw or the handler never replied. Check the `LightCarAppService` logcat tag. |
| Controls do nothing | Make sure `onCommand()` updates the same state that `state()` reads. Look for `LightCarApps: command …` in logcat. |
| Library empty | Set `itemIds`, `itemTitles` and `itemSubtitles` in `state()`. |
| Audio only on the phone | Check Light Car has `RECORD_AUDIO`, the screen-capture consent was accepted, and logcat shows `LightProjectionAudio: audio capture started`. Your app must play with a capturable usage and not opt out. |
| Phone stays muted | Capture stops and restores volume on disconnect. If the process was killed while muted, the next capture start restores the saved volume. |

## Protocol limits

- The exported service is unauthenticated. Any app on the phone can bind and
  send commands. This is meant for local, trusted Light tools for now.
- `lightCarKind` is fixed at build time. One app exposes one kind and one item
  list.
- Libraries and result lists do not scroll; expose the most useful items first
  (the Amp reference caps them at 8).
- Transport commands are intentionally small: toggle, play, pause, next,
  previous, play item and shuffle. Seeking, volume, repeat and queue editing
  are not part of v1.
- Apps that opt out of playback capture (`ALLOW_CAPTURE_BY_NONE`) stay on the
  phone speaker.
