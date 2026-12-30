# Spike 0001: Chicory 1.7.5 plugin runtime on Android ART

- Date of runs: 2026-12-30 (UTC), recorded for M0 on 2026-12-31
- Runtime under test: `com.dylibso.chicory:runtime`, `wasi`, `log`, `wasm` **1.7.5**
- Host ABI: TuneUnseal plugin ABI **api_version 2** (desktop `docs/plugin-spec.md`)
- Input: real `.tupkg` packages were injected locally only via `-PspikeDir=<local dir>` for the M0
  runs; they are never committed to this repository. Per-package timings, hashes, manifest permissions
  and the full unredacted report are kept in the internal Multica record/attachment.
- Code: `core/plugin-host/src/main/.../ChicoryPluginRuntime.kt`, harness in
  `core/plugin-host/src/androidTest/.../SpikeInstrumentedTest.kt`, synthetic fixtures in
  `core/plugin-host/src/test/resources/wasm/`

## TL;DR

1. **Chicory 1.7.5 works on Android API 28, 34 and 36.** Real local `.tupkg` packages parse,
   instantiate, execute and return valid JSON error envelopes through the full `WasiPreview1` + host
   stub contract, with zero runtime failures across 3 parse cycles × 2 calls each per package. Timeout,
   64 MiB memory-limit trap, per-call isolation and offline HTTP stub invariants all pass.
2. **Chicory 1.7.5 does not run on Android API 26.** Plugin instantiation fails with
   `NoClassDefFoundError` for `java.lang.invoke.VarHandle` (introduced in API 28) inside
   `ByteBufferMemory`/`ByteArrayMemory`/`OpcodeImpl.<clinit>`. The M0 app shell itself installs and
   launches on API 26; only the plugin runtime fails. API 27 is untested locally, but the same API 28
   floor applies (`VarHandle` is absent on 26/27). **The confirmed `minSdk 26` default is therefore not
   compatible with the primary Chicory runtime**; recommendation is `minSdk 28` (decision D2) or a
   wasmtime NDK/JNI fallback for 26/27.
3. **Timing thresholds are not uniformly met on emulators.** Results vary by package and emulator:
   some packages stay well within tens of milliseconds, while some show cold ART/JIT outliers and others
   spend seconds in guest compute under Chicory's interpreter on software-emulated x86_64. Real
   arm64 hardware numbers are **unconfirmed** (no device attached), and per-package timings are not
   reproduced here; see the internal Multica record. These emulator numbers are not treated as final
   performance acceptance.
4. **Payload cost with R8 is modest.** Adding the full plugin-host (measurement keep-all rules
   `-PmeasurePluginHost=true`) grows the debug APK by about 339 KB (+2.2%) and the unsigned release APK
   by about 213 KB (+27.0% on the small baseline release), i.e. the release dex delta is expected to
   land in the roughly 200–550 KB range depending on final keep rules. Chicory classes are absent from
   the default M0 app.

## 1. Environment

Build: JDK 17.0.4.1, Gradle 8.14.3, AGP 8.13.2, Kotlin 2.2.21, core library desugaring
`desugar_jdk_libs 2.1.5`, `compileSdk/targetSdk 36`, `minSdk 26`.

| Run | Android | ABI | Runtime max heap | Rendering |
| --- | --- | --- | --- | --- |
| API 26 | 8.0.0 (API 26) | x86_64 | 384 MiB | software emulated x86_64 (`-no-window`, swiftshader) |
| API 28 | 9 (API 28) | x86_64 | 384 MiB | same |
| API 34 | 14 (API 34) | x86_64 emulator image | 192 MiB | same |
| API 36 | 16 (API 36) | x86_64 emulator image | 192 MiB | same |

All runs are software-emulated x86_64 ART results; they are **not** real-device proof and emulator
scheduler/JIT noise is visible in cold outliers. No physical arm64 device was attached.

## 2. Method

