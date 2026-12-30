# SSOptimizer 启动加载优化架构与实现现状

> 状态：**核心规划已全面实现**。原 2026-12-28 规划的 P0.0 ~ P0.4 全部批次以及原 P1 候选中的高收益项（`sso-json`、CSV/模式化行映射、类路径资源索引、图鉴蓝图反向索引、启动字体纹理预热、加载错误溯源追踪）均已合入 `sso-core`、`sso-util`、`sso-json` 与 `sso-loading`，适用于 `dev` 与 `obf` 两种运行模式。

## 1. 背景与优化目标

在启用上百个模组的重度环境中，原版 Starsector 从进程启动到进入 `TITLE_SCREEN` 主菜单可操作，主要受制于以下瓶颈：
- 早期并发使用无界无名虚拟线程配合内部 `Semaphore`，单次启动产生近两万个虚拟线程条目且调度噪声大；
- `ResourceLoader` 所有打开与目录列举方法持有粗粒度实例锁，导致多线程并行读图与解析退化为串行；
- 纹理后台预加载队列采用纯 FIFO 且单图多次打开文件，前台等待阻塞严重；
- `SpecStore.loadStarmap` 串行加载全部数据表、`rules.csv`、JSON、CSV 与派系/图鉴标签筛选；
- Janino 动态脚本编译同步写磁盘、无并发去重，且内存缓存过早释放于图鉴加载之前。

当前优化体系在严格保留原版模组合并顺序、错误语义与运行安全性的前提下，将上述关键路径全面并行化与无锁化。

---

## 2. 已实现优化项总览

| 领域 | 核心类 / 模块 | 当前状态 | 关键机制 |
| --- | --- | --- | --- |
| 共享启动工作池 | `StartupWorkers`（`sso-core`） | ✅ 已实现 | 有界命名平台池 `SSOptimizer-Startup-<n>`，`clamp(cpus/2, 2, 16)`，15 秒空闲自动回收，仅承接叶子任务并带嵌套调用串行保护 |
| 轻量打点与加载追踪 | `GameFrameTelemetry`、`LoadingTraceContext`、`ResourceLoaderStateMixin` | ✅ 已实现 | 区分根阶段与局部 `SsoLoadStageEvent` 打点；进度条 30fps 绘制节流；线程局部近期资源访问环缓冲与 Spec 重复 ID 冲突溯源报告，主菜单首帧就绪后释放 |
| `ResourceLoader` 无锁快照与目录索引 | `ResourceLoaderMixin`、`ResourceLoaderSnapshot`、`ResourceIndex`、`ClasspathResourceIndex`、`CaseInsensitiveResourceFallback`、`CaseInsensitiveJarResolver` | ✅ 已实现 | 版本化不可变快照 + 锁外构建路由表；支持精确与大小写混合目录列举（`childrenNodes` + `lowercaseChildren`）；类路径非 `.class` 资源索引跳过 100+ JAR 轮询与反斜杠路径重复扫描 |
| 纹理准备 I/O 合并与前台认领 | `TexturePreparationRegistry`、`ParallelImagePreloadQueueTracker`、`ParallelImagePreloadWorker`、`StartupFontTexturePreloader` | ✅ 已实现 | 单调会话代号隔离；单次读取合并探测/解码/压缩校验；`LinkedHashMap` 支持前台 `await` 直接认领未出队图片立即解码；堆预算动态限制在堆上限的 `1/8`（128 MiB ~ 1 GiB） |
| 41 任务 Spec DAG 编排 | `SpecLoadScheduler`、`SpecStoreMixin`、`SpecSpreadsheetPreloader` | ✅ 已实现 | 命名虚拟线程 `SSOptimizer-SpecDag-` + 信号量限流与快速失败中止，完整编排 `loadStarmap` 全部 41 个 Spec 任务及依赖边 |
| 高性能 JSON 解析引擎 | `FastJsonParser`、`JSONObject`、`JSONArray`、`SsoJsonAccess`（`modules/common/sso-json`） | ✅ 已实现 | 单遍零锁扫描，完整兼容 2010 版 `org.json` 宽容语法，同遍跳过 `#` 行注释，配线程局部键缓存与查表终止符 |
| 高性能 CSV 解析与模式行映射 | `FastCsvParser`、`FastCsvLoader`、`CsvParserMixin`、`StringKeySchema`、`SchemaStringMap`（`sso-util`） | ✅ 已实现 | `char[]` 裸索引扫描 + 共享列模式 `SchemaStringMap`（常规每行仅单个 `Object[]` 零哈希槽位写入，预留 `fs_rowSource` 槽位，遇模式外键再升格为 `StringMap`） |
| Spec JSON 滑动窗口预解析 | `SpecJsonPreparser`（配 `ShipHullSpecLoaderMixin`、`WeaponSpecLoaderMixin`、`SpecStoreMixin`） | ✅ 已实现 | 基于 `StartupWorkers` 的 4~16 滑动窗口并发预读并解析舰船、武器、舰船系统与派系 JSON |
| `rules.csv` 并行解析 | `RulesParallelLoader`、`RuleCommandClassResolver`、`RuleTokenizer`、`RulesMixin` | ✅ 已实现 | 128 行分块并行解析 `rules.csv` 并按原始行序注册，消除正则反复编译与同触发器 $O(N^2)$ 重名扫描 |
| 有序标签倒排索引 | `OrderedTagIndex`、`FactionTagIndexSession`、`BlueprintTagFilter`、`CodexDataV2Mixin`、`MultiBlueprintItemPluginMixin` | ✅ 已实现 | 同时加速派系 `KnownShipsList` / `KnownWeaponsList` 筛选与图鉴 `MultiBlueprintItemPlugin.getShipIds/getWeaponIds/getWingIds`，保持与原版完全一致的元素顺序 |
| Janino 脚本缓存与 LWJGL 2 归档 | `JaninoScriptCompilerCoordinator`、`DeferredScriptLoadCoordinator`、`Lwjgl2ClassArchive`、`JaninoClassLoaderIClassLoaderMixin` | ✅ 已实现 | 独立 `SSOptimizer-ScriptCacheIO` 后台异步原子写盘、in-flight 同类去重、启动期缓存命中与未命中原因汇总日志、原版 LWJGL 2 类元数据编译兼容；内存缓存与归档延迟至主菜单首帧就绪后统一释放 |
| 并行音频预加载 | `StartupSoundLoadScheduler`、`NativeOggDecoder`（`stb_vorbis`） | ✅ 已实现 | 独立命名平台池并行解码启动音频流，在 `ImpactSoundPlayer.loadSoundSets` 前设置 `STARTUP_SOUND_AWAIT` 汇合点 |

