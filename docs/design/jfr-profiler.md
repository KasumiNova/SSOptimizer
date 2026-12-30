# JFR 性能分析器设计与实施文档

**状态**　P0–P5 核心工程均已实现（统一 Rust 内核、18 个 CLI 子命令、19 个 MCP 工具、8 视图静态 Web/WASM 前端、游戏端观测与双格式归档、独立 CI 与 GitHub Pages 发布流）；WebMCP 浏览器接入与 E1 SectorBench 扩展保留为独立后续里程碑　｜　**更新日期**　2026-12-30

本文面向性能分析器、游戏端采集、前端与 Agent 工具开发者。第 2 节记录已验证的基线与归档格式，第 5 节定义游戏端事件词典 v1，第 7–8 节记录 Web 视图与 Agent 查询接口，第 11 节汇总各阶段交付与验收状态。正式 CLI 命令名为 `sso-profile`。

## 1. 产品决策

玩家在浏览器中打开静态页面，拖入本地 `.jfr.zst`、`.jfr` 或实验性 `.ssojfr` 即可查看性能数据。开发者也可以在终端、代码 Agent 和 CI 中直接分析原文件。所有入口共享同一份 Rust 查询内核，对同一查询给出可核对的相同结果。

| 决策 | 约束与理由 |
| --- | --- |
| 静态 Web 是完整产品 | 通过 GitHub Pages 子路径（`/SSOptimizer/profile/`）分发页面、Worker、WASM、离线 PWA 与公开子集映射。内置轻量简体中文与英文 i18n（跟随浏览器语言并支持手动切换）。网页分析不要求安装 JVM、扩展或本地服务，不向站点上传录制 |
| Rust 共享分析内核 | 同一套解析、符号映射、语义归类、统计和查询代码同时编译到 WASM 与原生目标。Java 25 负责游戏端采集，JDK `RecordingFile` 作为独立校验依据 |
| Agent 采用 C + A（C 已交付，A 留待后续里程碑） | 方案 C 为原生 CLI（18 个子命令）与 MCP `2025-11-25` stdio 服务器（19 个工具），已完整交付并服务日常开发与 CI；方案 A 为浏览器内 WebMCP，共享同一查询协议与权限模型，留待浏览器正式 API 成熟后独立跟进。首版不做诊断摘要导出，优先引导玩家提供完整录制文件保留全部原始证据 |
| 通用 JFR + 默认 Starsector 分析 | 识别游戏事件或匹配符号映射后增强显示。普通 JVM 录制仍可使用线程、调用树、火焰图、分配、锁、GC、系统资源和对比功能 |
| SectorBench 为可选扩展 | 独立导入、独立版本与测试。无扩展时基础帧分析、战斗推进速度、Agent 工具与构建均可独立工作 |
| 可验证的性能结论 | 每项结果附带选区、单位、分母、证据来源和缺失项。样本、持续时间、计数与推断分栏展示 |

**首个完整版本的边界**为录制完成后的本地分析、两份录制对比、游戏端观测事件与原生 CLI / MCP stdio。实时附加 JVM、远程托管录制、任意第三方代码插件、跨机器共享会话与 GPU 硬件计时深度视图另行评估。

### 1.1 三条用户路径

1. **玩家调查卡顿。** 导入战斗录制，查看时间轴与采集覆盖情况，选中最慢帧或一段连续卡顿，沿等待目标跳到前一提交，展开回放热点。旧录制缺少帧事件时，直接进入可用的时间区间与调用栈分析。
2. **浏览器 Agent 协查（后续 WebMCP 里程碑）。** 玩家选择允许分析的录制并开启本页工具。Agent 读取当前选区、比较窗口、反查调用者，最后按用户意图把页面定位到对应证据；关闭授权后工具失效。
3. **开发与回归。** CLI 以同一查询检查两个构建，或由本地 Agent 通过 MCP stdio 连续下钻。比较结果明确说明场景与采集差异，CI 只有在数据可比且满足必需证据条件时才评估变化。

### 1.2 审阅导航

| 关注点 | 章节 |
| --- | --- |
| 现有采集入口、归档格式与浏览器基线 | 2 |
| 组件划分、解码与内存所有权 | 3 |
| 规范化模型、时间精度、符号映射与语义标记 | 4 |
| 游戏端采集档位、事件词典 v1 与不变量 | 5 |
| 统计规则、帧体验、等待并集与差异对比 | 6 |
| Web 8 个视图与交互 | 7 |
| 共享查询协议、19 个 MCP 工具、WebMCP 规划与 18 个 CLI 子命令 | 8 |
| 端到端验收样例与失败行为 | 9 |
| SectorBench 扩展、Pages 部署与数据保护 | 10 |
| 实施状态、测试矩阵、性能目标与代码入口 | 11、12 |

## 2. 已验证的基线

### 2.1 现有录制入口

| 入口 | 已有行为 | 设计影响 |
| --- | --- | --- |
| `sso-core / ProfilerRecorder.configureRecording` | 支持 12 种录制模式（`ProfileEvent`）与 3 档观测深度（`ProfilerPreset`：`basic` / `frame` / `detailed`）。Linux/macOS 通过打包的 async-profiler 与 JFR 同步录制，Windows 使用 JDK 执行与等待事件 | 256 MiB 滚动上限只约束 JDK 部分，停止时追加的 AP 块可能超出。按 Chunk 独立解析，AP 块与 JDK 块时间可重叠 |
| `sso-core / FramePacer` | 软件限帧等待期间通过 `GameFrameTelemetry.beginWork("FRAME_LIMIT_SLEEP")` 与 `recordWaitTotal("FRAME", frameId, threadId, "FRAME_LIMIT", elapsedNs)` 记录限帧区段与互斥等待 | 主动限帧与渲染回压、锁争用严格分离，避免把限帧休眠误判为卡顿阻塞 |
| `sso-automation / BenchmarkProfiler` | async-profiler 另行输出原始 JFR 与折叠栈 | 按实际元数据识别事件及权重，不向不同采样器强套同一统计规则 |
| `sso-core / AppDriverMixin` | 记录启动、进入主菜单/战役/战斗与退出，`AppState.traverse()` 覆盖状态运行过程 | 作为场景阶段标签（`sso.Phase`），不直接充当单帧边界 |
| `flare2d-glbridge / Display.update` 与 `RenderQueueImpl` | 帧中可分段提交，帧尾可能等待上一受跟踪提交。最小化和恢复期间可能跳过呈递或额外同步 | 分开记录游戏帧、提交、回放、呈递、实际等待目标、GPU 计时与合批中断诊断 |
| `stride / StrideSchedulerImpl` | 调度线程也可通过 `drainSlot` 参与计算，再进入 `waitForCompletion` | 任务执行、汇合等待、空闲分开核算 |

#### 录制归档与还原

