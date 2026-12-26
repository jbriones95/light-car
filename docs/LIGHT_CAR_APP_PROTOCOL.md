# Light Car app protocol (v1)

The Light Car launcher is built from apps already installed on the phone. Any
Light tool can join it by implementing this protocol. Light Car discovers the
app at runtime, binds to its service, shows it on the projected launcher and
sends commands from the car screen.

Nothing is bundled inside Light Car. Apps can be installed before or after
Light Car starts: discovery runs in the background whenever the Light Car
process is alive and rescans every few seconds.

## Opting in

Declare the `light-car` capability in `tool/lighttool.toml`:

```toml
capabilities = ["light-car", ...]
lightCarKind = "MEDIA" # MEDIA, NAVIGATION or OTHER
```

The SDK manifest generator adds an exported `LightCarAppService`:

```xml
<service
    android:name="com.thelightphone.sdk.car.LightCarAppService"
    android:exported="true">
    <intent-filter>
        <action android:name="dev.jbrio.lightcar.action.APP" />
    </intent-filter>
    <meta-data android:name="dev.jbrio.lightcar.protocol" android:value="1" />
    <meta-data android:name="dev.jbrio.lightcar.kind" android:value="MEDIA" />
</service>
```

Register one handler when the app's entry point is created:

```kotlin
object MyToolEntryPoint : LightEntryPoint {
    init { LightCarAppRegistry.register(MyLightCarApp) }
    // ...
}

object MyLightCarApp : LightCarAppHandler {
    override fun onServiceCreated() { /* boot headless playback if needed */ }
    override fun state(): LightCarAppState = /* now-playing or navigation state */
    override fun onCommand(command: String, itemIndex: Int = -1) { /* ... */ }
}
```

The service, Messenger and registry live in the SDK, so tools do not need to
import Android service classes. Light Car can bind the service before the app's
Activity has ever been opened; `onServiceCreated()` is the place to start
headless work.

## Discovery and binding

Light Car starts `CarAppRegistry` when its process starts (`ToolEntryPoint`)
and keeps it running while the process is alive. It:

1. Queries the package manager for exported services with action
   `dev.jbrio.lightcar.action.APP` and protocol version `1`. The SDK client
   manifest already includes the matching `<queries>` entry.
2. Binds with `bindService(Intent(ACTION_APP).setPackage(packageName), BIND_AUTO_CREATE)`.
3. Polls `state()` every 500 ms (every 140 ms while an interactive map page is
   visible).
4. Rescans installed apps every 5 seconds. New apps are bound automatically;
   apps that disappear are unbound and removed from the launcher. If a bound
   app's process dies, the client rebinds after a short delay.

The service label (falling back to the application label) is shown as the app
name.

## IPC messages

The binder is a `Messenger`; replies come back through `replyTo`.

| `what` | name | direction | extras |
|---|---|---|---|
| 1 | `MSG_STATE_REQUEST` | Light Car -> app | `replyTo` |
| 2 | `MSG_STATE_REPLY` | app -> Light Car | state bundle |
| 3 | `MSG_COMMAND` | Light Car -> app | `replyTo`, `command` and optional parameters |

### State bundle

| Key | Type | Meaning |
|---|---|---|
| `ready` | bool | App has finished startup. `false` is fine while starting |
| `status` | string | `Playing`, `Paused`, `Buffering`, `Nothing playing`, an error or a wait reason |
| `title` | string | Track title, or primary line for non-media apps |
| `subtitle` | string | Artist or secondary line |
| `album` | string | Album or extra detail line |
| `playing` | bool | Audio is advancing; for navigation apps, guidance is active |
| `buffering` | bool | Stream is preparing |
| `has_queue` | bool | Transport controls can act |
| `position_ms`, `duration_ms` | long | Playback progress in milliseconds |
| `error` | string | Optional error text |
| `item_ids`, `item_titles`, `item_subtitles` | string arrays | Library tracks or navigation search results |
| `active_item` | int | Index of the current item, or `-1` |
| `shuffle` | bool | Shuffle enabled |
| `icon` | string | Optional launcher icon override: `music` (default for media), `podcast` (microphone), `audiobook` (open book), `map` (folded map) or `app`; blank follows the app kind |

Optional navigation fields:

| Key | Type | Meaning |
|---|---|---|
| `map_image` | byte array | Latest JPEG frame of the app's map; capped at 512 KiB (`LightCarProtocol.MAX_MAP_IMAGE_BYTES`). An oversized frame is dropped and reported through `error` |
| `map_revision` | int | Increases when the frame changes; Light Car reuses bytes while unchanged |
| `map_known_revision` | int | Optional request/command field: the revision the client already has; the app omits unchanged `map_image` bytes when it matches |
| `map_mime` | string | Image MIME type, currently `image/jpeg` |
| `maneuver` | string | Structured navigation turn: `straight`, `slight_left`, `left`, `sharp_left`, `slight_right`, `right`, `sharp_right`, `uturn_left`, `uturn_right`, `roundabout`, `arrival` or `ferry`; blank falls back to `title` |
| `speed_mps` | float | Current GPS speed in m/s (`0` when unknown or stopped) |
| `speed_limit_mps` | float | Road speed limit in m/s (`< 0` when unknown) |

### Commands

All commands arrive as `MSG_COMMAND` with `command` plus any extras below.
The service answers each command with a fresh state reply.