Harness: `SpikeInstrumentedTest.runChicoryArtSpike` (androidTest only, runs in the instrumentation
APK `com.janeluo.tuneunseal.plugin.test`). It:

- discovers all `*.tupkg` assets staged by `-PspikeDir` at runtime and labels them anonymously as
  `plugin-1..N`;
- unzips each `.tupkg` (`plugin.json` + `plugin.wasm`), records sizes and SHA-256;
- for each package, builds **3 independent `ChicoryPluginRuntime` instances** and records parse time
  for each; within each runtime performs **2 calls** labelled `cold` (first call on that runtime) and
  `warm` (second call on the repaired/fresh-instance path), each calling
  `tuneunseal_call("search", {"query":"周杰伦","limit":5})` with the default 30 s timeout;
- records per call: total host-measured plugin call time (`totalMs` = instance build + guest call +
  envelope parse), `instanceBuildMs`, `guestCallMs`, peak linear-memory pages, `http_request` and total
  host-call counts, outcome (`ok` vs valid plugin error envelope), PSS before/after; `Debug.getPss()`
  before and after the full package sweep;
- runs four synthetic invariants on the device: per-call fresh `Instance`/`WasiPreview1` isolation
  (`stateful.wasm`), offline `http_request` stub (`host_echo.wasm`), timeout/interrupt + recovery
  (`infinite_loop.wasm` at 1,500 ms and at the 30,000 ms default, then a normal call), and 64 MiB
  memory limit + grow trap (`memory_hog.wasm`);
- writes `spike-report.json` (schema `tuneunseal.chicory-spike.v1`) to the instrumentation package's
  external and internal files dirs and logs it under `TuneUnsealSpike`. Raw JSON for M0 was kept
  outside the repository and is attached to the internal Multica record.

Generic call threshold used for the M0 runs: the instrumentation argument `spikeThresholdMs`
(default 1,500 ms) is a single generic threshold; per-package legacy thresholds and results are not
hardcoded in the public test harness. Host contract exercised: full `WasiPreview1` per call with
`WasiOptions` (no preopened dirs, no env, no args, discarded stdout/stderr, closed stdin), fresh
`Instance` with `MemoryLimits(initial=18 pages, max=min(declared max, 1024 pages = 64 MiB))`, and the
five host functions: `http_request` → `OfflinePluginHttpHost`
(`{"ok":false,"error":{"code":"host_offline","message":"host stub: network disabled"}}`), `log`
(bounded), `config_get` (empty config), `secret_get` / `file_request` → `permission_denied`.
No network permission is declared by the app or the instrumentation package; no real HTTP request is
attempted.

## 3. Real-package results (aggregate)

Full per-package tables (identities, file sizes, SHA-256, manifest host permissions, per-call
timings and verdicts) are retained only in the internal Multica attachment.

- **API 28, 34 and 36:** harness `OK`, `failures=[]`. Every staged package parsed, instantiated and
  returned 6/6 syntactically valid plugin error envelopes because the host stub is offline; 0 runtime
  exceptions and 0 success envelopes.
- **API 26:** every staged package parsed, but every call failed during instantiation with the
  `VarHandle` `NoClassDefFoundError` described in section 5; timeout/interrupt and isolation checks
  still passed, while the memory-limit invariant failed with the same class-load failure.
- **Timing (emulator only):** mixed. Some packages complete calls in tens of milliseconds; some have
  occasional cold ART/JIT outliers; some exceed the proposed per-call budgets on API 34/36 because of
  guest-side compute cost, emulator interpreter overhead, and offline-stub interaction. These numbers
  are recorded per package internally and cannot be used to claim real-device acceptance. Real
  arm64-v8a measurements are pending.

## 4. Memory and ART memory cap

Process PSS (`Debug.getPss()`, KiB) before/after the whole harness:

