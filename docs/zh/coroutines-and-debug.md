# 协程、调试与底层 API

本指南涵盖从 Kotlin 显式控制 Lua 协程、调试信息与钩子（hook），以及通过 `LuaState.raw` 暴露的底层 `Lua` API。

## 跨越 Kotlin 边界的协程

从 Lua 调用的 Kotlin 函数不能跨越 JNI 边界让出（yield）。正确做法是创建 Lua 协程，并在 Kotlin 中通过 `LuaState.coroutine(function)` 显式驱动它：

```kotlin
import io.github.begoniahe.luakt.api.LuaState

LuaState.create().use { lua ->
    lua.run(
        """
        function counter(start)
            local total = start
            while true do
                local delta = coroutine.yield(total)
                if delta == nil then
                    return total
                end
                total = total + delta
            end
        end
        """,
    )
    lua.coroutine(lua["counter"]).use { co ->
        val first = co.resume(10)
        println(first.yielded)                       // true
        println(first.values[0].getAs<Int>())        // 10

        val second = co.resume(5)
        println(second.values[0].getAs<Int>())       // 15

        val done = co.resume()
        println(done.yielded)                        // false
        println(done.values[0].getAs<Int>())         // 15
    }
}
```

`LuaCoroutine` 提供以下成员：

- `resume(vararg args): LuaResumeResult`（同时提供 `invoke(...)`）：恢复（resume）协程，把 `args` 作为挂起的 `coroutine.yield` 的返回值传入，并返回让出或返回的值。
- `LuaResumeResult.yielded`：协程让出时为 `true`，结束或失败时为 `false`。
- `LuaResumeResult.values`：让出或返回的值，以 `LuaValue` 句柄形式给出。
- `isYieldable`：协程线程当前是否可以让出。
- `status`：`LuaException.LuaError` 状态（`OK`、`YIELD` 等）。
- `close()`：幂等；关闭 Lua 线程并运行挂起的 `__close` 处理函数（例如在让出点仍有效的 `local guard <close> = ...` 变量）。

错误与生命周期规则：

- 如果协程抛出 Lua 错误，`resume` 会抛出带错误消息的 `LuaException`。协程随即变为死亡状态，再次 `resume` 会抛出 `IllegalStateException`（`cannot resume a dead coroutine`）。
- 恢复已关闭的协程会抛出 `IllegalStateException`（`coroutine is closed`）。
- 协程函数必须属于同一个 `LuaState`，否则 `LuaState.coroutine` 抛出 `IllegalArgumentException`（`Coroutine function belongs to a different Lua state`）。
- 创建或关闭协程不会在父状态中泄漏栈（stack）槽位。

从 Kotlin 注册的回调在协程内仍然可以运行，只要它们不试图从 Kotlin 侧让出：

```lua
function staged()
    local value = coroutine.yield(double(3)) -- Kotlin 回调执行，Lua 让出
    return double(value)
end
```

## 调试 API

`LuaState.raw` 通过 `getInfo`、`getLocal`、`setLocal` 以及钩子（hook）暴露 Lua 5.5 的调试接口。

### 检查栈帧（frame）

```kotlin
lua["probe"] = { _ ->
    val raw = lua.raw
    val top = raw.getTop()
    try {
        // level 1 是调用者（Lua 函数）；level 0 是当前 C 函数
        val frame = raw.getInfo(1, "nSlut")
        if (frame != null) {
            println(frame.what)          // "Lua"、"C"、"main" 或 "tail"
            println(frame.shortSrc)      // chunk 名称
            println(frame.currentLine)
            println(frame.nparams)       // 参数个数（需要选项 'u'）
            println(frame.isVararg)      // 需要选项 'u'
            println(frame.nups)          // upvalue 个数（需要选项 'u'）
            println(frame.lineDefined)
            println(frame.lastLineDefined)
        }
    } finally {
        raw.setTop(top)
    }
    Unit
}
```

`getInfo(level, options)` 支持以下选项字符：

