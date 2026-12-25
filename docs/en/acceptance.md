# Acceptance baseline

This document defines the acceptance baseline for `luakt` as a local Android
library (`io.github.begoniahe.luakt`, version line `0.1.0-SNAPSHOT`). A change
is acceptable when the criteria below are satisfied and the verification
commands succeed.

The latest recorded verification (2026-12-23) ran:

- `:luakt:testArm64Qemu` — **OK (95 tests)**
- `:luakt:assembleDebug` and `:luakt:assembleRelease` — **BUILD SUCCESSFUL**
- `:luakt:lintDebug` and `:luakt:ktlintCheck` — **BUILD SUCCESSFUL** (no findings)
- `:luakt:detekt` — **not runnable in this environment**: detekt 1.23.8 forwards
  the running JDK version as `--jvm-target`, which rejects JDK 25; run it with
  JDK 17–24
- release AAR inspection — ABIs, minSdk, consumer rules, Java 17 bytecode and
  16 KB ELF alignment all verified

## Verification commands

Run from the repository root. On Windows PowerShell set `JAVA_HOME` to a
JDK 21 installation, set `ANDROID_HOME` to the Android SDK, and put
`%JAVA_HOME%\bin` on `Path` before invoking Gradle. The Gradle 8.14 wrapper
runs on JDK 17–24; JDK 25 fails while compiling build scripts, so use JDK 21
(or another supported JDK) for all checks.

```sh
# Full unit + acceptance suite on arm64 Linux under qemu-user (via WSL)
./gradlew :luakt:testArm64Qemu

# Build both AAR variants
./gradlew :luakt:assembleDebug :luakt:assembleRelease

# Static checks: Android Lint, ktlint formatting and detekt rules
./gradlew :luakt:lintDebug :luakt:ktlintCheck :luakt:detekt
```

Windows equivalents use `.\gradlew.bat` with the same tasks. The test task
cross-compiles `libluakt.so` with the aarch64 cross toolchain, prepares the
JUnit classpath and runs every `*Test` class found in
`luakt/build/arm64-qemu/classpath/test-classes`.

