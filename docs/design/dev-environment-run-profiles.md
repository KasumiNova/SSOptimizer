# SSOptimizer 开发运行档（Run Profiles）

> 适用版本：`v0.9.3`

SSOptimizer 不再维护抽象的口头运行档名，而是通过 Gradle 任务、独立启动器参数、`ssoptimizer/work/jvm.args` 与 `ssoptimizer/work/ssoptimizer.json` 组合出 5 类标准运行模式，覆盖日常开发、正式包验证、纯原版对照、自动化回归与深度排障。

## 1. 日常开发档（`runClient` / Standalone `dev`）

- **用途**：日常编码、IDEA 断点调试、`sso-debug` 动态脚本迭代与 L2 方法体热重载。
- **启动方式**：
  ```bash
  # 方式 A：通过 Gradle（推荐，也可直接运行 genIdeaRuns 生成的 IDEA 配置）
  ./gradlew runClient

  # 附加自定义 JVM 或游戏参数
  ./gradlew runClient -Pssoptimizer.runClient.jvmArgs="-Dssoptimizer.render.diagnosticsLog=true"

  # 方式 B：直接运行暂存的 Linux dev 启动脚本
  ./gradlew stageStandaloneLinuxDev
  build/standalone/linux/dev/launch-ssoptimizer.sh --game '/你的/Starsector目录'
  ```
- **运行特征**：
  - 使用 `named` 命名空间，依赖 `work/cache/dev/` 的两层增量缓存（游戏核心层 + 单模组增量层）。
  - `runClient` 会自动开启 `-Djdk.attach.allowAttachSelf=true`、`-XX:+EnableDynamicAgentLoading`、`-Dssoptimizer.debug.enabled=true` 与 `-Dssoptimizer.dev.hotswapTransform=true`。
  - 默认读取并同步 `build/standalone/<platform>/dev/ssoptimizer/work/` 下的 `jvm.args`、`compiler-directives.json` 与 `ssoptimizer.json`。

## 2. 正式等价档（Standalone `obf`）

- **用途**：验证构建期重混淆产物（`payload.jar`、`sso-host-standalone-obf.jar`、`compiler-directives.json`）、`obf` 命名空间下的 XStream 存档兼容（`mixins.ssoptimizer.obf-save.json`）以及内置 `SSOMod` 在真实玩家环境中的表现。
- **启动方式**：
  ```bash
  # Linux 本机暂存并运行
  ./gradlew stageStandaloneLinuxObf
  build/standalone/linux/obf/launch-ssoptimizer.sh --game '/你的/Starsector目录'

  # Windows 主机暂存并运行
  gradlew.bat stageStandaloneWindowsObf
  build\standalone\windows\obf\launch-ssoptimizer.bat --game "D:\Starsector"
  ```
- **运行特征**：
  - 自动读取 `Version.class` 并匹配 `ssoptimizer/targets/<游戏版本>/`（支持 `0.98.5a-RC10` 与 `0.98a-RC8`）。
  - 运行期直接挂载原版混淆游戏 JAR 与启用模组，在类首次定义前完成 Java 25 非法标识符规范化，不携带也不加载任何映射文件。
  - 仅打包单目标时可加 `-Pstandalone.targets=windows-0985-rc10`（或 `windows-rc8`）。

## 3. 纯原版对照档（`--no-sso`）

- **用途**：等价于原先的“安全对照档”，用于快速隔离“问题来自 Java 25 / RFB / LWJGL 3 独立宿主，还是来自 SSOptimizer 优化载荷与 SSOMod”。
- **启动方式**：
  ```bash
  # Gradle runClient 模式
  ./gradlew runClient -Pssoptimizer.runClient.noSso=true

  # 独立启动脚本模式（obf 与 dev 均支持）
  build/standalone/linux/obf/launch-ssoptimizer.sh --game '/你的/Starsector目录' --no-sso
  ```
- **运行特征**：
  - 跳过挂载 `payload.jar` 与 `ssoptimizer/mods/` 中的全部 `SSOMod`，也不注册 `HybridWeaverTransformer` 和 `RenderThreadRedirectTransformer`。
  - 渲染线程分离随之关闭，独立宿主仅保留 Java 25 字节码规范化（`obf`）或重映射（`dev`）、LWJGL 3 + LWJGLY + SDL3 窗口桥接与 XStream 兼容。
  - 同时也会跳过 `GameBuildCheck` 对优化测试版的阻断检查（仅打印提示并按原版模式继续）。

