<div align="center">
  <img src="docs/assets/logo.png" alt="SSOptimizer Logo" width="128" height="128" />
  <h1>SSOptimizer</h1>
</div>

SSOptimizer 是面向 Starsector 0.98a-RC8 的独立启动器与性能优化项目。项目基于 Java 25、RetroFuturaBootstrap（LaunchWrapper）以及 Mixin / ASM 在运行期改写游戏引擎与资源加载链路，并结合 C++20 原生库处理图形合批、图像解码、纹理压缩、字体光栅化与系统输入法。

SSOptimizer 以独立目录（`ssoptimizer/`）运行，直接读取已有游戏安装中的核心 JAR、资源、模组与存档，不修改游戏原始文件，也不向 `mods/` 写入额外目录或符号链接。

## 功能概览

### 渲染管线 (`sso-render`)
- **渲染线程分离与 LWJGL Bridge**：将主线程逻辑推进与 OpenGL 上下文提交解耦，通过持久化映射缓冲与命令队列降低主线程绘制等待。
- **几何与图元合批**：提供 Sprite 实例化合批、舰船引擎尾焰与光晕合批、护盾弧面绘制优化、战术界面命令连线合批，以及舰船轮廓遮罩的耳切三角化缓存。
- **纹理大图集与尾迹优化**：支持将舰船与武器贴图打包至 `ShipWeaponAtlas` 以减少纹理切换；提供大地图舰队尾迹视距分级（LOD）与战斗尾迹并行更新。

### 加载、显存与脚本 (`sso-loading`)
- **全局资源索引与异步预读**：建立合并的资源路径路由表（`ResourceIndex`）并在启动期按内存预算异步预读 `data/` 配置文件，减少重复文件系统探测。
- **纹理与音频管线**：通过原生 `libpng` 解码 PNG 并写入磁盘转换缓存；支持贴图按需驻留与懒加载、可选后台 BC1 / BC3 / BC7 显存压缩；使用原生 `stb_vorbis` 后台并行解码 OGG 音频。
- **脚本加载与沙盒**：缓存 Janino 动态编译生成的脚本字节码；启动期优先加载全局插件与模组入口类，其余普通脚本转入低优先级后台预热；提供可配置的模组 JAR 安全沙盒（默认开启），将模组 JAR 类纳入原版 `ScriptClassLoader` 的反射与文件访问检查。

### 战斗、战役与内存 (`sso-combat` / `sso-campaign`)
- **战斗并行计算与碰撞加速**：在共享帧内线程池中并行推进舰船战斗 AI 与武器组自动开火；使用扁平 BVH 加速弹幕与舰群碰撞查询；附带战斗数值 NaN 防护。
- **战役逻辑与内存占用**：使用空间格网裁剪星系内舰队交战配对；支持合并市场经济推进帧间隔；针对 `MutableStat` / `StatBonus` 替换紧凑映射实现以降低高舰队密度存档的堆内存占用；拦截游戏与模组主动触发的 `System.gc()`，避免 ZGC 下的同步停顿。

### 字体与输入法 (`sso-font` / `sso-ime`)
- **TrueType 动态字形图集**：使用 FreeType 原生光栅化替代原版位图字体，支持中文回退与基于内容指纹的磁盘字形缓存。
- **系统输入法集成**：通过原生桥接支持 Linux XIM 与 Windows IMM32，在游戏输入框内直接输入中文。

### 存读档 (`sso-save`)
- **XStream 读写与异步输出**：优化存档序列化热路径，使用后台队列异步写出存档 XML 并提供低开销进度条刷新。
- **地形瓦片格式**：`obf` 发行模式默认保持原版 Deflater 格式，保证存档可回到原版游戏读取；`dev` 调试环境可选 Zstd 地形瓦片压缩。

