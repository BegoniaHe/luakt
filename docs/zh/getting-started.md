# 入门指南

本指南说明如何将 `luakt` 作为本地 Gradle 模块添加到 Android 应用，并使用 Kotlin API 运行 Lua 5.5 脚本。

## 添加模块

`luakt` 以源码项目的形式提供（未发布到 Maven）。在应用的 `settings.gradle.kts` 中添加模块：

```kotlin
include(":luakt")
project(":luakt").projectDir = file("../luakt/luakt")
```

然后在应用模块中声明依赖：

```kotlin
// app/build.gradle.kts
dependencies {
    implementation(project(":luakt"))
}
```

该库要求 `minSdk 31`，并为 `arm64-v8a` 和 `x86_64` 构建原生库。Gradle 构建需要 JDK 17–24（推荐 JDK 21；Gradle 8.14 不支持 JDK 25），以及兼容的 Android NDK。

## 创建状态并运行脚本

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

`LuaState.create()` 默认打开全部标准库。务必通过 `use { }` 或 `close()` 关闭状态（state）；`close()` 是幂等的。

在 Android 上，`print` 输出到 Lua 的标准输出，通常不会出现在 logcat 中。可以显式绑定一个日志函数：

```kotlin
lua["log"] = { args -> println(args.joinToString(" ") { it.toString() }) }
```

## 读写全局变量

`[]` 运算符会自动转换值：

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

通过 `lua["name"]` 读取全局变量返回的是 `LuaValue` 句柄（handle），而不是转换后的对象。如需类型化转换，请使用 `lua.getAs<T>("name")` 或 `lua["name"].getAs<T>()`。`eval` 将第一个结果作为 `LuaValue` 返回（脚本没有返回值时是 `nil` 句柄）；`evalAll` 以列表形式返回所有结果。

## 以不同方式运行脚本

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

脚本存在语法错误时，`compile` 抛出类型为 `LuaException.LuaError.SYNTAX` 的 `LuaException`。`eval`/`run` 对脚本运行时错误抛出 `RUNTIME`。

## 注册 Kotlin 函数

通过 `bind` 或 `lua.function` 注册的 Kotlin 函数会以 `List<LuaValue>` 接收全部 Lua 参数：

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

返回 `Unit` 会产生零个 Lua 结果；返回 `null` 会产生一个 `nil` 结果；返回 `luaReturn(...)` 会产生多个结果。普通 Kotlin 值按照[Kotlin 与 Lua 之间的转换（conversion）](conversion.md)中的规则转换。

## 处理 Lua 错误

Lua 错误以 `io.github.begoniahe.luakt.LuaException` 形式报告：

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

全部错误类别（`SYNTAX`、`RUNTIME`、`MEMORY`、`FILE`、`JAVA` 等）见 [`LuaException.LuaError`](../../luakt/src/main/java/io/github/begoniahe/luakt/LuaException.java)。`LuaException.errorObject` 保存原始 Lua 错误对象（例如传给 `error({...})` 的表），而 `message` 保留带回溯（traceback）的文本；持有注册表引用的句柄仅在所属状态保持打开期间有效。

## 选择性打开标准库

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

可用的库名称为 `base`、`string`、`table`、`math`、`utf8`、`os`、`io`、`coroutine`、`debug` 和 `package`。打开 `package` 还会安装[模块与 Android 集成](modules-and-android.md)中描述的模块加载搜索器（searcher）。对未知库名调用 `openLibrary` 会抛出运行时 `LuaException`。

## 生命周期、栈使用规范与线程

- `LuaState.close()` 是幂等的，并释放原生状态。由该状态创建的协程（coroutine）也应关闭（或使用 `use`），不过关闭父状态最终会清理它们。
- `LuaState.from(existing.raw)` 包装已有的底层状态，不会创建新的虚拟机（VM）；关闭这个包装器会关闭共享的底层状态。
- 使用底层 `Lua` API 时，优先使用 `lua.withStack { L -> ... }`。无论成功还是失败，它都会把 Lua 栈（stack）恢复到进入时的高度。高层操作（`eval`、`run`、表访问、`LuaValue` 调用）本身已经保持栈高度不变。
- `LuaState` 不是线程安全的。请为每个线程使用独立状态，或自行加锁串行化对某个状态的全部访问。

## 接下来阅读

- [Kotlin 与 Lua 之间的转换（conversion）](conversion.md)
- [从 Lua 调用 Java 与 Kotlin](java-interop.md)
- [模块与 Android 集成](modules-and-android.md)
- [协程、调试与底层 API](coroutines-and-debug.md)
