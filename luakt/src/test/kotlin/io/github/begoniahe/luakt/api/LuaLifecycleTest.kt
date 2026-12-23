package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.LuaException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaLifecycleTest {
    @Test
    fun closeIsIdempotentForStatesThreadsAndCoroutines() {
        val lua = LuaState.create()
        lua.run("function co() coroutine.yield(1); return 2 end")
        val coroutine = lua.coroutine(lua["co"])
        val thread = lua.raw.newThread()
        assertNotNull(thread)
        lua.raw.pop(1)

        thread.close()
        thread.close()
        assertEquals(0, lua.raw.getTop())

        lua.close()
        lua.close()
        coroutine.close()
        coroutine.close()
    }

    @Test
    fun closethreadValidatesArgumentsAndResetsThreads() = LuaState.create().use { first ->
        LuaState.create().use { second ->
            val self = assertThrows(IllegalArgumentException::class.java) {
                first.raw.closethread(first.raw)
            }
            assertTrue(self.message!!.contains("close itself"))

            val foreign = assertThrows(IllegalArgumentException::class.java) {
                first.raw.closethread(second.raw)
            }
            assertTrue(foreign.message!!.contains("Not sharing same global state"))

            val thread = first.raw.newThread()
            first.raw.pop(1)
            assertEquals(LuaException.LuaError.OK, thread.closethread(first.raw))
            thread.close()
        }
    }

    @Test
    fun coroutineCloseRunsToBeClosedHandlers() = LuaState.create().use { lua ->
        lua["closed"] = false
        lua.run(
            """
            function guarded()
                local guard <close> = setmetatable({}, {
                    __close = function()
                        closed = true
                    end,
                })
                coroutine.yield('pause')
            end
            """,
        )
        val co = lua.coroutine(lua["guarded"])
        val first = co.resume()
        assertTrue(first.yielded)
        assertEquals("pause", first.values[0].getAs<String>())
        assertFalse(lua.evalAs<Boolean>("return closed")!!)

        co.close()
        assertTrue(lua.evalAs<Boolean>("return closed")!!)
    }

    @Test
    fun stateFromWrapsExistingState() {
        val original = LuaState.create()
        try {
            val wrapped = LuaState.from(original.raw)
            wrapped["shared"] = 5
            assertEquals(5, original.evalAs<Int>("return shared"))
            wrapped.close()
            original.close()
            original.close()
        } finally {
            original.close()
        }
    }

    @Test
    fun failedOperationsRestoreStackHeight() = LuaState.create().use { lua ->
        val raw = lua.raw
        val top = raw.getTop()

        assertThrows(LuaException::class.java) { lua.evalAll("error('eval failed')") }
        assertEquals(top, raw.getTop())
        assertThrows(LuaException::class.java) { lua.run("error('run failed')") }
        assertEquals(top, raw.getTop())

        lua.run("function bad() error('call failed') end")
        assertThrows(LuaException::class.java) { lua["bad"]() }
        assertEquals(top, raw.getTop())
        assertThrows(LuaException::class.java) { lua.eval("return bad()") }
        assertEquals(top, raw.getTop())

        lua.withStack { L ->
            val base = L.getTop()
            L.load("error('raw pcall failed')")
            val error = assertThrows(LuaException::class.java) { L.pCall(0, 0) }
            assertTrue(error.message!!.contains("raw pcall failed"))
            assertEquals(base, L.getTop())
        }
        assertEquals(top, raw.getTop())

        val result = lua.withStack { L ->
            L.push("kept")
            L.load("return 1, 2")
            L.pCall(0, 2)
            assertEquals("kept", L.toString(1))
            L.getTop()
        }
        assertEquals(3, result)
        assertEquals(top, raw.getTop())
    }

    @Test
    fun statesAreIsolated() {
        val first = LuaState.create()
        val second = LuaState.create()
        try {
            first["value"] = 1
            second["value"] = 2
            assertEquals(1, first.evalAs<Int>("return value"))
            assertEquals(2, second.evalAs<Int>("return value"))

            first.close()
            assertEquals(2, second.evalAs<Int>("return value"))
            second["extra"] = "still alive"
            assertEquals("still alive", second.evalAs<String>("return extra"))
        } finally {
            second.close()
        }
    }
}