## 4. 直启与自动化回归档（`--direct` / 冒烟脚本）

- **用途**：跳过启动器界面直接进入游戏，用于性能基准、存档读写往返验收与无人值守冒烟。
- **启动方式**：
  ```bash
  # 跳过启动器窗口直接进入游戏
  build/standalone/linux/obf/launch-ssoptimizer.sh --game '/你的/Starsector目录' --direct

  # 使用项目内建冒烟脚本（game 模式或 automation 模式）
  tools/smoke_test_game_launch.sh '/你的/Starsector目录' 30 game
  SSOPTIMIZER_AUTOMATION_SCENARIO=save_load_cycle \
    tools/smoke_test_game_launch.sh '/你的/Starsector目录' 90 automation
  ```
- **运行特征**：
  - `--direct`（或 JVM 属性 `-Dssoptimizer.launcher.autostart=true` / `-DlaunchDirect=true`）会直接以 `stage=game` 启动游戏进程，不进入统一进程中的启动器窗口。
  - `automation` 模式配合 `-Dssoptimizer.automation.enabled=true` 与场景参数（如 `save_load_cycle`）自动执行读档/保存并输出遥测 JSON。

## 5. 深度排障与性能分析档（Diagnostic / Trace）

- **用途**：定位字节码校验错误、渲染合批/驱动兼容异常、指定帧前/后缓冲画面、或慢帧瓶颈。
- **常用诊断属性**（写入 `ssoptimizer/work/jvm.args` 或通过 `-Pssoptimizer.runClient.jvmArgs` 传入）：

| 排查方向 | 建议添加的 JVM 参数 | 作用 |
| --- | --- | --- |
| 字节码与验证器 | `-Xverify:all` | 覆盖默认关闭的字节码校验，捕获 ASM/Mixin 帧栈或签名错误 |
| 渲染管线诊断 | `-Dssoptimizer.render.diagnosticsLog=true` | 周期输出 Flare2D 批次数、断批原因、流缓冲上传与合批比诊断日志 |
| GPU 计时日志 | `-Dssoptimizer.render.gpuTimingLog=true` | 输出异步 `GL_TIMESTAMP` 实测 GPU 渲染耗时日志 |
| 禁用持久流缓冲 | `-Dssoptimizer.render.disablePersistentBuffer=true` | 强制关闭持久映射流缓冲，改走非持久动态 VBO + 延迟合并上传用于驱动兼容对比 |
| 指定帧截帧 | `-Dssoptimizer.debug.framecapture.dir=<目录>` | 配合 `frame` / `frames` 在指定帧抓取 `GL_FRONT` / `GL_BACK` PNG 并打印 FBO/矩阵与 GL 状态 |
| 游戏内脚本调试 | `-Dssoptimizer.debug.enabled=true` | 启用 localhost HTTP RPC 与调试接口（详情见 [调试能力设计](debug-capability-design.md)） |

- 常规加载细节日志与渲染统计（`log.verbose`、`log.loadingDetail`、`log.spriteStats`、`log.bindStats`）统一在游戏内「设置 -> SSOptimizer」或 `ssoptimizer/work/ssoptimizer.json` 中热切换；完整系统属性列表见 [系统属性清单](system-properties.md)；慢帧与线程等待分析配合 JFR 录制与 `tools/profile` 使用，参见 [JFR 性能分析设计](jfr-profiler.md)。

## 6. 配置入口与优先级

日常调优与排障时的配置覆盖顺序从高到低为：

1. 启动器 JVM 外部显式传入的 `-Dssoptimizer.*` 属性（以及 `runClient` 的 `-Pssoptimizer.runClient.jvmArgs`）。
2. `ssoptimizer/work/jvm.args` 中的单行参数（Windows 可直接运行 `ssoptimizer\Config.cmd` 用记事本打开）。
3. `ssoptimizer/work/ssoptimizer.json`（也可在游戏内「设置 -> SSOptimizer」界面调整，并通过 `-Dssoptimizer.config.file=` 指定其他路径）。
4. 各功能模块的内置默认值。
