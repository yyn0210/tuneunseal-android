# TuneUnseal for Android

Android baseline for TuneUnseal: a local-first music player and tool that does **not** bundle any music
content, audio source, third-party protocol or decryption/export capability. Online search is provided
only by user-installed WASM plugins (`.tupkg`) at runtime, under explicit host permissions.

This repository is at **M1 — local library milestone (M0 baseline + M1-A persistent core + M1-B
local library data layer + M1-C Compose local library UI)**: a multi-module Gradle skeleton, a
single-Activity Compose shell, compliance baseline documents, CI, a recorded Chicory/ART spike,
(M1-A) domain models, JSON persistence kernel and playlist CRUD in `core/model` and `core/store`,
(M1-B) SAF library scanning/import, metadata parsing, tag edit writeback, cover cache and M3U/M3U8
import/export in `core/library`, and (M1-C) shared design tokens/components in
`core/designsystem` plus the Home, local library (songs/albums/artists/recent/favorites), playlists,
global search and tag editor pages hosted by `app`. Playback/queue (M2+), lyrics/DSP (M3+), plugin
runtime UI (M4+) and online search/download (M5+) are not implemented yet. The full Android plan
lives in the PRODUCT-122 alignment plan; this README describes only what exists in this repository
today.

## Status and scope (M0 baseline + M1-A/B/C)

- Application ID / package: `com.janeluo.tuneunseal`
- Device range: `minSdk 28` (Android 9+), `targetSdk 36`, `compileSdk 36`; arm64-v8a physical devices
  and x86_64 emulators; JDK 17, Gradle 8.14.3, AGP 8.13.2, Kotlin 2.2.21
- UI: single `MainActivity` with a Compose Material 3 shell (dark/light theme, English +
  `values-zh-rCN` resources); M1-C local library screens are implemented (`feature/home`,
  `feature/library`, `feature/playlists`, `feature/search`); the remaining feature modules stay
  placeholders until their milestones
- Modules: 9 `core/*` (incl. `core:designsystem`) + 11 `feature/*` + `app` (all wired)
- Build logic: convention plugins in `build-logic/`, version catalog in `gradle/libs.versions.toml`
- Plugin runtime: `core/plugin-host` implements ABI v2 on **Chicory 1.7.5** with full `WasiPreview1`
- M1-A persistent core (`core/model`, `core/store`): desktop v0.6.1-compatible JSON schemas for
  `settings.json`, `library.json`, `playlists.json`, `favorites.json`, `history.json`, `session.json`,
  `lyric_offsets.json`, `plugin-config/<id>.json`, `plugin-permissions/<id>.json`; atomic/corrupt-safe
  `JsonStore`; playlist/favorites/history pure logic and persisted CRUD; 101 JVM unit tests
  (`core/model` 37, `core/store` 68); differences documented in
  [`docs/parity-differences.md`](docs/parity-differences.md)
- M1-B local library data layer (`core/library`): SAF tree scanning with a persisted tree grant and
  recursive walk, plus `ACTION_OPEN_DOCUMENT` multi-file imports whose per-document read grants are
  persisted via `takePersistableUriPermission` on import and released when the single-file entry is
  removed (tree grants are released with the root); single background task, canonical SAF URI
  identity (plain document URIs under a tree are normalized to tree-scoped document URIs),
  dedupe and refresh; self-built metadata parser (MP3 ID3v1/v2.2–v2.4, FLAC, MP4 `ilst`, Ogg
  Vorbis/Opus, WAV ID3/INFO) with `MediaMetadataRetriever` fallback and GBK/UTF-8 repair;
  same-directory `.lrc` priority; `cacheDir/covers/` cover cache; temp → verify → replace/rename tag
  writeback with rollback and sidecar `.lrc` sync (preserves unmanaged ID3v2 frames and existing
  covers, re-encoding ID3v2.4 text frames to v2.3; AAC/AIFF/AIF/ALAC rejected); extension-only
  encrypted container skip; M3U/M3U8 import/export with `content://` URI lines (D-M3U); read-only
  editability/inspection helpers (encrypted/unsupported/missing/not-in-tree/read-only/editable,
  size, local source label, `.lrc` vs embedded lyrics source) and structured scan/M3U skip reasons;
  86 JVM unit tests in `core:library`; differences and desktop-test parity in
  [`docs/parity-differences.md`](docs/parity-differences.md)
