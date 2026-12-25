#ifndef LUACOMP_H
#define LUACOMP_H

#include "lua.hpp"

#include <cstring>

/**
 * Opens individual libraries when one does not want them all
 */
static inline void luaJ_openlib_call(lua_State * L, const char * libName, lua_CFunction loader) {
    luaL_requiref(L, libName, loader, 1);
    lua_pop(L, 1);
}

static luaL_Reg allAvailableLibs[] = {
    { "",          luaopen_base },
    { "_G",        luaopen_base },
    { "base",      luaopen_base },
    { "package",   luaopen_package },
    { "coroutine", luaopen_coroutine },
    { "string",    luaopen_string },
    { "table",     luaopen_table },
    { "utf8",      luaopen_utf8 },
    { "math",      luaopen_math },
    { "io",        luaopen_io },
    { "os",        luaopen_os },
    { "debug",     luaopen_debug },
    { "re",        luaopen_re },
    { "base64",    luaopen_base64 },
    { "zlib",      luaopen_zlib },
    { NULL,        NULL },
};

static void luaJ_openlib(lua_State * L, const char * libName) {
    const luaL_Reg *lib = allAvailableLibs;
    for (; lib->func != NULL; lib++) {
        if (std::strcmp(lib->name, libName) == 0) {
            luaJ_openlib_call(L, lib->name, lib->func);
            return;
        }
    }
}

static int luaJ_resume(lua_State * L, int narg) {
    int nresults;
    return lua_resume(L, NULL, narg, &nresults);
}

static int luaJ_initloader(lua_State * L) {
  return luaJ_insertloader(L, "searchers");
}

static int luaJ_dump (lua_State *L, lua_Writer writer, void * data, int strip) {
  if (!lua_isfunction(L, -1) || lua_iscfunction(L, -1)) {
    // Lua 5.5 no longer checks for Lua functions for us.
    return 1;
  }
  return lua_dump (L, writer, data, strip);
}

static int luaJ_isinteger(lua_State * L, int index) {
  return lua_isinteger(L, index);
}

/* ======================================================================
 * Protected operations: errors raised through metamethods or allocation
 * failures are caught with lua_pcall instead of longjmping across JNI.
 * ====================================================================== */

/* Registry key under which the protected-call handler stashes the raw error object. */
static const char luaJ_error_key = 0;

static void luaJ_clearerror(lua_State * L) {
  lua_pushlightuserdata(L, (void *) &luaJ_error_key);
  lua_pushnil(L);
  lua_rawset(L, LUA_REGISTRYINDEX);
}

static int luaJ_traceback_handler(lua_State * L) {
  const char * msg;
  if (lua_type(L, 1) == LUA_TSTRING) {
    msg = lua_tostring(L, 1);
  } else if (luaL_callmeta(L, 1, "__tostring") && lua_type(L, -1) == LUA_TSTRING) {
    msg = lua_tostring(L, -1);
  } else if (lua_type(L, 1) == LUA_TNUMBER) {
    /* lua_tostring would convert the error object in place; format a copy instead. */
    msg = luaL_tolstring(L, 1, NULL);
  } else {
    msg = lua_pushfstring(L, "(error object is a %s value)", luaL_typename(L, 1));
  }
  luaL_traceback(L, L, msg, 1);
  /* Stash the original error object before returning the traceback string. */
  lua_pushlightuserdata(L, (void *) &luaJ_error_key);
  lua_pushvalue(L, 1);
  lua_rawset(L, LUA_REGISTRYINDEX);
  return 1;
}

/**
 * Pushes the error object stashed by the last protected call and clears the
 * slot. Returns 1 when an error object was pushed, 0 when the slot was empty.
 */
static int luaJ_takeerror(lua_State * L) {
  lua_pushlightuserdata(L, (void *) &luaJ_error_key);
  lua_rawget(L, LUA_REGISTRYINDEX);
  if (lua_isnil(L, -1)) {
    lua_pop(L, 1);
    return 0;
  }
  lua_pushlightuserdata(L, (void *) &luaJ_error_key);
  lua_pushnil(L);
  lua_rawset(L, LUA_REGISTRYINDEX);
  return 1;
}

/**
 * lua_pcall with a traceback message handler.
 *
 * Stack consumption is identical to lua_pcall: function and arguments at the
 * top are replaced by the results, or by the error object on failure.
 */
static int luaJ_pcall(lua_State * L, int nargs, int nresults) {
  if (!lua_checkstack(L, 2)) {
    return LUA_ERRMEM;
  }
  luaJ_clearerror(L);
  int base = lua_gettop(L) - nargs;
  lua_pushcfunction(L, &luaJ_traceback_handler);
  lua_insert(L, base);
  int status = lua_pcall(L, nargs, nresults, base);
  lua_remove(L, base);
  return status;
}

