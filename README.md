# TuneUnseal for Android

Android baseline for TuneUnseal: a local-first music player and tool that does **not** bundle any music
content, audio source, third-party protocol or decryption/export capability. Online search is provided
only by user-installed WASM plugins (`.tupkg`) at runtime, under explicit host permissions.

**v0.1.0 has been released** (2027-01-02): [TuneUnseal Android v0.1.0](https://github.com/yyn0210/tuneunseal-android/releases/tag/v0.1.0)
covers M0–M4 plus the release workflow and does **not** include M5. The public `main` branch continues
M5 development (online search, 5-plugin integration, playback cache and downloads); M5 is not part of
v0.1.0, and the M5 milestone is not yet accepted (real 5-plugin integration, OS-09, still needs
independent verification in a private environment).

The current `main` development line is **M5 — online search, plugins integration, playback cache and
downloads** on top of the v0.1.0 / M4 baseline: the M0 engineering, compliance and CI baseline; M1
local library (M1-A persistent core, M1-B SAF library data layer, M1-C Compose local library UI); M2
playback/queue, Media3/MediaSession system integration, Player, Queue and Settings pages; M3 LRC lyrics
and offsets, full-screen immersive lyrics page, 10-band equalizer/7 presets/loudness levelling on a
Media3 `AudioProcessor` chain, 32-band PCM spectrum, and the Equalizer page; M4 `.tupkg`
validation/installation, Chicory 1.7.5 ABI v2 runtime, the five host functions
(http/log/config/secret/file), permissions/audit/config persistence, declarative Compose plugin UI,
and the plugin management page; and M5 online source discovery and settings, two-phase concurrent
search with filtering/hiding, cache-first playback with `plugin_data` passthrough, single/batch
downloads to MediaStore/SAF with a `dataSync` foreground service, best-effort cover embedding, the
Online tab and Settings online/download sections. Auto-update v2 (M6) and legal/final acceptance (M7)
are not implemented yet. Release engineering provides the tag-push GitHub Release workflow
(`.github/workflows/release.yml`, `push: tags: ['v*']` with a `workflow_dispatch` manual re-run) used
for v0.1.0; see [`docs/release-process.md`](docs/release-process.md) and the public release record
[`docs/releases/v0.1.0.md`](docs/releases/v0.1.0.md).

## Status and scope (M0 + M1 + M2 + M3 + M4 + M5)

- Application ID / package: `com.janeluo.tuneunseal`
- Device range: `minSdk 28` (Android 9+), `targetSdk 36`, `compileSdk 36`; arm64-v8a physical devices
  and x86_64 emulators; JDK 17, Gradle 8.14.3, AGP 8.13.2, Kotlin 2.2.21
- Modules: 10 `core/*` (incl. `core:designsystem`, `core:playback` and `core:online`) + 11
  `feature/*` + `app`; M2 implements `core:playback`, `feature:player`, `feature:settings`,
  `feature:home` mini-player integration and `app` playback wiring; M3 implements `feature:lyrics`,
  `feature:equalizer`, DSP and spectrum in `core:playback`/`core:model` and `app` playback wiring; M4
  implements `core:plugin-host` (package/runtime/host/permissions/audit/secrets), `feature:plugins`,
  `core:model` manifest/CLI model and `app` plugin wiring; M5 implements `core:online` (search/resolve/
  download contract and HTTP guard), `feature:online` (Online page and Settings sections), cover
  embedding in `core:library`, online settings in `core:model` and `app` online wiring (coordinator,
  download queue, MediaStore/SAF directories, `dataSync` foreground service, notifications); remaining
  feature modules stay placeholders until their milestones
- Build logic: convention plugins in `build-logic/`; version catalog in `gradle/libs.versions.toml`
- Plugin runtime: `core/plugin-host` implements ABI v2 on **Chicory 1.7.5** with full `WasiPreview1`,
  the five host functions, `PluginManager`, audit log, AES-256-GCM secret vault and OkHttp/SAF hosts;
  wired into the app in M4 (see "M4 plugin host and plugin management" below)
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
- **M4 plugin host v2 and plugin management**:
  - `core:model`: `PluginManifest.kt` validates `schema=tuneunseal.plugin.v2`, `api_version=2`,
    plugin ID, semver `version`/`min_app_version` (compared with desktop-parity host version
    `0.6.1`), name/description/author/homepage/license/icon limits, `capabilities`
    (`online-search`/`ui`/`cli` consistency), `permissions.network_hosts` host/wildcard rules,
    `ui` placement/actions and `ui.config` schema subset (`string`/`number`/`boolean`/`enum`/`path`/
    `secret`, ≤64 properties, defaults/required/limits, no secret defaults), `cli.commands`
    validation (reserved names, duplicates) and cross-plugin CLI conflict detection; grant helpers
    merge/normalize persisted grants with manifest defaults and compute the most restrictive
    network mode across matching host patterns. `PluginCli.kt` holds CLI arg/stdin/stdout limits
    and the debug CLI resolver.
  - `core:plugin-host`: safe `.tupkg` inspection (root `plugin.json` + declared `.wasm` entry +
    optional `icon.png`/`README.md`/`LICENSE`; ≤64 files, ≤64 MiB package/single/total, ≤512 KiB
    manifest, no directory entries/duplicates/zip-slip, `\0asm` magic + Chicory validation);
    staging + atomic rename install with same-ID overwrite confirmation (backup kept until success,
    preserved with a readable error if rollback restore fails; staging/partial target cleaned),
    cached scan with invalid-state entries that can be uninstalled, and uninstall cleanup (package,
    config, encrypted secrets, grants, `disabled_plugins` record) with audit. `PluginManager`
    provides enable/disable via `settings.json` `disabled_plugins`, manifest-aware grants with
    validation/normalization, `revokeAllGrants`, config validation/save (explicit empty required
    string/path rejected), secrets set/clear, per-call host ports that re-read grants from disk, and
    the debug CLI runner. Runtime: Chicory 1.7.5 with full `WasiPreview1` (no preopened dirs/env/
    args, stdin closed, stdio discarded), fresh `WasiPreview1` + `Instance` + `InvocationHostState`
    per call (no global runtime lock; per-call/thread-isolated state), 30 s timeout with worker
    isolation, 64 MiB `MemoryLimits`, ABI envelope validation and `log` limits (lines prefixed
    `[level] `, UTF-8-safe truncation to ≤4096 bytes with `…(已截断)` marker; ≤200 entries / ≤32 KiB
    with `(日志过多，已截断)` marker; invalid/oversized guest log buffers never fail the call).
  - Host functions: `http_request` (OkHttp 4.12.0, manual redirects up to 5 hops with per-hop
    allowlist/grant re-check, most-restrictive grant, audit with intermediate `redirect=NNN` and
    final `status=NNN`/`invalid_response`, `NetGuard` blocking localhost/private/loopback/CGNAT/
    link-local/ULA/multicast/TEST-NET-1/2/3/benchmark ranges plus 6to4/NAT64 embedded IPv4 with all
    DNS answers checked and pinned, 5 s connect/15 s total, 4 MiB response, ≤32 headers, ≤1 MiB
    body, no system cache/proxy; cleartext `http://` is blocked by Android's targetSdk 36 platform
    policy — no `usesCleartextTraffic` exception — so only `https://` hosts work on device, while
    JVM tests use `http://localhost` MockWebServer); `config_get` (schema defaults + valid saved
    non-secret values, secret key names only, ≤16 KiB); `secret_get` (declared secret keys only,
    ≤8 KiB, AES-256-GCM in `plugin-config/<id>.secrets.json` with AAD `<plugin_id>:<key>`, Android
    Keystore master key `tuneunseal.plugin.secrets.master.v1`, fail-closed `secret_unavailable` on
    keystore/unexpected failure preserving the ciphertext file, data corruption only moves the file
    to `.corrupt*`, fsync + atomic writes, plaintext never on disk/log/audit);
    `file_request` (D-FILE independent virtual roots `/grants/<index>/<relative>` matching the
    persisted grant directory order, rejects `.`/`..`/empty segments/backslashes/NUL/out-of-range
    roots, symlink-escape checks; SAF tree URIs or app-private `filesDir/plugin-files`; read/write
    ≤16 MiB, list ≤500 entries, 24 MiB request JSON). Audit `plugin-audit.log` is JSON Lines
    `{ts_ms, plugin_id, event, target, decision, detail?}` with 2 MiB rotation keeping one backup,
    corrupt-line skipping, no secret/body/content logging, and a recent-entries view.
  - `feature:plugins` + `app`: plugin management page (route `plugins`, bottom navigation
    `Plugins` tab and Settings → Plugins entry) with list fields (name/ID/version/author/
    description/capabilities/network hosts/file permissions/status), invalid-state reasons,
    enable switch, two-step uninstall confirmation, permission editor (per-host/per-file mode chips,
    SAF directory grants, apply, revoke-all confirmation), `ui.config` form (string/number/boolean/
    enum/path — `path_type=file` uses the `OpenDocument` single-file picker, `directory`/`any` use
    `OpenDocumentTree` — secret write-only with set/clear and never echoed), declarative
    actions (`{"action":"<id>","config":{...}}`, optional confirm, result/logs dialog; settings-slot
    results surface via app-level snackbar), recent audit list, and install wizard (SAF `.tupkg`
    picker, per-item permission modes + directory grants, overwrite warning/confirm). Declarative
    UI slots map `sidebar`/`toolbar`/`tools.page` to the Plugins page entries section and
    `settings.section` to a Settings slot; no HTML/JS/WebView is used and plugins without `ui`
    render no empty entry. Foreground `ask` prompts use a Compose dialog (allow once for the current
    call / always allow / deny, 25 s timeout — shorter than the 30 s call timeout — cancelled on
    background); "always allow" is offered only when all matching declared host patterns are
    effective `ASK` (no overlapping `DENY`), persists ALL matching declared patterns as `allow`, and
    keeps the dialog open with an error message (`plugins_perm_always_failed`) if persistence fails.
    Background or non-interactive calls (`PluginInvocation.interactive=false`, including the debug
    CLI) resolve `ask` to `permission_required` plus a deny audit entry. All manager operations from
    UI (scan, install preview/install, uninstall, enable, grants, config, secret, slot scans) run on
    `Dispatchers.IO` with loading/error states, so a pending foreground prompt or disk I/O never
    blocks the UI thread. en (default) + zh-rCN strings (95 keys each in `feature:plugins`, checked
    by `PluginStringsParityTest`), light/dark Material3 theme, ≥48dp controls, headings/content
    descriptions, FlowRow wrapping for 2.0x font scale and centered max-width content for wide
    screens.
  - Debug-only host call entry (D-CLI): `PluginCliDebugReceiver` in `app/src/debug` exports
    `com.janeluo.tuneunseal.DEBUG_PLUGIN_CLI` (`am broadcast --es command <name> [--es stdin ...]`,
    args via string-array extra `args`), logs JSON result under tag `PluginCliDebug` and returns it
    as broadcast result; it is protected by the debug-only signature permission
    `com.janeluo.tuneunseal.permission.DEBUG_PLUGIN_CLI`, so plain `adb shell am broadcast` is
    rejected and local calls use `adb shell run-as com.janeluo.tuneunseal am broadcast --user 0 ... --receiver-foreground`
    (or debug instrumentation). CLI runs non-interactively regardless of foreground state. Release
    builds do not include the receiver, permission or any terminal CLI. Android has no
    desktop-style plugin terminal CLI.
  - Dependencies: added `okhttp 4.12.0` (runtime), `mockwebserver 4.12.0` (unit tests only) and
    `androidx.documentfile 1.0.0` to the version catalog, SBOM and notices.
- **M5 online search, plugins integration, playback cache and downloads**:
  - `core:online`: `OnlineModels.kt`/`OnlineContract.kt` (`tuneunseal.online.v1` search/resolve
    contract, response validation, URL policy, `plugin_data` opaque passthrough, hidden-reason and
    trial-clip classification, filter/size helpers), `OnlineSources.kt` (discovery of valid, enabled
    `online-search` plugins sorted by id/name, availability classification, settings normalization),
    `OnlineService.kt` (two-phase search: per-source concurrent stage A with per-source error
    isolation and incremental preview, stage B probe up to 12 workers sharing a 15 s budget with 6 s
    per-row timeout; cache-first `acquireOnlineAudio`; `downloadOnlineTrack` with HTTP 2xx /
    `Content-Length` consistency / 32 KiB–100 MiB / explicit non-audio `Content-Type` rejection and
    temp cleanup), `OnlineDownloads.kt` (file-name sanitizing, reserved names, unique
    non-overwriting release, temp `.tuneunseal-<token>.part`), `OnlineCover.kt` (cover fetch
    validation), and `OnlineNetGuard.kt`/`GuardedHttpClient.kt` (direct HTTP with per-hop
    private-network blocking including 6to4 `2002::/16` and NAT64 `64:ff9b::/96` embedded IPv4,
    DNS pinning, redirect cap and timeouts; clear-text platform policy applies as in M4).
  - `core:library`: `CoverEmbedder.kt` + `TagWriter.applyCover/verifyCover` write MP3/FLAC/WAV/MP4/OGG
    covers through a temp sibling with read-back verification; unsupported/corrupt containers leave
    original bytes untouched and return a cover warning.
  - `core:model`: `Settings` adds `online_sources`, `online_sources_set`, `online_limit` (default 20,
    clamped 5–50, deduped, unset means all, explicit empty selection persisted, unknown IDs retained)
    and SAF tree URI acceptance for `download_dir`.
  - `feature:online`: Online page (search field, validation/status banners, download-folder row,
    empty states with "Open Plugins", source chips + select all/none + per-source limit slider,
    filter/hide summary/show-unplayable toggle, wide table vs narrow cards, row select/play/download
    with statuses and cover warnings, batch download + progress) and Settings online/download
    sections (sources, limit, effective download path + default/custom badge, folder picker, restore
    default).
  - `app`: 5th bottom destination `Online`; `OnlineCoordinator` (plugin-source refresh on plugin
    changes/route/resume, search generation cancellation, cache-first playback through
    `PlaybackController.playQueue`, single/batch download enqueue + foreground service start),
    `OnlineDownloadQueue` (per-batch 3-way concurrency, in-flight dedupe, batch continues on failure,
    `clearFinishedRows` on new search), `AndroidDownloadDirectories` (MediaStore
    `Download/TuneUnseal` on API 29+, app-private `filesDir/downloads` on API 28, SAF tree with
    persisted permission, unique ` (n)` names, serialized publish), `DownloadDirPlanning` (pure
    fallback/display helpers), `OnlineDownloadService` (`dataSync` foreground service with ongoing
    progress and completion notifications, graceful degradation when notification permission is
    denied), and `OnlineDownloadNotifications` snapshot formatting.
  - Docs: [`docs/m5-design-spec.md`](docs/m5-design-spec.md) records OS-01..OS-09 behavior, decisions,
    test mapping, emulator evidence and unverified items.
- **Permissions**: the app manifest declares `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`,
  `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, (M5) `FOREGROUND_SERVICE_DATA_SYNC`,
  `WAKE_LOCK` (`WAKE_LOCK` is used by ExoPlayer `setWakeMode(C.WAKE_MODE_LOCAL)` for local playback)
  and (M4) `INTERNET` for plugin `http_request` and M5 online search/audio downloads —
  `FOREGROUND_SERVICE_DATA_SYNC` is the only permission M5 adds. Default downloads use
  `MediaStore.Downloads/TuneUnseal` on API 29+ (no storage permission), app-private
  `filesDir/downloads` on API 28, or a user-picked SAF tree with persisted read/write permission.
  The merged APK additionally
  carries `ACCESS_NETWORK_STATE` contributed by `androidx.media3:media3-common` (transitive since
  M2), plus androidx's `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` signature permission; no
  storage/media/location/record/phone permissions; `allowBackup="false"` is kept. Local audio is accessed only through M1 SAF grants or
  app-accessible paths; plugin file access uses SAF tree grants or app-private `plugin-files`.
- **Secrets, backup and migration**: plugin secrets are encrypted with AES-256-GCM under an
  Android Keystore master key that never leaves the Keystore; ciphertext lives in app-private
  `plugin-config/<id>.secrets.json` (temp file + fsync + atomic move). Because `allowBackup="false"`
  and the Keystore key is not backed up or migrated, secrets do not survive system backup restore,
  device migration, app data clear, reinstall or factory reset (they show as not set and must be
  re-entered). Data corruption (short ciphertext < 16-byte tag, invalid base64/nonce, AEAD tag/AAD
  mismatch) moves the file to `.corrupt*` and treats secrets as unset; Keystore/provider
  unavailability or unexpected failures fail closed with `secret_unavailable` and preserve the
  ciphertext file. Plaintext is never written to disk, logs, audit or config JSON, and the UI only
  shows set/not-set with save/clear actions.
- **M4 default decisions and limits**: D3 Chicory 1.7.5 (no wasmtime switch); D-FILE independent
  `/grants/<index>/<relative>` virtual roots per granted directory; D-ASK foreground dialog /
  background deny+audit; D-CLI debug-only entry; secrets via Android Keystore, not backed up or
  migrated. Known schema tension kept for desktop compatibility: persisted non-`allow` file grants
  drop directories (desktop `normalize_file_grant` semantics), so an `ask` grant without granted
  directories returns `path_not_allowed` with a management hint; granting directories requires
  `allow` (or direct host-grant wiring in tests). `min_app_version` is compared against desktop
  baseline `0.6.1` rather than the Android `versionName` (`0.1.0-dev`). Details in
  [`docs/m4-design-spec.md`](docs/m4-design-spec.md).
- **M5 default decisions and limits**: downloads run in a `dataSync` foreground service with an
  ongoing progress notification and a completion notification (if `POST_NOTIFICATIONS` is denied on
  Android 13+, downloads continue and status is shown in the Online page instead); API 29+ default
  is `MediaStore.Downloads/TuneUnseal`, API 28 falls back to app-private `filesDir/downloads`;
  custom folders use `ACTION_OPEN_DOCUMENT_TREE` with persisted read/write grants; `download_dir`
  accepts a SAF tree URI (desktop absolute paths are still accepted by the shared schema but ignored
  on Android with a fallback to default); playback uses cache-first "download then play"
  (`cacheDir/remote/<source_id>/<hash>.<ext>`, `<32 KiB` rejected as tone/clip, >100 MiB rejected);
  cover embedding is best-effort and failures surface as "downloaded, but cover embedding failed"
  without blocking the audio file. `plugin_data` is passed through opaquely from search to resolve,
  playback and download. Details in [`docs/m5-design-spec.md`](docs/m5-design-spec.md).
- **Decisions and measured differences**: D5 — Android preserves pitch when changing speed (desktop
  shifts pitch); invalid `playback_speed` falls back to `1.0`. D4 (resolved, option A) — on the API
  34 x86_64 emulator MP3/FLAC/WAV/OGG Vorbis/AAC M4A/AAC MP4/ALAC M4A play; AIFF is
  `UNSUPPORTED_FORMAT` with a localized error card, accepted as a Media3 limitation and no FFmpeg
  extension added. Full matrix and other Android differences:
  [`docs/parity-differences.md`](docs/parity-differences.md); M2 design/behavior spec:
  [`docs/m2-design-spec.md`](docs/m2-design-spec.md); M3 design/behavior spec:
  [`docs/m3-design-spec.md`](docs/m3-design-spec.md); M4 design/behavior spec:
  [`docs/m4-design-spec.md`](docs/m4-design-spec.md); M5 design/behavior spec:
  [`docs/m5-design-spec.md`](docs/m5-design-spec.md)
- **Tests and checks**: 638 JVM unit tests across all modules (core:model 74, core:store 68,
  core:library 90, core:designsystem 21, core:online 76, core:playback 101, core:plugin-host 80,
  feature:online 9, feature:plugins 8, app 111) — M1–M4's 517 tests are unchanged and M5 adds 121;
  debug APK, Android Lint (0 errors; warnings are pre-existing version/deprecation/inlined-API
  notices; `dataSync` and notification constants remain `InlinedApi` warnings because minSdk is 28),
  CycloneDX SBOM/notices (146 components, all Apache-2.0), sensitive scan and scanner regression
  tests (17 tests) pass locally. Emulator verification for M5 uses the isolated dedicated test AVD
  `tuneunseal_verify_api34` (API 34 x86_64, never the daily emulator) with a local synthetic
  online-search example `.tupkg` (built from the allowlisted synthetic wasm fixture, not committed
  or attached): Online tab empty/ready/disabled states, source refresh on install/enable/disable,
  empty-query and no-source validation, per-source search error isolation, Settings online source
  and download sections, SAF custom folder selection + persistence + restore default, en/zh and
  font scale; screenshots and UI hierarchy dumps are attached to the PRODUCT-195 validation record.
  Real 5-plugin integration (OS-09) and successful network download/notification/MediaStore
  publishing were not verified in the public environment (private `.tupkg` packages are unavailable
  and loopback/private hosts are blocked by `OnlineNetGuard`); see
  [`docs/m5-design-spec.md`](docs/m5-design-spec.md) §10 and `docs/parity-differences.md`. M4
  verification (plugin install wizard, permissions/config/actions/audit, debug CLI receiver) and M3
  verification used the same isolated AVD.
- **Release builds** are **unsigned by default** (no keystore exists in the repo or CI); optional
  release signing can be enabled only through GitHub Actions Secrets, and `AUTO_INSTALL_ENABLED=false`
- Release workflow: `.github/workflows/release.yml` is triggered by pushing a `v*` tag (and keeps
  `workflow_dispatch` as a manual re-run entry); pushing `vX.Y.Z` builds and publishes the GitHub
  Release automatically, while an existing Release for the same tag fails closed. It verifies the tag
  format, that the tag commit is on `origin/main`, runs the quality gates, builds release and debug
  APKs with the tag version, publishes the GitHub Release and always attaches a debug-signed preview
  APK. See [`docs/release-process.md`](docs/release-process.md) and
  [`docs/release-notes-v0.1.0.md`](docs/release-notes-v0.1.0.md)
- CI: `.github/workflows/ci.yml` runs build, unit tests, lint, SBOM/notices check, sensitive scan and
  its regression tests (read-only permissions; unchanged by the release workflow)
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
4. **M4 limitations**: Android has no desktop-style plugin terminal CLI; only debug builds include
   the exported ADB/instrumentation receiver (`PluginCliDebugReceiver`) and release builds have no
   hidden CLI. Plugin `ask` grants are prompted only while a foreground Activity is visible; in the
   background (or via the non-interactive debug entry) they resolve to deny + audit. Persisted
   non-`allow` file grants carry no directories (desktop schema semantics), so `ask` file requests
   need a directory grant and an `allow` mode to persist one; management UI explains this. Secret
   values are bound to the Android Keystore and do not survive backup restore, device migration,
   data clear, reinstall or factory reset. Plugin logs are per-call only (not persisted). The
   offline JVM tests use MockWebServer and synthetic wasm fixtures; real 5-plugin loading/search
   against private `.tupkg` packages is an independent local verification (not in the public repo
   or CI). The debug CLI receiver is protected by a debug-only signature permission, so local
   verification uses `adb shell run-as com.janeluo.tuneunseal am broadcast --user 0 ...`; plain shell
   broadcasts are rejected. Android's targetSdk 36 cleartext policy blocks plugin `http://`
   requests (`http_error`); only `https://` hosts work on device. Emulator screenshots/UI dumps are
   cross-checked by the agent (it cannot view rendered images directly).
5. **M5 limitations**: real integration with the 5 official private `.tupkg` plugins (OS-09: search,
  resolve, playback cache, download and cover embedding per source) is **not verified** in the
  public repo/CI because private plugin packages and credentials are absent; synthetic fixture
  coverage verifies the host contract, runtime, UI states and download pipeline. Production
  `OnlineNetGuard` blocks loopback/private hosts, so emulator E2E cannot download audio from a
  local mock server; successful network download, foreground-service notifications and MediaStore
  publishing are covered by JVM tests/code review and require real public hosts + physical/manual
  verification. Online search results from a disabled/uninstalled plugin are hidden until a source
  is enabled again (selection and limit are retained). SAF destinations cannot hard-link, so unique
  naming relies on serialized publish checks; a process crash between publish steps could leave a
  partial file, and downloads are not resumable (no range resume, no queue management UI).
6. **Known parity differences** are recorded honestly in
   [`docs/parity-differences.md`](docs/parity-differences.md) (D5 pitch behavior, D4 AIFF on the
   measured emulator, no tray/global hotkeys, Android background/SAF constraints, exported
   MediaSessionService restricted by `PlaybackControllerAccess`, process-lifetime noisy receiver,
   asynchronous persistence semantics).
7. `local.properties`, `.tupkg`, keystores and grading/test reports are git-ignored and never committed;
   no binary audio fixtures are committed.

## Repository layout

```
app/                         Application shell (single Activity, Compose nav, M2 playback wiring,
                             M4 plugin host wiring + debug-only PluginCliDebugReceiver)
core/
  model/                     Domain models, settings/session/playlist rules, plugin manifest/CLI schema (M1-A/M4)
  store/                     JSON persistence kernel (JsonStore, Store, field-level codecs) (M1-A)
  library/                   SAF scan/import, metadata, tag writeback, covers, M3U (M1-B)
  designsystem/              Design tokens, shared components, playback UI, en/zh strings (M1-C/M2)
  playback/                  Pure playback engine, queue, sleep timer, focus policy (M2), DSP/FFT/spectrum (M3)
  plugin-host/               Chicory 1.7.5 WASM plugin runtime + ABI v2 host, package install, host
                             functions (http/file/config/secret/log), permissions, audit, secrets (M4)
  online/                    Online search/resolve/download contract, online settings, cache/download pipeline (M5)
  update/                    Signed update checker/installer (M6+)
  legal/                     Legal documents and first-run gate (M7)
feature/
  home, library, playlists, search          M1-C Compose pages (+ M2 mini-player host)
  player, settings                          M2 Player/Queue and Settings pages (+ M4 plugin settings slot)
  lyrics, equalizer                           M3 Immersive lyrics and Equalizer pages
  plugins                                     M4 Plugin management page, config form, permission prompt
  online                                      M5 Online search page and Settings online/download sections
  update                                      placeholder (M6)
build-logic/                 Convention plugins (application/library/library+compose)
gradle/libs.versions.toml    Version catalog
tools/                       third-party notices generator + fail-closed sensitive scan + scan tests
docs/adr/                    Architecture decision records
docs/m2-design-spec.md       M2 design and behavior specification
docs/m3-design-spec.md       M3 lyrics/DSP/spectrum design and behavior specification
docs/m4-design-spec.md       M4 plugin host v2 and plugin management design and behavior specification
docs/release-process.md      Tag-push GitHub Release runbook, signing secrets, v0.1.0 release record and post-release checks
docs/release-notes-v0.1.0.md Release notes used by the tag-push release workflow for v0.1.0
docs/releases/v0.1.0.md      Public v0.1.0 release record (tag, commit, workflow run, assets, scope, checksums)
docs/m5-design-spec.md       M5 online search, plugins integration, playback cache and downloads spec
docs/spikes/                 Recorded generic spike conclusions
docs/parity-differences.md   Desktop v0.6.1 vs Android differences and test parity
```

## Releases

**v0.1.0 has been released** on 2027-01-02:
[TuneUnseal Android v0.1.0](https://github.com/yyn0210/tuneunseal-android/releases/tag/v0.1.0)
(published `2027-01-02T10:44:42Z`; tag `v0.1.0` at commit `189276c9c11eeac5f6ea916f00717f4d2ec5b8e8`;
release workflow run [`53285807614`](https://github.com/yyn0210/tuneunseal-android/actions/runs/53285807614)
**success**; `main` push CI run `53285760101` **success**). v0.1.0 covers M0–M4 plus the release
workflow and does **not** include M5 (online search/5-plugin integration/playback cache/downloads),
M6 auto-update v2 or M7. M5 is the current development line and is not part of v0.1.0. See
[`docs/releases/v0.1.0.md`](docs/releases/v0.1.0.md) for the public release record.

The repository currently has 0 release-signing Secrets, so v0.1.0 was published as an **unsigned
release APK/AAB plus a debug-signed preview APK**. The 14 actual Release assets (authoritative list:
the GitHub Release page and `SHA256SUMS.txt`) are:

- `tuneunseal-v0.1.0-unsigned.apk` — unsigned release APK (R8 minified + resource shrunk);
  **not directly installable** (`INSTALL_PARSE_FAILED_NO_CERTIFICATES`), only for size/content checks
  and later signing preparation
- `tuneunseal-v0.1.0-unsigned.aab` — unsigned Android App Bundle (not installable)
- `tuneunseal-v0.1.0-debug.apk` — **debug-signed preview package**: installable for preview only,
  debuggable, contains the debug-only `PluginCliDebugReceiver`, **not production-signed** and not for
  distribution
- `tuneunseal-v0.1.0-sbom-app.json`, `tuneunseal-v0.1.0-sbom-plugin-host.json` — CycloneDX SBOMs
- `THIRD_PARTY_NOTICES.md`, `LICENSE`, `NOTICE`, `PRIVACY.md`, `TERMS.md`, `COPYRIGHT.md`,
  `TAKEDOWN.md`, `SECURITY.md` — third-party notices and compliance documents
- `SHA256SUMS.txt` — SHA-256 checksums for every other asset

`tuneunseal-v0.1.0.apk` and `tuneunseal-v0.1.0.aab` are **not generated** because no complete set of
release-signing Secrets is configured; signed assets (`tuneunseal-<tag>.apk`/`.aab`) are produced only
by future tag releases once all four Secrets are configured. Verify downloaded assets with
`SHA256SUMS.txt`:

```bash
sha256sum -c SHA256SUMS.txt        # Linux
shasum -a 256 -c SHA256SUMS.txt    # macOS
```

Use the GitHub Release asset list and `SHA256SUMS.txt` as the authoritative source for assets and
checksums. See [`docs/release-process.md`](docs/release-process.md) for the runbook and
[`docs/release-notes-v0.1.0.md`](docs/release-notes-v0.1.0.md) for the release notes.

## Building

Requirements: JDK 17 (`JAVA_HOME`), Android SDK with platform 36 and build-tools 36.0.0. If the SDK is
not in `ANDROID_HOME`, create an untracked `local.properties` with `sdk.dir=...`.

```bash
./gradlew :app:assembleDebug          # debug APK -> app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest           # JVM unit tests (all modules; 638 total)
./gradlew lintDebug                   # Android Lint (all modules; 0 errors)
./gradlew :app:assembleRelease        # release APK (unsigned unless signing inputs are set; R8 minified + resource shrinking)
./gradlew :app:bundleRelease          # release AAB (same signing rules)
./gradlew sbom                        # CycloneDX SBOMs for :app and :core:plugin-host
./gradlew clean assembleDebug testDebugUnitTest lintDebug sbom

# Release-style build for a tag (versionName/versionCode overrides; defaults stay 0.1.0-dev / 1)
./gradlew :app:assembleRelease :app:bundleRelease :app:assembleDebug \
  -PversionName=0.1.0 -PversionCode=1 --console=plain
```

Compliance checks:

```bash
python tools/generate_third_party_notices.py          # rewrite THIRD_PARTY_NOTICES.md from SBOMs
python tools/generate_third_party_notices.py --check  # CI drift + missing-license check
python tools/test_sensitive_scan.py                   # regression tests for the sensitive scanner
python tools/sensitive_scan.py                        # fail closed on artifacts/keys/secrets/private markers
```

### Release signing

By default the repository still has **no keystore and no default signing configuration**.
`:app:assembleRelease` produces `app/build/outputs/apk/release/app-release-unsigned.apk` (and
`:app:bundleRelease` an unsigned AAB); that APK is **not installable** and is only for local size/content
checks. `AppConfig.AUTO_INSTALL_ENABLED` remains `false`.

Release signing is **optional** and enabled only when all four inputs are present, via environment
variables (used by `.github/workflows/release.yml`, where the keystore is decoded from GitHub Secrets
into `$RUNNER_TEMP` at runtime) or matching Gradle properties:

| Environment variable | Gradle property | Meaning |
| --- | --- | --- |
| `TUNEUNSEAL_RELEASE_KEYSTORE` | `tuneunsealReleaseKeystore` | Path to the keystore file (never inside the repo) |
| `TUNEUNSEAL_RELEASE_KEYSTORE_PASSWORD` | `tuneunsealReleaseKeystorePassword` | Keystore password |
| `TUNEUNSEAL_RELEASE_KEY_ALIAS` | `tuneunsealReleaseKeyAlias` | Key alias |
| `TUNEUNSEAL_RELEASE_KEY_PASSWORD` | `tuneunsealReleaseKeyPassword` | Key password |

When all four are set, the `release` build type gets a release signing config and produces
`app-release.apk` / `app-release.aab`; with none set it stays unsigned; a local Gradle build with only
some set fails closed. In the release workflow, missing or incomplete GitHub Actions Secrets leave the
release unsigned (incomplete secrets also emit a warning). Secrets/keystores are never committed,
logged, uploaded as artifacts or attached to a Release. The GitHub Actions Secrets names used by the
workflow are `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS` and
`RELEASE_KEY_PASSWORD` (all four enable signing).

Release builds are published by pushing a `vX.Y.Z` tag that exists on `origin/main` to
`.github/workflows/release.yml` (`push: tags: ['v*']`); pushing the tag automatically builds and
creates the GitHub Release. `workflow_dispatch` with an explicit `tag` input remains as a manual
re-run entry, and an already existing Release for the same tag fails closed (never overwritten).
Version names/codes are overridden with `-PversionName=X.Y.Z -PversionCode=<n>`; debug builds keep the
`-debug` suffix (e.g. `0.1.0-debug`). The workflow always attaches a debug-signed preview APK for
installable previews; see [`docs/release-process.md`](docs/release-process.md) for the full runbook
(tag push trigger, v0.1.0 baseline excluding M5, secret rotation/cleanup and post-release verification),
and [`docs/release-notes-v0.1.0.md`](docs/release-notes-v0.1.0.md) for the v0.1.0 asset list and scope.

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
  allow-lists, directory existence/canonicalization, secrets vault and audit log were added in M4
  (`PluginManager`, `PluginSecretVault`, `AndroidKeystoreSecretCipher`, `PluginAuditLog`).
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

## Plugin runtime (M4) and local `.tupkg` spike

`core/plugin-host` implements the desktop ABI v2 contract (`docs/plugin-spec.md` in the desktop repo):
`memory`, `alloc`, `free`, `tuneunseal_call`; envelope `[u32 LE len][UTF-8 JSON]`; the five host functions
`http_request`, `log`, `config_get`, `secret_get`, `file_request`. Each call builds a fresh
`WasiPreview1` (no dirs/env/args, stdin closed, discarded stdio) and a fresh `Instance` with a 64 MiB
linear-memory cap; a watchdog interrupts the worker thread on timeout (default 30 s, configurable per
call). M4 adds `PluginManager` (`.tupkg` install/uninstall/enable/grants/config/secrets/audit/call),
OkHttp `http_request` with manual redirects and per-hop NetGuard checks, D-FILE `/grants/<index>/...`
virtual roots over SAF/app-private document IO, AES-256-GCM secrets keyed by Android Keystore,
`plugin-audit.log` JSON Lines with rotation, and the Compose plugin management UI (see
[`docs/m4-design-spec.md`](docs/m4-design-spec.md) and "M4 plugin host v2 and plugin management" above).
`INTERNET` is the only permission M4 adds and is used solely by `http_request`.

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

## Online search, playback cache and downloads (M5)

`core:online` implements the `tuneunseal.online.v1` plugin contract on top of the M4 plugin runtime:
online sources are valid, enabled plugins declaring `online-search`, sorted by id/name; searches run
stage A per source concurrently with incremental results and per-source error isolation, then stage
B probes rows missing format/size with up to 12 concurrent `resolve` calls sharing a 15 s budget.
Results are filtered locally (multi-keyword AND plus `song:`/`artist:`/`album:` prefixes), missing
fields render as `—`/unknown, and unplayable or trial-clip rows are hidden by default with a summary
and a "show unplayable" toggle. `plugin_data` passes through opaquely from search to resolve, playback
and download.

Playback is cache-first: audio is fetched by the host direct HTTP client with per-hop `NetGuard`
checks into `cacheDir/remote/<source_id>/<hash>.<ext>` (`.part` then rename; replay reads the cache
without network) and handed to Media3 via `PlaybackController.playQueue`. Downloads run single or
batch in `OnlineDownloadService` (`dataSync` foreground service, 3 concurrent per batch, in-flight
dedupe, failures isolated; overlapping enqueues stop the service with the latest start id and the
completion notification is posted at most once) to MediaStore `Download/TuneUnseal` (API 29+),
app-private `filesDir/downloads` (API 28) or a user-selected SAF tree with persisted permission.
Files are validated (HTTP 2xx, `Content-Length`, 32 KiB–100 MiB, rejecting explicit non-audio
`Content-Type`), staged as `.part`,
published under unique non-overwriting names (` (n)`), and get a best-effort embedded cover whose
failure only adds a warning. The `Online` bottom tab hosts search/results and links empty states to
plugin management; Settings adds online sources/limit and download-folder sections. Full behavior,
test mapping and unverified items are in [`docs/m5-design-spec.md`](docs/m5-design-spec.md).

## Compliance baseline

- `LICENSE` (NO CLAUDE License 1.0, NCL-1.0), `NOTICE` copied verbatim from desktop v0.6.1.
- `PRIVACY.md`, `TERMS.md`, `COPYRIGHT.md`, `TAKEDOWN.md`, `SECURITY.md` adapted from desktop v0.6.1 with
  an explicit **Android 移植说明 / TODO(Android)** block. These are M0 baselines, not final legal text;
  M7 must review and re-version them.
- `THIRD_PARTY_NOTICES.md` generated by `tools/generate_third_party_notices.py` from CycloneDX SBOMs
  (currently 146 components, all Apache-2.0; `--check` fails on drift or missing licenses). The
  M4 additions are OkHttp 4.12.0, Okio 3.6.0, `androidx.documentfile` 1.0.0 and Kotlin stdlib 1.9.10
  transitives; the generator has explicit `LICENSE_OVERRIDES` for POMs whose `<licenses>` metadata is
  missing and all resolved licenses are checked to be Apache-2.0.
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
- [`docs/m4-design-spec.md`](docs/m4-design-spec.md)
- [`docs/m5-design-spec.md`](docs/m5-design-spec.md)
- [`docs/release-process.md`](docs/release-process.md)
- [`docs/releases/v0.1.0.md`](docs/releases/v0.1.0.md)
- [`docs/release-notes-v0.1.0.md`](docs/release-notes-v0.1.0.md)
- [`docs/parity-differences.md`](docs/parity-differences.md)
- [`docs/spikes/0001-chicory-art.md`](docs/spikes/0001-chicory-art.md)
- Desktop alignment plan and full internal spike/validation evidence: Multica internal records and
  attachments (not stored in this repository).
