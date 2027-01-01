<p align="center">
  <img src="docs/showcase/ssoptimizer-0911.png" alt="SSOptimizer - 远行星号多线程优化与性能分析" width="100%" />
</p>

<p align="center">
  <strong>《远行星号》（Starsector）独立启动器、多线程性能优化与帧级性能分析工具</strong>
</p>

<p align="center">
  支持 <strong>Starsector 0.98a-RC8 / 0.98.5a-RC10</strong>（单包自动识别） · <strong>Windows x64 / Linux x64</strong> · <strong>Java 25</strong>
</p>

<p align="center">
  <a href="#安装与使用">安装与使用</a> ·
  <a href="#实测表现">实测表现</a> ·
  <a href="#游戏内变化与核心功能">核心功能</a> ·
  <a href="#性能分析sso-profiler">SSO Profiler</a> ·
  <a href="CHANGELOG.md">更新日志</a> ·
  <a href="#常见问题与反馈">常见问题</a> ·
  <a href="#开发者文档与架构说明">开发者文档</a>
</p>

SSOptimizer（SSO）面向大规模模组舰队战与长周期存档，在保留游戏原版内容与存档互通的前提下，从底层多线程调度、渲染管线、资源加载到字体输入法进行系统性优化。

SSO 以独立目录（`ssoptimizer/`）运行，直接读取已有游戏安装中的核心文件、资源、模组与存档，**不修改原游戏文件，也不向 `mods/` 写入任何额外目录或符号链接**。

## 实测表现

在 **1000 DP、99 个基础模组、1920×1080** 的高强度混战场景（SectorBench）中，使用 SSO 0.9.11（开启 BC7 显存压缩）对比无优化基线与其他优化组合：

| 测试平台 | 无优化平均帧率 | 其他最快方案 | SSO 平均帧率 | 提升倍率（对比无优化） | 战斗推进速度（SSO） |
| :--- | :---: | :---: | :---: | :---: | :---: |
| **旗舰工作站**（Ryzen 9 9950X / RX 7900 XT） | 20.7 FPS | 34.8 FPS | **99.5 FPS** | **4.81×** | **99.9%**（无优化 68.8%） |
| **中端工作站**（i9-13900HX (Q1HY) / RX 7600 XT） | 15.3 FPS | 24.4 FPS | **76.2 FPS** | **4.97×** | **99.9%**（无优化 50.9%） |

> 其他最快方案为 Combat Turbo 2.0.0 + FastRender + VramOptimizer + Hypernova（Java 21）；开启 BC7 后 SSO 显存占用约 1.5 GiB（无优化约 9.0 GiB）。