游戏内手动与自动录制使用 `profiler.compression` 指定的压缩方式（参见 [录制格式与导出](../../tools/profile/README.md#录制格式与导出)）。默认 `zstd` 将完整 JFR 顺序写入带校验和的标准 Zstd 6 帧，无自定义文件头。等 JDK 和 AP 完成写入后，单个低优先级后台线程（`SSOptimizer-Profiler-Archive`）串行归档。临时文件解压后必须与源文件逐字节一致，通过 `AtomicFileWriter` 发布并确认源文件未变化后才删除原件。正常退出在录制锁外等待队列完成。

仅显式选择 `shuffle` 时生成实验性 SSOJFR v1（`.ssojfr`）。整数头字段采用大端序。文件以 `SSOJFR 00 01`（6 个 ASCII 字节和 2 个版本字节）及原始字节数 `u64` 开始。每个 JFR Chunk 独立切分为最多 4 MiB 的原始块。每块先写四个 `u32`，依次为原始长度、重排长度、压缩长度和 CRC32，再写一个 Zstd 6 帧。CRC32 覆盖包含当前块在内的剩余原始字节数 `u64` 和当前块的原始字节，用于检查块顺序和内容。

重排数据依次存放组数、顺序表字节数、原始顺序的组号表，以及每组的行宽、行数和数据。整数用低位在前的无符号七位变长编码。按事件类型与字节宽度分组，至少 32 行且行宽不超过 256 字节时按列存储，其余按行存储。Chunk 头和跨块续片保留原始字节。还原时按组号表依次取出每组下一行，保留 JFR 原有填充与事件顺序。

Web Worker 与原生工具均通过文件头识别 `.jfr.zst`、`.ssojfr` 与 `.jfr`，共用 `crates/jfr/src/archive.rs` 中的 Rust 解压、逆重排和校验逻辑。解压后以原始 JFR 偏移逐 Chunk 建索引；压缩流截断或校验不符时拒绝导入。Web 导出时从源文件重新读取完整字节，避免按已索引的事件重建录制。

### 2.2 浏览器可行性试验与实测内存

P0 初期曾在本地 Chromium 中用独立 Worker 运行 `jfrview 0.2.0` 的 `interpret_jfr(bytes, true)` 探针，以 JDK `jfr summary` 对照（耗时包含读取与提取，不含索引与 UI）：

| 录制 | 文件字节 | Java 样本 | Native 样本 | 提取总数 | `jfrview` 探针用时 | `jfrview` WASM 线性内存 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 战役 | 1,425,709 | 4,425 | 14,393 | 18,818 | 186 ms | 65 MiB |
| 启动 | 2,460,636 | 12,860 | 9,611 | 22,471 | 181 ms | 74.8 MiB |
| 战斗 | 29,050,380 | 397,657 | 283,176 | 680,833 | 3,134 ms | 909.5 MiB |

最终生产实现切换至 `crates/jfr`（基于 `jfr 0.1.0` 单 Chunk 流式解码并直接写入 `crates/core` 列式索引）后，同一份 29 MiB 战斗样本在浏览器中的 WASM 线性内存已降至 **126.31 MiB**，远低于 384 MiB 预算上限，且与 JDK 25 `RecordingFile` 的样本统计逐条一致。

战斗录制 `combat_20261227_205645.jfr` 中未见 `ThreadPark`、`JavaMonitorEnter` 和逐帧事件。第 9 节以此录制验证区间热点，并要求对逐帧和等待查询返回证据不足。原始玩家录制只在本机使用。

## 3. 组件与数据流

```text
本地文件选择 ──→ React / TypeScript ─┬─ 用户界面（8 个视图 + 全局时间轴 + 环境信息抽屉）
                                  └─ WebMCP 工具（后续里程碑）
                                          │ 同一页面的查询调度
                                          ▼
                                     Web Worker
                                          │ WASM
                                          ▼
JFR (.jfr/.jfr.zst/.ssojfr) → crates/jfr 解码 → crates/core 索引与查询 ← 原生 CLI / MCP stdio
                                                   ↑
                                        crates/starsector 映射与语义
```

分析器位于仓库 `tools/profile/` 下独立构建，通过独立 GitHub Actions 工作流（`.github/workflows/profiler-ci.yml` 与 `profiler-release.yml`）、独立版本 tag（`profile-v*`）与 GitHub Pages 子路径发布。SSO 游戏端不依赖 Cargo、Node.js 或分析器产物，常规 Gradle 构建不会拉起工具构建。

| 路径 | 所有权与当前状态 |
| --- | --- |
| `crates/jfr/` | 基于 `jfr 0.1.0` 的单 Chunk 流式解码器、`archive.rs`（`.jfr.zst`/`.ssojfr` 解压与校验）、预算守卫与带偏移的结构错误 |
| `crates/core/` | 列式存储、时间与调用栈索引、查询执行（`query.rs`）、能力描述、统计（`stats.rs`）、帧图表趋势（`frames_chart.rs`）、系统信号（`signals.rs`）、模组类索引（`mod_index.rs`）与录制对比（`compare.rs`）。不依赖 DOM、文件路径、MCP 或游戏类 |
| `crates/starsector/` | Tiny v2 映射读取（`mapping.rs`，兼容 `JvmMemberNames` 规范化别名）、三维语义归类（`classify.rs`）与跨帧反压因果链分析（`critical_path.rs`） |
| `crates/cli/` | `sso-profile` 原生 CLI（18 个子命令）与 MCP `2025-11-25` stdio 服务器（19 个工具） |
| `crates/wasm/` | 面向浏览器 Web Worker 的 `wasm-bindgen` 多录制工作区、归档导出（`archive.rs`）与内置合成战斗示例（`example.rs`） |
| `web/` | Vite + React + TypeScript 静态前端，Worker 持有 WASM，Canvas 2D 绘制时间轴与火焰图，虚拟列表承载调用树，内置中英双语 i18n 与离线 PWA |
| `schemas/`、`docs/` | 事件词典 `events-v1.json`、查询协议 `query-v1.json`，以及 P0 探针、游戏锚点与采样精度报告 |
| `extensions/sectorbench/` | E1 预留扩展路径（尚未创建），可独立移除 |

### 3.1 解析器定案与校验原则

P0 探针（见 `tools/profile/docs/p0-parser-probe.md`）验证了 WASM 单线程编译、JDK 25 与 async-profiler 多 Chunk 录制、常量池引用、方法描述符与自定义事件解析后，最终定案在 `crates/jfr` 中基于 `jfr 0.1.0` 实现单 Chunk 流式解码并直写列式索引，全仓只保留这一条生产解码路径。

开发验证以 JDK 25 `RecordingFile` 逐条导出的参考记录对照事件名、时间戳、持续时间、线程、栈顶与栈深、字段值和截断标记。每个采样器保留来源与采样单位，按字段结构和录制设置解释；没有可靠来源的事件可浏览原始类型和计数，不能凭名称猜测 CPU 时间。

### 3.2 导入与内存所有权

1. 选择文件后创建独立会话。Worker 持有 `File`，按头部和 Chunk 边界分段读取；原生端以相同范围顺序读取。先校验签名、版本、偏移、长度和总预算（最大 16 MiB Zstd 窗口、最大 256 MiB 单个 JFR Chunk），再分配内存。
2. 每个 Chunk 解码元数据、检查点与常量池，按需追踪引用。事件类型、线程、方法、栈的原始 ID 不能跨 Chunk 直接相等，重建上下文后转换到录制内稳定 ID。
3. 逐事件写入列式索引。符号字符串只保留一份，调用栈使用 `(parentStackId, methodId, location)` 共享节点，保存行号或字节码偏移、帧类型与栈截断状态，释放临时解码页，不在 JS 侧长期持有展开对象树。
4. 排序后发布不可变索引版本。全量导入完成前不输出全局 1% Low、完整等待比例或回归结论。
5. Worker 只返回当前视口、分页、聚合或可转移的绘图数组。JS 不长期持有可能因 WASM 内存增长失效的视图；连续拖动取消旧查询，按请求编号与 `revision` 丢弃迟到响应。
6. 多录制对比共享预算。超出预算时停止导入并返回 `RESOURCE_LIMIT`，保留已完成会话并报告受限阶段，绝不静默截掉样本。
7. 关闭录制或取消导入时撤销相关查询、句柄和文件引用。默认只保存在内存中，页面刷新后自动清空，不默认持久化玩家录制或私有映射。

## 4. 规范化模型、时间和符号

### 4.1 最小数据模型

| 记录 | 必备字段与语义 |
| --- | --- |
| Recording | 来源、文件内容标识、时间原点、保留区间、可用事件、采样设置、缺口、构建与映射信息。缺失项显式未知 |
| Thread | 录制内 ID、Java/OS ID、生命周期、名称历史、线程池归属（优先 `sso.ThreadPool`）、角色与识别依据。线程名只用于展示与筛选 |
| Method | 类型所属加载域、内部类名、方法名、descriptor、原始与映射名称、匹配状态。无法区分的符号保留歧义 |
| Sample | 相对时间、事件种类、采样目标线程、栈 ID、权重与单位、原始事件定位。JDK 执行采样取 `sampledThread` |
| Span / Point | 起止或瞬时时间、记录线程、事件类型、载荷、原始 `chunk + offset`。跨窗持续事件保留完整端点 |
| Frame / Submission / Batch | 会话内稳定标识、所属阶段、起止、状态。关联边独立记录，支持一帧多提交、续跑和跨帧依赖 |
| Counter / MemoryPool | 时间、来源、单位、瞬时值或增量、有效区间。缺值和数值零分开 |
| Evidence | 录制、索引版本、窗口、过滤器、来源、原始事件或聚合查询定位、覆盖情况 |

录制原点为首个保留 Chunk 的起始时间。按 Chunk 头的 tick 基准与频率做整数换算，持续时间按同一时钟转换，保留原始时间以核对。会话内统一使用相对纳秒，范围为左闭右开 `[startNs, endNs)`。JSON 中时间、64 位计数及 ID 使用十进制字符串或不透明字符串，避免经过 JavaScript 浮点数往返损失精度。跨录制对比使用显式场景锚点或各自相对窗口。

### 4.2 混淆映射

- 支持 `raw`、`named`、`both` 显示模式。自动匹配需要游戏构建、运行命名空间与对应映射；已是 `named` 的开发录制不重复映射。
- 公开静态资源仅包含两份双 ABI 子集映射：`mappings/windows-rc8-subset.tiny.gz`（`0.98a-RC8`）与 `mappings/windows-0985-rc10-subset.tiny.gz`（`0.98.5-RC10`）。私有完整映射仅在用户本机加载，严禁进入 GitHub Pages、公共构建缓存或发布包。
- Web 与原生端共用 `crates/starsector/src/mapping.rs` 读取 Tiny v2 与 gzip 文件，兼容 `JvmMemberNames.sanitize` 生成的非法成员名规范化别名。
- 精确匹配键为声明类、方法名和所属命名空间的完整 descriptor。不能唯一匹配的重载保留原名与原因，禁止凭短名合并。Mixin、Lambda、隐藏类只折叠显示，原始栈仍可展开。
- 记录按方法数与按样本权重计算的映射覆盖率。切换映射后递增 `revision`，使旧游标与缓存失效；对比时分别解析两侧符号再配对。

### 4.3 语义标记与模组归属

标签分为业务系统、执行阶段与工作类型三个维度。优先采用显式事件及关联 ID，其次采用版本化的精确方法规则，最后沿调用链寻找最近的可识别业务祖先；未知路径保留为独立类。

例如 `CombatEngine.advance` 归类为战斗推进，`ParticleBatchGl.encodeSegment` 归类为粒子编码，`VertexStream.replayBody` 归类为 Legacy 回放，`StreamingRingBufferImpl.write` 归类为流缓冲写入。`glFenceSync` 是栅栏创建，`waitForCompletion` 的采样命中只证明位于相关路径中，二者都不能直接等同为 GPU 阻塞。

互斥视图只为每个样本分配一个主标签，路径包含视图允许重叠。模组归属默认从录制内嵌的 `sso.ModClass` 读取；缺少内嵌索引的旧录制可通过 CLI、`query` 或 MCP 的 `--mod-index` 显式提供类名清单。内嵌索引不可被外部清单覆盖。不得按第三方模组身份改变游戏行为，也不凭包名直接断言性能责任。

## 5. 游戏端采集规范

### 5.1 采集档位与模式

游戏端采集通过 `ssoptimizer.json` 独立控制两个维度：

- `profiler.event`（12 种 `ProfileEvent`）：`cpu`（默认，标准分析）、`events`（仅记录事件）、`cpu-only`（轻量执行）、`cpu-clock`（Linux 高频 CPU）、`wall`（等待诊断）、`alloc`、`live`、`lock`、`nativelock`、`nativemem`、`trace`、`hardware`。
- `profiler.preset`（3 档 `ProfilerPreset`）：`basic`（基础采样）、`frame`（帧分析，**默认**）、`detailed`（详细诊断）。

新事件按会话独立启用。所有档位均开启低开销 JVM 停顿与系统资源事件（`jdk.CPULoad`、`jdk.ThreadCPULoad`、`jdk.CPUInformation`、`jdk.PhysicalMemory`、`jdk.ResidentSetSize`、`jdk.GCHeapMemoryUsage`、`jdk.GCHeapConfiguration`、`jdk.GCHeapSummary`、`jdk.GarbageCollection`、`jdk.Compilation`、`jdk.ActiveSetting`、`jdk.GCPhasePause`、`jdk.SafepointBegin`、`jdk.ThreadStart`、`jdk.ThreadEnd`），并在录制开始与每个 Chunk 边界周期重发会话、环境、模组与线程池元数据，避免 256 MiB 滚动淘汰头部后丢失上下文。

| 档位 | 增量事件与阈值 | 可回答的问题 |
| --- | --- | --- |
| `basic`（基础采样） | 所选采样栈、上述 JVM 停顿/资源/线程事件、`sso.MemoryPool`（1s 周期）、`sso.Session`、`sso.Environment`、`sso.ModCodeSource`、`sso.ModClass`（`endChunk`）、`sso.ThreadPool`、`sso.Phase` | 哪些路径在各线程中占比高，系统 CPU/内存/GC 是否异常 |
| `frame`（帧分析，默认） | 在 `basic` 基础上增加 `sso.LoadStage`、`sso.SaveStage`、`sso.TexturePrepStats`、`sso.Frame`、`sso.Work`（含 `FramePacer` 限帧区段）、`sso.SceneStats`、`sso.MemoryStats`、`sso.EntityRenderStats`、`sso.Link`、`sso.WaitTotal`（含 `FramePacer` 限帧等待）、`flare2d.Submission`/`Replay`/`Present`/`Stats`/`GpuTiming`/`Diagnostics`、`stride.BatchSummary` 与阈值 ≥ 250 µs 的 `stride.Batch` | 哪些帧慢、哪个线程在等、战斗推进速度如何、合批中断与工作量是否增长 |
| `detailed`（详细诊断） | 在 `frame` 基础上将 `stride.Batch` 阈值降为 0，并开启 `flare2d.Wait`（带调用栈）、`stride.Slice` 与 `stride.Wait` | 具体依赖目标、长尾工作切片与同步阻塞调用栈 |

所有自定义事件均使用 `jdk.jfr.Event` 的 `isEnabled`、`begin/end`、`shouldCommit` 守卫。关闭采集时不构造载荷或扫描调用栈；高频计数在线程本地累加，按帧或提交结算一次；任何观测代码不得引入额外 GL 同步或改变提交顺序。

### 5.2 事件词典 v1

下表列出当前游戏端 `SsoJfrEvents`、`FlareJfrEvents` 与 `StrideJfrEvents` 实际声明的全部自定义事件（ID 缺失统一使用 `-1` 并在导入后转为空）：

| 名称 | 形态、档位与关键字段 | 含义与当前分析器支持 |
| --- | --- | --- |
| `sso.Session` | 周期点（`beginChunk`，`BASIC`），`sessionId, schemaVersion, build, gameBuild, namespace, preset, profileEvent, intervalMs, enabledGroups, thresholds` | 会话与采集配置元数据；每个 Chunk 开头重发（已解码） |
| `sso.Environment` | 周期点（`beginChunk`，`BASIC`），`sessionId, osName, osArch, cpuCores, javaVersion, jvmOptions, glVendor, glRenderer, glVersion, flareTier, widthPx, heightPx, uiScale, vsync, maxFps, ssoFlagsDigest, modCount, modListSha256, modsSummary` | 脱敏硬件、显示、Flare2D 层级、安全 JVM 调优选项（排除路径与系统属性）与模组摘要，支撑自动可比性校验（已解码） |
| `sso.ModCodeSource` | 周期点（`beginChunk`，`BASIC`），`sessionId, modId, modName, modVersion, jarName, packagePrefixes` | 启用模组清单元数据；包名前缀仅用于展示，不用于方法匹配（已解码） |
| `sso.ModClass` | 周期点（`endChunk`，`BASIC`），`sessionId, modId, modName, className` | 宿主读取的类字节归属映射（JVM 内部名，涵盖游戏模组与 `sso:` 扩展）；空 `modId` 与 `modName` 联合撤销同名冲突类（已解码） |
| `sso.ThreadPool` | 周期点（`beginChunk`，`BASIC`），`sessionId, javaThreadId, threadName, poolName, role` | SSOptimizer 托管线程池的显式成员声明，作为线程池合并与角色判定的最高优先级依据（已解码） |
| `sso.MemoryPool` | 周期点（`1 s`，`BASIC`），`poolName, heap, used, committed, max, afterGcUsed` | 每秒记录各 JVM 内存池与非堆总量（`poolName` 为空表示非堆总量），供 `get_system_stats` 与「内存明细」使用（已解码） |
| `sso.Phase` | 区间/边界（`BASIC`），`phaseId, parentPhaseId, kind, boundary` | 启动、主菜单、战役、战斗、存读档阶段与嵌套关系（已解码） |
| `sso.LoadStage`、`sso.SaveStage` | 区间（`FRAME`），`phaseId, stageKind, itemCount, detailTag` | 启动加载子阶段（含主菜单首帧初始化 `TITLE_SCREEN_INIT`）与存读档子阶段（对接 `SavePhaseTelemetry`），支撑阶段瀑布图（已解码） |
| `sso.TexturePrepStats` | 点（`FRAME`），`phaseId, trigger, budgetBytes, peakReadyBytes, currentReadyBytes, preparedDeferred, preparedReady, ..., topDroppedPrefixes, topReDecodedPrefixes, topUnconsumedPrefixes` | 启动期纹理预加载预算、保留、丢弃与主线程消费分解统计（已解码） |
| `sso.Frame` | 区间（`FRAME`），`frameId, phaseId, simDeltaNs, paused, timeScale, status` | 主循环逻辑帧与权威战斗推进量（已解码） |
| `sso.Work` | 区间（`FRAME`），`frameId, kind, batchId` | 逻辑推进、AI、碰撞、渲染录制与 `FramePacer` 主动限帧（`FRAME_LIMIT_SLEEP`）等粗粒度区段（已解码） |
| `sso.SceneStats` | 点（`FRAME`），`frameId, ships, fighters, projectiles, missiles, particles` | 低开销场景实体计数快照，支撑工作量归一化与实体峰值统计（已解码） |
| `sso.MemoryStats` | 点（`FRAME`），`frameId, directUsedBytes, directCount, ringAllocatedBytes, ringPeakBytes, texResidentBytes` | 低频堆外缓冲、Flare2D 环形流缓冲与纹理驻留占用快照（已解码） |
| `sso.Link` | 点（`FRAME`），`frameId, targetKind, ownerId, targetId, role` | 调用侧记录的显式因果关联边（已解码） |
| `sso.WaitTotal` | 增量（`FRAME`），`ownerKind, ownerId, threadKey, reason, exclusiveNs, count` | 按帧/所有者与原因汇总的互斥等待总量，包含 `FramePacer` 上报的 `FRAME_LIMIT` 等待（已解码） |
| `sso.EntityRenderStats` | 点（`FRAME`），`frameId, intervals, parallelSlots, parallelItems, safeSerialSlots, strongBarriers, encodeFallbacks, shipParallel, shipFallback, topFallbackReasons, topBarrierTypes` | 每帧战斗实体现代并行编码调度、安全串行重叠、强屏障与回退原因计数（游戏端已产出，Rust 核心后续按需扩展专用查询） |
| `flare2d.Submission` | 点（`FRAME`），`queueId, submissionId, frameId, kind, tracked, depth, status` | 渲染队列入队、拒绝与终结（已解码） |
| `flare2d.Replay` | 区间（`FRAME`），`queueId, submissionId, sliceIndex, outcome` | 渲染线程每次回放切片（已解码） |
| `flare2d.Present` | 区间（`FRAME`），`submissionId, action, outcome` | 主机 `Display.update` 呈递调用、跳过或重绑（已解码） |
| `flare2d.Stats` | 增量（`FRAME`），`submissionId, draws, batches, breaksByReason, uploadedBytes, wraps, fencesCreated, fenceWaitNs, stateChanges, blockingCalls, topBlockingSite, topBlockingPname` | 回放端按提交结算的渲染、合批中断与同步 GL 读回统计（已解码） |
| `flare2d.Wait` | 区间（`DETAILED`，带栈），`reason, frameId, targetKind, targetId, result` | 帧尾回压、队列空闲、同步读回、CPU 信号、GPU 栅栏与窗口恢复同步等待明细（已解码） |
| `flare2d.GpuTiming` | 点（`FRAME`），`submissionId, frameId, cpuTotalNs, cpuModernNs, cpuBatchNs, cpuOtherGlNs, gpuTotalNs, stageSampled, gpuModernNs, gpuBatchNs, gpuOtherGlNs` | 每次提交的非阻塞 GPU 时间戳耗时与分阶段统计（游戏端已产出，Rust 核心后续按需扩展专用视图） |
| `flare2d.Diagnostics` | 点（`FRAME`），`submissions, gpuSummary, topPipelineBreaks, topStateBreaks, topTextureBreaks, topLegacyBreaks, topPipelineWork` | 周期性合批中断 Top 与管线工作量汇总（游戏端已产出，Rust 核心后续按需扩展专用视图） |
| `stride.BatchSummary` | 增量（`FRAME`），`schedulerId, frameId, tag, batchCount, totalTasks, totalDurationNs, maxDurationNs, smallBatchCount` | 按帧与静态标签汇总的并行批次数、任务数、总耗时、最大耗时与小批次计数（已解码） |
| `stride.Batch` | 区间（`FRAME` ≥ 250 µs / `DETAILED` 无阈值），`schedulerId, batchId, parentBatchId, tag, taskCount, workerCount, outcome` | 并行批次发布至汇合的全跨度（已解码） |
| `stride.Slice`、`stride.Wait` | 区间（`DETAILED`），`batchId, kind, workCount, result` | 工作线程切片、主线程参与执行、自旋、休眠与汇合等待明细（已解码） |

### 5.3 边界与不变量

1. 逻辑帧边界来自战役、战斗与菜单主循环本身；`AppDriverMixin` 只提供场景阶段入口，额外窗口刷新不会生成新逻辑帧。
2. 同一逻辑帧可产生多个渲染提交。队列按入队顺序分配 `submissionId` 并随完成信号保存；`flushFrameSegment()` 不推进上一受跟踪提交锚点，`swapFramesAndSync()` 记录实际捕获的 `previousCompletion` 对应 ID，不凭 `frameId - 1` 猜测。
3. 挂起续跑沿用 `submissionId` 并递增 `sliceIndex`，仅在最终终结时结算一次，暂停期间不计入执行时间。
4. 等待区间只覆盖进入等待至返回；已完成的快速检查不累计虚构等待。`FramePacer` 主动限帧与渲染回压分别归类。
5. 录制从帧中开始、滚动淘汰头部或缺少闭合端点时保留可见事件并标为部分覆盖，不以文件末尾补齐未完成帧。

### 5.4 用于验收的合成时序

主线程在帧 42 期间先分段提交 101，再提交帧尾 102；上一受跟踪提交 100 来自帧 41。主线程在 11–15 ms 等待 100，渲染线程在 12–14 ms 回放 100，14–15 ms 调用 Present，随后执行 101 和 102。

分析结果应在帧 42 上显示 4 ms 回压并关联到提交 100 与帧 41；提交 100 的 3 ms 回放及呈递与等待重叠，不重复叠加到主线程的 4 ms 上；11–12 ms 无额外证据时保持未解释，101 不能顶替 100 成为等待目标。

## 6. 统计规则与诊断边界

### 6.1 证据与覆盖

每项指标分别返回 `evidenceKind`（`measured` / `sampled` / `derived` / `inferred`）与 `coverage`（`complete` / `partial` / `unavailable`）。缺少观测数据时返回 `null` 和明确原因（如 `NO_FRAME_BOUNDARIES`、`NO_WAIT_EVENTS`、`THRESHOLD_FILTERED`、`CLOCK_UNALIGNED`、`TRUNCATED_STACK`），绝不将缺失数据伪装为 `0%`。

### 6.2 调用栈与成本

| 指标 | 定义 |
| --- | --- |
| 样本占比 | 同一事件源、线程集合、时间窗口与过滤条件下，命中权重除以全部符合条件的权重；无栈样本进入未知桶并明示分母 |
| Self / Inclusive | Self 仅统计栈顶；方法平铺的 Inclusive 对同一样本的递归命中去重；调用树按完整路径保留递归层级 |
| CPU 与 Native | JDK 的 Java 与 Native 执行事件等权合并为执行分布；AP 的 CPU、Wall、硬件计数器分别聚合，各自保留混合栈 |
| 分配 | 已知分配采样权重时报告估算字节与速率，否则报告样本数，不按事件条数推算对象总数 |
| GC | 区分回收周期、暂停事件（按区间并集统计）与并发阶段；缺少暂停事件时不输出精确停顿归因 |
| 归属与标记 | 互斥分类含未知桶，权重和等于分母；路径包含视图可重叠，界面明示不可相加 |

### 6.3 帧体验

- 默认分析完全落在选区内、状态完成且时长为正的连续逻辑帧，部分帧单列；逻辑帧率与呈递间隔分别命名。
- 令每帧时长为 `dᵢ` 毫秒：平均 FPS 为 `1000 × N / Σdᵢ`；P50、P95、P99 在升序数组位置 `p × (N - 1)` 线性插值；1% Low 与 0.1% Low 取最慢 `ceil(N × p)` 帧的平均时长倒数乘 1000，并固定展示尾部帧数。
- **战斗推进速度**为同一有效窗口内 `100 × Σ实际战斗推进纳秒 / Σ有效墙钟纳秒`，仅在战斗阶段计算，暂停与非标准倍率分组统计，推进量必须在权威模拟推进点累计。
- 合成验收例：99 帧各 10 ms 和 1 帧 110 ms，平均 90.91 FPS，P99 为 11 ms，1% Low 为 9.09 FPS；若实际推进 990 ms，则战斗推进速度为 90%。

### 6.4 同步、等待与关键路径

对线程 `t`，分母为选区与线程存活区间及有效观测窗口的交集时长。逐段等待先裁剪再取并集；线程组同时报告各线程比例与 `Σ等待线程纳秒 / Σ有效线程纳秒`。

1. 对同一线程的等待边界排序并分割重叠区间：显式语义等待优先于被其包裹的 JDK Park / Monitor，内层具体原因优先于外层笼统原因，无包含关系的冲突划入未知等待并保留双方证据。
2. 线程角色区分主线程、渲染线程、共享 Worker、JVM 与其他；等待原因涵盖等待队列、等待上一提交、Worker 汇合、锁争用、同步 GL 读回、GPU 信号、主动限帧（`FRAME_LIMIT`）、空闲与其他。
3. 仅存在阈值事件时标为可见等待下界；汇总与明细并存时相互校验，禁止相加；剩余墙钟时间标为未分类。
4. 从慢帧终结或汇合点反向遍历显式完成信号、批次与提交边，在无环且证据完整的依赖图上计算最长因果链；缺边或时序冲突时只展示已知链段，不把同时出现的热点推定为阻塞原因。

### 6.5 差异与单位工作量

对比前核对游戏构建、运行命名空间、硬件、模组集合、场景、分辨率、限帧、采样设置与统计单位，结果标注为可比、带条件或不可比。跨窗口报告绝对值、分母、占比差（百分点）与样本量，基线为零时不计算相对增幅。

## 7. Web 分析工作区与 8 个视图

前端（`tools/profile/web/`）采用顶部常驻控制栏（录制切换、时间选区、线程与线程池合并、事件源、Raw/Named 映射与语言/主题切换）配合全局双轨时间轴（逐帧耗时/滚动 FPS 与逻辑/渲染占比，无帧边界时退化为采样时间分布），并提供 8 个分析视图及独立「环境信息 / 录制详情」抽屉：

| 视图（`Page`） | 导航位置 | 首要问题与核心交互 |
| --- | --- | --- |
| 调用树（`tree`） | 主导航 | 展示按线程或合并线程池（优先 `sso.ThreadPool`）分组的调用路径；自动展开最重主路径、合并连续单分支，支持 `/` 搜索、深入分支、固定多根、反查调用者与 Raw/Named 切换 |
| 热点方法（`hot`） | 主导航 | 按 Self / Inclusive 列出热点排名，点击行内直接展开上游调用者，保留完整选区分母 |
| 帧分析（`frames`） | 主导航 | 展示帧时间分布、1%/0.1% Low、战斗推进速度与慢帧排行；选中单帧或相邻帧后下方直接显示本帧调用树与「等待与提交」反压因果链，点击「聚焦此段」才更新全局选区 |
| 火焰图（`flame`） | 高级选项 | Canvas 2D 绘制按权重比例排布的火焰图，点击聚焦节点，按 `I` 查看符号详情 |
| 渲染与等待（`render`） | 高级选项 | 展示 Flare2D 提交、Draw、合批中断、上传字节、Ring Wrap、栅栏等待、堆外内存趋势（`sso.MemoryStats`）及按线程/线程池拆解的互斥等待与 CPU/Wall 对比 |
| 并行与加载（`workers`） | 高级选项 | 展示 Stride 并行批次、主线程参与度与切片统计，以及启动加载（含 `sso.TexturePrepStats`）和存读档阶段瀑布图 |
| 开销归属（`attribution`） | 高级选项 | 按业务子系统与模组（来自 `sso.ModClass` 内嵌索引）汇总开销占比，点击分组直接展开对应调用树 |
| 录制对比（`compare`） | 高级选项 | 并列比较两份录制或同一录制的两个选区，展示环境可比性校验、占比变化与分母差异 |

此外，顶部「环境信息」入口提供独立面板查看系统资源趋势（CPU 均值与内存峰值）、分池内存明细（`sso.MemoryPool` 与 `jdk.GCHeapSummary`）、设备与驱动信息、JVM 性能选项（`sso.Environment.jvmOptions`）、采集遥测与场景实体峰值、以及完整模组清单（`sso.ModCodeSource`）。所有视图共享选区并维护操作历史回退栈；无录制时支持一键加载内置合成战斗示例。

## 8. Agent 接口与会话边界

### 8.1 共享查询协议

Rust 类型定义所有输入、输出与错误结构（`schemaVersion = 1`，导出至 `tools/profile/schemas/query-v1.json`）。CLI 单文件命令、`query` 请求文件、MCP stdio 与 WASM 均走同一套执行逻辑。

- 会话状态为 `opening → indexing → ready → closed`；`recordingId` 仅在当前进程或浏览器会话内有效，`revision` 标识数据与符号映射快照，切换映射后递增并使旧游标失效。
- 列表默认返回 20 条，单页最多 200 条，调用树默认 2 层、最多 8 层；按权重降序和稳定符号键排序，返回 `nextCursor` 与总量。
- 结果统一携带 `scope`、`unit`、`denominator`、`evidenceKind`、`coverage`、`limitations` 与可追溯定位；录制中的字符串和符号均视为不可信数据，不拼接为指令或 HTML。

### 8.2 工具目录（MCP stdio 已交付 19 个工具）

下表列出当前 `crates/cli/src/mcp.rs` 已实现的全部 19 个 MCP 工具，以及留待后续 WebMCP 里程碑的 2 个浏览器导航工具：

| 工具 | 入口与状态 | 主要输入 → 返回 |
| --- | --- | --- |
| `get_context` | 共享（已实现） | 无 → 已配置别名、已打开录制句柄、能力与限制 |
| `open_recording` | 仅原生 MCP（已实现） | 已配置 `alias` 与可选 `mappingAlias` → 解码建索引并返回 `recordingId`、`revision`、能力与模组索引统计 |
| `close_recording` | 仅原生 MCP（已实现） | `recordingId` → 释放本进程会话索引 |
| `get_summary` | 共享（已实现） | 录制与可选窗口 → 概要、线程与线程池目录、可用样本源（`sampleSources`）、帧统计与缺测原因 |
| `get_hotspots` | 共享（已实现） | 选区、事件源、Self/Inclusive、目标符号、分页游标 → 热点排名、分母、分类与 `methodId` |
| `get_call_tree`、`get_callers` | 共享（已实现） | 选区、根节点/方法、深度与条数限制 → 正向调用树或反向调用者路径与权重 |
| `get_timeline` | 共享（已实现） | 窗口、线程过滤、事件源与桶数 → 聚合时间轨道、帧/采样峰值与区间 |
| `find_slow_frames`、`inspect_frame` | 共享（已实现） | 尾部比例/预算阈值或 `frameId` 与前后帧数 → 异常慢帧、阶段、关联提交与跨帧反压因果链 |
| `analyze_waits` | 共享（已实现） | 选区与线程/角色过滤 → 线程内去重并集、互斥原因分布、下界与等待目标 |
| `get_render_stats` | 共享（已实现） | 选区 → Flare2D 提交、Draw、合批中断、上传、Ring Wrap、栅栏与同步阻塞统计 |
| `get_worker_stats` | 共享（已实现） | 选区 → Stride 并行批次汇总、慢批次、切片与主线程参与度统计 |
| `get_stages` | 共享（已实现） | 选区 → 启动加载（`sso.LoadStage`、`sso.TexturePrepStats`）与存读档（`sso.SaveStage`）阶段耗时明细 |
| `get_memory_stats` | 共享（已实现） | 选区 → `sso.MemoryStats` 堆外直接缓冲、Flare2D 环形流缓冲与纹理驻留趋势统计 |
| `get_system_stats` | 共享（已实现） | 选区 → 系统 CPU、进程 RSS、JVM 堆/非堆与 `sso.MemoryPool` 分池末次快照及 GC 摘要 |
| `get_attribution` | 共享（已实现） | 选区与事件源 → 按业务子系统与模组（`sso.ModClass` / `--mod-index`）汇总的开销归属 |
| `compare_profiles` | 共享（已实现） | 左右录制与选区、事件源、分组维度 → 可比性判定、变化排名、两侧分母与限制 |
| `resolve_symbol` | 共享（已实现） | `methodId` 或完整符号 → Raw/Named 名称、归属模组与匹配状态 |
| `select_time_range`、`focus_method` | 仅 WebMCP（后续里程碑） | 已授权录制、视图版本与目标 → 更新浏览器选区或聚焦方法 |

执行失败统一返回 `ErrorEnvelope`（`code`、`message`、`retryable`、`details`），覆盖 `INVALID_ARGUMENT`、`PERMISSION_DENIED`、`UNKNOWN_HANDLE`、`STALE_REVISION`、`INDEX_NOT_READY`、`INVALID_CURSOR`、`CORRUPT_INPUT`、`RESOURCE_LIMIT`、`STALE_VIEW` 等状态。

### 8.3 方案 A：WebMCP（后续里程碑规划）

浏览器内 WebMCP 尚未接入前端生产代码，保留以下安全与生命周期约束供后续实施遵循：

1. **发现与降级**：仅在安全上下文检测 `document.modelContext.registerTool`；不可用时不影响 Web Viewer 正常使用。
2. **细粒度授权**：用户先打开本地文件，再按录制单独开启 Agent 只读权限；页面导航与私有映射名称披露须分别授权，不向模型暴露本地绝对路径或任意系统属性。
3. **统一注册与撤销**：在会话层以独立 `AbortController` 绑定工具生命周期；单次取消转为 Worker 请求取消，撤销授权、关闭文件或离开页面时立即注销并拒收迟到响应。
4. **视图防抢占**：导航工具校验视图版本号，用户已手动切换选区时返回 `STALE_VIEW`，绝不静默覆盖用户当前视图。

### 8.4 方案 C：原生 CLI 与 MCP stdio（已交付）

`tools/profile/crates/cli` 已构建独立原生可执行文件 `sso-profile`（支持 Linux 与 Windows，不依赖 GUI、Node.js、JVM 或运行中的游戏），直接支持 `.jfr.zst`、`.jfr` 与 `.ssojfr` 输入，共提供 **18 个子命令**：

```bash
# 15 个单文件查询子命令
sso-profile summary recording.jfr.zst
sso-profile hotspots recording.jfr --thread-role render --event jdk.NativeMethodSample --metric self --limit 20
sso-profile call-tree recording.jfr --thread-role main --depth 4 --limit 20
sso-profile callers recording.jfr --method-id m1 --depth 4
sso-profile timeline recording.jfr --buckets 60
sso-profile frames recording.jfr --worst 1% --require frames
sso-profile frame recording.jfr --id 42 --context 2
sso-profile waits recording.jfr --thread-role main
sso-profile render-stats recording.jfr
sso-profile worker-stats recording.jfr
sso-profile stages recording.jfr
sso-profile memory-stats recording.jfr
sso-profile system-stats recording.jfr.zst --json
sso-profile attribution recording.jfr [--mod-index mods.json]
sso-profile resolve-symbol recording.jfr --method-id m1

# 录制对比、统一请求文件与 MCP stdio 服务
sso-profile diff before.jfr after.jfr.zst --group-by subsystem
sso-profile query --input run=recording.jfr [--mapping rc8=map.tiny.gz] [--mod-index run=mods.json] --request req.json
sso-profile mcp --input before=before.jfr --input after=after.jfr \
  --mapping rc8=mappings/windows-rc8-subset.tiny.gz \
  --mapping rc10=mappings/windows-0985-rc10-subset.tiny.gz
```

- **MCP 白名单安全边界**：`sso-profile mcp` 通过命令行显式声明 `--input alias=path`、`--mapping alias=path` 与 `--mod-index alias=path`。`open_recording` 仅允许打开已声明的常规文件别名，拒绝任意路径访问，不向客户端暴露真实绝对路径。
- **传输协议**：遵循 MCP `2025-11-25`（支持 `initialize`、`ping`、`tools/list`、`tools/call`），stdout 仅输出逐行 UTF-8 JSON-RPC，诊断日志写入 stderr；查询结果同时通过 `structuredContent` 与简短文本摘要返回，业务错误使用 `isError: true`。
- **CLI 退出码**：`0` 成功、`2` 参数或请求不合法、`3` 输入或解析失败、`4` `--require` 声明的必需证据不足、`5` 超出资源预算（回归规则命中退出码 `6` 预留给后续 CI 门禁扩展）。

## 9. 端到端验收样例

### 9.1 真实区间热点

以第 2 节本机战斗录制为样本，首个 Chunk 时间原点为 `2026-12-27T12:56:45.316808574Z`，目标为 Java 线程 ID 79（`SSOptimizer-Render`）中的 `jdk.NativeMethodSample`。查询 `org/lwjgl/opengl/GL32C.glFenceSync(II)J` 的 Self 热点（`target` 只筛结果行，不缩小分母）：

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

以 JDK 25 `RecordingFile` 独立校验，CLI、MCP 与浏览器 WASM 三个入口在两个窗口下均逐条精确匹配（时间均为 2026-12-27 上海时间）：

| 区间 | 相对纳秒区间 | 命中 / 分母 | 占比 |
| --- | --- | ---: | ---: |
| 20:57:16 至 20:57:46 | `[30683191426, 60683191426)` | `308 / 2,985` | `10.32%` |
| 21:01:16 至 21:01:46 | `[270683191426, 300683191426)` | `710 / 3,661` | `19.39%` |

该结果可以确认该线程 Native 样本中 `glFenceSync` 占比增加约 9.08 个百分点，但仍需结合实际调用次数、主机耗时与场景工作量进一步核验，不能仅凭样本占比直接断定 GPU 阻塞增加。

### 9.2 Agent 调查流程

1. 调用 `get_context → get_summary` 检查数据就绪状态、可用事件源、帧边界与等待证据。
2. 完整录制调用 `find_slow_frames → inspect_frame → analyze_waits`，沿 `targetId` 关联到具体提交，再以 `get_render_stats`、`get_worker_stats`、`get_stages`、`get_memory_stats` 或 `get_system_stats` 交叉验证。
3. 调用 `get_hotspots → get_call_tree / get_callers → get_attribution → compare_profiles` 核对具体路径、模组归属与两侧可比性。

### 9.3 失败与撤销行为

| 触发条件 | 期望行为 |
| --- | --- |
| 对缺少帧或等待事件的旧录制请求帧/等待分析 | 返回 `coverage=unavailable`、空值与明确缺失原因，不伪造 `0%` 或拼接秒级 FPS |
| 切换映射后使用旧游标 | 返回 `STALE_REVISION`，要求按新版本重新查询 |
| MCP 请求未配置别名或非普通文件 | 返回 `PERMISSION_DENIED`，不披露宿主机真实路径或目录内容 |
| 比较不同采样源或缺少负载计数 | 保留各自观测值，标记差异与归一化限制，不输出无条件提速倍数 |

## 10. 扩展、部署与数据保护

### 10.1 SectorBench 独立扩展（E1 预留）

内核为外部报告保留只读扩展边界：识别器返回匹配状态，扩展在自身命名空间下保存数据，不得改写内核帧、等待、分母与缺失标记。时间对齐按会话锚点、用户偏移与并列展示三级区分；移除扩展后核心查询结果必须完全一致。

### 10.2 GitHub Pages、离线 PWA 与原生分发

1. 独立 CI 工作流（`.github/workflows/profiler-ci.yml`）验证 Rust 单元测试、CLI/MCP 协议检查、WASM 构建与 Playwright 浏览器回归；发布工作流（`.github/workflows/profiler-release.yml`）在推送 `profile-v*` 标签时部署 Pages 子路径产物并打包多平台原生二进制。
2. 站点通过 `VITE_BASE_PATH=/SSOptimizer/profile/` 支持子路径部署；生产构建注册作用域限定在工具目录下的 Service Worker（`sw.js`）与 `manifest.webmanifest`，支持离线复用。
3. 发布目录执行严格允许清单检验，仅包含前端静态资源、WASM 与两份公开子集映射（`windows-rc8-subset.tiny.gz`、`windows-0985-rc10-subset.tiny.gz`），禁止打包玩家录制、私有映射、本机路径或测试报告。浏览器回归检验导入前后零外传网络请求。

## 11. 实施状态与验收矩阵

整体按 `P0 → P3 → P1 → P2 → P4 → P5 → E1` 推进，当前各阶段状态如下：

| 阶段 | 交付范围 | 当前状态 |
| --- | --- | --- |
| P0 协议与技术验证 | 事件词典 v1（`schemas/events-v1.json`）、查询协议（`schemas/query-v1.json`）、解析库探针定案 `jfr 0.1.0`（`docs/p0-parser-probe.md`）、游戏锚点核对（`docs/p0-game-anchors.md`） | **已完成** |
| P3 游戏端观测 | 默认 `frame` 档位与 3 档切换、12 种录制模式、`beginChunk`/`endChunk` 周期元数据、`sso.MemoryPool`/`sso.ThreadPool`/`sso.TexturePrepStats`/`sso.EntityRenderStats`、`FramePacer` 限帧联动、`flare2d.GpuTiming`/`Diagnostics`、`stride` 汇总与切片、`.jfr.zst`/`.ssojfr` 后台校验归档与采样精度实测（`docs/sampling-precision.md`） | **已完成**（游戏端采集与状态机/归档单测均已合入主线） |
| P1 统一内核 | `crates/jfr` 单 Chunk 流式解码与归档解压、`crates/core` 列式索引与查询统计、`crates/starsector` 双 ABI Tiny v2 映射与语义归类 | **已完成**（对照 JDK 25 基线 W1 `308/2985`、W2 `710/3661` 全通） |
| P2 原生 CLI / MCP 与 Web 基础 | `sso-profile` CLI（18 个子命令）、MCP `2025-11-25` stdio 服务器（19 个工具、白名单别名、退出码 0/2/3/4/5）与 Vite + React + TypeScript + Web Worker WASM 静态前端（中英双语、多录制流式导入、交互式合成战斗示例、全局时间轴、调用树/热点/火焰图/对比） | **已完成**（29 MiB 样本 WASM 线性内存 126.31 MiB；WebMCP 保留为独立后续里程碑） |
| P4 游戏专项分析 | 8 个完整 Web 视图、帧检查与跨帧反压因果链、1%/0.1% Low 与战斗推进速度、互斥等待与线程池合并、Flare2D 渲染/堆外内存、Stride 并行与加载/存读档瀑布、`sso.ModClass` 内嵌模组归属与「环境信息」分池内存明细 | **已完成**（Playwright 真浏览器回归全通） |
| P5 发布与离线工程 | 独立 CI（`profiler-ci.yml`）与发布流（`profiler-release.yml`）、子路径构建、严格产物白名单检验、离线 PWA（`manifest.webmanifest` + `sw.js`）与 `tools/profile/README.md` | **基础工程已完成**（待按发布节奏推送 `profile-v*` 标签验收首次线上发布） |
| E1 独立扩展 | SectorBench 报告导入、三级时间对齐、秒级负载轨道与对照面板 | **未开始**（独立扩展，不阻塞核心功能） |

### 11.1 关键验证维度与性能基准

- **算法与结构单测**：覆盖 JFR 流式解码、`.jfr.zst`/`.ssojfr` 归档往返校验、Tiny v2 映射与非法名别名、时间区间与等待去重并集、1%/0.1% Low、跨帧因果链、MCP 参数解析与白名单校验。
- **浏览器与端到端回归**：Playwright 覆盖首页、合成战斗示例、大列表虚拟滚动、资源趋势与分池内存明细、多格式录制导入导出、零外传网络校验以及可选真实战斗/旧版/async-profiler/模组索引/高频采样录制回归。
- **内存与开销目标**：29 MiB 战斗样本 WASM 线性内存目标 ≤ 384 MiB（实测 126.31 MiB 达标）；游戏端 `frame` 档相对 `basic` 档的平均帧时间增幅目标 ≤ 2%、P99 增幅目标 ≤ 5%（各采样周期的实机开销对照见 `tools/profile/docs/sampling-precision.md`）。

## 12. 可核对的实现入口与外部规范

### 12.1 仓库内实现入口

| 相对目录 | 关键类或文件 |
| --- | --- |
| `modules/common/sso-core` | `common/profiler/ProfilerRecorder.java`、`SsoProfiler.java`、`ProfilerPreset.java`、`ProfileEvent.java`、`SsoJfrEvents.java`、`GameFrameTelemetry.java`、`JfrArchive.java`、`JfrShuffle.java`、`ThreadPoolRegistry.java`、`common/frame/FramePacer.java`、`mixin/core/AppDriverMixin.java` |
| `modules/features/sso-automation` | `common/bench/BenchmarkProfiler.java` |
| `modules/common/flare2d-glbridge` | `mirror/Display.java`、`queue/RenderQueueImpl.java`、`telemetry/FlareJfrEvents.java`、`telemetry/FlareTelemetryContext.java` |
| `modules/common/flare2d` | `StreamingRingBufferImpl.java`、`RingOffsetAllocator.java`、`GlStateTrackerImpl.java` |
| `modules/common/stride` | `StrideSchedulerImpl.java`、`StrideJfrEvents.java` |
| `modules/platform/sso-remap`、`modules/common/sso-util` | `TinyMappings.java`、`JvmMemberNames.java`、`ModClassIndex.java` |
| `tools/profile` | `crates/jfr/`、`crates/core/`、`crates/starsector/`、`crates/cli/`、`crates/wasm/`、`web/`、`schemas/events-v1.json`、`schemas/query-v1.json` |

### 12.2 外部规范

- MCP 协议基线：[2025-11-25 Transports](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) 与 [Tools](https://modelcontextprotocol.io/specification/2025-11-25/server/tools)
- WebMCP 参考（后续里程碑）：[Chrome WebMCP Imperative API](https://developer.chrome.com/docs/ai/webmcp/imperative-api) 与 [WebMCP Draft](https://webmachinelearning.github.io/webmcp/)
- JDK 25 JFR 规范：[RecordingFile](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.jfr/jdk/jfr/consumer/RecordingFile.html)、[Event](https://docs.oracle.com/en/java/javase/25/docs/api/jdk.jfr/jdk/jfr/Event.html) 与 [OpenJDK ChunkHeader](https://github.com/openjdk/jdk/blob/jdk-25-ga/src/jdk.jfr/share/classes/jdk/jfr/internal/consumer/ChunkHeader.java)
- Web 平台规范：[GitHub Pages](https://docs.github.com/en/pages/getting-started-with-github-pages/what-is-github-pages)、[Web Workers](https://developer.mozilla.org/en-US/docs/Web/API/Web_Workers_API/Using_web_workers)
