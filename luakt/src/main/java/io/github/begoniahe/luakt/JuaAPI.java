/*
 * Copyright (C) 2022 the original author or authors.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

package io.github.begoniahe.luakt;
import io.github.begoniahe.luakt.util.ClassUtils;
import io.github.begoniahe.luakt.util.LRUCache;
import io.github.begoniahe.luakt.value.LuaValue;

import java.lang.reflect.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Provides complex functions for JNI uses
 * <p>
 * Most reflection features on the lua side rely on this class.
 * </p>
 */
@SuppressWarnings({"Convert2Lambda", "Anonymous2MethodRef"})
public abstract class JuaAPI {
    /**
     * Allocates a direct buffer whose memory is managed by Java
     *
     * @param size the buffer size
     * @return a direct buffer
     */
    @SuppressWarnings("unused")
    public static ByteBuffer allocateDirect(int size) {
        return ByteBuffer.allocateDirect(size);
    }

    /**
     * Delivers a debug hook event to a Java hook callback
     *
     * <p>
     * Exceptions thrown by the callback are discarded: a debug hook runs inside
     * the Lua VM and must not propagate Java exceptions into it.
     * </p>
     *
     * @param hook   the hook callback
     * @param values the raw debug fields produced by the native hook
     */
    @SuppressWarnings("unused")
    public static void hookEvent(LuaHook hook, String[] values) {
        if (hook == null || values == null) {
            return;
        }
        try {
            hook.onEvent(LuaDebugInfo.fromValues(values));
        } catch (Throwable ignored) {
        }
    }

    /**
     * Pushes on stack the backing Lua table for a proxy
     *
     * @param id  the Lua state id
     * @param obj the proxy object
     * @return -1 on failure, 1 if successfully pushed
     */
    @SuppressWarnings("unused")
    public static int unwrap(int id, Object obj) {
        Lua L = Jua.get(id);
        try {
            InvocationHandler handler = Proxy.getInvocationHandler(obj);
            if (handler instanceof LuaProxy) {
                LuaProxy proxy = (LuaProxy) handler;
                if (proxy.L.mainThread == L.getMainState()) {
                    L.refGet(proxy.ref);
                    return 1;
                }
                L.push("Proxied table is on different states");
            } else {
                L.push("No a LuaProxy backed object");
            }
            return -1;
        } catch (IllegalArgumentException | SecurityException e) {
            return L.error(e);
        }
    }

    /**
     * Loads a Lua chunk according with {@link Lua#loadExternal(String)}
     *
     * <p>
     * Used in <code>jmoduleLoad</code> in <code>luakt/src/main/cpp/jua/juaapi.cpp</code>
     * </p>
     *
     * @param id     see {@link AbstractLua#getInstance(int)}
     * @param module the module name
     * @return always 1
     */
    public static int load(int id, String module) {
        AbstractLua L = Jua.get(id);
        try {
            L.loadExternal(module);
        } catch (LuaException e) {
            L.push("\n  no module '" + module + "': " + e);
        }
        return 1;
    }

    /**
     * Loads a Java static method that accepts a single {@link Lua} parameter and returns an integer
     *
     * @param id     see {@link AbstractLua#getInstance(int)}
     * @param module the module name, i.e., the class name and the method name joined by a dot
     * @return the number of elements pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int loadModule(int id, String module) {
        int i = module.lastIndexOf('.');
        if (i == -1) {
            AbstractLua L = Jua.get(id);
            L.pushNil();
            L.push("\n  no method '" + module + "': invalid name");
            return 2;
        }
        return loadLib(id, module.substring(0, i), module.substring(i + 1));
    }

    private final static LRUCache<String, String, Method> JAVA_LIB_CACHE = new LRUCache<>(500);

    /**
     * Loads a Java static method that accepts a single {@link Lua} parameter and returns an integer
     *
     * @param id         see {@link AbstractLua#getInstance(int)}
     * @param className  the class name
     * @param methodName the method name
     * @return the number of elements pushed onto the stack
     */
    public static int loadLib(int id, String className, String methodName) {
        AbstractLua L = Jua.get(id);
        try {
            Method cached = JAVA_LIB_CACHE.get(className, methodName);
            if (cached == null) {
                Class<?> clazz = ClassUtils.forName(className);
                cached = clazz.getDeclaredMethod(methodName, Lua.class);
            }
            if (cached.getReturnType() == int.class) {
                JAVA_LIB_CACHE.put(className, methodName, cached);
                Method method = cached;
                //noinspection Convert2Lambda
                L.push(new JFunction() {
                    @Override
                    public int __call(Lua l) {
                        try {
                            return (Integer) method.invoke(null, l);
                        } catch (IllegalAccessException e) {
                            return l.error(e);
                        } catch (InvocationTargetException e) {
                            return l.error(e.getCause());
                        }
                    }
                });
                return 1;
            } else {
                L.pushNil();
                L.push("\n  no method '" + methodName + "': not returning int values");
                return 2;
            }
        } catch (ClassNotFoundException | NoSuchMethodException ignored) {
            L.pushNil();
            L.push("\n  no method '" + methodName + "': no such method");
            return 2;
        }
    }

