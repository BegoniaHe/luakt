package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.LuaException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class InteropTarget {
    @JvmField
    var explicit: Int = 5

    var name: String = "kotlin"
    var count: Int = 0
    val readonly: Int get() = 7
    val failing: Int get() = error("getter failed")

    private var mixedValue: String = ""

    @Suppress("FunctionOnlyReturningConstant")
    fun overwritten(): String = "method"

    fun setMixed(value: Int) {
        mixedValue = "int:$value"
    }

    fun setMixed(value: String) {
        mixedValue = "string:$value"
    }

    fun getMixed(): String = mixedValue

    fun sum(vararg values: Int): Int = values.sum()

    fun labels(prefix: String, vararg values: String): String = "$prefix:" + values.joinToString(",")

    fun join(vararg values: Any?): String = values.joinToString("-")

    fun sumInts(values: IntArray): Int = values.sum()

    fun sumDoubles(values: DoubleArray): Double = values.sum()

    fun joinStrings(values: Array<String>): String = values.joinToString("+")

    fun makeInts(): IntArray = intArrayOf(3, 4, 5)

    fun pick(value: Int): String = "int:$value"

    fun pick(value: Long): String = "long:$value"

    fun pick(value: Double): String = "double:$value"

    fun pick(value: String): String = "string:$value"

    fun pick(value: Boolean): String = "boolean:$value"

    fun pick(value: Any?): String = "object:$value"
}

class VarargCtor(vararg val items: String) {
    fun joined(): String = items.joinToString("+")
}

class StrictCtor(val value: Int)

interface ScriptGreeter {
    fun greet(name: String): String
    fun add(a: Int, b: Int): Int
    fun fail(): String
    fun missing(): String
}

fun interface UnaryOp {
    fun apply(value: Int): Int
}

class LuaInteropTest {
    @Test
    fun varargsMethodsAndConstructors() = LuaState.create().use { lua ->
        val target = InteropTarget()
        lua["target"] = target
        assertEquals(6, lua.evalAs<Int>("return target:sum(1, 2, 3)"))
        assertEquals(0, lua.evalAs<Int>("return target:sum()"))
        assertEquals("p:a,b", lua.evalAs<String>("return target:labels('p', 'a', 'b')"))
        assertEquals("p:", lua.evalAs<String>("return target:labels('p')"))
        assertEquals("1-x-true", lua.evalAs<String>("return target:join(1, 'x', true)"))

        lua["VarargCtor"] = VarargCtor::class.java
        assertEquals("a+b", lua.evalAs<String>("return VarargCtor('a', 'b'):joined()"))
        assertEquals("", lua.evalAs<String>("return VarargCtor():joined()"))
    }

    @Test
    fun overloadResolutionPrefersExactMatch() = LuaState.create().use { lua ->
        val target = InteropTarget()
        lua["target"] = target
        assertEquals("int:3", lua.evalAs<String>("return target:pick(3)"))
        assertEquals("long:9007199254740993", lua.evalAs<String>("return target:pick(9007199254740993)"))
        assertEquals("double:1.5", lua.evalAs<String>("return target:pick(1.5)"))
        assertEquals("string:x", lua.evalAs<String>("return target:pick('x')"))
        assertEquals("boolean:true", lua.evalAs<String>("return target:pick(true)"))
        assertEquals("double:1.0", lua.evalAs<String>("return target:pick(1.0)"))
    }

    @Test
    fun primitiveArraysConvertInBothDirections() = LuaState.create().use { lua ->
        val target = InteropTarget()
        lua["target"] = target
        assertEquals(6, lua.evalAs<Int>("return target:sumInts({1, 2, 3})"))
        assertEquals(12, lua.evalAs<Int>("return target:sumInts(target:makeInts())"))
        assertEquals(3.5, lua.evalAs<Double>("return target:sumDoubles({1, 2.5})")!!, 0.0)
        assertEquals("a+b", lua.evalAs<String>("return target:joinStrings({'a', 'b'})"))

        assertEquals(
            33,
            lua.evalAs<Int>(
                "local arr = target:makeInts(); return #arr + arr[1] * 10",
            ),
        )

        assertArrayEquals(
            intArrayOf(1, 2, 3),
            lua.eval("return {1, 2, 3}").getAs<IntArray>(),
        )
        lua["arr"] = intArrayOf(4, 5)
        assertEquals(5, lua.evalAs<Int>("return arr[2]"))
    }

