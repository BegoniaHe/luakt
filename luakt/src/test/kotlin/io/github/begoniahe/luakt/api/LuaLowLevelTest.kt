package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.Lua55Consts
import io.github.begoniahe.luakt.LuaDebugInfo
import io.github.begoniahe.luakt.LuaException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaLowLevelTest {
    @Test
    fun protectedMetamethodErrors() = LuaState.create().use { lua ->
        lua.run(
            """
            local mt = {
                __add = function() error('add failed') end,
                __concat = function() error('concat failed') end,
                __len = function() error('len failed') end,
                __eq = function() error('eq failed') end,
                __lt = function() error('lt failed') end,
                __index = function() error('index failed') end,
                __newindex = function() error('newindex failed') end,
            }
            broken = setmetatable({}, mt)
            broken2 = setmetatable({}, mt)
            """,
        )
        val raw = lua.raw

        fun expect(name: String, remainingOperands: Int, block: () -> Unit) {
            val top = raw.getTop()
            val error = assertThrows(LuaException::class.java, block)
            assertTrue("expected '$name' in ${error.message}", error.message!!.contains(name))
            assertEquals(
                "unexpected stack height after $name error",
                top + remainingOperands,
                raw.getTop(),
            )
            raw.setTop(top)
        }

        expect("add failed", 0) {
            raw.getGlobal("broken")
            raw.push(1)
            raw.arith(Lua55Consts.LUA_OPADD)
        }
        expect("concat failed", 0) {
            raw.getGlobal("broken")
            raw.push("x")
            raw.concat(2)
        }
        expect("len failed", 1) {
            raw.getGlobal("broken")
            raw.length(-1)
        }
        expect("eq failed", 2) {
            raw.getGlobal("broken")
            raw.getGlobal("broken2")
            raw.equal(-2, -1)
        }
        expect("lt failed", 2) {
            raw.getGlobal("broken")
            raw.getGlobal("broken2")
            raw.lessThan(-2, -1)
        }
        expect("index failed", 1) {
            raw.getGlobal("broken")
            raw.getField(-1, "missing")
        }
        expect("newindex failed", 1) {
            raw.getGlobal("broken")
            raw.push("value")
            raw.setField(-2, "missing")
        }
    }

    @Test
    fun loadModesAndDump() = LuaState.create().use { lua ->
        val compiled = lua.compile("return 40 + 2", mode = "t")
        assertEquals(42, compiled().getAs<Int>())

        val modeError = assertThrows(LuaException::class.java) {
            lua.compile("return 1", mode = "b")
        }
        assertEquals(LuaException.LuaError.SYNTAX, modeError.type)

        val stripped = lua.withStack { L ->
            L.load("return 'dumped'", "=dump", "t")
            val withDebug = L.dump(false)
            assertNotNull(withDebug)
            val stripped = L.dump(true)
            assertNotNull(stripped)
            assertTrue(stripped!!.remaining() < withDebug!!.remaining())
            stripped
        }
        lua.withStack { L ->
            L.load(stripped, "=stripped", "b")
            L.pCall(0, 1)
            assertEquals("dumped", L.toString(-1))
        }
    }

    @Test
    fun gcModes() = LuaState.create().use { lua ->
        val raw = lua.raw
        assertTrue(raw.gc(Lua55Consts.LUA_GCCOUNT, 0, 0, 0) >= 0)
        assertTrue(raw.gc(Lua55Consts.LUA_GCISRUNNING, 0, 0, 0) in 0..1)
        assertEquals(-1, raw.gc(99, 0, 0, 0))

        raw.gc(Lua55Consts.LUA_GCSTOP, 0, 0, 0)
        assertEquals(0, raw.gc(Lua55Consts.LUA_GCISRUNNING, 0, 0, 0))
        raw.gc(Lua55Consts.LUA_GCRESTART, 0, 0, 0)
        assertEquals(1, raw.gc(Lua55Consts.LUA_GCISRUNNING, 0, 0, 0))
        raw.gc()
    }

    @Test
    fun userdataAndUserValues() = LuaState.create().use { lua ->
        lua.withStack { L ->
            val address = L.newUserdata(16, 2)
            assertTrue(address != 0L)
            assertTrue(L.isUserdata(-1))

            L.push("one")
            assertTrue(L.setUserValue(-2, 1))
            L.push("two")
            assertTrue(L.setUserValue(-2, 2))
            L.push("ignored")
            assertFalse(L.setUserValue(-2, 3))

            assertEquals(Lua55Consts.LUA_TSTRING, L.getUserValue(-1, 1))
            assertEquals("one", L.toString(-1))
            L.pop(1)
            assertEquals(Lua55Consts.LUA_TSTRING, L.getUserValue(-1, 2))
            assertEquals("two", L.toString(-1))
            L.pop(1)
            assertEquals(Lua55Consts.LUA_TNONE, L.getUserValue(-1, 3))
            assertTrue(L.isNil(-1))
        }
    }

    @Test
    fun coroutineYieldAndResume(): Unit = LuaState.create().use { lua ->
        lua.run(
            """
            function co()
                local x = coroutine.yield(1, 2)
                return x + 10
            end
            function coerror()
                error('inner failure')
            end
            """,
        )
        lua.coroutine(lua["co"]).use { co ->
            assertTrue(co.isYieldable)

            val first = co.resume()
            assertTrue(first.yielded)
            assertEquals(listOf(1, 2), first.values.map { it.getAs<Int>() })

            val second = co.resume(5)
            assertFalse(second.yielded)
            assertEquals(listOf(15), second.values.map { it.getAs<Int>() })
            assertThrows(IllegalStateException::class.java) { co.resume() }
        }

        lua.coroutine(lua["coerror"]).use { co ->
            val error = assertThrows(LuaException::class.java) { co.resume() }
            assertTrue(error.message!!.contains("inner failure"))
            assertThrows(IllegalStateException::class.java) { co.resume() }
        }
    }

    @Test
    fun debugInfoAndLocals() = LuaState.create().use { lua ->
        lua["inspect"] = { _ ->
            val raw = lua.raw
            val top = raw.getTop()
            try {
                val current = raw.getInfo(0, "nSl")
                assertNotNull(current)
                assertEquals("C", current!!.what)

                val caller = raw.getInfo(1, "nSl")
                assertNotNull(caller)
                assertEquals("Lua", caller!!.what)
                assertTrue(caller.currentLine > 0)

                assertEquals("x", raw.getLocal(1, 1))
                val value = raw.toInteger(-1)
                raw.pop(1)

                assertNull(raw.getInfo(2, "Sl"))
                value.toInt()
            } finally {
                raw.setTop(top)
            }
        }
        lua.run("function debugTarget(x) return inspect() end")
        assertEquals(7, lua.evalAs<Int>("return debugTarget(7)"))
    }

    @Test
    fun debugHooks() = LuaState.create().use { lua ->
        val raw = lua.raw
        val events = mutableListOf<LuaDebugInfo>()
        raw.setHook({ info -> events += info }, Lua55Consts.LUA_MASKLINE, 0)
        assertEquals(Lua55Consts.LUA_MASKLINE, raw.getHookMask())

        lua.run(
            "local function f()\n  local a = 1\n  local b = 2\n  return a + b\nend\nreturn f()",
        )
        assertTrue(events.isNotEmpty())
        assertTrue(events.all { it.event == Lua55Consts.LUA_HOOKLINE })
        assertTrue(events.any { it.what == "Lua" && it.currentLine > 0 })
        assertTrue(events.any { it.what == "main" && it.currentLine > 0 })

        raw.setHook(null, 0, 0)
        assertEquals(0, raw.getHookMask())
        events.clear()
        lua.run("local c = 3\nreturn c")
        assertTrue(events.isEmpty())

        raw.setHook({ info -> events += info }, Lua55Consts.LUA_MASKCOUNT, 5)
        assertEquals(5, raw.getHookCount())
        lua.run("local sum = 0\nfor i = 1, 100 do sum = sum + i end\nreturn sum")
        assertTrue(events.any { it.event == Lua55Consts.LUA_HOOKCOUNT })
        raw.setHook(null, 0, 0)
        assertEquals(0, raw.getHookCount())
    }

    @Test
    fun registryReferencesLifecycle() = LuaState.create().use { lua ->
        lua.withStack { L ->
            val base = L.getTop()
            L.push("kept")
            val ref = L.ref()
            assertEquals(base, L.getTop())
            assertTrue(ref > 0)

            L.refGet(ref)
            assertEquals("kept", L.toString(-1))
            L.pop(1)

            // In Lua 5.5 a freed reference slot becomes a freelist link
            // rather than nil, and the next luaL_ref reuses it.
            L.unref(ref)
            L.push("reused")
            val reused = L.ref()
            assertEquals(ref, reused)
            L.refGet(reused)
            assertEquals("reused", L.toString(-1))
            L.pop(1)
            L.unref(reused)

            L.refGet(9999)
            assertTrue(L.isNil(-1))
            L.pop(1)

            L.push(42L)
            val second = L.ref()
            assertTrue(second > 0)
            L.refGet(second)
            assertEquals(42L, L.toInteger(-1))
            L.pop(1)
            L.unref(second)
            assertEquals(base, L.getTop())
        }
    }

    @Test
    fun rawTableAndMetatableOperations() = LuaState.create().use { lua ->
        lua.withStack { L ->
            val base = L.getTop()
            L.createTable(0, 0)
            val table = L.getTop()
            assertEquals(0, L.getMetatable(table))

            L.push(11L)
            L.rawSetI(table, 1)
            L.push(22L)
            L.rawSetI(table, 2)
            assertEquals(2, L.rawLength(table))

            L.rawGetI(table, 2)
            assertEquals(22L, L.toInteger(-1))
            L.pop(1)

            L.push("key")
            L.push("value")
            L.rawSet(table)
            L.push("key")
            L.rawGet(table)
            assertEquals("value", L.toString(-1))
            L.pop(1)

            L.pushNil()
            var entries = 0
            while (L.next(table) != 0) {
                entries++
                L.pop(1)
            }
            assertEquals(3, entries)

            L.createTable(0, 0)
            val mt = L.getTop()
            L.push("meta-value")
            L.setField(mt, "__metafield")
            L.pushValue(mt)
            L.setMetatable(table)
            assertEquals(1, L.getMetatable(table))
            assertEquals(mt + 1, L.getTop())
            L.pop(1)

            assertTrue(L.getMetaField(table, "__metafield") != 0)
            assertEquals("meta-value", L.toString(-1))
            L.pop(1)
            assertEquals(0, L.getMetaField(table, "__missing"))

            L.createTable(0, 0)
            val fallback = L.getTop()
            L.push("inherited")
            L.setField(fallback, "inherited")
            L.pushValue(fallback)
            L.setField(mt, "__index")

            L.getField(table, "inherited")
            assertEquals("inherited", L.toString(-1))
            L.pop(1)

            L.push("inherited")
            L.rawGet(table)
            assertTrue(L.isNil(-1))
            L.pop(1)

            assertTrue(L.getMetaField(table, "__index") != 0)
            assertTrue(L.isTable(-1))
            L.pop(1)
            assertEquals(fallback, L.getTop())
            L.setTop(base)
        }
    }

    @Test
    fun pCallReturnsMultipleResults() = LuaState.create().use { lua ->
        lua.withStack { L ->
            val base = L.getTop()
            L.load("return 1, 'two', true")
            L.pCall(0, Lua55Consts.LUA_MULTRET)
            assertEquals(base + 3, L.getTop())
            assertEquals(1L, L.toInteger(base + 1))
            assertEquals("two", L.toString(base + 2))
            assertTrue(L.toBoolean(base + 3))

            L.setTop(base)
            L.load("return 'a', 'b'")
            L.pCall(0, 1)
            assertEquals(base + 1, L.getTop())
            assertEquals("a", L.toString(-1))
        }
    }

    @Test
    fun upvalueInspectionAndMutation() = LuaState.create().use { lua ->
        lua.withStack { L ->
            val base = L.getTop()
            L.load("local secret = 10; return function() return secret end")
            L.pCall(0, 1)
            val fn = L.getTop()
            L.push(5)
            assertEquals("secret", L.setUpValue(fn, 1))
            assertEquals("secret", L.getUpValue(fn, 1))
            assertEquals(5L, L.toInteger(-1))
            L.pop(1)
            assertEquals(base + 1, L.getTop())

            assertNull(L.getUpValue(fn, 2))
            assertNull(L.setUpValue(fn, 2))
            assertEquals(base + 1, L.getTop())

            L.pCall(0, 1)
            assertEquals(5L, L.toInteger(-1))
            L.setTop(base)
        }
    }

    @Test
    fun integerIndexedTableAccessIsProtected() = LuaState.create().use { lua ->
        lua.run(
            """
            broken = setmetatable({}, {
                __index = function() error('geti failed') end,
                __newindex = function() error('seti failed') end,
            })
            """,
        )
        lua.withStack { L ->
            val base = L.getTop()
            L.createTable(0, 0)
            val table = L.getTop()
            L.push("one")
            L.setI(table, 1)
            L.getI(table, 1)
            assertEquals("one", L.toString(-1))
            L.pop(1)
            assertEquals(base + 1, L.getTop())
            L.setTop(base)

            L.getGlobal("broken")
            val broken = L.getTop()
            val getError = assertThrows(LuaException::class.java) { L.getI(broken, 1) }
            assertTrue(getError.message!!.contains("geti failed"))
            assertEquals(broken, L.getTop())

            L.push("value")
            val setError = assertThrows(LuaException::class.java) { L.setI(broken, 1) }
            assertTrue(setError.message!!.contains("seti failed"))
            assertEquals(broken, L.getTop())
            L.setTop(base)
        }
    }

    @Test
    fun pointerKeysLightUserdataAndIdentity() = LuaState.create().use { lua ->
        lua.withStack { L ->
            val base = L.getTop()
            L.createTable(0, 0)
            val container = L.getTop()
            L.push("kept")
            L.rawSetP(container, 0x1000L)
            assertEquals(Lua55Consts.LUA_TSTRING, L.rawGetP(container, 0x1000L))
            assertEquals("kept", L.toString(-1))
            L.pop(1)

            assertEquals(Lua55Consts.LUA_TNIL, L.rawGetP(container, 0x2000L))
            assertTrue(L.isNil(-1))
            L.pop(1)

            L.pushLightUserdata(0x1234L)
            assertTrue(L.isLightUserdata(-1))
            assertTrue(L.isUserdata(-1))
            assertEquals(0x1234L, L.toUserdata(-1))
            assertFalse(L.isCfunction(-1))
            L.pop(1)

            val userdata = L.newUserdata(16, 0)
            assertEquals(userdata, L.toUserdata(-1))
            assertFalse(L.isLightUserdata(-1))
            L.pop(1)

            L.getGlobal("print")
            assertTrue(L.isCfunction(-1))
            assertFalse(L.isLightUserdata(-1))
            L.pop(1)

            L.createTable(0, 0)
            val first = L.toPointer(-1)
            L.createTable(0, 0)
            val second = L.toPointer(-1)
            assertTrue(first != 0L)
            assertTrue(second != 0L)
            assertTrue(first != second)
            L.setTop(base)
        }
    }

    @Test
    fun absIndexCopyAndRotate() = LuaState.create().use { lua ->
        lua.withStack { L ->
            val base = L.getTop()
            assertEquals(Lua55Consts.LUA_REGISTRYINDEX, L.absIndex(Lua55Consts.LUA_REGISTRYINDEX))

            L.push("a")
            L.push("b")
            L.push("c")
            assertEquals(base + 1, L.absIndex(-3))
            L.copy(-3, -1)
            assertEquals("a", L.toString(-1))
            L.pop(1)
            assertEquals("b", L.toString(-1))
            L.pop(1)
            assertEquals("a", L.toString(-1))
            L.pop(1)
            assertEquals(base, L.getTop())

            L.push("first")
            L.push("second")
            L.push("third")
            L.rotate(base + 1, 1)
            assertEquals("third", L.toString(base + 1))
            assertEquals("first", L.toString(base + 2))
            assertEquals("second", L.toString(base + 3))
            L.rotate(base + 1, -1)
            assertEquals("first", L.toString(base + 1))
            assertEquals("third", L.toString(base + 3))
            L.setTop(base)
        }
    }

    @Test
    fun toLuaStringCallMetaAndMessageHelpers() = LuaState.create().use { lua ->
        lua.run(
            """
            styled = setmetatable({}, { __tostring = function() return 'styled!' end })
            unfriendly = setmetatable({}, { __tostring = function() error('tostring failed') end })
            meta = setmetatable({}, { __hello = function() return 'hi' end })
            """,
        )
        lua.withStack { L ->
            val base = L.getTop()
            L.getGlobal("styled")
            assertEquals("styled!", L.toLuaString(-1))
            assertEquals(base + 1, L.getTop())
            assertTrue(L.callMeta(-1, "__tostring"))
            assertEquals("styled!", L.toString(-1))
            L.pop(1)
            assertFalse(L.callMeta(-1, "__missing"))
            assertEquals(base + 1, L.getTop())
            L.pop(1)

            L.getGlobal("meta")
            assertTrue(L.callMeta(-1, "__hello"))
            assertEquals("hi", L.toString(-1))
            L.pop(1)
            L.pop(1)

            L.getGlobal("unfriendly")
            val tostringError = assertThrows(LuaException::class.java) { L.toLuaString(-1) }
            assertTrue(tostringError.message!!.contains("tostring failed"))
            assertEquals(base + 1, L.getTop())
            val metaError = assertThrows(LuaException::class.java) { L.callMeta(-1, "__tostring") }
            assertTrue(metaError.message!!.contains("tostring failed"))
            assertEquals(base + 1, L.getTop())
            L.setTop(base)

            assertEquals(4, L.stringToNumber("123"))
            assertEquals(123L, L.toInteger(-1))
            L.pop(1)
            assertEquals(0, L.stringToNumber("123abc"))
            assertEquals(0, L.stringToNumber("abc"))
            assertEquals(base, L.getTop())

            L.traceback("boom", 1)
            val traceback = L.toString(-1)!!
            assertTrue(traceback.contains("boom"))
            assertTrue(traceback.contains("stack traceback"))
            L.pop(1)
            L.traceback(null, 1)
            val bareTraceback = L.toString(-1)!!
            assertTrue(bareTraceback.contains("stack traceback"))
            L.pop(1)
            assertEquals(base, L.getTop())

            // Default warning output goes to stderr; silence it for this check.
            L.warning("@off", false)
            L.warning("heads up", false)
            L.warning("continued", true)
            L.warning("@on", false)
        }

        lua["locate"] = {
            lua.withStack { L ->
                L.where(1)
                val location = L.toString(-1)!!
                L.pop(1)
                location
            }
        }
        val location = lua.evalAs<String>("return locate()")!!
        assertTrue(location.endsWith(":1: "))
    }

    @Test
    fun registeredMetatablesAndTestUserdata() = LuaState.create().use { lua ->
        lua.withStack { L ->
            val base = L.getTop()
            assertEquals(1, L.newRegisteredMetatable("luakt.test.ud"))
            L.pop(1)
            assertEquals(0, L.newRegisteredMetatable("luakt.test.ud"))
            L.pop(1)

            L.newUserdata(8, 0)
            assertFalse(L.testUserdata(-1, "luakt.test.ud"))
            L.getRegisteredMetatable("luakt.test.ud")
            L.setMetatable(-2)
            assertTrue(L.testUserdata(-1, "luakt.test.ud"))
            assertFalse(L.testUserdata(-1, "luakt.test.other"))
            L.pop(1)
            assertEquals(base, L.getTop())
        }
    }
}