[在线展示页](https://kasuminova.github.io/SSOptimizer/showcase/) · [完整交互横评](https://kasuminova.github.io/SSOptimizer/showcase/#full) · [1000 DP 混战概览图](docs/showcase/battle-0911.png) · [双工作站完整横评长图](docs/showcase/benchmark-0.9.11-dual.jpg)

## 游戏内变化与核心功能

- **大规模舰队战与大型界面提速**：多个 CPU 核心并行计算舰船 AI 与自动开火，独立渲染线程与 Flare2D 合批管线大幅降低主线程绘制等待，并由空间索引加速密集弹幕碰撞计算；新增界面层级视口裁剪与字体多纹理合批，大幅减轻包含大量条目的大型模组界面绘制开销。
- **更快的启动加载与显存优化**：全局资源索引与 41 阶段依赖图并行加载，搭配自研 JSON/CSV 快速解析、原生 `libpng` / `stb_vorbis` 并发解码、贴图按需懒加载与 Janino 脚本异步磁盘缓存；自动兼容部分模组类文件中损坏的栈映射表（`StackMapTable`）与越界调试属性；可选开启 **BC1 / BC3 / BC7 GPU 纹理压缩**（后台低优先级烘焙并在主循环平滑原地替换，最高可节省 75%～87.5% 显存）。
- **流畅的战役大地图与存读档**：二维空间格网裁剪星系舰队交战配对，支持大地图尾迹 LOD 与市场经济推进合并；自研流式 XML 读写器与异步写文件显著缩短存读档耗时，公开发行包保持原版存档格式互通。
- **独立字体设置与系统输入法**：FreeType 原生轮廓描边与高 DPI 校准，在独立 **「字体设置」** 标签页中可按正文、标题、战术小字等角色分别配置首选与备选字体链、字重、缩放以及逐角色渲染微调，支持不同分辨率和缩放下的 1:1 像素实时预览；跨平台系统输入法支持（Linux Fcitx5 客户端自绘 + SDL3 原生接入），带游戏内全息风格防遮挡候选框与防快捷键泄露。
- **一体化设置与故障排查**：常用选项集成在 **「设置 -> SSOptimizer」** 面板（悬浮显示详细说明、即时应用并标注需重启项），帧率旁同步展示 `Logic Idle` / `Render Idle` 双线程空闲率与 SSO 版本号；内置逻辑与渲染线程卡死检测、加载日志降噪与加载报错溯源（定位问题模组、CSV 行号与重复注册冲突双方），在游戏崩溃或存读档失败时自动打包报告到 `crash-reports/` 目录并按场景提供恢复提示。
- **随包扩展子模组（SSOMod）**：内置 `SSOptimizer-GraphicsLib`、`SSOptimizer-MagicLib` 与 `SSOptimizer-FWLib`，在游戏已启用对应第三方前置时自动生效，可在设置面板中查看状态或单独启停（不替代原模组本身）。

## 安装与使用

> [!IMPORTANT]
> 1. 请勿将压缩包解压到游戏的 `mods/` 目录。
> 2. **使用论坛汉化包时请选择传统版**，旧版汉化「优化测试版」与 SSO 不兼容（启动前会自动检测并提示）。

### Windows

1. **首次安装**：从 [Releases](https://github.com/KasumiNova/SSOptimizer/releases) 下载含 Java 25 的完整直装包 `SSOptimizer-Standalone-<version>-windows-x64-obf-with-jdk.zip`，解压到 `starsector.exe` 所在的游戏根目录。同一个包同时支持 `0.98a-RC8` 与 `0.98.5a-RC10`，启动时自动识别。
2. **启动游戏**：每次双击游戏根目录下的 **`launch-ssoptimizer.bat`** 启动（直接运行原版 `starsector.exe` 不会加载 SSO）。
3. **调整内存**：运行 `ssoptimizer\Config.cmd`，在打开的 `ssoptimizer\work\jvm.args` 中修改 `-Xmx` 等参数，保存后重启游戏。
4. **覆盖升级**：已安装过直装包或本机已有 Java 25 时，下载不含 JDK 的精简本体包 `SSOptimizer-Standalone-<version>-windows-x64-obf.zip` 覆盖解压到原目录即可，既有的 `ssoptimizer\runtime\` 与 `ssoptimizer\work\`（配置、缓存与性能报告）会自动保留。

### Linux

准备好 x64 JDK 25，从发行页获取或从源码暂存 Linux 运行目录后，在游戏根目录执行 `./launch-ssoptimizer.sh`（也可通过 `--game <目录>` 或环境变量 `SSOPTIMIZER_GAME_DIR` 指定独立游戏路径）。

<details>
<summary>目录布局示例、独立目录安装与启动参数说明</summary>

```text
Starsector/
├─ starsector.exe            # 原版游戏本体
├─ launch-ssoptimizer.bat    # Windows 启动入口（Linux 为 launch-ssoptimizer.sh）
├─ ssoptimizer/              # SSO 独立运行目录（程序、原生库、内置 JDK、配置与缓存）
├─ mods/                     # 原游戏模组目录（保持不变）
└─ saves/                    # 原游戏存档目录（保持不变）
```

- **脱离游戏目录安装**：Windows 也可以把压缩包解压到任意独立目录，首次运行 `launch-ssoptimizer.bat` 时会弹窗引导选择游戏根目录并保存到 `ssoptimizer\work\game-dir.txt`。
- **修改模组列表**：在启动器内增删模组后点击开始游戏，SSO 会自动完成重挂载并平滑拉起游戏，无需手动重启。
- **纯原版对照**：启动脚本支持附加 `--no-sso` 参数，仅通过独立宿主运行纯原版游戏，便于对比排查。更多启动参数见 [独立版安装与发布说明](packaging/standalone/README.md)。

</details>

## 性能分析（SSO Profiler）

平均帧率容易掩盖短暂卡顿。SSO 内置性能录制器，配合纯本地运行的网页分析工具 [SSO Profiler](https://kasuminova.github.io/SSOptimizer/profile/)，无需上传文件即可逐帧排查慢帧、线程等待、内存波动与高开销模组：

1. 进入游戏 **「设置 -> SSOptimizer -> 性能分析」**，选择「帧分析」后点击 **「开始录制」**（也可开启启动、战役、战斗或存读档阶段自动录制）。
2. 复现卡顿后点击 **「停止并导出」**，等待校验完成后点击「打开目录」。
3. 将生成的 `.jfr.zst` 文件拖入 [SSO Profiler](https://kasuminova.github.io/SSOptimizer/profile/)，即可查看时间轴尖峰、慢帧调用树、火焰图、渲染等待、并行工作池与模组开销归属，也可导出原始 `.jfr` 供其他工具分析。

<details>
<summary>各平台采集能力与压缩格式说明</summary>

- **Linux / macOS**：默认使用 `async-profiler` 联合 JDK JFR 同步采集 CPU / Wall 调用栈、JVM 等待、GC 与游戏帧事件；高级模式支持分配、存活对象、锁竞争、原生内存、方法追踪，以及 Linux `perf` 权限下的高频 CPU 与硬件计数器。
- **Windows**：使用 JDK JFR，支持标准分析、轻量执行、Java 分配与锁竞争分析（记录执行栈及超过阈值的等待事件，不含逐线程 Wall 采样与完整原生调用栈）。
- **仅记录事件模式**：关闭周期性抓栈，以极低开销追踪帧耗时、等待汇总与渲染提交，详见 [本机采集开销实测](tools/profile/docs/sampling-precision.md)。
- **归档格式**：默认使用标准 Zstd 6 压缩为 `.jfr.zst`，可选不压缩或实验性列式重排格式 `.ssojfr`；所有压缩文件在写出后都会经过解压逐字节校验再替换原文件。详见 [录制格式与导出](tools/profile/README.md#录制格式与导出)。

</details>

## 常见问题与反馈

遇到问题欢迎通过 [GitHub Issues](https://github.com/KasumiNova/SSOptimizer/issues) 或 [QQ 交流群 1139270115](https://qm.qq.com/q/58TRRMEuUU) 反馈，反馈时请注明游戏版本、SSO 版本与操作系统：
- **崩溃或存读档失败**：优先附上游戏目录 `crash-reports/` 下自动打包的报告文件。
- **启动失败或报错**：附上游戏目录 `logs/` 下最新的 `launcher-*.log` 与 `starsector.log`（加载异常时日志中会附带完整的来源溯源报告）。
- **卡顿、无响应或掉帧**：附上复现期间录制的 `.jfr.zst` 文件（默认保存在 `ssoptimizer/work/profiles/`）；如触发长时间无响应，请一并附上日志目录下的卡死转储记录。

<details>
<summary>常见调整建议（显存、字体、切回原版与彻底卸载）</summary>

- **显存紧张或模组数量极多**：在「设置 -> SSOptimizer」中开启「BC 纹理显存压缩」并重启游戏。自动模式优先使用画质更高的 BC7，不支持时使用 BC3，不透明大图可选 BC1。首次进入游戏后会在顶部显示后台压缩进度条，完成后自动缓存。
- **字体偏小、偏细或样式调整**：在「设置 -> 字体设置」标签页中按字体角色单独配置首选与备选字体、字重和缩放，并可逐角色微调抗锯齿伽马与笔画加粗补偿，支持在不同分辨率和缩放下 1:1 实时预览效果。
- **切回原版与存档兼容**：直接运行原版启动器即可跳过 SSO。公开发行包（`obf`）始终使用原版 Deflate 地形格式并还原原版字段名，存档可在原版与 SSO 之间互通（仅在 `dev` 开发环境默认开启 `save.terrainZstd` 时会写出原版无法直接读取的 Zstd 瓦片，如需在 `dev` 下交回原版读取可在设置中关闭该项）。若曾使用极早期版本将 DetailedCombatResults 历史战报写成 Zstd 格式，见 [压缩字段恢复指南](docs/history/compressed-field-recovery.md)。
- **彻底卸载**：备份想保留的配置与性能报告后，直接删除 `ssoptimizer/` 目录以及 `launch-ssoptimizer.bat` / `launch-ssoptimizer.sh` 即可，原游戏的 `mods/` 与 `saves/` 不受影响。

</details>

---

## 开发者文档与架构说明

SSOptimizer 基于 **Java 25 + LWJGL 3.4.2 + LWJGLY 2.9.0 + SDL3 + RetroFuturaBootstrap + Mixin / ASM** 与 **5 个 C++20 原生子模块** 构建。全仓遵循以下核心工程原则：

- **严格单向分层与零环路**：自研基础设施（`sso-util`、`sso-json`、`stride`、`flare2d`、`flare2d-glbridge`）全部与游戏本体解耦；跨层反向回调统一经零实现的 `:modules:api:sso-api` 与 `ServiceRegistry` 解耦。
- **Mixin 优先、禁用常规 javaagent**：常规类加载变换统一走 Standalone 宿主的 RFB / LaunchWrapper 链与 Mixin（仅 `sso-debug` 在显式调试会话中允许自 attach `Instrumentation` 做方法体级 HotSwap）。
- **主程序零第三方模组特化分支**：所有游戏模组遵循统一加载、重映射与渲染规则；面向特定第三方前置的深度优化统一通过标准化 `SSOMod` 扩展机制独立实现。
- **确定性直接内存与静态门禁**：堆外内存统一经 `DirectBufferPool` / `ResizableDirectBuffer` 申请与释放，`sso-render` 禁止裸 OpenGL 调用，均由构建期字节码审计任务强制检查。

### 核心自研底座：Stride

[`stride`](modules/common/stride/)（`github.kasuminova.stride`）是纯 Java 25、零第三方依赖的帧内同步屏障并行调度库，专为游戏中每帧 `0.1～10 ms` 级高频短任务设计，支撑战斗 AI、自动开火、粒子与尾迹推进、战斗实体并行编码以及 SSOMod 的并行范围回调：

- **128 字节缓存行隔离与零分配环形槽位**：通过显式内存填充隔离批次世代号、休眠位图、任务游标与剩余计数，消除多核 False Sharing；预分配 4 个环形批槽位循环复用，热路径零对象分配，支持批量任务（`executeBatch`）、单下标异构任务（`executeIndexed`）、区间切分（`executeRanges`）与调用线程协同并发（`executeWithCallerWork`）。
- **批尾汇总扣减与 Guided Self-Scheduling**：工作线程排空领取循环后只在批尾执行一次原子剩余计数扣减，由最后完成的线程唤醒主线程；区间模式前期分大块降低 CAS 争抢、尾部收窄至 `minGrain` 消除长尾。
- **64 位休眠位图与树状级联唤醒**：支持最多 64 个工作线程，以 Dekker 内存全序避免漏唤醒；主线程只唤醒 2 个工作线程，再由被唤醒线程按二叉树扇出接力唤醒其余线程，摊平主线程唤醒延迟。
- **带冷却闸门的自适应等待与容错**：默认 `ADAPTIVE` 策略在活跃帧间短自旋（12 μs）保持低延迟，自旋超时休眠后自动进入 4 轮冷却跳过空转，配合帧尾 `quiesce()` 消除空闲帧空耗；工作线程异常可自动回退主线程重跑一次，并内置零分配 JFR 标签统计与独立的 [bench-job](tools/bench-job/) 延迟基准套件。

### 核心自研底座：Flare2D 与 GL Bridge

[`flare2d`](modules/common/flare2d/)（`github.kasuminova.flare2d`）与 [`flare2d-glbridge`](modules/common/flare2d-glbridge/) 是零游戏依赖的通用 2D OpenGL 渲染底座与常驻渲染线程分离桥层（独立打包为 `flare2d-<version>.jar` 与 `flare2d-glbridge-<version>.jar`），在完整兼容原版与第三方 Mod 传统 GL 1.x/2.x 遗留代码的前提下，将渲染管线升级为命令录制、跨段合批与多线程并行编码体系：

- **三级硬件回放后端（Tier 1 / 2A / 2B）**：取消平行双轨变体，按驱动能力自动分流。**Tier 1** 面向 OpenGL 3.3+ 提供独立 VAO、实例化绘制与共享静态 Quad EBO；**Tier 2A** 在旧驱动或 Windows Intel 核显保护下以标准 2D VBO + EBO 回放绕过兼容上下文着色器缺陷；**Tier 2B** 为自定义着色器提供 GL 2.1 回退。
- **双域状态跟踪器与动态模板分配**：分离镜像 `LEGACY`（传统游戏/Mod）与 `MODERN`（Flare2D）两套状态域，精确追踪兼容域裁剪与模板清零值并按位掩码差分更新，仅在传统命令边界或帧尾精确恢复被污染的状态；内建动态 Stencil 参考值递增分配，连续多个裁剪对象无需反复清空 Stencil Buffer。
- **共享环形流缓冲、延迟合并上传与跨段预乘合批**：24 MiB / 4 段共享流缓冲支持持久一致映射 + GPU Fence（超时安全退休切换动态 VBO），非持久路径启用 Deferred Upload 将多笔绘制合并为单次映射上传；录制侧仅用堆内缓冲并复用 `RingSliceCursor` 减少逐帧分配，整帧共享单次 `ReplaySession` 跨 `CommandSegment` 自动合批，支持多纹理槽位回填并在 Tier 1 下将 Alpha 与 Additive 发光统一为预乘混合，消除混合切换断批。
- **并行录制编排与全量 GL Bridge**：提供 `CommandEncoderPool`、`OrderedSlotBatch` 与 `FrozenFramePlan` 支持无锁多线程编码与严格保序提交；`flare2d-glbridge` 在构建期生成全量 LWJGL 镜像，配合录制侧 `SimulatedGlState` 状态仿真、原子纹理上传命令合并、异步句柄预取池（`GlIdStash`）与 Windows 最小化呈递保护（`DisplayPresentationGuard`），彻底解耦逻辑与渲染线程，并配套独立于游戏本体的真实 OpenGL 离屏基准工具 [flare2d-bench](tools/flare2d-bench/)。

<details>
<summary>模块结构与分层依赖</summary>

### 仓库布局

```text
SSOptimizer/
├── modules/
│   ├── api/
│   │   └── sso-api/                 对外最小接口层（SSOMod、渲染执行器、三角化、符号翻译、自动化与调试接口）
│   ├── common/
│   │   ├── sso-util/                纯 Java 25 零游戏依赖工具库（DirectBufferPool、耳切三角化、StringMap/SchemaStringMap、快速数学、版本读取等）
│   │   ├── sso-json/                自研宽容 JSON 解析引擎与紧凑对象模型（运行期完整替换原版 org.json，含 JMH）
│   │   ├── stride/                  纯 Java 25 零依赖高性能帧内任务调度库
│   │   ├── flare2d/                 零游戏依赖通用 2D OpenGL 渲染底座（三级回放后端、双域状态跟踪、流式环形缓冲、并行编排）
│   │   ├── flare2d-glbridge/        LWJGL 全量镜像生成与常驻渲染线程分离桥层（含 native-render）
│   │   └── sso-core/                共享运行时（ASM/Mixin 基座、SsoConfigSchema、独立字体设置与主设置面板、FramePacer、内置 Profiler、卡死检测、崩溃打包与加载追踪）
│   ├── features/
│   │   ├── sso-render/              游戏渲染优化（大图集、战斗实体并行编码、UI 层级视口裁剪、粒子/尾迹/引擎/护盾/贴花/雷达/大地图优化）
│   │   ├── sso-campaign/            战役优化（空间格网配对、实体 ID/标签索引、舰队缓存、阵营矩阵、经济推进合并）
│   │   ├── sso-combat/              战斗优化（并行 AI 与自动开火、跨帧复用扁平 BVH + 1D SAP 碰撞、紧凑 Stat、NaN 与死循环防护）
│   │   ├── sso-loading/             加载优化（ResourceIndex、41 任务 Spec DAG、libpng/stb_vorbis、懒加载、BC 压缩、Janino 缓存，含 native-loading / native-texcompress）
│   │   ├── sso-font/                FreeType 动态字形图集、多纹理合批、可变字重光栅化与高 DPI 排版引擎（含 native-font）
│   │   ├── sso-ime/                 Linux Fcitx5 D-Bus 客户端自绘 + SDL3 系统输入法与自绘候选框（含 native-ime）
│   │   ├── sso-save/                自研 UTF-8 异步 XML 读写、XStream 全链路重写与地形瓦片编解码
│   │   ├── sso-automation/          直启、存档循环、帧捕获与内置战斗基准驱动
│   │   └── sso-debug/               默认关闭的本机 HTTP JSON-RPC、L1 动态脚本编译与 L2 HotSwap
│   └── platform/
│       ├── sso-app/                 启动装配 SharedBootstrap、聚合打包与自动汇总 META-INF/ssoptimizer-mixins.list
│       ├── sso-remap/               dev 模式两层持久化重映射缓存与反射符号索引
│       ├── sso-obf/                 obf 模式非法 JVM 标识符规范化与反射/存档名称兼容
│       ├── sso-host-standalone/     Standalone 宿主 Tweaker、归档类路径视图与模组沙盒类加载器
│       └── sso-standalone/          独立启动器进程（游戏探测、双 ABI 分流、JVM 参数与进程交接）
├── mods/
│   ├── sso-graphicslib/             内置 SSOMod：GraphicsLib 单遍 MRT 合批、精确 FBO、Flare2D 光照与并行法线烘焙
│   ├── sso-magiclib/                内置 SSOMod：MagicLib 拖尾并行展开合批与生涯涂装索引
│   └── sso-fwlib/                   内置 SSOMod：FWLib 非法名净化与 dev 态纯 Java CallUtils 桥接
├── build-logic/                     自维护 Gradle 插件（GL Bridge 生成、原生交叉编译、映射管理、字节码审计门禁）
├── mappings/                        公开最小必要子集映射（windows-0985-rc10-subset.tiny.gz / windows-rc8-subset.tiny.gz）
├── native-headers/                  Java 编译期生成的共享 JNI 头文件目录
├── packaging/standalone/            独立版启动脚本、RFB 委派补丁、依赖锁定与 LGPL 合规文件
├── tools/                           项目展示页（showcase）、性能分析器（profile）与离线工具链（bench、benchmark-mod、flare2d-bench、bench-job、reobf、mapping-subset、冒烟脚本）
└── docs/                            设计文档、历史指南与展示素材
```

### 分层依赖关系

```text
sso-util / stride / sso-api
  ├─> sso-core
  │     ├─> sso-combat -> sso-campaign -> sso-render -> sso-loading -> sso-app
  │     └─> sso-font / sso-save / sso-ime / sso-automation / sso-debug -> sso-app
  └─> flare2d -> flare2d-glbridge (api) -> sso-render / sso-font / sso-save / sso-loading
```

原生库按模块拆分构建为 `libssoptimizer_<module>.so` / `ssoptimizer_<module>.dll`：`render` 由 `flare2d-glbridge` 在系统类加载域加载，其余 4 个模块经 `NativeRuntime.loadModule(...)` 懒加载并校验 ABI 版本。

</details>

<details>
<summary>其余子系统优化与运行时细节</summary>

### 1. 游戏渲染与硬件兼容（`sso-render`）
- **战斗实体现代并行编码**：`ModernEntityRenderDispatcher` 跨 `CombatEngineLayers` 以第三方渲染器为强屏障切分区间，利用 `Stride.executeWithCallerWork` 在工作线程并行编码舰船全层级、小行星、实弹、等离子弹、导弹与 EMP 电弧为 `CommandSegment`，同时主线程重叠捕获安全串行段并按原始槽位顺序提交。
- **大型界面裁剪与图集/粒子合批**：引入 UI 层级视口裁剪与无锁 `ScissorStack` 跳过滚动区域外控件绘制，字体路径支持多纹理合批并缓存图集与每帧缩放；内置 `ShipWeaponAtlas`（舰船/武器大图集，支持 BC7 后台热升级）、雷达头像 2048×2048 离屏复合烘焙、船体遮罩耳切三角化缓存、粒子与战斗尾迹并行推进/打包、战役尾迹 LOD，并移除战斗每帧末尾原版冗余 `glFinish()`。
- **Windows Intel 核显专项保护**：`GlDriverProfile` 精准识别 Windows 原生 Intel ICD（排除 Mesa / Zink），自动启用共享上下文互斥锁、关闭持久映射并走非持久延迟合并上传、默认切入 Tier 2A 与 VBO 路径（支持通过 `render.forceModernPipelineOnIntel` 覆写），并将图集单页边长封顶至 4096²。

### 2. 战斗、战役、加载与存读档
- **战斗与战役**：战斗侧提供 LPT 并行 AI（含第三方 `ShipAIPlugin` 包装器动态无副作用探测与穿透释锁）、并行自动开火、跨帧复用缓冲的 2D Morton 码扁平 BVH + 1D SAP 物理宽阶段 + `Bounds` 位姿缓存、`ObjectRepository` 无锁分页表、`MutableStat`/`StatBonus` 三态紧凑映射、`ShipStats` 懒初始化与舰船插槽缓存以及全链路 NaN/死循环守卫；战役侧提供二维空间格网交战配对、支持重命名与冲突恢复的 `EntityIdIndex`、标签倒排索引、无锁阵营关系矩阵、虚拟时钟 `TimeoutTrackerMap` 与市场推进帧合并。
- **加载与 JSON**：`sso-json` 同包名替换原版 `json.jar`，提供无锁单遍去注释解析、`StringMap` 与 CSV 共享列头 `SchemaStringMap`；`sso-loading` 结合无锁 `ResourceIndex`（含大小写混合目录回退与按预算异步预读）、41 任务 Spec DAG、滑动窗口 JSON 预解析、规则分块并行、原生 `libpng`/`stb_vorbis`/`bc7enc`/`rgbcx` 管线与 `LoadingTraceContext` 全链路异常溯源。
- **存读档、帧控制与运行诊断**：`sso-save` 通过 `FastUtf8XmlWriter`/`FastUtf8XmlReader`、XStream 预编译读写计划、`VarHandle`/`MethodHandle` 与 36 进制扁平引用 ID 表大幅加速存读档；`FramePacer` 提供三态限帧（自动探测驱动强关 VSync 回退自适应混合睡眠 + 自旋），并分别统计 `Logic Idle` / `Render Idle` 双线程空闲率；内置卡死检测看门狗、崩溃报告自动打包与分场景异常恢复。

### 3. 运行时类加载、双形态与 SSOMod 生态
```text
sso-standalone (独立启动器)
  └─ RfbSystemClassLoader (构建期补丁双向委派与负缓存清理)
       └─ LaunchClassLoader (游戏核心、运行库、payload.jar 与激活的 SSOMod)
            ├─ HybridWeaverTransformer (ASM 处理器链)
            ├─ RenderThreadRedirectTransformer (全局 GL 重定向与自建加载器兼容)
            ├─ Mixin 织入 (按模块加载 META-INF/ssoptimizer-mixins.list 与 SSOMod mixins)
            └─ ScriptClassLoader (原版反射与文件安全黑名单)
                 └─ SandboxedScriptParent (loading.scriptSandbox=true 时托管模组 JAR 与 modMixins)
```
- **`obf` 发行态**：经 `sso-obf` 规范化 JDK 25 拒绝的非法混淆成员名（`$sso$<sha256>`）并重写运行期反射与成员名比对，在 XStream 边界透明还原原版字段名；自动检测并重建第三方模组损坏的 `StackMapTable`、兼容越界调试属性；每个目标游戏 ABI 独立重混淆至 `ssoptimizer/targets/<version>/`。
- **`dev` 开发态**：经 `sso-remap` 按「游戏核心层 + 单模组增量层」两层缓存重映射为具名符号，deobf 工具链自动产出 `sources` JAR 供 IDEA 直接索引源码、断点与热重载。
- **SSOMod 扩展机制**：扫描 `ssoptimizer/mods/` 中的 `sso-mod.json`，经依赖拓扑排序与冲突裁剪后激活，通过 `SsoModInitializer` 与 `sso-api` 接入渲染线程执行器、帧内范围调度器、Flare2D 宿主与符号翻译器，支持对沙盒内第三方模组安全应用 `modMixins`。

</details>

<details>
<summary>从源码构建、工程门禁与常用命令</summary>

### 环境要求
- **JDK 25+** 与仓库自带的 `./gradlew`（Gradle 9.x）
- **C++20 工具链与原生依赖**：Linux 需 `g++`、`pkg-config`、`libpng`、`freetype2` 等开发库；Linux 交叉编译 Windows 原生库需 `llvm-mingw`（或 `mingw-w64`）与 `vcpkg`（`x64-mingw-static`）

公开仓库仅包含经 `:tools:mapping-subset` 自动投影生成的最小必要子集映射（[windows-0985-rc10-subset.tiny.gz](mappings/windows-0985-rc10-subset.tiny.gz) 与 [windows-rc8-subset.tiny.gz](mappings/windows-rc8-subset.tiny.gz)），足以直接完成全套双 ABI `obf` 发行构建与单元测试。构建 `dev` 运行态或更新子集映射时，通过 `-Pssoptimizer.mapping` / `-Pssoptimizer.privateMappingDir` 或根目录 `local.properties` 提供全量映射。

### 常用命令

```bash
# 查看环境、双 ABI 映射来源与交叉编译工具链诊断
./gradlew doctor

# 运行全仓单元测试与全部字节码静态门禁（含 auditGlCalls 与 auditDirectBuffers）
./gradlew check

# 本地开发质量门禁（build-logic 测试 + 子模块测试 + auditGlCalls + doctor）
./gradlew qualityGateLocal

# 验证公开子集映射与全量映射重混淆产物逐字节一致（需提供全量映射）
./gradlew verifySubsetReobf -Pssoptimizer.privateMappingDir=/path/to/mappings

# 暂存 Linux obf / dev 运行目录
./gradlew stageStandaloneLinuxObf
./gradlew stageStandaloneLinuxDev

# 构建 Windows x64 双 ABI 发行压缩包（输出至 build/distributions/）
# Linux 宿主自动通过 MinGW + vcpkg 交叉编译 Windows 原生库并复用准备好的 Windows Zulu JDK 头文件
./gradlew packageStandaloneWindowsObf packageStandaloneWindowsObfWithJdk

# 如需显式指定 Windows 交叉编译路径，可写入根目录 local.properties：
# ssoptimizer.native.windows.toolchainBinDir=/path/to/llvm-mingw/bin
# ssoptimizer.native.windows.vcpkgRoot=/path/to/vcpkg
# ssoptimizer.native.windows.triplet=x64-mingw-static
```

</details>

<details>
<summary>调试、自动化测试与基准工具链</summary>

- **游戏内热调试 (`sso-debug`)**：默认关闭，显式开启 `-Dssoptimizer.debug.enabled=true` 时仅在 `127.0.0.1` 提供 Bearer Token 鉴权的 JSON-RPC 2.0 服务，支持内存编译执行 L1 动态 Java 脚本、无 `-javaagent` 自 attach L2 HotSwap，以及在 `-Dssoptimizer.dev.hotswapTransform=true` 下对 JDWP 热重载类重跑既有变换链（绝不介入常规类加载）。
- **SSO Profiler CLI 与 MCP (`tools/profile/`)**：独立 Rust + WASM 工作空间，同一核心驱动浏览器分析器、原生命令行 `sso-profile` 以及支持 19 个白名单查询工具的 MCP stdio 服务，可直接配合 AI Agent 分析慢帧与回归。详见 [JFR 性能分析器文档](tools/profile/README.md)。
- **自动化与多阵容横评**：
  - `modules/features/sso-automation/` + [smoke_test_game_launch.sh](tools/smoke_test_game_launch.sh)：游戏直启、自动任务、读档-存档循环遥测与帧缓冲捕获。
  - `tools/benchmark-mod/`（`sectorbench`）+ `tools/bench/`：跨 Linux / Windows 全自动隔离环境评测框架，内置 10 组可选对比阵容、分目标 Java 版本覆盖、增量报告合并、Windows 独立桌面与进程树清理、可选 MP4 录屏验收、GC 专项对比与无头 Chrome 图表渲染。
  - `tools/flare2d-bench/` 与 `tools/bench-job/`：独立于游戏本体的 Flare2D 真实 OpenGL 离屏基准与 Stride 调度器延迟/吞吐微基准。

</details>

<details>
<summary>设计与参考文档索引</summary>

### 独立运行、开发环境与分析调试
- [独立版安装与发布说明](packaging/standalone/README.md)
- [独立启动架构](docs/design/standalone-runtime.md)
- [RC8 与 Java 25 兼容记录](docs/design/standalone-rc8-java25.md)
- [obf 发行重混淆说明](docs/design/obf-release-reobf.md)
- [开发环境基线](docs/design/dev-environment-baseline-implementation.md)
- [开发环境上手清单](docs/design/dev-environment-onboarding-checklist.md)
- [映射与重映射工作流](docs/design/dev-environment-mapping-workflow.md)
- [运行配置与启动档位](docs/design/dev-environment-run-profiles.md)
- [故障排查指引](docs/design/dev-environment-troubleshooting.md)
- [调试能力设计](docs/design/debug-capability-design.md)
- [JFR 性能分析器（Web、CLI 与 MCP）](tools/profile/README.md) · [设计文档](docs/design/jfr-profiler.md)
- [项目展示页与实测数据更新](tools/showcase/README.md)
- [系统属性索引（历史参考）](docs/design/system-properties.md)

### 渲染、字体与加载纹理
- [Flare2D 统一渲染架构与迁移计划](docs/design/flare2d-render-architecture.md)
- [战斗实体现代化并行渲染设计](docs/design/modern-entity-parallel-rendering.md)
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
- [启动加载优化实施计划](docs/design/startup-loading-optimization.md)

### 战役、战斗与存读档专项
- [战斗渲染与逻辑优化](docs/design/combat-render-logic-optimization.md)
- [超空间大地图渲染优化](docs/design/hyperspace-map-optimization.md)
- [星域密集舰队性能优化](docs/design/campaign-fleet-density-optimization.md)
- [DetailedCombatResults 读档热点优化](docs/design/dcr-load-optimization.md)
- [压缩字段恢复指南（早期版本历史）](docs/history/compressed-field-recovery.md)

</details>

## 许可证与鸣谢

- 本项目本体采用 [MIT License](LICENSE) 许可协议。
- 独立版发行包中包含的 [RetroFuturaBootstrap](https://github.com/GTNewHorizons/RetroFuturaBootstrap) 依据 LGPL-3.0 分发（补丁源码与许可文本随包附带于 `ssoptimizer/licenses/retrofuturabootstrap/`）；含 JDK 完整包中随附的 Zulu Java 25 与内置字体遵循各自供应商许可（位于 `ssoptimizer/runtime/legal/` 与 `ssoptimizer/fonts/`）。
- 感谢 [FastRender](https://www.fossic.org/thread-21060-1-1.html) 在渲染线程分离方面的先驱思路，感谢 RetroFuturaBootstrap、LWJGLY、远星汉化组以及参与实测和反馈的各位玩家。
