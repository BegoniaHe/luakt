package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.JFunction
import io.github.begoniahe.luakt.Lua
import io.github.begoniahe.luakt.Lua55Consts
import io.github.begoniahe.luakt.LuaException
import io.github.begoniahe.luakt.value.LuaFunction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaScriptTest {
    @Test
    fun versionConstantsMatchLua551() = LuaState.create().use { lua ->
        assertEquals("Lua 5.5", Lua55Consts.LUA_VERSION)
        assertEquals("Lua 5.5.1", Lua55Consts.LUA_RELEASE)
        assertEquals(5, Lua55Consts.LUA_VERSION_MAJOR_N)
        assertEquals(5, Lua55Consts.LUA_VERSION_MINOR_N)
        assertEquals(1, Lua55Consts.LUA_VERSION_RELEASE_N)
        assertEquals(505, Lua55Consts.LUA_VERSION_NUM)
        assertEquals(50501, Lua55Consts.LUA_VERSION_RELEASE_NUM)
        assertEquals(0, Lua55Consts.LUA_OK)
        assertEquals(-1, Lua55Consts.LUA_MULTRET)
        assertEquals(2, Lua55Consts.LUA_RIDX_GLOBALS)
        assertEquals(3, Lua55Consts.LUA_RIDX_MAINTHREAD)
        assertEquals("Lua 5.5", lua.evalAs<String>("return _VERSION"))
    }

    @Test
    fun standardLibrariesAreAvailable() = LuaState.create().use { lua ->
        for (lib in listOf(
            "string", "table", "math", "utf8", "os", "io", "coroutine", "debug", "package",
            "re", "base64", "zlib",
        )) {
            assertEquals("library $lib", "table", lua.evalAs<String>("return type($lib)"))
        }
        assertEquals("function", lua.evalAs<String>("return type(print)"))
        assertEquals("OK", lua.evalAs<String>("return string.upper('ok')"))
        assertEquals(5, lua.evalAs<Int>("return utf8.len('héllo')"))
        assertEquals("1, 2, 3", lua.evalAs<String>("return table.concat({1, 2, 3}, ', ')"))
        assertEquals(3, lua.evalAs<Int>("return math.floor(3.9)"))
    }

    @Test
    fun regularExpressionLibraryMatchesAndReplaces() = LuaState.create().use { lua ->
        assertEquals("42", lua.evalAs<String>("return re.match([[(\\d+)]], '42px'):group(1)"))
        assertTrue(lua.eval("return re.fullmatch([[(\\d+)]], '42px')").isNil)
        assertEquals("a|b|c", lua.evalAs<String>("return table.concat(re.split(',', 'a,b,c'), '|')"))
        assertEquals("1|22", lua.evalAs<String>("return table.concat(re.findall([[\\d+]], 'a1b22'), '|')"))
        assertEquals("a[1]b[22]", lua.evalAs<String>("return re.sub([[(\\d+)]], '[%1]', 'a1b22')"))
    }

    @Test
    fun base64LibraryRoundTripsBinaryData() = LuaState.create().use { lua ->
        assertEquals("Zm9vYmFy", lua.evalAs<String>("return base64.b64encode('foobar')"))
        assertEquals("foobar", lua.evalAs<String>("return base64.b64decode('Zm9vYmFy')"))
        assertEquals("666F6F6261", lua.evalAs<String>("return base64.b16encode('fooba')"))
        assertEquals(
            true,
            lua.evalAs<Boolean>(
                """
                local raw = '\000\255\251'
                return base64.b64decode(base64.b64encode(raw)) == raw
                    and base64.b16decode(base64.b16encode(raw)) == raw
                    and base64.b32decode(base64.b32encode(raw)) == raw
                """,
            ),
        )
        assertEquals(
            true,
            lua.evalAs<Boolean>(
                """
                local encoded = base64.urlsafe_b64encode('\251\255')
                return encoded:find('[+/]') == nil and base64.urlsafe_b64decode(encoded) == '\251\255'
                """,
            ),
        )
    }

    @Test
    fun zlibLibraryCompressesAndChecksums() = LuaState.create().use { lua ->
        assertEquals(true, lua.evalAs<Boolean>("return type(zlib.VERSION) == 'string' and #zlib.VERSION > 0"))
        assertEquals(true, lua.evalAs<Boolean>("return zlib.crc32('123456789') == 0xcbf43926"))
        assertEquals(true, lua.evalAs<Boolean>("return zlib.adler32('123456789') == 0x091e01de"))
        assertEquals(
            true,
            lua.evalAs<Boolean>(
                """
                local data = string.rep('lua', 100)
                local packed = zlib.compress(data)
                return zlib.decompress(packed) == data and #packed < #data
                """,
            ),
        )
        assertEquals(true, lua.evalAs<Boolean>("return zlib.gunzip(zlib.gzip('hello')) == 'hello'"))
        assertEquals(
            true,
            lua.evalAs<Boolean>(
                """
                local packed = zlib.compress(string.rep('x', 1000))
                return not pcall(zlib.decompress, packed, { maxsize = 10 })
                """,
            ),
        )
    }

    @Test
    fun compoundAssignmentOperatorsWork() = LuaState.create().use { lua ->
        assertEquals(7, lua.evalAs<Int>("local x = 3; x += 4; return x"))
        assertEquals(2, lua.evalAs<Int>("local x = 6; x //= 3; return x"))
        assertEquals("ab", lua.evalAs<String>("local s = 'a'; s ..= 'b'; return s"))
        assertEquals(
            151,
            lua.evalAs<Int>(
                """
                local t = { n = 10 }
                local hits = 0
                local function key() hits = hits + 1; return 'n' end
                t[key()] += 5
                return t.n * 10 + hits
                """,
            ),
        )
    }

    @Test
    fun lua55LanguageFeaturesWork() = LuaState.create().use { lua ->
        assertEquals(9223372036854775807L, lua.evalAs<Long>("return math.maxinteger"))
        assertEquals(Long.MIN_VALUE, lua.evalAs<Long>("return math.mininteger"))
        assertEquals("integer", lua.evalAs<String>("return math.type(1)"))
        assertEquals("float", lua.evalAs<String>("return math.type(1.0)"))
        assertEquals(2, lua.evalAs<Int>("return 7 // 3"))
        assertEquals(7, lua.evalAs<Int>("return 7 & 3 | 4"))
        assertEquals(20, lua.evalAs<Int>("return 4 | 1 << 4"))
        assertEquals(42, lua.evalAs<Int>("local x <const> = 42; return x"))
        assertEquals(6, lua.evalAs<Int>("local t = {3, 1, 2}; table.sort(t); return t[1] + t[2] + t[3]"))

        val results = lua.evalAll(
            """
            local function multi(...)
                return select('#', ...), ...
            end
            return multi('a', 'b')
            """,
        )
        assertEquals(3, results.size)
        assertEquals(2, results[0].getAs<Int>())
        assertEquals("a", results[1].getAs<String>())
        assertEquals("b", results[2].getAs<String>())
    }

    @Test
    fun compiledChunksRunOnDemandAndReceiveArguments() = LuaState.create().use { lua ->
        val chunk = lua.compile("local a, b = ...; return a + b, a * b", name = "=math")
        assertTrue(lua["ran"].isNil)
        val results = chunk.callAll(3, 4)
        assertEquals(listOf(7, 12), results.map { it.getAs<Int>() })
        assertEquals(7, chunk(3, 4).getAs<Int>())

        val sideEffect = lua.compile("ran = true", name = "=side")
        assertTrue(lua["ran"].isNil)
        sideEffect()
        assertEquals(true, lua.evalAs<Boolean>("return ran"))

        val syntax = assertThrows(LuaException::class.java) {
            lua.compile("return )", name = "=broken")
        }
        assertEquals(LuaException.LuaError.SYNTAX, syntax.type)
        assertTrue(syntax.message!!.contains("broken"))

        val runtime = assertThrows(LuaException::class.java) {
            lua.compile("error('chunk failed')", name = "=failing")()
        }
        assertEquals(LuaException.LuaError.RUNTIME, runtime.type)
        assertTrue(runtime.message!!.contains("chunk failed"))
    }

    @Test
    fun scriptErrorsCarryTypeAndMessage() = LuaState.create().use { lua ->
        val syntax = assertThrows(LuaException::class.java) {
            lua.run("return +")
        }
        assertEquals(LuaException.LuaError.SYNTAX, syntax.type)
        assertFalse(syntax.message.isNullOrBlank())

        val runtime = assertThrows(LuaException::class.java) {
            lua.run("error('kaboom')")
        }
        assertEquals(LuaException.LuaError.RUNTIME, runtime.type)
        assertTrue(runtime.message!!.contains("kaboom"))
        assertTrue(runtime.message!!.contains("stack traceback"))

        val indexError = assertThrows(LuaException::class.java) {
            lua.run("local t = nil; return t.x")
        }
        assertEquals(LuaException.LuaError.RUNTIME, indexError.type)
        assertTrue(indexError.message!!.contains("attempt to index"))

        val nonString = assertThrows(LuaException::class.java) {
            lua.run("error({ code = 42 })")
        }
        assertEquals(LuaException.LuaError.RUNTIME, nonString.type)
        assertTrue(nonString.message!!.contains("table value"))

        val protectedError = assertThrows(LuaException::class.java) {
            lua.run("local ok, err = pcall(function() error('inside pcall') end); error(err)")
        }
        assertEquals(LuaException.LuaError.RUNTIME, protectedError.type)
        assertTrue(protectedError.message!!.contains("inside pcall"))
    }

    @Test
    fun kotlinExceptionsSurfaceAsLuaErrorsWithCause() = LuaState.create().use { lua ->
        lua["explode"] = { _ -> throw IllegalStateException("kotlin failure") }
        val error = assertThrows(LuaException::class.java) {
            lua.eval("return explode()")
        }
        assertEquals(LuaException.LuaError.RUNTIME, error.type)
        assertTrue(error.message!!.contains("kotlin failure"))
        val cause = error.cause
        assertTrue("expected Kotlin exception cause, got $cause", cause is IllegalStateException)
        assertEquals("kotlin failure", cause!!.message)

        assertEquals(
            false,
            lua.evalAs<Boolean>("local ok = pcall(explode); return ok"),
        )
        assertNull(lua.raw.getJavaError())
    }

    @Test
    fun evalVariantsHandleMultipleAndMissingResults() = LuaState.create().use { lua ->
        val all = lua.evalAll("return 1, nil, 'three'")
        assertEquals(3, all.size)
        assertEquals(1, all[0].getAs<Int>())
        assertTrue(all[1].isNil)
        assertEquals("three", all[2].getAs<String>())
        assertEquals(1, lua.eval("return 1, 2").getAs<Int>())
        assertTrue(lua.eval("return").isNil)
        assertTrue(lua.evalAll("return").isEmpty())
        assertEquals(0, lua.evalAs<Int>("return select('#', (function() end)())"))
    }

    @Test
    fun stateWithoutLibrariesCanOpenThemSelectively() = LuaState.create(openLibraries = false).use { lua ->
        assertTrue(lua.eval("return string").isNil)
        assertTrue(lua.eval("return print").isNil)
        assertEquals(3, lua.evalAs<Int>("return 1 + 2"))

        lua.openLibrary("string")
        assertEquals("OK", lua.evalAs<String>("return string.upper('ok')"))
        assertTrue(lua.eval("return math").isNil)

        lua.openLibrary("math")
        assertEquals(4, lua.evalAs<Int>("return math.floor(4.7)"))
        assertTrue(lua.eval("return type").isNil)

        lua.openLibrary("base64")
        assertEquals("Zm9v", lua.evalAs<String>("return base64.b64encode('foo')"))
        assertTrue(lua.eval("return re").isNil)

        lua.openLibraries()
        assertEquals("table", lua.evalAs<String>("return type(string)"))
        assertEquals("function", lua.evalAs<String>("return type(math.floor)"))

        val error = assertThrows(LuaException::class.java) {
            lua.openLibrary("does-not-exist")
        }
        assertEquals(LuaException.LuaError.RUNTIME, error.type)
        assertTrue(error.message!!.contains("unknown library"))
    }

    @Test
    fun requirefPushesTheLoadedModuleOnTheStack() = LuaState.create().use { lua ->
        val raw = lua.raw
        val top = raw.getTop()
        raw.requiref("math", true)
        assertEquals(top + 1, raw.getTop())
        assertTrue(raw.isTable(-1))
        assertEquals("table", lua.evalAs<String>("return type(math)"))
        raw.setTop(top)
        assertEquals(top, raw.getTop())
    }

    @Test
    fun kotlinFunctionsReceiveAllArgumentsAndReturnResults() = LuaState.create().use { lua ->
        lua["count"] = { args -> args.size }
        assertEquals(10, lua.evalAs<Int>("return count(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)"))
        assertEquals(0, lua.evalAs<Int>("return count()"))

        lua["kind"] = { args -> luaReturn(*args.map { it.type.name }.toTypedArray()) }
        val kinds = lua.evalAll("return kind(1, 'a', true, {}, nil)")
        assertEquals(
            listOf("NUMBER", "STRING", "BOOLEAN", "TABLE", "NIL"),
            kinds.map { it.getAs<String>() },
        )

        lua["spread"] = { _ -> luaReturn(1, null, "three") }
        assertEquals(3, lua.evalAs<Int>("return select('#', spread())"))
        val spread = lua.evalAll("return spread()")
        assertEquals(listOf(1, null, "three"), spread.map { it.getAs<Int>() ?: it.getAs<String>() })

        lua.bind("bound", 7)
        lua.bind("increment") { args -> args[0].getAs<Int>()!! + 1 }
        assertEquals(8, lua.evalAs<Int>("return increment(bound)"))
    }

    @Test
    fun lowLevelJFunctionAndLuaFunctionBridges() = LuaState.create().use { lua ->
        val raw = lua.raw
        raw.push(object : JFunction {
            override fun __call(L: Lua): Int {
                val first = L.toInteger(1)
                val second = L.toString(2)
                L.push(first + 1)
                L.push(second.orEmpty().uppercase())
                return 2
            }
        })
        raw.setGlobal("inspect")

        val results = lua.evalAll("return inspect(41, 'abc')")
        assertEquals(2, results.size)
        assertEquals(42, results[0].getAs<Int>())
        assertEquals("ABC", results[1].getAs<String>())

        raw.register("echo", LuaFunction { _, args -> args })
        val echoed = lua.evalAll("local a, b = echo('x', 2); return a, b")
        assertEquals(2, echoed.size)
        assertEquals("x", echoed[0].getAs<String>())
        assertEquals(2, echoed[1].getAs<Int>())

        raw.register("nothing", LuaFunction { _, _ -> null })
        assertEquals(0, lua.evalAs<Int>("return select('#', nothing())"))
    }

    @Test
    fun withStackRestoresStackAfterSuccessAndFailure() = LuaState.create().use { lua ->
        val raw = lua.raw
        val top = raw.getTop()
        val value = lua.withStack { L ->
            L.push("one")
            L.push("two")
            L.toString(-1)
        }
        assertEquals("two", value)
        assertEquals(top, raw.getTop())

        assertThrows(IllegalStateException::class.java) {
            lua.withStack { L ->
                L.pushNil()
                L.pushNil()
                error("fail")
            }
        }
        assertEquals(top, raw.getTop())

        assertThrows(RuntimeException::class.java) {
            lua.withStack { L ->
                L.pushNil()
                L.error("boom")
            }
        }
        assertEquals(top, raw.getTop())
    }

    @Test
    fun importClassRejectsUnknownClass() = LuaState.create().use { lua ->
        val error = assertThrows(ClassNotFoundException::class.java) {
            lua.importClass("com.example.DoesNotExist")
        }
        assertNotNull(error.message)
        assertTrue(error.message!!.contains("DoesNotExist"))
    }
}
