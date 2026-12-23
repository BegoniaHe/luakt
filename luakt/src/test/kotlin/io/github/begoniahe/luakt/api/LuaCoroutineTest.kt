package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.LuaException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaCoroutineTest {
    @Test
    fun coroutineYieldsAndAcceptsResumeArguments() = LuaState.create().use { lua ->
        lua.run(
            """
            function counter(start)
                local total = start
                while true do
                    local delta = coroutine.yield(total)
                    if delta == nil then
                        return total
                    end
                    total = total + delta
                end
            end
            """,
        )
        lua.coroutine(lua["counter"]).use { co ->
            assertTrue(co.isYieldable)
            assertEquals(LuaException.LuaError.OK, co.status)

            val first = co.resume(10)
            assertTrue(first.yielded)
            assertEquals(listOf(10), first.values.map { it.getAs<Int>() })
            assertEquals(LuaException.LuaError.YIELD, co.status)

            val second = co.resume(5)
            assertTrue(second.yielded)
            assertEquals(listOf(15), second.values.map { it.getAs<Int>() })

            val last = co.resume()
            assertFalse(last.yielded)
            assertEquals(listOf(15), last.values.map { it.getAs<Int>() })
            assertEquals(LuaException.LuaError.OK, co.status)

            val dead = assertThrows(IllegalStateException::class.java) { co.resume() }
            assertTrue(dead.message!!.contains("dead"))
        }
    }

    @Test
    fun coroutineErrorsAndCloseAreHandled() = LuaState.create().use { lua ->
        lua.run(
            """
            function failing()
                coroutine.yield('before')
                error('inside coroutine')
            end
            """,
        )
        lua.coroutine(lua["failing"]).use { co ->
            val first = co.resume()
            assertTrue(first.yielded)
            assertEquals("before", first.values[0].getAs<String>())

            val error = assertThrows(LuaException::class.java) { co.resume() }
            assertEquals(LuaException.LuaError.RUNTIME, error.type)
            assertTrue(error.message!!.contains("inside coroutine"))
            assertThrows(IllegalStateException::class.java) { co.resume() }
        }

        lua.run("function idle() end")
        val co = lua.coroutine(lua["idle"])
        co.close()
        assertThrows(IllegalStateException::class.java) { co.resume() }
        co.close()
    }

    @Test
    fun coroutineSupportsKotlinCallbacksAcrossBoundaries() = LuaState.create().use { lua ->
        lua["double"] = { args -> args[0].getAs<Int>()!! * 2 }
        lua.run(
            """
            function staged()
                local value = coroutine.yield(double(3))
                return double(value)
            end
            """,
        )
        lua.coroutine(lua["staged"]).use { co ->
            val first = co.resume()
            assertTrue(first.yielded)
            assertEquals(listOf(6), first.values.map { it.getAs<Int>() })

            val result = co.resume(21)
            assertFalse(result.yielded)
            assertEquals(listOf(42), result.values.map { it.getAs<Int>() })
        }
    }

    @Test
    fun coroutineFunctionMustBelongToTheSameState() {
        LuaState.create().use { first ->
            LuaState.create().use { second ->
                second.run("function foreign() return 1 end")
                val foreign = second["foreign"]
                val error = assertThrows(IllegalArgumentException::class.java) {
                    first.coroutine(foreign)
                }
                assertTrue(error.message!!.contains("different Lua state"))
            }
        }
    }

    @Test
    fun coroutineCreationDoesNotLeakStackSlots() = LuaState.create().use { lua ->
        lua.run("function one() return 1 end")
        val function = lua["one"]
        val top = lua.raw.getTop()
        repeat(5) {
            lua.coroutine(function).use { co ->
                val result = co.resume()
                assertFalse(result.yielded)
                assertEquals(listOf(1), result.values.map { it.getAs<Int>() })
            }
            assertEquals(top, lua.raw.getTop())
        }
    }
}
