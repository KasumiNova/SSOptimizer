# SSO 启动加载优化实施计划

2026-12-28 · 规划中 · 代码基线 `7b0d4fd1` · 适用于 dev 与 obf

目标是缩短从启动到主菜单可操作的时间，同时避免首场战斗卡顿、显存或内存峰值失控和后台线程争抢。所有时间改善均以实机复测为准。

## 一、实施顺序与范围

本计划按收益排序分两阶段执行。第一阶段（P0）覆盖所有已知关键路径瓶颈；第二阶段（P1）在 P0 全部完成后基于新 JFR 录制重新排序，再决定具体实施项。与启动主路径无关的模块线程（如 `DebugServer`、`XStreamReferenceIdHelper`、`ArchiveRemapper`、`FontPickerDialog`、`RenderQueueImpl` 等）不在本计划范围内。

| 批次 | 工作 | 前置条件 | 核心目标 |
| --- | --- | --- | --- |
| P0.0 | 轻量启动打点与共享启动工作池 | 当前版本 | 补齐并行子阶段与主菜单可交互打点；在 `sso-core` 提供一个有界、带名称的共享平台工作池来承接启动期的叶子任务，消除海量无名虚拟线程 |
| P0.1 | `ResourceLoader` 锁拆分与不可变快照 | P0.0 | 缩小 `ResourceLoaderMixin` 实例锁范围，把文件打开、列举、路由表构建移出锁 |
| P0.2 | 纹理准备 I/O 合并与前台插队 | P0.1 | 消除单张图片的多次重复打开，支持前台 `await` 对未开始项优先插队或直接认领 |
| P0.3 | Faction 有序标签索引 | P0.0 | 为舰船和武器建立标签到原序号的倒排索引，加速派系 `KnownShipsList` / `KnownWeaponsList` 筛选 |
| P0.4 | Janino 脚本缓存生命周期与异步写盘 | P0.0 | 推迟内存缓存释放至图鉴/菜单就绪后，写磁盘改为后台异步原子写入，补充同类名编译去重与命中统计 |
| P1（候选） | 剩余热点（位图字体、CSV/JSON、类加载器资源发现锁、法线候选、图鉴反向关联） | P0 完成后重测 | 根据 P0 完成后的新 JFR 排名，优先推进仍在关键路径上的高收益项（重点评估类加载锁与图鉴反向关联） |

## 二、历史基线参考

2026-12-28 的 9 份 `build=dev` 录制（Starsector 0.98a-RC8，102 个启用模组）记录了从 JFR 起点到首次进入 `TITLE_SCREEN` 的耗时：

| 场景 | 历史耗时 | P0 参考目标 |
| --- | ---: | ---: |
| Linux（9950X / RX 7900 XT，常规 7 份） | 中位 10.71 s | 8 s 左右 |
| Linux（20:15:57，0.8.2，集中重编译） | 18.04 s | 13 s 左右 |
| Windows（i5-12500H / Iris Xe，22:10:14） | 33.93 s | 25 s 左右 |

历史录制暴露了一个突出问题：`VtWorkers` 使用 `Executors.newVirtualThreadPerTaskExecutor()`，图集解码、Variant 解析、武器 JSON 预读、目录扫描和脚本预热都会先把几千个任务提交成无名虚拟线程，再在任务内阻塞于 `Semaphore`，导致单次启动录制产生 19,000 至 25,000 个无名虚拟线程条目。因此将共享启动工作池提前到 P0.0 优先处理，既能直接减少线程和任务创建开销，也让后续各批的 JFR 分析保持清晰。

## 三、P0 详细设计

### P0.0 轻量启动打点与共享启动工作池

#### 1. 轻量启动打点（不改动 `tools/profile` 全栈）

- 在 [GameFrameTelemetry](../../modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/common/profiler/GameFrameTelemetry.java) 中保留根阶段 `RESOURCE_LOADER_INIT`，同时新增独立的局部阶段接口（返回句柄，在 `finally` 中闭合），避免并行子阶段覆盖全局 `activeRootLoadStage`。
- 为资源索引、Spec DAG 关键节点、音频等待、图集准备、脚本加载、Codex 等关键区间补充局部 `sso.LoadStage` 打点，异常或取消路径同样闭合事件。
- 在 [ProfilerRecorder](../../modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/common/profiler/ProfilerRecorder.java) 和标题状态中补齐主菜单首帧可交互标记，避免自动录制在 `TITLE_SCREEN` 刚进入、图鉴或首帧尚未完成前就提前截断。
- 复用现有 `sso-profile` CLI 与 Web 工具，不修改 `tools/profile` 的 Rust/WASM/Web 全栈代码。

