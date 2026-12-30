# SSOptimizer 系统属性清单

本文档盘点 SSOptimizer 当前仓库实际读取与写入的全部 JVM 系统属性（`-Dssoptimizer.*` 及关键宿主/原版属性），涵盖 `modules/` 与 `mods/` 各模块，供启动排障、自动化脚本与后续维护核对。

> **架构变化说明**：当前项目已全面迁移至 Standalone 独立启动器与多模块 Gradle 架构，绝大多数面向玩家和日常调优的功能开关（渲染、战斗、战役、加载、字体、输入法、存档、性能分析、诊断日志，共 74 项）已统一收归至 `ssoptimizer.json`（由 `SsoConfig` 与 `SsoConfigSchema` 管理，当前 `schemaVersion = 6`，支持游戏内设置面板修改及热生效/重启生效）。JVM 系统属性现在仅保留**配置文件定位、目录覆盖、渲染/调试诊断、自动化与基准测试、Standalone 启动器与宿主进程通信**等运行前或开发排障选项。

## 默认值与传递约定

| 读取方式 | 未设置时行为 |
| --- | --- |
| `Boolean.getBoolean(key)` | `false` |
| `Boolean.parseBoolean(System.getProperty(key, "true"))` | `true` |
| `Boolean.parseBoolean(System.getProperty(key, "false"))` | `false` |
| `System.getProperty(key, "x")` | `"x"` |
| `System.getProperty(key)` | `null`（通常自动探测或使用默认路径） |
| `Integer.getInteger(key, n)` / `Integer.parseInt(...)` | 默认整数 `n`（非法值按各读取点处理，详见对应条目） |

Standalone 启动器转发规则（`modules/platform/sso-standalone/.../JvmSettings.java` 与 `GameProcess.java`）：启动器会把当前进程中满足 `ssoptimizer.*` 前缀、且不属于 `ssoptimizer.standalone.*` 与 `ssoptimizer.native.path*` 的系统属性自动传递到游戏子进程。

---

## 1. 核心配置、限帧与原生库（`sso-core`）

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.config.file` | String | 当前工作目录 `ssoptimizer.json`（Standalone 默认注入 `<work>/ssoptimizer.json`） | `SsoConfig` 静态初始化 | 指定统一配置文件路径；显式指定且文件不存在时自动写出默认配置 | `modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/common/config/SsoConfig.java` |
| `ssoptimizer.framePacer.enabled` | boolean | `true` | `FramePacer` 静态初始化 | 启用高精度软件限帧与 VSync 失效自动切换；设 `false` 停用 `FramePacer` 并保持原版限帧行为 | `modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/common/frame/FramePacer.java` |
| `ssoptimizer.native.path.<module>` | String | `null`（回退 `<modsDir>/ssoptimizer/native/<平台>/libssoptimizer_<module>.<ext>`） | 各原生模块按需加载 | 覆盖指定原生模块的动态库路径（`<module>` 为 `render`、`loading`、`texcompress`、`font`、`ime`）；Standalone 启动器自动为这 5 个模块注入路径 | `modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/common/runtime/NativeLibraryResolver.java`、`modules/platform/sso-standalone/src/main/java/ssoptimizer/standalone/launch/PlatformFiles.java` |
| `ssoptimizer.native.path` | String | `null` | `render` 原生库加载 | 仅对 `render` 模块生效，作为 `ssoptimizer.native.path.render` 未设置时的通用路径覆盖 | `modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/common/runtime/NativeLibraryResolver.java` |

---

## 2. 渲染桥接与诊断（`flare2d-glbridge`）

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.render.disablePersistentBuffer` | boolean | `false` | `BridgeSupport` 静态初始化 | 禁用持久映射环形流缓冲（`ARB_buffer_storage`），改用常规流缓冲上传，用于排查特定驱动兼容性 | `modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/BridgeSupport.java` |
| `ssoptimizer.render.diagnosticsLog` | boolean | `false` | `RenderQueueImpl` 静态初始化 | 开启渲染队列周期性合批中断与管线诊断日志输出 | `modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/queue/RenderQueueImpl.java` |
| `ssoptimizer.render.gpuTimingLog` | boolean | `false` | `RenderQueueImpl` 静态初始化 | 与 `ssoptimizer.render.diagnosticsLog` 任一为 `true` 时即开启渲染诊断与 GPU 计时日志 | `modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/queue/RenderQueueImpl.java` |

