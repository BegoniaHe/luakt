package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.Lua55Consts
import io.github.begoniahe.luakt.LuaException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AcceptanceConfig(val name: String) {
    @JvmField
    var retries: Int = 0

    fun describe(suffix: String): String = "$name:$suffix"
}

interface AcceptanceClock {
    fun now(): Int
    fun label(tag: String): String
}

fun interface AcceptanceFormatter {
    fun format(value: Int): String
}

class AcceptanceScripted {
    private val events = mutableListOf<String>()

    fun record(event: String): String {
        events += event
        return event
    }

    fun history(): List<String> = events
}

/**
 * End-to-end acceptance scenarios for the public API baseline.
 *
 * Unlike the focused regression suites, these tests exercise the documented
 * user workflows as a whole. See `docs/acceptance.md` for the criteria mapping.
 */
class LuaAcceptanceTest {
    @Test
    fun lua551RuntimeAndStandardLibraries() = LuaState.create().use { lua ->
        assertEquals("Lua 5.5.1", Lua55Consts.LUA_RELEASE)
        assertEquals("Lua 5.5", lua.evalAs<String>("return _VERSION"))
        for (lib in listOf("string", "table", "math", "utf8", "os", "io", "coroutine", "debug", "package")) {
            assertEquals("library $lib", "table", lua.evalAs<String>("return type($lib)"))
        }
        assertEquals(true, lua.evalAs<Boolean>("local x <const> = 1; return x == 1 and math.maxinteger > 0"))
    }

    @Test
    fun kotlinLuaDataAndFunctionRoundTrip() = LuaState.create().use { lua ->
        lua["cfg"] = AcceptanceConfig("luakt").also { it.retries = 3 }
        lua["settings"] = mapOf(
            "mode" to "acceptance",
            "limits" to listOf(1, 2, 3),
            "nested" to mapOf("enabled" to true),
        )
        lua.bind("join") { args -> args.joinToString("|") { it.getAs<String>() ?: it.toString() } }
        lua["split"] = lua.function { args ->
            val parts = args[0].getAs<String>()!!.split("|")
            luaReturn(parts, parts.size)
        }

        assertEquals("luakt:ok", lua.evalAs<String>("return cfg:describe('ok')"))
        lua.run("cfg.retries = cfg.retries + 1")
        assertEquals(4, lua.evalAs<Int>("return cfg.retries"))
        assertEquals(3, lua.evalAs<Int>("return #settings.limits"))
        assertEquals(true, lua.evalAs<Boolean>("return settings.nested.enabled"))
        assertEquals("a|b", lua.evalAs<String>("return join('a', 'b')"))

        val table = lua.eval("return { answer = 42, labels = { 'x', 'y' } }")
        assertEquals(42, table["answer"].getAs<Int>())
        assertEquals("y", table["labels"][2].getAs<String>())
        assertEquals(2, table.size())

        val result = lua.evalAll("local parts, n = split('p|q|r'); return parts[2], n")
        assertEquals(listOf("q", 3), result.map { it.getAs<String>() ?: it.getAs<Int>() })
    }

    @Test
    fun javaAndKotlinInteropScenario() = LuaState.create().use { lua ->
        val scripted = AcceptanceScripted()
        lua["scripted"] = scripted
        lua["Config"] = AcceptanceConfig::class.java
        lua["Integer"] = Integer::class.java
        lua.run(
            """
            function runScenario()
                local cfg = Config('interop')
                cfg.retries = 2
                local sb = java.import('java.lang.StringBuilder')('v')
                sb:append('='):append(Integer:parseInt('7'))
                scripted:record(cfg:describe('done'))
                scripted:record(sb:toString())
                local arr = java.array(java.import('java.lang.String'), 2)
                arr[1] = 'a'
                arr[2] = 'b'
                scripted:record(arr[1] .. arr[2])
                local clock = java.proxy('io.github.begoniahe.luakt.api.AcceptanceClock', {
                    now = function(self) return 7 end,
                    label = function(self, tag) return 'tag:' .. tag end,
                })
                scripted:record(clock:label('accepted'))
                scripted:record(tostring(clock:now()))
                return cfg:describe('result'), sb:toString()
            end

            function useFormatter(fmt, n)
                return fmt:format(n)
            end
            """,
        )

        val results = lua.evalAll("return runScenario()")
        assertEquals(listOf("interop:result", "v=7"), results.map { it.getAs<String>() })
        assertEquals(listOf("interop:done", "v=7", "ab", "tag:accepted", "7"), scripted.history())

        val formatter = lua.eval("return function(self, value) return '<' .. value .. '>' end")
            .toProxy<AcceptanceFormatter>()
        assertEquals("<9>", formatter.format(9))
        lua["fmt"] = formatter
        assertEquals("<5>", lua.evalAs<String>("return useFormatter(fmt, 5)"))

        val clock = lua.eval("return { now = function(self) return 11 end, label = function(self, t) return t end }")
            .toProxy<AcceptanceClock>()
        assertEquals(11, clock.now())
        assertEquals("tick", clock.label("tick"))
    }

