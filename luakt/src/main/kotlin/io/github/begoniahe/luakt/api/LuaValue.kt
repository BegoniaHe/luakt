package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.Lua
import io.github.begoniahe.luakt.Lua55Consts
import kotlin.reflect.KType
import kotlin.reflect.typeOf
import io.github.begoniahe.luakt.value.LuaValue as JavaLuaValue

/**
 * A Kotlin-friendly handle to a value living in a [LuaState].
 *
 * The value is backed by a reference in the Lua registry, so it stays valid
 * until the owning [LuaState] is closed or the handle is garbage collected.
 */
class LuaValue internal constructor(val raw: JavaLuaValue) {
    /** The Lua type of this value. */
    val type: Lua.LuaType get() = raw.type()

    /** The Lua state this value belongs to. */
    val state: Lua get() = raw.state()

    /** Pushes this value onto the stack of [lua]. */
    fun pushInto(lua: Lua) = raw.push(lua)

    /** Whether this value is `nil`. */
    val isNil: Boolean get() = raw.type() == Lua.LuaType.NIL

    /** Whether this value is a Lua boolean. */
    val isBoolean: Boolean get() = raw.type() == Lua.LuaType.BOOLEAN

    /** Whether this value is a Lua function. */
    val isFunction: Boolean get() = raw.type() == Lua.LuaType.FUNCTION

    /** Whether this value is a Lua table. */
    val isTable: Boolean get() = raw.type() == Lua.LuaType.TABLE

    /** Whether this value is a Lua string. */
    val isString: Boolean get() = raw.type() == Lua.LuaType.STRING

    /** Whether this value is a Lua number. */
    val isNumber: Boolean get() = raw.type() == Lua.LuaType.NUMBER

    /** Whether this value is a Lua integer. */
    val isInteger: Boolean
        get() = useStack { lua ->
            raw.push(lua)
            lua.isInteger(-1)
        }

    /** Whether this value is userdata or a wrapped Java object. */
    val isUserdata: Boolean get() = raw.type() == Lua.LuaType.USERDATA

    /** Whether this value is a Lua thread. */
    val isThread: Boolean get() = raw.type() == Lua.LuaType.THREAD

    /** Whether this value is light userdata. */
    val isLightUserdata: Boolean get() = raw.type() == Lua.LuaType.LIGHTUSERDATA

    /** The raw length of this value, as returned by `#value` without metamethods. */
    val length: Int get() = raw.length()

    /** The length of this value using Lua semantics, including the `__len` metamethod. */
    fun luaLength(): Long = useStack { lua ->
        raw.push(lua)
        lua.length(-1)
        lua.toInteger(-1)
    }

    /** Converts this value to a string using Lua's conversion rules, or returns `null`. */
    fun asString(): String? = useStack { lua ->
        raw.push(lua)
        if (lua.isString(-1)) lua.toString(-1) else null
    }

    /** Converts this value to a Java/Kotlin object using the default conversion rules. */
    fun toJavaObject(): Any? = raw.toJavaObject()

    /** Converts this value to the requested type, or `null` when it cannot be converted. */
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getAs(type: Class<T>): T? = useStack { lua ->
        raw.push(lua)
        lua.toObject(-1, type) as T?
    }

    /** Reified version of [getAs], preserving generic element types. */
    @OptIn(ExperimentalStdlibApi::class)
    inline fun <reified T : Any> getAs(): T? = getAsTyped(typeOf<T>())

    @PublishedApi
    internal fun <T : Any> getAsTyped(type: KType): T? = useStack { lua ->
        raw.push(lua)
        @Suppress("UNCHECKED_CAST")
        LuaTypeConversion.convert(lua, -1, type) as T?
    }

    /** Converts this value to a string, or returns `null` when not convertible. */
    fun getString(): String? = getAs(String::class.java)

    /** Converts this value to an `Int`, or returns `null` when not convertible. */
    fun getInt(): Int? = numberAs { lua -> lua.toInteger(-1).toInt() }

    /** Converts this value to a `Long`, or returns `null` when not convertible. */
    fun getLong(): Long? = numberAs { lua -> lua.toInteger(-1) }