---

## 3. 核心子系统实现细节

### 3.1 共享启动工作池（`StartupWorkers`）与并发职责分层

[StartupWorkers.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/common/concurrent/StartupWorkers.java) 在 `sso-core` 提供有界平台线程池：

- **线程管理**：线程命名为 `SSOptimizer-Startup-<n>`（守护线程，注册进 `ThreadPoolRegistry` 便于 JFR 归类），核心与最大线程数均为 `Math.clamp(availableProcessors / 2, 2, 16)`，启用 `allowCoreThreadTimeOut(true)`（空闲 15 秒自动回收，进入游戏后零常驻资源占用）。
- **防死锁分层**：
  - `StartupWorkers` 仅承接叶子任务（图集解码与合成、CSV/JSON 预解析、`rules.csv` 分块解析、图片预加载、Janino 预热等），其 `forEachBounded` 入口在检测到当前线程已处于池内时会自动降级为串行执行并记警告，杜绝池内嵌套等待死锁；
  - 需要等待子任务的协调入口（如 `SpecLoadScheduler` 使用命名虚拟线程 `SSOptimizer-SpecDag-`，`AtlasPrepareSession` 协调线程）独立于 `StartupWorkers` 运行；
  - `SharedFrameWorkers`（Stride）专用于帧内 CPU 批处理，`StartupSoundLoadScheduler` 与 `SSOptimizer-ScriptCacheIO` 各自维护专用命名平台线程，职责互不混杂。

### 3.2 `ResourceLoader` 无锁快照与大小写混合目录列举

[ResourceLoaderMixin.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/mixin/loading/ResourceLoaderMixin.java) 与 [ResourceLoaderSnapshot.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/resource/ResourceLoaderSnapshot.java) 彻底拆除了读路径上的实例大锁：

- `resourceSpecs` 包装为 `ResourceIndex.TrackedList`，维护递增版本号；读路径读取 `volatile ResourceLoaderSnapshot`，版本号变更时仅在极短锁内拷贝 `ResourceSpec[]`，在锁外构建 `ResourceIndex.RouteTable` 与 `ResourceLoaderRouteFallback` 并复核版本发布。
- `openResource`、`openResourceStreams`、`getResourceFile`、`getResourceLastModified`、`getPathsInDir`、`getSubdirectories` 全程无锁执行，同时完整保留 `ResourceLoaderThreadState` 线程局部过滤与原版异常语义。
- **大小写混合目录列举与 Linux 兼容**：`ResourceIndex` 的 `childrenNodes(relDir)` 依次查找精确相对路径、小写路径与 `lowercaseChildren` 映射表，在大小写敏感文件系统上也能正确合并列举模组中大小写混合的子目录内容；`openStream` 失败时由 `CaseInsensitiveResourceFallback` 处理大小写容错，模组 JAR 路径由 `CaseInsensitiveJarResolver`（`StarfarerLauncherJarPathMixin`）解析。
- **类路径资源索引（`ClasspathResourceIndex`）**：对 `LaunchClassLoader` 的类路径 URL 构建非 `.class` 资源快照索引；含反斜杠路径直接过滤掉 JAR 条目查找，常规游戏数据与贴图查找跳过上百个模组 JAR 轮询。

