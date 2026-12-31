# Desktop v0.6.1 to Android parity differences

This document tracks user-visible and technical differences between TuneUnseal desktop v0.6.1 (the
public desktop baseline) and the Android port. It is intentionally a living document: M0 records the
differences that are already decided or unavoidable at baseline; later milestones must update it
honestly instead of claiming parity.

## Product and compliance baseline (same on both platforms)

- No bundled audio sources, third-party protocols, decryption/export features, or keys.
- `.tupkg` plugin packages are user-installed at runtime and never shipped in the public repository or
  release artifacts. Plugin runtime uses the v2 manifest/ABI and the five host functions.
- No account, no telemetry, no ads; local data only unless a user-installed plugin makes a network request.
- `AUTO_INSTALL_ENABLED=false` in M0; release APK is unsigned and not distributable until signing/key
  custody is settled.

## Platform-mapped differences

| Area | Desktop v0.6.1 | Android port | Status / milestone |
| --- | --- | --- | --- |
| Supported device range | Windows/macOS desktop | Android 9+ (`minSdk 28`, `targetSdk/compileSdk 36`); arm64-v8a physical devices and x86_64 emulators; API 26/27 (Android 8.0/8.1) are not supported | M0 baseline |
| Window chrome / tray | Custom title bar, system tray, mini window | No system tray; mapped to notification, lock-screen/MediaSession, media keys, foreground service | M2/M7 |
| Global hotkeys | Global shortcuts | Media-button/lock-screen controls instead; no arbitrary global hotkeys | M2 |
| Audio playback | Desktop audio backend + equalizer/DSP | Media3/ExoPlayer + Android audio effects; `playbackSpeed` pitch behavior decision D5 pending | M2/M3 |
| Background work | Desktop background threads | Android background limits: foreground service (`mediaPlayback` / `dataSync`) or WorkManager with visible notification | M2/M5 |
| Plugin CLI | Built-in plugin terminal commands | No plugin terminal CLI; debug-only host entry allowed | M4 / D-CLI |
| File access | Direct filesystem paths | SAF (`ACTION_OPEN_DOCUMENT_TREE`, persistent URI grants) + MediaStore Downloads on API 29+; API 28 (`minSdk`) falls back to public Downloads/permission or app-private storage | M1/M5 |
| Atomic file operations | POSIX rename/hard links | SAF lacks hard links/POSIX rename guarantees; use “validate → unique name → create/fail → cleanup temp” and unique ` (n)` suffixes to avoid overwriting | M5 |
| M3U import/export | Windows drive letters / UNC path handling | SAF URIs and content:// paths instead of absolute paths; export semantics decision D-M3U pending | M1/M2 |
| Auto update | Windows Authenticode / macOS codesign + notarization; optional env URL | No env-var update endpoint; only settings URL; APK Signature Scheme / embedded certificate digest replaces Authenticode/codesign; fail-closed until signing pipeline exists | M6 / D7, D8 |
| Permissions | OS user privileges, no runtime permission dialogs | Runtime permissions only when needed (Android 13+ notifications, foreground service types, install unknown apps, SAF); background prompts without a visible dialog default to deny and audit | M5/M7 / D-ASK |
| Downloads directory setting | Absolute filesystem path | SAF tree URI or `MediaStore.Downloads/TuneUnseal`; displayed as readable path + “default/custom” status | M5 |
| Desktop-only features | Tray playback controls, desktop lyrics overlay, external player integration | Not carried over 1:1; Android equivalents (notification/lock-screen lyrics where supported) are evaluated in M3 | M3 |

## M0-specific differences / limitations

