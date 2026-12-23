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

class LuaDebugTest {
    @Test
    fun getInfoRejectsUnsupportedOptions() = LuaState.create().use { lua ->
        val raw = lua.raw
        for (option in listOf("f", "L", "nL")) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                raw.getInfo(0, option)
            }
            assertTrue(
                "expected unsupported option message for $option",
                error.message!!.contains("Unsupported lua_getinfo option: ${option.last()}"),
            )
        }
    }

    @Test
    fun getInfoDescribesLuaFramesFunctionsAndMainChunks() = LuaState.create().use { lua ->
        val raw = lua.raw
        lua["probeCaller"] = { _ ->
            val top = raw.getTop()
            try {
                val frame = raw.getInfo(1, "nSlut")
                assertNotNull("expected a Lua frame", frame)
                assertEquals("Lua", frame!!.what)
                assertEquals(2, frame.nparams)
                assertTrue(frame.isVararg)
                // one upvalue for the captured local and one for _ENV
                assertEquals(2, frame.nups)
                assertTrue(frame.lineDefined > 0)
                assertTrue(frame.lastLineDefined >= frame.lineDefined)
                assertTrue(frame.source.isNotEmpty())
                assertTrue(frame.shortSrc.isNotEmpty())
                assertTrue(frame.currentLine > 0)
                assertFalse(frame.isTailCall)

                val cFrame = raw.getInfo(0, null)
                assertNotNull("expected the running C function", cFrame)
                assertEquals("C", cFrame!!.what)

                assertNull(raw.getInfo(99, "nSl"))

                val name = raw.getLocal(1, 1)
                assertEquals("a", name)
                assertEquals(3, raw.toInteger(-1))
                raw.pop(1)

                assertNull(raw.getLocal(1, 99))
                assertNull(raw.getLocal(99, 1))
            } finally {
                raw.setTop(top)
            }
        }

        lua.run(
            """
            local upvalue = 'captured'
            function inspected(a, b, ...)
                local localVar = a + b + #upvalue
                probeCaller()
                return a + localVar
            end
            """,
        )
        // #upvalue is 8, so localVar = 3 + 2 + 8 = 13 and the result is 3 + 13.
        assertEquals(16, lua.evalAs<Int>("local result = inspected(3, 2); return result"))

        lua["probeMain"] = { _ ->
            val top = raw.getTop()
            try {
                // 'u' is required for nparams/isvararg, otherwise those fields
                // keep whatever uninitialized data the lua_Debug struct had.
                val main = raw.getInfo(1, "nSlu")
                assertNotNull("expected the main chunk frame", main)
                assertEquals("main", main!!.what)
                assertEquals(0, main.lineDefined)
                assertEquals(0, main.lastLineDefined)
                assertEquals(0, main.nparams)
                assertTrue(main.isVararg)
                assertTrue(main.currentLine > 0)
            } finally {
                raw.setTop(top)
            }
            Unit
        }
        lua.run("return probeMain()")
    }

    @Test
    fun setLocalModifiesRunningLocal() = LuaState.create().use { lua ->
        val raw = lua.raw
        lua["mutate"] = { _ ->
            val top = raw.getTop()
            try {
                assertEquals("a", raw.getLocal(1, 1))
                raw.pop(1)
                raw.push(10)
                assertEquals("a", raw.setLocal(1, 1))
                assertEquals(top, raw.getTop())
            } finally {
                raw.setTop(top)
            }
            Unit
        }
        lua.run(
            """
            function localsTest(a)
                local b = a + 1
                mutate()
                return a * 100 + b
            end
            """,
        )
        assertEquals(1006, lua.evalAs<Int>("return localsTest(5)"))
    }

    @Test
    fun hookExceptionsAreDiscardedAndHooksClearCleanly() = LuaState.create().use { lua ->
        val raw = lua.raw
        val events = mutableListOf<LuaDebugInfo>()
        raw.setHook({ info ->
            events += info
            error("hook must not escape")
        }, Lua55Consts.LUA_MASKLINE, 0)
        assertEquals(Lua55Consts.LUA_MASKLINE, raw.getHookMask())

        assertEquals(6, lua.evalAs<Int>("local x = 0\nfor i = 1, 3 do x = x + i end\nreturn x"))
        assertTrue(events.isNotEmpty())
        assertTrue(events.all { it.event == Lua55Consts.LUA_HOOKLINE })
        assertTrue(events.all { it.currentLine > 0 })

        events.clear()
        val noOp = LuaDebugInfo(0, null, null, "test", null, null, 0, 0, 0, 0, 0, false, false, 0, 0)
        raw.setHook({ _ -> events += noOp }, 0, 0)
        assertEquals(0, raw.getHookMask())
        lua.run("local y = 1\nreturn y")
        assertTrue(events.isEmpty())
    }

    @Test
    fun tracebackIncludesNestedLuaFrames() = LuaState.create().use { lua ->
        val error = assertThrows(LuaException::class.java) {
            lua.run(
                """
                local function boom()
                    error('deep failure')
                end
                function outer()
                    boom()
                end
                outer()
                """,
            )
        }
        assertEquals(LuaException.LuaError.RUNTIME, error.type)
        val message = error.message!!
        assertTrue(message.contains("deep failure"))
        assertTrue(message.contains("stack traceback"))
        assertTrue("expected boom in traceback: $message", message.contains("boom"))
        assertTrue("expected outer in traceback: $message", message.contains("outer"))
    }
}
