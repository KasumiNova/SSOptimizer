# SSOptimizer 调试能力设计（Debug Server / 动态脚本 / HotSwap）

> 状态：核心能力已实现并合入主线（`:modules:features:sso-debug`），包含本地 HTTP JSON-RPC 服务、L1 内存编译脚本引擎、主线程任务排空、L2 自 attach 方法体热替换与 `dev` 调试热重载类变换通道。独立 debug MCP 服务器与 Kotlin 脚本编译器按需加载保持延期，暂未实施。

## 1. 背景与目标

实机功能验收依赖重启游戏配合 `sso-automation` 场景完成，单轮验证耗时通常在分钟级。在排查运行期问题或进行 Agent 交互式调试时，需要秒级反馈循环：修改一小段诊断代码，立刻在运行中的游戏 JVM 内编译并执行，直接读取游戏状态或替换方法体。

`:modules:features:sso-debug` 在 SSOptimizer 内建了一套**默认关闭**的本地调试服务端，提供以下能力：

1. **动态脚本引擎（L1 热重载）**：通过 JDK 内置 `javax.tools.JavaCompiler` 在内存中编译 Java 源码，以独立类加载器加载并注册为命名句柄；同名重编译即替换实例，不触碰已加载的游戏类。
2. **方法体热替换（L2 HotSwap）**：经 `jdk.attach` 运行期自 attach 获取 `Instrumentation`，对已加载类执行 `redefineClasses` 替换方法体。
3. **`dev` 调试热重载变换通道**：开启 `-Dssoptimizer.dev.hotswapTransform=true` 后挂载 `HotswapClassTransformer`，在 IDEA JDWP HotSwap 或 `redefineClasses` 重定义已加载类时，重新执行 `LaunchClassLoader` 的既有字节码变换链，避免热重载绕过渲染线程分离或 ASM/Mixin。
4. **本地 HTTP JSON-RPC 2.0 接口与 Agent SKILL 文档**：面向本地调试客户端与代码 Agent，通过 `curl` 直接调用 `/rpc`，不依赖 MCP 客户端。

## 2. 环境基础与实测事实

| 事实 | 来源或实测结果 | 设计结论 |
| --- | --- | --- |
| 游戏运行在完整 Zulu Java 25 JDK 上 | 包含 `jdk.compiler`、`jdk.attach`、`jdk.httpserver` 模块 | `javax.tools` 内存编译、自 attach 与内嵌 HTTP 服务均零额外运行时依赖 |
| RFB 自定义系统类加载器下的编译器查找 | `ToolProvider.getSystemJavaCompiler()` 可能返回 `null`，因 `jdk.compiler` 服务提供者声明在 boot 模块层 | `ScriptCompiler` 优先调用 `ToolProvider.getSystemJavaCompiler()`，返回 `null` 时回退 `ServiceLoader.load(ModuleLayer.boot(), JavaCompiler.class)` |
| `jdk.attach.allowAttachSelf` 读取时机 | JDK 25 在 JVM 启动期读取该属性，运行期调用 `System.setProperty` 无效 | 必须作为 JVM 启动参数传入 `-Djdk.attach.allowAttachSelf=true`；Standalone 启动器（`GameProcess`）已默认注入该参数与 `-XX:+EnableDynamicAgentLoading`（非 `-javaagent`） |
| 主线程循环排空锚点 | `AppDriver.begin` 只执行一次，`BaseGameState.traverse` 仅在状态切换间调用，帧循环在 `traverse` 内部 | `MainThreadTasksDrainMixin` 同时注入 `BaseGameState` 与 `CombatState` 的 `traverse` 循环内两个调用点：`SoundManager.advance(FFFFFI)V`（覆盖空转分支）与 `InputState.getEvents()`（覆盖正常渲染分支） |
| 窗口失焦空转暂停 | 窗口未聚焦时游戏默认按 `idleWhileWindowNotVisible` 暂停主循环，导致 `main` 模式脚本超时 | 启用 `ssoptimizer.debug.enabled` 或 `ssoptimizer.debug.nowindowidle` 时，`GameStateNoWindowIdleMixin` 拦截 `StarfarerSettings.getBoolean("idleWhileWindowNotVisible")` 返回 `false` |
| 已有并发与序列化基础设施 | `sso-util` 提供 `VtWorkers`，`sso-core` 提供 `ServiceRegistry`，`sso-app` 已打包 Gson | HTTP 处理器与默认 `new` 模式脚本运行在虚拟线程，JSON 编解码直接复用 Gson |

