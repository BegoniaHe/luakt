# Kotlin 与 Lua 之间的转换（conversion）

本指南说明值如何在 Kotlin 与 Lua 边界双向传递，以及如何使用 `LuaValue` 句柄安全地检查和操作 Lua 值。

## Kotlin 到 Lua

通过 `lua["name"] = value`、`bind(name, value)`、表（table）的 `set` 调用以及函数参数/返回值压入的值，都会使用完整的递归转换：

| Kotlin 值 | Lua 结果 |
| --- | --- |
| `null` | `nil` |
| `Boolean` | boolean |
| `String` | string（UTF-8） |
| `Byte`、`Short`、`Int`、`Long` | integer（64 位 Lua 整数） |
| `Char` | 整数编码 |
| `Float`、`Double` | float |
| `ByteBuffer` | string（剩余字节） |
| `Map<K, V>` | 表，键和值都会递归转换 |
| `Iterable`、`Collection`（`List`、`Set` 等） | 序列表（键为 `1..n`） |
| Kotlin/Java 数组（`IntArray`、`Array<String>` 等） | 序列表（副本） |
| `Class` | 类用户数据（class userdata，可调用构造器，可访问静态成员） |
| 其他 Kotlin/Java 对象 | Java 对象用户数据（userdata），支持方法与字段分发 |
| `LuaValue` | 其底层 Lua 值 |
| `JFunction` | 由该回调支撑的 Lua 函数 |

### 容器会变成 Lua 表

```kotlin
lua["config"] = mapOf(
    "name" to "luakt",
    "values" to listOf(10, 20, 30),
    "nested" to mapOf("ok" to true),
    2 to "two",
)

lua.run("return config.name, #config.values, config.values[2], config.nested.ok, config[2]")
```

Map 和集合（collection）都是快照：之后修改 Lua 表不会改变原 Kotlin 集合，反之亦然。转换是递归的，Map 的键和值也遵循同样的规则。

### 数组：表还是实时 Java 数组

通过高层 API 从 Kotlin 压入数组时，数组会被复制为 Lua 序列表：

```kotlin
lua["numbers"] = intArrayOf(1, 2, 3)
// Lua sees { 1, 2, 3 }
```

如果 Lua 需要通过 `arr[i]` 读写实时的 Java 数组，请使用底层 API 将其作为 Java 数组用户数据压栈，或在 Lua 中创建：

```kotlin
lua.withStack { L ->
    L.pushJavaArray(arrayOf("a", "b"))
    L.setGlobal("strings")
}
lua.run("strings[1] = 'z'") // mutates the Kotlin array
```

或在 Lua 中：

```lua
local String = java.import('java.lang.String')
local arr = java.array(String, 2)
arr[1] = 'a'
arr[2] = 'b'
```

Java 数组用户数据使用从 1 开始的索引，`#arr` 返回长度，越界访问会引发 Lua 错误，并在 Kotlin 中表现为 `LuaException`，其 cause 为对应的 Java 数组异常。

### 二进制字符串

`ByteBuffer` 值会被压入为包含剩余字节的 Lua 字符串。如果缓冲区不是 direct 的，会先被复制。要读取二进制 Lua 字符串，请使用底层 API（`raw.toBuffer(-1)` / `raw.toString(-1)`）；`getString()` 对 Lua 字符串返回 `String`，对其他 Lua 类型返回 `null`。

```kotlin
val bytes = byteArrayOf(65, 0, 66)
val buffer = ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); flip() }
lua["bin"] = buffer
check(lua.evalAs<Int>("return #bin") == 3)

val returned = lua.eval("return string.char(65, 0, 66)").raw.toBuffer()
```

## Lua 到 Kotlin

Lua 结果以 `LuaValue` 句柄返回。`LuaValue` 在 Lua 注册表（registry）中保存引用，因此在所属状态关闭或句柄被垃圾回收（garbage collection, GC）之前，该值始终有效。

### 检查值

```kotlin
val value = lua.eval("return { a = 1, b = 'two' }")
println(value.type)      // TABLE
println(value.isTable)   // true
println(value.isNil)     // false
println(value.length)    // 0 (raw length of a hash-only table)
```

可用的类型标志：`isNil`、`isBoolean`、`isNumber`、`isInteger`、`isString`、`isFunction`、`isTable`、`isUserdata`、`isThread`、`isLightUserdata`。`isTruthy` 遵循 Lua 规则（`nil` 和 `false` 为假；`0` 和 `""` 为真）。`state` 返回所属的底层 `Lua` 状态，`raw` 暴露底层 Java `LuaValue` 句柄。

`length` 返回不带元方法的原始长度（Lua 的 `lua_rawlen`）；`luaLength()` 调用 Lua 的 `#` 语义，包括 `__len`。

### 类型化转换