    /**
     * Creates a proxy
     *
     * <p>
     * See also the <code>java.proxy</code> API and <code>javaProxy</code> in <code>luakt/src/main/cpp/jua/jualib.cpp</code>.
     * </p>
     *
     * @param id the Lua state id
     * @return the number of return values pushed on stack (i.e., 1 if successful)
     */
    public static int proxy(int id) {
        Lua L = Jua.get(id);
        int interfaces = L.getTop() - 1;
        LinkedList<Class<?>> classes = new LinkedList<>();
        for (int i = 1; i <= interfaces; i++) {
            Class<?> c = looseGetClass(L, i);
            if (c != null && c.isInterface()) {
                classes.add(c);
            } else {
                L.push("bad argument #" + i + " to 'java.proxy' (expecting an interface)");
                return -1;
            }
        }
        Object o = L.createProxy(classes.toArray(new Class[0]), Lua.Conversion.SEMI);
        L.pushJavaObject(o);
        return 1;
    }

    /**
     * @param L the Lua state
     * @param i the stack position
     * @return a class converted from the value (jobject, jclass or string) at the stack position
     */
    private static Class<?> looseGetClass(Lua L, int i) {
        if (L.isUserdata(i)) {
            Object o = L.toJavaObject(i);
            return o instanceof Class ? ((Class<?>) o) : null;
        } else {
            String name = L.toString(i);
            if (name != null) {
                try {
                    return ClassUtils.forName(name);
                } catch (ClassNotFoundException e) {
                    return null;
                }
            } else {
                return null;
            }
        }
    }

    /**
     * Pushes onto the stack a jclass or a package
     *
     * <p>
     * See the <code>java.import</code> API and <code>javaImport</code> in <code>luakt/src/main/cpp/jua/jualib.cpp</code>.
     * </p>
     *
     * @param id        the lua state id
     * @param className name of a class or a package
     * @return the number of values pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int javaImport(int id, String className) {
        Lua L = Jua.get(id);
        try {
            L.pushJavaClass(ClassUtils.forName(className));
            return 1;
        } catch (ClassNotFoundException e) {
            return L.error(e);
        }
    }

    /**
     * Converts a value on top of the stack into a more Lua-style form
     *
     * @param id the state id
     * @return the number of return values, always 1
     */
    public static int luaify(int id) {
        Lua L = Jua.get(id);
        Object o = L.toJavaObject(-1);
        if (o != null) {
            L.push(o, Lua.Conversion.FULL);
        }
        return 1;
    }

    /**
     * Allocates an ID for a thread created on the Lua side
     *
     * @param mainId the main thread id
     * @param ptr    the pointer to the lua state who does not have an id
     * @return an allocated id
     */
    @SuppressWarnings("unused")
    public static int threadNewId(int mainId, long ptr) {
        return AbstractLua.adopt(mainId, ptr);
    }

    /**
     * Closes a sub-thread
     *
     * @param id the thread id
     * @return 1
     */
    @SuppressWarnings("unused")
    public static int freeThreadId(int id) {
        AbstractLua L = Jua.get(id);
        if (L.getMainState() != L) {
            L.close();
            return 0;
        } else {
            throw new LuaException(LuaException.LuaError.MEMORY, "unable to detach a main state");
        }
    }

    /**
     * Obtains the value of a certain field of an object
     *
     * <p>
     * This method is mainly used by the JNI side. See {@code luakt/src/main/cpp/jua/jua.cpp}.
     * </p>
     *
     * <p>
     * For static fields, use {@link #classIndex(int, Class, String)} instead.
     * </p>
     *
     * @param index  the id of {@link Jua} thread calling this method
     * @param object the object
     * @param name   the name of the field
     * @return {@code 1} if a field is found, {@code 2} otherwise
     * @see #fieldIndex(Lua, Class, Object, String)
     */
    @SuppressWarnings("unused")
    public static int objectIndex(int index, Object object, String name) {
        return fieldIndex(Jua.get(index), object.getClass(), object, name);
    }

    /**
     * Invokes a member method of an object
     *
     * <p>
     * This method is mainly used by the JNI side. See {@code luakt/src/main/cpp/jua/jua.cpp}.
     * If {@code name} is {@code null}, we assume that the object is a {@link JFunction}.
     * </p>
     *
     * <p>
     * For static fields, use {@link #classInvoke(int, Class, String, long)} instead.
     * </p>
     *
     * @param index     the id of {@link Jua} thread calling this method
     * @param obj       the object
     * @param name      the name of the field
     * @param stackInfo description of values on stack
     * @return the number result pushed on stack
     * @see #methodInvoke(int, Class, Object, String, long)
     */
    public static int objectInvoke(int index, Object obj, String name, long stackInfo) {
        if (name == null) {
            return juaFunctionCall(index, obj);
        } else {
            return methodInvoke(index, obj.getClass(), obj, name, stackInfo);
        }
    }

    /**
     * Calls a {@link JFunction}
     *
     * @param index   the id of {@link Jua} thread calling this method
     * @param obj     the {@link JFunction} object
     * @return the number result pushed on stack
     */
    private static int juaFunctionCall(int index, Object obj) {
        Lua L = Jua.get(index);
        if (obj instanceof JFunction) {
            return ((JFunction) obj).__call(L);
        } else {
            L.push("error invoking object (expecting a JFunction)");
            return -1;
        }
    }

