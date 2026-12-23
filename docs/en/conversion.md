# Conversion between Kotlin and Lua

This guide describes how values cross the Kotlin/Lua boundary in both
directions, and how to use `LuaValue` handles to inspect and manipulate Lua
values safely.

## Kotlin to Lua

Values assigned through `lua["name"] = value`, `bind(name, value)`, table
`set` calls and function arguments/returns are pushed with full recursive
conversion:

| Kotlin value | Lua result |
| --- | --- |
| `null` | `nil` |
| `Boolean` | boolean |
| `String` | string (UTF-8) |
| `Byte`, `Short`, `Int`, `Long` | integer (64-bit Lua integer) |
| `Char` | integer code |
| `Float`, `Double` | float |
| `ByteBuffer` | string (the remaining bytes) |
| `Map<K, V>` | table with recursively converted keys and values |
| `Iterable`, `Collection` (`List`, `Set`, ...) | sequence table (keys `1..n`) |
| Kotlin/Java arrays (`IntArray`, `Array<String>`, ...) | sequence table (copy) |
| `Class` | class userdata (constructor callable, static members accessible) |
| Other Kotlin/Java objects | Java object userdata with method/field dispatch |
| `LuaValue` | the underlying Lua value |
| `JFunction` | Lua function backed by the callback |

### Containers become Lua tables

```kotlin
lua["config"] = mapOf(
    "name" to "luakt",
    "values" to listOf(10, 20, 30),
    "nested" to mapOf("ok" to true),
    2 to "two",
)

lua.run("return config.name, #config.values, config.values[2], config.nested.ok, config[2]")
```

Maps and collections are snapshots: modifying the Lua table afterwards does
not mutate the original Kotlin collection and vice versa. Conversion is
recursive, and map keys/values are converted with the same rules.

### Arrays: tables or live Java arrays

When pushed from Kotlin through the high-level API, arrays are copied to Lua
sequence tables:

```kotlin
lua["numbers"] = intArrayOf(1, 2, 3)
// Lua sees { 1, 2, 3 }
```

If Lua needs to read and write a live Java array through `arr[i]`, push the
array as Java array userdata with the low-level API, or create one in Lua:

```kotlin
lua.withStack { L ->
    L.pushJavaArray(arrayOf("a", "b"))
    L.setGlobal("strings")
}
lua.run("strings[1] = 'z'") // mutates the Kotlin array
```

Or from Lua:

```lua
local String = java.import('java.lang.String')
local arr = java.array(String, 2)
arr[1] = 'a'
arr[2] = 'b'
```

Java array userdata uses 1-based indexing, `#arr` returns the length, and
out-of-bounds access raises a Lua error that surfaces as `LuaException` with the
Java array exception as its cause.

### Binary strings

`ByteBuffer` values are pushed as Lua strings containing the remaining bytes.
If the buffer is not direct, it is copied first. To read binary Lua strings,
use the low-level API (`raw.toBuffer(-1)` / `raw.toString(-1)`); `getString()`
returns a `String` for Lua strings and `null` for other Lua types.

```kotlin
val bytes = byteArrayOf(65, 0, 66)
val buffer = ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); flip() }
lua["bin"] = buffer
check(lua.evalAs<Int>("return #bin") == 3)

val returned = lua.eval("return string.char(65, 0, 66)").raw.toBuffer()
```

## Lua to Kotlin

Lua results are returned as `LuaValue` handles. A `LuaValue` keeps a reference
in the Lua registry, so the value stays valid until the owning state is closed
or the handle is garbage collected.

### Inspecting values

```kotlin
val value = lua.eval("return { a = 1, b = 'two' }")
println(value.type)      // TABLE
println(value.isTable)   // true
println(value.isNil)     // false
println(value.length)    // 0 (raw length of a hash-only table)
```

Available type flags: `isNil`, `isBoolean`, `isNumber`, `isInteger`,
`isString`, `isFunction`, `isTable`, `isUserdata`, `isThread`,
`isLightUserdata`. `isTruthy` follows Lua
rules (`nil` and `false` are false; `0` and `""` are true). `state` returns the
owning low-level `Lua` state, and `raw` exposes the underlying Java `LuaValue`
handle.

