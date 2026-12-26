# Light Car audit and improvement plan

This audit covers the `tool` app (phone side of Android Auto), the `sdk/client`
protocol helpers, and the test suite. It was written after the USB reconnect
and audio pacing changes, and lists what to fix, in what order, and how to
check each phase.

## Snapshot

- Largest files: `CarCanvasRenderer.kt` (1419 lines), `AaSession.kt` (1334),
  `AaMessages.kt` (1014), `CarSessionController.kt` (829), `DriveScreen.kt` (607).
- About 132 `runCatching` calls in non-test main code. Most are best-effort
  cleanup, but many hide failures that would otherwise reach the connection log.
- 136+ unit tests pass. No tests cover `CarSessionController`, `UsbAutoConnect`,
  `VideoPipeline`, `H264Encoder`, or the new USB retry path.
- Long-lived threads are created ad hoc: `lightcar-video`, `lightcar-ping`,
  `light-call-audio`, `lightcar-log`, the audio capture thread, and the
  `LightCarAppReplies` handler thread.

## Findings

Severity: **High** means a correctness, security, or stability risk in normal use.
**Medium** means it causes bugs or maintenance cost under specific conditions.
**Low** means cleanup.

### High

1. **Data race on the AA channel table** (`car/AaSession.kt`)
   - `channels` is a plain `mutableMapOf`. It is written on the reader thread in
     `openChannels()` (around line 1088) and read from the audio capture thread
     through `audioChannel()` (line 431), reached via `deliverMediaAudio`.
   - `mediaAudioChannelId` and `inputChannelId` are plain `var`s written from
     more than one thread.
   - Impact: rare wrong-channel sends or a `ConcurrentModificationException`
     during media start.

2. **Trust-all TLS on the Wi-Fi path** (`car/AaTls.kt`)
   - `AaTls.server()` accepts any peer certificate (`trustAllManager`). The TCP
     path (`AaSession.tcp`) sends projected video and audio to whatever host
     and port the user typed.
   - USB is protected by the physical link, but on Wi-Fi any device that can
     reach port 5277 on the same network can receive the projection.
   - This mirrors AASDK, but Light Car is a general tool, not a lab client.

3. **Untested failure paths** (`CarSessionController.kt`, `UsbAutoConnect.kt`,
   `AaSession.kt`)
   - The new pre-handshake timeout, stale-frame tolerance, and single retry
     have no automated tests. They were only exercised by reasoning and a
     build. A regression here would show up as a failed reconnect in the car.

4. **Blocked reads may outlive a failed session** (`AaSession.kt`,
   `UsbAaLink.kt`)
   - `fail()` closes the accessory, but a reader blocked in `read()` on a USB
     descriptor may not wake up. The reconnect path works around this with a
     2 second join timeout (`awaitPreviousLinkReleased`). That is a bounded
     wait, not a guarantee.

### Medium

5. **Oversized classes mix responsibilities**
   - `AaSession` holds the state machine, channel bookkeeping, media pumping,
     audio conversion, sensors, the ping watchdog, and logging.
   - `CarSessionController` holds session lifecycle, video pipeline, projected
     app routing, touch gestures, persisted logging, and cleanup of car apps.
   - `CarCanvasRenderer` combines map drawing, controls, text layout, and
     caches.

