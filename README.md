# TuneUnseal for Android

Android baseline for TuneUnseal: a local-first music player and tool that does **not** bundle any music
content, audio source, third-party protocol or decryption/export capability. Online search is provided
only by user-installed WASM plugins (`.tupkg`) at runtime, under explicit host permissions.

This repository is at **M3 — lyrics, immersive lyrics page, DSP equalizer and spectrum**: the M0
engineering, compliance and CI baseline; M1 local library (M1-A persistent core, M1-B SAF library data
layer, M1-C Compose local library UI); M2 playback/queue, Media3/MediaSession system integration,
Player, Queue and Settings pages; and M3 LRC lyrics and offsets, full-screen immersive lyrics page,
10-band equalizer/7 presets/loudness levelling on a Media3 `AudioProcessor` chain, 32-band PCM
spectrum, and the Equalizer page. Plugin runtime UI and plugin management (M4), online search/5-plugin
integration/downloads (M5), auto-update v2 and release engineering (M6), and legal/final acceptance
(M7) are not implemented yet.

## Status and scope (M0 + M1 + M2 + M3)

- Application ID / package: `com.janeluo.tuneunseal`
- Device range: `minSdk 28` (Android 9+), `targetSdk 36`, `compileSdk 36`; arm64-v8a physical devices
  and x86_64 emulators; JDK 17, Gradle 8.14.3, AGP 8.13.2, Kotlin 2.2.21
- Modules: 9 `core/*` (incl. `core:designsystem` and `core:playback`) + 11 `feature/*` + `app`; M2
  implements `core:playback`, `feature:player`, `feature:settings`, `feature:home` mini-player
  integration and `app` playback wiring; M3 implements `feature:lyrics`, `feature:equalizer`, DSP and
  spectrum in `core:playback`/`core:model` and `app` playback wiring; remaining feature modules stay
  placeholders until their milestones
- Build logic: convention plugins in `build-logic/`; version catalog in `gradle/libs.versions.toml`
- Plugin runtime: `core/plugin-host` implements ABI v2 on **Chicory 1.7.5** with full `WasiPreview1`;
  app runtime wiring is M4
- **M1-A persistent core** (`core/model`, `core/store`): desktop v0.6.1-compatible JSON schemas for
  `settings.json`, `library.json`, `playlists.json`, `favorites.json`, `history.json`, `session.json`,
  `lyric_offsets.json`, `plugin-config/<id>.json`, `plugin-permissions/<id>.json`; atomic/corrupt-safe
  `JsonStore`; playlist/favorites/history pure logic and persisted CRUD (37 + 68 JVM tests)
- **M1-B local library data layer** (`core/library`): SAF tree/document scanning and persisted grants,
  canonical SAF URI identity, dedupe/refresh, self-built metadata parser with
  `MediaMetadataRetriever` fallback, cover cache, verified tag edit writeback with rollback and `.lrc`
  sidecar sync, M3U/M3U8 import/export, read-only editability/inspection helpers and structured
  scan/M3U skip reasons (86 JVM tests)
- **M1-C local library UI** (`core:designsystem`, `feature:home`, `feature:library`,
  `feature:playlists`, `feature:search`, `app`): design tokens/components and Home, songs/albums/
  artists, album/artist detail, Recent (Today/Yesterday/This week/Earlier), Favorites, global search,
  playlists list/detail/add-tracks, tag editor, track action sheet, add-to-playlist, import
  source/result sheets and SAF/M3U import/export flows
