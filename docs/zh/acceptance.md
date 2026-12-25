# 验收基线

本文档定义 `luakt`（`io.github.begoniahe.luakt`，版本线 `0.1.0-SNAPSHOT`）作为本地 Android 库的验收基线。当下列标准全部满足且验证命令成功执行时，变更视为可接受。

最近一次记录的验证（2026-12-23）运行了：

- `:luakt:testArm64Qemu` —— **OK (95 tests)**
- `:luakt:assembleDebug` 与 `:luakt:assembleRelease` —— **BUILD SUCCESSFUL**
- `:luakt:lintDebug` 与 `:luakt:ktlintCheck` —— **BUILD SUCCESSFUL**（无告警）
- `:luakt:detekt` —— **在本环境无法运行**：detekt 1.23.8 会把运行中的 JDK 版本作为 `--jvm-target` 传递，而 JDK 25 会被拒绝；请使用 JDK 17–24 运行
- release AAR 检查 —— ABI、minSdk、consumer 规则、Java 17 字节码与 16 KB ELF 对齐均已验证

## 验证命令

请在仓库根目录运行。在 Windows PowerShell 中，调用 Gradle 之前请把 `JAVA_HOME` 设为 JDK 21 安装目录、把 `ANDROID_HOME` 设为 Android SDK，并将 `%JAVA_HOME%\bin` 加入 `Path`。Gradle 8.14 wrapper 可在 JDK 17–24 上运行；在 JDK 25 上会在编译构建脚本时失败，因此所有检查都请使用 JDK 21（或其他受支持的 JDK）。

```sh
# 通过 WSL 在 qemu-user 下的 arm64 Linux 上运行全部单元测试与验收套件
./gradlew :luakt:testArm64Qemu

# 构建两个 AAR 变体
./gradlew :luakt:assembleDebug :luakt:assembleRelease

# 静态检查：Android Lint、ktlint 格式检查与 detekt 规则
./gradlew :luakt:lintDebug :luakt:ktlintCheck :luakt:detekt
```

Windows 下使用 `.\gradlew.bat` 加相同任务。测试任务会用 aarch64 交叉工具链编译 `libluakt.so`，准备 JUnit 类路径，并运行 `luakt/build/arm64-qemu/classpath/test-classes` 中找到的每个 `*Test` 类。