6. **Error reporting is inconsistent**
   - Many failures are swallowed with `runCatching { }` and no log line.
   - The connection log records session state but not why a best-effort
     action failed (for example the phone's volume restore or a map command).

7. **Threading is ad hoc**
   - Several raw `Thread` objects and one executor are created per feature,
     each with its own start/stop logic and join timeouts.
   - Some state is guarded by `lock`, some by `mediaLock`, `sendLock`, or
     `audioConvertLock`, with no documented lock order.

8. **Ping and watchdog timing on USB**
   - The USB session disables phone-originated pings (`sendPings = false`).
     Liveness relies on the head unit's pings and inbound traffic only. A
     silent car will be caught only by `silenceLimit` (60 s before any ping
     evidence). That is slow for the user but safe.

9. **Retry and stale-state logic lives in three places**
   - `UsbAutoConnect` decides when to retry, `CarSessionController` triggers it,
     and `AaSession` decides what is retryable. A change to one must be checked
     against the other two.

10. **Certificate download trusts a third-party repository for the key** (`car/CertificateDownload.kt`)
    - The chain is pinned to the Google Automotive Link CA and the key must
      match the leaf. That prevents a bad certificate, but the user still
      receives a key extracted from Google's app. The existing warning should
      stay visible in the UI.

### Low

11. `CarAudio.kt` builds the connection chime with `Double` math on each call.
    It is short and runs rarely, so this only matters if it is called often.
12. `LightPushManager.kt` has `TODO save pubKeySet` in the SDK. Persisting it is
    needed before push keys survive a restart.
13. The session log is a `StateFlow<List>` rebuilt with `takeLast(200)` on every
    line, which allocates on every message.
14. `DriveScreen.kt` and `DriveUi.kt` contain logic that could be pure functions
    with unit tests.

## Plan

Each phase ends with `:tool:testDebugUnitTest :sdk:client:testDebugUnitTest
:tool:assembleDebug` passing and a note in `ARCHITECTURE.md` or the protocol
doc if behaviour changes. Phases are ordered by risk. Phases 1 and 2 should
come before any further car-side tuning.

### Phase 1: Concurrency and session correctness (High 1, 3, 4)

- Guard the channel bookkeeping in `AaSession`. Either route all writes through
  `mediaLock` (preferred, since most readers already take it) or use
  `ConcurrentHashMap` and `@Volatile` for the scalar IDs. Document the lock
  order in `ARCHITECTURE.md`.
- Extract the connection-failure policy (stale frames, pre-handshake timeout,
  retryable) into a small pure class. Test it directly.
- Add loopback tests to `AaSessionLoopbackTest`:
  - encrypted frames before the version request are skipped up to the limit,
    then fail as retryable;
  - no version request within the timeout fails as retryable;
  - a TLS failure is not retryable.
- Add a `CarSessionController` test with a fake `AaSession` (or an interface
  over it) covering: retry fires once, retry is skipped when the session is
  stale, and disconnect clears the retry hook.
- Add a `UsbAutoConnect` test with a fake USB source to cover the mutex and
  the single retry.

**Done when:** new tests pass, and a stress test with 200 rapid connect and
disconnect cycles on the loopback harness has no exceptions.

### Phase 2: Security and trust decisions (High 2, Medium 10)

- Decide with the user whether the Wi-Fi path should:
  - (a) keep trust-all and show a visible warning on the Wi-Fi screen,
  - (b) add a pinned head unit certificate after the first successful connect, or
  - (c) only allow a host the user explicitly saves.
  Recommendation: (b) for Wi-Fi, since it does not affect USB and matches how
  a real phone learns a car.
- Keep the USB path unchanged; the cable is the trust boundary.
- Re-check what the connection log persists. It currently stores head unit
  names, the certificate SHA-256, and touch coordinates in debug mode. Touch
  logging is gated behind `Log.isLoggable`, but the persisted log should not
  contain anything beyond what the user would expect to see in a bug report.
- Keep the download warning on the certificate screen and in `docs/INSTALLING.md`.
- Keep dev keystores public only; never ship a real phone key.

**Done when:** the decision is recorded in `ARCHITECTURE.md`, and any chosen
pinning has a test that rejects a different certificate.

### Phase 3: Error reporting and observability (Medium 6, Low 13)

- Add a small `CarLog` helper for non-session failures, writing through the
  existing background writer. Use it where `runCatching` currently drops a
  failure that affects the user (USB open, volume restore, map command,
  phone-call audio routing).
- Leave `runCatching` in cleanup paths where failing is acceptable, but add a
  comment saying why.
- Replace the `takeLast(200)` pattern with a bounded ring buffer that does not
  reallocate on each line.
- Add the retry, stale-frame, and timeout messages to the connection log so a
  bug report shows what happened without a logcat capture.

**Done when:** a sampled list of 20 former `runCatching` sites is classified,
and the user-visible failures appear in the connection log.

### Phase 4: Decompose the large classes (Medium 5, 7, 9)

Do these one at a time, with no behaviour change, and keep the existing tests
green between steps.

1. `AaSession` → extract `AaChannelTable` (channel descriptors and IDs),
   `AaAudioSender` (PCM path and pacer), `AaVideoPump` (queue and ACK window),
   `AaWatchdog` (ping and silence), and `AaControlHandler` (control messages).
   `AaSession` keeps the state machine and the public API.
2. `CarSessionController` → extract `CarVideoController` (pipeline lifecycle),
   `ProjectedAppRouter` (map and media commands), and `CarSessionLogger`.
   `CarSessionController` keeps the lock and the public API used by screens.
3. `CarCanvasRenderer` → split into a map layer, a control layer, and a text
   layer with a shared cache object. Keep drawing output identical; compare
   a golden bitmap from `DriveUiTest` before and after.
4. Centralise threads in one `LightCarThreads` helper with a named factory and
   a single stop policy. Move ad hoc `Thread` creation into it.
5. Write the lock order into `ARCHITECTURE.md` and enforce it in review.

**Done when:** no file in `tool/src/main` exceeds about 700 lines, and the
golden render test passes unchanged.

### Phase 5: Audio and video performance (carry-over, Priority 2 and 4)

- Update the fake head unit to match the VW: media 48 kHz stereo, guidance
  16 kHz mono.
- Measure the silence gate and 40 ms packing on the fake head unit with the
  same 20 second windows as before. Compare ACK count, `DefaultDispatch` CPU,
  and TLS operations per second.
- Turn on the gate or packing only with measured gain and no audible clipping.
  Then verify on the VW (see the car test matrix in the previous plan).
- Profile a release build, not debug, for the video thread and map rendering.
- Evaluate MediaCodec input surface or direct input buffers to remove the full
  frame YUV copy. Keep the current path as fallback.
- Throttle the phone map preview while projection is busy, and skip decoding
  when the screen is off.

**Done when:** a measurement table with before and after numbers is added to
`TESTING.md`, and any enabled switch has a recorded VW result.

### Phase 6: Protocol and compatibility (Low 11, 12, plus unknown head units)

- Handle `VOICE_SESSION_REQUEST` explicitly instead of logging it as
  unsupported, or document why it is ignored.
- Persist the `LightPushManager` public key set (SDK TODO) so push subscriptions
  survive restarts, and add a test for the round trip.
- Make the connection timeouts (pre-handshake, TLS, discovery, silence) named
  constants with a single location, and reference them from the protocol doc.
- Add the compatibility table entries for any new head unit that is tested.

**Done when:** the protocol doc lists every control message ID the phone
handles and the response it sends.

### Phase 7: Release hygiene (Low 14)

- Make `DriveScreen` decision logic pure and test it (for example which
  action each tool button performs, and when the map page is shown).
- Run lint and R8 on the release variant and record any new warnings.
- Confirm the release APK is signed with the release key and that no dev
  keystore is reachable from release code.
- Update `README.md`, `TESTING.md`, and `INSTALLING.md` with the new test
  commands and the reconnect behaviour.

**Done when:** a release APK builds from a clean checkout with the documented
commands, and lint reports no new errors.

## Order and effort

| Phase | Focus | Risk reduced | Rough effort |
|---|---|---|---|
| 1 | Concurrency and session tests | High | 2-3 days |
| 2 | Security decision and pinning | High | 1-2 days plus your decision |
| 3 | Error reporting | Medium | 1 day |
| 4 | Decompose large classes | Medium | 3-5 days |
| 5 | Audio and video performance | Performance | 3-4 days, needs VW |
| 6 | Protocol and compatibility | Low | 1-2 days |
| 7 | Release hygiene | Low | 1 day |

## Decisions needed from you

1. Wi-Fi trust model (Phase 2): trust-all with warning, learned pin, or saved
   host allowlist?
2. Whether to enable the silence gate and 40 ms packing for a VW test after
   Phase 5 measurements.
3. Whether to keep the connection log persisted by default.

## Progress

- **Phase 1: done.** Channel bookkeeping made thread-safe, handshake rules
  moved to `AaHandshakePolicy`, USB open/start/retry flow moved to
  `UsbConnector` with a one-shot `SessionRetry` hook, and tests added for the
  policy, loopback handshake failures, retry hook, serialized open/retry and a
  200-cycle connect/disconnect stress run. The controller's retry wiring is
  covered through `SessionRetry`; the controller object itself still has no
  injected-session test (planned with its Phase 4 split).
- **Phase 2: partially done, decision pending.** Input coordinates and key
  presses no longer go to the persisted log; certificate import/terms warnings
  documented in `docs/INSTALLING.md`; current Wi-Fi trust-all posture recorded
  in `ARCHITECTURE.md`. The Wi-Fi trust model and any certificate-pinning test
  wait on your decision. USB and download paths were checked to use only the
  public dev keystore and self-signed test certificate.
- **Phase 3: done.** `CarLog` wraps a fixed ring, background writer and logcat;
  session lines and non-session failures (USB open, playback capture, phone
  volume restore, call routing, input handling, video pipeline, app/map
  commands) share it; `AaSession` uses the bounded ring. Tests cover the ring
  and `CarLog` persistence/clear.
- **Phase 4: done.** `AaSession` split into `AaHandshakePolicy`,
  `AaChannelTable`, `AaAudioSender`, `AaVideoPump`, `AaWatchdog`,
  `AaMessageHandler` and model files; `CarSessionController` split into
  `CarVideoController`, `ProjectedAppRouter` and `CarLog`; `CarCanvasRenderer`
  split into `CarCanvasCache` plus text, control and map layers (13 on-device
  golden hashes identical before and after); `AaMessages` split into
  definitions, input, sensor and control codecs; tool threads go through
  `LightCarThreads`. Largest `tool/src/main` file is 646 lines (`AaMessages.kt`).
- **Phase 5: measurements done, switches pending.** Fake head unit updated
  (temporarily for measurement) to 48 kHz stereo media and 16 kHz mono
  guidance; debug/release 20 s measurements recorded in `docs/TESTING.md`.
  Silence gate and 40 ms packing stay off in `CarAudioTuning` until VW
  verification. MediaCodec direct-input/input-surface and lifecycle-gated
  preview decoding were evaluated and are documented as not enabled (need
  encoder plane validation / blocked by SDK lifecycle APIs). Phone preview
  already decodes off-main-thread with revision-keyed cancellation.
- **Phase 6: done.** `VOICE_SESSION_REQUEST` handled and documented; all
  control messages and timeouts tabled in `ANDROID_AUTO_RESEARCH.md`;
  `AaTimeouts` holds the named timeouts; `LightPushManager` persists the
  UnifiedPush public key set (`LightServerPushCredentials.pubKey/auth`) with
  round-trip tests. Compatibility table already covers the tested cars.
- **Phase 7: done.** `DriveScreen` page/audio/error/transport decisions moved
  to `DriveScreenLogic` with tests; `:tool:lintRelease` 0 errors / 6 warnings;
  `:tool:assembleRelease` succeeds with R8; release APK signing and contents
  checked and recorded in `docs/TESTING.md` (repo has only the public dev key).

## Follow-up audit plan

The second audit rechecked the earlier findings against the 0.1.1 tree. Channel
locking, retry policy, shared logging and class decomposition were already
resolved. The remaining practical fixes were planned and executed as follows.

| # | Finding | Plan | Status |
|---|---|---|---|
| 1 | Wi-Fi accepted any head-unit certificate | Save a per-address certificate pin after the first successful TLS handshake, reject a changed certificate, log unpinned head units, and add a reset control | Done: `HeadUnitPinStore`, `PinnedHeadUnitTrustManager`, `CarSessionController.connect`, `CertificateScreen`; tests cover saving, mismatch and TLS enforcement |
| 2 | Imported phone certificate and logs could be backed up | Let tools opt out of backup in `lighttool.toml`; emit `allowBackup=false` plus backup/data-extraction rules; enable it for Light Car | Done: plugin metadata/validator and resources; generated release manifest checked |
| 3 | Published releases used the public dev signing key | Read release signing material from GitHub Actions secrets; fail CI when missing; keep local dev fallback only for development | Done: `tool/build.gradle.kts`, `.github/workflows/release.yml`, and the four repository secrets are configured; release keystore kept outside the repository |
| 4 | Frame reassembly was unbounded and shared one pending buffer across channels | Keep per-channel pending state, pass `totalSize` from frames, enforce a 4 MiB cap and declared-size checks | Done: `AaMessageAssembler`; tests cover interleaving, bulk isolation, oversized totals and mismatched endings |
| 5 | Map images could exceed the Binder transaction limit | Add a 512 KiB protocol limit, sanitize on both the app service and client, and report the dropped frame in `error` | Done: `LightCarProtocol`, `LightCarAppState.withBoundedMapImage`, `LightCarAppService`, `LightCarApps`; SDK tests added |
| 6 | Every frame flushed a buffered transport stream | Write a split message's frames together and flush once per write batch | Done: `AaFraming.writeFrames` used by TCP and USB links |

The `VideoPipeline`/`H264Encoder` paths now have host tests using a fake
MediaCodec backend: encoder layout choice, YUV input, codec-config forwarding,
IDR config attachment, failed configure/stop cleanup, frame gating, refresh
requests, and encoder recreation after a render failure. `CarSessionController`
also has lifecycle tests for argument validation and a USB session ending and
running projection cleanup. Real MediaCodec/MediaProjection behaviour still
needs on-device checks when the car is available.