---

## 3. 字体、压缩纹理与脚本目录（`sso-font`、`sso-loading`）

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.font.ttf.dir` | String | `<modsDir>/ssoptimizer/fonts`（Standalone 默认注入 `<home>/fonts`） | 解析 TTF 字体目录时 | 覆盖自定义 TTF 字体文件目录 | `modules/features/sso-font/src/main/java/github/kasuminova/ssoptimizer/common/font/OriginalGameFontOverrides.java` |
| `ssoptimizer.bctexcache.dir` | String | `<modsDir>/ssoptimizer/cache/textures-bc`（Standalone 默认注入 `<cache>/textures-bc`） | 读写 BC 压缩纹理缓存时 | 覆盖 BC 压缩纹理（SSOBC + Zstd）缓存根目录，其下仍按 `<formatTag>/v1` 分层 | `modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/compress/CompressedTextureCache.java` |
| `ssoptimizer.scriptcache.dir` | String | `<modsDir>/ssoptimizer/cache/scripts/janino/v2-rt`（Standalone 默认注入 `<cache>/scripts/janino`） | 读写 Janino 脚本缓存时 | 覆盖 Janino 模组脚本字节码磁盘缓存目录 | `modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/spec/JaninoScriptCompilerCoordinator.java` |
| `ssoptimizer.janino.lwjgl2.jars` | String | `null`（自动读取 `<ssoptimizer.standalone.game>/starsector-core/` 或当前目录下的 `lwjgl.jar` 与 `lwjgl_util.jar`） | 首次编译脚本解析 LWJGL 2 元数据时 | 指定 Janino 编译期用于提供原版 LWJGL 2 类元数据的 JAR 列表（以 `File.pathSeparator` 分隔），仅解析 `.class` 不加载到 JVM | `modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/spec/Lwjgl2ClassArchive.java` |

> 注：`GameProcess` 在默认目录映射中仍向子进程注入 `ssoptimizer.fontcache.dir=<cache>/fonts`，但旧版静态 BMFont 磁盘缓存类 `FontPackCache` 已随 TTF 动态字形图集化移除，当前游戏运行期不再读取该属性。

---

## 4. 调试服务与热重载（`sso-debug`）

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.debug.enabled` | boolean | `false` | 启动期装配（`SharedBootstrap`）与 Mixin 初始化 | 启用本地 HTTP JSON-RPC 调试服务（`127.0.0.1`），同时禁用窗口失焦空转暂停 | `modules/features/sso-debug/src/main/java/github/kasuminova/ssoptimizer/common/debug/DebugConfig.java`、`mixin/debug/GameStateNoWindowIdleMixin.java` |
| `ssoptimizer.debug.port` | int | `8471` | 启动期（服务启动时） | 调试服务监听端口；被占用时递增尝试最多 10 个端口（`8471`–`8480`），设 `0` 绑定临时端口 | `modules/features/sso-debug/src/main/java/github/kasuminova/ssoptimizer/common/debug/DebugConfig.java`、`DebugServer.java` |
| `ssoptimizer.debug.outputDir` | String | `<user.dir>/ssoptimizer-debug-output` | 启动期（服务启动或 HotSwap 时） | 调试输出目录，用于保存 `debug-token`（POSIX `0600`）与临时生成的 `hotswap-agent.jar` | `modules/features/sso-debug/src/main/java/github/kasuminova/ssoptimizer/common/debug/DebugConfig.java` |
| `ssoptimizer.debug.token` | String | `""`（随机生成 48 位十六进制令牌） | 启动期（服务启动时） | 显式指定 Bearer 鉴权令牌 | `modules/features/sso-debug/src/main/java/github/kasuminova/ssoptimizer/common/debug/DebugConfig.java`、`DebugServer.java` |
| `ssoptimizer.debug.nowindowidle` | boolean | `false` | `GameStateNoWindowIdleMixin` 类初始化 | 单独禁止窗口失焦时暂停主循环（拦截 `idleWhileWindowNotVisible` 返回 `false`），无需启动 HTTP 服务 | `modules/features/sso-debug/src/main/java/github/kasuminova/ssoptimizer/mixin/debug/GameStateNoWindowIdleMixin.java` |
| `ssoptimizer.dev.hotswapTransform` | boolean | `false` | 启动期装配（`SharedBootstrap`） | 挂载 `HotswapClassTransformer`，在 IDEA JDWP HotSwap 或 `redefineClasses` 期间重跑 `LaunchClassLoader` 既有变换链（不介入常规类加载，要求启动参数带 `-Djdk.attach.allowAttachSelf=true`） | `modules/features/sso-debug/src/main/java/github/kasuminova/ssoptimizer/common/debug/DebugServerBootstrap.java` |