## 3. 架构与当前实现

### 3.1 模块边界：`:modules:features:sso-debug`

`sso-debug` 独立于 `:modules:features:sso-automation` 维护，两者生命周期与职责完全分离：

- `sso-automation`：一次性验收与基准流程，执行完毕自动退出，保持实机验收通道纯净；
- `sso-debug`：常驻本地调试服务，默认关闭，仅在显式启用 `-Dssoptimizer.debug.enabled=true` 或 `-Dssoptimizer.dev.hotswapTransform=true` 时生效。

`sso-debug` 仅依赖 `sso-core` 与 `sso-api`（`DebugScript`、`DebugContext`），不反向依赖其他功能模块；由 `sso-app` 的 `SharedBootstrap.install(...)` 负责注册热重载字节码变换回调并调用 `DebugServerBootstrap.startIfEnabled()`。

### 3.2 配置与传输层（`DebugConfig` / `DebugServer` / `DebugRpcRouter`）

`DebugConfig` 从系统属性读取配置：

| 属性 | 默认值 | 说明 |
| --- | --- | --- |
| `ssoptimizer.debug.enabled` | `false` | 是否启动本地 HTTP 调试服务；开启时同时禁用窗口失焦空转暂停 |
| `ssoptimizer.debug.port` | `8471` | 绑定端口；占用时递增重试最多 10 个端口（`8471`–`8480`），设 `0` 时绑定临时端口；全部失败直接抛出异常 |
| `ssoptimizer.debug.outputDir` | `<user.dir>/ssoptimizer-debug-output` | 调试输出目录，用于存放 `debug-token` 与临时生成的 `hotswap-agent.jar` |
| `ssoptimizer.debug.token` | 空（自动生成 48 位随机十六进制字符串） | 自定义 Bearer 鉴权令牌 |
| `ssoptimizer.debug.nowindowidle` | `false` | 单独禁用窗口失焦空转暂停（无需启动 HTTP 服务） |
| `ssoptimizer.dev.hotswapTransform` | `false` | 开启 `dev` 调试热重载类变换器（需启动参数带 `-Djdk.attach.allowAttachSelf=true`） |

传输层实现要点：

- 使用 `com.sun.net.httpserver.HttpServer` 仅绑定回环地址 `127.0.0.1`，由 `VtWorkers::submit` 派发请求到虚拟线程处理，不占用游戏主线程或渲染线程；
- 仅暴露 `POST /rpc` 单端点（非 POST 返回 `405`），要求请求头携带 `Authorization: Bearer <token>`（未通过返回 `401`）；
- 启动后将生效的 token 写入 `<outputDir>/debug-token`，在 POSIX 文件系统上设置 `rw-------`（`0600`）权限，非 POSIX 环境记录调试日志并保留普通文件；
- `DebugRpcRouter` 实现单对象 JSON-RPC 2.0 分发（非对象 `params` 视作 `null`），标准错误码包括 `-32700`（解析失败）、`-32600`（请求非法）、`-32601`（方法不存在）、`-32603`（内部执行异常）。

### 3.3 已实现的 JSON-RPC 端点

当前 `DebugRpcRouter` 与 `ScriptRegistry` 共注册 7 个方法：

| 方法 | 参数（`params`） | 返回字段 | 说明 |
| --- | --- | --- | --- |
| `ping` | 无 | `pong`, `time` | 存活性探测与服务端毫秒时间戳 |
| `version` | 无 | `name`, `version`, `protocol` | 返回服务端名称、实现版本与协议号（`1`） |
| `debug_stats` | 无 | `drainCount`, `scripts` | 返回主线程排空计数与已注册脚本数量；`drainCount` 持续增长表明主循环活跃 |
| `script_compile` | `scriptId`, `className`, `source` | `scriptId`, `className`, `version`, `compiledAt` | 内存编译 Java 源码并注册或替换句柄，版本号自增 |
| `script_invoke` | `scriptId`, `args?`, `threadMode?` | 脚本返回值的 JSON 序列化结果 | 调用已注册脚本；`threadMode` 支持 `new`（默认）与 `main` |
| `script_list` | 无 | `[{scriptId, className, version, compiledAt}, ...]` | 列出当前已注册的全部脚本句柄 |
| `hotswap` | `className`, `source` | `className`, `redefined` | 编译源码并对已加载的目标主类执行 L2 方法体热替换 |