`getAs<T>()` 执行类型化转换，并在值无法转换时返回 `null`：

```kotlin
assertEquals(42, lua.eval("return 42").getAs<Int>())
assertEquals(42L, lua.eval("return 42").getAs<Long>())
assertNull(lua.eval("return 42").getAs<String>())
assertNull(lua.eval("return {}").getAs<Int>())

assertEquals(42, lua.eval("return 42").getInt())
assertEquals("text", lua.eval("return 'text'").getString())
assertNull(lua.eval("return 'text'").getInt()) // type mismatch
```

支持的类型化目标包括：

- 数值基本类型及其装箱类型（`Int`、`Long`、`Short`、`Byte`、`Float`、`Double`、`Number`、`Char`）；
- `Boolean`/`boolean`；
- `String` 和 `ByteBuffer`（针对 Lua 字符串）；
- `List`（表的序列部分）、`Map`（表的全部条目）；
- 数组（例如 `IntArray`、`Array<String>`），来自序列表；
- 由表或函数实现的 Java/Kotlin 接口（创建代理（proxy））；
- 可赋值给目标类型的 Java 用户数据；
- `LuaValue` 本身。

泛型集合目标（`List<T>`、`Collection<T>`、`Iterable<T>`、`Set<T>` 和 `Map<K, V>`）会按声明的类型参数递归转换，因此元素类型得以保留：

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

未提供泛型类型参数时（例如 `List<*>` 或基于类的 `getAs(List::class.java)`），元素回退到默认对象转换，数字会变成 `Double`：

```kotlin
assertEquals(listOf(1.0, 2.0), lua.eval("return { 1, 2 }").getAs<List<*>>())
```

便捷读取方法 `getInt()`、`getLong()`、`getDouble()`、`getString()` 和 `getBoolean()` 会先检查原生 Lua 类型，不匹配则返回 `null`（它们不会把数字转成字符串，也不会把布尔值转成数字）。

### 默认对象转换

`toJavaObject()` 按 Lua/LuaJava 的默认规则转换：

- `nil` → `null`
- boolean → `Boolean`
- number → `Double`
- string → `String`
- 表 → `Map<Object, Object>`（其中的数字为 `Double`）
- Java 用户数据 → 原始 Java 对象
- 函数/线程 → 保留的 Lua 值句柄

### 表

`LuaValue` 提供结构化的表访问，使用从 1 开始的数字索引：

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

`get`/`set` 会调用元方法（metamethod）；`rawGet`/`rawSet` 会绕过它们。支持字符串、整数和 `LuaValue` 键，值使用完整的递归转换。`luaEquals(other)` 按 Lua `==` 语义（包括 `__eq`）比较两个值，`rawEquals(other)` 则不调用元方法直接比较原始值；两者都要求值来自同一状态。

```kotlin
val aliases = lua.evalAll("local t = {}; return t, t")
assertTrue(aliases[0].rawEquals(aliases[1]))
assertTrue(aliases[0].luaEquals(aliases[1]))
```

### 元表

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

### 调用 Lua 函数

```kotlin
lua.run("function sum(...) local n = 0 for i = 1, select('#', ...) do n = n + select(i, ...) end return n, ... end")
val sum = lua["sum"]

val first = sum(1, 2, 3)               // first result: LuaValue(6)
val all = sum.callAll(1, 2, 3)         // list of LuaValue: [6, 1, 2, 3]
```

`invoke`/`()` 返回第一个结果；函数没有返回值时返回一个 `nil` `LuaValue`。参数按完整转换规则从 Kotlin 转换，调用结束后栈会被恢复。

### 接口与代理

Lua 表可以通过 `toProxy<T>()` 实现接口：

```kotlin
interface Adder {
    fun add(a: Int, b: Int): Int
}

lua.run("calc = { add = function(self, a, b) return a + b end }")
val adder = lua["calc"].toProxy<Adder>()
assertEquals(30, adder.add(10, 20))
```

每次方法调用都会查找同名的表字段，并把代理对象作为第一个参数（`self`）传入，然后是方法参数。如果字段缺失，接口默认方法、`hashCode`、`equals` 和 `toString` 由代理处理；否则抛出类型为 `LuaError.JAVA` 的 `LuaException`，消息为 `method not implemented`。在状态关闭后使用代理会抛出消息为 `lua state closed` 的 `LuaException`。

Lua 函数也可以通过同一个 `toProxy` 实现函数式接口（functional interface）：

```kotlin
fun interface UnaryOp {
    fun apply(value: Int): Int
}

val op = lua.eval("return function(self, value) return value * 2 end")
    .toProxy<UnaryOp>()
assertEquals(10, op.apply(5))
```

关于如何通过 `java.proxy` 将 Kotlin/Java 接口映射到 Lua，参见[从 Lua 调用 Java 与 Kotlin](java-interop.md)。
