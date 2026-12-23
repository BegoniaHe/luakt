package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.Lua
import kotlin.reflect.KClass
import kotlin.reflect.KType

/**
 * Converts Lua values to Kotlin types described by a `KType`, preserving generic
 * element types for collections and maps.
 *
 * Leaf types fall back to the regular class-based conversion.
 */
internal object LuaTypeConversion {
    fun convert(lua: Lua, index: Int, type: KType): Any? {
        val classifier = type.classifier
        if (classifier !is KClass<*>) {
            return lua.toObject(index, Any::class.java)
        }
        val rawClass = classifier.java
        return when {
            rawClass == List::class.java ||
                rawClass == Collection::class.java ||
                rawClass == Iterable::class.java ->
                convertList(lua, index, rawClass, type.arguments.getOrNull(0)?.type)
            rawClass == Set::class.java -> convertSet(lua, index, type.arguments.getOrNull(0)?.type)
            rawClass == Map::class.java -> convertMap(
                lua,
                index,
                type.arguments.getOrNull(0)?.type,
                type.arguments.getOrNull(1)?.type,
            )
            else -> lua.toObject(index, rawClass)
        }
    }

    private fun convertList(lua: Lua, index: Int, rawClass: Class<*>, elementType: KType?): Any? {
        if (elementType == null || lua.type(index) != Lua.LuaType.TABLE) {
            return lua.toObject(index, rawClass)
        }
        lua.pushValue(index)
        val table = lua.getTop()
        try {
            val length = lua.rawLength(table)
            val result = ArrayList<Any?>(length)
            for (i in 1..length) {
                lua.rawGetI(table, i)
                result.add(convert(lua, lua.getTop(), elementType))
                lua.pop(1)
            }
            return result
        } finally {
            lua.pop(1)
        }
    }

    private fun convertSet(lua: Lua, index: Int, elementType: KType?): Any? {
        if (elementType == null || lua.type(index) != Lua.LuaType.TABLE) {
            return lua.toObject(index, Set::class.java)
        }
        lua.pushValue(index)
        val table = lua.getTop()
        try {
            val result = LinkedHashSet<Any?>()
            lua.pushNil()
            while (lua.next(table) != 0) {
                result.add(convert(lua, lua.getTop(), elementType))
                lua.pop(1)
            }
            return result
        } finally {
            lua.pop(1)
        }
    }

    private fun convertMap(lua: Lua, index: Int, keyType: KType?, valueType: KType?): Any? {
        if ((keyType == null && valueType == null) || lua.type(index) != Lua.LuaType.TABLE) {
            return lua.toObject(index, Map::class.java)
        }
        lua.pushValue(index)
        val table = lua.getTop()
        try {
            val result = LinkedHashMap<Any?, Any?>()
            lua.pushNil()
            while (lua.next(table) != 0) {
                val key = convertElement(lua, -2, keyType)
                val value = convertElement(lua, -1, valueType)
                result[key] = value
                lua.pop(1)
            }
            return result
        } finally {
            lua.pop(1)
        }
    }

    private fun convertElement(lua: Lua, index: Int, type: KType?): Any? =
        if (type == null) lua.toObject(index) else convert(lua, index, type)
}
