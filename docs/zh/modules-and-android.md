# 模块与 Android 集成

本指南涵盖使用 `require` 加载 Lua 模块、将模块源码存放在 Android assets 或资源中，以及 AAR 的打包要求。

## 使用 `require` 加载模块

`LuaState` 与 Lua 标准的 `require` 机制集成。模块可以来自：

- `package.preload`（从 Lua 或 Kotlin 注册）；
- Lua 包路径上的文件；
- `LuaState.setModuleLoader` 返回的源码；
- 通过 `LuaState.setExternalLoader` 设置的 `ExternalLoader` 返回的源码。

模块代码块（chunk）以模块名作为参数调用（`...`），其返回值会缓存在 `package.loaded` 中。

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

## `setModuleLoader`：从 Kotlin 提供模块源码

```kotlin
LuaState.create().use { lua ->
    val modules = mapOf(
        "game.math" to "local name = ...; return { name = name, add = function(a, b) return a + b end }",
    )
    lua.setModuleLoader { name -> modules[name]?.toByteArray() }
    val math = lua.require("game.math")
}
```

- 加载器接收的模块名与传给 `require` 的名称完全一致。
- 将 Lua 源码作为 `ByteArray` 返回；模块未知时返回 `null`。
- 源码会被复制进 direct `ByteBuffer`，并由 Lua 的加载器编译。
- 加载器按状态（state）保存；不同状态可以有不同的加载器。
- 如果加载器抛出异常，该异常会转换为 Lua 错误，并在到达 Kotlin 时把原始异常附加为 cause。
- 未找到模块时，错误消息包含 `no module '<name>'` 以及标准搜索器的详细信息。

使用全部库打开的 `LuaState` 已经包含 `package` 库及其模块搜索器（searcher）。如果你以 `LuaState.create(openLibraries = false)` 开始，请打开 `"package"`（通过 `openLibrary("package")`）以启用 `require` 和外部加载器。重复打开 `package` 不会重复安装搜索器。

## `setExternalLoader`：直接使用 `ByteBuffer` 提供源码

`setExternalLoader` 是模块搜索器使用的更底层的加载器：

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

要求与行为：

- 加载器必须返回一个 **direct** `ByteBuffer`，并定位到源码开头（`position` 为起点，`remaining()` 为长度）。
- 返回 `null` 表示该加载器不提供此模块，因此 Lua 会继续尝试其他搜索器（最终错误包含 `no module '<name>'`）。
- 返回非 direct 缓冲区（例如 `ByteBuffer.wrap(...)`）会引发包含 `direct buffer` 的 Lua 错误。
- 向 `setExternalLoader` 传入 `null` 会清除加载器；之后的 `require` 调用会在搜索器详情中报告 `External loader not set`。
- 加载器第二个参数接收 `Lua` 状态。

如果你能返回 `ByteArray?`，请优先使用 `setModuleLoader`，它已经为你处理了 direct 缓冲区的转换。

## Android assets 与 classpath 资源

常见的 assets 加载器：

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

对于打包为 JVM 资源的模块：

```kotlin
lua.setModuleLoader { name ->
    val path = name.replace('.', '/') + ".lua"
    LuaState::class.java.classLoader?.getResourceAsStream(path)?.use { it.readBytes() }
}
```

`require` 不要求访问文件系统；加载器就是接入 assets、资源、数据库、网络缓存或内嵌字符串的集成点。

## Android 打包

该库模块配置了：

- namespace/package `io.github.begoniahe.luakt`；
- `minSdk 31`，`compileSdk 36`；
- 仅包含 ABI `arm64-v8a` 和 `x86_64`；
- C++ 静态 STL（`-DANDROID_STL=c++_static`）；
- Java/Kotlin 17 字节码；
- `consumerProguardFiles 'consumer-rules.pro'`；
- CMake 库 `luakt`（输出 `libluakt.so`），由 dreamlua 的 Lua 5.5.1 源码（按需克隆到 `luasrc/dreamlua`）、生成的 JNI 包装以及 `jua`/`mod` 源码构建；
- 针对 16 KB 页大小设备（Android 15+）的 Android 链接器选项 `-Wl,-z,max-page-size=16384`。

`arm64-v8a` 和 `x86_64` 的 ELF 文件都已验证：其 `LOAD` 段对齐到 `0x4000`；检查命令见[验收基线](acceptance.md)。

## R8 与 ProGuard

AAR 内嵌 `proguard.txt`，包含以下 consumer 规则：

```proguard
-keep class io.github.begoniahe.luakt.JuaAPI { *; }
-keep class io.github.begoniahe.luakt.Lua55Natives { *; }
-keep interface io.github.begoniahe.luakt.LuaHook { *; }
-keep class io.github.begoniahe.luakt.LuaDebugInfo { *; }
```

这些规则保护 JNI 按名称和签名解析的类与成员。如果你的应用启用 R8 压缩（shrinking），还需要保留 Lua 脚本通过反射访问的应用类（通过 `java.import`、`LuaState.importClass`、用户数据方法/字段绑定或代理）：

```proguard
-keep class com.example.mygame.** { *; }
```

该库本身只使用 `java.lang.reflect`；不需要 `kotlin-reflect` 规则或依赖。请在应用构建中验证 R8 行为，因为库构建本身不会压缩应用代码，也不会在 Android 设备上运行该库。

## 线程与状态归属

每个 `LuaState` 拥有独立的 Lua 虚拟机和模块缓存。请为每个线程使用一个状态，或串行化访问；模块加载器可能在调用 `require` 的任意线程上被调用。
