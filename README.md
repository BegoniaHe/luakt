# luakt

A Kotlin-first Lua 5.5 binding for Android, packaged as a local Gradle library
project (`io.github.begoniahe.luakt`).

`luakt` bundles the [dreamlua](https://www.gitlink.org.cn/Begonia/dreamlua) Lua
5.5.1 sources - upstream Lua plus the `re`, `base64` and `zlib` libraries and
compound assignment operators - and exposes them through a
compact Kotlin API on top of a Java/JNI core derived from
[LuaJava](https://github.com/gudzpoz/luajava). Values cross the Kotlin/Lua
boundary automatically: primitives and strings become native Lua values,
collections and maps become Lua tables, classes and instances become Java
userdata, and Lua functions can be called from Kotlin (and vice versa).

## Requirements

- Android `minSdk 31`
- ABIs `arm64-v8a` and `x86_64`
- 16 KB page-size compatible native libraries (Android 15+)
- JDK 17–24 for running Gradle 8.14 (JDK 21 recommended; JDK 25 is not
  supported by this Gradle version) and an Android NDK usable by AGP

The core library depends only on `kotlin-stdlib`. Reflective Java/Kotlin
interop uses the JVM reflection API; `kotlin-reflect` is not required and no
coroutine library is pulled in.

Lua sources come from [dreamlua](https://www.gitlink.org.cn/Begonia/dreamlua).
dreamlua publishes no releases, so `luasrc/` is not versioned: configuring the
native build clones the latest `master` into `luasrc/dreamlua` when it is
missing, and [`scripts/fetch-luasrc.sh`](./scripts/fetch-luasrc.sh) (WSL or Git
Bash) refreshes an existing clone to the latest `master`. dreamlua's vendored
PCRE2 and zlib are fetched by its own CMake files on first configure.

## Adding the library

`luakt` is not published to a Maven repository. Include the module as a local
project dependency from the consuming app:

```kotlin
// settings.gradle.kts
include(":luakt")
project(":luakt").projectDir = file("../luakt/luakt")
```

```kotlin
// build.gradle.kts
dependencies {
    implementation(project(":luakt"))
}
```

## Quick start

```kotlin
import io.github.begoniahe.luakt.api.LuaState

LuaState.create().use { lua ->
    lua["answer"] = 42
    lua["config"] = mapOf("name" to "luakt", "values" to listOf(1, 2, 3))

    lua.run(
        """
        function readConfig()
            return config.name, #config.values
        end
        """,
    )

    println(lua.evalAs<Int>("return answer + 1"))     // 43
    println(lua.evalAs<String>("return config.name")) // luakt
    println(lua.evalAs<Int>("return #config.values")) // 3
}
```

`LuaState.create()` opens all standard libraries (`string`, `table`, `math`,
`utf8`, `os`, `io`, `coroutine`, `debug`, `package`, `base`). Use
`LuaState.create(openLibraries = false)` and `openLibrary(name)` /
`openLibraries()` to control which libraries are available.

## Public API overview

### `LuaState`

| Member | Purpose |
| --- | --- |
| `create(openLibraries = true)` | Create a new Lua state. |
| `from(raw: Lua)` | Wrap an existing low-level state. |
| `close()` | Close the state (idempotent). Also usable with `use { }`. |
| `get`/`set` via `lua["name"]` | Read/write globals with automatic conversion. |
| `bind(name, value)` / `bind(name) { args -> ... }` | Register a Kotlin value or function as a global. |
| `function { args -> ... }` | Create a callable Lua function value. |
| `run(script)` | Compile and execute a script, discarding results. |
| `eval(script)` / `evalAll(script)` | Compile and run a script, returning the first/all results as `LuaValue`. |
| `evalAs<T>(script)` / `getAs<T>(name)` | Read a global or script result converted to a Kotlin type. |
| `compile(script, name, mode)` | Compile to a callable `LuaValue` without running it. |
| `newTable()` / `tableOf(...)` | Create table values. |
| `importClass(className)` | Push a Java/Kotlin class as a Lua-usable value. |
| `require(module)` | Load a module through Lua's `require`. |
| `setModuleLoader { name -> ByteArray? }` | Supply module sources from Kotlin. |
| `setExternalLoader(ExternalLoader?)` | Supply module sources from direct `ByteBuffer`s. |
| `coroutine(function)` | Create a `LuaCoroutine` driven from Kotlin. |
| `openLibraries()` / `openLibrary(name)` | Open standard libraries selectively. |
| `gc()` | Run a full Lua GC cycle. |
| `withStack { L -> ... }` | Run a low-level block and restore the Lua stack height. |
| `raw` | The underlying `io.github.begoniahe.luakt.Lua` API. |

### `LuaValue`

`LuaValue` is a handle to a value in a state, backed by a registry reference:

- Inspection: `type`, `state`, `isNil`, `isBoolean`, `isNumber`, `isInteger`,
  `isString`, `isFunction`, `isTable`, `isUserdata`, `isThread`,
  `isLightUserdata`, `isTruthy`, `length`, `luaLength()`, `asString()`,
  `toString()`.
- Conversion: `toJavaObject()`, `getAs<T>()`, `getString()`, `getInt()`,
  `getLong()`, `getDouble()`, `getBoolean()`. Typed conversions return `null`
  when the value cannot be converted.
- Tables: `get`/`set` with `Int`, `String` or `LuaValue` keys, `rawGet`,
  `rawSet`, `contains`, `entries()`, `keys()`, `values()`, `size()`,
  `getMetatable()`, `setMetatable(...)`.
- Comparison: `luaEquals(other)` follows Lua `==` semantics, `rawEquals(other)`
  compares raw values without metamethods; both require values from the same
  state.
- Calls: `invoke(...)` returns the first result; `callAll(...)` returns every
  result.
- Proxies: `toProxy<T>()` / `toProxy(type)` implements a Java/Kotlin interface
  on top of a Lua table or function.
- Stack: `pushInto(L)` and `useStack { L -> ... }`.

### `LuaCoroutine`

`LuaState.coroutine(function)` returns a `LuaCoroutine` with `resume(...)`,
`invoke(...)`, `isYieldable`, `status`, and `close()`. `resume` returns a
`LuaResumeResult(yielded, values)`. Closing a coroutine runs pending
`__close` handlers and is idempotent.

## Conversion rules

Kotlin values pushed into Lua (`lua["x"] = ...`, table entries, function
arguments and return values) use full recursive conversion:

| Kotlin value | Lua value |
| --- | --- |
| `null` | `nil` |
| `Boolean` | boolean |
| `String` | string (UTF-8) |
| `Byte`, `Short`, `Int`, `Long` | integer |
| `Char` | integer code |
| `Float`, `Double` | float |
| `ByteBuffer` | string (remaining bytes) |
| `Map` | table with converted keys and values |
| `Iterable` / `Collection` / Kotlin or Java array | sequence table (copy) |
| `Class` | class userdata (callable constructor, static members) |
| other objects | Java object userdata (methods, fields, properties) |
| `JFunction` / `LuaValue` | function / underlying Lua value |

Primitive and object arrays are copied into Lua sequence tables when pushed
from Kotlin. To expose a live Java array with numeric indexing, push it with
the low-level `Lua.pushJavaArray(array)` or create one in Lua with `java.array`.

Lua values are read through `LuaValue`:

- `toJavaObject()` converts primitives (`Double` for all numbers), tables to
  `Map`, userdata back to the original object, and leaves functions/threads as
  `LuaValue` handles.
- `getAs<T>()` performs typed conversion to numbers, strings, booleans,
  tables/lists/maps, primitive arrays (for example `IntArray`) and Java
  objects/proxies. It returns `null` for incompatible values. Generic
  collection types (`List<T>`, `Set<T>`, `Map<K, V>`) convert their elements
  recursively and preserve the declared element types, for example
  `getAs<Map<String, List<Int>>>()`; untyped collection targets fall back to
  default object conversion (numbers become `Double`).

See [docs/en/conversion.md](docs/en/conversion.md) for the detailed model.

## Java and Kotlin interop

Java objects and classes are exposed to Lua as userdata with automatic member
dispatch:

```kotlin
class Greeter(val prefix: String) {
    @JvmField var count: Int = 0
    fun greet(name: String) = "$prefix, $name!"
}

LuaState.create().use { lua ->
    lua["greeter"] = Greeter("Hello")
    lua["Greeter"] = Greeter::class.java
    lua["add"] = { args -> args[0].getAs<Int>()!! + args[1].getAs<Int>()!! }

    println(lua.evalAs<String>("return greeter:greet('Lua')")) // Hello, Lua!
    println(lua.evalAs<String>("return Greeter('Hi'):greet('Kotlin')"))
    println(lua.evalAs<Int>("return greeter.count"))
}
```

Interop behavior:

- Methods are called with `obj:method(args)`; static members with
  `Class:method(args)` or `Class.FIELD`.
- Overload/constructor resolution scores conversions and prefers exact
  primitive/string/Boolean matches over widening and boxing.
- Java varargs methods and constructors accept a trailing sequence of
  arguments; primitive array parameters accept Lua sequence tables.
- Kotlin/JavaBean properties are exposed as fields through `getX`/`isX` and
  `setX` when no matching field exists.
- Arrays support `arr[i]` reads/writes (1-based) and `#arr`, with bounds errors
  propagated as `LuaException`.
- The `java` library provides `import`, `new`, `method`, `luaify`, `unwrap`,
  `proxy`, `array`, `caught`/`catched`, `detach` and `loadlib`.
- An interface can be implemented by a Lua table or function through
  `LuaValue.toProxy<T>()`, or exposed to Lua as a Java proxy through
  `java.proxy('package.Interface', table)`.

An implementation may throw `LuaException` with `LuaException.LuaError.JAVA`
for missing members and closed-state dispatches. See
[docs/en/java-interop.md](docs/en/java-interop.md).

## Loading modules

`require` loads modules through Lua's standard searchers plus an optional
external loader:

```kotlin
LuaState.create().use { lua ->
    lua.setModuleLoader { name ->
        assets.open("lua/${name.replace('.', '/')}.lua").use { it.readBytes() }
    }
    val greeting = lua.require("greeting")
}
```

The loader receives the module name and returns the Lua source bytes, or `null`
when it does not provide that module. `setExternalLoader(loader)` is the
lower-level variant that receives `(module, Lua)` and returns a direct
`ByteBuffer`; passing `null` clears it. Modules are cached by `require`, can
call `require` recursively, and loaders are isolated per state. Missing modules
report the searcher details. See [docs/en/modules-and-android.md](docs/en/modules-and-android.md).

## Errors, lifecycle and threading

- Lua errors surface as `io.github.begoniahe.luakt.LuaException` with `type`
  (`LuaError.SYNTAX`, `RUNTIME`, `MEMORY`, `FILE`, `JAVA`, ...) and a message
  that includes a Lua stack traceback for runtime errors. `errorObject` holds
  the original Lua error object (for example a table passed to `error({...})`)
  so non-string errors can be inspected; registry-backed handles stay valid
  only while the owning state remains open.
- Kotlin exceptions thrown inside callbacks become Lua errors; their original
  exception is attached as the `LuaException.cause` when propagated back to
  Kotlin. A Java-level `pcall` catch clears the stale throwable on success.
- Failed `run`, `eval`, `call`, `pCall` and stack blocks restore the Lua stack
  height, so a state stays usable after errors.
- `LuaState.close()`, `LuaCoroutine.close()` and sub-thread `close()` are
  idempotent. Closing a parent state does not affect other states.
- A `LuaState` is not safe for concurrent use from multiple threads: use one
  state per thread, or serialize access to a state yourself.

## Coroutines, debug API and low level

Kotlin callbacks invoked from Lua can return values and multiple results, but
they cannot yield across the JNI boundary. Use `LuaState.coroutine(function)`
to create a Lua coroutine and drive resume/yield explicitly from Kotlin:

```kotlin
LuaState.create().use { lua ->
    lua.run("function counter(n) while true do n = n + coroutine.yield(n) end end")
    lua.coroutine(lua["counter"]).use { co ->
        println(co.resume(1).values[0].getAs<Int>()) // 1
        println(co.resume(2).values[0].getAs<Int>()) // 3
    }
}
```

For advanced use, `lua.raw` (the `Lua` interface) exposes the Lua 5.5 C API
adapter: stack operations, protected `pCall`, table/metatable access,
`getInfo`/locals/hooks (`LuaHook`, `LuaDebugInfo`), GC modes, userdata and
uservalues, load/dump modes, registry references and explicit stack guards.
The adapter also covers upvalues (`getUpValue`/`setUpValue`), integer and
pointer table keys (`getI`/`setI`/`rawGetP`/`rawSetP`), `callMeta`/
`toLuaString`, `stringToNumber`, `where`/`traceback`/`warning`, `absIndex`/
`copy`/`rotate`, `toPointer`/`toUserdata`/`pushLightUserdata`,
`isLightUserdata`/`isCfunction` and `testUserdata`. Low-level metamethod
operations and `pCall` are protected by C-side `pcall` helpers so longjmp-prone
errors are converted to `LuaException` instead of crossing JNI frames. See
[docs/en/coroutines-and-debug.md](docs/en/coroutines-and-debug.md).

## Android notes

- The AAR includes `libluakt.so` for `arm64-v8a` and `x86_64`, linked with
  `-Wl,-z,max-page-size=16384` for 16 KB page-size compatibility.
- Consumer R8/ProGuard rules are shipped in the AAR (`proguard.txt`). They keep
  the JNI entry points (`JuaAPI`, `Lua55Natives`, `LuaHook`, `LuaDebugInfo`).
  Classes your Lua scripts access by name (through `java.import`,
  `importClass`, or userdata method/field binding) live in your app, so keep
  them from being renamed or removed:

```proguard
-keep class com.example.mygame.** { *; }
```

- For modules stored in Android assets, load them with `setModuleLoader` as
  shown above; no filesystem access is required.
- R8 minification of app code that uses reflection should be validated in the
  consuming app; the core library itself is usable without `kotlin-reflect`.

## Tests and acceptance

Unit and acceptance tests run on a Linux arm64 JVM under `qemu-user` inside
WSL. The Gradle task cross-compiles the native library for `aarch64`, prepares
the JUnit classpath and runs every `*Test` class through `qemu-aarch64-static`:

```sh
./gradlew :luakt:testArm64Qemu
# Windows PowerShell:
.\gradlew.bat :luakt:testArm64Qemu
```

Build both AAR variants with:

```sh
./gradlew :luakt:assembleDebug :luakt:assembleRelease
```

Static checks (Android Lint, ktlint and detekt) can be run with:

```sh
./gradlew :luakt:lintDebug :luakt:ktlintCheck :luakt:detekt
```

The `check` task depends on `ktlintCheck` and `detekt`; Android Lint fails on
warnings (`warningsAsErrors = true`). Formatting rules live in `.editorconfig`,
and detekt thresholds in `config/detekt/detekt.yml`. Run Gradle with JDK 17–24
(JDK 21 recommended); Gradle 8.14 cannot run on JDK 25.

The current suite contains 95 tests across state, conversion, interop, module,
coroutine, lifecycle, debug, low-level and end-to-end acceptance scenarios.
See [docs/en/acceptance.md](docs/en/acceptance.md) for the acceptance baseline
criteria, the test mapping and the AAR/ABI/16 KB verification steps.

WSL prerequisites: `qemu-user-static-aarch64`, `gcc-aarch64-linux-gnu`,
`gcc-c++-aarch64-linux-gnu`, `cmake`, Fedora 46 cross sysroots
`sysroot-aarch64-fc46-glibc` and `sysroot-aarch64-fc46-libstdc++` (with
`libstdc++.so` linked to `libstdc++.so.6` in the sysroot's `usr/lib64`), and an
arm64 JDK 21 at `~/arm64-jdk` (or set `ARM64_JAVA_HOME`). The default WSL
distro is `FedoraRawhide`; override with `-PluaktWslDistro=<distro>`. The script
also accepts `QEMU_SYSROOT` and `LUAKT_ARM64_BUILD_DIR` overrides. When running
[`scripts/test-wsl-arm64.sh`](./scripts/test-wsl-arm64.sh) directly, run
`:luakt:prepareArm64QemuTest` first.

## Documentation

English guides under `docs/en/`:

- [docs/en/README.md](docs/en/README.md) — tutorial index
- [docs/en/getting-started.md](docs/en/getting-started.md) — setup, states, scripts, errors
- [docs/en/conversion.md](docs/en/conversion.md) — Kotlin/Lua value conversion
- [docs/en/java-interop.md](docs/en/java-interop.md) — objects, classes, proxies, `java.*`
- [docs/en/modules-and-android.md](docs/en/modules-and-android.md) — module loaders, assets, packaging, R8
- [docs/en/coroutines-and-debug.md](docs/en/coroutines-and-debug.md) — coroutines, debug hooks, low-level API
- [docs/en/acceptance.md](docs/en/acceptance.md) — acceptance baseline and verification commands

中文文档（Chinese guides）位于 `docs/zh/`：

- [docs/zh/README.md](docs/zh/README.md) — 文档索引
- [docs/zh/getting-started.md](docs/zh/getting-started.md) — 环境配置、LuaState、脚本与错误处理
- [docs/zh/conversion.md](docs/zh/conversion.md) — Kotlin/Lua 值转换
- [docs/zh/java-interop.md](docs/zh/java-interop.md) — 对象、类、代理与 `java` 库
- [docs/zh/modules-and-android.md](docs/zh/modules-and-android.md) — 模块加载器、Android 资源与打包、R8
- [docs/zh/coroutines-and-debug.md](docs/zh/coroutines-and-debug.md) — 协程、调试钩子与底层 API
- [docs/zh/acceptance.md](docs/zh/acceptance.md) — 验收基线与验证命令

## License

MIT. Portions derived from LuaJava, LibGDX, gdx-jnigen and Jua are covered by
their licenses listed in [LICENSE](./LICENSE). The Lua sources from dreamlua are
licensed under the MIT license (see `luasrc/dreamlua/LICENSE`); the vendored
PCRE2 and zlib dependencies carry their own licenses in `luasrc/dreamlua/3rd/`.