| API | PSS before | PSS after | Delta | `Runtime.maxMemory()` |
| --- | ---: | ---: | ---: | ---: |
| 28 | 25,049 | 27,686 | +2,637 KiB | 384 MiB |
| 34 | 25,103 | 30,112 | +5,009 KiB | 192 MiB |
| 36 | 32,031 | 31,133 | −898 KiB (within noise) | 192 MiB |

Peak linear memory observed for every real-package call was **18 pages = 1.125 MiB** (modules declare
17 initial pages, one page growth used); no package approached the 64 MiB cap.

64 MiB `MemoryLimits` test (`memory_hog.wasm` grows until grow fails; `enforcedMaxPages=1024`):

| API | Elapsed (ms) | Failure kind | Result |
| --- | ---: | --- | --- |
| 28 | 109.8 | `TRAP` | pass |
| 34 | 19.5 | `TRAP` | pass |
| 36 | 10.6 | `TRAP` | pass |

The trap is a normal `memory.grow` failure → `unreachable` in the guest, mapped to
`PluginCallException(TRAP)` with a readable message mentioning the 64 MiB cap; the runtime recovers
and later calls are unaffected (verified by subsequent harness calls).

## 5. Invariants on device

All checks pass on API 28, 34 and 36 (`failures=[]`):

| Invariant | API 28 | API 34 | API 36 |
| --- | --- | --- | --- |
| Fresh `Instance` + `WasiPreview1` per call (`stateful.wasm` returns `{"count":1}` on call 1 and call 2) | pass | pass | pass |
| Offline `http_request` stub: `ok=false`, `error.code=host_offline`, fixed envelope, 1 host call counted | pass | pass | pass |
| Configurable timeout 1,500 ms on infinite loop (`PluginCallException`, message contains `plugin call timeout`, <10 s) | 1,503.6 ms, pass | 1,506.3 ms, pass | 1,506.6 ms, pass |
| Later normal call still works after timed-out call | pass | pass | pass |
| Default 30,000 ms timeout on infinite loop | 30,003.5 ms, pass | 30,001.4 ms, pass | 30,002.4 ms, pass |
| Later normal call still works after default-timeout call | pass | pass | pass |
| 64 MiB memory cap trap mapped readably (`failureKind=TRAP`, message contains `plugin trap` + `64 MiB`, `enforcedMaxPages=1024`) | pass | pass | pass |

Timeout implementation: each call runs on a fresh daemon worker thread; the caller waits
`timeoutMillis`, interrupts the worker (checked at WASM loop branches and WASI sleeps), joins with a
2 s grace period, and throws `PluginCallException(TIMEOUT)`. The message is
`插件调用超时（plugin call timeout，N 毫秒）`. The worker is always a fresh instance, so a stuck
invocation cannot poison later calls.

## 6. API 26 failure (blocking finding for `minSdk 26`)

The M0 app shell (`app-debug.apk`, `com.janeluo.tuneunseal/.MainActivity`) installs, launches and
renders on the API 26 emulator (`am start -W` status ok, `mResumedActivity` is MainActivity, UI dump
shows the shell text, no crash). The Java test suite/desugaring keeps the app buildable with
`minSdk 26`.

However, running `SpikeInstrumentedTest` on API 26 fails: **all staged packages parse successfully but
every call fails during instantiation**, producing 31 harness failures (30 calls + the `memoryLimit`
invariant). Representative stack trace:

```text
Caused by: java.lang.NoClassDefFoundError: com.dylibso.chicory.runtime.ByteBufferMemory
    at com.dylibso.chicory.runtime.Instance$Builder$$ExternalSyntheticLambda10.apply
    at com.dylibso.chicory.runtime.Instance$Builder.build(Instance.java:1006)
Caused by: java.lang.NoClassDefFoundError: Failed resolution of: Ljava/lang/invoke/VarHandle;
    at com.dylibso.chicory.runtime.ByteBufferMemory.getAtomicFenceImpl(ByteBufferMemory.java:680)
    at com.dylibso.chicory.runtime.ByteBufferMemory.<clinit>(ByteBufferMemory.java:33)
Caused by: java.lang.ClassNotFoundException: Didn't find class "java.lang.invoke.VarHandle"
```

