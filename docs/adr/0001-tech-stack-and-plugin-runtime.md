# ADR-0001: Android tech stack and plugin runtime

- Status: Accepted for M0 (D2/D3 resolved: `minSdk 28`, Chicory 1.7.5 retained)
- Date: 2026-12-31
- Scope: `tuneunseal-android` repository baseline and plugin-host runtime spike
- Related: desktop v0.6.1 (public baseline); full internal plugin test evidence is kept in the
  Multica internal record/attachment, not in this repository

## Context

TuneUnseal desktop is a local-first music player/tool with an optional WASM plugin system
(`docs/plugin-spec.md`, ABI v2). The Android port must reuse the same plugin contract, remain free of
bundled audio sources/protocols/keys, and ship without any signing material in the repository. The
desktop runtime is wasmtime (Rust); Android needs a runtime that integrates with a Kotlin/Compose app,
runs on ART, preserves sandbox/isolation semantics, and can be verified on emulators and real devices.

M0 deliverables were limited to: repository initialization, Gradle multi-module skeleton, single-Activity
Compose shell, release-unsigned build, compliance baseline, CI, and an ART spike of the plugin runtime
with real `.tupkg` packages supplied locally via `-PspikeDir` (never committed).

## Decisions

### 1. Language, UI, and build stack

- **Kotlin 2.2.21 + Jetpack Compose (BOM 2025.12.01, Material 3)** with a single Activity
  (`com.janeluo.tuneunseal.MainActivity`). Business logic is rewritten in Kotlin rather than binding the
  Rust desktop core; Rust stays relevant only if a native wasmtime fallback is chosen later.
- **JDK 17**, **Gradle 8.14.3** (wrapper pinned with distribution SHA-256), **AGP 8.13.2**,
  `compileSdk/targetSdk 36`, `minSdk 28` (Android 9+; D2 resolved 2026-12-31), `applicationId`
  `com.janeluo.tuneunseal`.
- **Multi-module layout**: `app`, `core/{model,store,library,playback,plugin-host,online,update,legal}`,
  and `feature/{home,library,playlists,search,player,lyrics,equalizer,online,plugins,settings,update}`.
  Empty modules exist now so later milestones can land without restructuring; feature modules contain no
  business code in M0.
- **Convention plugins** in `build-logic/` (`tuneunseal.android.application`,
  `tuneunseal.android.library`, `tuneunseal.android.library.compose`) centralize SDK levels, Kotlin/Compose
  configuration, Java 17 toolchain, and core-library desugaring. Dependencies are in
  `gradle/libs.versions.toml` (version catalog).
- **Core library desugaring** (`com.android.tools:desugar_jdk_libs:2.1.5`) is enabled for modules using
  the convention plugins because Chicory 1.7.5 references Java 9 collection factory methods
  (`List.copyOf`/`Map.copyOf`) that are not present on older Android API levels.
- **Release builds** are R8-minified and resource-shrunk, but deliberately **unsigned** in M0: no
  keystore, `*.jks`, passwords, or signing config are committed or required by CI. `AppConfig` exposes
  `AUTO_INSTALL_ENABLED=false`, `AUTO_CHECK_UPDATES_DEFAULT=false`, `DEFAULT_UPDATE_URL=""`.

### 2. Plugin runtime: Chicory 1.7.5 (primary), no wasmtime switch in M0

- **Chicory 1.7.5** (`com.dylibso.chicory:runtime`, `wasi`, `log`, `wasm`) is the plugin runtime.
  It is pure JVM, needs no NDK/JNI or new native build chain, and is Apache-2.0 (verified from Maven POM
  and upstream `LICENSE`; the upstream repository has no root `NOTICE` file and jars carry no
  LICENSE/NOTICE entries).
- **Full `WasiPreview1`** is used per call with `WasiOptions` containing no preopened directories, no
  environment, no arguments, discarded stdout/stderr, and closed stdin. A hand-written minimal WASI stub
  was rejected because the desktop proof-of-concept showed a simplified `poll_oneoff` breaks Rust std
  sleep used by some plugin packages.
- **Fresh `Instance` + `WasiPreview1` per `tuneunseal_call`** (the parsed `WasmModule` is reused
  immutably), matching desktop's fresh `Store`/`Instance` isolation per call. The five `tuneunseal` host
  functions are registered on every instance:
  - `http_request` delegates to `PluginHostPorts.http`; the default `OfflinePluginHttpHost` returns
    `{"ok":false,"error":{"code":"host_offline","message":"host stub: network disabled"}}`;
  - `log` collects bounded logs; `config_get` returns an empty config envelope; `secret_get` and
    `file_request` return `permission_denied` envelopes.
- **Timeout/interrupt**: Chicory has no wasmtime epoch interruption. Each call runs on a dedicated daemon
  worker thread; the caller waits `timeoutMillis` (default 30 s, overridable per call), then interrupts
  the worker (honored at function entry/backward branches and WASI sleeps), waits a 2 s grace period, and
  throws a `PluginCallException(TIMEOUT)` with a readable message containing `plugin call timeout`.
  Later calls are unaffected.