- **M2 playback core, Media3 engine and UI shell**:
  - `core:playback` (pure JVM): `PlayQueue` with sequential / repeat-all / repeat-one / shuffle and
    xorshift64* shuffle order matching desktop given the same seed, shuffle history, play-next,
    remove/clear; `SleepTimer`; `PlaybackEngine` state machine/events/errors, audio-focus policy,
    asynchronous session-writer contract (one write in flight + coalesced follow-up, failure keeps
    state dirty and retries with throttle) and isolated asynchronous history recorder (`history.json`
    plus Android `history_times.json` wall-clock timestamps)
  - `app/playback`: `PlaybackController` (process-wide coordinator), `PlaybackStorage` with a single
    serial IO executor for settings/session/history reads-writes and startup-only SAF `sourceExists`
    sanitization (no disk I/O, fsync or source probing on the main thread during playback; load/play/
    next/previous paths rely on ExoPlayer's asynchronous errors with cause-based fallbacks; bounded
    0.5 s final session flush on service destroy), `PlaybackEngineBootstrap` (fresh non-zero random
    shuffle seed per engine creation), `Media3Backend` (ExoPlayer; `PlaybackParameters(speed, pitch =
    1.0f)` preserves pitch per D5), `EnginePlayer` + `PlaybackService : MediaSessionService` (media notification with
    previous/play-pause/next/Stop, lock-screen/MediaSession metadata and controls, media keys),
    `PlaybackControllerAccess` uid-based session gate (`ControllerInfo.uid` + `Process.myUid()` /
    `PackageManager.getPackagesForUid`, never the client-reported `packageName`; fails closed), audio
    focus/becoming-noisy handling and notification permission flow
  - `core:designsystem` + `feature:player` + `feature:settings` + `app`: `MiniPlayerBar`, Player page
    (seek preview/commit, 7-step speed picker, 4-mode cycle, sleep timer with live countdown, queue
    entry, more sheet, error/unsupported/retry states, light/dark, compact/two-column wide layout),
    Queue page (clear hidden when empty, current highlight, Add tracks append page, per-item Play
    next/Remove; empty state Go to local music navigates reliably), Settings page (playback defaults,
    notification permission guidance, clear cache, About; no M4–M7 dead entries); en + zh-rCN strings
    with parity test; `TrackActionTarget` saver keeps playlist context and `showPlayActions`
  - Tag edit metadata consistency: a successful tag save feeds the normalized final title/artist/
    album back into `PlaybackController.updateTrackMetadata`, refreshing the queue/current snapshot,
    MediaSession notification metadata and session persistence
- **M3 lyrics, immersive lyrics page, DSP equalizer and spectrum**:
  - `core:model`: `Lyrics` LRC parser/active-line/emphasis/seek/scroll/offset helpers and
    `LyricOffsets`; `DspLogic` with the 7 desktop presets, 10 bands (31 Hz–16 kHz), ±12 dB clamp,
    0.5 dB quantisation and `custom` detection; `DspSettings` persisted in `settings.json`
  - `core:playback/dsp`: `DspProcessor` (10 RBJ peaking biquads with `Q = 1.41` run as DF2T on all
    bands, loudness compressor −12 dB threshold / 4:1 / 5 ms attack / 100 ms release / −1 dBFS peak
    limit, ~10 ms coefficient / wet-dry ramps preserving filter state to avoid clicks on live
    changes), self-written radix-2 FFT `Spectrum`/`SpectrumAnalyzer` (2048 points, Hann window, 32
    log bands 30 Hz–16 kHz, −60 dB floor; with bin-granular mapping 29 of 32 bands have an FFT bin
    at 44.1 kHz (bands 0/2/4 have none) and 48 kHz (bands 0/1/3 have none) and those bands stay 0,
    recorded as an unverified difference) and `SpectrumFeed` ring buffer (16 384 samples, batched mono push,
    locked copy + lock-free FFT)
  - `app/playback`: `DspAudioProcessor : BaseAudioProcessor` (PCM16/PCM_FLOAT, bit-exact bypass at
    default settings, symmetric 16-bit scaling with full-range clamp, settings sanitized on main
    thread, live updates, batched spectrum sampling also during bypass), `DspRenderersFactory`
    injecting it into Media3's `DefaultAudioSink` chain (trimming → channelMapping → ToInt16 →
    DspAudioProcessor → SilenceSkipping → Sonic; `enableFloatOutput=false`), `PlaybackController`
    DSP/lyric-offset/spectrum flows with serial-IO persistence (`settings.json`,
    `lyric_offsets.json`) and ~33 ms spectrum polling only while the Player page is RESUMED
  - `feature:lyrics`: full-screen immersive lyrics page (`player/lyrics`) with active-line emphasis,
    auto-centering scroll, tap-line seek, per-track offset −/+ 0.5 s (range ±10 s, reset), bottom
    transport, ≥48dp lyric rows, loading/empty/error-retry/no-track states,
    and forced lyric reload for the edited track after tag save
  - `feature:equalizer`: Equalizer page (`equalizer`, reachable from Player and Settings → Sound)
    with master EQ switch, loudness levelling switch, 7 preset chips + custom marker, 10 custom
    Canvas vertical sliders (52×164dp touch area, 140dp track, 0.5 dB steps, TalkBack semantics),
    exact numeric gain dialog (−12..+12 validation), reset and immediate apply/save; Player page adds
    32-bar spectrum card and Lyrics/Equalizer entries with explicit content descriptions
  - `core:designsystem`: all M3 en + zh-rCN strings (key/placeholder parity tested); no new
    permissions, no `RECORD_AUDIO` (spectrum uses PCM, not `Visualizer`), no lock-screen lyrics