First call error message: `PluginCallException: 插件实例化失败：Failed resolution of: Ljava/lang/invoke/VarHandle;`.
After `ByteBufferMemory.<clinit>` fails once, ART caches the `NoClassDefFoundError` for the class
loader; subsequent calls in the process fail earlier with
`插件实例化失败：com.dylibso.chicory.runtime.OpcodeImpl` / `NoClassDefFoundError: com.dylibso.chicory.runtime.OpcodeImpl`
(even `OpcodeImpl.<clinit>` only catches `NoSuchMethodError`, not `NoClassDefFoundError`).
Timeout/interrupt and isolation checks on API 26 still pass because they use the dynamic ABI path
before touching opcode dispatch; the memory-limit check fails with the same `OpcodeImpl`
`NoClassDefFoundError`.

Root cause: `java.lang.invoke.VarHandle` was added in Android API 28. It is referenced by Chicory's
`ByteArrayMemory` / `ByteBufferMemory` static initializers (atomic WASM fence support) and by
`OpcodeImpl.<clinit>` (table helpers). Core-library desugaring does not backport `VarHandle`
(`desugar_jdk_libs` covers Java 8 language/library APIs, not `java.lang.invoke.VarHandle`).
Upstream Chicory `main` still contains this `VarHandle` usage; 1.7.5 is the latest Maven release at
spike time.

Attempted workaround (reverted): a small custom `LegacyAndroidMemory` implementation was compiled
and wired behind `Build.VERSION.SDK_INT < 28` to supply a `Memory` without `VarHandle`. API 26 then
still failed in `OpcodeImpl.<clinit>` (`NoClassDefFoundError` at `boxForTable`/opcode tables), so the
workaround was removed and the code left clean. Patching `OpcodeImpl` would mean forking core
Chicory internals and was not justified inside M0.

Options for decision D2:

1. **Raise `minSdk` to 28 (recommended).** Keeps Chicory 1.7.5, no fork/native code; loses API 26/27
   (Android 8.0/8.1) devices. The app shell already runs on 28/34/36 and all runtime invariants pass.
2. Keep `minSdk 26` and explicitly declare plugin runtime unavailable on 26/27 (degraded mode), or
   gate plugin features at runtime. Not a good user experience; if product accepts, document in
   `docs/parity-differences.md` and `SECURITY.md`.
3. Add a wasmtime NDK/JNI fallback for 26/27 (or as the main runtime if arm64 benchmarks fail
   thresholds). Carries NDK build, per-ABI native artifacts and JNI safety burden; not justified yet
   beyond 26/27 support.

API 27 itself was not run locally (no API 27 system image/AVD installed); because `VarHandle` is
absent on both 26 and 27, the same failure is expected. This is an inference, not a measurement.

## 7. APK size delta (R8)

Method: `-PmeasurePluginHost=true` adds `implementation(project(":core:plugin-host"))` and the
measurement-only keep rules `app/measure-plugin-host.pro`
(`-keep class com.dylibso.chicory.**`, `-keep class com.janeluo.tuneunseal.plugin.**`), so the
release APK carries the whole runtime (worst-case for R8 shrinking). Default release build uses R8
minify + resource shrinking (unsigned). Observed on the M0 tree:

| Artifact | Baseline (no plugin-host) | With plugin-host (keep-all) | Delta | Delta % |
| --- | ---: | ---: | ---: | ---: |
| Debug APK (`app-debug.apk`) | 15,752,297 B | 16,091,067 B | +338,770 B | +2.15% |
| Unsigned release APK (`app-release-unsigned.apk`) | 789,003 B | 1,002,053 B | +213,050 B | +27.0% |