static int luaJ_arith_impl(lua_State * L) {
  lua_arith(L, (int) lua_tointeger(L, lua_upvalueindex(1)));
  return 1;
}

/**
 * Protected lua_arith. Returns LUA_OK and leaves the result on top, or an
 * error status with the error object on top.
 */
static int luaJ_arith(lua_State * L, int op) {
  int unary = (op == LUA_OPUNM || op == LUA_OPBNOT);
  int nargs = unary ? 1 : 2;
  int top = lua_gettop(L);
  if (top < nargs || !lua_checkstack(L, 3)) {
    lua_pushliteral(L, "invalid stack for arithmetic operation");
    return LUA_ERRRUN;
  }
  lua_pushinteger(L, op);
  lua_pushcclosure(L, &luaJ_arith_impl, 1);
  lua_rotate(L, -(nargs + 1), 1);
  return lua_pcall(L, nargs, 1, 0);
}

static int luaJ_concat_impl(lua_State * L) {
  lua_concat(L, (int) lua_tointeger(L, lua_upvalueindex(1)));
  return 1;
}

/**
 * Protected lua_concat. Returns LUA_OK with the result on top, or error status.
 */
static int luaJ_concat(lua_State * L, int n) {
  if (n < 0 || lua_gettop(L) < n || !lua_checkstack(L, 3)) {
    lua_pushliteral(L, "invalid stack for concatenation");
    return LUA_ERRRUN;
  }
  lua_pushinteger(L, n);
  lua_pushcclosure(L, &luaJ_concat_impl, 1);
  lua_rotate(L, -(n + 1), 1);
  return lua_pcall(L, n, 1, 0);
}

static int luaJ_len_impl(lua_State * L) {
  lua_len(L, 1);
  return 1;
}

/**
 * Protected lua_len. Returns LUA_OK and leaves the length on top, or error status.
 */
static int luaJ_len_impl_protected(lua_State * L, int index) {
  index = lua_absindex(L, index);
  lua_pushcfunction(L, &luaJ_len_impl);
  lua_pushvalue(L, index);
  return lua_pcall(L, 1, 1, 0);
}

static int luaJ_compare_impl(lua_State * L) {
  int op = (int) lua_tointeger(L, lua_upvalueindex(1));
  lua_pushboolean(L, lua_compare(L, 1, 2, op));
  return 1;
}

/**
 * Protected lua_compare. Returns 0/1 on success, or -status on failure with the
 * error object left on top of the stack.
 */
static int luaJ_compare_protected(lua_State * L, int index1, int index2, int op) {
  index1 = lua_absindex(L, index1);
  index2 = lua_absindex(L, index2);
  lua_pushinteger(L, op);
  lua_pushcclosure(L, &luaJ_compare_impl, 1);
  lua_pushvalue(L, index1);
  lua_pushvalue(L, index2);
  int status = lua_pcall(L, 2, 1, 0);
  if (status != LUA_OK) {
    return -status;
  }
  int result = lua_toboolean(L, -1);
  lua_pop(L, 1);
  return result;
}

static int luaJ_gettable_impl(lua_State * L) {
  lua_gettable(L, 1);
  return 1;
}

/**
 * Protected lua_getfield (themetamethod-capable get). Returns status and pushes
 * the value on success or the error object on failure.
 */
static int luaJ_getfield_protected(lua_State * L, int index, const char * k) {
  index = lua_absindex(L, index);
  lua_pushcfunction(L, &luaJ_gettable_impl);
  lua_pushvalue(L, index);
  lua_pushstring(L, k);
  return lua_pcall(L, 2, 1, 0);
}

static int luaJ_getglobal_impl(lua_State * L) {
  lua_getglobal(L, lua_tostring(L, 1));
  return 1;
}

static int luaJ_getglobal_protected(lua_State * L, const char * name) {
  lua_pushcfunction(L, &luaJ_getglobal_impl);
  lua_pushstring(L, name);
  return lua_pcall(L, 1, 1, 0);
}

static int luaJ_gettable_protected(lua_State * L, int index) {
  int top = lua_gettop(L);
  index = lua_absindex(L, index);
  lua_pushcfunction(L, &luaJ_gettable_impl);
  lua_pushvalue(L, index);
  lua_pushvalue(L, top);
  int status = lua_pcall(L, 2, 1, 0);
  lua_remove(L, top);
  return status;
}

static int luaJ_setfield_impl(lua_State * L) {
  lua_setfield(L, 1, lua_tostring(L, 2));
  return 0;
}