### 3.4 动态脚本引擎（L1 热重载）

- **内存编译**：`ScriptCompiler` 构造包含 `java.class.path` 与整条类加载器链（涵盖 `LaunchClassLoader.getSources()` 和 `URLClassLoader.getURLs()`）的编译 classpath，通过 `MemoryFileManager` 将编译产出的 `.class` 字节直接保存在内存中，并在 `try-with-resources` 中关闭 `StandardJavaFileManager` 以防 ZIP 句柄泄漏。
- **隔离加载与热重载**：`ScriptRegistry` 为每次编译创建独立的 `ScriptClassLoader`（父加载器为 `DebugContextImpl.class.getClassLoader()`），直接用 `defineClass` 定义编译产出的全部类字节，实例化实现 `github.kasuminova.ssoptimizer.api.debug.DebugScript` 的公开无参类，并存入 `ConcurrentHashMap<String, ScriptHandle>`。同名 `scriptId` 再次编译时递增版本号并替换旧句柄，旧类加载器在不再被引用后由 GC 回收。
- **脚本接口**：脚本实现 `Object invoke(DebugContext ctx, Map<String, Object> args)`。`DebugContext`（定义于 `:modules:api:sso-api`）提供三项能力：`gameClassLoader()`、`log(String)`（写入 `SSOptimizer.DebugScript` 日志器）与 `service(Class<T>)`（查询 `ServiceRegistry` 注册的跨模块服务）。游戏状态（如 `Global.getSettings()`、`Global.getCombatEngine()`、`Global.getSector()`）直接通过编译期可见的游戏类型访问。
- **执行线程模式（`ThreadMode`）**：
  - `new`（默认）：提交至 `VtWorkers` 虚拟线程执行并等待结果，不阻塞游戏主循环；适合只读采样、日志输出和无副作用查询。
  - `main`：通过 `MainThreadTasks.call(...)` 投递到主线程队列，由 `MainThreadTasksDrainMixin` 在帧循环中串行执行；用于读写游戏实体、战役状态或 UI 组件，避免并发竞态。主循环若在 10 秒内未排空队列会快速超时报错。
  - 脚本内不得自行启动新线程调用 OpenGL；调试脚本不做沙箱限制，仅限本地可信环境使用。

### 3.5 JVM 类热重载分级与 `HotswapClassTransformer` 边界

| 级别 | 能力 | 实现机制 | 当前状态 |
| --- | --- | --- | --- |
| L1 脚本类重载 | 编译源码并替换脚本句柄实例 | `ScriptCompiler` + 独立 `ScriptClassLoader` | 已实现 |
| L2 方法体 HotSwap | 替换已加载类的方法体（HotSpot 限制：不可增删成员、不可改签名、已建实例字段布局不变） | `HotswapSupport` 在 `<outputDir>/hotswap-agent.jar` 生成微型 agent JAR，通过 `VirtualMachine.attach` + `loadAgent` 获取 `Instrumentation`，再调用 `redefineClasses` | 已实现 |
| `dev` 热重载变换器 | 在 IDEA JDWP HotSwap 或 `redefineClasses` 期间重跑既有字节码变换链 | `DebugServerBootstrap.installHotswapTransformIfEnabled()` 挂载 `HotswapClassTransformer` | 已实现 |
| L3 全形态重载 | 增删方法与字段 | 需 DCEVM / JBR 等增强 JVM 运行时 | 不纳入范围 |

**与常规类加载规则的严格边界**（与仓库根 `AGENTS.md` 一致）：

1. SSOptimizer 禁止使用 `-javaagent:` 作为常规类加载变换通道；`sso-debug` 的自 attach 仅限调试会话启用，正式发行包默认完全关闭。
2. `HotswapClassTransformer.transform(...)` 在常规类加载路径（`classBeingRedefined == null`）直接返回 `null`，绝不介入常规类加载，仅在已加载类发生重定义且类加载器匹配目标 `LaunchClassLoader` 时，通过 `BytecodeTransformPipeline` 重新执行既有变换链。
3. 变换器内置前缀排除表（`java/`、`jdk/`、`sun/`、`javax/`、`org/lwjgl/`、`org/spongepowered/`、`com/llamalad7/mixinextras/`、`net/minecraft/launchwrapper/`、`com/gtnewhorizons/retrofuturabootstrap/`、`github/kasuminova/flare2d/bridge/opengl/`、`github/kasuminova/ssoptimizer/util/`、`ssoptimizer/standalone/`）与 `ThreadLocal` 重入保护，避免触发递归变换或破坏基础设施类。
4. `hotswap` RPC 仅重定义 `className` 指定的主类；若源码编译产生了额外的嵌套类或辅助类，会记录警告日志提示新辅助类不会被重定义。