| Command | Extra | Meaning |
|---|---|---|
| `toggle` | | Toggle play/pause, or start/stop guidance for navigation apps |
| `play` | | Play / start guidance |
| `pause` | | Pause / stop guidance |
| `next` | | Next track, or next recent destination for navigation |
| `previous` | | Previous track, or previous recent destination |
| `play_item` | `item_index` | Queue the exposed item list starting at that index |
| `shuffle` | | Toggle shuffle |
| `search` | `text` | Run an address search; results go in the item arrays |
| `select_result` | `item_index` | Select a search result, route to it and start guidance |
| `project_start` | | The car map page opened; begin sending map frames |
| `project_stop` | | The car map page closed; stop frames unless guidance is active |
| `map_scroll` | `map_dx`, `map_dy` | Pan by normalized fractions of the map frame |
| `map_scale` | `map_scale`, `map_focus_x`, `map_focus_y` | Pinch zoom factor and normalized focus point |
| `map_viewport` | `map_left`, `map_top`, `map_right`, `map_bottom`; optional `map_frame_left`, `map_frame_top`, `map_frame_right`, `map_frame_bottom` | Visible map rectangle as fractions of the video frame, plus the same rectangle in the map image frame after the host's center crop |
| `map_locate` | | Recenter / cycle location mode (double-tap on the map) |

The SDK's `LightCarAppHandler` exposes typed hooks for the navigation
extensions (`onSearch`, `onMapScroll`, `onMapScale`, `onMapViewport`,
`onMapLocate`) and passes other commands to `onCommand`. The default
implementations are no-ops, so older handlers keep working.

## Projected UI

- **Launcher:** centered clock, `Apps` heading with connection and app count,
  then one row per app with its kind icon, mixed-case name, one-line
  status/now-playing summary and a chevron. Touching a row opens the app.
  Rows are limited to what fits above the bottom edge.
- **Media now playing:** title, artist/album, status and a thin progress bar
  with times. Bottom bar: `BACK`, `PREV`, `PLAY/PAUSE`, `NEXT`, `LIBRARY`.
- **Media library:** `Library` heading, item count (and shuffle state), and
  up to the visible rows of the item list. Tapping a row sends `play_item`;
  `PLAYER` returns to now playing.
- **Navigation map:** full-bleed app map frame with a top scrim carrying the
  clock, turn glyph, instruction and detail line, map attribution and a
  speed/limit pill. Bottom bar: `BACK`, `SEARCH`, `START/STOP` (`toggle`),
  `NEXT` (`next`). While no frame is available the centre shows
  `Starting map…` / `Waiting for the map…` or the app's error.
- **Navigation search:** query field with a caret and a QWERTY keyboard
  (number row `1-0`, `QWERTYUIOP`, centred `ASDFGHJKL`, and `ZXCVBNM` flanked
  by `-` and delete on its edges; each drawn keycap has a larger full-cell touch
  target). Bottom bar: `CANCEL`, `SPACE`, `SEARCH` (`SEARCH` is disabled while
  the query is empty). Submitting sends `search` and opens the results page.
- **Navigation results:** query heading, status/count line when results exist,
  and up to the visible result rows. Tapping a row sends `select_result` and
  returns to the map; `BACK` returns to the keyboard with the query preserved.
- **Other app:** app title, subtitle and status with a single Back control.
- Steering-wheel keys work on media pages and on the navigation map page.
  Back from navigation search or results steps back a page first.

All pages are laid out inside the head unit's content rectangle. The map image
is full-bleed inside that rectangle while text keeps its padding; the image is
center-cropped without stretching to fill the map destination, and touch
hit-testing shares the same geometry as the renderer. Raw touch-panel
coordinates are mapped into the video frame first. New hosts send the optional
map-frame viewport fields so map apps can center guidance in the visible part
of their cropped image; older apps ignore the extra keys and keep using the
video-frame rectangle.

### Projection reliability

`project_start` is sent when the navigation map page opens and retried when
an app finishes binding or becomes ready. Leaving the map page (search,
results, launcher, switching app or disconnecting) sends `project_stop`;
returning to it restarts frames and resends the visible viewport. The frame
cache drops frames when an app is not ready, resets `mapRevision`, or sends no
bytes, so a stopped map never freezes on the car screen.

Renderer exceptions draw a safe fallback frame, and the video pipeline
recreates its H.264 encoder after a bad frame or codec error instead of ending
projection. Transient discovery, bind or state-request failures and unexpected
input errors are isolated so one bad app or frame does not stop polling or end
the session.

## Car audio

Car audio is handled by Light Car for all apps, not by the protocol. Any app
that plays with `AudioAttributes.USAGE_MEDIA` (or `GAME` / `UNKNOWN`) and does
not opt out of playback capture is captured by `LightProjectionAudioService`
and sent as 48 kHz stereo 16-bit PCM on the Android Auto media-audio channel.
The user grants `RECORD_AUDIO` and screen-capture consent when projection
starts. While capture is active, the phone's media volume is muted and restored
on disconnect.

## Reference implementation

The `light-amp` fork of Amp is the reference media endpoint. It adds the
`light-car` capability with `lightCarKind = "MEDIA"`, registers
`AmpLightCarApp` from `ToolEntryPoint`, and boots its library and detached
playback headlessly with `Context.lightAudio()` so the service can answer
`state()` and handle transport commands without Amp's Activity open.

An app with navigation support can send JPEG map frames (typically around
800x450, a few frames per second to stay under the Binder transaction limit).
Keep each encoded frame at or below 512 KiB: the SDK drops larger frames before
a state reply is sent and reports the limit in the state's `error` field.
Reuse the byte array while `mapRevision` is unchanged, and forward map gestures
to your map library.

## Limitations

- The protocol is unauthenticated: any app on the phone can bind to the
  exported service. It is meant for local, trusted Light tools.
- `lightCarKind` is fixed at build time. An app exposes one kind and one item
  list.
- Launcher and library lists show only the rows that fit; scrolling is not
  implemented.
- The protocol covers transport and navigation basics. Seeking, volume,
  repeat and queue editing are not part of v1.
- Apps that opt out of playback capture stay on the phone speaker.
