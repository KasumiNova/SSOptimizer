# JFR 性能分析器设计与实施计划

**状态**　P0 已完成，P3 游戏端观测代码与状态机/JFR 读回单测已完成（待实机录制与开销验收），下一步进入 P1 Rust 统一内核　｜　**日期**　2026-12-27　｜　**SSOptimizer 参考版本**　0.7.0（`18064681`）

本文供分析器、游戏端采集、前端与 Agent 工具的开发者共同审阅。第 2 节记录已经核实的能力，第 11 节定义阶段顺序与交付条件，正式 CLI 命令名为 `sso-profile`。

## 1. 产品决策

玩家在浏览器里打开网页，拖入本地 `.jfr.zst`、`.jfr` 或实验性 `.ssojfr` 即可查看性能数据。开发者可以在同一页面让浏览器 Agent 协助调查，也可以在终端、代码 Agent 和 CI 中直接分析原文件。三种入口对同一查询给出可核对的相同结果。

| 决策 | 约束与理由 |
| --- | --- |
| 静态 Web 是完整产品 | GitHub Pages 子路径分发页面、Worker、WASM 和公开资源。内置轻量中英双语 i18n（跟随浏览器语言并支持手动切换）。网页分析不要求安装 JVM、扩展或本地服务，不向站点上传录制 |
| Rust 共享分析内核 | 同一套解析、符号、归类、统计和查询代码编译到 WASM 与原生目标。Java 25 负责游戏端采集，JDK 消费 API 作为独立校验依据 |
| Agent 采用 A + C（C 优先） | C 为原生 CLI 与 MCP stdio，在 P2 优先完整交付并立即服务开发与 CI；A 为当前网页中的 WebMCP，共享同一查询协议与权限模型，在 P2 后期或独立里程碑按正式浏览器 API 跟进。首版不做诊断摘要导出，优先引导玩家提供完整 `.jfr` 保留全部原始证据 |
| 通用 JFR + 默认 Starsector 分析 | 识别游戏事件或匹配映射后增强显示。普通 JVM 录制仍能使用线程、调用树、火焰图、分配、锁、GC 和对比功能 |
| SectorBench 为可选扩展 | 单独导入、独立版本与测试。无扩展时基础帧分析、战斗推进速度、Agent 工具和构建均可独立工作 |
| 可验证的性能结论 | 每项结果附带选区、单位、分母、证据来源和缺失项。样本、持续时间、计数与推断分栏显示 |

**首个完整版本的边界**为录制完成后的本地分析、两份录制对比、游戏端观测事件与 A + C。实时附加 JVM、远程托管录制、任意第三方代码插件、跨机器共享会话和 GPU 硬件计时另行评估。首版保留 GPU 证据缺失提示。

### 1.1 三条用户路径

1. **玩家调查卡顿。** 导入战斗 JFR，查看采集覆盖情况，选中最慢帧或一段连续卡顿，沿等待目标跳到前一提交，展开回放热点。旧录制缺少帧事件时，直接进入可用的时间区间和调用栈分析。
2. **浏览器 Agent 协查。** 玩家选择允许分析的录制并启用本页工具。Agent 读取当前选区、比较窗口、反查调用者，最后按用户意图把页面定位到对应证据。关闭授权后工具失效。
3. **开发与回归。** CLI 以同一查询检查两个构建，或由本地 Agent 通过 MCP 连续下钻。比较结果说明场景与采集差异，CI 只有在显式配置回归规则且数据可比时才判定性能回退。

### 1.2 审阅导航

| 关注点 | 章节 |
| --- | --- |
| 现在可以分析什么、还缺什么 | 2、5 |
| 内存、索引、时间精度、混淆映射 | 3、4 |
| 分母、慢帧、等待和因果关系 | 6 |
| 页面联动、用户操作 | 7 |
| WebMCP / CLI / MCP 工具与样例 | 8、9 |
| 扩展、发布、验收与决策清单 | 10、11、12 |

## 2. 已验证的基线

### 2.1 现有录制入口

