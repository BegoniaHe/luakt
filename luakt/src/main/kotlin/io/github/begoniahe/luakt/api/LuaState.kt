package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.ExternalLoader
import io.github.begoniahe.luakt.JFunction
import io.github.begoniahe.luakt.Lua
import io.github.begoniahe.luakt.Lua55
import io.github.begoniahe.luakt.util.ClassUtils
import java.io.Closeable
import java.nio.ByteBuffer

/**
 * A Kotlin-friendly wrapper around a Lua 5.5 state.
 *
 * Values can be exchanged in both directions:
 * - Kotlin values are automatically converted when assigned to globals or table
 *   entries (primitives and strings become native Lua values, collections and maps
 *   become Lua tables, classes and instances become Java userdata);
 * - Lua values returned to Kotlin are exposed as [LuaValue] handles with typed
 *   conversions via [LuaValue.getAs].
 *
 * Use [create] to obtain a state with the standard libraries already opened.
 */
class LuaState private constructor(val raw: Lua) : Closeable {
    companion object {
        /** Creates a new state. */
        @JvmStatic
        @JvmOverloads
        fun create(openLibraries: Boolean = true): LuaState {
            val lua = Lua55()
            if (openLibraries) {
                lua.openLibraries()
            }
            return LuaState(lua)
        }

        /** Wraps an existing context. */
        @JvmStatic
        fun from(lua: Lua): LuaState = LuaState(lua)
    }

    override fun close() = raw.close()

    /** Opens all standard libraries in this state. */
    fun openLibraries() = raw.openLibraries()

    /** Opens a single standard library by name. */
    fun openLibrary(name: String) = raw.openLibrary(name)

    /** Runs a full Lua garbage-collection cycle. */
    fun gc() = raw.gc()

    /** Runs [block] while restoring the Lua stack to its previous height. */
    inline fun <T> withStack(block: (Lua) -> T): T {
        val top = raw.getTop()
        try {
            return block(raw)
        } finally {
            raw.setTop(top)
        }
    }

    /** Creates an empty Lua table value. */
    fun newTable(): LuaValue {
        val top = raw.getTop()
        try {
            raw.newTable()
            return wrap(raw.get())
        } finally {
            raw.setTop(top)
        }
    }

    /** Creates a Lua table value populated from [pairs] using raw assignment. */
    fun tableOf(vararg pairs: Pair<Any?, Any?>): LuaValue {
        val top = raw.getTop()
        try {
            raw.createTable(pairs.size, 0)
            for ((key, value) in pairs) {
                pushValue(raw, key)
                pushValue(raw, value)
                raw.rawSet(-3)
            }
            return wrap(raw.get())
        } finally {
            raw.setTop(top)
        }
    }

    /** Compiles [script] into a callable Lua function value without running it. */
    @JvmOverloads
    fun compile(script: String, name: String = "=(load)", mode: String? = null): LuaValue {
        val top = raw.getTop()
        try {
            raw.load(script, name, mode)
            return wrap(raw.get())
        } finally {
            raw.setTop(top)
        }
    }

    /** Creates a coroutine whose body is the Lua function [function]. */
    fun coroutine(function: LuaValue): LuaCoroutine {
        require(function.state.getMainState() === raw.getMainState()) {
            "Coroutine function belongs to a different Lua state"
        }
        val top = raw.getTop()
        try {
            val thread = raw.newThread()
            raw.pop(1) // newThread pushes the thread onto its parent stack
            return LuaCoroutine(function, thread)
        } finally {
            raw.setTop(top)
        }
    }

    /** Reads the global variable [name]. */
    operator fun get(name: String): LuaValue = wrap(raw.get(name))

    /** Assigns the global variable [name]. */
    operator fun set(name: String, value: Any?) {
        pushValue(raw, value)
        raw.setGlobal(name)
    }

    /** Registers a Kotlin function as the global variable [name]. */
    operator fun set(name: String, body: (List<LuaValue>) -> Any?) {
        raw.push(createFunction(body))
        raw.setGlobal(name)
    }

    /** Alias of [set]. */
    fun bind(name: String, value: Any?) = set(name, value)

    /** Registers a Kotlin function under the global variable [name]. */
    fun bind(name: String, body: (List<LuaValue>) -> Any?) = set(name, body)

    /** Creates a Lua function value invoking [body]. */
    fun function(body: (List<LuaValue>) -> Any?): LuaValue {
        raw.push(createFunction(body))
        return wrap(raw.get())
    }

    /** Runs [script] and discards its results. */
    fun run(script: String) = raw.run(script)

    /** Compiles and evaluates [script], returning the first result (or `nil`). */
    fun eval(script: String): LuaValue = evalAll(script).firstOrNull() ?: wrap(raw.fromNull())

    /** Compiles and evaluates [script], returning all results. */
    fun evalAll(script: String): List<LuaValue> {
        raw.load(script)
        val values = raw.get().call()
        return values.map(::wrap)
    }

    /** Evaluates [script] and converts the first result to [type]. */
    fun <T : Any> evalAs(script: String, type: Class<T>): T? = eval(script).getAs(type)

    /** Reified version of [evalAs], preserving generic element types. */
    inline fun <reified T : Any> evalAs(script: String): T? = eval(script).getAs<T>()

    /** Reads and converts the global variable [name]. */
    fun <T : Any> getAs(name: String, type: Class<T>): T? = get(name).getAs(type)

    /** Reified version of [getAs], preserving generic element types. */
    inline fun <reified T : Any> getAs(name: String): T? = get(name).getAs<T>()

    /** Loads a Java/Kotlin class as a Lua value usable from scripts. */
    fun importClass(className: String): LuaValue {
        raw.pushJavaClass(ClassUtils.forName(className))
        return wrap(raw.get())
    }

    /** Imports a module through Lua's `require`. */
    fun require(module: String): LuaValue = wrap(raw.require(module))

    /**
     * Installs an [ExternalLoader] used by Lua's `require` to load module sources.
     *
     * The loader must return a direct buffer positioned at the start of the
     * module source, or `null` when the module is not provided by it. Passing
     * `null` removes the loader.
     */
    fun setExternalLoader(loader: ExternalLoader?) = raw.setExternalLoader(loader)

    /**
     * Installs a Kotlin-friendly module loader used by Lua's `require`.
     *
     * [loader] receives the module name and returns its Lua source as bytes,
     * or `null` when the module is unknown. This makes it easy to load modules
     * from Android assets, classpath resources or any other source.
     */
    fun setModuleLoader(loader: (String) -> ByteArray?) {
        raw.setExternalLoader { module, _ ->
            val bytes = loader(module) ?: return@setExternalLoader null
            val buffer = ByteBuffer.allocateDirect(bytes.size)
            buffer.put(bytes)
            buffer.flip()
        }
    }

    private fun createFunction(body: (List<LuaValue>) -> Any?): JFunction {
        return object : JFunction {
            override fun __call(lua: Lua): Int {
                val count = lua.getTop()
                val args = ArrayList<LuaValue>(count)
                repeat(count) {
                    args.add(wrap(lua.get()))
                }
                args.reverse()
                return when (val result = body(args)) {
                    Unit -> 0
                    is LuaMultiReturn -> {
                        for (value in result.values) {
                            pushValue(lua, value)
                        }
                        result.values.size
                    }
                    else -> {
                        pushValue(lua, result)
                        1
                    }
                }
            }
        }
    }
}
