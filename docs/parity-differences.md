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

## Things Android will *not* copy

- No bundled protocol implementations, hard-coded source endpoints, or decryption/export tooling.
- No support for “custom JSON audio sources” (removed on desktop in v0.6.0 too).
- No WebView/HTML plugin UI: plugin UI remains declarative as defined by the desktop plugin spec.
- No auto-install of updates before APK signing verification is in place.