| Area | Detail | Evidence / next step |
| --- | --- | --- |
| UI | Single Activity with a placeholder Compose screen; no navigation, no legal first-run gate | M1+ replaces `ShellPlaceholder`; legal gate is M7 |
| Plugin runtime on API 26/27 | Not supported: `minSdk 28` (Android 9+) excludes API 26/27 (Android 8.0/8.1) because Chicory 1.7.5 depends on `java.lang.invoke.VarHandle` (added in API 28) and cannot run plugins there | D2/D3 resolved: `minSdk 28`, Chicory 1.7.5 retained; see `docs/spikes/0001-chicory-art.md` (generic conclusions) |
| Plugin runtime on API 28/34/36 | Works: real local `.tupkg` packages parse, instantiate and return valid error envelopes with `host_offline`; timeout/memory/isolation invariants pass | Per-package timings are emulator-only and kept in the internal Multica record; arm64 device not yet measured |
| Plugin runtime dependency in app | `core/plugin-host` is not on the app's default runtime classpath in M0; only instrumentation tests and `-PmeasurePluginHost=true` size builds include it | M4 wires it into the app with permission/audit UI |
| Plugin execution model | Chicory runs on a per-call worker thread and interrupts on timeout; wasmtime uses epoch interruption. Semantics verified for infinite loops, recovery, and 64 MiB grow trap | M4 should add concurrency caps/audit and re-run on real devices |
| Release artifact | Unsigned APK (`app-release-unsigned.apk`), R8 minified + resource shrunk; debug APK is debuggable and larger (~15.8 MB vs ~0.8–1.0 MB release) | M6/M7 signing decision |
| CI | Runs build/tests/lint/SBOM/notices/sensitive scan and scanner regression tests only; does not run real-package instrumentation (local `.tupkg` packages are not available to CI) | M4/M7 if CI fixtures are needed, use an access-controlled artifact with explicit decision D10 |
| Compliance docs | `LICENSE`/`NOTICE` verbatim; other legal docs carry `TODO(Android)` addenda | M7 legal review must remove TODOs and re-version |
| Localization / accessibility | English string resources in M0 shell; no RTL-specific testing beyond `supportsRtl` | M1+ adds Chinese/English strings and accessibility pass |

## M1-A persistence, data model and playlist core

`core/model` and `core/store` port the desktop v0.6.1 schema, sanitize and persistence rules for
`settings.json`, `library.json`, `playlists.json`, `favorites.json`, `history.json`, `session.json`,
`lyric_offsets.json`, `plugin-config/<id>.json` and `plugin-permissions/<id>.json`. Unknown JSON fields
are ignored, missing defaulted fields use desktop defaults, and wrong types / unknown enums / negative
or out-of-range unsigned integers / wrong `eq_gains_db` length are treated as corruption (`.corrupt`
backup + default). Pretty output is 2-space JSON with the desktop field order and explicit `null`s.