| 入口 | 已有行为 | 设计影响 |
| --- | --- | --- |
| `sso-core / ProfilerRecorder.configureRecording` | 标准模式用 AP 抓 CPU 和 Wall，JFR 同步业务与 JVM 事件。Windows 用 JDK 执行事件 | 256 MiB 只约束 JDK 部分。按块解析，AP 块与 JDK 块时间可重叠 |
| 录制目标与事件档位 | 仅事件、执行、分配、锁、追踪和硬件计数等目标独立于业务档位 | 核对 [采集方式](../../tools/profile/README.md#选择采集模式) 与 [精度对照](../../tools/profile/docs/sampling-precision.md)，不可根据请求周期推断实际命中率 |
| `sso-automation / BenchmarkProfiler` | async-profiler 另行输出 JFR 与折叠栈 | 按实际元数据识别事件及权重。不能对不同采样器强套同一统计规则 |
| `sso-core / AppDriverMixin` | 记录启动、进入状态与退出，`AppState.traverse()` 覆盖状态运行过程 | 可作场景标签，不能据此划分单帧 |
| `flare2d-glbridge / Display.update` 与 `RenderQueueImpl` | 帧中可分段提交，帧尾可能等待上一受跟踪提交。最小化和恢复期间可能跳过呈递或额外同步 | 分开记录游戏帧、提交、回放、呈递和实际等待目标 |
| `stride / StrideSchedulerImpl` | 调度线程也可通过 `drainSlot` 参与计算，再进入 `waitForCompletion` | 任务执行、汇合等待、空闲分开核算 |

#### 录制归档与还原

游戏内手动与自动录制使用[报告压缩设置](../../tools/profile/README.md#录制格式与导出)。默认 `zstd` 将完整 JFR 顺序写入带校验和的标准 Zstd 6 帧，无自定义文件头。等 JDK 和 AP 完成写入后，单个低优先级后台线程串行归档。临时文件解压后必须与源文件逐字节一致，通过 `AtomicFileWriter` 发布并确认源文件未变化后才删除原件。正常退出在录制锁外等待队列完成。

仅显式选择 `shuffle` 时生成实验性 SSOJFR v1。整数头字段采用大端序。文件以 `SSOJFR 00 01`（六个 ASCII 字节和两个版本字节）及原始字节数 u64 开始。每个 JFR Chunk 独立切分为最多 4 MiB 的原始块。每块先写四个 u32，依次为原始长度、重排长度、压缩长度和 CRC32，再写一个 Zstd 6 帧。CRC32 覆盖包含当前块在内的剩余原始字节数 u64 和当前块的原始字节，用于检查块顺序和内容。

重排数据依次存放组数、顺序表字节数、原始顺序的组号表，以及每组的行宽、行数和数据。整数用低位在前的无符号七位变长编码。按事件类型与字节宽度分组，至少 32 行且行宽不超过 256 字节时按列存储，其余按行存储。Chunk 头和跨块续片保留原始字节。还原时按组号表依次取出每组下一行，保留 JFR 原有填充与事件顺序。

Web Worker 与原生工具通过文件头识别格式，共用 Rust 解压、逆重排和校验逻辑。解压后以原始 JFR 偏移逐 Chunk 建索引。压缩流截断或校验不符时拒绝导入。Web 导出时从源文件重新读取完整字节，避免按已索引的事件重建录制。

### 2.2 浏览器可行性试验

本地 Chromium 中使用独立 Worker 运行 `jfrview 0.2.0` 的 `interpret_jfr(bytes, true)`，以 JDK `jfr summary` 对照。下表为单次探针结果，耗时包含读取文件与提取样本，不含完整索引、UI 及 WASM 初始化。

| 录制 | 文件字节 | Java 样本 | Native 样本 | 提取总数 | 用时 | 返回后 WASM 线性内存 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 战役 | 1,425,709 | 4,425 | 14,393 | 18,818 | 186 ms | 65 MiB |
| 启动 | 2,460,636 | 12,860 | 9,611 | 22,471 | 181 ms | 74.8 MiB |
| 战斗 | 29,050,380 | 397,657 | 283,176 | 680,833 | 3,134 ms | 909.5 MiB |

战斗文件的三个 Chunk 分别在独立 Worker 中解析，得到 266,363、357,044、57,426 条样本，合计仍为 680,833。各 Worker 返回时的最大线性内存为 577.19 MiB，三段耗时合计 3,416 ms。该数字没有包含合并索引和浏览器进程总内存。样本数量吻合只证明基础可行性，不能证明线程、时间、符号和自定义事件都正确。该版本公开接口只给出样本栈和帧名，无法直接满足时间轴数据规范。

战斗录制 `combat_20261227_205645.jfr` 中未见 `ThreadPark`、`JavaMonitorEnter` 和逐帧事件。第 9 节以此录制验证区间热点，并要求对逐帧和等待查询返回证据不足。原始玩家录制只在本机使用。

## 3. 组件与数据流

```text
本地文件选择 ──→ React / TypeScript ─┬─ 用户界面
                                  └─ WebMCP 工具
                                          │ 同一页面的查询调度
                                          ▼
                                     Web Worker
                                          │ WASM
                                          ▼
JFR → 事件解码 → 规范化索引 → 符号与语义 → Rust 查询内核 ← 原生 CLI / MCP stdio
                 ↑                    ↑
            游戏观测事件         可选映射与扩展数据
```

确定放在本仓库 `tools/profile/` 下独立构建，通过独立 GitHub Actions 工作流、独立版本 tag（如 `profile-v*`）与 GitHub Pages 子路径发布。SSO 游戏端无需依赖 Cargo、Node.js 或分析器产物，常规 Gradle 构建不拉起工具构建。

| 路径 | 所有权 |
| --- | --- |
| `crates/jfr/` | Chunk、元数据、常量池、字段类型与事件解码。提供带偏移的结构错误 |
| `crates/core/` | 列式存储、时间与栈索引、查询、能力描述、统计和差异计算。不得依赖 DOM、文件路径、MCP 或游戏类 |
| `crates/starsector/` | 识别约定事件、构造帧与等待关系、符号映射、业务归类。只依赖通用模型 |
| `crates/wasm/`、`crates/cli/` | 分别管理浏览器资源与原生文件会话，组装相同的查询和分析模块。CLI 同时提供 stdio 子命令 |
| `web/` | Vite 构建，React 管理交互，Worker 持有 WASM。Canvas 2D 绘制时间轴与火焰图，虚拟列表承载调用树 |
| `schemas/`、`fixtures/` | 事件词典、导出的查询 JSON Schema、已脱敏的合成样例和期望值。查询定义以 Rust 类型为准，CI 校验生成结果 |
| `extensions/sectorbench/` | 可独立移除的报告识别、时间对齐、额外轨道与对照面板 |

### 3.1 解析器选择与移植条件

P0 先对可按元数据读取任意事件的现成 Rust 解析库（包括 `jfrs` 和 `jfr`）做限时探针。对相同样例验证 WASM 单线程编译、JDK 25 与 async-profiler 事件、多 Chunk、常量池引用、方法描述符、自定义事件、丢失事件、截断容错、许可证以及 29 MiB 战斗样本的内存水位（目标 WASM 线性内存 ≤ 384 MiB）。`jfrview` 仅为试验基线。若候选库在正确性或内存预算上不达标，立即转为自研流式 JFR v2.x 解码器（`crates/jfr`），按 Chunk 流式读取并直写列式索引，只保留一条通过验收的生产解码路径。

以 JDK `RecordingFile` 逐条导出的参考记录对照事件名、时间戳、持续时间、线程、栈顶与栈深、字段值和截断标记。每个采样器保留来源与采样单位，按字段结构和录制设置解释。没有可靠来源的事件可浏览原始类型和计数，不能据名称猜测 CPU 时间。

### 3.2 导入与内存所有权

1. 选择文件后创建独立会话。Worker 持有 `File`，按头部和 Chunk 边界使用 `slice` 读取。原生端以相同范围顺序读取。先校验签名、版本、偏移、长度和总预算，再分配内存。
2. 每个 Chunk 解码元数据、检查点与常量池，按需追踪引用。事件类型、线程、方法、栈的原始 ID 不能跨 Chunk 直接相等。重建所需上下文后转换到录制内的稳定 ID。
3. 逐事件写入列式索引。符号字符串只保留一份，调用栈使用 `(parentStackId, methodId, location)` 共享节点。保存行号或字节码偏移、帧类型与栈截断状态。释放临时解码页，禁止长期保留整份展开的 JS 对象树。
4. 排序后发布不可变索引版本。可先展示已解码范围，但必须标明进度和缺口。迟到事件允许更新旧时间桶。全量导入完成前禁止给出全局 Low、完整等待比例和回归结论。
5. Worker 只返回当前视口、分页、聚合或可转移的绘图数组。JS 不长持有可能因 WASM 内存增长失效的视图。连续拖动取消旧查询，按 `requestId + revision` 丢弃迟到响应。
6. 两份文件对比共享浏览器总预算。预估峰值包括持久索引、当前解码页、查询工作区与跨端副本。先淘汰重算成本低的缓存，仍不足则停止导入并返回 `RESOURCE_LIMIT`，保留已完成会话。报告受限阶段与已处理范围，不能静默截掉样本。
7. 关闭录制或取消导入时撤销相关查询、句柄和文件引用。长循环分批让出 Worker 事件循环，取消时丢弃未发布数据。默认只用内存，用户明确启用本地缓存后才可将索引写入 OPFS，IndexedDB 记录目录。缓存可删除，按内容标识、格式、映射和规则版本失效。

首版只依赖单线程 WASM 与独立 Worker。多 Worker 并行解码要单独测量合并成本与峰值，Pages 上不要求共享内存或跨源隔离。

## 4. 规范化模型、时间和符号

### 4.1 最小数据模型

| 记录 | 必备字段与语义 |
| --- | --- |
| Recording | 来源、文件内容标识、时间原点、保留区间、可用事件、采样设置、缺口、构建与映射信息。缺失项显式未知 |
| Thread | 录制内 ID、Java/OS ID、生命周期、名称历史、角色与识别依据。线程名只用于展示与筛选 |
| Method | 类型所属加载域、内部类名、方法名、descriptor、原始与映射名称、匹配状态。无法区分的符号保留歧义 |
| Sample | 相对时间、事件种类、采样目标线程、栈 ID、权重与单位、原始事件定位。JDK 执行采样取 `sampledThread` |
| Span / Point | 起止或瞬时时间、记录线程、事件类型、载荷、原始 `chunk + offset`。跨窗持续事件保留完整端点 |
| Frame / Submission / Batch | 会话内稳定标识、所属阶段、起止、状态。关联边独立记录，支持一帧多提交、续跑和跨帧依赖 |
| Counter | 时间、来源、单位、瞬时值或增量、有效区间。缺值和数值零分开 |
| Evidence | 录制、索引版本、窗口、过滤器、来源、原始事件或聚合查询定位、覆盖情况 |

录制原点为首个保留 Chunk 的起始时间。按 Chunk 头的 tick 基准与频率做整数换算，持续时间按同一时钟转换，保留原始时间以核对。会话内统一使用相对纳秒，范围为左闭右开 `[startNs,endNs)`。JSON 中时间、64 位计数及 ID 使用十进制字符串或不透明字符串，不经过 JavaScript 浮点数往返。跨录制对比使用显式场景锚点或各自相对窗口。

按线程和事件类型建立有序采样列、持续区间索引和多级时间桶。持续事件索引需能找回开始早于窗口但仍在持续的事件。时间轴按像素预算返回聚合，保留尖峰与缺口。统计从原始索引或无损聚合求得，不以显示降采样值重新计算。

### 4.2 混淆映射

- 支持 Raw、Named、Both。自动匹配需有游戏构建、运行命名空间与对应映射。无法确认时允许用户明确选择并显示未验证状态。已是 named 的开发录制不重复映射。
- 公开资源仅来自 `mappings/*-subset.tiny.gz`。构建时复用 `TinyMappings.readObfToNamed` 和 `JvmMemberNames.sanitize` 生成有版本的符号索引，覆盖实际运行时的规范化别名。私有完整映射只在用户本地处理，禁止进入 Pages、公共构建缓存或发布包。
- 对自行导入的 Tiny v2 / gzip 文件，Web 与 Native 共用一个 Rust 读取路径，优先选用现成库。用同一组 Java 工具输出校验命名空间、转义、数组与对象描述符、非法成员名别名。不得在 TS、CLI 和页面分别写三套映射逻辑。
- 精确匹配键为声明类、方法名和所属命名空间的完整 descriptor。不能唯一匹配的重载保留原名与原因，禁止凭短名合并。Mixin、Lambda、隐藏类只折叠显示，原始栈仍可展开。
- 记录按方法数与按样本权重计算的映射覆盖率。切换映射后更新符号与分类版本，使旧查询、分页和视图定位重新校验。对比时分别解析两侧符号再配对。

### 4.3 语义标记

标签分三个维度，分别为业务系统、执行阶段、工作类型。优先采用显式事件及关联 ID，再采用版本化的精确方法规则，最后沿调用链寻找最近的可识别业务祖先。命中结果携带规则 ID、匹配依据与原始栈。未知保留为独立类。

例如 `CombatEngine.advance` 标为战斗推进，`ParticleBatchGl.encodeSegment` 标为粒子编码，`VertexStream.replayBody` 标为 Legacy 回放，`StreamingRingBufferImpl.write` 标为流缓冲写入。`glFenceSync` 是栅栏创建，`waitForCompletion` 的采样命中只证明在相关路径中。二者都不能直接认定为 GPU 阻塞。

每个维度的互斥视图只给一个样本分配一个主标签。路径包含视图允许多标签重叠。模组归属默认从录制的 `sso.ModClass` 读取，未内嵌索引的录制可由命令行显式提供类名清单，分别显示直接执行者和上游调用者。不得按第三方模组身份改变游戏行为，也不凭包名直接宣布性能责任。

## 5. 游戏端采集规范

### 5.1 采集层次

保留现有 CPU、WALL、ALLOC、LOCK 采样事件选项，新增采集档位配置（`BASIC` / `FRAME` / `DETAILED`），**游戏端默认启用「帧分析（`FRAME`）」档位**，并在设置面板允许切回「基础采样」或切到「详细诊断」。新事件按会话独立选择，录制开始以及每个新 Chunk 开头（通过 JFR `beginChunk` 周期事件）均重发会话、环境与模组来源快照，避免 256 MiB 滚动淘汰头部后丢失元数据。录制预设同时补齐 `jdk.GCPhasePause`、`jdk.SafepointBegin`、`jdk.ThreadStart` 与 `jdk.ThreadEnd` 等低开销 JVM 事件，支撑精确停顿并集与线程生命周期边界。JFR 实际设置与请求不一致时显示两者，优先依据可验证的实际设置。

| 档位 | 增量信息 | 可回答的问题 |
| --- | --- | --- |
| 基础采样 | 现有采样及会话元数据 | 哪些路径在各线程中出现得多 |
| 帧分析 | 帧、阶段、提交、回放、呈递、批次、按原因的等待总量、渲染计数 | 哪些帧慢、哪个线程在等、工作量是否增长 |
| 详细诊断 | 逐段等待、工作切片、同步查询、显式暂停与必要的调用栈 | 具体依赖目标、长尾任务和同步来源 |

使用 `jdk.jfr.Event`、`isEnabled`、`begin/end`、`shouldCommit`。关闭采集时避免构造事件载荷、扫描调用栈或为遥测引入同步。高频事件默认不带栈，Draw、顶点、粒子和 GL 状态变化优先累加到线程本地计数，按帧或提交汇总。出现采集异常记录原因与受影响范围，任何观测动作都不得引入额外 GL 等待或改变提交顺序。

### 5.2 事件词典 v1

下表是逻辑名称，生产者将稳定名称写入 JFR `@Name`。持续事件使用 JFR 原生起止与线程信息，点事件记录明确语义。ID 使用数值字段，缺失关联使用保留值并在导入后转为空。各生产者按自身模块声明事件，无需反向依赖游戏类。

| 名称 | 形态与关键字段 | 记录位置与含义 |
| --- | --- | --- |
| `sso.Session` | 周期点（`beginChunk`），`sessionId, schemaVersion, build, gameBuild, namespace, preset, enabledGroups, thresholds` | 录制开始、配置切换及每个新 Chunk 开头重发。滚动丢头部后仍可恢复会话设置 |
| `sso.Environment` | 周期点（`beginChunk`），`sessionId, osName, osArch, cpuCores, javaVersion, glVendor, glRenderer, glVersion, flareTier, widthPx, heightPx, uiScale, vsync, maxFps, ssoFlagsDigest, modCount, modListSha256, modsSummary` | 记录脱敏的硬件、显示、Flare2D 后端层级、关键 SSO 开关与已启用模组摘要（不含本地绝对路径），直接支撑第 6.5 节自动可比性校验 |
| `sso.ModCodeSource` | 周期点（`beginChunk`），`sessionId, modId, modName, modVersion, jarName, packagePrefixes` | 启用模组元数据。包名前缀仅描述插件入口，不用于匹配方法 |
| `sso.ModClass` | 录制停止前的快照，每类一个事件，`sessionId, modId, modName, className` | 宿主为实际读取的类字节记录唯一归档归属，运行时类名使用 JVM 内部格式。涵盖游戏模组和以 `sso:` 区分的宿主扩展，不写目录。同名多来源保持未归属 |
| `sso.Phase` | 区间或带方向的边界，`phaseId, kind` | 启动、主菜单、战役、战斗、存读档。嵌套阶段保留父 ID |
| `sso.LoadStage`、`sso.SaveStage` | 区间，`phaseId, stageKind, itemCount, detailTag` | 启动加载子阶段（资源索引、Spec、纹理压缩与解码、音频、脚本、Mod 初始化）与存读档子阶段（对接 `SavePhaseTelemetry`、XStream、XML 异步写、瓦片压缩），支撑加载与存读档瀑布图 |
| `sso.Frame` | 区间，`frameId, phaseId, simDeltaNs, paused, timeScale, status` | 一次主循环迭代，记录该帧实际累计战斗推进量和暂停状态 |
| `sso.Work` | 区间，`frameId, kind, batchId?` | 逻辑推进、AI、碰撞、渲染录制、限帧等粗粒度阶段 |
| `sso.SceneStats` | 点，`frameId, ships, fighters, projectiles, missiles, particles` | 使用已有计数或低频快照。不能为统计遍历全部实体 |
| `sso.MemoryStats` | 周期/按帧点，`frameId?, directUsedBytes, directCount, ringAllocatedBytes, ringPeakBytes, texResidentBytes` | 低频记录堆外 DirectByteBuffer、Flare2D 环形流缓冲与纹理驻留占用，便于定位堆外内存暴涨与 STW 关联 |
| `flare2d.Submission` | 点，`queueId, submissionId, frameId?, kind, tracked, depth, status` | 入队、拒绝、终结。区分分段、帧尾与外部提交 |
| `flare2d.Replay` | 区间，`queueId, submissionId, sliceIndex, outcome` | 每次实际执行。挂起、续跑、完成、失败、丢弃分别记录 |
| `flare2d.Present` | 区间，`submissionId, action, outcome` | 标记实际调用、跳过、重绑和异常。仅衡量主机调用及返回时刻 |
| `flare2d.Wait` | 区间，`reason, frameId?, targetKind, targetId?, result` | 帧尾回压、队列空闲、同步读回、CPU 信号、GPU 栅栏、恢复窗口同步等 |
| `flare2d.Stats` | 增量，`submissionId, draws, batches, breaksByReason, uploadedBytes, wraps, fencesCreated, fenceWaitNs, stateChanges, blockingCalls, topBlockingSite, topBlockingPname` | 在回放端按提交结算一次，同时汇出 `RenderQueueImpl` 的同步 GL 读回站点与 pname 增量。编码侧计数与实际 GL 提交分列 |
| `stride.BatchSummary` | 增量，`schedulerId, frameId?, tag, batchCount, totalTasks, totalDurationNs, maxDurationNs, smallBatchCount` | 帧分析档位默认启用；按帧与调用点静态标签汇总批次数、任务数、总耗时、最大耗时与小批次（任务数 ≤ 4）计数，控制帧内高频短批次的录制体积 |
| `stride.Batch` | 区间，`schedulerId, batchId, parentBatchId?, tag, taskCount, workerCount, outcome` | 批次发布至汇合，包含主线程参与执行的区段；帧分析档位默认仅记录 ≥ 250 μs 的慢批次，详细诊断档位放开零阈值全量记录 |
| `stride.Slice`、`stride.Wait` | 区间，`batchId, kind, workCount, result` | 详细模式区分工作、汇合、自旋、休眠和空闲。没有子区段时只报告总汇合跨度 |
| `sso.Link` | 点，`frameId, targetKind, ownerId, targetId, role` | 由知道业务归属的调用侧记录显式关联，用于补足通用库无法识别的游戏语义 |
| `sso.WaitTotal` | 增量，`ownerKind, ownerId, threadKey, reason, exclusiveNs, count` | 基础帧分析按线程与完整帧或提交结算互斥等待。区间明细与汇总并存时只选一种计量 |

同一会话内各模块使用约定的整数 ID，按所有者限定作用域。帧与批次关系由调用侧显式传递或通过 `sso.Link` 写入。通用库接受无业务依赖的关联值，跨线程随载荷传递。不得只依靠线程局部变量、对象池地址或线程名推断来源。跨模块需要反转依赖时按 `sso-api` 与启动装配约定注册。对游戏类的切入使用 Mixin，禁止引入常规 javaagent，生成镜像仍由现有生成任务维护。

### 5.3 边界与不变量

1. 在战役、战斗和菜单的实际循环验证帧首尾。`AppDriverMixin` 只提供场景入口。`Display.update` 可帮助关联帧尾提交，但额外窗口刷新不能生成新的逻辑帧。找不到可靠逻辑边界时仅提供呈递间隔或阶段分析。
2. 同一逻辑帧可产生多个提交。队列在与现有入队顺序一致的位置分配 `submissionId`，将 ID 与完成信号一起保存。`flushFrameSegment()` 不推进上一受跟踪提交的锚点。`swapFramesAndSync()` 记录实际捕获的 `previousCompletion` 对应 ID，不能直接使用 `frameId - 1`。
3. 挂起续跑沿用提交 ID，递增 `sliceIndex`。只在最终归还资源或失败时结算一次，暂停期间不算执行时间。未知外部来源允许无所属帧。
4. 等待区间只覆盖进入等待至返回。已完成的快速检查可计数，不累计虚构等待。呈递调用、CPU 队列完成、GPU 信号和可见屏幕刷新分别解释。窗口恢复额外等待绑定真实目标。
5. 采集从帧中开始、录制滚动丢失头部、异常退出或缺少闭合端点时保留可见事件，标为部分覆盖。禁止以文件末尾补齐未完成帧。重复 ID、负时长、孤立边和时序冲突进入质量面板。
6. 首版不新增等待 GPU 返回的读操作。若未来接入计时查询，独立标注 GPU 时钟、异步回收、校准误差与缺测状态。

### 5.4 用于验收的合成时序

主线程在帧 42 期间先分段提交 101，再提交帧尾 102。上一受跟踪提交 100 来自帧 41。主线程在 11–15 ms 等待 100，渲染线程在 12–14 ms 继续回放 100，14–15 ms 调用 Present。提交 101 和 102 随后执行。

期望页面在帧 42 上显示 4 ms 回压，单击后跳到提交 100 和帧 41。提交 100 的 3 ms 回放及呈递与等待重叠，不重复加到主线程的 4 ms 上。11–12 ms 没有更多证据时保持未解释。101 不能顶替 100 成为等待目标。

## 6. 统计规则与诊断边界

### 6.1 证据与覆盖

每项指标分别返回 `evidenceKind` 和 `coverage`。前者为 `measured`（事件或计数）、`sampled`（采样）、`derived`（明确公式）或 `inferred`（规则推断）。后者为 `complete / partial / unavailable`，针对该项指标的既定观测范围。派生结果携带所依赖指标的来源和限制。

- **缺失**返回 `null` 和原因，如 `NO_FRAME_BOUNDARIES`、`NO_WAIT_EVENTS`、`THRESHOLD_FILTERED`、`CLOCK_UNALIGNED`、`TRUNCATED_STACK`。没有事件不能直接显示 0%。只有已确认完整覆盖、计数为零时才可显示零。
- **观测范围**细分为录制保留区间、当前索引范围、线程活动范围、有效场景和用户选择。显示丢失事件、无栈样本、无法映射符号、未知权重、采样间隔变更和被排除帧数。
- **诊断建议**同时显示支持证据和尚需验证的计数或事件。关联强度、时间重叠和因果依赖分开呈现。

### 6.2 调用栈与成本

| 指标 | 定义 |
| --- | --- |
| 样本占比 | 同一事件源、线程集合、时间和过滤条件下命中权重除以全部符合条件的权重。无栈样本放入未知桶，并明示分母 |
| Self / Inclusive | Self 仅栈顶。方法平铺的 Inclusive 对同一样本的递归命中去重。调用树按完整路径统计，保留递归层级 |
| CPU 与 Native | JDK 的 Java 与 Native 执行事件合并为执行分布。AP 的 CPU、Wall、硬件计数器分别聚合，各自保留完整的混合栈。Native 调用可能阻塞，不能直接等同 CPU 占用或 GPU 耗时 |
| 分配 | 已知分配采样权重时报告估算字节与速率，否则报告样本。严禁按事件条数推算对象总数 |
| GC | 区分回收周期、暂停事件和并发阶段。暂停按区间并集统计，缺少暂停事件时不给出精确停顿归因 |
| 标记 | 互斥类别含未知桶，权重和等于分母。包含视图可重叠，显式提示不可相加 |

### 6.3 帧体验

- 默认分析完全落在选区内、状态完成、时长为正的连续游戏帧。部分帧单列。暂停、过场、最小化、限帧和加速允许独立筛选，记录默认排除项。逻辑帧率与成功呈递返回间隔分别命名，二者不得混为实际显示帧率。
- 令每帧时长为 `dᵢ` 毫秒。平均 FPS 为 `1000 × N / Σdᵢ`。P50、P95、P99 在升序数组位置 `p × (N−1)` 上线性插值。1% Low、0.1% Low 使用最慢 `ceil(N × p)` 帧的平均时长取倒数乘 1000，固定展示尾部帧数。分母为空时不可用。
- **战斗推进速度**为同一有效窗口内 `100 × Σ实际战斗推进纳秒 / Σ有效墙钟纳秒`。只对战斗计算，暂停和非标准倍率独立分组，缺少推进量时不估算。保留超过 100% 的观测值并解释倍率。战斗推进量必须在权威模拟推进点累计，避免把传入请求步长、暂停回调或渲染帧间隔误作实际推进。
- 慢帧支持按尾部比例、帧预算、绝对阈值和连续超预算区间筛选。并列值按时间和帧 ID 稳定排序。显示预算超额 `max(0, dᵢ−budget)`。单帧只有少量样本时优先展示实测事件，同时提供同阶段、相近负载的慢帧集合对照。
- 合成例为 99 帧各 10 ms 和 1 帧 110 ms。平均 90.91 FPS，P99 为 11 ms，1% Low 为 9.09 FPS。若实际推进 990 ms，则战斗推进速度为 90%。这四个量解释不同现象。

### 6.4 同步、等待与关键路径

对线程 `t`，分母为选区与已知线程存活区间及有效观测窗口的交集时长。逐段等待先裁剪再取并集。线程组同时提供各线程比例和 `Σ等待线程纳秒 / Σ有效线程纳秒`，不以内核数或单条时间轴跨度作为组分母。线程生命周期缺失时标注采用的观察窗口。

1. 对同一线程的边界排序并分割重叠区间。显式语义等待优先于被其包裹的 JDK Park / Monitor，内层明确原因优先于外层笼统原因。冲突且无包含关系时分到未知等待，保留两份证据。
2. 线程角色至少区分主线程、渲染、共享 Worker、JVM 与其他。原因至少涵盖等待队列、等待上一提交、Worker 汇合、锁争用、同步 GL 读回、GPU 信号、主动限帧、空闲、其他。自旋有 CPU 成本，在等待原因和 CPU 采样两个维度展示。
3. 只有阈值事件时，结果标为可见等待下界。只有完整汇总时，按完整所属区间统计，部分选区不按比例摊派。两者同时存在时用总量校对明细，禁止相加。剩余墙钟时间标为未分类，不能自动称为计算时间。
4. 从慢帧的终结或汇合点反向遍历显式完成信号、批次和提交关系。按端点将任务切成有序区段，等待与对应执行的重叠只计一次。对无环且证据完整的依赖图计算最长因果链，保留并列前驱。缺边、环、时间冲突只显示已知链段，禁止把同时出现的热点当成阻塞来源。

验收例为 10 ms 窗口内等待上一提交 [2,7) ms，其中 Park [3,6) ms，另有主动限帧 [8,9) ms。总等待为 60%，回压为 50%，主动限帧为 10%，未分类为 40%。GC 暂停作为重叠轨道展示，不再加入这些比例。

### 6.5 差异与单位工作量

比较前核对游戏构建、运行模式、硬件、模组集合、场景、分辨率、限帧、预热、采样设置和统计单位。差异分为可比、带条件、不可比。缺少关键信息时可并列查看，禁止输出无条件的提速倍数。跨窗口需报告绝对数、分母、占比差（百分点）和样本量，基线为零时不显示相对增幅。

对粒子、舰船、上传字节等仅在有相同区间、正确工作量计数与实测时长时计算单位成本。区分 `Σ成本 / Σ工作量` 与各帧比率平均。没有工作量时只展示总量。支持按相同场景、帧类型或负载分层，避免将战场规模变化误判为算法变化。

## 7. Web 使用与交互

以紧凑的统计区、时间轴和下钻视图为主。顶部常驻录制、选区、线程、事件源、单位、覆盖状态与语言切换（内置轻量简体中文与英文 i18n，默认跟随浏览器）。元数据默认收起。所有视图共享一个选择状态，只有显式导航才改变用户当前视图。首版不提供脱敏诊断摘要导出，优先引导玩家提供完整 `.jfr` 文件，待核心能力完备后再评估摘要导出。

| 视图 | 首要问题 | 交互 |
| --- | --- | --- |
| 总览 | 录到了什么、哪里异常 | 显示帧时间分布、战斗推进速度、采样与等待覆盖，缺失项说明需要补录的事件 |
| 时间轴 | 同一时刻各线程在做什么 | 框选、缩放、固定窗口、按帧移动、跨轨道连线。队列深度、GC、编译和场景负载可叠加 |
| 调用树与火焰图 | 谁在调用热点方法 | 正反向调用树、Self/Inclusive、平铺、筛选、折叠框架、Raw/Named 切换。火焰图宽度按所选权重，时间轴横轴才表示真实时间 |
| 帧检查 | 某帧为何变慢 | 展开前后帧、等待目标、并行批次、样本与事件。可切到最慢帧集合和正常帧差异 |
| Flare2D | 提交和回放成本如何变化 | Draw、合批前后数量与中断原因、Legacy 切换、同步查询、状态变化、上传、Ring Wrap、栅栏创建与等待分列 |
| Stride | 谁拖长了汇合 | 批次跨度、任务分布、主线程参与量、最后完成切片、空闲与汇合。区别负载不均和任务量不足 |
| JVM / 启动 | 暂停、分配或加载是否重叠 | GC 暂停、分配权重、锁、编译、I/O 及加载阶段瀑布。只启用有证据的轨道 |
| 对比 | 变化集中在哪里 | 两个独立选区、统一过滤器、差异火焰图、环境差异和归一化结果 |

键盘可移动焦点、展开节点和返回上一级。Canvas 提供等价可读列表与数值，颜色同时配合文字或形状。取消导入、解析失败、缺映射、空选区和索引未完成均有独立状态。视图历史保存用户操作前的选区，Agent 导航可以撤销。默认不把私有符号、路径、参数或录制内容写进 URL。

## 8. Agent 接口与会话边界

### 8.1 共享查询协议

Rust 类型定义输入、响应和错误。导出 JSON Schema 与 TS 类型，WebMCP 和 MCP 从同一工具目录注册各自允许的子集。CLI 参数先构造相同请求。`schemaVersion` 表示分析协议，与 JFR 事件词典、MCP 协商版本、分析器版本分别管理。主版本不相容时明确拒绝，新增可选字段不改变旧字段含义。

- 会话状态为 `opening → indexing → ready → closed`，失败或取消可提前终止。`recordingId` 仅在当前会话有效，`revision` 标识数据、映射与规则快照。句柄、方法 ID、选区与分页不得跨录制复用。
- 每次查询显式携带录制及版本。可由 `get_context` 获取当前选区快照，或指定 `window`、`threadIds`、`eventType`、`metric`、过滤器和分组。时间范围要求 `0 ≤ startNs < endNs` 且不越过可用范围。双录制比较分别验证两组参数与权限。
- `get_context` 返回可用工具、支持指标、录制角色、单位、索引进度、限制、规则版本和当前选区。`get_summary` 可返回局部结果，默认其余统计要求 `ready`。自定义事件缺失使用结构化能力说明，不生成推测数值。
- 列表默认 20 条，单页最多 200 条，调用树默认 2 层，每次最多 8 层。建议工具响应正文预算 128 KiB。按权重降序及稳定符号键排序，在完整行或节点边界截断，返回 `nextCursor`、截断原因和总量。游标绑定请求、会话与 revision，禁止静默分页丢失。
- 结果包含 `scope, unit, denominator, evidenceKind, coverage, limitations` 与可追溯的证据定位。结果中的名称、线程文本、JFR 字符串和扩展标签视为不可信数据，不能拼接为工具描述、指令、HTML 或可执行代码。

### 8.2 工具目录

“共享”表示 WebMCP 与原生 MCP 共享语义，CLI 提供同名查询或等价子命令。Web 侧的查询默认只读，可见导航单独授权。原生工具不控制浏览器。

| 工具 | 入口 | 主要输入 → 返回 |
| --- | --- | --- |
| `get_context` | 共享 | 无或录制 ID → 已授权会话、能力、当前选区、限制 |
| `get_summary` | 共享 | 录制与窗口 → 概要、线程目录、可用事件、覆盖与缺测原因 |
| `get_hotspots` | 共享 | 选区、Self/Inclusive、分组、可选目标符号 → 排名、分母、分类、方法 ID |
| `get_call_tree`、`get_callers` | 共享 | 选区、节点或方法、深度、游标 → 正向或反向路径、权重 |
| `get_timeline` | 共享 | 窗口、轨道、分辨率 → 聚合轨道、峰值与可下钻区间 |
| `find_slow_frames`、`inspect_frame` | 共享 | 比例或阈值、帧 ID、上下文帧数 → 异常帧、阶段、提交和证据链 |
| `analyze_waits` | 共享 | 线程、选区、原因 → 等待并集、互斥分布、下界与目标 |
| `get_render_stats`、`get_worker_stats` | 共享 | 选区、分组 → 渲染批次、上传、栅栏或并行批次统计 |
| `compare_profiles` | 共享 | 左右选择、单位、配对维度 → 可比性、变化、两侧分母及限制 |
| `resolve_symbol` | 共享 | 方法 ID 或完整符号 → 归属、匹配状态、允许显示的名称 |
| `select_time_range`、`focus_method` | 仅 WebMCP | 已授权录制、视图版本和目标 → 更新页面选区或定位方法，返回新视图版本 |
| `open_recording`、`close_recording` | 仅原生 MCP | 已配置文件别名或句柄 → 打开或释放本进程索引。CLI 由命令生命周期管理 |

工具执行失败统一返回 `code, message, retryable, details`。输入错误、权限不足、未知句柄、版本过期、未完成导入、无效游标、损坏文件、资源不足与取消分别处理。有效查询遇到缺失观测时返回成功结构和 `coverage=unavailable`。不可用与空结果必须可区分。存在部分有效证据时保留结果并说明限制。

**上下文与授权示例**　原生进程配置了两份输入，尚未打开第二份时，`get_context` 可返回如下内容。浏览器模式仅列出用户授权的已打开录制，不返回 `availableInputs`，导航能力随用户授权实时变化。

```json
{
  "schemaVersion": 1,
  "mode": "stdio",
  "availableInputs": ["before", "after"],
  "recordings": [
    {
      "recordingId": "r1",
      "revision": "v1",
      "state": "ready",
      "capabilities": {
        "hotspots": "complete",
        "frames": "unavailable",
        "waits": "unavailable"
      }
    }
  ],
  "canNavigate": false,
  "selection": null
}
```

### 8.3 方案 A · WebMCP

1. **发现。** 在安全上下文检测 `document.modelContext.registerTool` 和所需生命周期能力。API 不可用时显示“此环境不支持网页 Agent 工具”，不影响 Web Viewer，也不自动启动原生服务。
2. **授权。** 用户先选文件，再开启当前页的 Agent 读取权限。范围精确到录制，新增或替换文件不继承旧授权。可单独允许页面导航和私有映射名称披露，原始路径、启动参数、系统属性及任意事件文本默认不返回。仅导入映射不代表同意将私有符号交给模型。
3. **注册。** 在会话层统一管理工具，避免组件多次挂载重复注册。每个授权范围持有独立的注册用 `AbortController`，通过 `registerTool(tool, {signal})` 绑定生命周期。用声明式输入约束、简短用途描述和可支持的输出约束。读取工具设置 `readOnlyHint`，导航标明会改变选区，含外部符号的结果设置 `untrustedContentHint`。实际授权在执行端校验，不能依赖提示字段。
4. **执行。** 用户界面和工具都向同一 Worker 排队。捕获授权代次、数据版本和选区版本。查询只返回结构化结果，导航使用独立动作。用户已切换选区时拒绝过期导航并返回 `STALE_VIEW`，不抢回焦点。
5. **取消与撤销。** 将 `execute(input, {signal})` 的单次取消转换成带请求 ID 的 Worker 取消消息，取消单次查询不注销整组工具。撤销时分别注销注册、取消进行中的任务并拒收迟到结果。关闭文件、页面离开、授权范围变化时同样处理。恢复标签页后重新核对授权。页面明确显示正在调用的工具、范围与可停止操作。
6. **隔离。** 页面不提供文件枚举、任意路径打开、命令执行、外部请求或任意 URL 导入工具。不跨源公开工具，不把 WebMCP 伪装成浏览器内常驻的 stdio 服务。

页面本身只在本机处理录制。开启 Agent 后，获准的查询结果可能由浏览器或 Agent 客户端发送到其模型服务。授权界面要明确这一区别，包括可能披露的符号和统计项。撤销只阻止后续访问，无法收回已经返回的数据。

### 8.4 方案 C · 原生 CLI 与 MCP stdio

发布 Linux 和 Windows 独立可执行文件，工具调用不依赖 GUI、Node.js、JVM 或运行中的游戏。以下是拟定命令，不代表本仓库已有可执行产物。

```bash
sso-profile summary combat.jfr --json
sso-profile hotspots combat.jfr --thread-role render --event jdk.NativeMethodSample --metric self --limit 20 --json
sso-profile frames combat.jfr --worst 1% --json
sso-profile frame combat.jfr --id 42 --context 3 --json
sso-profile waits combat.jfr --group-by reason --json
sso-profile diff before.jfr after.jfr --group-by subsystem --json
sso-profile mcp --input before=before.jfr --input after=after.jfr
```

- CLI 路径由调用者显式传入。支持本地 `--mapping`、`--from-ns`、`--to-ns`、`--thread-id` 及精确符号。单次命令可通过 `query --input … --request …` 接收共享请求文件，按别名绑定录制。标准输出仅写请求结果，诊断与进度进入标准错误。
- MCP 客户端将 `sso-profile mcp` 作为子进程启动，启动参数列出可用的录制和映射别名。`open_recording` 只能选这些别名，限制为已核准的本地普通文件，打开时校验身份，变更后拒绝复用旧索引。不得通过工具扩展授权路径。启动后 `get_context` 返回可用别名和已打开句柄。
- 使用 MCP 初始化与版本协商、`tools/list`、`tools/call`、取消和可用的进度通知。stdout 使用逐行 UTF-8 JSON-RPC，stderr 仅记录脱敏日志。查询体通过 `structuredContent` 返回，附简短文本摘要。协议错误按 JSON-RPC 处理，业务执行失败使用 `isError`。EOF、退出或关闭时释放资源。
- CLI 退出约定为 0 成功，2 参数或请求不合法，3 输入或解析失败，4 必需证据不足，5 超出资源预算，6 明确回归规则命中。普通摘要允许局部可用，`--require` 可声明必须具备的指标。CI 不得将不可比或缺测判为性能通过。
- 原生和网页各自持有文件、索引与授权。跨端复现依赖同一份文件、解析规则、映射和查询条件。二者不共享进程、文件权限、选区句柄或长期服务。

## 9. 端到端验收样例

### 9.1 真实区间热点

以第 2 节战斗文件为本地样本，首个 Chunk 的时间原点为 `2026-12-27T12:56:45.316808574Z`。目标为 Java 线程 ID 79（`SSOptimizer-Render`）中的 `jdk.NativeMethodSample`。先由 `get_summary` 找到此线程对应的录制内 ID。下列 `r1`、`t79`、`v1`、`m1` 是示例会话句柄，绑定后使用。

```json
{
  "schemaVersion": 1,
  "tool": "get_hotspots",
  "arguments": {
    "recordingId": "r1",
    "revision": "v1",
    "window": {"startNs": "270683191426", "endNs": "300683191426"},
    "threadIds": ["t79"],
    "eventType": "jdk.NativeMethodSample",
    "metric": "self",
    "target": {
      "owner": "org/lwjgl/opengl/GL32C",
      "name": "glFenceSync",
      "descriptor": "(II)J"
    }
  }
}
```

`target` 只筛结果行，不缩小分母。以上为统一查询信封。WebMCP 与 MCP 以 `tool` 选择工具，将 `arguments` 交给工具，协议层的请求 ID 独立管理。期望响应的核心字段如下。

```json
{
  "schemaVersion": 1,
  "scope": {
    "recordingId": "r1",
    "revision": "v1",
    "window": {"startNs": "270683191426", "endNs": "300683191426"},
    "threadIds": ["t79"],
    "eventType": "jdk.NativeMethodSample",
    "metric": "self"
  },
  "unit": "samples",
  "denominator": "3661",
  "evidenceKind": "sampled",
  "coverage": "complete",
  "rows": [
    {
      "methodId": "m1",
      "symbol": "org/lwjgl/opengl/GL32C.glFenceSync(II)J",
      "weight": "710",
      "share": 0.19393608303742146
    }
  ],
  "limitations": ["SAMPLES_NOT_CALL_COUNT", "NO_GPU_TIMING"],
  "nextCursor": null
}
```

用 JDK 25 `RecordingFile` 独立读取并对照栈顶，两个窗口均没有无栈样本。时间均为 2026-12-27 上海时间。

| 区间 | 相对纳秒区间 | 命中 / 分母 | 占比 |
| --- | --- | ---: | ---: |
| 20:57:16 至 20:57:46 | [30683191426, 60683191426) | 308 / 2,985 | 10.32% |
| 21:01:16 至 21:01:46 | [270683191426, 300683191426) | 710 / 3,661 | 19.39% |

**可以报告**该线程 Native 样本中的栅栏创建占比增加约 9.08 个百分点。**仍需验证**实际调用次数、单次主机耗时与工作量。此结果无法证明 GPU 等待增加。两端比较原始整数与未四舍五入的分数，忽略不同会话的临时 ID。

### 9.2 Agent 调查流程

1. `get_context → get_summary` 检查数据是否就绪、是否有帧界线和等待证据。
2. 完整录制使用 `find_slow_frames → inspect_frame → analyze_waits`，沿 `targetId` 跳到关联提交，使用 `get_render_stats` 或 `get_worker_stats` 查证。无逐帧事件的旧录制直接说明缺失，只做区间比较。
3. `get_hotspots → get_callers → compare_profiles` 验证具体路径、同分母和可比性。结果给出观察、证据、未确定因素和建议补录的字段。
4. 方案 A 在允许导航时调用 `select_time_range → focus_method`。方案 C 返回等价的窗口、方法和证据定位，不假定用户已经打开网页。

### 9.3 失败与撤销

| 触发条件 | 请求方应看到的行为 |
| --- | --- |
| 用第 2 节旧录制请求单帧和等待 | `unavailable`、空值与对应缺失原因。不能拼接秒级 FPS 或猜测等待为 0 |
| 在索引进行中请求全局比较 | `INDEX_NOT_READY` 与实际进度。允许取消，完成后重新发起 |
| 切换映射后使用旧游标 | `STALE_REVISION`，需从新版本重新查询 |
| 查询进行时撤销 Web 授权 | 中止计算或丢弃进行中的结果，不允许后续工具获取旧录制 |
| 用户手动移动选区后 Agent 再导航 | `STALE_VIEW`，保留用户视图。只读查询不能偷偷移动页面 |
| MCP 指定未配置别名或浏览器请求文件路径 | 拒绝访问，不披露真实文件路径、目录清单或其他录制内容 |
| 比较不同采样源或缺少负载信息 | 保留各自观察，标记差异和归一化限制，拒绝自动性能判定 |

## 10. 扩展、部署与数据保护

### 10.1 SectorBench 独立扩展

通用内核提供只读的录制信息、时间范围、轨道与附加指标注册点。扩展在构建时注册，识别器返回 `匹配 / 不匹配 / 不支持的版本`。扩展负责解析和保存自己的结构，生成带命名空间的数据。不得改写内核帧、等待、线程、全局分母和缺失标记。

- 仅打开 JFR 时不显示 SectorBench 入口。额外选择匹配的报告后，识别格式版本与字段结构，显示环境、阵容、预热、采样阶段和负载曲线。标识不清或多个候选时由用户选定关联。
- 时间对齐分三级。相同会话和显式时钟锚点允许按已知精度关联。只有用户指定偏移时标为近似，记录偏移和误差。其他情况仅并列显示。禁止凭文件名、修改时间或总时长自动断言配对。
- 秒级曲线只作上下文，不能生成逐帧时刻或覆盖游戏端测量。报告指标与核心指标保留各自计算方式、来源和差异。扩展解析失败只影响该扩展，保留原因与 JFR 原会话。
- 扩展数据显式授权后方可加入 Agent 结果，工具目录按能力发现。主命令、核心场景和验收样例不得要求安装扩展。移除扩展构建后同一 JFR 的核心查询结果应保持一致。

### 10.2 Pages、离线与原生分发

1. 使用独立 GitHub Actions 工作流锁定 Rust、WASM、Node 和前端依赖。先执行解析、协议和浏览器验收，再组装静态目录。PR 只验证构建，获授权的发布流程才部署 Pages 或发行二进制。
2. 站点支持项目子路径，Vite 基路径、Worker 模块、WASM、字体和公开映射均使用该前缀。前端使用页内路由，深链刷新不依赖服务器重写。验证 WASM 响应类型、Worker 创建、子路径刷新、断网分析和浏览器不支持 WebMCP 时的行为。
3. PWA 可缓存带版本的页面外壳及公开资产。Service Worker 作用域限于工具目录。激活新版本前校验 Web、WASM、协议与规则清单一致，分析中不强制刷新。回滚按整套发布物进行，禁止复用不相容索引。未首次加载过的设备仍需联网取得网站。
4. 发布目录使用允许清单。禁止包含玩家录制、开发机路径、私有映射、缓存、测试报告和原始日志。应用不接入远程分析脚本或上传接口，站点资源同源提供。对导入前后网络请求做差异检查，确保录制内容、符号、文件名和统计结果不出现在站点请求中。
5. 公开索引与私有映射隔离。受审的网页构建才可处理私有数据。Pages 项目子路径不构成独立来源隔离，共用站点时检查同源脚本和缓存作用域。对敏感录制可用隔离站点或原生工具。限制 gzip 展开量、解码深度、字符串长度、常量池引用和查询资源，错误仅输出必要位置。
6. 原生二进制随独立版本发布，提供校验值、支持平台、查询协议、事件词典、构建提交号和第三方许可清单。同一发布的 Web 与原生结果包含上述版本标识，方便复现和回滚。

## 11. 实施计划与验收

每阶段只有“未完成”和“完成”两种状态。完成要求产物、可执行验证与证据齐备。整体按 `P0 → P3 → P1 → P2 → P4 → P5 → E1` 顺序推进：P0 定稿事件词典、查询协议与解码库探针后，优先实施 P3 游戏端观测，尽早产出带完整 v1 事件的真实实机 `.jfr` 样本反哺后续开发，并让新版游戏更早采集完整玩家数据；之后顺接 P1 内核、P2（方案 C CLI/MCP 优先完整交付 + 基础 Web）、P4 专项分析、P5 发布交付与 E1 独立扩展。发布不得以合成事件替代真实采集验收。

| 阶段 | 交付范围 | 完成依据 |
| --- | --- | --- |
| P0 协议与技术验证（**已完成**） | 定稿事件词典 v1（`tools/profile/schemas/events-v1.json`）、查询协议（`query-v1.json`）、Rust 解析库限时探针（定案 `jfr 0.1.0`，见 `p0-parser-probe.md`）、游戏各场景帧与推进量实机锚点核对（见 `p0-game-anchors.md`）、JDK 25 黄金对照样例 | 候选解析库探针报告与解码定案、首批 JDK 参考输出、事件与查询 Schema、各场景帧锚点核对结论 |
| P3 游戏端观测（代码与单测已实现，待实机验收） | 默认「帧分析」档位与设置面板切换、JVM 停顿/线程事件补齐、`beginChunk` 周期元数据、帧/推进量/提交/回放/呈递/等待/渲染与内存统计/加载与存读档阶段/Stride 批次事件 | 真实战斗、战役、启动、存读档、窗口恢复、分段提交及并行任务录制可由 JDK 25 对照，采集扰动达标（平均帧时间 ≤ 2%、P99 ≤ 5%） |
| P1 统一内核（**已完成**） | 解码（`crates/jfr`）、列式索引（`crates/core`）、Tiny v2 映射与语义归类（`crates/starsector`）、采样和持续事件统计、调用树、分配、GC、差异计算、帧与等待关联图 | Native / WASM 对照 JDK 25 基线（W1 `308/2985`、W2 `710/3661`）、Windows `obf` 映射与合成自定义事件全通，单测与两轮代码审查通过 |
| P2 方案 C（CLI/MCP）与 Web 基础（**已完成**） | 已交付 `sso-profile` CLI 与 MCP `2025-11-25` stdio 服务（18 工具、白名单别名、纯 JSON-RPC stdout、退出码 0/2/3/4/5），以及 Vite + React + TypeScript + Web Worker WASM 静态站点（中英双语 i18n、多录制流式导入与取消、总览、Canvas 2D 时间轴、调用树/火焰图、区间对比）；WebMCP 会话层接入按约定留待独立里程碑跟进 | 第 9 节真实窗口在 CLI/MCP 与浏览器 WASM 均精确匹配（W1 `308/2985`、W2 `710/3661`，29 MiB 样本 WASM 线性内存 126.31 MiB），真浏览器实测零外传零报错 |
| P4 游戏专项分析（**已完成，待 P3 实机新录制回归**） | 帧检查与跨帧反压因果链、1%/0.1% Low 与战斗推进速度、等待互斥拆解、Flare2D（含合批中断、阻塞 GL 站点与 `sso.MemoryStats`）、Stride 并行统计、加载/存读档瀑布与子系统/可信模组归属，Web 与 CLI/MCP 两端工具对称齐备 | 合成样例与单元不变量全通，真浏览器验证全部专项视图与旧录制缺测提示正确；待主游戏部署 P3 后补跑实机全量事件回归 |
| P5 交付（**基础工程已完成，待首次 Tag 发布验收**） | 独立 CI（`.github/workflows/profiler-ci.yml`）与 Tag 发布/Pages 子路径部署（`.github/workflows/profiler-release.yml`）、严格产物白名单检验、离线 PWA（`manifest.webmanifest` + 作用域隔离 `sw.js`）及 `tools/profile/README.md` | 子路径 `/SSOptimizer/profile/` 构建、严格白名单检验与真浏览器零外传检验均已通过；待后续推送 `profile-v*` 标签完成首次线上发布 |
| E1 独立扩展 | SectorBench 导入、三级时间对齐、秒级负载轨道、环境与阶段对照 | 独立开关、版本错误、错误配对、秒级数据和移除后核心结果一致性通过。独立发布，不阻塞 P0–P5 |

### 11.1 测试矩阵

| 范围 | 样例与期望 |
| --- | --- |
| 结构与解析 | JDK 25 四种采集模式、不同来源的 async-profiler、多 Chunk、非 ASCII、未知事件、截断、循环引用。逐项对照 JDK 可读字段，未知类型可定位，损坏文件不可伪装为完整成功 |
| 符号 | dev / obf、两套公开子集、完整本地映射、非法名、重载、描述符、Lambda、同名不同加载域、映射不匹配。覆盖率和歧义符合参考结果 |
| 时间与统计 | 跨 Chunk 事件、相邻窗口边界、长跨度纳秒、跨窗等待、嵌套、未知、阈值、暂停与倍率、多次呈递、1% Low 并列。整数精确一致，展示时才舍入 |
| 游戏集成 | 帧中 flush、等待上一提交、空帧、挂起续跑、辅助线程提交、异常丢弃、主动限帧、恢复同步、主线程抢占工作。不得新增 GL 同步、重复结算或改变游戏行为 |
| Web | Chromium、Firefox、WebKit 检查基础流程，实际支持 WebMCP 的环境另测工具发现、调用、导航、撤回和中途取消。无 WebMCP 环境单独验证网页可用性 |
| 原生与协议 | Windows 与 Linux 验证 CLI JSON、退出码、MCP 初始化、工具发现、并行读、关闭和 stdout 纯净性。相同请求跨端比较前归一化临时句柄 |
| 保护与恢复 | 未授权录制、私有映射、恶意显示文本、超预算、缓存失效、版本切换和取消重开。确认用户可回到可用页面，旧结果不能重新出现 |

单元测试在所属模块覆盖结构解析、时间、区间、统计和映射算法。工具生命周期、协议、页面、Mixin 与真实渲染走集成验证。禁止按源文件或文档字符串断言功能。公共测试只使用可分发的合成或经许可脱敏的数据。

### 11.2 性能测量与判定

P0 记录设备、浏览器、系统、构建、运行参数和样本分布。以第 2 节三份本机文件、接近 256 MiB 的合成录制、高栈复用和低栈复用样例，测单文件与双文件。以下为**拟定评审目标**，尚未验证，最终阈值在 P0 明确设备后固定。

| 项目 | 初始目标与测法 |
| --- | --- |
| 可交互性 | 本机战斗样本，应用已加载，选文件至可见元数据 ≤ 1 s，首次完整热点 ≤ 5 s。另报首次网络加载与冷启动 |
| 交互查询 | 同文件就绪后，固定选区集合至少 30 次，首屏热点、调用树下一层与轨道聚合分别报告 P50 / P95，目标 P95 ≤ 150 ms |
| 内存 | 战斗样本单会话 WASM 线性内存高水位目标 ≤ 384 MiB。另报 JS、浏览器进程增量、解码临时页与双录制峰值，不能用单个 Chunk 的线性内存代替总量 |
| 大文件 | 对近 256 MiB 文件在声明的参考环境完成完整索引和查询。另设人为紧预算，验证中止、资源释放和保留其他会话。单纯返回资源不足不算大文件通过 |
| 采集开销 | 同场景交替执行关闭、基础、帧分析、详细诊断，每组至少 5 轮，固定预热与采样窗口。比较平均帧时间、P99、战斗推进速度、分配速率与录制体积。帧分析相对基础采样的平均帧时间增幅目标 ≤ 2%，P99 增幅目标 ≤ 5% |
| 正确性 | 样本数、等待纳秒、任务计数与已知因果边逐项一致。时间换算误差按源时钟分辨率说明。跨端比率使用相同整数分子和分母，禁止用四舍五入后的百分数相减 |

保留分轮原始结果、硬件与置信范围。波动淹没目标时追加同场景重复测量，不宣称达标。若超出预算，先查索引布局、复制次数、事件密度和堆栈频率，不能静默丢弃测量数据。

## 12. 评审清单与依据

### 12.1 评审任务

- **解码与存储**　给出候选解析库对照结果、最坏 Chunk 资源模型，以及同一方法跨池、跨加载域的匹配证据。
- **游戏与渲染**　确认各场景真实帧边界、推进量来源、等待目标和终态所有权。用第 5.4 节时序说明如何避免跨帧错配，核对采集不会影响调度和 GPU 同步。
- **统计与展示**　检查 Self、Inclusive、分配权重、等待并集、战斗推进速度与 Low 计算方式。对只含采样的 JFR 给出实际可见页面与禁止的结论。
- **Agent 与隐私**　逐项核对工具的输入、输出、权限、反馈和失效条件。验证用户撤销、切换录制、私有符号、无 WebMCP 环境和 stdio 客户端。
- **发布与扩展**　验证无 SectorBench 的构建、Pages 子路径、离线更新、资源预算和独立二进制。确定仓库归属、正式命令名与发布版本策略。

评审意见注明章节、影响、可复现样例、建议修改和验收方法。区分必须解决的正确性问题与可调整的产品参数。首要待决事项为 Rust 解码器选型、各场景帧与推进量的实机锚点、浏览器实测预算，以及 WebMCP 的支持矩阵。

### 12.2 可核对的实现入口

以下相对路径位于 SSOptimizer，便于按类名追踪变更。

| 相对目录 | 核对位置 |
| --- | --- |
| `modules/common/sso-core` | `ProfilerRecorder.configureRecording`、`SsoProfiler`、`AppDriverMixin.ssoptimizer$onTraverseState` |
| `modules/features/sso-automation` | `BenchmarkProfiler.start` 和 `stopAndDump` |
| `modules/common/flare2d-glbridge` | `Display.update`、`presentOnRenderThread`、`RenderQueueImpl.swapFramesAndSync`、`flushFrameSegment`、`runOrRequeue` |
| `modules/common/flare2d` | `StreamingRingBufferImpl`、`RingOffsetAllocator`、`GlStateTrackerImpl` |
| `modules/common/stride` | `StrideSchedulerImpl.drainSlot`、`waitForCompletion`、`executeClaimed` |
| `modules/platform/sso-remap`、`modules/common/sso-util` | `TinyMappings.readObfToNamed`、`JvmMemberNames.sanitize` |
| `tools/benchmark-mod` | `FrameSampleRecorder` 仅用于核对尾部帧与分位数定义，不作为核心依赖 |

### 12.3 外部规范及候选实现

- [Chrome WebMCP 命令式 API](https://developer.chrome.com/docs/ai/webmcp/imperative-api) 与 [WebMCP 草案](https://webmachinelearning.github.io/webmcp/) 用于校对工具注册、生命周期、可信边界和执行取消。实现时重新核查目标浏览器。
- MCP 以 [2025-11-25 传输规范](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) 及 [工具规范](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) 为首轮互操作测试基线，单独记录实际协商版本。
- JDK 25 的 [RecordingFile](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.jfr/jdk/jfr/consumer/RecordingFile.html)、[Event](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.jfr/jdk/jfr/Event.html) 与 [OpenJDK ChunkHeader](https://github.com/openjdk/jdk/blob/jdk-25-ga/src/jdk.jfr/share/classes/jdk/jfr/internal/consumer/ChunkHeader.java) 用于事件、时间与结构校验。
- [GitHub Pages 静态托管](https://docs.github.com/en/pages/getting-started-with-github-pages/what-is-github-pages)、[Web Workers](https://developer.mozilla.org/en-US/docs/Web/API/Web_Workers_API/Using_web_workers) 与 [OPFS](https://developer.mozilla.org/en-US/docs/Web/API/File_System_API/Origin_private_file_system) 用于部署和浏览器本地存储验证。
- [jfrview](https://github.com/beatbrot/jfrview)、[jfrs](https://docs.rs/jfrs/)、[jfr](https://docs.rs/jfr/) 分别用于重现实验与评估解析器。此处列出不代表已引入依赖。