| 选项 | 填充的字段 |
| --- | --- |
| `n` | `name`、`nameWhat` |
| `S` | `source`、`shortSrc`、`lineDefined`、`lastLineDefined`、`what` |
| `l` | `currentLine` |
| `u` | `nups`、`nparams`、`isVararg` |
| `t` | `isTailCall` |
| `r` | `ftransfer`、`ntransfer` |

传入 `null` 使用默认的 `"nSl"`。其他任何选项字符都会抛出 `IllegalArgumentException`（`Unsupported lua_getinfo option: ...`）。不存在的层级返回 `null`。注意：未请求选项所覆盖的字段可能是未初始化值，因此在检查 `nparams`、`isVararg` 或 `nups` 之前请先请求 `u`。

局部变量：

```kotlin
val raw = lua.raw
val name = raw.getLocal(level, index) // 压入值，返回变量名或 null
if (name != null) {
    val value = raw.toInteger(-1)
    raw.pop(1)
}

raw.push(99)
val changed = raw.setLocal(level, index) // 期望新值在栈顶（会被弹出）
```

### 钩子

```kotlin
import io.github.begoniahe.luakt.Lua55Consts

lua.raw.setHook({ info ->
    // 在 VM 内同步运行；不得让出、引发 Lua 错误、修改 Lua 栈，
    // 也不要假设运行在某个特定线程上。
    if (info.event == Lua55Consts.LUA_HOOKLINE) {
        println("line ${info.currentLine}")
    }
}, Lua55Consts.LUA_MASKLINE, 0)

println(lua.raw.getHookMask())
println(lua.raw.getHookCount())

lua.raw.setHook(null, 0, 0) // 清除钩子
```

- `LuaHook.onEvent(LuaDebugInfo)` 接收使用 `nSlutr` 构建的调试信息。
- Kotlin 钩子回调抛出的异常会被运行时丢弃；钩子失败不得破坏 Lua 执行。
- `setHook(null, 0, 0)` 清除钩子；清除后 `getHookMask()` 返回 `0`。
- 钩子回调在 Lua VM 线程上同步运行。请把它们当作只读观察者。

受保护调用产生的运行时错误消息包含带嵌套 Lua 栈帧的 Lua 回溯（traceback）（例如 `stack traceback:` 和函数名）。

## 底层 `Lua` API

`lua.raw` 实现 `io.github.begoniahe.luakt.Lua`，这是在 Lua 5.5 C API 之上的、面向 Java 友好的适配层，并附加了受保护（protected）辅助方法。`Lua55Natives` 类是生成的 JNI 边界。

主要操作分组：

- **栈**：`getTop`、`setTop`、`push`、`pushNil`、`pushLightUserdata`、`pushValue`、`pop`、`insert`、`remove`、`replace`、`copy`、`rotate`、`absIndex`、`checkStack`、`get`、`fromNull`、`type`、`isString`、`isNumber`、`isInteger`、`isBoolean`、`isNil`、`isTable`、`isLightUserdata`、`isCfunction` 等。
- **值**：`toNumber`、`toInteger`、`toBoolean`、`toString`、`toBuffer`、`toDirectBuffer`、`toObject`、`toJavaObject`、`toPointer`、`toMap`、`toList`、`stringToNumber`。
- **受保护操作**：`pCall`、`load`、`run`、`dump`、`arith`、`concat`、`length`、`equal`、`lessThan`、`getField`、`setField`、`getTable`、`setTable`、`getI`、`setI`、`getGlobal`、`setGlobal`、`getMetaField`、`callMeta`、`toLuaString`。会调用元方法（metamethod）的操作都通过 C 侧的受保护 `pcall` 辅助函数路由，因此 Lua 错误会变成 `LuaException`，而不是跨 JNI 帧进行 longjmp。
- **表与元表**：`createTable`、`newTable`、`rawGet`、`rawSet`、`rawGetI`、`rawSetI`、`rawGetP`、`rawSetP`、`rawLength`、`next`、`getMetatable`、`setMetatable`、`newRegisteredMetatable`、`getRegisteredMetatable`、`testUserdata`。
- **闭包与消息**：`getUpValue`、`setUpValue`、`where`、`traceback`、`warning`。
- **注册表引用（registry reference）**：`ref()` 弹出一个值并返回注册表引用；`refGet(ref)` 将其压栈；`unref(ref)` 释放它。在 Lua 5.5 中，被释放的槽位会变成空闲链表（freelist）链接，下一次 `ref()` 会复用该槽位。
- **Java 互操作**：`pushJavaObject`、`pushJavaArray`、`pushJavaClass`、`toProxy(type)`、`createProxy(interfaces, degree)`、`pushJavaFunction`。
- **调试**：`getInfo`、`getLocal`、`setLocal`、`setHook`、`getHookMask`、`getHookCount`。
- **垃圾回收（GC）**：`gc()` 执行完整回收；`gc(mode, arg1, arg2, arg3)` 使用 `Lua55Consts.LUA_GC*` 模式。
- **用户数据（userdata）**：`newUserdata(size, nuv)`、`getUserValue(index, n)`、`setUserValue(index, n)`、`toUserdata`。
- **线程与模块**：`newThread`、`closethread(from)`、`requiref(name, global)`、`setExternalLoader`、`loadExternal`。

