# Getting started

This guide shows how to add `luakt` to an Android app as a local Gradle module
and use the Kotlin API for running Lua 5.5 scripts.

## Add the module

`luakt` is delivered as a source project (not published to Maven). Add the
module in your app's `settings.gradle.kts`:

```kotlin
include(":luakt")
project(":luakt").projectDir = file("../luakt/luakt")
```

Then depend on it from your app module:

```kotlin
// app/build.gradle.kts
dependencies {
    implementation(project(":luakt"))
}
```

The library requires `minSdk 31` and builds native libraries for `arm64-v8a`
and `x86_64`. The Gradle build runs on JDK 17–24 (JDK 21 recommended; Gradle
8.14 does not support JDK 25) and needs a compatible Android NDK.

## Create a state and run a script

```kotlin
import io.github.begoniahe.luakt.api.LuaState

fun main() {
    LuaState.create().use { lua ->
        lua.run(
            """
            local name = "luakt"
            print("hello from " .. _VERSION .. " via " .. name)
            """,
        )
        println(lua.evalAs<Int>("return 1 + 2")) // 3
    }
}
```

`LuaState.create()` opens all standard libraries by default. Always close the
state with `use { }` or `close()`; `close()` is idempotent.

On Android, `print` goes to Lua's standard output, which is usually not visible
in logcat. Bind an explicit logger:

```kotlin
lua["log"] = { args -> println(args.joinToString(" ") { it.toString() }) }
```

## Read and write globals

The `[]` operators convert values automatically:

```kotlin
LuaState.create().use { lua ->
    lua["answer"] = 42
    lua["name"] = "luakt"
    lua["config"] = mapOf("values" to listOf(1, 2, 3), "enabled" to true)

    lua.run("answer = answer + 1")

    println(lua.getAs<Int>("answer"))                  // 43
    println(lua.evalAs<String>("return name .. '!'"))   // luakt!
    println(lua.evalAs<Int>("return #config.values"))   // 3
}
```

Reading a global with `lua["name"]` returns a `LuaValue`, not the converted
object. Use `lua.getAs<T>("name")` or `lua["name"].getAs<T>()` for typed
conversion. `eval` returns the first result as a `LuaValue` (a nil handle when
the script returns nothing); `evalAll` returns every result as a list.

## Run scripts in different ways

```kotlin
LuaState.create().use { lua ->
    // Discards results.
    lua.run("counter = 10")

    // First result only.
    val first = lua.eval("return counter, 'second'")
    println(first.getAs<Int>()) // 10

    // All results.
    val all = lua.evalAll("return counter, 'second', nil")
    println(all.size) // 3

    // Typed first result.
    println(lua.evalAs<Int>("return counter * 2")) // 20

    // Compile once, call later.
    val chunk = lua.compile("local a, b = ...; return a + b, a * b", name = "=math")
    val results = chunk.callAll(3, 4)
    println(results.map { it.getAs<Int>() }) // [7, 12]
}
```

`compile` throws `LuaException` with `type == LuaException.LuaError.SYNTAX` when
the script has a syntax error. `eval`/`run` throw `RUNTIME` for script errors.

## Register Kotlin functions

A Kotlin function registered with `bind` or `lua.function` receives all Lua
arguments as `List<LuaValue>`:

```kotlin
import io.github.begoniahe.luakt.api.luaReturn

LuaState.create().use { lua ->
    lua.bind("add") { args ->
        args[0].getAs<Int>()!! + args[1].getAs<Int>()!!
    }
    lua["now"] = lua.function { _ -> System.currentTimeMillis() }
    lua.bind("pair") { _ -> luaReturn("left", "right") }
    lua.bind("log") { args ->
        println(args.joinToString(" "))
        Unit // returns no Lua values
    }

    println(lua.evalAs<Int>("return add(20, 22)")) // 42
    println(lua.evalAs<String>("local a, b = pair(); return a .. b")) // leftright
    println(lua.evalAs<Int>("return select('#', log('x'))")) // 0
}
```