Lua 源码不提交进仓库：目录缺失时 CMake 会把 [dreamlua](https://www.gitlink.org.cn/Begonia/dreamlua) 的最新 `master` 克隆到 `luasrc/dreamlua`，`scripts/fetch-luasrc.sh` 则把已有克隆刷新到最新 `master`。配置阶段只有这次克隆和 dreamlua 自带的 PCRE2/zlib 需要网络，之后的构建会复用本地副本。

测试任务的预期结果是 JUnit 输出以 `OK (95 tests)` 结尾，且 Gradle 报告 `BUILD SUCCESSFUL`。静态检查必须没有任何问题：Android Lint 配置了 `warningsAsErrors = true`，ktlint 读取 `.editorconfig`（IntelliJ IDEA 代码风格），detekt 读取 `config/detekt/detekt.yml`。`check` 任务依赖 `ktlintCheck` 与 `detekt`，但它还会运行宿主上的 `testDebugUnitTest` 任务，而该任务需要宿主 JVM 上有原生 `luakt` 库，因此在 Windows 宿主上会以 `UnsatisfiedLinkError` 失败；请直接运行上述三个静态检查任务，而不要依赖此处的 `check`。

### AAR 检查步骤

release AAR 输出到 `luakt/build/outputs/aar/luakt-release.aar`。

```sh
# 列出归档内容（预期 jni/ 下只有 arm64-v8a 与 x86_64）
unzip -l luakt/build/outputs/aar/luakt-release.aar

# 检查两个 ABI 的 ELF LOAD 对齐（预期 Align 0x4000）
"$ANDROID_HOME"/ndk/<ndk-version>/toolchains/llvm/prebuilt/<host>/bin/llvm-readelf \
  -l <extracted>/jni/arm64-v8a/libluakt.so | grep LOAD
"$ANDROID_HOME"/ndk/<ndk-version>/toolchains/llvm/prebuilt/<host>/bin/llvm-readelf \
  -l <extracted>/jni/x86_64/libluakt.so | grep LOAD

# 检查 manifest 与 consumer 规则
unzip -p luakt/build/outputs/aar/luakt-release.aar AndroidManifest.xml
unzip -p luakt/build/outputs/aar/luakt-release.aar proguard.txt

# 检查字节码目标（预期 "major version: 61"，即 Java 17）
javap -verbose -cp <extracted>/classes.jar \
  io.github.begoniahe.luakt.api.LuaState | grep "major version"
```

最近一次验证中观察到的结果：

- AAR 条目：`jni/arm64-v8a/libluakt.so`、`jni/x86_64/libluakt.so`、`classes.jar`、`proguard.txt`、`AndroidManifest.xml`、AAR 元数据。
- `AndroidManifest.xml`：`package="io.github.begoniahe.luakt"` 且 `android:minSdkVersion="31"`。
- `proguard.txt`：保留 `JuaAPI`、`Lua55Natives`、`LuaHook` 和 `LuaDebugInfo`。
- `LuaState` 与 `Lua55` 的 class 文件：`major version: 61`。
- `llvm-readelf -l`：`arm64-v8a` 与 `x86_64` 的所有 `LOAD` 段都报告 `Align 0x4000`。

## 验收标准

每条标准都是一项用户可见的保证，并由自动化测试和/或构建检查支撑。测试类位于 `luakt/src/test/kotlin/io/github/begoniahe/luakt/api/`。

### A1 —— Lua 5.5.1 运行时一致性

- 内置运行时为 dreamlua 的 Lua 5.5.1 分支：`LUA_RELEASE` 为 `"Lua 5.5.1"`，`_VERSION` 为 `"Lua 5.5"`，版本常量与 5.5.1 一致。
- 整数/浮点语义、位运算、`<const>`、复合赋值（`+=`、`//=`、`..=` 等二元运算符）、多返回值、标准库（`string`、`table`、`math`、`utf8`、`os`、`io`、`coroutine`、`debug`、`package`）及基础函数均正常工作。
- dreamlua 新增的库在标准库列表中可用，也可通过 `openLibrary` 单独打开：正则表达式（`re`）、base 编码（`base64`）以及压缩与校验和（`zlib`）。

测试：`LuaAcceptanceTest.lua551RuntimeAndStandardLibraries`、`LuaScriptTest.versionConstantsMatchLua551`、`LuaScriptTest.standardLibrariesAreAvailable`、`LuaScriptTest.lua55LanguageFeaturesWork`、`LuaScriptTest.regularExpressionLibraryMatchesAndReplaces`、`LuaScriptTest.base64LibraryRoundTripsBinaryData`、`LuaScriptTest.zlibLibraryCompressesAndChecksums`、`LuaScriptTest.compoundAssignmentOperatorsWork`。

### A2 —— 状态生命周期与库选择

- `LuaState.create()` 打开全部标准库。
- `LuaState.create(openLibraries = false)` 启动时不带标准库；`openLibrary(name)` 打开单个库，`openLibraries()` 打开全部。
- 对状态、子线程和协程调用 `close()` 均为幂等。
- `LuaState.from(raw)` 包装已有状态；不同状态彼此隔离。
- 失败的操作会恢复 Lua 栈高度。

测试：`LuaLifecycleTest`、`LuaScriptTest.stateWithoutLibrariesCanOpenThemSelectively`、`LuaAcceptanceTest.coroutineAndLifecycleScenario`。

### A3 —— Kotlin/Lua 数据转换

- 基本类型值、`null`、字符串（UTF-8）、`ByteBuffer` 字节、`Map`、集合、Kotlin/Java 数组、字符以及类，按照[Kotlin 与 Lua 之间的转换（conversion）](conversion.md)中的说明转换。
- Lua 值通过 `LuaValue` 转换：类型化的 `getAs`/getter 在不兼容时返回 `null`；`toJavaObject()` 对数字返回 `Double`、对表返回 `Map`、对用户数据返回原始对象。泛型目标（`List<T>`、`Set<T>`、`Map<K, V>`）会按声明的类型参数递归转换元素；未指定泛型的集合目标会回退到默认对象转换（数字为 `Double`）。
- `LuaValue` 支持表条目访问、raw 访问、遍历（`keys()`、`values()`、`entries()`）、`size()`、元表、原始长度、`luaLength()`、类型化比较（`luaEquals`/`rawEquals`，仅限同一状态的值）以及 `isThread`/`isLightUserdata` 类型标志。

测试：`LuaConversionTest`（全部）、`LuaStateTest.globalsAndTables`、`LuaAcceptanceTest.kotlinLuaDataAndFunctionRoundTrip`。

### A4 —— Kotlin 函数桥接与多返回值

- `bind(name)`、`LuaState.function` 以及 `JFunction`/`LuaFunction` 回调会接收全部参数，并可返回一个值、`Unit`（无返回值）或通过 `luaReturn(...)` 返回多个值。
- 回调中抛出的 Kotlin 异常会变成 Lua 错误，并把原始 throwable 附加为 `LuaException.cause`。

测试：`LuaScriptTest.kotlinFunctionsReceiveAllArgumentsAndReturnResults`、`LuaScriptTest.kotlinExceptionsSurfaceAsLuaErrorsWithCause`、`LuaScriptTest.lowLevelJFunctionAndLuaFunctionBridges`、`LuaStateTest.kotlinFunctionsFromLua`、`LuaAcceptanceTest.kotlinLuaDataAndFunctionRoundTrip`、`LuaAcceptanceTest.errorRecoveryKeepsStateUsable`。

### A5 —— Java/Kotlin 互操作与代理

- 对象暴露方法、字段和 Bean 属性；类暴露构造器、静态方法和静态字段。
- 重载与构造器解析优先精确匹配；Java varargs 与基本类型数组可用；null 参数会安全地选择引用类型重载。
- Java 数组用户数据支持从 1 开始的索引、长度以及越界错误。
- `java.import`、`java.new`、`java.method`、`java.luaify`、`java.unwrap`、`java.proxy`、`java.array` 与 `java.caught` 按文档化的错误路径工作。
- Lua 表与函数可通过 `toProxy` 实现接口；Lua 表可通过 `java.proxy` 实现 Java 接口。

测试：`LuaInteropTest`（全部）、`LuaStateTest.automaticJavaObjectBinding`、`LuaStateTest.luaTableAsKotlinProxy`、`LuaStateTest.requireAndImportClass`、`LuaAcceptanceTest.javaAndKotlinInteropScenario`。

### A6 —— 模块加载

- `require` 支持 `package.preload`、`setModuleLoader` 和 `setExternalLoader`；加载器接收模块名且按状态隔离；清除加载器即禁用。
- 缺失模块会报告搜索器（searcher）详情；加载器异常会变成以该异常为 cause 的 Lua 错误；重复调用 `openLibrary("package")` 不会重复安装搜索器。

测试：`LuaModuleTest`（全部）、`LuaAcceptanceTest.moduleLoadingAndStateIsolation`、`LuaInteropTest.moduleLoaderSupportsRequire`、`LuaScriptTest.requirefPushesTheLoadedModuleOnTheStack`。

### A7 —— 协程与显式边界

- `LuaState.coroutine` 创建可让出/恢复并接收恢复参数的协程；`status` 报告 `YIELD`/`OK`。
- 恢复已死亡或已关闭的协程会抛出 `IllegalStateException`；关闭会运行挂起的 `__close` 处理函数并且是幂等的。
- 来自其他状态的协程函数会被拒绝。
- Kotlin 回调可在协程内运行，但不能跨越 JNI 让出。

测试：`LuaCoroutineTest`（全部）、`LuaLifecycleTest.coroutineCloseRunsToBeClosedHandlers`、`LuaLowLevelTest.coroutineYieldAndResume`、`LuaAcceptanceTest.coroutineAndLifecycleScenario`。

### A8 —— 底层 API、调试与内存辅助

- 受保护的元方法操作（`arith`、`concat`、`length`、`equal`、`lessThan`、字段访问、`getI`/`setI`、`callMeta`、`toLuaString`）会把错误转换为 `LuaException`，并保持稳定的栈行为；`pCall` 返回配置的结果数量。
- 加载模式、字节码 dump/strip、GC 模式、userdata/uservalue、注册表引用、raw 表/元表操作均可用，包括指针键（`rawGetP`/`rawSetP`）、upvalue（`getUpValue`/`setUpValue`）、`absIndex`/`copy`/`rotate`、`toPointer`/`toUserdata`/`pushLightUserdata`、`isLightUserdata`/`isCfunction`、`testUserdata`、`stringToNumber`、`where`、`traceback` 和 `warning`。
- `getInfo` 支持 `n`/`S`/`l`/`u`/`t`/`r` 并拒绝不支持的选项；`getLocal`/`setLocal` 与调试钩子可用；钩子异常会被丢弃；回溯包含嵌套 Lua 栈帧。

测试：`LuaLowLevelTest`（全部）、`LuaDebugTest`（全部）、`LuaAcceptanceTest.errorRecoveryKeepsStateUsable`。

### A9 —— 错误报告与恢复

- Lua 语法/运行时错误以 `LuaException` 形式出现，带有正确的 `LuaError` 类型、消息以及（适用时的）回溯。
- `LuaException.errorObject` 暴露原始 Lua 错误对象（字符串、数字以及传给 `error(...)` 的表），而 `message` 保留带回溯（traceback）的文本；持有注册表引用的句柄仅在所属状态保持打开期间有效。直接调用 `raw.error(message)` 会抛出类型为 `RUNTIME` 的 `LuaException`。
- 出错后状态仍然可用，残留的 Java throwable 会在成功的受保护调用后清除，Lua 栈高度会恢复。
- 代理对已关闭状态和缺失成员报告 `LuaException`，类型为 `LuaError.JAVA`。

测试：`LuaScriptTest.scriptErrorsCarryTypeAndMessage`、`LuaDebugTest.tracebackIncludesNestedLuaFrames`、`LuaLifecycleTest.failedOperationsRestoreStackHeight`、`LuaAcceptanceTest.errorRecoveryKeepsStateUsable`、`LuaAcceptanceTest.luaErrorsExposeStructuredErrorObject`、`LuaInteropTest.luaTableProxyDispatchesMethodsAndHandlesObjectDefaults`。

### A10 —— Android 打包与构建产物

- `assembleDebug` 与 `assembleRelease` 成功。
- release AAR 仅针对 `arm64-v8a` 与 `x86_64` 发布 `libluakt.so`，具有 `minSdkVersion="31"`、Java/Kotlin 17 字节码（class major version 61）、`proguard.txt` 中的 consumer R8 规则，以及两个原生库中 `LOAD` 对齐 `0x4000`。
- 核心依赖面只有 `kotlin-stdlib` 加 JDK/Android 运行时；不要求 `kotlin-reflect` 或协程库。

由上述构建与检查命令验证。设备级检查（在 16 KB 页大小的 Android 15+ 设备上安装、让应用经过 R8 压缩）在本仓库环境中**无法**执行，必须在消费应用中验证。

### A11 —— 静态分析与格式

- Android Lint 在 `abortOnError = true`、`warningsAsErrors = true`、`checkReleaseBuilds = true` 下不报告任何问题。
- ktlint 对照 `.editorconfig`（IntelliJ IDEA 代码风格、4 空格缩进、120 列行宽上限）不报告任何违规。
- detekt 对照 `config/detekt/detekt.yml` 不报告任何问题（公开 API 门面 `LuaState`/`LuaValue` 最多允许 35 个函数；Lua C API 栈索引 `-1`、`0`、`1`、`2`、`-2`、`-3` 不受魔法数字规则约束）。
- `./gradlew :luakt:lintDebug :luakt:ktlintCheck :luakt:detekt` 成功。

## 完成定义

1. `:luakt:testArm64Qemu` 报告全部测试通过（当前 95 个）。
2. `:luakt:assembleDebug` 与 `:luakt:assembleRelease` 成功。
3. release AAR 检查符合 A10。
4. `:luakt:lintDebug`、`:luakt:ktlintCheck` 与 `:luakt:detekt` 报告无问题（A11）。
5. 任何公开 API 或行为变更都要更新本基线、测试映射以及 `docs/` 下对应的指南（英文与中文）。

在 `luakt/src/test/kotlin/io/github/begoniahe/luakt/api/` 下新增 `*Test.kt` 类会被 `testArm64Qemu` 自动发现，无需手动注册测试。

## 本环境的已知限制

- 测试在 `qemu-user` 下的 Linux arm64 JVM 上执行，而不是在 Android 设备或模拟器上。
- 未配置原生 Windows 宿主测试；WSL arm64 路径是受支持的宿主测试路径。
- Gradle 8.14 不能在 JDK 25 上运行；调用 `gradlew` 时请使用 JDK 17–24（推荐 JDK 21）。不加载 ktlint/detekt 插件的构建在 JDK 25 上可能看似可用，但静态检查不行。
- detekt 1.23.8 会根据运行中的 JDK 推导 `--jvm-target`，并拒绝 JDK 25，因此 `:luakt:detekt` 也必须使用 JDK 17–24 运行。
- 库构建不执行 R8/DEX 压缩，因为该库以本地 Gradle 模块形式被消费；应用级 R8 验证仍由消费方负责。