#### 2. `sso-core` 共享启动工作池

- 在 `sso-core` 的 `common.concurrent` 包下提供一个有界、带名称的共享平台线程池（`StartupWorkers`），线程命名为 `SSOptimizer-Startup-<n>`，允许核心线程在空闲超时后自动回收（菜单就绪后不常驻），不引入跨模块全局资源预算器或复杂优先级框架。
- **职责分层，避免嵌套等待死锁**：
  - **共享启动工作池只承接叶子任务**：图集图片解码与页面合成、Variant 解析、武器 JSON 预读、目录扫描、图片预加载、Janino 预热与缓存写盘。
  - **会等待子任务的协调逻辑不占用共享工作池槽位**：`SpecLoadScheduler` 的 DAG 节点调度、`AtlasPrepareSession.runPrepare` 等协调入口仍运行在命名虚拟线程或调用线程上，避免工作池满载时等待子任务造成死锁。
- 消除“先把上千个任务一次性提交到无名虚拟线程，再在任务内 `Semaphore.acquire()`”的做法：改为直接提交给有界共享启动工作池，或按固定窗口/分批派发，把并行度限制在提交层。
- `SharedFrameWorkers`（`Stride`）继续专用于帧内 CPU 批处理，不混入任何启动 I/O 或阻塞任务。
- `StartupSoundLoadScheduler` 继续使用现有的独立命名平台池，不强行合并。
- `VtWorkers` 保留给极少量命名轻量并发或调试入口，并支持按明确名称启动虚拟线程，不再产出无名虚拟线程。

### P0.1 `ResourceLoader` 锁拆分与不可变快照

**问题**：[ResourceLoaderMixin](../../modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/mixin/loading/ResourceLoaderMixin.java) 的打开、列举、查询方法均持有实例 `synchronized` 锁，导致多线程并行读取时全部串行，Windows 上图片预加载线程累计等待 22.05 线程秒。

**方案**：
1. 审计 `resourceSpecs` 的写入方式，维护带版本号的不可变快照视图（包含构建好的 `RouteTable` 以及同代 `ResourceSpec[]` 副本），仅在读取或发布快照时持有极短锁。
2. [ResourceIndex](../../modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/resource/ResourceIndex.java) 在短锁内拷贝来源列表，在锁外构建路由表与目录索引，发布前复核版本号，防止旧代构建结果覆盖新代。
3. 将 `openResource`、`openResourceStreams`、`getResourceFile`、`getResourceLastModified`、`getPathsInDir`、`getSubdirectories` 等方法的文件打开、目录枚举和指纹探测全部移出实例锁，确保 `ResourceLoaderRouteFallback` 和 `openResourceStreams` 使用同代快照。
4. 完整保留原有一次性来源过滤（`ResourceLoaderThreadState`）、排除标志、大小写匹配、同名优先级、多流顺序、调用方关流责任与异常类型。

### P0.2 纹理准备 I/O 合并与前台插队

**问题**：Windows 录制中 `TexturePreparationRegistry.await` 阻塞 991 次、累计 4.48 秒。原因有两点：一是 [ParallelImagePreloadQueueTracker](../../modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/decode/ParallelImagePreloadQueueTracker.java) 使用纯 FIFO 队列，前台请求的纹理排在队尾时必须干等前面数百张图解码完成；二是 [ParallelImagePreloadWorker](../../modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/decode/ParallelImagePreloadWorker.java) 对同一张图片先后执行指纹探测、读头、完整解码和压缩哈希计算，重复打开文件 2 到 4 次。

**方案**：
1. **合并单图 I/O**：一次打开读取必要字节或头信息，复用同一次读取的数据完成尺寸判定、像素解码和（开启压缩时的）SHA-256 计算，消除重复打开文件。
2. **前台按需插队与认领**：当 `TexturePreparationRegistry.await(path)` 请求某个已排队但尚未开始解码的路径时，优先从等待队列中直接摘出并由前台或高优通道立即执行，不再排在后台队列末尾干等；若已有工作线程正在处理则直接等待其完成。
3. **简单会话隔离**：为准备注册表增加单调递增的会话代号，`clear()` 推进代号并释放未消费缓冲，阻止旧会话未结束任务写入新会话。
4. 不引入多消费者引用计数系统或头信息/字节/像素三级需求状态机，保持现有单生产者到单消费者的清晰所有权模型。

### P0.3 Faction 有序标签索引

**问题**：Spec DAG 汇合中派系加载处于尾段（Linux 约 0.40 到 0.58 秒，Windows 约 1.35 秒），每个派系都在全量舰船和武器 Spec 列表中反复线性扫描匹配标签。