### 3.3 41 任务 Spec DAG 与解析流水线

[SpecStoreMixin.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/mixin/loading/SpecStoreMixin.java) 在 `loadStarmap` 中首先注册插件脚本并经 `SpecSpreadsheetPreloader.preloadCriticalChain()` 预读关键链 CSV，再通过 [SpecLoadScheduler.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/spec/SpecLoadScheduler.java) 调度 **41 个 Spec 加载任务**：

- **无前置依赖的并行任务（26 个）**：`styles`、`missions`、`hullmods`、`events`、`abilities`、`terrain`、`pings`、`intelTags`、`planetData`、`soundSets`、`personalities`、`personNames`、`commodities`、`specialItems`、`descriptions`、`sectorConfig`、`aptitudes`、`battleObjectives`、`customEntities`、`marketConditions`、`submarkets`、`industries`、`personMissions`、`barEvents`、`starmapLocations`、`rules`；
- **关键依赖链与汇合任务（15 个）**：`projectiles`、`hulls`、`weapons`、`weaponData`、`shipData`、`skins`、`wings`、`shipSystems`、`simulationVariants`、`variants`、`skills`、`factions`、`campaignData`、`titleVariants`、`procgen`。

各任务内部配合四项核心解析加速：
1. **`sso-json`（`FastJsonParser`）**：单遍字符扫描解析 `JSONObject` / `JSONArray`，同遍过滤 `#` 注释，避免中间字符串拼接与正则开销；
2. **`FastCsvParser` + `SchemaStringMap`**：每份 CSV 共享一份不可变 `StringKeySchema`，每行数据用 `SchemaStringMap` 直接按列槽位写入单个 `Object[]` 数组（并预留 `fs_rowSource` 可选槽位供行来源标注），消除大量 `HashMap` 节点分配与键哈希计算；
3. **`SpecJsonPreparser`**：以 `clamp(StartupWorkers.defaultParallelism() * 2, 4, 16)` 的滑动窗口提前并发读取并解析舰船、武器、舰船系统与派系 JSON，由主任务按原始文件顺序消费，并同步搬运捕获的 `LoadingTraceContext` 访问轨迹；
4. **`RulesParallelLoader`**：对行数达到 `256` 以上的 `rules.csv` 按 128 行切块（先行在 `SpecDag` 线程预热 `RuleCommandClassResolver` 命令类快照），使用 `StartupWorkers` 3/4 槽位并发解析，最后按原始行序写入规则表并查重。

### 3.4 有序标签倒排索引（派系与图鉴）

`OrderedTagIndex` 为舰船、武器和战机联队建立「标签 -> 按原始注册顺序排列的下标数组」倒排索引，同时在两处热点生效：

- **派系加载（`FactionTagIndexSession`）**：在 `SpecStoreMixin` 的 `factions` 节点启动时打开索引会话，加速 `KnownShipsList`、`KnownWeaponsList` 等正向标签筛选并保持与原版完全一致的条目顺序；
- **图鉴反向关联（`BlueprintTagFilter`）**：经 `CodexDataV2Mixin`（包住 `CodexDataV2.linkRelatedEntries()`）与 `MultiBlueprintItemPluginMixin` 替换 `getShipIds`、`getWeaponIds`、`getWingIds`，以单遍倒排查表替代原版在 `ArrayList` 上反复 `Iterator.remove()` 的 $O(N^2)$ 开销。

### 3.5 Janino 脚本缓存、`Lwjgl2ClassArchive` 与主菜单释放时机

- **异步原子写盘与并发去重（`JaninoScriptCompilerCoordinator`）**：
  - 缓存校验以各顶层类自身源码 SHA-256 为准，编译生成并完成 `RenderThreadRedirector.redirectAll` 后，将磁盘缓存写入提交给专用单线程执行器 `SSOptimizer-ScriptCacheIO`（15 秒空闲回收），经 `AtomicFileWriter` 原子替换避免前台阻塞与并发截断；
  - 维护 `IN_FLIGHT_WARMUP` 映射实现预热与前台同类名编译去重，共享重定向后的字节码而不持有类加载锁阻塞等待；
  - 记录细粒度 `CacheStats`（`inMemoryHits`、`warmupDedupHits`、`diskHits`、`missFileAbsent`、`missHashMismatch`、`missNoSource`、`missReadError` 与异步写盘成功/失败数）。
