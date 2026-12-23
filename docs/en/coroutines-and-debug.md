# Coroutines, debug and low-level API

This guide covers explicit Lua coroutine control from Kotlin, debug
information and hooks, and the low-level `Lua` API exposed through
`LuaState.raw`.

## Coroutines across the Kotlin boundary

A Kotlin function called from Lua cannot yield across the JNI boundary.
Instead, create a Lua coroutine and drive it explicitly from Kotlin with
`LuaState.coroutine(function)`:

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

`LuaCoroutine` exposes:

- `resume(vararg args): LuaResumeResult` (also `invoke(...)`): resumes the
  coroutine, passing `args` as the values returned by the pending
  `coroutine.yield`, and returns the yielded/returned values.
- `LuaResumeResult.yielded`: `true` when the coroutine yielded, `false` when it
  finished or failed.
- `LuaResumeResult.values`: the yielded/returned values as `LuaValue` handles.
- `isYieldable`: whether the coroutine thread can yield at the current point.
- `status`: `LuaException.LuaError` status (`OK`, `YIELD`, ...).
- `close()`: idempotent; closes the Lua thread and runs pending `__close`
  handlers (for example a `local guard <close> = ...` variable still active at
  the yield point).

Error and lifecycle rules:

- If the coroutine raises a Lua error, `resume` throws `LuaException` with the
  error message. The coroutine becomes dead; another `resume` throws
  `IllegalStateException` (`cannot resume a dead coroutine`).
- Resuming a closed coroutine throws `IllegalStateException`
  (`coroutine is closed`).
- The coroutine function must belong to the same `LuaState`; otherwise
  `LuaState.coroutine` throws `IllegalArgumentException`
  (`Coroutine function belongs to a different Lua state`).
- Creating/closing a coroutine does not leak stack slots in the parent state.

Lua callbacks registered from Kotlin still work inside a coroutine as long as
they do not attempt to yield from Kotlin itself:

```lua
function staged()
    local value = coroutine.yield(double(3)) -- Kotlin callback runs, Lua yields
    return double(value)
end
```

## Debug API

`LuaState.raw` exposes the Lua 5.5 debug interface through `getInfo`,
`getLocal`, `setLocal` and hooks.

### Inspecting frames

```kotlin
lua["probe"] = { _ ->
    val raw = lua.raw
    val top = raw.getTop()
    try {
        // level 1 is the caller (a Lua function); level 0 is this C function
        val frame = raw.getInfo(1, "nSlut")
        if (frame != null) {
            println(frame.what)          // "Lua", "C", "main" or "tail"
            println(frame.shortSrc)      // chunk name
            println(frame.currentLine)
            println(frame.nparams)       // parameters count (needs option 'u')
            println(frame.isVararg)      // needs option 'u'
            println(frame.nups)          // upvalues count (needs option 'u')
            println(frame.lineDefined)
            println(frame.lastLineDefined)
        }
    } finally {
        raw.setTop(top)
    }
    Unit
}
```

`getInfo(level, options)` supports these option characters:

| Option | Fields filled |
| --- | --- |
| `n` | `name`, `nameWhat` |
| `S` | `source`, `shortSrc`, `lineDefined`, `lastLineDefined`, `what` |
| `l` | `currentLine` |
| `u` | `nups`, `nparams`, `isVararg` |
| `t` | `isTailCall` |
| `r` | `ftransfer`, `ntransfer` |

Passing `null` uses the default `"nSl"`. Any other option character throws
`IllegalArgumentException` (`Unsupported lua_getinfo option: ...`). Levels that
do not exist return `null`. Remember that fields covered by an option you did
not request may be uninitialized; request `u` before checking `nparams`,
`isVararg` or `nups`.

Local variables:

```kotlin
val raw = lua.raw
val name = raw.getLocal(level, index) // pushes the value, returns the name or null
if (name != null) {
    val value = raw.toInteger(-1)
    raw.pop(1)
}

raw.push(99)
val changed = raw.setLocal(level, index) // expects the new value on top (popped)
```

### Hooks

```kotlin
import io.github.begoniahe.luakt.Lua55Consts

lua.raw.setHook({ info ->
    // Runs synchronously inside the VM; must not yield, raise Lua errors,
    // mutate the Lua stack, or assume a particular thread.
    if (info.event == Lua55Consts.LUA_HOOKLINE) {
        println("line ${info.currentLine}")
    }
}, Lua55Consts.LUA_MASKLINE, 0)

println(lua.raw.getHookMask())
println(lua.raw.getHookCount())

lua.raw.setHook(null, 0, 0) // clears the hook
```

- `LuaHook.onEvent(LuaDebugInfo)` receives debug info built with `nSlutr`.
- Exceptions thrown by a Kotlin hook callback are discarded by the runtime; a
  hook failure must not corrupt Lua execution.
- `setHook(null, 0, 0)` clears the hook; `getHookMask()` returns `0` after
  clearing.
- Hook callbacks run on the Lua VM thread synchronously. Treat them as
  read-only observers.

Runtime error messages from protected calls include a Lua traceback with nested
Lua frames (for example `stack traceback:` and function names).

## The low-level `Lua` API