- **Permissions**: manifest declares only `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `WAKE_LOCK` (`WAKE_LOCK` is used by ExoPlayer
  `setWakeMode(C.WAKE_MODE_LOCAL)` for local playback); no network, storage, location or record
  permissions; local audio is accessed only through M1 SAF grants or app-accessible paths (M3 adds no
  permissions and the manifest is unchanged from M2)
- **Decisions and measured differences**: D5 — Android preserves pitch when changing speed (desktop
  shifts pitch); invalid `playback_speed` falls back to `1.0`. D4 (resolved, option A) — on the API
  34 x86_64 emulator MP3/FLAC/WAV/OGG Vorbis/AAC M4A/AAC MP4/ALAC M4A play; AIFF is
  `UNSUPPORTED_FORMAT` with a localized error card, accepted as a Media3 limitation and no FFmpeg
  extension added. Full matrix and other Android differences:
  [`docs/parity-differences.md`](docs/parity-differences.md); M2 design/behavior spec:
  [`docs/m2-design-spec.md`](docs/m2-design-spec.md); M3 design/behavior spec:
  [`docs/m3-design-spec.md`](docs/m3-design-spec.md)
- **Tests and checks**: 418 JVM unit tests across all modules (core:model 55, core:store 68,
  core:library 86, core:designsystem 21, core:playback 101, core:plugin-host 12, app 75); debug APK,
  Android Lint (0 errors; all modules 42 warnings: :app 10, core:designsystem 31, feature:settings 1),
  CycloneDX SBOM/notices (140 components, all Apache-2.0), sensitive scan (229 files, 215 text, 1
  allowlisted binary, 13 synthetic wasm fixtures, 0 denylist rules) and scanner regression tests
  (17 tests) pass locally. Emulator verification for M3 (Player spectrum, immersive lyrics + offset
  persistence + track-switch refresh, Equalizer presets/sliders/dialog/loudness/reset, Settings entry,
  en/zh, compact/wide) uses the isolated dedicated test AVD `tuneunseal_verify_api34`; screenshots and
  UI hierarchy dumps are attached to the PRODUCT-175 validation record, not committed here
- **Release builds** are **unsigned** (no keystore exists in the repo or CI); `AUTO_INSTALL_ENABLED=false`
- CI: `.github/workflows/ci.yml` runs build, unit tests, lint, SBOM/notices check, sensitive scan and
  its regression tests
- Spike report (generic public conclusions): [`docs/spikes/0001-chicory-art.md`](docs/spikes/0001-chicory-art.md)

### Device range and known limitations

1. **Minimum supported API is 28 (Android 9).** API 26/27 (Android 8.0/8.1) are **not supported**:
   Chicory 1.7.5 depends on `java.lang.invoke.VarHandle` (added in API 28), so plugins cannot run on
   26/27 and the overall minimum is API 28.
2. **M2 runtime-only behavior**: real audio-focus contention, transient-loss ducking and
   headphone/Bluetooth disconnect (`ACTION_AUDIO_BECOMING_NOISY`) are covered by pure policy/engine JVM
   tests and code review, not self-driven on the headless emulator; countdown expiry longer than a
   few seconds is JVM-tested (emulator exercised end-of-current stop).
3. **M3 limitations**: no lock-screen lyrics (out of scope; MediaSession stays title/artist/progress);
   spectrum comes from TuneUnseal's own decoded PCM (not system audio output) and therefore does not
   reflect other apps; DSP/loudness apply to the local Media3 playback pipeline only; AIFF remains
   unsupported per D4 option A; with bin-granular band mapping, 29 of 32 spectrum bands have an FFT
   bin at 44.1 kHz (bands 0, 2 and 4 have none) and at 48 kHz (bands 0, 1 and 3 have none); those
   bands stay 0 (unverified against desktop `spectrum.rs`).
4. **Known parity differences** are recorded honestly in
   [`docs/parity-differences.md`](docs/parity-differences.md) (D5 pitch behavior, D4 AIFF on the
   measured emulator, no tray/global hotkeys, Android background/SAF constraints, exported
   MediaSessionService restricted by `PlaybackControllerAccess`, process-lifetime noisy receiver,
   asynchronous persistence semantics).
5. `local.properties`, `.tupkg`, keystores and grading/test reports are git-ignored and never committed;
   no binary audio fixtures are committed.

## Repository layout

```
app/                         Application shell (single Activity, Compose nav, M2 playback wiring)
core/
  model/                     Domain models, settings/session/playlist rules, plugin schemas (M1-A)
  store/                     JSON persistence kernel (JsonStore, Store, field-level codecs) (M1-A)
  library/                   SAF scan/import, metadata, tag writeback, covers, M3U (M1-B)
  designsystem/              Design tokens, shared components, playback UI, en/zh strings (M1-C/M2)
  playback/                  Pure playback engine, queue, sleep timer, focus policy (M2), DSP/FFT/spectrum (M3)
  plugin-host/               Chicory 1.7.5 WASM plugin runtime + ABI v2 host (spike validated)
  online/                    Online search orchestration (M5+)
  update/                    Signed update checker/installer (M6+)
  legal/                     Legal documents and first-run gate (M7)