**方案**：
1. 在 [SpecStoreMixin](../../modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/mixin/loading/SpecStoreMixin.java) 中 `factions` 节点的前置依赖（`shipSystems`、`weaponData`、`hullmods`、`variants`、`commodities`）全部完成后，建立该批次舰船与武器的标签到原序号有序倒排索引。
2. 在派系加载的 `KnownShipsList`、`KnownWeaponsList`、`ShipsWhenImportingList` 查询路径中，先用正向标签条件按倒排索引取有序候选集，再按原顺序执行其余排除条件、显式 ID、继承和去重判断；无正向标签限制时回退全集扫描。
3. 核对每个派系的最终列表与原版逐项顺序一致，并测量建表成本与实际净收益；若净收益不明显则不合入。

### P0.4 Janino 脚本缓存生命周期与异步写盘

**问题**：
1. [ResourceLoaderStateMixin](../../modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/mixin/loading/ResourceLoaderStateMixin.java) 在 `init()` 返回时立即调用 `JaninoScriptCompilerCoordinator.releaseInMemoryCache()`，早于主菜单前的 Codex 阶段，导致图鉴加载脚本时内存缓存已清空。
2. [JaninoScriptCompilerCoordinator](../../modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/spec/JaninoScriptCompilerCoordinator.java) 在前台线程中同步计算源码 SHA-256 并同步执行 `Files.write(..., TRUNCATE_EXISTING)`，阻塞前台（重编译样本中占约 2.4 秒）且在并发预热与前台同时写同一个缓存文件时存在截断损坏风险。
3. 预热与前台缺少同类名并发去重，且缺少启动期缓存命中与未命中原因的汇总统计。

**方案**：
1. 将内存缓存释放时机推迟到图鉴完成、主菜单可交互之后（同步检查 `Lwjgl2ClassArchive` 的释放时机）。
2. 将磁盘缓存写入改为后台异步任务（提交到共享启动工作池），复用 `AtomicFileWriter` 做原子替换，并复用编译阶段已计算的顶层类源码哈希，避免前台阻塞与并发写坏文件。
3. 为正在编译的同类请求增加轻量 in-flight 去重，避免预热和前台同时编译同一个脚本类（不共享已定义的 `Class`，只共享重定向后的字节码，且不持有类加载锁等待预热）。
4. 补充一次启动的汇总日志，统计内存命中、磁盘命中、未命中重编译及失败原因计数，便于快速定位缓存失效根因。
5. 不重写跨加载器定义域隔离复合键，也不引入依赖图摘要系统。

## 四、P1 候选热点（P0 完成后重评）

P0 全部完成后，基于新一轮 Linux 和 Windows 录制结果，按新关键路径占比从以下候选中择优实施：

- **P1.3 类资源发现与加载锁**：评估 `RfbSystemClassLoader` 在 `ArchiveClassPath` 与 `NamedLoaderUrls` 中的重复枚举与锁竞争（历史 Windows 约 3.10 秒），仅缓存有序资源候选，严格保留原类加载语义与动态追加失效。
- **P1.5 图鉴反向关联**：为已注册的 Spec 建立蓝图到有序舰船 ID 的反向映射，优化 `MultiBlueprintItemPlugin.getShipIds`（Linux 约 0.23 到 0.27 秒）。
- **P1.4 法线贴图候选**：在 `mods/sso-graphicslib` 中优化首次 `ssoGlib$collectSpecCandidates` 的重复派生计算（约 0.35 到 0.40 秒），核心不增加第三方模组分支。
- **P1.1 位图字体**：扣除 P0.2 纹理优化后的 `BitmapFontManager.loadFont` 解析开销，按来源与覆写配置复用不可变解析数据。
- **P1.2 CSV 与 JSON**：仅在 P0 后仍确认处于关键路径时，再针对被重复读取的静态内容做字节或不可变结构复用，严格保持原有错误位置与模组合并顺序。

## 五、验证与交付节奏

1. **每批开发验证**：
   - 为算法与结构解析逻辑编写所属模块单元测试（遵循 `spec-jvm-conventions`）。
   - 运行受影响模块测试、`:modules:platform:sso-app:compileJava` 与 `verifySubsetReobf` 混淆映射一致性检查。
   - 在本机跑单次启动与 JFR 核验，确认阶段耗时、线程命名与日志无异常回归。
2. **整组 P0 验收**：
   - 在 Linux 工作站与 Windows 笔记本两台设备上，固定模组清单、缓存状态和游戏配置，对比优化前后的启动墙时、关键路径分布、峰值内存、图鉴打开表现和首场战斗帧时间。
   - 合入时清理临时代码、无引用映射和废弃配置。
