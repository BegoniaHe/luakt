# Modules and Android integration

This guide covers loading Lua modules with `require`, storing module sources in
Android assets or resources, and packaging requirements for the AAR.

## Module loading with `require`

`LuaState` integrates with Lua's standard `require` mechanism. Modules can come
from:

- `package.preload` (registered from Lua or Kotlin);
- files on Lua's package path;
- sources returned by `LuaState.setModuleLoader`;
- sources returned by an `ExternalLoader` set through
  `LuaState.setExternalLoader`.

A module chunk is called with the module name as its argument (`...`), and its
return value is cached in `package.loaded`.

```kotlin
lua.run(
    """
    package.preload['greeting'] = function(name)
        return { message = 'hello ' .. name }
    end
    """,
)
val module = lua.require("greeting") // module["message"] == "hello greeting"
```

## `setModuleLoader`: module sources from Kotlin

```kotlin
LuaState.create().use { lua ->
    val modules = mapOf(
        "game.math" to "local name = ...; return { name = name, add = function(a, b) return a + b end }",
    )
    lua.setModuleLoader { name -> modules[name]?.toByteArray() }
    val math = lua.require("game.math")
}
```

- The loader receives the module name exactly as passed to `require`.
- Return the Lua source as `ByteArray`, or `null` when the module is unknown.
- Sources are copied into a direct `ByteBuffer` and compiled by Lua's loader.
- Loaders are stored per state; different states can have different loaders.
- If the loader throws an exception, the exception is converted into a Lua
  error with the original exception attached as `cause` when it reaches
  Kotlin.
- When a module is not found, the error message includes
  `no module '<name>'` plus the standard searcher details.

`LuaState` with all libraries opened already includes the `package` library and
its module searcher. If you start with `LuaState.create(openLibraries = false)`,
open `"package"` (via `openLibrary("package")`) to enable `require` and the
external loader. Opening `package` repeatedly does not duplicate searchers.

## `setExternalLoader`: direct `ByteBuffer` sources

`setExternalLoader` is the lower-level loader used by the module searcher:

```kotlin
import io.github.begoniahe.luakt.ExternalLoader
import io.github.begoniahe.luakt.Lua
import java.nio.Buffer
import java.nio.ByteBuffer

lua.setExternalLoader(object : ExternalLoader {
    override fun load(module: String, L: Lua): Buffer? {
        val source = when (module) {
            "answer" -> "return { value = 42 }"
            else -> return null
        }
        val bytes = source.toByteArray()
        return ByteBuffer.allocateDirect(bytes.size).also {
            it.put(bytes)
            it.flip()
        }
    }
})
```

Requirements and behavior:

- The loader must return a **direct** `ByteBuffer` positioned at the beginning
  of the source (`position` is the start, `remaining()` is the length).
- Returning `null` reports that this loader does not provide the module, so Lua
  continues with other searchers (the final error includes
  `no module '<name>'`).
- Returning a non-direct buffer (for example `ByteBuffer.wrap(...)`) raises a
  Lua error mentioning `direct buffer`.
- Passing `null` to `setExternalLoader` clears the loader; subsequent
  `require` calls report `External loader not set` in the searcher details.
- The loader receives the `Lua` state as the second argument.

If you can return a `ByteArray?`, prefer `setModuleLoader`, which handles the
direct-buffer conversion for you.

## Android assets and classpath resources

A typical asset loader:

```kotlin
import android.content.res.AssetManager
import io.github.begoniahe.luakt.api.LuaState
import java.io.IOException

fun LuaState.installAssetModules(assets: AssetManager, root: String = "lua") {
    setModuleLoader { name ->
        val path = "$root/" + name.replace('.', '/') + ".lua"
        try {
            assets.open(path).use { it.readBytes() }
        } catch (e: IOException) {
            null
        }
    }
}
```

For modules bundled as JVM resources:

```kotlin
lua.setModuleLoader { name ->
    val path = name.replace('.', '/') + ".lua"
    LuaState::class.java.classLoader?.getResourceAsStream(path)?.use { it.readBytes() }
}
```

Nothing in `require` requires filesystem access; the loader is the integration
point for assets, resources, databases, network caches or embedded strings.

## Android packaging

The library module configures:

- namespace/package `io.github.begoniahe.luakt`;
- `minSdk 31`, `compileSdk 36`;
- ABIs `arm64-v8a` and `x86_64` only;
- C++ static STL (`-DANDROID_STL=c++_static`);
- Java/Kotlin 17 bytecode;
- `consumerProguardFiles 'consumer-rules.pro'`;
- CMake library `luakt` (output `libluakt.so`) built from dreamlua Lua 5.5.1
  sources (cloned on demand into `luasrc/dreamlua`), the generated JNI wrapper
  and the `jua`/`mod` sources;
- Android linker option `-Wl,-z,max-page-size=16384` for 16 KB page-size
  devices (Android 15+).

Both `arm64-v8a` and `x86_64` ELF files are verified to have `LOAD` segments
aligned to `0x4000`; see [acceptance.md](acceptance.md) for the inspection
commands.

## R8 and ProGuard

The AAR embeds `proguard.txt` with these consumer rules:

```proguard
-keep class io.github.begoniahe.luakt.JuaAPI { *; }
-keep class io.github.begoniahe.luakt.Lua55Natives { *; }
-keep interface io.github.begoniahe.luakt.LuaHook { *; }
-keep class io.github.begoniahe.luakt.LuaDebugInfo { *; }
```

These protect the classes and members that JNI resolves by name and signature.
If your app enables R8 shrinking, also keep application classes that Lua scripts
access reflectively (through `java.import`, `LuaState.importClass`, userdata
method/field binding, or proxies):

```proguard
-keep class com.example.mygame.** { *; }
```

The library itself uses only `java.lang.reflect`; no `kotlin-reflect` rules or
dependency are needed. Validate R8 behavior in your app build, because the
library build itself does not minify application code or run the library on an
Android device.

## Threading and state ownership

Each `LuaState` owns an independent Lua VM and module cache. Use one state per
thread or serialize access; module loaders may be invoked on whatever thread
calls `require`.