Both baseline APKs contain **no** `com.dylibso.chicory` or `com.janeluo.tuneunseal.plugin/runtime`
classes, confirming the plugin-host is not shipped in the M0 app by default. The unsigned release
artifact is for size measurement only and is **not distributable** (no signing config/keystore exists;
`AppConfig.AUTO_INSTALL_ENABLED=false`). With final M4 R8 keep rules the expected release dex delta
is roughly 200–550 KB; re-measure after wiring plugin-host into the app.

## 8. Chicory license and NOTICE verification

- Maven POM for `com.dylibso.chicory:chicory:1.7.5` (inspected from Gradle cache `modules-2`) declares
  `<name>Chicory</name>`, `<url>https://github.com/dylibso/chicory</url>` and
  `<license><name>Apache-2.0</name><url>https://www.apache.org/licenses/LICENSE-2.0.txt</url></license>`,
  with organization `Dylibso, Inc.` and developer id `The Chicory Authors`.
- Upstream GitHub repository `https://github.com/dylibso/chicory` (main branch, checked at spike
  time) has an Apache-2.0 `LICENSE` at the repository root and **no root `NOTICE` file**.
- The published 1.7.5 jars (`chicory`, `runtime`, `wasi`, `log`, `wasm`, `annotations`) were inspected
  from the Gradle cache: none contains a `LICENSE` or `NOTICE` entry; license metadata comes from the
  POM only.
- `./gradlew sbom` (CycloneDX 1.5, `releaseRuntimeClasspath`) reports all `com.dylibso.chicory:*`
  components as `Apache-2.0`; `THIRD_PARTY_NOTICES.md` is generated from `:app` + `:core:plugin-host`
  SBOMs (117 components, 0 `UNKNOWN` licenses) and `tools/generate_third_party_notices.py --check`
  enforces it in CI.
- Apache-2.0 requires retaining NOTICE attributions only when a NOTICE file exists upstream (none
  here) and including the license text/attribution in redistribution. The project `LICENSE`
  (NCL-1.0) reproduces Apache-2.0 in Part B, and `THIRD_PARTY_NOTICES.md` lists Chicory; M4/M7
  release packaging should ship the Apache-2.0 text alongside the APK distribution.

## 9. M4 implementation notes

1. **Resolve `minSdk` / runtime before wiring plugin-host into the app.** If D2 chooses `minSdk 28`,
   document the supported range everywhere (README, SECURITY, parity differences) and remove the
   API 26 claim. If 26/27 must be supported, budget wasmtime NDK/JNI in M4, not a Chicory fork.
2. **Benchmark on arm64 hardware first.** Emulator x86_64 numbers are noisy and pessimistic for
   compute-heavy packages and show cold ART/JIT outliers. Run `SpikeInstrumentedTest` on a real
   arm64-v8a device (repeat 3–5 times, report median and p95) before locking thresholds; evaluate
   precompiled Chicory/AOT or wasmtime (D3) if heavy packages remain over budget.
3. **Cache parsed modules.** Parse is a one-time cost (70–370 ms steady state, cold up to several
   seconds on emulator); keep a content-hash-keyed parsed `WasmModule` cache per installed plugin to
   avoid re-parsing on every call, while still creating a fresh `Instance` + `WasiPreview1` per call.
4. **Treat plugin retry waits as plugin policy.** Some packages may retry with sleeps on failure;
   live host behaviour must be measured in M5 with explicit permission/audit, not in M0. Timeout
   (default 30 s, per-call override) already bounds loops and sleeps; expose a per-plugin configurable
   timeout and host-call budget in M4.
5. **Enforce host-side security in M4.** `network_hosts` in `plugin.json` is currently informational
   — the M4 `PluginHostPorts.http` implementation must validate URL scheme/host against the
   manifest allowlist, enforce `secret_get`/`file_request` permission grants, record audit events,
   and keep `host_offline` as default. No secrets/config are returned by M0 stubs.