    /** Converts this value to a `Double`, or returns `null` when not convertible. */
    fun getDouble(): Double? = numberAs { lua -> lua.toNumber(-1) }

    private inline fun <T> numberAs(convert: (Lua) -> T): T? = useStack { lua ->
        raw.push(lua)
        if (!lua.isNumber(-1)) {
            return null
        }
        convert(lua)
    }

    /** Converts this value to a `Boolean`, or returns `null` when not convertible. */
    fun getBoolean(): Boolean? = useStack { lua ->
        raw.push(lua)
        if (!lua.isBoolean(-1)) {
            return null
        }
        lua.toBoolean(-1)
    }

    /** Whether this value is truthy under Lua rules (`nil` and `false` are false). */
    val isTruthy: Boolean get() = !isNil && raw.toBoolean()

    /** Reads the table entry at [index] (`value[index]` with a 1-based Lua index). */
    operator fun get(index: Int): LuaValue = wrap(raw.get(index))

    /** Reads the table entry at [key] (`value[key]`). */
    operator fun get(key: String): LuaValue = wrap(raw.get(key))

    /** Reads the table entry at [key]. */
    operator fun get(key: LuaValue): LuaValue = wrap(raw.get(key.raw)!!)

    /** Writes the table entry at [index]. */
    operator fun set(index: Int, value: Any?) = setEntry(index, value)

    /** Writes the table entry at [key]. */
    operator fun set(key: String, value: Any?) = setEntry(key, value)

    /** Writes the table entry at [key]. */
    operator fun set(key: LuaValue, value: Any?) = setEntry(key.raw, value)

    private fun setEntry(key: Any?, value: Any?) = useStack { lua ->
        raw.push(lua)
        pushValue(lua, key)
        pushValue(lua, value)
        lua.setTable(-3)
    }

    /** Reads a table entry without invoking metamethods. */
    fun rawGet(key: Any?): LuaValue = useStack { lua ->
        raw.push(lua)
        pushValue(lua, key)
        lua.rawGet(-2)
        wrap(lua.get())
    }

    /** Writes a table entry without invoking metamethods. */
    fun rawSet(key: Any?, value: Any?) = useStack { lua ->
        raw.push(lua)
        pushValue(lua, key)
        pushValue(lua, value)
        lua.rawSet(-3)
    }

    /** Whether this table contains a non-`nil` value for [key]. */
    fun contains(key: Any?): Boolean = !rawGet(key).isNil

    /** All entries of this table as a list of key/value pairs. */
    fun entries(): List<Pair<LuaValue, LuaValue>> = useStack { lua ->
        val result = ArrayList<Pair<LuaValue, LuaValue>>()
        raw.push(lua)
        val tableIndex = lua.getTop()
        lua.pushNil()
        while (lua.next(tableIndex) != 0) {
            lua.pushValue(-2)
            val key = wrap(lua.get())
            lua.pushValue(-1)
            val value = wrap(lua.get())
            result.add(key to value)
            lua.pop(1)
        }
        result
    }

    /** All keys of this table. */
    fun keys(): List<LuaValue> = useStack { lua ->
        val result = ArrayList<LuaValue>()
        raw.push(lua)
        val tableIndex = lua.getTop()
        lua.pushNil()
        while (lua.next(tableIndex) != 0) {
            lua.pushValue(-2)
            result.add(wrap(lua.get()))
            lua.pop(1)
        }
        result
    }

    /** All values of this table. */
    fun values(): List<LuaValue> = useStack { lua ->
        val result = ArrayList<LuaValue>()
        raw.push(lua)
        val tableIndex = lua.getTop()
        lua.pushNil()
        while (lua.next(tableIndex) != 0) {
            lua.pushValue(-1)
            result.add(wrap(lua.get()))
            lua.pop(1)
        }
        result
    }

    /** Number of entries in this table. */
    fun size(): Int = useStack { lua ->
        raw.push(lua)
        val tableIndex = lua.getTop()
        var count = 0
        lua.pushNil()
        while (lua.next(tableIndex) != 0) {
            count++
            lua.pop(1)
        }
        count
    }