### 配置、性能分析与调试 (`sso-core` / `sso-automation` / `sso-debug`)
- **统一配置体系**：所有功能开关集中声明于 `SsoConfigSchema`，持久化在 `ssoptimizer/work/ssoptimizer.json`，并注入游戏内「设置 -> SSOptimizer」面板（区分常规与高级选项，标注热生效或需重启）。
- **内置性能分析器**支持手动录制，以及按启动、战役、战斗和存读档阶段自动录制。默认使用标准 Zstd 6 保存为 `.jfr.zst`。将录制拖入 [SSO Profiler](https://kasuminova.github.io/SSOptimizer/profile/) 即可在浏览器本地分析，也可以从「录制详情」导出原始 `.jfr`。
  - 「报告压缩方式」可选不压缩或手动启用实验性重排格式 `.ssojfr`。参见[录制格式与导出](tools/profile/README.md#录制格式与导出)。
  - 仅记录事件模式关闭周期性抓栈，可配合帧分析查看帧耗时、等待汇总和渲染提交。参见[本机采集开销实测](tools/profile/docs/sampling-precision.md)。
  - Linux 和 macOS 的标准模式通过 async-profiler 采集 CPU 与 Wall 调用栈，由 JDK JFR 同步记录 JVM 等待、GC 与游戏帧事件。高级模式支持分配、存活对象、锁竞争、原生内存与方法追踪。Linux 还可在 perf 权限允许时使用高频 CPU 和硬件计数器。
  - Windows 使用 JDK JFR，支持标准分析、轻量执行、Java 分配与 Java 锁竞争。标准模式记录执行栈及超过阈值的等待事件，无法提供逐线程 Wall 采样或完整的原生调用栈。
- **自动化与调试能力**：`sso-automation` 提供自动化启动、存档循环、帧捕获与基准钩子；`sso-debug` 默认关闭，在显式开启 `-Dssoptimizer.debug.enabled=true` 时提供本机 HTTP RPC、动态 Java 脚本编译执行及调试期热重载变换。

## 架构预览

### 模块结构

仓库采用 Gradle 多模块四层布局，配合自维护构建插件（`build-logic/`）与离线工具（`tools/`）：

```text
SSOptimizer/
├── modules/
│   ├── api/
│   │   └── sso-api/               对外最小接口层（automation 与 debug 接口，零实现、零第三方依赖）
│   ├── common/
│   │   ├── sso-util/              纯 Java 25 零游戏依赖工具库（摘要、原子写、位运算、快速数学、耳切三角化、缓冲池等）
│   │   └── sso-core/              共享运行时基础设施（ASM/Mixin 基座、ServiceRegistry、统一配置、日志降噪、原生库加载、性能分析器、帧内线程池）
│   ├── features/
│   │   ├── sso-render/            渲染线程分离、LWJGL Bridge、合批与图集优化（含 native-render）
│   │   ├── sso-campaign/          战役大地图、舰队缓存、经济推进优化
│   │   ├── sso-combat/            战斗并行 AI、自动开火、碰撞 BVH、Stat 紧凑内存与 NaN 防护
│   │   ├── sso-loading/           资源索引、纹理缓存/懒加载/压缩、音频解码、脚本缓存与延迟预热（含 native-loading、native-texcompress）
│   │   ├── sso-font/              FreeType 动态字形图集与文本排版（含 native-font）
│   │   ├── sso-ime/               Linux XIM / Windows IMM32 输入法桥接（含 native-ime）
│   │   ├── sso-save/              XStream 存读档优化、XML 异步写、地形瓦片编解码
│   │   ├── sso-automation/        自动化启动、存档循环、帧捕获与基准测试
│   │   └── sso-debug/             默认关闭的本机 HTTP RPC、动态脚本与调试热重载变换
│   └── platform/
│       ├── sso-app/               聚合打包、SharedBootstrap 启动装配、自动汇总 META-INF/ssoptimizer-mixins.list
│       ├── sso-remap/             dev 模式两层缓存重映射与反射符号索引
│       ├── sso-obf/               obf 模式非法 JVM 标识符规范化
│       ├── sso-host-standalone/   Standalone 宿主 Tweaker、归档类路径视图与模组沙盒类加载器
│       └── sso-standalone/        独立启动器进程（游戏目录探测、JVM 参数、缓存与进程管理）
├── build-logic/                   自维护 Gradle 构建插件（映射管理、工作区配置、开发工具任务）
├── mappings/                      公开最小必要子集映射（windows-rc8-subset.tiny.gz）
├── native-headers/                Java 编译期生成的共享 JNI 头文件目录
├── packaging/standalone/          独立版启动脚本、RFB 补丁与发行依赖清单
├── tools/                         离线构建与验证工具（reobf、mapping-subset、GL bridge 生成器、冒烟脚本等）
└── docs/                          设计文档与历史记录
```

### 分层依赖规则

模块之间维持严格单向依赖，避免循环引用：

```text
sso-util / sso-api
  -> sso-core
    -> sso-combat -> sso-campaign -> sso-render -> sso-loading / sso-font / sso-save -> sso-app
    -> sso-ime / sso-automation / sso-debug -> sso-app
```

- 确需反向调用的跨模块边界（如 `sso-render` 回调 `sso-automation` 的帧捕获钩子）在 `:modules:api:sso-api` 中声明接口，由 `SharedBootstrap.registerModuleServices()` 注册进 `ServiceRegistry`，调用方通过 `ServiceRegistry.require` / `getOrNull` 解析。
- 原生库按功能拆分编译为 `libssoptimizer_<module>.so` / `ssoptimizer_<module>.dll`：主库 `render` 由 `NativeRuntime.ensureLoaded()` 加载，其余库按需通过 `NativeRuntime.loadModule("<module>")` 懒加载。

### 运行时类加载与字节码改写

```text
sso-standalone (独立启动器)
  └─ RfbSystemClassLoader (System ClassLoader，补丁支持向子加载器委派类与资源查找)
       └─ LaunchClassLoader (挂载游戏核心 JAR、依赖库与 payload.jar)
            ├─ ASM Transformer 链 (HybridWeaverTransformer / RenderThreadRedirectTransformer)
            ├─ Mixin 织入 (按模块加载 mixins.ssoptimizer.<module>.json)
            └─ ScriptClassLoader (原版反射与文件访问黑名单)
                 └─ SandboxedScriptParent (loading.scriptSandbox=true 时承载模组 JAR)
```

- **Mixin 优先，ASM 辅助**：游戏行为改写默认使用 Mixin，由各功能模块维护独立的 `mixins.ssoptimizer.<module>.json` 及 `AbstractSsoMixinConfigPlugin` 子类控制织入条件；仅当 Mixin 无法表达（如全局调用重定向或跨指令上下文匹配）时使用 ASM 处理器。
- **渲染线程双变体**：ASM 变换先于 Mixin 执行。开启渲染线程分离时，OpenGL 调用已重定向至 `bridge/opengl/*`；涉及 GL 调用的 Mixin 按 `RenderThreadMode.isEnabled()` 拆分为 `bridge` 与 `direct` 变体择一织入。
- **两种运行形态**：
  - `obf`（发行态）：直接面向原版混淆游戏核心运行，经 `sso-obf` 规范化非法 JVM 标识符，并将 SSOptimizer 字节码经 `:tools:reobf` 重混淆至目标游戏 ABI。
  - `dev`（开发态）：借助全量映射在缓存目录按“游戏核心层 + 单模组增量层”重映射为具名符号，支持 IDE 直接断点与热重载调试。
- **无常规 javaagent 与无模组特判**：常规类加载变换全部经过 Standalone 宿主的 RFB / LaunchWrapper 链与 Mixin；所有模组遵循统一加载与渲染规则，不按第三方模组 ID 或内部私有符号做特判分支。

## 安装与使用

### 运行前提

- Starsector 0.98a-RC8
- Java 25（Windows 首次安装可直接下载含 Zulu Java 25 的完整包）

### Windows

1. **首次安装**：从 [Releases](https://github.com/KasumiNova/SSOptimizer/releases) 下载 `SSOptimizer-Standalone-<version>-windows-x64-obf-with-jdk.zip`，解压到 Starsector 0.98a-RC8 游戏根目录。解压后会生成 `launch-ssoptimizer.bat` 与 `ssoptimizer/` 目录。
2. **启动与参数**：运行 `launch-ssoptimizer.bat` 启动游戏；如需调整 JVM 内存或参数，运行 `ssoptimizer\Config.cmd` 编辑 `ssoptimizer\work\jvm.args`。
3. **版本升级**：下载不含 JDK 的本体包 `SSOptimizer-Standalone-<version>-windows-x64-obf.zip` 覆盖解压到游戏根目录，既有的 `ssoptimizer\runtime\` 与 `ssoptimizer\work\`（配置、缓存与性能报告）会自动保留。

### Linux

使用本机 x64 JDK 25 构建或获取 `ssoptimizer/` 暂存目录后，通过顶层 `launch-ssoptimizer.sh` 启动：

```bash
./gradlew stageStandaloneLinuxObf \
  -Pssoptimizer.native.target=linux -Pstandalone.gameAbi=windows-rc8
build/standalone/linux/obf/launch-ssoptimizer.sh --game '/path/to/Starsector'
```

更多启动选项（如 `--no-sso` 纯原版对照、独立目录启动、dev 缓存机制）见 [独立版安装与发布说明](packaging/standalone/README.md)。

### 配置与存档说明

- **功能配置**：可在游戏内「设置 -> SSOptimizer」面板调整，或直接编辑 `ssoptimizer/work/ssoptimizer.json`。
- **存档兼容性**：`obf` 发行模式下地形瓦片默认使用原版 Deflater 格式，存档可在原版与 SSOptimizer 之间互通。仅在 `dev` 模式下默认启用 Zstd 地形瓦片（`save.terrainZstd`），该格式无法直接被未安装 SSOptimizer 的原版游戏读取。
- **历史战报数据**：若曾使用极早期版本将 DetailedCombatResults 历史战报写成 Zstd 格式，恢复方法见 [压缩字段恢复指南](docs/history/compressed-field-recovery.md)。

## 从源码构建

### 环境要求

- JDK 25+
- Gradle 9.x（使用仓库自带的 `./gradlew`）
- C++20 工具链与原生依赖（Linux 需 FreeType、libpng、X11 等；Linux 交叉编译 Windows 原生库需 llvm-mingw / mingw-w64 与 vcpkg）

公开仓库仅保留经 `:tools:mapping-subset` 投影生成的最小子集映射（`mappings/windows-rc8-subset.tiny.gz`），足以完成 `obf` 发行构建与单元测试。构建 `dev` 运行态或更新子集映射时，通过 `-Pssoptimizer.mapping=/path/to/mappings-named.tiny` 或 `local.properties` 提供全量映射。

### 常用命令

```bash
# 查看环境、映射与工作区诊断信息
./gradlew doctor

# 运行全仓单元测试与文档检查
./gradlew test docsCheck

# 验证公开子集映射与全量映射重混淆字节码一致（需提供全量映射）
./gradlew verifySubsetReobf -Pssoptimizer.mapping=/path/to/mappings-named.tiny

# 暂存 Linux obf / dev 运行目录
./gradlew stageStandaloneLinuxObf
./gradlew stageStandaloneLinuxDev

# 构建 Windows x64 发行压缩包（产物输出到 build/distributions/）
# Linux 主机自动使用 MinGW 交叉编译 Windows 原生库并复用准备好的 Windows JDK 头文件，
# 工具链与 vcpkg 路径可通过 local.properties 配置（也支持自动探测 ~/.local/opt/llvm-mingw* 与 ~/.local/opt/vcpkg）
./gradlew packageStandaloneWindowsObf packageStandaloneWindowsObfWithJdk

# 一次命令同时构建全套 Windows x64 发行包与 Linux 暂存目录
./gradlew packageStandaloneWindows packageStandaloneWindowsWithJdk stageStandaloneLinux

# 如需显式指定交叉编译路径（也可直接写入根目录 local.properties）：
# ssoptimizer.native.windows.toolchainBinDir=/path/to/llvm-mingw/bin
# ssoptimizer.native.windows.vcpkgRoot=/path/to/vcpkg
# ssoptimizer.native.windows.triplet=x64-mingw-static
# ssoptimizer.native.windows.jniPlatformIncludeDir=/path/to/win32-jni-include（可选，默认复用 Windows JDK）
```

## 设计与参考文档

### 独立运行与开发环境

- [独立启动架构](docs/design/standalone-runtime.md)
- [RC8 与 Java 25 兼容记录](docs/design/standalone-rc8-java25.md)
- [obf 发行重混淆说明](docs/design/obf-release-reobf.md)
- [开发环境基线](docs/design/dev-environment-baseline-implementation.md)
- [开发环境上手清单](docs/design/dev-environment-onboarding-checklist.md)
- [映射与重映射工作流](docs/design/dev-environment-mapping-workflow.md)
- [运行配置与启动档位](docs/design/dev-environment-run-profiles.md)
- [故障排查指引](docs/design/dev-environment-troubleshooting.md)
- [调试能力设计](docs/design/debug-capability-design.md)
- [JFR 性能分析器（Web、CLI 与 MCP）](tools/profile/README.md) · [Agent 分析流程](.agent/skills/workflow-ssoptimizer-profiler/SKILL.md) · [设计文档](docs/design/jfr-profiler.md)
- [系统属性索引（历史参考）](docs/design/system-properties.md)

### 渲染、字体与纹理

- [Flare2D 统一渲染架构与迁移计划](docs/design/flare2d-render-architecture.md)
- [渲染与逻辑线程分离可行性](docs/design/render-logic-separation-feasibility.md)
- [渲染与逻辑线程分离切入点](docs/design/render-logic-separation-entrypoints.md)
- [渲染并行录制](docs/design/render-parallel-recording.md)
- [渲染状态命令去重](docs/design/render-state-dedup.md)
- [Native 渲染命令化](docs/design/native-render-command.md)
- [GL Bridge 全量镜像](docs/design/gl-bridge-full-mirror.md)
- [GL 调用盘点](docs/design/gl-call-inventory.md)
- [持久映射有序写入桥](docs/design/mapped-write-bridge.md)
- [舰船与武器 Sprite 合批渲染](docs/design/ship-weapon-batch-render.md)
- [运行时文字链路与切入点](docs/design/runtime-text-phase2-entrypoints.md)
- [字体渲染体系重写](docs/design/font-rendering-rewrite.md)
- [GPU 纹理压缩](docs/design/gpu-texture-compression.md)

### 战役、战斗与读档专项

- [战斗渲染与逻辑优化](docs/design/combat-render-logic-optimization.md)
- [超空间大地图渲染优化](docs/design/hyperspace-map-optimization.md)
- [星域密集舰队性能优化](docs/design/campaign-fleet-density-optimization.md)
- [DetailedCombatResults 读档热点优化](docs/design/dcr-load-optimization.md)

## 许可证

本项目本体采用 [MIT License](LICENSE) 许可协议。独立版发布包中包含的 RetroFuturaBootstrap 依据 LGPL-3.0 分发；含 JDK 完整包中随附的 Zulu Java 25 遵循对应供应商许可证（随包附带于 `ssoptimizer/licenses/` 与 `ssoptimizer/runtime/legal/`）。
