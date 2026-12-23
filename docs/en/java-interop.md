# Java and Kotlin interop from Lua

Kotlin and Java objects are exposed to Lua as userdata with automatic member
dispatch. Classes are exposed as class userdata that can be called as
constructors and used for static member access.

## Objects, classes, fields and methods

```kotlin
class Greeter(@JvmField val prefix: String) {
    @JvmField
    var count: Int = 0

    fun greet(name: String): String = "$prefix, $name!"
    fun add(a: Int, b: Int): Int = a + b

    companion object {
        @JvmStatic
        fun twice(value: Int): Int = value * 2
    }
}

LuaState.create().use { lua ->
    val greeter = Greeter("Hello")
    lua["greeter"] = greeter
    lua["Greeter"] = Greeter::class.java

    lua.run(
        """
        assert(greeter:greet('Lua') == 'Hello, Lua!')
        assert(greeter:add(7, 8) == 15)
        greeter.count = 9
        assert(greeter.count == 9)

        local created = Greeter('Hi')
        assert(created:greet('Kotlin') == 'Hi, Kotlin!')
        assert(Greeter:twice(7) == 14)
        """,
    )
    check(greeter.count == 9)
}
```

- **Methods** are called with `obj:method(args)` and static methods with
  `Class:method(args)`.
- **Fields** are read and written with `obj.field` and `Class.FIELD`. Public
  Java fields and `@JvmField` Kotlin fields are used directly.
- **Kotlin properties and JavaBeans** are exposed through their accessors when
  no matching field exists: `getName()`/`isName()` for reads and `setName(...)`
  for writes. Read-only properties work for reads and reject writes. If a
  getter throws, the exception is propagated to Lua and surfaces as a
  `LuaException` whose cause is the original throwable.
- Top-level Kotlin functions and `@JvmStatic` companion methods can be reached
  through their synthetic class userdata (for example
  `lua["FileKt"] = SomeFileKt::class.java`).

### Overloads, varargs and nulls

When multiple methods or constructors match the name, conversions are scored
and the cheapest match wins. Exact primitive/string/Boolean matches beat
widening and boxing; integer values prefer `Int`, then `Long`, then `Double`;
floating values prefer `Double`, then `Float`. Java varargs methods and
constructors accept any trailing number of arguments (including zero).

```kotlin
class Target {
    fun pick(value: Int) = "int:$value"
    fun pick(value: Long) = "long:$value"
    fun pick(value: Double) = "double:$value"
    fun pick(value: String) = "string:$value"
    fun pick(value: Boolean) = "boolean:$value"
    fun pick(value: Any?) = "object:$value"

    fun sum(vararg values: Int) = values.sum()
    fun join(vararg values: Any?) = values.joinToString("-")
}

lua["target"] = Target()
lua.run(
    """
    assert(target:pick(3) == 'int:3')
    assert(target:pick(9007199254740993) == 'long:9007199254740993')
    assert(target:pick(1.5) == 'double:1.5')
    assert(target:pick(1.0) == 'double:1.0')
    assert(target:pick('x') == 'string:x')
    assert(target:pick(true) == 'boolean:true')
    assert(target:sum(1, 2, 3) == 6)
    assert(target:sum() == 0)
    assert(target:join(1, 'x', true) == '1-x-true')
    """,
)
```

A Lua `nil` argument converts to `null` for reference parameters and prefers
the `Object`/`Any?` overload; if only primitive or non-null reference overloads
exist, the call does not match. Calling a method with arguments that match no
overload raises a Lua error containing
`no matching method found: <name>`; constructors raise
`no matching constructor found`.

## Arrays

Lua sequence tables are accepted for primitive and object array parameters:

```kotlin
class Numbers {
    fun sumInts(values: IntArray): Int = values.sum()
    fun joinStrings(values: Array<String>): String = values.joinToString("+")
    fun makeInts(): IntArray = intArrayOf(3, 4, 5)
}

lua["numbers"] = Numbers()
lua.run(
    """
    assert(numbers:sumInts({1, 2, 3}) == 6)
    assert(numbers:joinStrings({'a', 'b'}) == 'a+b')
    local arr = numbers:makeInts()
    assert(#arr == 3 and arr[1] == 3)
    """,
)
```

There are two array representations to keep in mind:

1. **Lua sequence tables** — created when a Kotlin array is assigned with
   `lua["x"] = array`. These are copies.
2. **Java array userdata** — created with the low-level `L.pushJavaArray(array)`
   or in Lua with `java.array`. These read and write the live Java array using
   1-based indexing and `#arr`, and out-of-bounds access raises a Lua error
   (wrapped as `LuaException` with the Java array exception as cause).

Java methods that return arrays to Lua expose them so that numeric indexing and
`#` work like a normal sequence.

## Proxies: Lua implementing Kotlin/Java interfaces

### From Kotlin: `toProxy`

