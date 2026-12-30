# TuneUnseal for Android

Android baseline for TuneUnseal: a local-first music player and tool that does **not** bundle any music
content, audio source, third-party protocol or decryption/export capability. Online search is provided
only by user-installed WASM plugins (`.tupkg`) at runtime, under explicit host permissions.

This repository is at **M0 — project baseline**: a multi-module Gradle skeleton, a single-Activity
Compose shell, compliance baseline documents, CI, and a recorded Chicory/ART spike. No M1+ business
feature is implemented yet. The full Android plan lives in the PRODUCT-122 alignment plan; this README
describes only what exists in this repository today.

## Status and scope (M0)

- Application ID / package: `com.janeluo.tuneunseal`
- `minSdk 26`, `targetSdk 36`, `compileSdk 36`, JDK 17, Gradle 8.14.3, AGP 8.13.2, Kotlin 2.2.21
- UI: single `MainActivity` with a Compose Material 3 placeholder screen (dark/light theme)
- Modules: 8 `core/*` + 11 `feature/*` + `app` (all wired, feature code intentionally empty)
- Build logic: convention plugins in `build-logic/`, version catalog in `gradle/libs.versions.toml`
- Plugin runtime: `core/plugin-host` implements ABI v2 on **Chicory 1.7.5** with full `WasiPreview1`
- Release builds are **unsigned** in M0 (no keystore exists in the repo or CI); `AUTO_INSTALL_ENABLED=false`
- CI: `.github/workflows/ci.yml` runs build, unit tests, lint, SBOM/notices check, sensitive scan and its
  regression tests
- Spike report (generic public conclusions): [`docs/spikes/0001-chicory-art.md`](docs/spikes/0001-chicory-art.md)

### Known limitations from the M0 spike

1. **Chicory 1.7.5 does not run on Android 8.0/8.1 (API 26/27).** Its interpreter initializes
   `java.lang.invoke.VarHandle` (absent before API 28), failing in `ByteBufferMemory`/`ByteArrayMemory`
   and `OpcodeImpl.<clinit>`. The app shell installs and launches on API 26, but plugin calls fail with
   `NoClassDefFoundError`. API 28/34/36 emulators loaded and called real local `.tupkg` packages.
   Raising `minSdk` to 28 or adding a fallback runtime remains a product decision (D2/D3).
2. **Emulator timings are not uniformly within proposed call budgets.** Some packages are fast, while
   others show cold ART/JIT outliers or spend seconds in guest compute under emulation. Emulator results
   are not treated as final acceptance, real arm64 hardware was not measured in M0, and per-package
   details are kept in the internal Multica record rather than this public repository.
3. `local.properties`, `.tupkg`, keystores and grading/test reports are git-ignored and never committed.

## Repository layout

```
app/                         Application shell (single Activity, Compose theme, AppConfig)
core/
  model/                     Domain models and JSON schemas (M1+)
  store/                     Local persistence (M1+)
  library/                   Local library scanning/tagging (M1+)
  playback/                  Media3 playback engine (M2+)
  plugin-host/               Chicory 1.7.5 WASM plugin runtime + ABI v2 host (spike validated)
  online/                    Online search orchestration (M5+)
  update/                    Signed update checker/installer (M6+)
  legal/                     Legal documents and first-run gate (M7)
feature/
  home, library, playlists, search, player, lyrics, equalizer,
  online, plugins, settings, update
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
./gradlew testDebugUnitTest           # JVM unit tests (all modules; plugin-host has 12 tests)
./gradlew lintDebug                   # Android Lint (all modules; 0 errors in M0)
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
- `THIRD_PARTY_NOTICES.md` generated by `tools/generate_third_party_notices.py` from CycloneDX SBOMs.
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
