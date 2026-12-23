package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.ExternalLoader
import io.github.begoniahe.luakt.Lua
import io.github.begoniahe.luakt.LuaException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.Buffer
import java.nio.ByteBuffer

private fun directBuffer(source: String): Buffer {
    val bytes = source.toByteArray()
    val buffer = ByteBuffer.allocateDirect(bytes.size)
    buffer.put(bytes)
    buffer.flip()
    return buffer
}

class LuaModuleTest {
    @Test
    fun moduleLoaderRequiresSourcesAndSuppliesModuleName() = LuaState.create().use { lua ->
        val loaded = mutableListOf<String>()
        val modules = mapOf(
            "alpha" to "local name = ...; return { name = name, value = 42 }",
            "beta" to "local a = require('alpha'); return { total = a.value + 1 }",
        )
        lua.setModuleLoader { name ->
            loaded += name
            modules[name]?.toByteArray()
        }

        val alpha = lua.require("alpha")
        assertEquals("alpha", alpha["name"].getAs<String>())
        assertEquals(42, alpha["value"].getAs<Int>())
        assertEquals("alpha", lua.evalAs<String>("local m = require('alpha'); return m.name"))
        assertEquals(listOf("alpha"), loaded)

        assertEquals(43, lua.evalAs<Int>("local b = require('beta'); return b.total"))
        assertEquals(listOf("alpha", "beta"), loaded)
    }

    @Test
    fun packagePreloadAndLoadedWork() = LuaState.create().use { lua ->
        lua.run(
            """
            package.preload['preloaded'] = function(name)
                return { name = name, kind = 'preload' }
            end
            """,
        )
        assertEquals("preloaded", lua.evalAs<String>("return require('preloaded').name"))
        assertEquals("preload", lua.evalAs<String>("return require('preloaded').kind"))
        assertEquals("table", lua.evalAs<String>("return type(package.loaded['preloaded'])"))
    }

    @Test
    fun missingModuleReportsSearcherDetails() = LuaState.create().use { lua ->
        lua.setModuleLoader { null }

        val error = assertThrows(LuaException::class.java) {
            lua.require("missing.module")
        }
        assertEquals(LuaException.LuaError.RUNTIME, error.type)
        assertTrue(error.message!!.contains("module 'missing.module' not found"))
        assertTrue(error.message!!.contains("no module 'missing.module'"))
    }

    @Test
    fun noLoaderReportsMissingModule() = LuaState.create().use { lua ->
        val error = assertThrows(LuaException::class.java) {
            lua.require("absent")
        }
        assertEquals(LuaException.LuaError.RUNTIME, error.type)
        assertTrue(error.message!!.contains("module 'absent' not found"))
        assertTrue(error.message!!.contains("no module 'absent'"))
    }

    @Test
    fun externalLoaderReceivesModuleAndState() = LuaState.create().use { lua ->
        var seenModule: String? = null
        var seenState: Lua? = null
        lua.setExternalLoader(object : ExternalLoader {
            override fun load(module: String, L: Lua): Buffer {
                seenModule = module
                seenState = L
                return directBuffer("return { value = 7, name = ... }")
            }
        })

        val module = lua.require("custom")
        assertEquals("custom", seenModule)
        assertSame(lua.raw, seenState)
        assertEquals(7, module["value"].getAs<Int>())
        assertEquals("custom", module["name"].getAs<String>())
    }

    @Test
    fun externalLoaderRejectsNonDirectBuffersAndNull() = LuaState.create().use { lua ->
        lua.setExternalLoader(object : ExternalLoader {
            override fun load(module: String, L: Lua): Buffer = ByteBuffer.wrap("return 1".toByteArray())
        })
        val heap = assertThrows(LuaException::class.java) {
            lua.require("heap")
        }
        assertEquals(LuaException.LuaError.RUNTIME, heap.type)
        assertTrue(heap.message!!.contains("direct buffer"))
        assertTrue(heap.message!!.contains("no module 'heap'"))

        lua.setExternalLoader(object : ExternalLoader {
            override fun load(module: String, L: Lua): Buffer? = null
        })
        val missing = assertThrows(LuaException::class.java) {
            lua.require("null-loader")
        }
        assertEquals(LuaException.LuaError.RUNTIME, missing.type)
        assertTrue(missing.message!!.contains("no module 'null-loader'"))
    }

    @Test
    fun loaderExceptionsBecomeLuaErrors() = LuaState.create().use { lua ->
        lua.setExternalLoader(object : ExternalLoader {
            override fun load(module: String, L: Lua): Buffer {
                error("loader exploded")
            }
        })
        val error = assertThrows(LuaException::class.java) {
            lua.require("boom")
        }
        assertEquals(LuaException.LuaError.RUNTIME, error.type)
        assertTrue(error.message!!.contains("loader exploded"))
        assertTrue(error.cause is IllegalStateException)
    }

    @Test
    fun clearingExternalLoaderDisablesRequire() = LuaState.create().use { lua ->
        lua.setExternalLoader { _, _ -> directBuffer("return 1") }
        assertEquals(1, lua.evalAs<Int>("return require('one')"))

        lua.setExternalLoader(null)
        val error = assertThrows(LuaException::class.java) {
            lua.require("two")
        }
        assertEquals(LuaException.LuaError.RUNTIME, error.type)
        assertTrue(error.message!!.contains("no module 'two'"))
        assertTrue(error.message!!.contains("External loader not set"))
    }

    @Test
    fun searchersAreNotDuplicatedByRepeatedOpens() = LuaState.create().use { lua ->
        val initial = lua.evalAs<Int>("return #package.searchers")!!
        lua.openLibraries()
        assertEquals(initial, lua.evalAs<Int>("return #package.searchers"))
        lua.openLibrary("package")
        assertEquals(initial, lua.evalAs<Int>("return #package.searchers"))
    }

    @Test
    fun moduleLoadersAreIsolatedPerState() {
        LuaState.create().use { first ->
            LuaState.create().use { second ->
                first.setModuleLoader { name ->
                    if (name == "shared") "return 'first'".toByteArray() else null
                }
                second.setModuleLoader { name ->
                    if (name == "shared") "return 'second'".toByteArray() else null
                }
                assertEquals("first", first.evalAs<String>("return require('shared')"))
                assertEquals("second", second.evalAs<String>("return require('shared')"))
            }
        }
    }
}