    @Test
    fun moduleLoaderSupportsRequire() = LuaState.create().use { lua ->
        val modules = mapOf("answer" to "return { value = 42 }".toByteArray())
        lua.setModuleLoader { name -> modules[name] }
        assertEquals(42, lua.evalAs<Int>("local m = require('answer'); return m.value"))
        assertEquals(42, lua.require("answer")["value"].getAs<Int>())

        val searchers = lua.evalAs<Int>("return #package.searchers")!!
        lua.openLibrary("package")
        assertEquals(searchers, lua.evalAs<Int>("return #package.searchers"))

        val error = assertThrows(LuaException::class.java) {
            lua.require("missing")
        }
        assertTrue(error.message!!.contains("missing"))
    }

    @Test
    fun kotlinPropertiesExposeBeanAccessors() = LuaState.create().use { lua ->
        val target = InteropTarget()
        lua["target"] = target
        assertEquals("kotlin", lua.evalAs<String>("return target.name"))
        lua.run("target.name = 'lua'")
        assertEquals("lua", target.name)
        assertEquals(0, lua.evalAs<Int>("return target.count"))
        lua.run("target.count = 9")
        assertEquals(9, target.count)
        assertEquals(7, lua.evalAs<Int>("return target.readonly"))
        assertEquals(5, lua.evalAs<Int>("return target.explicit"))
        assertEquals("method", lua.evalAs<String>("return target:overwritten()"))

        lua.run("target.mixed = 12")
        assertEquals("int:12", lua.evalAs<String>("return target.mixed"))
        lua.run("target.mixed = 'twelve'")
        assertEquals("string:twelve", lua.evalAs<String>("return target.mixed"))

        val error = assertThrows(LuaException::class.java) {
            lua.eval("return target.failing")
        }
        assertTrue(error.message!!.contains("getter failed"))
    }

    @Test
    fun luaTableProxyDispatchesMethodsAndHandlesObjectDefaults() {
        val lua = LuaState.create()
        lua.run(
            """
            function makeProxy()
                return {
                    greet = function(self, name) return 'hello ' .. name end,
                    add = function(self, a, b) return a + b end,
                    fail = function(self) error('proxy failure') end,
                }
            end
            """,
        )
        val proxy = lua.eval("return makeProxy()").toProxy<ScriptGreeter>()
        assertEquals("hello lua", proxy.greet("lua"))
        assertEquals(7, proxy.add(3, 4))
        assertTrue(proxy.toString().startsWith("LuaProxy"))
        assertEquals(proxy.hashCode(), proxy.hashCode())
        assertTrue(proxy.equals(proxy))
        assertFalse(proxy.equals("other"))

        val failure = assertThrows(LuaException::class.java) { proxy.fail() }
        assertTrue(failure.message!!.contains("proxy failure"))

        val missing = assertThrows(LuaException::class.java) { proxy.missing() }
        assertTrue(missing.message!!.contains("method not implemented"))

        lua.close()
        val closed = assertThrows(LuaException::class.java) { proxy.greet("x") }
        assertTrue(closed.message!!.contains("lua state closed"))
    }

    @Test
    fun functionProxyAndJavaProxyBridge() = LuaState.create().use { lua ->
        val op = lua.eval("return function(_, value) return value * 2 end").toProxy<UnaryOp>()
        assertEquals(10, op.apply(5))

        lua.run(
            """
            function makeScriptGreeter()
                return java.proxy('io.github.begoniahe.luakt.api.ScriptGreeter', {
                    greet = function(self, name) return 'java:' .. name end,
                    add = function(self, a, b) return a * b end,
                    fail = function(self) error('proxied failure') end,
                })
            end
            """,
        )
        val greeter = lua.eval("return makeScriptGreeter()").getAs<ScriptGreeter>()
        assertNotNull(greeter)
        assertEquals("java:lua", greeter!!.greet("lua"))
        assertEquals(12, greeter.add(3, 4))
        val error = assertThrows(LuaException::class.java) { greeter.fail() }
        assertTrue(error.message!!.contains("proxied failure"))

        assertEquals(
            "unwrapped:ok",
            lua.evalAs<String>(
                """
                local tbl = { greet = function(self, name) return 'unwrapped:' .. name end }
                local p = java.proxy('io.github.begoniahe.luakt.api.ScriptGreeter', tbl)
                return java.unwrap(p).greet(tbl, 'ok')
                """,
            ),
        )

        LuaState.create().use { other ->
            other["proxy"] = greeter
            val crossState = assertThrows(LuaException::class.java) {
                other.eval("return java.unwrap(proxy)")
            }
            assertTrue(crossState.message!!.contains("different states"))
        }

        val unwrapError = assertThrows(LuaException::class.java) {
            lua.eval("return java.unwrap({})")
        }
        assertTrue(unwrapError.message!!.contains("unwrap"))
    }

