# luakt documentation

Tutorial and reference material for `io.github.begoniahe.luakt`, a Kotlin-first
Lua 5.5 Android binding packaged as a local Gradle library.

Start with [getting-started.md](getting-started.md), then read the guide that
matches your task:

| Guide | What it covers |
| --- | --- |
| [Getting started](getting-started.md) | Local Gradle dependency setup, `LuaState`, scripts, functions, errors, lifecycle and threading. |
| [Conversion between Kotlin and Lua](conversion.md) | How Kotlin values become Lua values, how Lua values are read back, `LuaValue` handles, tables, metatables and arrays. |
| [Java and Kotlin interop from Lua](java-interop.md) | Objects, classes, constructors, methods, fields, Kotlin/Bean properties, overload resolution, arrays, proxies and the `java` library. |
| [Modules and Android integration](modules-and-android.md) | `require`, `setModuleLoader`, `setExternalLoader`, Android assets, R8 rules, ABI and 16 KB packaging. |
| [Coroutines, debug and low-level API](coroutines-and-debug.md) | Explicit coroutine control, debug info/hooks, stack discipline and the raw `Lua` API. |
| [Acceptance baseline](acceptance.md) | Criteria, test mapping, build/AAR verification and known verification limits. |

The [project README](../../README.md) has a condensed overview and links back
here. Chinese translations of these guides live under `docs/zh/` (start with
[docs/zh/README.md](../zh/README.md)).