- **LWJGL 2 编译期元数据兼容（`Lwjgl2ClassArchive`）**：
  - 通过 `JaninoClassLoaderIClassLoaderMixin` 拦截 Janino 对 `org.lwjgl.*` 描述符的查找，直接读取原版 `lwjgl.jar` 与 `lwjgl_util.jar`（可通过 `-Dssoptimizer.janino.lwjgl2.jars` 覆盖）中的 `.class` 字节码构造 `ClassFileIClass`（不向 JVM 加载任何 LWJGL 2 类），同时修复旧版 Janino 读取 `ConstantValuePoolInfo` 未按基本类型拆包常量的问题。
- **延迟至主菜单首帧就绪后释放**：
  - `ResourceLoaderStateMixin` 在 `init()` 返回时不再立即清空内存缓存，而是向 `GameLoadingState.addTitleScreenReadyHook(...)` 注册两项回调：`JaninoScriptCompilerCoordinator::onTitleScreenReady`（打印汇总日志并释放 `IN_MEMORY_CACHE`、`TOP_LEVEL_SOURCE_HASHES` 与 `Lwjgl2ClassArchive` 缓存）以及 `LoadingTraceContext::endStartupSession`（清空启动期 Spec 来源表与线程局部访问记录）。这保证了主菜单前的图鉴加载阶段仍可命中内存脚本缓存，并保留完整的启动期错误溯源能力。

### 3.6 加载诊断追踪与日志折叠（`LoadingTraceContext`）

[LoadingTraceContext.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/common/logging/LoadingTraceContext.java) 配合 `VanillaLogNoiseConfigurator` 解决多线程并发加载下「报错难以定位具体模组文件」的问题：

- 启动期由 `ResourceLoaderStateMixin` 开启追踪，每条加载线程维护容量为 16 的近期资源访问环缓冲（`AccessRing`）、当前任务名、当前加载项标签、当前 CSV 行来源以及全仓 Spec 注册来源登记表 `SPEC_ORIGINS`；
- 默认关闭 `log.loadingDetail` 时折叠高频单文件常规加载日志，一旦任意 Spec 任务或加载流程抛出异常或触发重复 ID 冲突，自动格式化输出包含异常类型、任务名、线程名、首次与冲突注册来源、CSV 行来源、近期访问资源链及被折叠日志的完整诊断报告。

---

## 4. 启动相关配置项

| 配置键（`SsoConfigSchema`） | 默认值 | 生效方式 | 说明 |
| --- | --- | --- | --- |
| `loading.lazyTexture` | `true` | 重启生效 | 纹理按需驻留与懒加载，结合 `TexturePreparationRegistry` 预解码 |
| `loading.scriptCache` | `true` | 重启生效 | 启用 Janino 脚本字节码磁盘缓存与异步写入 |
| `loading.deferredScriptLoading` | `false` | 重启生效 | 默认关闭；开启后仅优先初始化全局插件与模组入口类，其余普通脚本转为后台低优先级预热（可能与依赖普通脚本静态初始化块的模组冲突） |
| `loading.scriptSandbox` | `true` | 重启生效 | 将模组 JAR 纳入原版 `ScriptClassLoader` 安全检查 |
| `loading.parallelSound` | `true` | 重启生效 | 启动期并行预加载并解码音频资源 |
| `loading.specPrefetchMb` | `512` | 重启生效 | 启动期异步预读 `data/` 配置文件的内存预算上限（`0..2048 MiB`） |
| `log.loadingDetail` | `false` | 即时生效 | 关闭单文件加载日志折叠，完整输出每条加载记录 |
| `profiler.autoStartup` | `false` | 重启生效 | 进入加载阶段自动开启 JFR 采样，首次进入主菜单首帧可交互时自动停止并导出 |

---

## 5. 历史基线与后续观测方向

2026-12-28 改造前（基线 `7b0d4fd1`，102 个启用模组，`build=dev`）的 JFR 起点至进入 `TITLE_SCREEN` 耗时基线：
- Linux（9950X / RX 7900 XT）：常规中位 `10.71 s`，集中重编译样本 `18.04 s`；
- Windows（i5-12500H / Iris Xe）：`33.93 s`，其中旧 `ResourceLoader` 锁等待达 `22.05` 线程秒，`TexturePreparationRegistry.await` 阻塞 `4.48 s`，同步写盘与类资源扫描占显著比例。

上述主要热点均已在当前实现中消除。后续若需进一步压榨冷启动时间，可通过 `profiler.autoStartup = true` 采集新一轮双平台 JFR 录制，重点观测：
- `LaunchClassLoader` / `RfbSystemClassLoader` 在类定义与类路径元数据查找上的残余锁竞争（核心侧已通过 `ClasspathResourceIndex` 消除非 `.class` 资源轮询）；
- 外部优化子模组（如 `mods/sso-graphicslib` 中的法线贴图候选收集，独立于核心维护，核心不引入第三方模组特化分支）。