6. **Executor/back-pressure.** The current one-thread-per-call design is enough for M0 and passes
   timeout recovery, but M4 should use a bounded executor with cancellation, a per-app concurrency
   cap and call queueing/audit so malicious plugins cannot spawn unbounded threads or PSS growth.
7. **R8 / keep rules.** The measurement build keeps all `com.dylibso.chicory.**` classes; check the
   actual M4 release R8 output and keep only what reflection/serialization needs, then re-measure
   APK delta.
8. **Dependency footprint.** `core:plugin-host` currently depends on Chicory `runtime`, `wasi`,
   `log`, `wasm` plus kotlinx-serialization; keep desugaring enabled (Chicory references
   `List.copyOf`/`Map.copyOf`) and re-run lint/SBOM when M4 promotes it to an app dependency.
9. **API 26/27 error surface.** If degraded mode is chosen, app-level feature gating must check
   `Build.VERSION.SDK_INT >= 28` before offering plugin install/call; the runtime itself throws a
   readable Chinese `PluginCallException` (`插件实例化失败：...VarHandle...`) but its message is
   class-init dependent after the first failure, so gating in UI is preferable.
10. **Test coverage for M4.** Keep the 12 JVM unit tests and 4 device invariants; add instrumented
    tests for concurrent calls, cancellation under load, host allowlist enforcement, malformed
    envelopes, size caps, and long-running plugin recovery on the minimum supported API. The public
    harness labels packages `plugin-1..N`; per-package mappings stay in internal records.

## 10. Unconfirmed items and open evidence gaps

- **arm64-v8a real device**: not connected/available; timings, PSS and R8-on-device behaviour on
  physical hardware are unconfirmed. Needed: an arm64 device with `adb` access; run
  `connectedDebugAndroidTest -PspikeDir=<local dir>` and record the same JSON.
- **API 27**: not measured; expected to fail identically (VarHandle absent); needs an API 27 image
  if a definitive measured statement is required.
- **Live-network plugin success envelopes**: not measured by design (offline host stub,
  `host_offline`); all real-package calls returned valid error envelopes, not successful search
  results. Needed in M5 after host permission/allowlist implementation.
- **Real-device/live-network performance targets**: not confirmed against the offline stub/emulator;
  require real-device + live host measurements before locking M4/M5 performance acceptance.
- **CI with real `.tupkg`**: local plugin packages are unavailable to public CI; CI executes JVM
  tests and the synthetic fixtures and skips device instrumentation without `-PspikeDir`. Needed if
  CI must gate real-package spikes: a private, access-controlled artifact injection mechanism
  (decision D10).

## 11. Reproduce

```powershell
# JVM tests (12 tests) and build
./gradlew :core:plugin-host:testDebugUnitTest :core:plugin-host:assembleDebugAndroidTest `
  -PspikeDir=<local plugin dist dir>

# Start an emulator (example API 34 x86_64 AVD), install instrumentation APK and run
adb install -r core/plugin-host/build/outputs/apk/androidTest/debug/plugin-host-debug-androidTest.apk
adb shell am instrument -w -r `
  -e spikeThresholdMs 1500 `
  -e class com.janeluo.tuneunseal.plugin.runtime.SpikeInstrumentedTest `
  com.janeluo.tuneunseal.plugin.test/androidx.test.runner.AndroidJUnitRunner
adb exec-out run-as com.janeluo.tuneunseal.plugin.test cat files/spike-report.json > spike-report.json
```

The synthetic fixtures (`echo_abi`, `error_envelope`, `bad_envelope`, `bad_json`, `stateful`,
`host_echo`, `log_config`, `secret_get`, `file_request`, `infinite_loop`, `memory_hog`, `trap`,
`missing_export`) are small hand-written/generated WASM modules (<1 KiB each) under
`core/plugin-host/src/test/resources/wasm/`; they are exempted from the sensitive scan allowlist.
