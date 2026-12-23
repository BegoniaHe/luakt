package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.Lua
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class LuaConversionTest {
    @Test
    fun primitiveAndNullValuesRoundTrip() = LuaState.create().use { lua ->
        lua["nothing"] = null
        assertTrue(lua["nothing"].isNil)
        assertNull(lua["nothing"].toJavaObject())

        lua["yes"] = true
        lua["no"] = false
        assertEquals(true, lua["yes"].getAs<Boolean>())
        assertEquals(false, lua["no"].getAs<Boolean>())
        assertNull(lua["yes"].getAs<Int>())

        lua["answer"] = 42
        lua["big"] = 9007199254740993L
        lua["fraction"] = 1.5
        lua["single"] = 2.5f
        lua["letter"] = 'A'

        assertEquals(42, lua["answer"].getAs<Int>())
        assertEquals(42L, lua["answer"].getAs<Long>())
        assertEquals(42.0, lua["answer"].getAs<Double>()!!, 0.0)
        assertEquals(9007199254740993L, lua["big"].getAs<Long>())
        assertEquals(1.5, lua["fraction"].getAs<Double>()!!, 0.0)
        assertEquals(2.5, lua["single"].getAs<Double>()!!, 0.0)
        assertEquals(65, lua.evalAs<Int>("return letter"))

        assertEquals("integer", lua.evalAs<String>("return math.type(answer)"))
        assertEquals("float", lua.evalAs<String>("return math.type(fraction)"))
        assertEquals(true, lua.evalAs<Boolean>("return answer == 42"))
        assertEquals(true, lua.evalAs<Boolean>("return big == 9007199254740993"))
    }

    @Test
    fun stringsAndRawBuffersPreserveBytes() = LuaState.create().use { lua ->
        lua["greeting"] = "héllo"
        assertEquals("héllo", lua.evalAs<String>("return greeting"))
        assertEquals("héllo", lua["greeting"].asString())
        assertEquals("héllo", lua["greeting"].getString())

        val bytes = byteArrayOf(65, 0, 66, -1)
        val buffer = ByteBuffer.allocateDirect(bytes.size)
        buffer.put(bytes)
        buffer.flip()
        lua["bin"] = buffer

        assertEquals(4, lua.evalAs<Int>("return #bin"))
        assertEquals(65, lua.evalAs<Int>("return string.byte(bin, 1)"))
        assertEquals(0, lua.evalAs<Int>("return string.byte(bin, 2)"))
        assertEquals(255, lua.evalAs<Int>("return string.byte(bin, 4)"))

        val returned = lua.eval("return string.char(65, 0, 66)").raw.toBuffer()
        val copy = ByteArray(returned.remaining())
        returned.duplicate().get(copy)
        assertArrayEquals(byteArrayOf(65, 0, 66), copy)
    }

    @Test
    fun mapsCollectionsAndArraysBecomeTables() = LuaState.create().use { lua ->
        lua["config"] = mapOf(
            "name" to "luakt",
            "values" to listOf(10, 20, 30),
            "nested" to mapOf("ok" to true),
            2 to "two",
        )
        assertEquals("luakt", lua.evalAs<String>("return config.name"))
        assertEquals(3, lua.evalAs<Int>("return #config.values"))
        assertEquals(20, lua.evalAs<Int>("return config.values[2]"))
        assertEquals(true, lua.evalAs<Boolean>("return config.nested.ok"))
        assertEquals("two", lua.evalAs<String>("return config[2]"))

        lua["numbers"] = intArrayOf(1, 2, 3)
        lua["words"] = arrayOf("a", "b")
        lua["empty"] = emptyList<Int>()
        lua["tags"] = setOf("x", "y")

        assertEquals(3, lua.evalAs<Int>("return #numbers"))
        assertEquals(3, lua.evalAs<Int>("return numbers[3]"))
        assertEquals("b", lua.evalAs<String>("return words[2]"))
        assertEquals(0, lua.evalAs<Int>("return #empty"))
        assertEquals(2, lua.evalAs<Int>("return #tags"))

        val table = lua.tableOf("a" to 1, "nested" to lua.tableOf("b" to 2))
        lua["table"] = table
        assertEquals(1, lua.evalAs<Int>("return table.a"))
        assertEquals(2, lua.evalAs<Int>("return table.nested.b"))
    }

    @Test
    fun luaValuesConvertToTypedKotlinValues() = LuaState.create().use { lua ->
        assertEquals(42, lua.eval("return 42").getAs<Int>())
        assertEquals(42L, lua.eval("return 42").getAs<Long>())
        assertEquals(42.0, lua.eval("return 42").getAs<Double>()!!, 0.0)
        assertEquals(3.5, lua.eval("return 3.5").getAs<Double>()!!, 0.0)
        assertEquals("text", lua.eval("return 'text'").getAs<String>())
        assertEquals(true, lua.eval("return true").getAs<Boolean>())

        assertEquals(42, lua.eval("return 42").getInt())
        assertEquals(42L, lua.eval("return 42").getLong())
        assertEquals(42.0, lua.eval("return 42").getDouble()!!, 0.0)
        assertEquals("text", lua.eval("return 'text'").getString())
        assertEquals(true, lua.eval("return true").getBoolean())
        assertNull(lua.eval("return 1").getBoolean())
        assertNull(lua.eval("return 'text'").getInt())
        assertNull(lua.eval("return nil").getInt())
        assertNull(lua.eval("return nil").getString())
        assertNull(lua.eval("return true").getString())

        assertNull(lua.eval("return 'text'").getAs<Int>())
        assertNull(lua.eval("return 3").getAs<String>())
        assertNull(lua.eval("return {}").getAs<Int>())
        assertNull(lua.eval("return nil").getAs<String>())

        assertArrayEquals(
            intArrayOf(1, 2, 3),
            lua.eval("return {1, 2, 3}").getAs<IntArray>(),
        )
        assertEquals(
            listOf(1.0, 2.0, "three"),
            lua.eval("return {1, 2, 'three'}").getAs<List<*>>(),
        )
        val map = lua.eval("return { a = 1, b = 'two' }").getAs<Map<*, *>>()!!
        assertEquals(2, map.size)
        assertEquals(1.0, map["a"])
        assertEquals("two", map["b"])
    }

    @Test
    fun luaTypesAndTruthiness() = LuaState.create().use { lua ->
        val cases = mapOf(
            "return nil" to Lua.LuaType.NIL,
            "return true" to Lua.LuaType.BOOLEAN,
            "return 1" to Lua.LuaType.NUMBER,
            "return 'x'" to Lua.LuaType.STRING,
            "return {}" to Lua.LuaType.TABLE,
            "return function() end" to Lua.LuaType.FUNCTION,
            "return coroutine.create(function() end)" to Lua.LuaType.THREAD,
        )
        for ((script, expected) in cases) {
            val value = lua.eval(script)
            assertEquals(script, expected, value.type)
        }

        val builtin = lua.eval("return print")
        assertEquals(Lua.LuaType.FUNCTION, builtin.type)
        assertTrue(builtin.isFunction)
        assertFalse(builtin.isTable)

        val integer = lua.eval("return 1")
        val float = lua.eval("return 1.0")
        val string = lua.eval("return '1.0'")
        assertTrue(integer.isInteger)
        assertFalse(float.isInteger)
        assertFalse(string.isInteger)
        assertTrue(integer.isNumber)
        assertTrue(float.isNumber)
        assertFalse(string.isNumber)
        assertTrue(string.isString)
        assertFalse(integer.isString)
        assertTrue(lua.eval("return {}").isTable)
        assertFalse(lua.eval("return {}").isUserdata)

        assertFalse(lua.eval("return nil").isTruthy)
        assertFalse(lua.eval("return false").isTruthy)
        assertTrue(lua.eval("return 0").isTruthy)
        assertTrue(lua.eval("return ''").isTruthy)
        assertTrue(lua.eval("return {}").isTruthy)
    }

    @Test
    fun tableValuesSupportStructuredAccess() = LuaState.create().use { lua ->
        val table = lua.newTable()
        table["name"] = "luakt"
        table[1] = "first"
        table["nested"] = mapOf("k" to "v")

        assertEquals("luakt", table["name"].getAs<String>())
        assertEquals("first", table[1].getAs<String>())
        assertEquals("v", table["nested"]["k"].getAs<String>())
        assertTrue(table.contains("name"))
        assertFalse(table.contains("missing"))
        assertEquals(3, table.size())

        val keys = table.keys().mapNotNull { it.getAs<String>() }.toSet()
        assertTrue(keys.contains("name"))
        assertTrue(keys.contains("nested"))

        val entries = table.entries().associate { it.first.getAs<String>() to it.second }
        assertEquals("luakt", entries["name"]!!.getAs<String>())

        table.rawSet("raw", 7)
        assertEquals(7, table.rawGet("raw").getAs<Int>())
        table.rawSet("raw", null)
        assertTrue(table.rawGet("raw").isNil)
        assertFalse(table.contains("raw"))

        val key = lua.eval("return 'name'")
        table[key] = "updated"
        assertEquals("updated", table[key].getAs<String>())
        assertEquals("updated", table.rawGet("name").getAs<String>())
    }

    @Test
    fun metatablesAndLengthSemantics() = LuaState.create().use { lua ->
        val metatable = lua.tableOf(
            "__index" to mapOf("answer" to 42),
            "__len" to lua.function { _ -> 7 },
        )
        val value = lua.newTable()
        assertNull(value.getMetatable())
        value.setMetatable(metatable)

        val stored = value.getMetatable()
        assertTrue(stored != null && stored.contains("__len"))
        assertEquals(42, value["answer"].getAs<Int>())
        assertEquals(7L, value.luaLength())
        assertEquals(0, value.length)

        value.setMetatable(null)
        assertNull(value.getMetatable())
        assertTrue(value["answer"].isNil)
    }

    @Test
    fun defaultObjectConversionMatchesValueKinds() = LuaState.create().use { lua ->
        assertEquals("text", lua.eval("return 'text'").toJavaObject())
        assertEquals(true, lua.eval("return true").toJavaObject())
        assertEquals(1.5, lua.eval("return 1.5").toJavaObject())
        assertNull(lua.eval("return nil").toJavaObject())

        val table = lua.eval("return { a = 'x' }").toJavaObject() as Map<*, *>
        assertEquals("x", table["a"])

        val target = Greeter("Hi")
        lua["target"] = target
        assertTrue(lua.eval("return target").toJavaObject() === target)
    }

    @Test
    fun genericTypedConversionsPreserveElementTypes() = LuaState.create().use { lua ->
        val ints = lua.eval("return {1, 2, 3}").getAs<List<Int>>()!!
        assertEquals(listOf(1, 2, 3), ints)
        assertEquals(1, ints[0])

        val map = lua.eval("return { a = 1, b = 2 }").getAs<Map<String, Int>>()!!
        assertEquals(mapOf("a" to 1, "b" to 2), map)

        val nested = lua.eval("return {{'a'}, {'b'}}").getAs<List<List<String>>>()!!
        assertEquals(listOf(listOf("a"), listOf("b")), nested)

        val tags = lua.eval("return {1, 2, 2}").getAs<Set<Int>>()!!
        assertEquals(setOf(1, 2), tags)

        assertEquals(
            listOf(1.0, 2.0),
            lua.eval("return {1, 2}").getAs<List<*>>(),
        )
    }

    @Test
    fun valuesComparisonAndSpecialTypes() = LuaState.create().use { lua ->
        val table = lua.eval("return { a = 1, b = 2 }")
        assertEquals(setOf("a", "b"), table.keys().mapNotNull { it.getString() }.toSet())
        assertEquals(listOf(1, 2), table.values().mapNotNull { it.getAs<Int>() }.sorted())
        assertEquals(2, table.size())

        val aliases = lua.evalAll("local t = {}; return t, t")
        assertTrue(aliases[0].rawEquals(aliases[1]))
        assertTrue(aliases[0].luaEquals(aliases[1]))
        assertFalse(table.luaEquals(aliases[0]))
        assertTrue(lua.eval("return 1").rawEquals(lua.eval("return 1.0")))
        assertTrue(lua.eval("return 'x'").luaEquals(lua.eval("return 'x'")))

        val thread = lua.eval("return coroutine.create(function() end)")
        assertTrue(thread.isThread)
        assertFalse(thread.isLightUserdata)

        val light = lua.withStack { raw ->
            raw.getLuaNatives().lua_pushlightuserdata(raw.getPointer(), 0x1234L)
            wrap(raw.get())
        }
        assertTrue(light.isLightUserdata)
        assertFalse(light.isThread)
    }
}