feature/
  home, library, playlists, search          M1-C Compose pages (+ M2 mini-player host)
  player, settings                          M2 Player/Queue and Settings pages
  lyrics, equalizer                           M3 Immersive lyrics and Equalizer pages
  online, plugins, update                     placeholders (later milestones)
build-logic/                 Convention plugins (application/library/library+compose)
gradle/libs.versions.toml    Version catalog
tools/                       third-party notices generator + fail-closed sensitive scan + scan tests
docs/adr/                    Architecture decision records
docs/m2-design-spec.md       M2 design and behavior specification
docs/m3-design-spec.md       M3 lyrics/DSP/spectrum design and behavior specification
docs/spikes/                 Recorded generic spike conclusions
docs/parity-differences.md   Desktop v0.6.1 vs Android differences and test parity
```

## Building

Requirements: JDK 17 (`JAVA_HOME`), Android SDK with platform 36 and build-tools 36.0.0. If the SDK is
not in `ANDROID_HOME`, create an untracked `local.properties` with `sdk.dir=...`.

```bash
./gradlew :app:assembleDebug          # debug APK -> app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest           # JVM unit tests (all modules; 418 total)
./gradlew lintDebug                   # Android Lint (all modules; 0 errors; 42 warnings = :app 10, core:designsystem 31, feature:settings 1)
./gradlew :app:assembleRelease        # unsigned release APK (R8 minified + resource shrinking)
./gradlew sbom                        # CycloneDX SBOMs for :app and :core:plugin-host
./gradlew clean assembleDebug testDebugUnitTest lintDebug sbom
```

Compliance checks:

```bash
python tools/generate_third_party_notices.py          # rewrite THIRD_PARTY_NOTICES.md from SBOMs
python tools/generate_third_party_notices.py --check  # CI drift + missing-license check
python tools/test_sensitive_scan.py                   # regression tests for the sensitive scanner
python tools/sensitive_scan.py                        # fail closed on artifacts/keys/secrets/private markers
```

### Release signing

M0 intentionally has no release signing configuration and no keystore. `:app:assembleRelease` produces
`app/build/outputs/apk/release/app-release-unsigned.apk` for local size measurement only; it is **not a
distributable build**. `AppConfig.AUTO_INSTALL_ENABLED` is `false` until signing/key custody is settled
(D8, M6/M7).

## M1-A persistent core

`core/model` holds pure Kotlin domain models and rules ported from desktop v0.6.1
(`Track`, `QueueItem`, `LibraryData`, `Playlist`, `Settings`, `SessionState`, `PluginGrants`,
`LyricOffsets`, enums and constants). `core/store` holds the persistence layer on top of the existing
`kotlinx-serialization-json` 1.9.0 version-catalog dependency (tree API; no new third-party library and
no serialization compiler plugin).

- **Roots are injected, never read from environment variables.** `JsonStore(dataDir, cacheDir)` and
  `Store(dataDir, cacheDir)` take Android app-private directories; `StoreRoots.appPrivate(filesDir,
  cacheDir)` is the production helper. Data root: the JSON files above, `plugin-config/`,
  `plugin-permissions/` and the fallback `downloads/` folder. Cache root: `covers/`, `remote/`,
  `updates/` (plus cleanup of the legacy `decrypted/` folder). `ensureDirs()`, `clearCache()` (keeps
  `covers/`) and `clearAllData()` (keeps `<dataDir>/downloads/`) match desktop file-count semantics.
- **Atomic writes and corrupt recovery.** `JsonStore.write` serializes pretty JSON (2-space indent),
  writes a unique `.<name>.tmp-<token>-<millis>-<seq>` file in the target directory, fsyncs it and
  renames it over the target (`ATOMIC_MOVE` with `REPLACE_EXISTING`, falling back to
  `REPLACE_EXISTING` where the filesystem rejects atomic moves); temp files are deleted on failure.
  Reads and writes are serialized by a reentrant lock shared per data directory, including across
  separate `JsonStore` instances. Unreadable files, invalid UTF-8, non-RFC-8259 JSON and schema
  mismatches are moved aside to `<name>.corrupt`, then `.corrupt.2` … `.corrupt.9999`, and the caller's
  desktop default is returned.
- **Schemas.** Field names, order, defaults and strictness follow desktop serde: unknown fields are
  ignored, missing defaulted fields fall back to desktop defaults, wrong types/unknown enums/negative
  unsigned integers/out-of-range `u32`/`u64`/wrong-length `eq_gains_db` fail as corrupt. `Settings` is
  sanitized on load and save (volume/EQ clamps, preset/URL/speed/online/download-dir/disabled-plugin
  rules). `session.json` resets an out-of-range `current_index` to `null` and `position_ms` to 0 on
  load; `lyric_offsets.json` clamps to ±10000 ms, drops zero and ignores non-integer entries.
- **Playlist CRUD.** `PlaylistLogic` implements trimmed non-empty names up to 60 Unicode code points,
  case-insensitive duplicate rejection, `pl-<max+1>` IDs, rename preserving ID/order/tracks/creation
  time, duplicate-free add, remove-all matching track IDs, delete, unique imported names, favorites
  toggle and 100-entry deduplicated history, with desktop-compatible Chinese error messages.
  `Store.createPlaylist`/`renamePlaylist`/`addTrackToPlaylist`/`removeTrackFromPlaylist`/
  `deletePlaylist`/`toggleFavorite`/`recordHistory` perform the read-modify-write under the shared
  lock.
- **Plugin schemas (M1-A scope).** `plugin-config/<id>.json` (JSON object, ≤512 KiB pretty UTF-8) and
  `plugin-permissions/<id>.json` (`PluginGrants`/`FileGrant`, modes `allow`/`ask`/`deny`) are defined
  and validated for plugin IDs, file-grant shape and directory syntax. Manifest-aware merging, host
  allow-lists, directory existence/canonicalization, secrets vault and audit log belong to M4.
- **Out of scope in M1-A:** SAF access, scanning, metadata/tag write-back, cover cache, M3U, Compose
  screens and plugin runtime wiring. Desktop-vs-Android differences and the desktop test parity table
  are in [`docs/parity-differences.md`](docs/parity-differences.md).

## M2 playback architecture notes

- **Main-thread discipline**: the engine state machine, UI state and MediaSession adapter run on the
  main thread. Settings/session/history reads and writes (including `JsonStore` fsync) plus startup
  session sanitization (`sourceExists`, guarded against main-thread calls) run on `PlaybackStorage`'s
  single serial IO executor. Playback load paths (play/next/previous/jump/retry) never probe the
  source synchronously: missing/denied sources arrive as asynchronous ExoPlayer errors mapped to
  `MISSING_SOURCE` / `PERMISSION_DENIED` with cause-chain fallbacks. The engine hands over immutable
  `SessionState` snapshots and receives completion callbacks on main; at most one write is in flight
  with one coalesced follow-up, failed writes keep the session dirty and retry after a 1 s throttle
  (including a paused retry job that re-arms after each tick while a retry is still pending, when the
  tick loop is not running), and history failures
  never change playback state. Service destroy serializes the final snapshot behind queued writes and
  awaits completion (bounded 0.5 s; an overrun continues on IO) before releasing the backend.
- **Startup restore**: the controller creates a default engine immediately, then loads settings, the
  sanitized session (source probes on IO) and history top asynchronously. If no user/system
  interaction happened meanwhile, the loaded state is applied on the main thread; if an interaction
  already happened, only persisted preferences the user has not already changed during startup (plus
  history top while history is untouched) are applied to the live engine, so a stale session restore
  never clobbers fresh state, user changes made during the startup window are not overwritten, and
  untouched preferences are not lost. Restore never starts playback.
- **Session gate**: `PlaybackService` remains exported for system media controllers; `onGetSession`
  authorizes only by the kernel-supplied `ControllerInfo.uid` (from `Binder.getCallingUid()`):
  callers under this app's own uid are allowed, otherwise `PackageManager.getPackagesForUid(callerUid)`
  must authoritatively map to this app's package (shared uid) or to a system media-controller package
  (`android`, `com.android.systemui`, `com.android.bluetooth`). Neither the client-reported
  `packageName` nor `ControllerInfo.isTrusted` is an authorization input: Media3 1.8.0 computes
  `isTrusted` through `MediaSessionManager.isTrustedForMediaControl`, whose enabled
  notification-listener branch compares only the client-reported package name against
  `enabled_notification_listeners` without checking the uid, so it can be obtained by a third-party
  app. Unknown/invalid uids, null/empty package lists or lookup failures fail closed.
- **Evidence boundaries**: D4's measured matrix and M2 differences are recorded in
  [`docs/parity-differences.md`](docs/parity-differences.md); raw emulator files (screenshots,
  UI hierarchy dumps, `dumpsys` outputs, AVD properties, crash log) are attached to the internal
  validation record and are not committed to this repository.

## Plugin runtime and local `.tupkg` spike

`core/plugin-host` implements the desktop ABI v2 contract (`docs/plugin-spec.md` in the desktop repo):
`memory`, `alloc`, `free`, `tuneunseal_call`; envelope `[u32 LE len][UTF-8 JSON]`; the five host functions
`http_request`, `log`, `config_get`, `secret_get`, `file_request`. Each call builds a fresh
`WasiPreview1` (no dirs/env/args, discarded stdio) and a fresh `Instance` with a 64 MiB linear-memory
cap; a watchdog interrupts the worker thread on timeout (default 30 s, configurable per call).

Real `.tupkg` packages are **never committed**. The local spike is reproducible only on a machine that
keeps the plugin distribution directory outside this repository:

```bash
./gradlew :core:plugin-host:connectedDebugAndroidTest \
  -PspikeDir=<local plugin dist dir>