    /**
     * Invokes a member method of an object
     *
     * @param index        the lua state index
     * @param obj          the object
     * @param name         the method name
     * @param notSignature the method signature (not JNI signature though), comma separated
     * @param stackInfo    description of values on stack
     * @return the number of values pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int objectInvoke(int index, Object obj, String name,
                                   String notSignature, long stackInfo) {
        int colon = name.indexOf(':');
        if (colon == -1) {
            return methodInvoke(index, obj.getClass(), obj, name, notSignature, stackInfo);
        } else {
            String iClass = name.substring(0, colon);
            String method = name.substring(colon + 1);
            try {
                return methodInvoke(index, ClassUtils.forName(iClass), obj, method,
                        notSignature, stackInfo);
            } catch (ClassNotFoundException e) {
                return Jua.get(index).error(e);
            }
        }
    }

    /**
     * Sets a field of an object
     *
     * @param index the lua state index
     * @param obj   the object
     * @param name  the field name
     * @return always 0
     */
    @SuppressWarnings("unused")
    public static int objectNewIndex(int index, Object obj, String name) {
        return fieldNewIndex(index, obj.getClass(), obj, name);
    }

    private final static LRUCache.Cache<Class<?>, Constructor<?>[]> CONSTRUCTORS_CACHE = new LRUCache.Cache<>(500);

    /**
     * Constructs an instance of a class
     *
     * @param index     the lua state index
     * @param oClazz    the class ({@link Object} typed to manually handle mismatched types)
     * @param stackInfo description of values on stack
     * @return the number of values pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int classNew(int index, Object oClazz, long stackInfo) {
        Class<?> clazz;
        Lua L = Jua.get(index);
        if (oClazz instanceof Class) {
            clazz = ((Class<?>) oClazz);
        } else {
            L.push("bad argument #1 to java.new (expecting Class<?>)");
            return -1;
        }
        if (clazz.isInterface()) {
            try {
                L.pushJavaObject(L.createProxy(new Class[]{clazz}, Lua.Conversion.SEMI));
                return 1;
            } catch (IllegalArgumentException e) {
                return L.error(e);
            }
        }
        Constructor<?>[] constructors = CONSTRUCTORS_CACHE.get(clazz);
        if (constructors == null) {
            constructors = clazz.getConstructors();
            CONSTRUCTORS_CACHE.put(clazz, constructors);
        }
        MethodMatch<Constructor<?>> match =
                matchMethod(L, constructors, CONSTRUCTOR_WRAPPER, stackInfo);
        if (match != null) {
            return construct(L, match.args, match.executable);
        }
        L.push("no matching constructor found");
        return -1;
    }

    /**
     * Constructs an instance
     *
     * @param L           the lua state
     * @param objects     the parameters
     * @param constructor the constructor
     * @return the number of values pushed onto the stack
     */
    private static int construct(Lua L, Object[] objects, Constructor<?> constructor) {
        try {
            Object obj = constructor.newInstance(objects);
            L.pushJavaObject(obj);
            return 1;
        } catch (InstantiationException | IllegalAccessException e) {
            return L.error(e);
        } catch (InvocationTargetException e) {
            return L.error(e.getCause());
        }
    }

    /**
     * Pushes a static field of a class onto the stack
     *
     * <p>Used by <code>jobjectIndex</code> in <code>luakt/src/main/cpp/jua/juaapi.cpp</code></p>
     *
     * @param index the lua state index
     * @param clazz the class
     * @param name  the field name
     * @return the number of values pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int classIndex(int index, Class<?> clazz, String name) {
        Lua L = Jua.get(index);
        if (name.equals("class")) {
            L.pushJavaObject(clazz);
            return 1;
        } else {
            int i = fieldIndex(L, clazz, null, name);
            if (i == 1) {
                return 1;
            } else {
                try {
                    L.pushJavaClass(ClassUtils.forName(clazz.getName() + '$' + name));
                    return 1;
                } catch (ClassNotFoundException e) {
                    return i;
                }
            }
        }
    }

    /**
     * Invokes a static method of a class
     *
     * @param index     the lua state index
     * @param clazz     the class
     * @param name      the method name
     * @param stackInfo description of values on stack
     * @return the number of values pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int classInvoke(int index, Class<?> clazz, String name, long stackInfo) {
        return methodInvoke(index, clazz, null, name, stackInfo);
    }

    /**
     * Invokes a static method of a class
     *
     * @param index        the lua state index
     * @param clazz        the class
     * @param name         the method name
     * @param notSignature the signature, comma separated
     * @param stackInfo    description of values on stack
     * @return the number of values pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int classInvoke(int index, Class<?> clazz, String name,
                                  String notSignature, long stackInfo) {
        return methodInvoke(index, clazz, null, name, notSignature, stackInfo);
    }

    /**
     * Assigns to a static field
     *
     * @param index the lua state index
     * @param clazz the class
     * @param name  the field name
     * @return the number of values pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int classNewIndex(int index, Class<?> clazz, String name) {
        return fieldNewIndex(index, clazz, null, name);
    }

    /**
     * Pushes a created array onto the stack
     *
     * <p>
     * Use negative <code>size</code> to indicate that we should create a multi-dimensional array,
     * with the dimensions read from the stack.
     * </p>
     *
     * @param index  the lua state index
     * @param oClass the class
     * @param size   the array size
     * @return the number of values pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int arrayNew(int index, Object oClass, int size) {
        Class<?> clazz;
        Lua L = Jua.get(index);
        if (oClass instanceof Class && oClass != Void.TYPE) {
            clazz = ((Class<?>) oClass);
        } else {
            L.push("bad argument #1 to 'java.array' (expecting Class<?>)");
            return -1;
        }
        if (size >= 0) {
            L.pushJavaArray(Array.newInstance(clazz, size));
        } else {
            int depth = -size;
            int[] sizes = new int[depth];
            for (int i = size; i <= -1; i++) {
                if (!L.isNumber(i)) {
                    L.push("bad argument #" + (i - size + 2) + " to 'java.array' (expecting number)");
                    return -1;
                }
                int current = (int) L.toNumber(i);
                if (current < 0) {
                    L.push("bad argument #" + (i - size + 2) + " to 'java.array' (expecting non negative)");
                    return -1;
                }
                sizes[i - size] = current;
            }
            L.pushJavaArray(Array.newInstance(clazz, sizes));
        }
        return 1;
    }

    /**
     * Gets an element of an array
     *
     * @param index the lua state index
     * @param obj   the array
     * @param i     the index (lua index, starting from 1)
     * @return the number of values pushed onto the stack
     */
    @SuppressWarnings("unused")
    public static int arrayIndex(int index, Object obj, int i) {
        Lua L = Jua.get(index);
        try {
            Object e = Array.get(obj, i - 1);
            L.pushUnsafe(e, Lua.Conversion.SEMI);
            return 1;
        } catch (Exception e) {
            return L.error(e);
        }
    }

