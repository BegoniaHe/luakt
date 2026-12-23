# 从 Lua 调用 Java 与 Kotlin

Kotlin 和 Java 对象会以用户数据（userdata）的形式暴露给 Lua，并支持自动的成员分发（dispatch）。类则暴露为类用户数据，可以作为构造器调用，并用于访问静态成员。

## 对象、类、字段和方法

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

- **方法**通过 `obj:method(args)` 调用，静态方法通过 `Class:method(args)` 调用。
- **字段**通过 `obj.field` 和 `Class.FIELD` 读写。仅支持公共 Java 字段和 `@JvmField` Kotlin 字段。
- **Kotlin 属性与 JavaBeans** 在没有匹配字段时通过访问器暴露：读取使用 `getName()`/`isName()`，写入使用 `setName(...)`。只读属性可以读取但拒绝写入。如果 getter 抛出异常，异常会传播到 Lua，并在 Kotlin 中表现为 `LuaException`，其 cause 是原始 throwable。
- 顶层 Kotlin 函数和 `@JvmStatic` 伴生对象方法可以通过合成的类用户数据访问（例如 `lua["FileKt"] = SomeFileKt::class.java`）。

### 重载、可变参数与 null

当多个方法或构造器与名称匹配时，各个转换会打分，得分最低者胜出。精确的基本类型/字符串/布尔匹配优于拓宽（widening）和装箱（boxing）；整数值优先匹配 `Int`，其次 `Long`，再次 `Double`；浮点值优先匹配 `Double`，其次 `Float`。Java 可变参数（varargs）方法和构造器接受任意数量的尾随参数（包括零个）。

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

Lua 的 `nil` 参数会转换为引用参数的 `null`，并优先选择 `Object`/`Any?` 重载；如果只有基本类型或非空引用类型重载，则该调用不匹配。以不匹配任何重载的参数调用方法会引发包含 `no matching method found: <name>` 的 Lua 错误；构造器则引发 `no matching constructor found`。

## 数组

Lua 序列表可以作为基本类型数组和对象数组参数传入：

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

需要区分两种数组表示形式：

1. **Lua 序列表（sequence table）** — 通过 `lua["x"] = array` 赋值 Kotlin 数组时创建，是副本。
2. **Java 数组用户数据** — 通过底层 `L.pushJavaArray(array)` 或在 Lua 中通过 `java.array` 创建。它们使用从 1 开始的索引和 `#arr` 读写实时 Java 数组；越界访问会引发 Lua 错误（包装为 `LuaException`，cause 为 Java 数组异常）。

向 Lua 返回数组的 Java 方法会让数字索引和 `#` 像访问普通序列一样工作。

## 代理（proxy）：Lua 实现 Kotlin/Java 接口

### 从 Kotlin 侧：`toProxy`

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

- 每个 Java 接口方法都会分发到同名的表字段，调用时先传入代理对象（`self`），再传入方法参数。
- 参数使用半转换（semi conversion，Java 对象保持用户数据），返回值会转换为方法声明的返回类型。
- 缺失字段会回退到接口默认方法、`hashCode`、`equals` 和 `toString`。其他情况抛出类型为 `LuaError.JAVA` 的 `LuaException`（`method not implemented: ...`）。
- 状态关闭后调用代理会抛出 `LuaException`（`lua state closed`）。
- Lua 函数可以通过 `toProxy` 实现函数式接口；该函数会以接口函数描述符名保存，并传入代理作为 `self` 调用。

### 从 Lua 侧：`java.proxy`

`java.proxy` 创建一个实现一个或多个接口的 Java 代理，并以栈顶的 Lua 表或函数作为后端：

```lua
local greeter = java.proxy('com.example.Greeter', {
    greet = function(self, name) return 'java:' .. name end,
    add = function(self, a, b) return a * b end,
    fail = function(self) error('proxied failure') end,
})

assert(greeter:greet('lua') == 'java:lua')
assert(greeter:add(3, 4) == 12)
```

接口既可以用类名字符串指定，也可以用从 Kotlin 压入的类用户数据指定。允许传入多个接口；后端表/函数必须是最后一个参数。传入非接口会报告 `bad argument #i to 'java.proxy' (expecting an interface)`。调用代理会运行 Lua 函数；Lua 错误在 Kotlin 中表现为带错误消息的 `LuaException`。

`java.unwrap(proxy)` 返回同一状态中由 `java.proxy` 创建的代理的后端 Lua 表/函数。对非代理对象或来自其他状态的代理使用它会引发 Lua 错误。

## `java` 库

`java` 全局表在创建 `LuaState` 时总会安装（即使 `openLibraries = false`）。它提供以下辅助函数：

| 函数 | 用途 |
| --- | --- |
| `java.import(name)` | 按二进制名导入类并返回类用户数据。未知类会引发错误。 |
| `java.new(class, ...)` | 通过重载解析调用构造器。第一个参数必须是类或对象用户数据。 |
| `java.method(objOrClass, name[, signature])` | 返回命名方法的绑定闭包（可选 JNI 风格签名）。第一个参数无效时会引发错误。 |
| `java.luaify(value)` | 使用完整转换转换一个值（基本类型保持不变；Java 集合/数组可能变成 Lua 表）。 |
| `java.unwrap(proxy)` | 返回同一状态中 `java.proxy` 代理的后端 Lua 值。 |
| `java.proxy([interfaces...], backing)` | 用 Lua 表/函数创建实现这些接口的 Java 代理。 |
| `java.array(class, n[, n2, ...])` | 创建 Java 数组（一维或多维）。`class` 必须是类/对象用户数据，而不是类名字符串。 |
| `java.caught()` / `java.catched()` | 返回传递给 Lua 的最近一个 Java `Throwable`（例如受保护调用捕获 Java 异常之后）。 |
| `java.detach(thread)` | 关闭并分离被宿主接管的 Lua 子线程（高级）；拒绝主状态。 |
| `java.loadlib(class, method)` | 将静态 `int method(Lua)` 函数加载为 Lua 可调用对象（高级加载器机制）。 |

示例：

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

当 Lua 受保护调用捕获 Java 异常时，`java.caught()` 暴露底层 throwable。在 Kotlin 中，同样的失败表现为 `LuaException`，cause 为原始异常。在成功的顶层受保护调用后，过期的 throwable 会被清除（`raw.getJavaError() == null`）。

## 反射与 R8

互操作只使用 `java.lang.reflect`；不需要 `kotlin-reflect`。由于 Lua 脚本在运行时按名称查找应用类和成员，请在应用中为暴露给脚本的类添加 keep 规则：

```proguard
-keep class com.example.mygame.** { *; }
```

库自带 consumer 规则，保留其自身的 JNI 入口点（`JuaAPI`、`Lua55Natives`、`LuaHook`、`LuaDebugInfo`）；参见[模块与 Android 集成](modules-and-android.md#r8-与-proguard)。

## 线程

代理分发和用户数据成员调用在调用线程上执行，并使用该状态的 Lua 栈。不要在未加外部同步的情况下从多个线程并发调用同一个 `LuaState` 或其代理。