`lua.raw` implements `io.github.begoniahe.luakt.Lua`, a Java-friendly adapter
over the Lua 5.5 C API plus protected helpers. The `Lua55Natives` class is the
generated JNI boundary.

Important groups of operations:

- **Stack**: `getTop`, `setTop`, `push`, `pushNil`, `pushLightUserdata`,
  `pushValue`, `pop`, `insert`, `remove`, `replace`, `copy`, `rotate`,
  `absIndex`, `checkStack`, `get`, `fromNull`, `type`, `isString`, `isNumber`,
  `isInteger`, `isBoolean`, `isNil`, `isTable`, `isLightUserdata`,
  `isCfunction`, ...
- **Values**: `toNumber`, `toInteger`, `toBoolean`, `toString`, `toBuffer`,
  `toDirectBuffer`, `toObject`, `toJavaObject`, `toPointer`, `toMap`, `toList`,
  `stringToNumber`.
- **Protected operations**: `pCall`, `load`, `run`, `dump`, `arith`, `concat`,
  `length`, `equal`, `lessThan`, `getField`, `setField`, `getTable`,
  `setTable`, `getI`, `setI`, `getGlobal`, `setGlobal`, `getMetaField`,
  `callMeta`, `toLuaString`. Metamethod-invoking operations are routed through
  C-side protected `pcall` helpers so Lua errors become `LuaException` instead
  of long-jumping across JNI frames.
- **Tables/metatables**: `createTable`, `newTable`, `rawGet`, `rawSet`,
  `rawGetI`, `rawSetI`, `rawGetP`, `rawSetP`, `rawLength`, `next`,
  `getMetatable`, `setMetatable`, `newRegisteredMetatable`,
  `getRegisteredMetatable`, `testUserdata`.
- **Closures and messages**: `getUpValue`, `setUpValue`, `where`, `traceback`,
  `warning`.
- **Registry references**: `ref()` pops a value and returns a registry
  reference; `refGet(ref)` pushes it; `unref(ref)` frees it. In Lua 5.5 a freed
  slot becomes a freelist link and the next `ref()` reuses the slot.
- **Java interop**: `pushJavaObject`, `pushJavaArray`, `pushJavaClass`,
  `toProxy(type)`, `createProxy(interfaces, degree)`, `pushJavaFunction`.
- **Debug**: `getInfo`, `getLocal`, `setLocal`, `setHook`, `getHookMask`,
  `getHookCount`.
- **Garbage collector**: `gc()` for a full cycle, plus
  `gc(mode, arg1, arg2, arg3)` using `Lua55Consts.LUA_GC*` modes.
- **Userdata**: `newUserdata(size, nuv)`, `getUserValue(index, n)`,
  `setUserValue(index, n)`, `toUserdata`.
- **Threads/modules**: `newThread`, `closethread(from)`, `requiref(name, global)`,
  `setExternalLoader`, `loadExternal`.

### Stack guards and restoring the stack

The low-level API performs stack checks and exposes `checkStack(n)` for
operations that push several values. Prefer `lua.withStack { L -> ... }` around
custom low-level code so the stack height is restored even if an exception is
thrown:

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
// The stack is back at its original height here.
```

`LuaValue.useStack { L -> ... }` does the same relative to a value's state.

### Manual `pcall`

```kotlin
lua.withStack { L ->
    L.load("return 1, 'two', true")
    L.pCall(0, Lua55Consts.LUA_MULTRET)
    println(L.getTop()) // 3 results
    L.load("return 'a', 'b'")
    L.pCall(0, 1)       // ask for exactly one result
}
```

`pCall(nArgs, nResults)` installs a traceback message handler; on failure it
throws `LuaException` and leaves the stack at the entry height for the
protected call. Successful top-level protected calls clear any stale Java
throwable. `Lua55Consts.LUA_MULTRET` requests all results.

### Threads and cleanup

- `newThread()` creates a sub-thread and pushes it onto the parent stack.
- `thread.closethread(parent)` closes a sub-thread and runs its pending
  finalizers. It rejects closing the main/self thread
  (`A thread cannot close itself from the host`) and threads from another Lua
  state (`Not sharing same global state`).
- `LuaState.close()`, sub-thread `close()` and `LuaCoroutine.close()` are
  idempotent.

### Error types

`LuaException` carries `type: LuaException.LuaError`:

- `SYNTAX` — compile/load syntax errors;
- `RUNTIME` — Lua runtime errors;
- `MEMORY` — allocation errors;
- `FILE` — file-related errors;
- `GC`, `HANDLER`, `YIELD`, `OK`, `UNKNOWN` — other Lua status codes;
- `JAVA` — Java-side proxy/interop errors (for example missing proxy method or
  closed state).

`errorObject` holds the raw Lua error object captured before the stack is
restored. String errors, numbers and tables raised with `error(value)` (for
example `error({ code = 7 })`) can be inspected without parsing the message;
`message` still carries the traceback-annotated text. Handles that reference
registry values stay valid only while the Lua state that raised the error stays
open.

```kotlin
val failure = assertThrows(LuaException::class.java) {
    lua.run("error({ code = 7 })")
}
val fields = failure.errorObject?.toJavaObject() as Map<*, *>
assertEquals(7.0, fields["code"])
```

See [acceptance.md](acceptance.md) for the tests covering these behaviors.