    /**
     * Assigns to an element of an array
     *
     * @param index the lua state index
     * @param obj   the array
     * @param i     the index (lua index, starting from 1)
     * @return the number of values pushed onto the stack
     */
    public static int arrayNewIndex(int index, Object obj, int i) {
        Lua L = Jua.get(index);
        try {
            Array.set(obj, i - 1, L.toObject(L.getTop(), obj.getClass().getComponentType()));
            return 0;
        } catch (Exception e) {
            return L.error(e);
        }
    }

    /**
     * Returns the length of a Java array.
     *
     * @param obj the array
     * @return the array length
     */
    public static int arrayLength(Object obj) {
        try {
            return Array.getLength(obj);
        } catch (Exception e) {
            return -1;
        }
    }

    private final static LRUCache<Class<?>, String, Method[]> MEMBER_METHOD_CACHE = new LRUCache<>(1000);

    /**
     * Calls the given method <code>{obj}.{name}(... params from stack)</code>
     * <p>
     * Judge param types from the lua stack and pushes results afterwards.
     * The params are expected to be on stack positions from <code>-paramCount</code>
     * to <code>-1</code>. For example, if you have two params, then the first
     * is expected to be at -2, and the second be at -1.
     * </p>
     *
     * @param index     the index of Java-side {@link Jua}
     * @param clazz     the {@link Class}
     * @param obj       the object (nullable when calling static methods)
     * @param name      the method name
     * @param stackInfo description of values on stack
     * @return the number result pushed on stack
     * @see #methodInvoke(int, Class, Object, String, String, long)
     */
    public static int methodInvoke(int index, Class<?> clazz, Object obj,
                                   String name, long stackInfo) {
        Lua L = Jua.get(index);
        Method[] methods = getNamedMethods(clazz, name);
        MethodMatch<Method> match = matchMethod(L, methods, METHOD_WRAPPER, stackInfo);
        if (match == null) {
            StringBuilder sb = new StringBuilder();
            sb.append("no matching method found: ");
            sb.append(clazz.getCanonicalName()).append(".").append(name);
            for (Method m : methods) {
                sb.append("\n").append(m.toGenericString());
            }
            L.push(sb.toString());
            return -1;
        } else {
            return methodInvoke(L, match.executable, obj, match.args);
        }
    }

    private static Method[] getNamedMethods(Class<?> clazz, String name) {
        Method[] methods = MEMBER_METHOD_CACHE.get(clazz, name);
        if (methods == null) {
            List<Method> namedMethods = new ArrayList<>();
            Class<?> publicClass = clazz;
            while (!Modifier.isPublic(publicClass.getModifiers())) {
                publicClass = publicClass.getSuperclass();
            }
            addNameMatching(publicClass, name, namedMethods);
            if (namedMethods.isEmpty()) {
                for (Class<?> i : clazz.getInterfaces()) {
                    addNameMatching(i, name, namedMethods);
                }
            }
            methods = namedMethods.toArray(new Method[0]);
            MEMBER_METHOD_CACHE.put(clazz, name, methods);
        }
        return methods;
    }

    private static void addNameMatching(Class<?> clazz, String name, List<Method> namedMethods) {
        for (Method method : clazz.getMethods()) {
            if (Modifier.isPublic(method.getModifiers() & method.getDeclaringClass().getModifiers())
                    && method.getName().equals(name)) {
                namedMethods.add(method);
            }
        }
    }

