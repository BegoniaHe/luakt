package io.github.begoniahe.luakt.api

import io.github.begoniahe.luakt.Lua
import io.github.begoniahe.luakt.LuaException
import java.io.Closeable

/** The outcome of resuming a [LuaCoroutine]. */
data class LuaResumeResult(
    /** Whether the coroutine yielded instead of returning. */
    val yielded: Boolean,
    /** The yielded or returned values, in order. */
    val values: List<LuaValue>,
)

/**
 * A Lua coroutine driven explicitly from Kotlin.
 *
 * Lua coroutines can only yield through Lua frames. Kotlin callbacks invoked
 * from Lua must not attempt to yield across the JNI boundary; resume the
 * coroutine from Kotlin instead.
 */
class LuaCoroutine internal constructor(private val function: LuaValue, private val thread: Lua) : Closeable {
    private var started = false
    private var ended = false
    private var closed = false

    /** Whether the coroutine thread can yield at the current point. */
    val isYieldable: Boolean get() = thread.isYieldable()

    /** The Lua status of the coroutine thread. */
    val status: LuaException.LuaError get() = thread.status()

    /** Resumes this coroutine with [args], returning the yielded or returned values. */
    fun resume(vararg args: Any?): LuaResumeResult {
        check(!closed) { "coroutine is closed" }
        check(!ended) { "cannot resume a dead coroutine" }
        if (!started) {
            function.pushInto(thread)
            started = true
        }
        try {
            for (arg in args) {
                pushValue(thread, arg)
            }
            val yielded = thread.resume(args.size)
            val count = thread.getTop()
            val values = ArrayList<LuaValue>(count)
            repeat(count) {
                values.add(wrap(thread.get()))
            }
            values.reverse()
            if (!yielded) {
                ended = true
            }
            return LuaResumeResult(yielded, values)
        } catch (e: LuaException) {
            ended = true
            throw e
        } finally {
            thread.setTop(0)
        }
    }

    /** Resumes this coroutine with [args]. */
    operator fun invoke(vararg args: Any?): LuaResumeResult = resume(*args)

    override fun close() {
        if (closed) {
            return
        }
        closed = true
        ended = true
        thread.close()
    }
}
