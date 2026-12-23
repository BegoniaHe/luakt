# luakt 文档

本目录提供 `io.github.begoniahe.luakt` 的中文教程与参考材料。`luakt` 是一个面向 Android、以 Kotlin 为先的 Lua 5.5 绑定，以本地 Gradle 库的形式提供。

建议先阅读[入门指南](getting-started.md)，再根据任务选择对应指南：

| 指南 | 内容 |
| --- | --- |
| [入门指南](getting-started.md) | 本地 Gradle 依赖配置、`LuaState`、脚本、函数、错误处理、生命周期与线程。 |
| [Kotlin 与 Lua 之间的转换（conversion）](conversion.md) | Kotlin 值如何变成 Lua 值、如何读回 Lua 值、`LuaValue` 句柄、表、元表（metatable）与数组。 |
| [从 Lua 调用 Java 与 Kotlin](java-interop.md) | 对象、类、构造器、方法、字段、Kotlin/Bean 属性、重载解析、数组、代理（proxy）与 `java` 库。 |
| [模块与 Android 集成](modules-and-android.md) | `require`、`setModuleLoader`、`setExternalLoader`、Android assets、R8 规则、ABI 与 16 KB 页打包。 |
| [协程、调试与底层 API](coroutines-and-debug.md) | 显式协程控制、调试信息与钩子（hook）、栈使用规范以及底层 `Lua` API。 |
| [验收基线](acceptance.md) | 验收标准、测试映射、构建/AAR 验证与已知验证限制。 |

英文文档位于 `docs/en/`，可从 [docs/en/README.md](../en/README.md) 开始阅读。项目根目录的 [README](../../README.md) 提供精简概览，并链接回这里。