### 栈保护与恢复栈

底层 API 会执行栈检查，并为压入多个值的操作提供 `checkStack(n)`。围绕自定义底层代码，请优先使用 `lua.withStack { L -> ... }`，这样即使抛出异常，栈高度也会恢复：

```kotlin
val result = lua.withStack { L ->
    L.push("kept")
    L.createTable(0, 0)
    val table = L.getTop()
    L.push(42L)
    L.rawSetI(table, 1)
    L.rawGetI(table, 1)
    L.toInteger(-1)
}
println(result) // 42
// 此处栈已恢复到原始高度。
```

`LuaValue.useStack { L -> ... }` 相对于某个值所属的状态执行同样的恢复。

### 手动 `pcall`

```kotlin
lua.withStack { L ->
    L.load("return 1, 'two', true")
    L.pCall(0, Lua55Consts.LUA_MULTRET)
    println(L.getTop()) // 3 个结果
    L.load("return 'a', 'b'")
    L.pCall(0, 1)       // 只要一个结果
}
```

`pCall(nArgs, nResults)` 会安装回溯（traceback）消息处理器；失败时抛出 `LuaException`，并把栈留在受保护调用的入口高度。成功的顶层受保护调用会清除残留的 Java throwable。`Lua55Consts.LUA_MULTRET` 请求全部结果。

### 线程与清理

- `newThread()` 创建一个子线程并将其压入父栈。
- `thread.closethread(parent)` 关闭子线程并运行其挂起的终结器（finalizer）。它拒绝关闭主线程/自身线程（`A thread cannot close itself from the host`）以及来自其他 Lua 状态的线程（`Not sharing same global state`）。
- `LuaState.close()`、子线程 `close()` 与 `LuaCoroutine.close()` 都是幂等的。

### 错误类型

`LuaException` 携带 `type: LuaException.LuaError`：

- `SYNTAX` —— 编译/加载语法错误；
- `RUNTIME` —— Lua 运行时错误；
- `MEMORY` —— 分配错误；
- `FILE` —— 文件相关错误；
- `GC`、`HANDLER`、`YIELD`、`OK`、`UNKNOWN` —— 其他 Lua 状态码；
- `JAVA` —— Java 侧代理/互操作错误（例如缺少代理方法或状态已关闭）。

`errorObject` 保存恢复栈之前捕获的原始 Lua 错误对象。字符串错误、数字以及通过 `error(value)` 抛出的表（例如 `error({ code = 7 })`）可以直接检查，无需解析消息；`message` 仍包含带回溯（traceback）的文本。持有注册表引用的句柄仅在抛出错误的 Lua 状态保持打开期间有效。

```kotlin
val failure = assertThrows(LuaException::class.java) {
    lua.run("error({ code = 7 })")
}
val fields = failure.errorObject?.toJavaObject() as Map<*, *>
assertEquals(7.0, fields["code"])
```

覆盖这些行为的测试见[验收基线](acceptance.md)。