`length` returns the raw length without metamethods (Lua's `lua_rawlen`);
`luaLength()` invokes Lua's `#` semantics, including `__len`.

### Typed conversion

`getAs<T>()` performs typed conversion and returns `null` when the value cannot
be converted:

```kotlin
assertEquals(42, lua.eval("return 42").getAs<Int>())
assertEquals(42L, lua.eval("return 42").getAs<Long>())
assertNull(lua.eval("return 42").getAs<String>())
assertNull(lua.eval("return {}").getAs<Int>())

assertEquals(42, lua.eval("return 42").getInt())
assertEquals("text", lua.eval("return 'text'").getString())
assertNull(lua.eval("return 'text'").getInt()) // type mismatch
```

Supported typed targets include:

- numeric primitives and boxed types (`Int`, `Long`, `Short`, `Byte`, `Float`,
  `Double`, `Number`, `Char`);
- `Boolean`/`boolean`;
- `String` and `ByteBuffer` (for Lua strings);
- `List` (sequence part of a table), `Map` (all entries of a table);
- arrays (for example `IntArray`, `Array<String>`) from sequence tables;
- Java/Kotlin interfaces implemented by a table or function (proxy creation);
- Java userdata assignable to the requested type;
- `LuaValue` itself.

Generic collection targets (`List<T>`, `Collection<T>`, `Iterable<T>`, `Set<T>`
and `Map<K, V>`) are converted recursively using their declared type arguments,
so element types are preserved:

```kotlin
assertEquals(listOf(1, 2, 3), lua.eval("return { 1, 2, 3 }").getAs<List<Int>>())
assertEquals(
    mapOf("a" to 1, "b" to 2),
    lua.eval("return { a = 1, b = 2 }").getAs<Map<String, Int>>(),
)
assertEquals(
    listOf(listOf("a"), listOf("b")),
    lua.eval("return { {'a'}, {'b'} }").getAs<List<List<String>>>(),
)
assertEquals(setOf(1, 2), lua.eval("return { 1, 2, 2 }").getAs<Set<Int>>())
```

When no generic type argument is supplied (for example `List<*>` or the
class-based `getAs(List::class.java)`), elements fall back to the default object
conversion and numbers become `Double`:

```kotlin
assertEquals(listOf(1.0, 2.0), lua.eval("return { 1, 2 }").getAs<List<*>>())
```

The convenience getters `getInt()`, `getLong()`, `getDouble()`,
`getString()` and `getBoolean()` check the native Lua type first and return
`null` if it does not match (they do not convert numbers to strings or
booleans to numbers).

### Default object conversion

`toJavaObject()` converts using Lua/LuaJava defaults:

- `nil` → `null`
- boolean → `Boolean`
- number → `Double`
- string → `String`
- table → `Map<Object, Object>` (numbers inside are `Double`)
- Java userdata → original Java object
- function/thread → preserved Lua value handle

### Tables

`LuaValue` provides structured table access with 1-based numeric indexing:

```kotlin
val table = lua.newTable()
table["name"] = "luakt"
table[1] = "first"
table["nested"] = mapOf("k" to "v")

assertEquals("luakt", table["name"].getAs<String>())
assertEquals("first", table[1].getAs<String>())
assertEquals("v", table["nested"]["k"].getAs<String>())

table.rawSet("raw", 7)
assertEquals(7, table.rawGet("raw").getAs<Int>())
table.rawSet("raw", null) // removes the entry
assertFalse(table.contains("raw"))

val keys = table.keys()
val values = table.values()
val entries = table.entries()
println(table.size())
```

`get`/`set` invoke metamethods; `rawGet`/`rawSet` bypass them. Strings,
integers and `LuaValue` keys are supported, and values are converted using full
recursive conversion. `luaEquals(other)` compares two values using Lua `==`
semantics (including `__eq`), while `rawEquals(other)` compares them without
metamethods; both require values from the same state.

```kotlin
val aliases = lua.evalAll("local t = {}; return t, t")
assertTrue(aliases[0].rawEquals(aliases[1]))
assertTrue(aliases[0].luaEquals(aliases[1]))
```

### Metatables

```kotlin
val mt = lua.tableOf(
    "__index" to mapOf("answer" to 42),
    "__len" to lua.function { _ -> 7 },
)
val value = lua.newTable()
value.setMetatable(mt)

assertEquals(42, value["answer"].getAs<Int>()) // from __index
assertEquals(7L, value.luaLength())             // from __len
assertEquals(0, value.length)                   // raw length

value.setMetatable(null) // clears the metatable
```

### Calling Lua functions

```kotlin
lua.run("function sum(...) local n = 0 for i = 1, select('#', ...) do n = n + select(i, ...) end return n, ... end")
val sum = lua["sum"]

val first = sum(1, 2, 3)               // first result: LuaValue(6)
val all = sum.callAll(1, 2, 3)         // list of LuaValue: [6, 1, 2, 3]
```

`invoke`/`()` returns the first result, or a nil `LuaValue` when the function
returns nothing. Arguments are converted from Kotlin with full conversion and
the stack is restored after the call.

### Interfaces and proxies

A Lua table can implement an interface with `toProxy<T>()`:

```kotlin
interface Adder {
    fun add(a: Int, b: Int): Int
}

lua.run("calc = { add = function(self, a, b) return a + b end }")
val adder = lua["calc"].toProxy<Adder>()
assertEquals(30, adder.add(10, 20))
```

Each method call looks up a table field with the same name, passes the proxy
object as the first argument (`self`), then the method arguments. If the field
is missing, default interface methods, `hashCode`, `equals` and `toString` are
handled by the proxy; otherwise it throws `LuaException` with
`LuaError.JAVA` and a `method not implemented` message. Using a proxy after its
state is closed throws `LuaException` with `lua state closed`.

A Lua function can implement a functional interface via the same `toProxy`:

```kotlin
fun interface UnaryOp {
    fun apply(value: Int): Int
}

val op = lua.eval("return function(self, value) return value * 2 end")
    .toProxy<UnaryOp>()
assertEquals(10, op.apply(5))
```

See [java-interop.md](java-interop.md) for mapping Kotlin/Java interfaces into
Lua with `java.proxy`.