Returning `Unit` produces zero Lua results; returning `null` produces one `nil`
result; returning `luaReturn(...)` produces multiple results. Regular Kotlin
values are converted using the rules in [conversion.md](conversion.md).

## Handle Lua errors

Lua errors are reported as `io.github.begoniahe.luakt.LuaException`:

```kotlin
import io.github.begoniahe.luakt.LuaException

LuaState.create().use { lua ->
    try {
        lua.run("local t = nil; return t.x")
    } catch (e: LuaException) {
        when (e.type) {
            LuaException.LuaError.SYNTAX -> println("syntax: ${e.message}")
            LuaException.LuaError.RUNTIME -> println("runtime: ${e.message}")
            else -> println("${e.type}: ${e.message}")
        }
    }

    // Runtime messages include a Lua stack traceback for pCall-based operations.
    try {
        lua.run("local function boom() error('deep failure') end\nboom()")
    } catch (e: LuaException) {
        println(e.message) // contains "deep failure" and "stack traceback"
    }

    // Non-string error objects stay available on the exception.
    try {
        lua.run("error({ code = 7 })")
    } catch (e: LuaException) {
        val fields = e.errorObject?.toJavaObject() as Map<*, *>
        println(fields["code"]) // 7.0
    }

    // A Kotlin exception thrown from a callback keeps its cause.
    lua["explode"] = { _ -> throw IllegalStateException("kotlin failure") }
    val error = try {
        lua.eval("return explode()")
        null
    } catch (e: LuaException) {
        e
    }
    println(error?.cause is IllegalStateException) // true

    // The state remains usable and the stack is restored after failures.
    println(lua.evalAs<Int>("return 6 * 7")) // 42
}
```

See [`LuaException.LuaError`](../../luakt/src/main/java/io/github/begoniahe/luakt/LuaException.java)
for all error categories (`SYNTAX`, `RUNTIME`, `MEMORY`, `FILE`, `JAVA`, ...).
`LuaException.errorObject` holds the original Lua error object (for example a
table passed to `error({...})`), while `message` carries the traceback text;
handles backed by registry references stay valid only while the owning state
remains open.

## Open standard libraries selectively

```kotlin
LuaState.create(openLibraries = false).use { lua ->
    println(lua.eval("return string").isNil) // true
    lua.openLibrary("string")
    println(lua.evalAs<String>("return string.upper('ok')")) // OK
    println(lua.eval("return math").isNil) // true

    lua.openLibraries() // opens every standard library now
    println(lua.evalAs<Int>("return math.floor(4.7)")) // 4
}
```

Available library names are `base`, `string`, `table`, `math`, `utf8`, `os`,
`io`, `coroutine`, `debug` and `package`. Opening `package` also installs the
module loader searcher described in
[modules-and-android.md](modules-and-android.md). `openLibrary` throws a
runtime `LuaException` for unknown library names.

## Lifecycle, stack discipline and threads

- `LuaState.close()` is idempotent and releases the native state. Coroutines
  created from the state should also be closed (or use `use`), although
  closing the parent state eventually cleans up.
- `LuaState.from(existing.raw)` wraps an existing low-level state without
  creating a new VM; closing the wrapper closes the shared underlying state.
- Prefer `lua.withStack { L -> ... }` when using the low-level `Lua` API
  directly. It restores the Lua stack to its entry height on success and
  failure. High-level operations (`eval`, `run`, table access, `LuaValue`
  calls) already preserve stack height.
- A `LuaState` is not thread-safe. Use one state per thread, or serialize all
  access to a state with your own lock.

## Where to go next

- [Conversion between Kotlin and Lua](conversion.md)
- [Java and Kotlin interop from Lua](java-interop.md)
- [Modules and Android integration](modules-and-android.md)
- [Coroutines, debug and low-level API](coroutines-and-debug.md)