| Area | Desktop v0.6.1 | Android port (M1-A) | Status / milestone |
| --- | --- | --- | --- |
| Data / cache roots | `TUNEUNSEAL_DATA_DIR` env override, otherwise platform app-data directory; cache under platform cache dir | No environment variable: `JsonStore(dataDir, cacheDir)` / `Store(dataDir, cacheDir)` take injected app-private directories; `StoreRoots.appPrivate(filesDir, cacheDir)` is the production helper (same layout: JSON files, `plugin-config/`, `plugin-permissions/`, fallback `downloads/` under data; `covers/`, `remote/`, `updates/` under cache) | M1-A; app wiring in M1-B/M1-C |
| File identity in models | `PathBuf` absolute filesystem paths | Kotlin `String`; M1-B stores SAF document/tree URI strings in `Track.path`, `LibraryData.roots` and `QueueItem.path`; M1-A keeps values opaque | M1-B |
| Atomic write | Temp file in the target directory + rename (`write_file_atomic`) | Temp `.<name>.tmp-<token>-<millis>-<seq>`, fsync, `ATOMIC_MOVE` + `REPLACE_EXISTING`, fallback to `REPLACE_EXISTING` when the filesystem rejects atomic moves; temp removed on failure; shared per-data-dir lock serializes writes across instances | M1-A; SAF file writes (validate → unique name → create/fail → cleanup temp) apply later in M5 |
| Corrupt backup | Rename unreadable/corrupt file to `<name>.corrupt`, then `.corrupt.2` … `.corrupt.9999` (best effort), return defaults | Same naming, serial bound and best-effort behavior (also on invalid UTF-8, schema mismatch and non-RFC-8259 JSON) | M1-A |
| Data reset / cache cleanup | `ensure_dirs` removes legacy `cache/decrypted`; `clear_cache` removes legacy decrypted, `remote/`, `updates/` (keeps `covers/`); `clear_all_data` removes data/cache contents except direct child `downloads/`, recreates dirs, returns file counts | Same directories, preserved paths, file counting and return values (`JsonStore`/`Store`), including dataDir == cacheDir defence | M1-A |
| `settings.download_dir` | `Path::is_absolute` (host OS dependent) or `download_dir=None` default OS download folder | Deterministic cross-platform absolute check (leading `/`, drive `X:/` or `X:\`, leading `\`); blank or non-absolute values are cleared; no OS default folder is derived | M5 maps this field to SAF tree URI / `MediaStore.Downloads/TuneUnseal` |
| `settings.close_to_tray` | Persisted and drives desktop tray behavior | Field is kept and persisted with the desktop default `true` for schema compatibility; Android has no tray (background behavior is mapped to notification/foreground service in M2) | M1-A field only; M2 behavior |
| Plugin permissions file | Desktop README text says `plugin-permissions.json`, while desktop code persists `plugin-permissions/<plugin_id>.json` | Per-plugin `plugin-permissions/<id>.json` (matches desktop code and the Android plan) | M1-A schema; M4 runtime |
| Plugin grants load/save | `load(manifest)` merges manifest defaults and discards undeclared hosts/caps; `save(manifest)` validates declarations, host patterns and existing/canonical directories | Schema-only generic API without a manifest: load decodes the raw schema (missing/corrupt -> `PluginGrants()` with empty network and `ask`/`ask` file defaults); save validates plugin ID, allow needs 1–32 valid absolute/URI traversal-free directories, non-allow modes drop directories, trimming/dedup; manifest-aware merge, undeclared-capability rejection, host allow-list and on-disk directory canonicalization are deferred | M4 |
| Plugin config | `save_values(schema, ...)` validates against the plugin's `ui.config` schema and caps pretty JSON at 512 KiB; secrets live in an AES-GCM vault | `savePluginConfig` persists any JSON object with pretty UTF-8 size ≤ 512 KiB (same error message), corrupt/non-object files are backed up and load as `{}`; per-field schema validation, manifest binding and the secrets vault are not in M1-A | M4 |
| JSON parsing/serialization | `serde_json` (strict RFC 8259, unknown fields ignored, defaults, strict types) | Hand-written tree codecs on the existing `kotlinx-serialization-json` 1.9.0 dependency plus a strict RFC 8259 grammar validator (rejects bare literals, leading zeros, trailing commas, trailing data, excessive nesting) so corrupt/valid decisions match serde; `u64` values above `u64::MAX` fail, values above `Long.MAX_VALUE` clamp for Kotlin storage | M1-A; no new dependency or serialization compiler plugin |
| Session load sanitize | `load_session` resets out-of-range `current_index` to `null` and `position_ms` to 0 | Same in `Store.loadSession` (file is left untouched); the richer `sanitizeSession` (drops missing tracks, fixes index/position) is a pure model function used when rebuilding a session in M1-B/M2 | M1-A load; M1-B/M2 rebuild |
| Playlist / favorites / history / search rules | `crates/tuneunseal-core/src/playlist.rs` | `PlaylistLogic` + persisted `Store` CRUD use the same trim, 60 Unicode code point limit, case-insensitive duplicate rules, `pl-<max+1>` IDs, duplicate-free add, remove-all matching IDs, rename preservation, 100-entry history cap and Chinese error messages | M1-A |
| Errors | `CoreError` enum (InvalidInput / NotFound / Io) | `CoreError` sealed hierarchy in `core/model`; I/O failures from writes surface as `CoreError.Io`; corrupt reads degrade to defaults instead of throwing | M1-A |

### Desktop test scenario parity

Desktop v0.6.1 test names were kept where possible; Android adds fixtures and concurrency tests.
Fixtures under `core/store/src/test/resources/fixtures/` are public, harmless JSON samples (no real
paths or identifiers).

| Desktop v0.6.1 test | Android coverage | Notes |
| --- | --- | --- |
| `store.rs::settings_roundtrip_and_sanitize` | `StoreTest.settings_roundtrip_and_sanitize`, `SettingsJsonInteropTest.*`, `ModelTest.settings_defaults_match_desktop`, `ModelTest.sanitize_*` | Includes sanitize-by-persisted-field, fail-closed update URL rules, speed normalization, legacy defaults |
| `store.rs::clear_all_data_removes_app_files_but_not_user_audio` | `StoreTest.clear_all_data_removes_app_files_but_not_user_audio`, `JsonStoreTest.clearAllDataRemovesNestedPluginDirectoriesToo` | Same 5-file count; `downloads/` and user audio outside app dirs survive |
| `store.rs::clear_all_data_keeps_fallback_downloads_while_removing_siblings` | `StoreTest.clear_all_data_keeps_fallback_downloads_while_removing_siblings` | Same 3-file count; `downloads-old/` is removed |
| (same-dir guard, Android extra) | `StoreTest.clear_all_data_with_same_data_and_cache_dir_preserves_downloads`, `StoreTest.clear_all_data_on_fresh_store_is_noop_and_recreates_dirs` | dataDir == cacheDir does not delete preserved downloads |
| `store.rs::online_settings_persist_selection_limit_and_legacy_defaults` | `StoreTest.online_settings_persist_selection_limit_and_legacy_defaults`, `ModelTest.sanitize_speed_limit_sources_download_dir_and_plugins` | Unset vs explicit-empty selection, trimming/dedupe, limit clamp 5..50, legacy files |
| `store.rs::corrupt_settings_are_backed_up_and_reset` | `StoreTest.corrupt_settings_are_backed_up_and_reset`, `JsonStoreTest.corruptFileIsBackedUpAsCorruptThenNumberedSerials`, `JsonStoreTest.corruptSerialFillsExistingGapsAndStopsAtTheSerialBound`, `JsonStoreTest.malformedUtf8IsTreatedAsCorruptAndBackedUp`, `SettingsJsonInteropTest.invalidSettingsJsonIsBackedUpAndFallsBackToDefaults` | `.corrupt`, `.corrupt.2`, `.corrupt.3` naming, serial bound 9999, strict JSON/type/enum/range failures |
| `store.rs::library_playlists_sources_roundtrip` | `StoreTest.library_playlists_sources_roundtrip`, `FixtureInteropTest.libraryFixtureDecodesTracksWithDefaultsAndIgnoresUnknownFields`, `FixtureInteropTest.playlistsFixtureDecodesAndRoundTrips`, `FixtureInteropTest.favoritesAndHistoryFixturesDecodeAndRoundTrip` | Field-level interop, unknown-field ignore, default filling, explicit `null` output |
| `store.rs::corrupt_playlists_reset` | `StoreTest.corrupt_playlists_reset`, `FixtureInteropTest.playlistsInvalidElementsResetWholeFile`, `PlaylistPersistenceTest.corruptPlaylistsFallBackToEmptyThenAllowCreatingAgain` | Whole-file reset on any invalid element |
| `store.rs::clear_cache_removes_remote_updates_and_legacy_decrypted_only` | `StoreTest.clear_cache_removes_remote_updates_and_legacy_decrypted_only`, `JsonStoreTest.clearCacheCountsNestedFilesOnlyAndKeepsCovers` | 3-file count, covers and user data preserved |
| `store.rs::ensure_dirs_cleans_legacy_decrypted_and_keeps_remote_cache` | `StoreTest.ensure_dirs_cleans_legacy_decrypted_and_keeps_remote_cache` | Legacy `decrypted/` removed, active `remote/` kept |
| `store.rs::session_roundtrip_and_corrupt_recovery` | `StoreTest.session_roundtrip_and_corrupt_recovery`, `FixtureInteropTest.sessionFixtureDecodesQueueItemsAndDefaults`, `FixtureInteropTest.sessionOutOfRangeIndexIsResetOnLoadWithoutRewritingFile`, `FixtureInteropTest.sessionInvalidShapesAreCorrupt` | Out-of-range index resets in memory only |
| `store.rs::lyric_offsets_roundtrip_clamp_and_ignore_illegal_entries` | `StoreTest.lyric_offsets_roundtrip_clamp_and_ignore_illegal_entries`, `FixtureInteropTest.lyricOffsetsFixtureClampsDropsAndSorts`, `FixtureInteropTest.lyricOffsetsNonObjectOrInvalidJsonIsCorrupt` | Clamp ±10000, drop 0, ignore non-integers, non-object = corrupt |
| `model.rs::playback_speed_presets_and_labels` | `ModelTest.playback_speed_presets_and_labels` | Presets and label formatting |
| `model.rs::session_sanitize_filters_missing_tracks_and_fixes_index` | `SessionTest.sanitize_filters_missing_tracks_and_fixes_index` (+ `SessionTest` edge cases) | Missing current item, clamp, empty queue, unknown duration |
| `playlist.rs::playlist_lifecycle_and_validation` | `PlaylistLogicTest.playlist_lifecycle_and_validation`, `PlaylistPersistenceTest.createRenameAddRemoveDeletePersistAcrossInstances`, `PlaylistPersistenceTest.validationErrorsLeavePersistedFileUntouched` | Same error messages; persistence leaves file untouched on validation failure |
| `playlist.rs::favorites_toggle` | `PlaylistLogicTest.favorites_toggle`, `PlaylistPersistenceTest.favoritesToggleAndHistoryRecordPersist` | Toggle return value and persisted state |
| `playlist.rs::history_dedupe_order_and_cap` | `PlaylistLogicTest.history_dedupe_order_and_cap`, `PlaylistPersistenceTest.favoritesToggleAndHistoryRecordPersist` | Newest-first, dedupe, cap 100 |
| `playlist.rs::search_is_case_insensitive_and_takes_all_fields` | `PlaylistLogicTest.search_is_case_insensitive_and_takes_all_fields` | Title/artist/album, trimmed query, empty query -> empty list |
| `playlist.rs::rename_validates_and_preserves_order_and_tracks` | `PlaylistLogicTest.rename_validates_and_preserves_order_and_tracks`, `PlaylistLogicTest.rename_allows_changing_only_case_of_own_name`, `PlaylistPersistenceTest.*` | Excludes self from duplicate check; preserves ID/order/`track_ids`/`created_at_ms` |
| `playlist.rs::unique_playlist_name_appends_serial_and_caps_length` | `PlaylistLogicTest.unique_playlist_name_appends_serial_and_caps_length` | ` (2)`… suffix keeping total ≤ 60 code points; blank -> `导入的歌单` |
| `plugins/permissions.rs::defaults_and_save_roundtrip` | `PluginSchemasTest.grant_mode_and_defaults_for_permissions`, `PluginSchemasTest.normalize_file_grant_drops_directories_unless_allow`, `FixtureInteropTest.pluginGrantsFixtureDecodesNormalizesAndRoundTrips` | Schema/normalization parity; manifest-aware defaults/merge deferred to M4 |
| `plugins/permissions.rs::rejects_undeclared_changes_and_empty_allow_dirs` | `PluginSchemasTest.validate_file_grant_matches_desktop_rules`, `FixtureInteropTest.pluginGrantsSaveValidatesFileGrantStructureWithoutAManifest` | Model validation has the desktop undeclared check for M4; store save checks the manifest-independent structure now |
| `plugins/permissions.rs::corrupt_grants_file_falls_back_to_defaults` | `FixtureInteropTest.pluginGrantsDefaultsAndCorruptRecovery` | Missing/corrupt -> schema defaults + `.corrupt` backup (manifest defaults are M4) |
| Desktop-only tests not ported | — | Manifest/plugin runtime, secrets vault, audit log showcase, M3U/scanning and UI-specific logic are outside M1-A |
| Android extra tests | `JsonStoreTest` (atomic write/temp cleanup, UTF-8, corrupt serial, concurrent writes and locked counter), `PlaylistPersistenceTest.concurrentCreatePlaylistCallsNeverLoseUpdates`, `PlaylistLogicTest.create_trims_and_counts_code_points_not_utf16_units`, `create_rejects_duplicate_names_case_insensitively`, `remove_track_removes_all_legacy_duplicates`, `PluginSchemasTest.*`, `ModelTest.*`, `SessionTest.*` | Cover atomicity, serialization, Unicode code point limits and schema validation required for M1-A |

## Things Android will *not* copy

- No bundled protocol implementations, hard-coded source endpoints, or decryption/export tooling.
- No support for “custom JSON audio sources” (removed on desktop in v0.6.0 too).
- No WebView/HTML plugin UI: plugin UI remains declarative as defined by the desktop plugin spec.
- No auto-install of updates before APK signing verification is in place.
