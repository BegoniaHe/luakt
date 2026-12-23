package io.github.begoniahe.luakt;

/**
 * A callback invoked by Lua debug hooks.
 *
 * <p>
 * Hooks run synchronously inside the Lua VM. They must not yield, must not
 * raise Lua errors, and should avoid calling back into Lua in ways that mutate
 * the stack. Exceptions thrown by a hook are discarded so that they cannot
 * corrupt the VM state.
 * </p>
 */
@FunctionalInterface
public interface LuaHook {
    /**
     * Called on a hook event.
     *
     * @param info information about the event and the current function
     */
    void onEvent(LuaDebugInfo info);
}
