package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.LuaException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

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

interface Adder {
    fun add(a: Int, b: Int): Int
}

class LuaStateTest {
    @Test
    fun luaVersion() = LuaState.create().use { lua ->
        assertEquals("Lua 5.5", lua.evalAs<String>("return _VERSION"))
        assertEquals(3, lua.evalAs<Int>("return 1 + 2"))
    }

    @Test
    fun globalsAndTables() = LuaState.create().use { lua ->
        lua["answer"] = 42
        assertEquals(42, lua.getAs<Int>("answer"))

        lua["config"] = mapOf(
            "name" to "luakt",
            "values" to listOf(1, 2, 3),
            "nested" to mapOf("ok" to true),
        )
        lua.run(
            """
            function readConfig()
                return config.name, #config.values, config.values[2], config.nested.ok
            end
            """,
        )
        val results = lua.evalAll("return readConfig()")
        assertEquals(4, results.size)
        assertEquals("luakt", results[0].getAs<String>())
        assertEquals(3, results[1].getAs<Int>())
        assertEquals(2, results[2].getAs<Int>())
        assertEquals(true, results[3].getAs<Boolean>())

        val config = lua["config"]
        assertEquals("luakt", config["name"].getAs<String>())
        assertEquals(3, config["values"].length)
        config["extra"] = mapOf("k" to "v")
        assertEquals("v", lua.evalAs<String>("return config.extra.k"))
        config[5] = "five"
        assertEquals("five", config[5].getAs<String>())
        assertNull(config["missing"].getAs<String>())
        assertTrue(config["missing"].isNil)
    }

    @Test
    fun kotlinFunctionsFromLua() = LuaState.create().use { lua ->
        lua["add"] = { args -> args[0].getAs<Int>()!! + args[1].getAs<Int>()!! }
        assertEquals(42, lua.evalAs<Int>("return add(2, 40)"))
        assertEquals(5, lua.evalAs<Int>("return add(10 + 1, -6)"))

        lua["pair"] = { _ -> luaReturn("x", "y") }
        assertEquals("xy", lua.evalAs<String>("local a, b = pair(); return a .. b"))
        val pair = lua["pair"]
        assertEquals("x", pair().getAs<String>())
        assertEquals(listOf("x", "y"), pair.callAll().map { it.getAs<String>() })

        lua["noop"] = { _ -> Unit }
        assertEquals(0, lua.evalAs<Int>("return select('#', noop())"))

        lua["nested"] = mapOf(
            "double" to lua.function { args -> args[0].getAs<Int>()!! * 2 },
        )
        assertEquals(8, lua.evalAs<Int>("return nested.double(4)"))
    }

    @Test
    fun luaFunctionsFromKotlin() = LuaState.create().use { lua ->
        lua.run("function sum(a, b, c) return a + b + c, c end")
        val sum = lua["sum"]
        assertEquals(6, sum(1, 2, 3).getAs<Int>())
        val all = sum.callAll(1, 2, 3)
        assertEquals(listOf(6, 3), all.map { it.getAs<Int>() })

        assertEquals(42, lua.evalAs<Int>("return (function() return 42 end)()"))
    }

    @Test
    fun automaticJavaObjectBinding() = LuaState.create().use { lua ->
        val greeter = Greeter("Hello")
        lua["greeter"] = greeter
        assertEquals("Hello, Lua!", lua.evalAs<String>("return greeter:greet('Lua')"))
        assertEquals(15, lua.evalAs<Int>("return greeter:add(7, 8)"))
        lua.run("greeter.count = 9")
        assertEquals(9, greeter.count)
        assertEquals(9, lua.evalAs<Int>("return greeter.count"))

        lua["Greeter"] = Greeter::class.java
        assertEquals(
            "Hi, Kotlin!",
            lua.evalAs<String>("local g = Greeter('Hi'); return g:greet('Kotlin')"),
        )
        assertEquals(14, lua.evalAs<Int>("return Greeter:twice(7)"))
    }

    @Test
    fun luaTableAsKotlinProxy() = LuaState.create().use { lua ->
        lua.run(
            """
            calc = {
                add = function(self, a, b) return a + b end
            }
            """,
        )
        val adder = lua["calc"].toProxy<Adder>()
        assertEquals(30, adder.add(10, 20))
    }

    @Test
    fun luaErrorsBecomeExceptions() = LuaState.create().use { lua ->
        val error = assertThrows(LuaException::class.java) {
            lua.run("error('boom')")
        }
        assertTrue(error.message!!.contains("boom"))
    }

    @Test
    fun requireAndImportClass() = LuaState.create().use { lua ->
        val clazz = lua.importClass("java.lang.StringBuilder")
        assertNotNull(clazz)
        lua["SB"] = clazz
        assertEquals("hi!", lua.evalAs<String>("local sb = SB('hi'); sb:append('!'); return sb:toString()"))
        assertEquals(
            "hi!",
            lua.evalAs<String>(
                "local sb = java.import('java.lang.StringBuilder')('hi'); sb:append('!'); return sb:toString()",
            ),
        )
        assertFalse(lua.eval("return 1").isNil)
    }
}