---

## 5. 自动化、基准测试、抓帧诊断与启动直启（`sso-automation`）

### 5.1 自动化场景与存读档循环

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.automation.enabled` | boolean | `false` | 标题界面帧循环与启动器兼容检查 | 启用游戏内自动化驱动；同时抑制启动器不兼容提示弹窗 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/automation/AutomationConfig.java`、`sso-standalone/.../GameBuildCheck.java` |
| `ssoptimizer.automation.scenario` | String | `""` | 标题界面帧循环 | 指定自动化场景 ID（例如 `save_load_cycle`） | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/automation/AutomationConfig.java`、`mixin/automation/TitleScreenAutomationMixin.java` |
| `ssoptimizer.automation.outputDir` | String | `<user.dir>/ssoptimizer-automation-output` | 写出自动化遥测或产物时 | 自动化输出目录（如 `saveload-telemetry.json`） | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/automation/AutomationConfig.java` |
| `ssoptimizer.automation.saveload.saveDir` | String | `""`（`save_load_cycle` 必填） | 触发 `save_load_cycle` 时 | 目标存档目录名（相对 `<user.dir>/saves/`）或绝对路径；为空时抛出异常 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/automation/SaveLoadCycleDriver.java` |
| `ssoptimizer.automation.saveload.settleFrames` | int | `30` | 触发 `save_load_cycle` 时 | 标题界面等待稳定的帧数，达到后开始读档 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/automation/SaveLoadCycleDriver.java` |
| `ssoptimizer.automation.saveload.saveAfterLoad` | boolean | `true` | 读档完成后 | 读档成功后是否立即执行一次完整保存并记录 `saveMs`（成功退出码 `0`，保存失败退出码 `3`） | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/automation/SaveLoadCycleDriver.java` |

### 5.2 自动基准测试（`BenchmarkConfig`）

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.bench.enabled` | boolean | `false` | 基准驱动初始化 | 启用自动战斗/启动基准模式 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |
| `ssoptimizer.bench.mission` | String | `"gl_benchmark"` | 基准驱动初始化 | 指定要自动运行的战斗任务（Mission）ID | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |
| `ssoptimizer.bench.durationSec` | int | `90` | 基准驱动初始化 | 正式采样时长（秒） | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |
| `ssoptimizer.bench.warmupSec` | int | `20` | 基准驱动初始化 | 采样前预热时长（秒） | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |
| `ssoptimizer.bench.screenshotIntervalSec` | int | `15` | 基准驱动初始化 | 周期性截图间隔（秒） | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |
| `ssoptimizer.bench.profiler.enabled` | boolean | `true` | 基准驱动初始化 | 是否同时启用 `BenchmarkProfiler`（async-profiler）采集 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |
| `ssoptimizer.bench.profiler.event` | String | `"wall"` | 基准驱动初始化 | 基准采集的 async-profiler 事件类型 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |
| `ssoptimizer.bench.outputDir` | String | `<user.dir>/ssoptimizer-bench-output` | 基准驱动初始化 | 基准报告、截图与 JFR 输出目录 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |
| `ssoptimizer.bench.exit` | boolean | `true` | 基准结束时 | 基准跑完后是否自动退出游戏进程 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |
| `ssoptimizer.bench.startupOnly` | boolean | `false` | 基准驱动初始化 | 仅测量冷启动耗时，进入标题界面后即输出并结束 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/BenchmarkConfig.java` |

### 5.3 指定帧抓取诊断（`DebugFrameCapture`）

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.debug.framecapture.dir` | String | `null`（未设置即停用） | `DebugFrameCapture` 类初始化 | 指定帧抓取 PNG 输出目录；启用后在指定帧号抓取 `GL_FRONT` 与 `GL_BACK` 帧缓冲并记录 GL 状态与错误 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/DebugFrameCapture.java` |
| `ssoptimizer.debug.framecapture.frame` | int | `600` | `DebugFrameCapture` 类初始化 | 单个抓帧目标帧号（未设置 `frames` 列表时生效） | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/DebugFrameCapture.java` |
| `ssoptimizer.debug.framecapture.frames` | String | `null` | `DebugFrameCapture` 类初始化 | 逗号分隔的多个目标帧号列表（如 `"120,300,600"`），设置后覆盖 `frame` | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/bench/DebugFrameCapture.java` |

### 5.4 启动器自动直启（`LauncherDirectStarter`）

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.launcher.autostart` | boolean | `false` | 启动器入口与 `StarfarerLauncher` 启动阶段 | 跳过启动器界面直接进入游戏（Standalone `Main` 同时将其视为 `--direct`） | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/launcher/LauncherDirectStarter.java`、`sso-standalone/.../Main.java` |
| `ssoptimizer.launcher.autostart.res` | String | `null`（回退 `startRes`） | `tryDirectStart` | 直启分辨率，格式 `WxH` | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/launcher/LauncherDirectStarter.java` |
| `ssoptimizer.launcher.autostart.fullscreen` | boolean | `false`（优先读 `startFS`） | `tryDirectStart` | 直启全屏开关 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/launcher/LauncherDirectStarter.java` |
| `ssoptimizer.launcher.autostart.sound` | boolean | `true`（优先读 `startSound`） | `tryDirectStart` | 直启声音开关 | `modules/features/sso-automation/src/main/java/github/kasuminova/ssoptimizer/common/launcher/LauncherDirectStarter.java` |

---

## 6. Standalone 启动器、SDL 窗口与宿主属性（`sso-standalone`、`sso-host-standalone`）

### 6.1 启动器控制属性

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.disabled` | boolean | `false` | `Main.run` | 设为 `true` 时禁用 SSOptimizer（等价命令行 `--no-sso`） | `modules/platform/sso-standalone/src/main/java/ssoptimizer/standalone/launch/Main.java` |
| `ssoptimizer.launcher.noDialog` | boolean | `false` | 兼容检查失败时 | 禁止弹出桌面不兼容警告对话框，仅写控制台与诊断日志 | `modules/platform/sso-standalone/src/main/java/ssoptimizer/standalone/launch/GameBuildCheck.java` |
| `ssoptimizer.benchmark.enabled` | boolean | `false` | 兼容检查失败时 | 仅用于 `GameBuildCheck` 判定无头基准场景以抑制交互弹窗（游戏内基准主开关为 `ssoptimizer.bench.enabled`） | `modules/platform/sso-standalone/src/main/java/ssoptimizer/standalone/launch/GameBuildCheck.java` |
| `ssoptimizer.version` | String | JAR Manifest 实现版本 | `LaunchFiles.prepare` | 覆盖写入启动计划文件的 SSOptimizer 版本号 | `modules/platform/sso-standalone/src/main/java/ssoptimizer/standalone/launch/LaunchFiles.java` |