```kotlin
interface Greeter {
    fun greet(name: String): String
    fun add(a: Int, b: Int): Int
    fun fail(): String
}

lua.run(
    """
    greeter = {
        greet = function(self, name) return 'hello ' .. name end,
        add = function(self, a, b) return a + b end,
        fail = function(self) error('proxy failure') end,
    }
    """,
)
val proxy = lua["greeter"].toProxy<Greeter>()
check(proxy.greet("lua") == "hello lua")
check(proxy.add(3, 4) == 7)
```

- Each Java interface method is dispatched to a table field of the same name,
  called with the proxy object as the first argument (`self`) followed by the
  method arguments.
- Arguments are converted with semi conversion (Java objects stay userdata),
  and the return value is converted to the method's declared return type.
- Missing fields fall back to interface default methods, `hashCode`, `equals`
  and `toString`. Anything else throws `LuaException` with
  `LuaError.JAVA` (`method not implemented: ...`).
- Invoking a proxy after its state is closed throws
  `LuaException` (`lua state closed`).
- A Lua function can implement a functional interface through `toProxy`; the
  function is stored under the interface's functional descriptor name and is
  invoked with the proxy as `self`.

### From Lua: `java.proxy`

`java.proxy` creates a Java proxy implementing one or more interfaces and
backs it with a Lua table or function on top of the stack:

```lua
local greeter = java.proxy('com.example.Greeter', {
    greet = function(self, name) return 'java:' .. name end,
    add = function(self, a, b) return a * b end,
    fail = function(self) error('proxied failure') end,
})

assert(greeter:greet('lua') == 'java:lua')
assert(greeter:add(3, 4) == 12)
```

The interface may be specified by class name string or as a class userdata
pushed from Kotlin. Multiple interfaces are allowed; the backing table/function
must be the last argument. Passing a non-interface reports
`bad argument #i to 'java.proxy' (expecting an interface)`. Calls into the
proxy run the Lua function; Lua errors surface in Kotlin as `LuaException`
with the error message.

`java.unwrap(proxy)` returns the backing Lua table/function for a proxy created
by `java.proxy` in the same state. Using it on a non-proxy object or a proxy
from a different state raises a Lua error.

## The `java` library

The `java` global table is installed whenever a `LuaState` is created (even
with `openLibraries = false`). It provides these helpers:

| Function | Purpose |
| --- | --- |
| `java.import(name)` | Imports a class by binary name and returns class userdata. Unknown classes raise an error. |
| `java.new(class, ...)` | Invokes a constructor through overload resolution. The first argument must be class or object userdata. |
| `java.method(objOrClass, name[, signature])` | Returns a bound closure for a named method (with an optional JNI-style signature). With an invalid first argument it raises an error. |
| `java.luaify(value)` | Converts a value with full conversion (primitives stay as-is; Java collections/arrays may become Lua tables). |
| `java.unwrap(proxy)` | Returns the backing Lua value of a `java.proxy` proxy from the same state. |
| `java.proxy([interfaces...], backing)` | Creates a Java proxy implementing the interfaces with a Lua table/function. |
| `java.array(class, n[, n2, ...])` | Creates a Java array (one or more dimensions). `class` must be a class/object userdata, not a class-name string. |
| `java.caught()` / `java.catched()` | Returns the most recent Java `Throwable` passed to Lua (for example after a protected call caught a Java exception). |
| `java.detach(thread)` | Closes and detaches a Lua sub-thread that was adopted by the host (advanced); rejects the main state. |
| `java.loadlib(class, method)` | Loads a static `int method(Lua)` function as a Lua callable (advanced loader mechanism). |

Example:

```lua
local String = java.import('java.lang.String')
local sb = java.import('java.lang.StringBuilder')('hi')
sb:append('!')
assert(sb:toString() == 'hi!')

local arr = java.array(String, 2)
arr[1] = 'a'
arr[2] = 'b'
assert(arr[1] .. arr[2] == 'ab')

local ok = pcall(function() return arr[3] end)
assert(not ok)
local caught = java.caught()
assert(caught ~= nil)
```

When a Lua protected call catches a Java exception, `java.caught()` exposes the
underlying throwable. In Kotlin, the same failure surfaces as `LuaException`
with the original exception as `cause`. On a successful top-level protected
call the stale throwable is cleared (`raw.getJavaError() == null`).

## Reflection and R8

Interop uses only `java.lang.reflect`; `kotlin-reflect` is not required.
Because Lua scripts look up application classes and members by name at runtime,
add keep rules in your app for classes exposed to scripts:

```proguard
-keep class com.example.mygame.** { *; }
```

The library ships consumer rules that keep its own JNI entry points
(`JuaAPI`, `Lua55Natives`, `LuaHook`, `LuaDebugInfo`); see
[modules-and-android.md](modules-and-android.md#r8-and-proguard).

## Threading

Proxy dispatch and userdata member calls run on the calling thread and use the
state's Lua stack. Do not call a `LuaState` or its proxies concurrently from
multiple threads without external synchronization.