    @Test
    fun moduleLoadingAndStateIsolation() {
        LuaState.create().use { first ->
            LuaState.create().use { second ->
                first.setModuleLoader { name ->
                    when (name) {
                        "accept.base" -> "local name = ...; return { name = name, value = 10 }".toByteArray()
                        "accept.derived" ->
                            "local base = require('accept.base'); return { name = ..., total = base.value + 5 }"
                                .toByteArray()
                        else -> null
                    }
                }
                second.setModuleLoader { name ->
                    if (name == "accept.base") "return { name = ..., value = 99 }".toByteArray() else null
                }

                val derived = first.require("accept.derived")
                assertEquals("accept.derived", derived["name"].getAs<String>())
                assertEquals(15, derived["total"].getAs<Int>())
                assertEquals(10, first.evalAs<Int>("return require('accept.base').value"))
                assertEquals(99, second.evalAs<Int>("return require('accept.base').value"))

                val missing = assertThrows(LuaException::class.java) { first.require("accept.missing") }
                assertTrue(missing.message!!.contains("no module 'accept.missing'"))
            }
        }
    }

    @Test
    fun coroutineAndLifecycleScenario() = LuaState.create().use { lua ->
        lua["formatter"] = AcceptanceFormatter { value -> "#$value" }
        lua.run(
            """
            function flow()
                local first = formatter:format(coroutine.yield('ready'))
                local second = formatter:format(coroutine.yield(first))
                return second
            end
            """,
        )

        val co = lua.coroutine(lua["flow"])
        val ready = co.resume()
        assertTrue(ready.yielded)
        assertEquals(listOf("ready"), ready.values.map { it.getAs<String>() })
        assertEquals(LuaException.LuaError.YIELD, co.status)

        val next = co.resume(1)
        assertTrue(next.yielded)
        assertEquals(listOf("#1"), next.values.map { it.getAs<String>() })

        val done = co.resume(2)
        assertFalse(done.yielded)
        assertEquals(listOf("#2"), done.values.map { it.getAs<String>() })
        co.close()
        co.close()
        assertThrows(IllegalStateException::class.java) { co.resume() }

        val state = LuaState.create()
        state.close()
        state.close()
    }

    @Test
    fun errorRecoveryKeepsStateUsable() = LuaState.create().use { lua ->
        val top = lua.raw.getTop()

        val runtime = assertThrows(LuaException::class.java) {
            lua.run("local function inner() error('accept failure') end\nlocal function outer() inner() end\nouter()")
        }
        assertEquals(LuaException.LuaError.RUNTIME, runtime.type)
        assertTrue(runtime.message!!.contains("accept failure"))
        assertTrue(runtime.message!!.contains("outer"))
        assertEquals(top, lua.raw.getTop())

        lua["explode"] = { _ -> throw IllegalStateException("kotlin failure") }
        val kotlinError = assertThrows(LuaException::class.java) { lua.eval("return explode()") }
        assertTrue(kotlinError.message!!.contains("kotlin failure"))
        assertTrue(kotlinError.cause is IllegalStateException)
        assertEquals(top, lua.raw.getTop())

        assertEquals(20, lua.evalAs<Int>("local ok = pcall(explode); return ok and 10 or 20"))
        assertNull(lua.raw.getJavaError())
        assertArrayEquals(
            intArrayOf(1, 2),
            lua.eval("return {1, 2}").getAs<IntArray>(),
        )
        assertTrue(lua.eval("return 'alive'").isString)
    }

    @Test
    fun luaErrorsExposeStructuredErrorObject() = LuaState.create().use { lua ->
        val stringError = assertThrows(LuaException::class.java) { lua.run("error('accept error object', 0)") }
        assertEquals(LuaException.LuaError.RUNTIME, stringError.type)
        assertEquals("accept error object", stringError.errorObject?.toJavaObject())
        assertTrue(stringError.message!!.contains("stack traceback"))

        val tableError = assertThrows(LuaException::class.java) {
            lua.run("error({ code = 7 })")
        }
        val fields = tableError.errorObject?.toJavaObject() as Map<*, *>
        assertEquals(7.0, fields["code"])
        assertTrue(tableError.message!!.contains("stack traceback"))

        val numberError = assertThrows(LuaException::class.java) {
            lua.eval("return setmetatable({}, { __add = function() error(42) end }) + 1")
        }
        assertEquals(io.github.begoniahe.luakt.Lua.LuaType.NUMBER, numberError.errorObject?.type())
        assertEquals("42", numberError.errorObject?.toString())

        val direct = assertThrows(LuaException::class.java) { lua.raw.error("direct error") }
        assertEquals(LuaException.LuaError.RUNTIME, direct.type)
        assertEquals("direct error", direct.message)
    }
}