    /**
     * Invokes a method
     *
     * <p>
     * The {@code stackInfo} parameter is prepared by the JNI C side to reduce JNI calls.
     * The lowest 8-bit is the number of parameters (since Java methods can't have > 255 parameters).
     * And each subsequent 8-bit is the type of the parameter (see {@link AbstractLua#convertType(int)}).
     * </p>
     *
     * @param index        the lua state index
     * @param clazz        the class
     * @param obj          the object, {@code null} if calling a static method
     * @param name         the method name
     * @param notSignature method signature, comma separated
     * @param stackInfo    description of values on stack
     * @return the number of values pushed onto the stack
     */
    public static int methodInvoke(int index, Class<?> clazz, Object obj,
                                   String name, String notSignature, long stackInfo) {
        AbstractLua L = Jua.get(index);
        if ("new".equals(name)) {
            if (obj == null) {
                Constructor<?> constructor = matchMethod(clazz, notSignature);
                if (constructor != null) {
                    MethodMatch<Constructor<?>> match = matchMethod(
                            L, new Constructor[]{constructor}, CONSTRUCTOR_WRAPPER, stackInfo);
                    if (match != null) {
                        return construct(L, match.args, match.executable);
                    }
                }
                L.push("no matching constructor found: " + clazz.getCanonicalName());
                return -1;
            }
            L.push("bad argument to constructor (Class<?> expected, got Object)");
            return -1;
        }
        Method method = matchMethod(clazz, name, notSignature);
        if (method != null) {
            MethodMatch<Method> match =
                    matchMethod(L, new Method[]{method}, METHOD_WRAPPER, stackInfo);
            if (match != null) {
                return clazz.isInterface()
                        ? specialInvoke(L, match.executable, obj, match.args)
                        : methodInvoke(L, match.executable, obj, match.args);
            }
        }
        L.push("no matching method found: " + clazz.getCanonicalName() + "." + name
                + "(" + notSignature + ")");
        return -1;
    }

    /**
     * Invokes a method and pushes the result onto the stack
     *
     * @param L       the lua state
     * @param method  the method
     * @param obj     the object
     * @param objects the parameters
     * @return the number of values pushed onto the stack
     */
    private static int specialInvoke(AbstractLua L, Method method, Object obj, Object[] objects) {
        Object ret;
        try {
            ret = L.invokeSpecial(obj, method, objects);
        } catch (Throwable e) {
            return L.error(e);
        }
        if (ret == null) {
            return 0;
        } else {
            L.pushUnsafe(ret, Lua.Conversion.SEMI);
            return 1;
        }
    }

    /**
     * Invokes a method and pushes the result onto the stack
     *
     * @param L       the lua state
     * @param method  the method
     * @param obj     the object
     * @param objects the parameters
     * @return the number of values pushed onto the stack
     */
    public static int methodInvoke(Lua L, Method method, Object obj, Object [] objects) {
        Object ret;
        try {
            ret = method.invoke(obj, objects);
        } catch (IllegalAccessException e) {
            return L.error(e);
        } catch (InvocationTargetException e) {
            return L.error(e.getCause());
        }
        if (ret == null) {
            return 0;
        } else {
            L.pushUnsafe(ret, Lua.Conversion.SEMI);
            return 1;
        }
    }

    /**
     * Cached field lookup result. A {@code null} field records a cache miss so
     * that repeated failed lookups skip reflection.
     */
    private final static class OptionalField {
        public final Field field;

        private OptionalField(Field field) {
            this.field = field;
        }
    }

    private final static LRUCache<Class<?>, String, OptionalField> OBJECT_FIELD_CACHE = new LRUCache<>(2000);

    private static Field findField(Class<?> clazz, String name) {
        OptionalField optionalField = OBJECT_FIELD_CACHE.get(clazz, name);
        if (optionalField != null) {
            return optionalField.field;
        }
        try {
            Field field = clazz.getField(name);
            OBJECT_FIELD_CACHE.put(clazz, name, new OptionalField(field));
            return field;
        } catch (NoSuchFieldException ignored) {
            OBJECT_FIELD_CACHE.put(clazz, name, new OptionalField(null));
            return null;
        }
    }