    @Test
    fun javaLibraryHelpersAndStaticAccess() = LuaState.create().use { lua ->
        lua["Integer"] = Integer::class.java
        lua["StringBuilder"] = StringBuilder::class.java
        assertEquals(Int.MAX_VALUE, lua.evalAs<Int>("return Integer.MAX_VALUE"))
        assertEquals(42, lua.evalAs<Int>("return Integer:parseInt('42')"))
        assertEquals(
            "java.lang.Integer",
            lua.eval("return java.import('java.lang.Integer')").toJavaObject().let { (it as Class<*>).name },
        )
        assertEquals(
            7,
            lua.evalAs<Int>("local c = java.import('java.lang.Integer'); return c:parseInt('7')"),
        )
        assertEquals(
            "ok",
            lua.evalAs<String>(
                "local sb = java.new(StringBuilder, 'ok'); return java.luaify(sb):toString()",
            ),
        )
        assertEquals(42, lua.evalAs<Int>("return java.luaify(42)"))
        assertEquals("str", lua.evalAs<String>("return java.luaify('str')"))

        val importError = assertThrows(LuaException::class.java) {
            lua.eval("return java.import('com.example.DoesNotExist')")
        }
        assertTrue(importError.message!!.contains("DoesNotExist"))

        lua["target"] = InteropTarget()
        lua.run(
            """
            function catchFailing()
                local ok = pcall(function() return target.failing end)
                return ok, java.caught()
            end
            """,
        )
        val results = lua.evalAll("return catchFailing()")
        assertEquals(2, results.size)
        assertFalse(results[0].getAs<Boolean>()!!)
        val thrown = results[1].toJavaObject()
        assertTrue(thrown is Throwable)
        assertTrue((thrown as Throwable).message!!.contains("getter failed"))
    }

    @Test
    fun javaHelperArgumentErrors() = LuaState.create().use { lua ->
        lua["Integer"] = Integer::class.java

        fun expectError(script: String, expected: String) {
            val error = assertThrows(LuaException::class.java) { lua.eval(script) }
            assertTrue("expected '$expected' in ${error.message}", error.message!!.contains(expected))
        }

        expectError("return java.method({}, 'x')", "java.method")
        expectError("return java.new({})", "java.new")
        expectError("return java.array({}, 1)", "java.array")
        expectError("return java.array(Integer)", "java.array")
        expectError("return java.proxy('java.lang.String', {})", "expecting an interface")
    }

    @Test
    fun constructorAndMethodMismatchErrors() = LuaState.create().use { lua ->
        val target = InteropTarget()
        lua["target"] = target
        lua["VarargCtor"] = VarargCtor::class.java
        lua["StrictCtor"] = StrictCtor::class.java

        val noMethod = assertThrows(LuaException::class.java) {
            lua.eval("return target:sumInts('not an array')")
        }
        assertTrue(noMethod.message!!.contains("no matching method found"))

        val noCtor = assertThrows(LuaException::class.java) {
            lua.eval("return StrictCtor('string')")
        }
        assertTrue(noCtor.message!!.contains("no matching constructor found"))

        assertEquals("object:null", lua.evalAs<String>("return target:pick(nil)"))
        assertEquals("null-a", lua.evalAs<String>("return target:join(nil, 'a')"))
    }

    @Test
    fun javaArrayElementsAndBounds() = LuaState.create().use { lua ->
        val strings = arrayOf("a", "b")
        lua.withStack { L ->
            L.pushJavaArray(strings)
            L.setGlobal("strings")
        }
        assertEquals("b", lua.evalAs<String>("return strings[2]"))
        lua.run("strings[1] = 'z'")
        assertEquals("z", strings[0])

        val readError = assertThrows(LuaException::class.java) {
            lua.eval("return strings[3]")
        }
        assertTrue(
            "unexpected message: ${readError.message}",
            readError.message!!.contains("ArrayIndexOutOfBoundsException"),
        )
        assertTrue(readError.cause is ArrayIndexOutOfBoundsException)

        val writeError = assertThrows(LuaException::class.java) {
            lua.run("strings[0] = 'x'")
        }
        assertTrue(
            "unexpected message: ${writeError.message}",
            writeError.message!!.contains("ArrayIndexOutOfBoundsException"),
        )
        assertTrue(writeError.cause is ArrayIndexOutOfBoundsException)
        assertEquals("z", strings[0])
    }
}