static int luaJ_setfield_protected(lua_State * L, int index, const char * k) {
  int top = lua_gettop(L);
  index = lua_absindex(L, index);
  lua_pushcfunction(L, &luaJ_setfield_impl);
  lua_pushvalue(L, index);
  lua_pushstring(L, k);
  lua_pushvalue(L, top);
  int status = lua_pcall(L, 3, 0, 0);
  lua_remove(L, top);
  return status;
}

static int luaJ_setglobal_impl(lua_State * L) {
  lua_setglobal(L, lua_tostring(L, 1));
  return 0;
}

static int luaJ_setglobal_protected(lua_State * L, const char * name) {
  int top = lua_gettop(L);
  lua_pushcfunction(L, &luaJ_setglobal_impl);
  lua_pushstring(L, name);
  lua_pushvalue(L, top);
  int status = lua_pcall(L, 2, 0, 0);
  lua_remove(L, top);
  return status;
}

static int luaJ_settable_impl(lua_State * L) {
  lua_settable(L, 1);
  return 0;
}

static int luaJ_settable_protected(lua_State * L, int index) {
  int top = lua_gettop(L);
  index = lua_absindex(L, index);
  lua_pushcfunction(L, &luaJ_settable_impl);
  lua_pushvalue(L, index);
  lua_pushvalue(L, top - 1);
  lua_pushvalue(L, top);
  int status = lua_pcall(L, 3, 0, 0);
  lua_remove(L, top);
  lua_remove(L, top - 1);
  return status;
}

static int luaJ_geti_impl(lua_State * L) {
  lua_geti(L, 1, lua_tointeger(L, 2));
  return 1;
}

static int luaJ_geti_protected(lua_State * L, int index, lua_Integer i) {
  index = lua_absindex(L, index);
  lua_pushcfunction(L, &luaJ_geti_impl);
  lua_pushvalue(L, index);
  lua_pushinteger(L, i);
  return lua_pcall(L, 2, 1, 0);
}

static int luaJ_seti_impl(lua_State * L) {
  lua_seti(L, 1, lua_tointeger(L, 2));
  return 0;
}

static int luaJ_seti_protected(lua_State * L, int index, lua_Integer n) {
  int top = lua_gettop(L);
  index = lua_absindex(L, index);
  lua_pushcfunction(L, &luaJ_seti_impl);
  lua_pushvalue(L, index);
  lua_pushinteger(L, n);
  lua_pushvalue(L, top);
  int status = lua_pcall(L, 3, 0, 0);
  lua_remove(L, top);
  return status;
}

static int luaJ_callmeta_impl(lua_State * L) {
  return luaL_callmeta(L, 1, lua_tostring(L, 2));
}

/**
 * Protected luaL_callmeta. Returns 1 when the metamethod was called and its
 * result is on top, 0 when no metamethod exists, or -status on failure with
 * the error object left on top.
 */
static int luaJ_callmeta_protected(lua_State * L, int obj, const char * e) {
  int top = lua_gettop(L);
  obj = lua_absindex(L, obj);
  lua_pushcfunction(L, &luaJ_callmeta_impl);
  lua_pushvalue(L, obj);
  lua_pushstring(L, e);
  int status = lua_pcall(L, 2, LUA_MULTRET, 0);
  if (status != LUA_OK) {
    return -status;
  }
  return lua_gettop(L) > top ? 1 : 0;
}

static int luaJ_tolstring_impl(lua_State * L) {
  luaL_tolstring(L, 1, NULL);
  return 1;
}

/**
 * Protected luaL_tolstring. Returns LUA_OK and pushes the string on success,
 * or an error status with the error object on top.
 */
static int luaJ_tolstring_protected(lua_State * L, int idx) {
  idx = lua_absindex(L, idx);
  lua_pushcfunction(L, &luaJ_tolstring_impl);
  lua_pushvalue(L, idx);
  return lua_pcall(L, 1, 1, 0);
}

static lua_CFunction luaJ_findlib(const char * name) {
    for (const luaL_Reg *lib = allAvailableLibs; lib->func != NULL; lib++) {
        if (std::strcmp(lib->name, name) == 0) {
            return lib->func;
        }
    }
    return NULL;
}

static int luaJ_requiref_impl(lua_State * L) {
    const char * name = lua_tostring(L, 1);
    lua_CFunction loader = luaJ_findlib(name);
    int glb = lua_toboolean(L, 2);
    if (loader == NULL) {
        return luaL_error(L, "unknown library: %s", name ? name : "?");
    }
    luaL_requiref(L, name, loader, glb);
    return 1;
}

static int luaJ_requiref_protected(lua_State * L, const char * modname, int glb) {
    lua_pushcfunction(L, &luaJ_requiref_impl);
    lua_pushstring(L, modname);
    lua_pushboolean(L, glb);
    return lua_pcall(L, 2, 1, 0);
}

#endif /* !LUACOMP_H */