    /** Compares this value with [other] using Lua's `==` semantics, including `__eq`. */
    fun luaEquals(other: LuaValue): Boolean = compareWith(other) { lua -> lua.equal(-2, -1) }

    /** Compares this value with [other] without invoking metamethods. */
    fun rawEquals(other: LuaValue): Boolean = compareWith(other) { lua -> lua.rawEqual(-2, -1) }

    private inline fun compareWith(other: LuaValue, compare: (Lua) -> Boolean): Boolean {
        require(other.raw.state().getMainState() === raw.state().getMainState()) {
            "Cannot compare Lua values from different Lua states"
        }
        return useStack { lua ->
            raw.push(lua)
            other.raw.push(lua)
            compare(lua)
        }
    }

    /** The metatable of this value, or `null` when it has none. */
    fun getMetatable(): LuaValue? = useStack { lua ->
        raw.push(lua)
        if (lua.getMetatable(-1) == 0) {
            null
        } else {
            wrap(lua.get())
        }
    }

    /** Sets or clears the metatable of this value. */
    fun setMetatable(metatable: LuaValue?) = useStack { lua ->
        raw.push(lua)
        if (metatable == null) {
            lua.pushNil()
        } else {
            metatable.pushInto(lua)
        }
        lua.setMetatable(-2)
    }

    /** Runs [block] while restoring the Lua stack to its previous height. */
    inline fun <T> useStack(block: (Lua) -> T): T {
        val lua = raw.state()
        val top = lua.getTop()
        try {
            return block(lua)
        } finally {
            lua.setTop(top)
        }
    }

    /** Calls this value with [args] and returns all results. */
    fun callAll(vararg args: Any?): List<LuaValue> = useStack { lua ->
        val base = lua.getTop()
        raw.push(lua)
        for (arg in args) {
            pushValue(lua, arg)
        }
        lua.pCall(args.size, Lua55Consts.LUA_MULTRET)
        val count = lua.getTop() - base
        val results = ArrayList<LuaValue>(count)
        repeat(count) {
            results.add(wrap(lua.get()))
        }
        results.reverse()
        results
    }

    /** Calls this value with [args] and returns its first result (or `nil` if there is none). */
    operator fun invoke(vararg args: Any?): LuaValue = callAll(*args).firstOrNull() ?: wrap(raw.state().fromNull())

    /** Creates a proxy implementing [type] whose methods are dispatched to Lua. */
    fun <T : Any> toProxy(type: Class<T>): T = raw.toProxy(type)

    /** Reified version of [toProxy]. */
    inline fun <reified T : Any> toProxy(): T = toProxy(T::class.java)

    override fun toString(): String = raw.toString()
}

internal fun wrap(value: JavaLuaValue): LuaValue = LuaValue(value)

/**
 * Recursively converts Kotlin [LuaValue] handles inside containers so that the
 * core conversion can recognize them as Lua values.
 */
internal fun prepareValue(value: Any?): Any? = when (value) {
    is LuaValue -> value.raw
    is JavaLuaValue -> value
    is Map<*, *> -> value.entries.associate { prepareValue(it.key) to prepareValue(it.value) }
    is Iterable<*> -> value.map(::prepareValue)
    is Array<*> -> value.map(::prepareValue)
    else -> value
}

internal fun pushValue(lua: Lua, value: Any?) {
    if (value == null) {
        lua.pushNil()
        return
    }
    val prepared = prepareValue(value)
    if (prepared is JavaLuaValue) {
        lua.push(prepared)
    } else {
        lua.push(prepared, Lua.Conversion.FULL)
    }
}

/**
 * A marker returned from a Kotlin function to produce several Lua return values.
 */
class LuaMultiReturn internal constructor(val values: List<Any?>) {
    companion object {
        /** Wraps [values] into a marker for returning multiple Lua values. */
        @JvmStatic
        fun of(vararg values: Any?): LuaMultiReturn = LuaMultiReturn(values.asList())
    }
}

/** Creates a [LuaMultiReturn] from the given values. */
fun luaReturn(vararg values: Any?): LuaMultiReturn = LuaMultiReturn(values.asList())
