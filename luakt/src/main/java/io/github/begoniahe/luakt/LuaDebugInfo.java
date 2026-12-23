package io.github.begoniahe.luakt;

/**
 * Information about a Lua call frame or function, as filled by {@code lua_getinfo}.
 *
 * <p>
 * Fields that were not requested through the {@code what} options passed to
 * {@link Lua#getInfo(int, String)} may be {@code null} or zero.
 * </p>
 */
public final class LuaDebugInfo {
    /** The hook event, when created for a hook callback. */
    public final int event;
    /** The function name, if available. */
    public final String name;
    /** How the function was named: {@code "global"}, {@code "local"}, {@code "field"}, etc. */
    public final String nameWhat;
    /** The kind of function: {@code "Lua"}, {@code "C"}, {@code "main"} or {@code "tail"}. */
    public final String what;
    /** The source of the function. */
    public final String source;
    /** The shortened source for error messages. */
    public final String shortSrc;
    /** The current line being executed, or {@code -1} when unavailable. */
    public final int currentLine;
    /** The line where the function was defined. */
    public final int lineDefined;
    /** The line where the function definition ends. */
    public final int lastLineDefined;
    /** The number of upvalues. */
    public final int nups;
    /** The number of parameters. */
    public final int nparams;
    /** Whether the function is variadic. */
    public final boolean isVararg;
    /** Whether the frame is a tail call. */
    public final boolean isTailCall;
    /** The index of the first transferred value for return hooks. */
    public final int ftransfer;
    /** The number of transferred values for return hooks. */
    public final int ntransfer;

    public LuaDebugInfo(
            int event, String name, String nameWhat, String what, String source, String shortSrc,
            int currentLine, int lineDefined, int lastLineDefined, int nups, int nparams,
            boolean isVararg, boolean isTailCall, int ftransfer, int ntransfer) {
        this.event = event;
        this.name = name;
        this.nameWhat = nameWhat;
        this.what = what;
        this.source = source;
        this.shortSrc = shortSrc;
        this.currentLine = currentLine;
        this.lineDefined = lineDefined;
        this.lastLineDefined = lastLineDefined;
        this.nups = nups;
        this.nparams = nparams;
        this.isVararg = isVararg;
        this.isTailCall = isTailCall;
        this.ftransfer = ftransfer;
        this.ntransfer = ntransfer;
    }

    static LuaDebugInfo fromValues(String[] values) {
        return new LuaDebugInfo(
                Integer.parseInt(values[0]),
                values[1],
                values[2],
                values[3],
                values[4],
                values[5],
                Integer.parseInt(values[6]),
                Integer.parseInt(values[7]),
                Integer.parseInt(values[8]),
                Integer.parseInt(values[9]),
                Integer.parseInt(values[10]),
                "1".equals(values[11]),
                "1".equals(values[12]),
                Integer.parseInt(values[13]),
                Integer.parseInt(values[14]));
    }

    @Override
    public String toString() {
        return "LuaDebugInfo{what=" + what
                + ", name=" + name
                + ", source=" + shortSrc
                + ", currentLine=" + currentLine
                + ", lineDefined=" + lineDefined
                + '}';
    }
}