```

`-PspikeDir` copies every `*.tupkg` file found in that directory into
`core/plugin-host/build/generated/spikeAssets` (untracked) and packages them into the *androidTest* APK
only. The instrumentation test discovers those packages at runtime, labels them anonymously as
`plugin-1..N`, and uses a generic configurable call threshold (default 1500 ms, overridable with the
instrumentation argument `spikeThresholdMs`). Without `-PspikeDir` the instrumentation test is skipped.
Synthetic WAT/WASM fixtures under `core/plugin-host/src/test/resources/wasm/` (each < 1 KiB, generated
for this project) exercise ABI/error/timeout/memory/isolation behavior in JVM unit tests and
instrumentation.

## Compliance baseline

- `LICENSE` (NO CLAUDE License 1.0, NCL-1.0), `NOTICE` copied verbatim from desktop v0.6.1.
- `PRIVACY.md`, `TERMS.md`, `COPYRIGHT.md`, `TAKEDOWN.md`, `SECURITY.md` adapted from desktop v0.6.1 with
  an explicit **Android 移植说明 / TODO(Android)** block. These are M0 baselines, not final legal text;
  M7 must review and re-version them.
- `THIRD_PARTY_NOTICES.md` generated by `tools/generate_third_party_notices.py` from CycloneDX SBOMs
  (currently 140 components, all Apache-2.0; `--check` fails on drift or missing licenses).
- `tools/sensitive_scan.py` fails closed on `.tupkg`/plugin ZIP/`plugin.wasm` artifacts, keystores/private
  keys, `.env`, `local.properties`, WASM outside the synthetic fixture allowlist, high-signal tokens,
  private repository/path markers and local absolute paths. It scans every text file including Markdown
  and supports an optional untracked local denylist file or environment variables for additional private
  terms; the default rules must pass without them.
- No audio sources, third-party protocols, decryption/export code, or plugin source exist in this repo.

## Documentation

- [`docs/adr/0001-tech-stack-and-plugin-runtime.md`](docs/adr/0001-tech-stack-and-plugin-runtime.md)
- [`docs/m2-design-spec.md`](docs/m2-design-spec.md)
- [`docs/m3-design-spec.md`](docs/m3-design-spec.md)
- [`docs/parity-differences.md`](docs/parity-differences.md)
- [`docs/spikes/0001-chicory-art.md`](docs/spikes/0001-chicory-art.md)
- Desktop alignment plan and full internal spike/validation evidence: Multica internal records and
  attachments (not stored in this repository).