Lua sources are not committed: CMake clones the latest
[dreamlua](https://www.gitlink.org.cn/Begonia/dreamlua) `master` into
`luasrc/dreamlua` when the directory is missing, and
`scripts/fetch-luasrc.sh` refreshes an existing clone to the latest `master`.
Configure needs network access only for that clone and for dreamlua's vendored
PCRE2/zlib; later builds reuse them.

The expected result for the test task is JUnit output ending in
`OK (95 tests)` and Gradle reporting `BUILD SUCCESSFUL`. Static checks must
report no findings: Android Lint is configured with `warningsAsErrors = true`,
ktlint reads `.editorconfig` (IntelliJ IDEA code style), and detekt reads
`config/detekt/detekt.yml`. The `check` task depends on `ktlintCheck` and
`detekt`, but it also runs the host `testDebugUnitTest` task, which needs a
native `luakt` library on the host JVM and therefore fails on the Windows host
with `UnsatisfiedLinkError`; run the three static-check tasks explicitly
instead of relying on `check` there.

### AAR inspection steps

The release AAR is written to
`luakt/build/outputs/aar/luakt-release.aar`.

```sh
# List archive contents (expect only arm64-v8a and x86_64 under jni/)
unzip -l luakt/build/outputs/aar/luakt-release.aar

# Check ELF LOAD alignment for both ABIs (expected Align 0x4000)
"$ANDROID_HOME"/ndk/<ndk-version>/toolchains/llvm/prebuilt/<host>/bin/llvm-readelf \
  -l <extracted>/jni/arm64-v8a/libluakt.so | grep LOAD
"$ANDROID_HOME"/ndk/<ndk-version>/toolchains/llvm/prebuilt/<host>/bin/llvm-readelf \
  -l <extracted>/jni/x86_64/libluakt.so | grep LOAD

# Check manifest and consumer rules
unzip -p luakt/build/outputs/aar/luakt-release.aar AndroidManifest.xml
unzip -p luakt/build/outputs/aar/luakt-release.aar proguard.txt

# Check bytecode target (expected "major version: 61" = Java 17)
javap -verbose -cp <extracted>/classes.jar \
  io.github.begoniahe.luakt.api.LuaState | grep "major version"
```

Observed during the latest verification:

- AAR entries: `jni/arm64-v8a/libluakt.so`, `jni/x86_64/libluakt.so`,
  `classes.jar`, `proguard.txt`, `AndroidManifest.xml`, AAR metadata.
- `AndroidManifest.xml`: `package="io.github.begoniahe.luakt"` and
  `android:minSdkVersion="31"`.
- `proguard.txt`: keeps `JuaAPI`, `Lua55Natives`, `LuaHook` and `LuaDebugInfo`.
- `LuaState` and `Lua55` class files: `major version: 61`.
- `llvm-readelf -l`: every `LOAD` segment reports `Align 0x4000` for both
  `arm64-v8a` and `x86_64`.

## Acceptance criteria

Each criterion is a user-visible guarantee and is backed by automated tests
and/or build inspection. Test classes live under
`luakt/src/test/kotlin/io/github/begoniahe/luakt/api/`.

### A1 — Lua 5.5.1 runtime identity

- The bundled runtime is the dreamlua fork of Lua 5.5.1: `LUA_RELEASE` is
  `"Lua 5.5.1"`, `_VERSION` is `"Lua 5.5"`, and version constants match 5.5.1.
- Integer/float semantics, bitwise operators, `<const>`, compound assignment
  (`+=`, `//=`, `..=` and the other binary operators), multi-return, standard
  libraries (`string`, `table`, `math`, `utf8`, `os`, `io`, `coroutine`,
  `debug`, `package`) and base functions work.
- The dreamlua additions work on the standard library list and through
  `openLibrary`: regular expressions (`re`), base encodings (`base64`) and
  compression/checksums (`zlib`).

Tests: `LuaAcceptanceTest.lua551RuntimeAndStandardLibraries`,
`LuaScriptTest.versionConstantsMatchLua551`,
`LuaScriptTest.standardLibrariesAreAvailable`,
`LuaScriptTest.lua55LanguageFeaturesWork`,
`LuaScriptTest.regularExpressionLibraryMatchesAndReplaces`,
`LuaScriptTest.base64LibraryRoundTripsBinaryData`,
`LuaScriptTest.zlibLibraryCompressesAndChecksums`,
`LuaScriptTest.compoundAssignmentOperatorsWork`.

### A2 — State lifecycle and library selection

- `LuaState.create()` opens all standard libraries.
- `LuaState.create(openLibraries = false)` starts without standard libraries;
  `openLibrary(name)` opens one library and `openLibraries()` opens all.
- `close()` is idempotent for states, sub-threads and coroutines.
- `LuaState.from(raw)` wraps an existing state; distinct states are isolated.
- Failed operations restore the Lua stack height.

Tests: `LuaLifecycleTest`, `LuaScriptTest.stateWithoutLibrariesCanOpenThemSelectively`,
`LuaAcceptanceTest.coroutineAndLifecycleScenario`.

### A3 — Kotlin/Lua data conversion

- Primitive values, `null`, strings (UTF-8), `ByteBuffer` bytes, `Map`,
  collections, Kotlin/Java arrays, characters and classes convert as documented
  in [conversion.md](conversion.md).
- Lua values convert through `LuaValue`: typed `getAs`/getters return `null`
  when incompatible; `toJavaObject()` returns `Double` numbers, `Map` tables,
  original objects for userdata. Generic targets (`List<T>`, `Set<T>`,
  `Map<K, V>`) convert elements recursively with their declared types preserved;
  untyped collection targets fall back to default object conversion (`Double`
  numbers).
- `LuaValue` supports table entry access, raw access, iteration (`keys()`,
  `values()`, `entries()`), `size()`, metatables, raw length, `luaLength()`,
  typed comparison (`luaEquals`/`rawEquals`, same-state values only) and the
  `isThread`/`isLightUserdata` type flags.

Tests: `LuaConversionTest` (all), `LuaStateTest.globalsAndTables`,
`LuaAcceptanceTest.kotlinLuaDataAndFunctionRoundTrip`.

### A4 — Kotlin function bridging and multiple results

- `bind(name)`, `LuaState.function` and `JFunction`/`LuaFunction` callbacks
  receive all arguments and can return a value, `Unit` (no values) or multiple
  values via `luaReturn(...)`.
- Kotlin exceptions thrown in callbacks become Lua errors with the original
  throwable attached as `LuaException.cause`.

Tests: `LuaScriptTest.kotlinFunctionsReceiveAllArgumentsAndReturnResults`,
`LuaScriptTest.kotlinExceptionsSurfaceAsLuaErrorsWithCause`,
`LuaScriptTest.lowLevelJFunctionAndLuaFunctionBridges`,
`LuaStateTest.kotlinFunctionsFromLua`,
`LuaAcceptanceTest.kotlinLuaDataAndFunctionRoundTrip`,
`LuaAcceptanceTest.errorRecoveryKeepsStateUsable`.

### A5 — Java/Kotlin interop and proxies

- Objects expose methods, fields and Bean properties; classes expose
  constructors, static methods and static fields.
- Overload and constructor resolution prefers exact matches; Java varargs and
  primitive arrays work; null arguments select reference overloads safely.
- Java array userdata supports 1-based indexing, length and bounds errors.
- `java.import`, `java.new`, `java.method`, `java.luaify`, `java.unwrap`,
  `java.proxy`, `java.array` and `java.caught` work with documented error
  paths.
- Lua tables and functions implement interfaces through `toProxy`; Lua tables
  can implement Java interfaces through `java.proxy`.

Tests: `LuaInteropTest` (all), `LuaStateTest.automaticJavaObjectBinding`,
`LuaStateTest.luaTableAsKotlinProxy`, `LuaStateTest.requireAndImportClass`,
`LuaAcceptanceTest.javaAndKotlinInteropScenario`.

### A6 — Module loading

- `require` works with `package.preload`, `setModuleLoader` and
  `setExternalLoader`; loaders receive the module name and are isolated per
  state; clearing a loader disables it.
- Missing modules report searcher details; loader exceptions become Lua errors
  with the exception as cause; repeated `openLibrary("package")` does not
  duplicate searchers.

Tests: `LuaModuleTest` (all), `LuaAcceptanceTest.moduleLoadingAndStateIsolation`,
`LuaInteropTest.moduleLoaderSupportsRequire`,
`LuaScriptTest.requirefPushesTheLoadedModuleOnTheStack`.

### A7 — Coroutines and explicit boundaries

- `LuaState.coroutine` creates a coroutine that yields/resumes values and
  accepts resume arguments; status reports `YIELD`/`OK`.
- Resuming dead or closed coroutines fails with `IllegalStateException`;
  closing runs pending `__close` handlers and is idempotent.
- Coroutine functions from another state are rejected.
- Kotlin callbacks can run inside a coroutine but cannot yield across JNI.

Tests: `LuaCoroutineTest` (all), `LuaLifecycleTest.coroutineCloseRunsToBeClosedHandlers`,
`LuaLowLevelTest.coroutineYieldAndResume`,
`LuaAcceptanceTest.coroutineAndLifecycleScenario`.

### A8 — Low-level API, debug and memory helpers

- Protected metamethod operations (`arith`, `concat`, `length`, `equal`,
  `lessThan`, field access, `getI`/`setI`, `callMeta`, `toLuaString`) convert
  errors to `LuaException` with stable stack behavior; `pCall` returns
  configured result counts.
- Load modes, bytecode dump/strip, GC modes, userdata/uservalues, registry
  references, raw table/metatable operations work, including pointer keys
  (`rawGetP`/`rawSetP`), upvalues (`getUpValue`/`setUpValue`),
  `absIndex`/`copy`/`rotate`, `toPointer`/`toUserdata`/`pushLightUserdata`,
  `isLightUserdata`/`isCfunction`, `testUserdata`, `stringToNumber`, `where`,
  `traceback` and `warning`.
- `getInfo` supports `n`/`S`/`l`/`u`/`t`/`r`, rejects unsupported options;
  `getLocal`/`setLocal` and debug hooks work; hook exceptions are discarded;
  tracebacks include nested Lua frames.

Tests: `LuaLowLevelTest` (all), `LuaDebugTest` (all),
`LuaAcceptanceTest.errorRecoveryKeepsStateUsable`.

### A9 — Error reporting and recovery

- Lua syntax/runtime errors surface as `LuaException` with the correct
  `LuaError` type, message and traceback where applicable.
- `LuaException.errorObject` exposes the original Lua error object (strings,
  numbers and tables passed to `error(...)`) while `message` keeps the
  traceback-annotated text; registry-backed handles remain valid only while the
  owning state is open. Direct `raw.error(message)` raises a `RUNTIME`
  `LuaException`.
- After an error, the state remains usable, stale Java throwables are cleared
  on successful protected calls, and the Lua stack height is restored.
- Proxies report closed states and missing members as `LuaException` with
  `LuaError.JAVA`.

Tests: `LuaScriptTest.scriptErrorsCarryTypeAndMessage`,
`LuaDebugTest.tracebackIncludesNestedLuaFrames`,
`LuaLifecycleTest.failedOperationsRestoreStackHeight`,
`LuaAcceptanceTest.errorRecoveryKeepsStateUsable`,
`LuaAcceptanceTest.luaErrorsExposeStructuredErrorObject`,
`LuaInteropTest.luaTableProxyDispatchesMethodsAndHandlesObjectDefaults`.

### A10 — Android packaging and build output

- `assembleDebug` and `assembleRelease` succeed.
- Release AAR ships `libluakt.so` only for `arm64-v8a` and `x86_64`, has
  `minSdkVersion="31"`, Java/Kotlin 17 bytecode (class major version 61),
  consumer R8 rules under `proguard.txt`, and `LOAD` alignment `0x4000` in both
  native libraries.
- Core dependency surface is `kotlin-stdlib` plus the JDK/Android runtime; no
  `kotlin-reflect` or coroutine library is required.

Verified by the build and inspection commands above. Device-level checks
(installing on an Android 15+ device with 16 KB pages, running an app through
R8 minification) are **not** executable in this repository environment and must
be validated in the consuming app.

### A11 — Static analysis and formatting

- Android Lint reports no issues with `abortOnError = true`,
  `warningsAsErrors = true` and `checkReleaseBuilds = true`.
- ktlint reports no violations against `.editorconfig` (IntelliJ IDEA code
  style, 4-space indentation, 120-column line limit).
- detekt reports no issues with `config/detekt/detekt.yml` (public API facades
  `LuaState`/`LuaValue` allow up to 35 functions; Lua C API stack indices
  `-1`, `0`, `1`, `2`, `-2`, `-3` are exempt from the magic-number rule).
- `./gradlew :luakt:lintDebug :luakt:ktlintCheck :luakt:detekt` succeeds.

## Definition of done

1. `:luakt:testArm64Qemu` reports all tests passing (currently 95).
2. `:luakt:assembleDebug` and `:luakt:assembleRelease` succeed.
3. The release AAR inspection matches A10.
4. `:luakt:lintDebug`, `:luakt:ktlintCheck` and `:luakt:detekt` report no
   issues (A11).
5. Any public API or behavior change updates this baseline, the test mapping
   and the relevant guide under `docs/` (English and Chinese).

Adding a new `*Test.kt` class under
`luakt/src/test/kotlin/io/github/begoniahe/luakt/api/` is picked up
automatically by `testArm64Qemu`; no manual test registration is needed.

## Known limitations of this environment

- Tests execute on a Linux arm64 JVM under `qemu-user`, not on an Android
  device or emulator.
- Native Windows host testing is not configured; the WSL arm64 path is the
  supported host test path.
- Gradle 8.14 does not run on JDK 25; use JDK 17–24 (JDK 21 recommended) when
  invoking `gradlew`. Builds that do not load the ktlint/detekt plugins may
  appear to work on JDK 25, but static checks do not.
- detekt 1.23.8 derives `--jvm-target` from the running JDK and rejects JDK 25,
  so `:luakt:detekt` must be run with JDK 17–24 as well.
- R8/DEX minification is not run as part of the library build because the
  library is consumed as a local Gradle module; app-level R8 validation remains
  a consumer responsibility.