- **Memory limit**: `Instance.Builder.withMemoryLimits(MemoryLimits(initialPages, min(maxPages, 1024)))`
  enforces 64 MiB linear memory; a failed `memory.grow` traps (`unreachable`) and is mapped to a readable
  `PluginCallException(TRAP)` mentioning the 64 MiB limit. Initial pages are kept at the module's
  declared value so Rust data segments remain valid.
- **Host-side bounds**: request/result size caps, method name/error envelope validation, strict UTF-8
  decoding, and bounded logs mirror desktop `runtime.rs`.
- **Device range: `minSdk 28` (Android 9+).** API 26/27 (Android 8.0/8.1) are **not supported**:
  Chicory 1.7.5 depends on `java.lang.invoke.VarHandle` (added in API 28) in `ByteBufferMemory`,
  `ByteArrayMemory` and `OpcodeImpl.<clinit>`, so plugin calls cannot run there and the overall minimum
  is API 28. Core library desugaring cannot backport `VarHandle`. This is an upstream compatibility
  limit, not a configuration issue; the product owner decided D2/D3 on 2026-12-31 to raise `minSdk` to
  28 and keep Chicory 1.7.5. Supported devices are arm64-v8a physical devices and x86_64 emulators;
  `targetSdk`/`compileSdk` remain 36.
- **Spike scope and results** (generic): real `.tupkg` packages were discovered at runtime from a
  local-only `-PspikeDir`, labelled anonymously `plugin-1..N`, and tested on API 28/34/36 emulators.
  API 28/34/36 pass parse/instantiate/call and all runtime invariants. Full per-package results, timings
  and manifest permissions stay in the internal Multica record.

#### Why not wasmtime via NDK/JNI now

Wasmtime would give exact desktop semantics (epoch interruption, `StoreLimits`, same WASI p1), but adds an
NDK/JNI bridge, native artifacts per ABI, and native debugging cost. The spike shows Chicory works on the
supported range (API 28/34/36) and satisfies isolation/timeout/memory invariants; D3 keeps Chicory 1.7.5
and re-evaluates only if real arm64-device benchmarks fail thresholds.

### 3. Compliance and supply chain

- `LICENSE` and `NOTICE` are copied verbatim from desktop v0.6.1 (NCL-1.0).
  `PRIVACY.md`, `TERMS.md`, `COPYRIGHT.md`, `TAKEDOWN.md`, `SECURITY.md` are adapted with an explicit
  Android addendum listing `TODO(Android)` items for M7 legal review.
- `THIRD_PARTY_NOTICES.md` is generated from CycloneDX 1.5 SBOMs (`:app` and `:core:plugin-host`) by
  `tools/generate_third_party_notices.py`; CI runs `--check` and fails on drift or missing license metadata.
- `tools/sensitive_scan.py` scans all tracked and non-ignored files, including Markdown, and fails
  closed on `.tupkg`/plugin ZIP/`plugin.wasm` artifacts, WASM outside the small synthetic fixture
  allowlist, keystores/private keys, `.env`, `local.properties`, high-signal tokens, base64 WASM,
  private repository/path markers, local absolute paths, and optional untracked local denylist terms
  (file or environment variables). `tools/test_sensitive_scan.py` provides regression coverage for
  these leak categories.
- CI (`.github/workflows/ci.yml`) runs `assembleDebug`, `testDebugUnitTest`, `lintDebug`, `sbom`,
  notices check, sensitive scan and scanner regression tests; it never creates tags or releases, and
  does not have access to local plugin packages. Real `.tupkg` injection is limited to local runs via
  `-PspikeDir=...`.
- `spike` instrumentation classes live in `core/plugin-host/src/androidTest` and the app does not depend
  on `:core:plugin-host` by default; `-PmeasurePluginHost=true` is a local measurement-only switch. The
  test harness discovers all `*.tupkg` files under `-PspikeDir`, labels them `plugin-1..N`, and uses a
  generic configurable call threshold (`spikeThresholdMs`, default 1,500 ms).

## Consequences and open decisions

- **D2 (minSdk / device range) — resolved:** `minSdk 28` (Android 9+); `targetSdk/compileSdk 36`;
  supported devices are arm64-v8a physical devices and x86_64 emulators. API 26/27 (Android 8.0/8.1)
  are not supported because Chicory 1.7.5 depends on `java.lang.invoke.VarHandle` and cannot run
  plugins there, so the overall minimum is API 28.
- **D3 (runtime) — resolved:** Keep Chicory 1.7.5 for API 28+; no wasmtime NDK/JNI switch in M0.
  Re-evaluate only after arm64 real-device benchmarks; emulator measurements are noisy and some packages
  exceed proposed per-call budgets on API 34/36 (per-package data is in the internal Multica record).
- **D8 (signing)**: Release APK remains unsigned and `AUTO_INSTALL_ENABLED=false` until keystore custody
  and signing pipeline are decided; the release artifact in M0 is for size measurement only.
- **D10 (CI plugin fixtures)**: CI skips real-package spike tests. If CI must run the real-package
  spike, an access-controlled private artifact injection mechanism must be designed without committing
  `.tupkg` to the public repo.
- Real arm64 device evidence is missing (no device attached); the API 28 emulator is the minimum
  supported API and passes all invariants, as documented in `docs/spikes/0001-chicory-art.md`.