### 6.2 SDL3 窗口配置属性（`SdlWindowSpec`）

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.window.width` | int | `1280`（须正整数） | 创建 SDL 窗口时 | 初始窗口宽度（像素）；从统一启动器交接至游戏阶段时由 `GameProcess` 自动覆写 | `modules/platform/sso-host-standalone/src/main/java/ssoptimizer/standalone/host/SdlWindowSpec.java` |
| `ssoptimizer.window.height` | int | `720`（须正整数） | 创建 SDL 窗口时 | 初始窗口高度（像素） | `modules/platform/sso-host-standalone/src/main/java/ssoptimizer/standalone/host/SdlWindowSpec.java` |
| `ssoptimizer.window.fullscreen` | boolean | `false` | 创建 SDL 窗口时 | 是否全屏启动 | `modules/platform/sso-host-standalone/src/main/java/ssoptimizer/standalone/host/SdlWindowSpec.java` |
| `ssoptimizer.window.aaSamples` | int | `0`（须非负整数） | 创建 SDL 窗口时 | MSAA 抗锯齿采样数 | `modules/platform/sso-host-standalone/src/main/java/ssoptimizer/standalone/host/SdlWindowSpec.java` |
| `ssoptimizer.window.undecorated` | boolean | `false` | 创建 SDL 窗口时 | 是否无边框窗口（同时兼容 `org.lwjgl.opengl.Window.undecorated`） | `modules/platform/sso-host-standalone/src/main/java/ssoptimizer/standalone/host/SdlWindowSpec.java` |
| `ssoptimizer.sdl.videoDriver` | String | `null`（`""` 或 `"auto"` 表示自动） | 创建 SDL 窗口前 | 显式指定 SDL3 视频驱动（如 `wayland`、`x11`、`windows`） | `modules/platform/sso-host-standalone/src/main/java/ssoptimizer/standalone/host/SdlWindowSpec.java` |

> 注：`GameProcess.applyHandoffProperties` 在进程交接时还会设置 `ssoptimizer.window.screenScale`，当前宿主侧未主动读取该属性。

### 6.3 启动器与宿主内部属性（自动注入，勿手工篡改）

| 属性 | 写入方 | 读取方 | 作用 |
| --- | --- | --- | --- |
| `ssoptimizer.standalone.game` | `GameProcess` | `StandaloneTweaker`、`Lwjgl2ClassArchive` | 游戏安装根目录路径 |
| `ssoptimizer.standalone.home` | `GameProcess` | `StandaloneTweaker`、`FlavorHost`（`dev`） | Standalone 宿主根目录路径 |
| `ssoptimizer.standalone.plan` | `GameProcess` | `LaunchPlan` | 本次启动生成的计划属性文件路径 |
| `ssoptimizer.standalone.stage` | `GameProcess` | `StandaloneStage` | 当前运行阶段（`unified` 或 `game`） |
| `ssoptimizer.standalone.handoff` | `GameProcess` | `StandaloneStage` | 启动器与游戏进程之间的交接文件路径 |
| `ssoptimizer.standalone.namespace` | `FlavorHost`（`dev` / `obf`） | `TerrainTileCompressionHelper` 等 | 标记当前运行命名空间（`dev` 或 `obf`）；`obf` 模式下自动禁用地形 Zstd 写入以保持与原版存档互通 |
| `ssoptimizer.standalone.profile` | `StandaloneTweaker` | 诊断与宿主内部 | 标记当前游戏构建 profile（来自 `LaunchPlan.profile`） |

### 6.4 关键非 `ssoptimizer.*` 宿主与原版属性

| 属性 | 注入/读取方 | 作用 |
| --- | --- | --- |
| `launchDirect` / `startRes` / `startFS` / `startSound` | `Main`、`GameProcess`、`LauncherDirectStarter` | Starsector 原版直启开关、分辨率、全屏与声音参数 |
| `com.fs.starfarer.settings.paths.{saves,screenshots,mods,logs}` | `GameProcess` 注入；`NativeLibraryResolver`、`OriginalGameFontOverrides`、`CompressedTextureCache`、`JaninoScriptCompilerCoordinator`、`EffectiveScreenScale`、`CaseInsensitiveResourceFallback`、`TextureManagementReport` 读取 | 游戏目录路径；各项默认目录和缓存路径均以此为准 |
| `jdk.attach.allowAttachSelf` | `GameProcess` 默认注入 `true`；`HotswapSupport`、`DebugServerBootstrap` 检查 | 允许运行期通过 `jdk.attach` 附加自身进程（仅在 JVM 启动期生效） |
| `sun.java2d.uiScale` | `EffectiveScreenScale` 读取 | 桌面高 DPI 缩放倍率参考值 |
| `org.lwjgl.opengl.Window.undecorated` | `SdlWindowBridge` 读取 | 原版 LWJGL 2 无边框窗口属性兼容 |
| `mixin.service` | `StandaloneTweaker` 在启用 SSOMod Mixin 且未设置时写入 | 指定 `SsoMixinService` 供沙盒模组 Mixin 使用 |

---

## 7. SSOMod 扩展与离线基准工具

### 7.1 `mods/sso-graphicslib`

| 属性 | 类型 | 默认值 | 生效时机 | 作用 | 读取位置 |
| --- | --- | --- | --- | --- | --- |
| `ssoptimizer.glib.disableBindless` | boolean | `false` | `DirectMrtRenderer` 初始化 Bindless 管线时 | 设为 `true` 时禁用 `ARB_bindless_texture` 路径，回退多槽位 Instanced 管线 | `mods/sso-graphicslib/src/main/java/github/kasuminova/ssoglib/render/direct/DirectMrtRenderer.java` |
| `ssoptimizer.glib.bindless` | String | `null` | `DirectMrtRenderer` 初始化 Bindless 管线时 | 设为 `"false"`（不区分大小写）时同样禁用 Bindless 路径 | `mods/sso-graphicslib/src/main/java/github/kasuminova/ssoglib/render/direct/DirectMrtRenderer.java` |

### 7.2 离线存档基准工具（`sso-save` `saveBench` 源集，不进入游戏运行期）

仅在运行 `modules/features/sso-save/src/saveBench/java/.../SaveBenchMain.java` 离线读档/写档基准时读取：`sso.savebench.gameDir`、`sso.savebench.saveDir`、`sso.savebench.mode`（默认 `roundtrip`）、`sso.savebench.profile`（默认 `true`）、`sso.savebench.profile.event`（默认 `cpu`）、`sso.savebench.outputDir`。

---

## 8. 已迁移至 `ssoptimizer.json` 或彻底移除的历史属性

### 8.1 已迁移至 `ssoptimizer.json`（`SsoConfigSchema`）

下列历史系统属性在当前源码中已不再读取，传入将被忽略；请改为在游戏内设置面板或 `ssoptimizer.json` 的 `values` 对象中修改对应配置项：

| 历史系统属性 | 对应 `ssoptimizer.json` 配置项 |
| --- | --- |
| `ssoptimizer.font.ttf.enable` | `font.ttfEnable` |
| `ssoptimizer.font.rasterizer` | `font.rasterizer` |
| `ssoptimizer.font.hint` | `font.hinting` |
| `ssoptimizer.texcompress.enable` | `loading.texCompress`（默认改为 `false`） |
| `ssoptimizer.texcompress.format` | `loading.texCompressFormat` |
| `ssoptimizer.texcompress.quality` | `loading.texCompressQuality` |
| `ssoptimizer.texcompress.bc1ForOpaque` | `loading.texCompressBc1Opaque` |
| `ssoptimizer.disable.lazytextureupload` | `loading.lazyTexture`（布尔语义取反） |
| `ssoptimizer.disable.parallelsoundload` | `loading.parallelSound`（布尔语义取反） |
| `ssoptimizer.disable.scriptcache` | `loading.scriptCache`（布尔语义取反） |
| `ssoptimizer.disable.scriptprewarm` | `loading.deferredScriptLoading`（布尔语义取反） |
| `ssoptimizer.atlas.shipweapon` | `render.weaponAtlas` |
| `ssoptimizer.render.shipengine.enable` | `render.shipEngineBatch` |
| `ssoptimizer.render.warroomtasks.enable` | `render.warroomTasks` |
| `ssoptimizer.render.spritebatch.enable` | `render.spriteInstanced` |
| `ssoptimizer.render.spritebatch.stats` | `log.spriteStats` |
| `ssoptimizer.render.shield.enable` | `render.shieldOpt` |
| `ssoptimizer.render.shipmasktess.enable` | `render.shipMaskTess` |
| `ssoptimizer.render.contrail.lod` | `render.contrailLod` |
| `ssoptimizer.render.contrail.maxpoints` | `render.contrailMaxPoints` |
| `ssoptimizer.workers.threads` | `runtime.workerThreads` |
| `ssoptimizer.campaign.combatPairing` | `campaign.combatPairing` |
| `ssoptimizer.campaign.tacticalPrefilter` | `campaign.tacticalPrefilter` |
| `ssoptimizer.collisionGridBvh` | `combat.collisionBvh` |
| `ssoptimizer.econ.advance.interval` | `campaign.marketAdvanceInterval` |
| `ssoptimizer.ime.enable` | `ime.enable` |
| `ssoptimizer.ime.backend` | `ime.backend`（枚举值更新为 `auto` / `fcitx5` / `sdl` / `none`） |
| `ssoptimizer.disable.txw2.queuedwriter` | `save.queuedXmlWriter`（布尔语义取反） |
| `ssoptimizer.disable.save.terrain.zstd` | `save.terrainZstd`（布尔语义取反） |
| `ssoptimizer.save.progress.fps` | `save.progressFps` |
| `ssoptimizer.logging.vanilla.level` | `log.loadingDetail`（完整加载日志开关）与 `log.verbose`（调试日志开关） |

### 8.2 已彻底移除的属性

以下历史属性已随旧管线、旧架构或参数固定化从源码中完全删除，传入不再产生任何效果：

| 类别 | 已移除属性 | 移除原因 |
| --- | --- | --- |
| 旧引擎级 `disable.*` 门控 | `ssoptimizer.disable.launcherdirectstart`、`ssoptimizer.disable.textureloader`、`ssoptimizer.disable.linuxdisplayime`、`ssoptimizer.disable.linuxkeyboardime`、`ssoptimizer.disable.windowsdisplayime`、`ssoptimizer.disable.tooltiptextfieldime`、`ssoptimizer.disable.settingstextfieldime`、`ssoptimizer.disable.textfieldimplime`、`ssoptimizer.disable.originalfontstream`、`ssoptimizer.disable.caseinsensitiveresource`、`ssoptimizer.disable.astdautomation`、`ssoptimizer.disable.dcr`、`ssoptimizer.disable.fontcache`、`ssoptimizer.disable.texturecache`、`ssoptimizer.disable.texturecache.warmup`、`ssoptimizer.disable.npot`、`ssoptimizer.disable.nativepngdecoder`、`ssoptimizer.disable.parallelpreload`、`ssoptimizer.disable.xstream.fastfieldaccess`、`ssoptimizer.disable.save.progress.overlay` | 旧 NanoForge coremod 时代按处理器逐项关闭的开关随架构重构、`SsoConfig` 统一化或旧管线清理移除 |
| 旧字体与图集调试 | `ssoptimizer.font.ttf.debug`、`ssoptimizer.font.export`、`ssoptimizer.font.export.dir`、`ssoptimizer.font.screenscale.override`、`ssoptimizer.font.forceautohint`、`ssoptimizer.fontcache.dir`（运行期不再读）、`ssoptimizer.font.atlas.pageSize`、`ssoptimizer.font.atlas.maxPages`、`ssoptimizer.font.atlas.debug`、`ssoptimizer.font.stroke.synthesize` | TTF 动态字形图集与新排版参数统一由 `SsoConfig` 与内部常量管理 |
| 旧纹理、加载与音频微调 | `ssoptimizer.texturecache.dir`、`ssoptimizer.texturecache.memory.maxbytes`、`ssoptimizer.force.npot`、`ssoptimizer.texcompress.highQualityPaths`、`ssoptimizer.texcompress.excludePaths`、`ssoptimizer.texcompress.mode`、`ssoptimizer.texcompress.hotreload`、`ssoptimizer.texcompress.deferredPrepass`、`ssoptimizer.bctexcache.memory.maxbytes`、`ssoptimizer.lazytextureupload.{minimalstartup,minbytes,trackminbytes,idleunloadmillis,previewprotectmillis,sweepintervalmillis}`、`ssoptimizer.texturecomposition.{reportintervalmillis,reportfile}`、`ssoptimizer.texturemanager.logintervalmillis`、`ssoptimizer.atlas.shipweapon.dumpdir`、`ssoptimizer.texture.tracepath`、`ssoptimizer.loading.{workerClass,parallelism}`、`ssoptimizer.soundload.{parallelism,cache.maxbytes}`、`ssoptimizer.scriptcompile.parallelism` | 加载、纹理压缩、驻留与音频预读策略已固化或迁移至 `SsoConfig`（如 `loading.texCompressThreads`、`loading.specPrefetchMb`、`log.bindStats`） |
| 旧渲染与渲染队列微调 | `ssoptimizer.render.allowFinish`、`ssoptimizer.render.shipengine.{mode,stats}`、`ssoptimizer.render.shield.algo`、`ssoptimizer.render.contrail.lod.margin`、`ssoptimizer.textdiagnostics.{enable,logintervalmillis}`、`ssoptimizer.renderthread.{glErrorProbe,stallPolicy}`、`ssoptimizer.render.deferredGlEnd`、`ssoptimizer.render.deferredGlEnd.thresholdBytes`、`ssoptimizer.render.streamMatrixOps` | 已随 Flare2D 统一渲染底座与常驻流式编码重构移除或固化为默认行为 |
| 旧存档、自动化、IME、日志与线程 | `ssoptimizer.txw2.queuedwriter.{queuecapacity,batchsize}`、`ssoptimizer.save.referenceid.cache.max`、`ssoptimizer.save.modloadtiming`、`ssoptimizer.automation.requireScreenshotFile`、`ssoptimizer.ime.diagnostics`、`ssoptimizer.logging.lunalib.level`、`ssoptimizer.deobf.full`、`ssoptimizer.remappedclasspath.exportdir`、`ssoptimizer.ai.parallel.threads`、`ssoptimizer.econ.advance.parallel`、`ssoptimizer.econ.advance.parallel.threads` | 已随 javaagent 通道清理、共享工作池统合、存档参数固化与自动化精简移除 |