### 3.6 MCP 与 Kotlin 脚本现状（延期项）

- **独立 debug MCP 服务器（未实现，保持延期）**：当前 `sso-debug` 仅提供 `/rpc` HTTP JSON-RPC 端点，不内置 `/mcp` 服务端。离线性能分析领域的 MCP stdio 服务器已由 `tools/profile`（`sso-profile mcp`，遵循 MCP `2025-11-25` 规范，提供 19 个只读分析与会话管理工具）独立实现，与游戏内实时调试服务职责分离。若未来需要为 `sso-debug` 增加 MCP 适配层，可复用 `DebugRpcRouter` 内核扩展 `POST /mcp` 与资源只读端点。
- **Kotlin 动态脚本（未实现，保持延期）**：`kotlin-compiler-embeddable` 体积约 80 MB，不适合打包进核心产物；预期保留为按需外部 JAR 扩展方案，当前仅支持 Java 脚本。

### 3.7 Agent SKILL 文档

项目级调试工作流文档位于 `.agent/skills/`，均通过 `curl` 直接访问 `/rpc`：

- `.agent/skills/workflow-ssoptimizer-script-debug/SKILL.md`：说明调试服务启用方式、token 读取、`ping`/`version`/`debug_stats`/`script_compile`/`script_invoke`/`script_list`/`hotswap` 端点用法、`threadMode` 选择准则与常见脚本配方；
- `.agent/skills/workflow-ssoptimizer-hotreload/SKILL.md`：说明 L1 与 L2 热重载的选用边界、`hotswap` RPC 调用格式、HotSpot 重定义限制清单与常见错误判读。

## 4. 实施里程碑状态

| 阶段 | 内容 | 当前状态 |
| --- | --- | --- |
| P1 骨架 | `:modules:features:sso-debug` 模块、`DebugConfig`、`DebugServer`、`DebugRpcRouter`（`ping`/`version`）、`SharedBootstrap` 装配 | 已完成 |
| P2 脚本引擎 | `ScriptCompiler`、`ScriptRegistry`、L1 重载、`ThreadMode`（`new`/`main`）、`MainThreadTasks` 与 `MainThreadTasksDrainMixin`、`GameStateNoWindowIdleMixin`、`script_compile`/`script_invoke`/`script_list`/`debug_stats` RPC | 已完成 |
| P3 Agent SKILL | `.agent/skills/workflow-ssoptimizer-script-debug/` 与 `.agent/skills/workflow-ssoptimizer-hotreload/` | 已完成 |
| P4 L2 HotSwap 与热重载变换 | `HotswapAgent`、`HotswapSupport`、`hotswap` RPC、`HotswapClassTransformer`、`BytecodeTransformPipeline`、`ssoptimizer.dev.hotswapTransform` | 已完成 |
| P5 扩展项 | `sso-debug` 独立 MCP 适配层、Kotlin 脚本编译器按需加载 | 延期未实施 |

## 5. 使用注意事项与已知限制

1. **自 attach 启动参数**：JDK 25 必须在启动参数中携带 `-Djdk.attach.allowAttachSelf=true`。使用 Standalone 启动器启动时该参数已默认注入；在非 Standalone 自定义命令行或测试环境中调用 `hotswap` 或启用 `ssoptimizer.dev.hotswapTransform` 时须显式传入。
2. **仅限本地可信调试**：服务虽仅绑定 `127.0.0.1` 并要求随机 token 鉴权，但编译执行的脚本拥有游戏进程完整权限，切勿在面向玩家的正式配置中开启。
3. **重定义与 Mixin/ASM 的关系**：开启 `ssoptimizer.dev.hotswapTransform=true` 后，IDEA JDWP HotSwap 或 `redefineClasses` 会重跑 `LaunchClassLoader` 的变换链；未开启时直接通过 `hotswap` RPC 替换已被 Mixin/ASM 改写过的类会覆盖掉既有织入字节码，因此不建议在未启用热重载变换器时直接热替换已织入的游戏热路径类。
4. **端口占用行为**：默认从 `8471` 起最多连续尝试 10 个端口（`8471`–`8480`）；全部被占用时启动直接报错并回滚服务状态，不做静默跳过。