    private static String capitalize(String name) {
        if (name.isEmpty()) {
            return name;
        }
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static Method findPropertyGetter(Class<?> clazz, String name) {
        String cap = capitalize(name);
        for (String candidate : new String[]{"get" + cap, "is" + cap}) {
            try {
                Method method = clazz.getMethod(candidate);
                if (method.getParameterTypes().length == 0 && method.getReturnType() != void.class) {
                    return method;
                }
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    /**
     * Tries to fetch field from an object
     * <p>
     * When a matching field is found, it is pushed to the corresponding lua stack
     * </p>
     *
     * @param L      the {@link Lua} state
     * @param clazz  the {@link Class}
     * @param object the object
     * @param name   the name of the field / method
     * @return 1 if a field is found, 2 otherwise
     */
    public static int fieldIndex(Lua L, Class<?> clazz, Object object, String name) {
        Field field = findField(clazz, name);
        if (field != null) {
            try {
                L.pushUnsafe(field.get(object), Lua.Conversion.SEMI);
                return 1;
            } catch (IllegalAccessException | NullPointerException ignored) {
                return 2;
            }
        }
        if (getNamedMethods(clazz, name).length != 0) {
            return 2;
        }
        Method getter = findPropertyGetter(clazz, name);
        if (getter != null) {
            try {
                L.pushUnsafe(getter.invoke(object), Lua.Conversion.SEMI);
                return 1;
            } catch (IllegalAccessException | NullPointerException ignored) {
                return 2;
            } catch (InvocationTargetException e) {
                return L.error(e.getCause());
            }
        }
        return 2;
    }

    /**
     * Assigns to a field
     *
     * @param index  the lua state index
     * @param clazz  the class
     * @param object the object
     * @param name   the field name
     * @return 0
     */
    private static int fieldNewIndex(int index, Class<?> clazz, Object object, String name) {
        Lua L = Jua.get(index);
        Field field = findField(clazz, name);
        if (field != null) {
            try {
                Class<?> type = field.getType();
                Object o = convertFromLua(L, type, 3);
                field.set(object, o);
                return 0;
            } catch (IllegalAccessException | IllegalArgumentException | NullPointerException e) {
                return L.error(e);
            }
        }
        Method[] setters = getNamedMethods(clazz, "set" + capitalize(name));
        Method chosen = null;
        Object converted = null;
        int bestScore = Integer.MAX_VALUE;
        for (Method setter : setters) {
            Class<?>[] types = setter.getParameterTypes();
            if (types.length != 1) {
                continue;
            }
            int[] scoreBox = new int[1];
            Object candidate;
            try {
                candidate = convertFromLuaScored(L, types[0], 3, scoreBox);
            } catch (IllegalArgumentException ignored) {
                continue;
            }
            if (scoreBox[0] < bestScore) {
                bestScore = scoreBox[0];
                converted = candidate;
                chosen = setter;
            }
        }
        if (chosen != null) {
            try {
                chosen.invoke(object, converted);
                return 0;
            } catch (IllegalAccessException | IllegalArgumentException | NullPointerException e) {
                return L.error(e);
            } catch (InvocationTargetException e) {
                return L.error(e.getCause());
            }
        }
        return L.error(new NoSuchFieldException(name));
    }

    /**
     * Matches methods against values on stack
     *
     * @param L         the lua state
     * @param methods   filtered methods that only differ in their parameters
     * @param stackInfo description of values on stack
     * @param params    an array to store converted parameters
     * @param <T>       either {@link Method} or {@link Constructor}
     * @return a match method
     */
    private static final class MethodMatch<T> {
        final T executable;
        final Object[] args;
        final int score;

        MethodMatch(T executable, Object[] args, int score) {
            this.executable = executable;
            this.args = args;
            this.score = score;
        }
    }

    private static int typeHint(long stackInfo, int i) {
        if (i >= 7) {
            return 0xFF;
        }
        return (int) ((stackInfo >>> (8 * (i + 1))) & 0xFF);
    }

    private static Object convertArgument(
            Lua L, Class<?> target, long stackInfo, int argCount, int i, int[] scoreBox) {
        int index = i - argCount;
        int hint = typeHint(stackInfo, i);
        if (hint != 0xFF) {
            return convertFromHintedLuaScored(L, target, hint, index, scoreBox);
        }
        return convertFromLuaScored(L, target, index, scoreBox);
    }

    private static final int VARARGS_PENALTY = 5;

    private static <T> MethodMatch<T> tryMatch(
            Lua L, T executable, ExecutableWrapper<T> wrapper, long stackInfo) {
        Class<?>[] classes = wrapper.getParameterTypes(executable);
        int argCount = (int) (stackInfo & 0xFF);
        boolean varArgs = wrapper.isVarArgs(executable);
        int[] scoreBox = new int[1];
        if (varArgs) {
            if (classes.length == 0) {
                return null;
            }
            Class<?> last = classes[classes.length - 1];
            if (!last.isArray()) {
                return null;
            }
            int fixed = classes.length - 1;
            if (argCount < fixed) {
                return null;
            }
            Object[] args = new Object[classes.length];
            int score = VARARGS_PENALTY;
            try {
                for (int i = 0; i < fixed; i++) {
                    args[i] = convertArgument(L, classes[i], stackInfo, argCount, i, scoreBox);
                    score += scoreBox[0];
                }
                Class<?> component = last.getComponentType();
                Object varargs = Array.newInstance(component, argCount - fixed);
                for (int i = fixed; i < argCount; i++) {
                    Object value = convertArgument(
                            L, component, stackInfo, argCount, i, scoreBox);
                    score += scoreBox[0];
                    Array.set(varargs, i - fixed, value);
                }
                args[fixed] = varargs;
            } catch (IllegalArgumentException e) {
                return null;
            }
            return new MethodMatch<>(executable, args, score);
        }
        if (classes.length != argCount) {
            return null;
        }
        Object[] args = new Object[argCount];
        int score = 0;
        try {
            for (int i = 0; i < argCount; i++) {
                args[i] = convertArgument(L, classes[i], stackInfo, argCount, i, scoreBox);
                score += scoreBox[0];
            }
        } catch (IllegalArgumentException e) {
            return null;
        }
        return new MethodMatch<>(executable, args, score);
    }

    private static <T> MethodMatch<T> matchMethod(Lua L, T[] methods,
                                                  ExecutableWrapper<T> wrapper,
                                                  long stackInfo) {
        MethodMatch<T> best = null;
        for (T method : methods) {
            MethodMatch<T> match = tryMatch(L, method, wrapper, stackInfo);
            if (match != null && (best == null || match.score < best.score)) {
                best = match;
            }
        }
        return best;
    }

    private final static LRUCache<Class<?>, String, Constructor<?>> CONSTRUCTOR_CACHE = new LRUCache<>(500);

    private final static LRUCache<Class<?>, String, Method> METHOD_CACHE = new LRUCache<>(5000);

    /**
     * Find a certain constructor
     *
     * @param clazz        the class
     * @param notSignature the signature, comma separated
     * @return the matching constructor
     */
    private static Constructor<?> matchMethod(Class<?> clazz, String notSignature) {
        Constructor<?> cached = CONSTRUCTOR_CACHE.get(clazz, notSignature);
        if (cached != null) {
            return cached;
        }
        Class<?>[] classes = getClasses(notSignature);
        try {
            Constructor<?> constructor = clazz.getConstructor(classes);
            CONSTRUCTOR_CACHE.put(clazz, notSignature, constructor);
            return constructor;
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /**
     * Find a certain method
     *
     * @param clazz        the class
     * @param name         the name of the method
     * @param notSignature the signature, comma separated
     * @return the matching method
     */
    private static Method matchMethod(Class<?> clazz, String name, String notSignature) {
        String key = name + ",," + notSignature;
        Method cached = METHOD_CACHE.get(clazz, key);
        if (cached != null) {
            return cached;
        }
        Class<?>[] classes = getClasses(notSignature);
        try {
            Method method = clazz.getMethod(name, classes);
            METHOD_CACHE.put(clazz, key, method);
            return method;
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    /**
     * Converts an element on the lua stack at <code>index</code> to Java
     *
     * @param L     the lua state
     * @param clazz the expected return type
     * @param index a <b>lua</b> index (that is, starts from 1)
     * @return the converted element
     * @throws IllegalArgumentException when unable to convert
     */
    public static Object convertFromLua(Lua L, Class<?> clazz, int index)
            throws IllegalArgumentException {
        Lua.LuaType type = L.type(index);
        return convertFromTypedLua(L, clazz, index, type, null);
    }

    public static Object convertFromHintedLua(Lua L, Class<?> clazz, int typeHint, int index)
            throws IllegalArgumentException {
        Lua.LuaType type = L instanceof AbstractLua
                ? ((AbstractLua) L).convertType(typeHint)
                : L.type(index);
        return convertFromTypedLua(L, clazz, index, type, null);
    }

    private static Object convertFromLuaScored(Lua L, Class<?> clazz, int index, int[] score)
            throws IllegalArgumentException {
        return convertFromTypedLua(L, clazz, index, L.type(index), score);
    }

    private static Object convertFromHintedLuaScored(
            Lua L, Class<?> clazz, int typeHint, int index, int[] score)
            throws IllegalArgumentException {
        Lua.LuaType type = L instanceof AbstractLua
                ? ((AbstractLua) L).convertType(typeHint)
                : L.type(index);
        return convertFromTypedLua(L, clazz, index, type, score);
    }

    private static void setScore(int[] score, int value) {
        if (score != null) {
            score[0] = value;
        }
    }

    private static int numberCost(Lua L, int index, Class<?> clazz, boolean integer) {
        if (clazz == int.class || clazz == Integer.class) {
            if (!integer) {
                return 3;
            }
            long value = L.toInteger(index);
            return value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE ? 0 : 2;
        }
        if (clazz == long.class || clazz == Long.class) {
            return integer ? 1 : 3;
        }
        if (clazz == double.class || clazz == Double.class) {
            return integer ? 2 : 0;
        }
        if (clazz == float.class || clazz == Float.class) {
            return integer ? 2 : 1;
        }
        if (clazz == short.class || clazz == Short.class) {
            if (!integer) {
                return 3;
            }
            long value = L.toInteger(index);
            return value >= Short.MIN_VALUE && value <= Short.MAX_VALUE ? 1 : 2;
        }
        if (clazz == byte.class || clazz == Byte.class) {
            if (!integer) {
                return 3;
            }
            long value = L.toInteger(index);
            return value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE ? 1 : 2;
        }
        if (clazz == char.class || clazz == Character.class) {
            return 2;
        }
        if (clazz == boolean.class || clazz == Boolean.class) {
            return 3;
        }
        return 2;
    }

    private static Object convertFromTypedLua(
            Lua L, Class<?> clazz, int index, Lua.LuaType type, int[] score) {
        if (type == Lua.LuaType.NIL) {
            if (clazz.isPrimitive()) {
                throw new IllegalArgumentException("Primitive not accepting null values");
            }
            // Prefer Object/Any? for nil so that overloads taking a concrete
            // reference type (e.g. Kotlin non-null String) do not win and
            // receive null by accident.
            setScore(score, clazz == Object.class ? 0 : 1);
            return null;
        } else if (type == Lua.LuaType.BOOLEAN) {
            if (clazz == boolean.class || clazz == Boolean.class) {
                setScore(score, 0);
                return L.toBoolean(index);
            }
            if (clazz.isAssignableFrom(Boolean.class)) {
                setScore(score, 1);
                return L.toBoolean(index);
            }
        } else if (type == Lua.LuaType.STRING) {
            if (clazz == String.class) {
                setScore(score, 0);
                return L.toString(index);
            }
            if (clazz.isAssignableFrom(String.class)) {
                setScore(score, 1);
                return L.toString(index);
            }
            if (clazz.isAssignableFrom(ByteBuffer.class)) {
                setScore(score, 1);
                return L.toBuffer(index);
            }
        } else if (type == Lua.LuaType.NUMBER) {
            boolean integer = L.isInteger(index);
            if (clazz.isPrimitive() || Number.class.isAssignableFrom(clazz)) {
                setScore(score, numberCost(L, index, clazz, integer));
                if (clazz == Number.class) {
                    return integer ? (Number) L.toInteger(index) : (Number) L.toNumber(index);
                }
                if (clazz == long.class && integer) {
                    return L.toInteger(index);
                }
                return convertNumber(
                        integer ? (Number) Long.valueOf(L.toInteger(index))
                                : (Number) Double.valueOf(L.toNumber(index)),
                        clazz);
            } else if (Character.class == clazz) {
                setScore(score, 2);
                return (char) L.toNumber(index);
            } else if (Boolean.class == clazz) {
                setScore(score, 3);
                return L.toNumber(index) != 0;
            } else if (clazz == Object.class) {
                setScore(score, 2);
                return integer ? (Object) L.toInteger(index) : (Object) L.toNumber(index);
            }
        } else if (type == Lua.LuaType.USERDATA) {
            Object object = L.toJavaObject(index);
            if (object != null) {
                if (clazz.isAssignableFrom(object.getClass())) {
                    setScore(score, clazz == object.getClass() ? 0 : 1);
                    return object;
                }
                if (Number.class.isAssignableFrom(object.getClass())) {
                    setScore(score, 2);
                    return convertNumber((Number) object, clazz);
                }
            }
        } else if (type == Lua.LuaType.TABLE) {
            if (clazz.isAssignableFrom(List.class)) {
                setScore(score, clazz == List.class ? 1 : 2);
                return L.toList(index);
            } else if (clazz.isArray()) {
                setScore(score, 1);
                return convertArray(L, clazz, index);
            } else if (clazz.isAssignableFrom(Map.class)) {
                setScore(score, clazz == Map.class ? 1 : 2);
                return L.toMap(index);
            } else if (clazz.isInterface() && !clazz.isAnnotation()) {
                setScore(score, 2);
                L.pushValue(index);
                return L.createProxy(new Class[]{clazz}, Lua.Conversion.SEMI);
            }
        } else if (type == Lua.LuaType.FUNCTION) {
            String descriptor = ClassUtils.getLuaFunctionalDescriptor(clazz);
            if (descriptor != null) {
                setScore(score, 2);
                L.pushValue(index);
                L.createTable(0, 1);
                L.insert(L.getTop() - 1);
                L.setField(-2, descriptor);
                return L.createProxy(new Class[]{clazz}, Lua.Conversion.SEMI);
            }
        }
        if (clazz.isAssignableFrom(LuaValue.class)) {
            setScore(score, 2);
            L.pushValue(index);
            return L.get();
        }
        throw new IllegalArgumentException("Unable to convert to " + clazz.getName());
    }

    private static Object convertArray(Lua L, Class<?> arrayClass, int index) {
        Class<?> component = arrayClass.getComponentType();
        int top = L.getTop();
        try {
            L.pushValue(index);
            int table = L.getTop();
            int length = L.rawLength(table);
            Object array = Array.newInstance(component, length);
            for (int i = 0; i < length; i++) {
                L.push((long) (i + 1));
                L.rawGet(table);
                Array.set(array, i, convertFromLua(L, component, -1));
                L.pop(1);
            }
            return array;
        } finally {
            L.setTop(top);
        }
    }

    private static Object convertNumber(Number i, Class<?> clazz)
            throws IllegalArgumentException {
        if (clazz.isPrimitive()) {
            if (boolean.class == clazz) {
                return i.intValue() != 0;
            }
            if (char.class == clazz) {
                return (char) i.byteValue();
            } else if (byte.class == clazz) {
                return i.byteValue();
            } else if (short.class == clazz) {
                return i.shortValue();
            } else if (int.class == clazz) {
                return i.intValue();
            } else if (long.class == clazz) {
                return i.longValue();
            } else if (float.class == clazz) {
                return i.floatValue();
            } else /* if (double.class == clazz) */ {
                return i.doubleValue();
            }
        } else {
            return convertBoxedNumber(i, clazz);
        }
    }

    private static Number convertBoxedNumber(Number i, Class<?> clazz)
            throws IllegalArgumentException {
        if (Byte.class == clazz) {
            return i.byteValue();
        } else if (Short.class == clazz) {
            return i.shortValue();
        } else if (Integer.class == clazz) {
            return i.intValue();
        } else if (Long.class == clazz) {
            return i.longValue();
        } else if (Float.class == clazz) {
            return i.floatValue();
        } else if (Double.class == clazz) {
            return i.doubleValue();
        }
        throw new IllegalArgumentException("Unsupported conversion");
    }

    private static final Pattern COMMA_SPLIT = Pattern.compile(",");

    /**
     * Converts a comma-separated string of class names to an array of Class objects.
     *
     * @param notSignature comma-separated class names
     * @return array of Class objects
     */
    public static Class<?>[] getClasses(String notSignature) {
        if (notSignature == null || notSignature.isEmpty()) {
            return new Class<?>[0];
        }
        String[] names = COMMA_SPLIT.split(notSignature);
        Class<?>[] classes = new Class[names.length];
        for (int i = 0; i < names.length; i++) {
            try {
                classes[i] = ClassUtils.forName(names[i]);
            } catch (ClassNotFoundException e) {
                classes[i] = null;
            }
        }
        return classes;
    }

    /**
     * A wrapper to extract common parts from {@link Constructor} and {@link Method},
     * since {@code Executable} is not introduced until Java 8.
     */
    interface ExecutableWrapper<T> {
        Class<?>[] getParameterTypes(T executable);

        boolean isVarArgs(T executable);
    }

    final static ExecutableWrapper<Constructor<?>> CONSTRUCTOR_WRAPPER =
            new ExecutableWrapper<Constructor<?>>() {
                @Override
                public Class<?>[] getParameterTypes(Constructor<?> executable) {
                    return executable.getParameterTypes();
                }

                @Override
                public boolean isVarArgs(Constructor<?> executable) {
                    return executable.isVarArgs();
                }
            };

    final static ExecutableWrapper<Method> METHOD_WRAPPER =
            new ExecutableWrapper<Method>() {
                @Override
                public Class<?>[] getParameterTypes(Method executable) {
                    return executable.getParameterTypes();
                }

                @Override
                public boolean isVarArgs(Method executable) {
                    return executable.isVarArgs();
                }
            };
}