- M1-C local library UI (`core:designsystem` + `feature/home`, `feature/library`,
  `feature/playlists`, `feature/search` + `app`): design tokens (dark/light schemes, typography,
  spacing, shapes), reusable components (TrackRow with checkbox/toggleable selection semantics,
  sheets, dialogs, empty/error/loading states, responsive helpers), and the M1 page set — Home,
  local songs/albums/artists, album/artist detail, Recent (grouped Today / Yesterday / This week /
  Earlier), Favorites, global search, playlists list/detail/add-tracks, tag editor with read-only
  info card and discard/save flow, track action sheet (including single remove-from-playlist in
  playlist context), add-to-playlist sheet, import source/result sheets, and SAF folder/multi-file
  and M3U import/export flows. Multi-select survives rotation via `rememberSaveable`, prunes removed
  IDs and hides the bottom bar/rail while active. `core:designsystem` has 14 JVM tests and `app` has
  11; 228 JVM unit tests total across all modules
- Release builds are **unsigned** in M0 (no keystore exists in the repo or CI); `AUTO_INSTALL_ENABLED=false`
- CI: `.github/workflows/ci.yml` runs build, unit tests, lint, SBOM/notices check, sensitive scan and its
  regression tests
- Spike report (generic public conclusions): [`docs/spikes/0001-chicory-art.md`](docs/spikes/0001-chicory-art.md)

### Device range and known limitations from the M0 spike

1. **Minimum supported API is 28 (Android 9).** API 26/27 (Android 8.0/8.1) are **not supported**:
   Chicory 1.7.5 depends on `java.lang.invoke.VarHandle` (added in API 28) in `ByteBufferMemory`,
   `ByteArrayMemory` and `OpcodeImpl.<clinit>`, so plugins cannot run on 26/27 and the overall minimum
   is API 28. API 28/34/36 emulators loaded and called real local `.tupkg` packages.
2. **Emulator timings are not uniformly within proposed call budgets.** Some packages are fast, while
   others show cold ART/JIT outliers or spend seconds in guest compute under emulation. Emulator results
   are not treated as final acceptance, real arm64 hardware was not measured in M0, and per-package
   details are kept in the internal Multica record rather than this public repository.
3. `local.properties`, `.tupkg`, keystores and grading/test reports are git-ignored and never committed.

## Repository layout

```
app/                         Application shell (single Activity, Compose theme, AppConfig)
core/
  model/                     M1-A domain models, settings/session/playlist rules, plugin schemas
  store/                     M1-A JSON persistence kernel (JsonStore, Store, field-level codecs)
  library/                   M1-B SAF library scan/import, metadata, tag writeback, covers, M3U
  designsystem/              M1-C design tokens, shared components, UI models/formatters, en/zh strings
  playback/                  Media3 playback engine (M2+)
  plugin-host/               Chicory 1.7.5 WASM plugin runtime + ABI v2 host (spike validated)
  online/                    Online search orchestration (M5+)
  update/                    Signed update checker/installer (M6+)
  legal/                     Legal documents and first-run gate (M7)
feature/
  home, library, playlists, search          M1-C Compose pages
  player, lyrics, equalizer, online, plugins, settings, update    placeholders (later milestones)
build-logic/                 Convention plugins (application/library/library+compose)
gradle/libs.versions.toml    Version catalog
tools/                       third-party notices generator + fail-closed sensitive scan + scan tests
docs/adr/                    Architecture decision records
docs/spikes/                 Recorded generic spike conclusions
docs/parity-differences.md   Desktop v0.6.1 vs Android differences
```

## Building

Requirements: JDK 17 (`JAVA_HOME`), Android SDK with platform 36 and build-tools 36.0.0. If the SDK is
not in `ANDROID_HOME`, create an untracked `local.properties` with `sdk.dir=...`.

```bash
./gradlew :app:assembleDebug          # debug APK -> app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest           # JVM unit tests (all modules; 228 total)
./gradlew lintDebug                   # Android Lint (all modules; 0 errors)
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
  (currently 127 components; `--check` fails on drift or missing licenses).
- `tools/sensitive_scan.py` fails closed on `.tupkg`/plugin ZIP/`plugin.wasm` artifacts, keystores/private
  keys, `.env`, `local.properties`, WASM outside the synthetic fixture allowlist, high-signal tokens,
  private repository/path markers and local absolute paths. It scans every text file including Markdown
  and supports an optional untracked local denylist file or environment variables for additional private
  terms; the default rules must pass without them.
- No audio sources, third-party protocols, decryption/export code, or plugin source exist in this repo.

## Documentation

- [`docs/adr/0001-tech-stack-and-plugin-runtime.md`](docs/adr/0001-tech-stack-and-plugin-runtime.md)
- [`docs/parity-differences.md`](docs/parity-differences.md)
- [`docs/spikes/0001-chicory-art.md`](docs/spikes/0001-chicory-art.md)
- Desktop alignment plan and full internal spike evidence: Multica internal records/attachments (not
  stored in this repository).
