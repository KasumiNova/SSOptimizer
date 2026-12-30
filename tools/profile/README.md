# SSOptimizer JFR Profiler (`tools/profile`)

面向 Starsector 与 SSOptimizer 的专用离线 JFR 性能分析器，与主 Gradle 构建完全解耦，由同一份 Rust 核心驱动原生 CLI、MCP stdio 与浏览器 Web/WASM 前端。

## 从录制开始

在 SSO 设置中选择采集档位（默认「帧分析」），点击「开始录制」，复现问题后「停止并导出」。等后台校验完成，点击「打开目录」，将导出的录制拖入 [SSO Profiler](https://kasuminova.github.io/SSOptimizer/profile/)。需要分析具体的等待区间与并行切片时，使用「详细诊断」档位录制较短的片段。

Agent 从 [Profiler 使用技能](../../.agent/skills/workflow-ssoptimizer-profiler/SKILL.md) 开始，按 [CLI、query 与 MCP 调用规范](../../.agent/skills/workflow-ssoptimizer-profiler/reference/invocation.md) 查询。所有入口默认使用 `summary.sampleSources` 的首项作为开销类型。手动指定时，CLI 传 `--event`，`query`、MCP 和 WASM 传 `eventType`。

### 录制格式与导出

游戏内的「报告压缩方式」对应 `profiler.compression`，在新录制开始时生效。Web、CLI、`query` 和 MCP 都能直接打开以下文件，也可以混合对比。

| 设置值 | 输出 | 取回原始 JFR |
| --- | --- | --- |
| `zstd`（默认） | `.jfr.zst`，原始字节按顺序写入标准 Zstd 6 流 | Web 导出或运行 `zstd -d combat.jfr.zst -o combat.jfr` |
| `shuffle`（实验性） | `.ssojfr`，按事件分组重排后分块使用 Zstd 6 | 用 Web 导出；通用 Zstd 工具无法还原分组顺序 |
| `none` | `.jfr`，不压缩 | 直接交给 JDK 或其他 JFR 工具 |

在 Web 的「录制」菜单或「录制详情」选择「导出原始 JFR」。导出包含整段录制的原始字节，保留所有事件、符号和环境信息，当前选区、筛选与映射不会写回。导出前请保留源文件，浏览器需要重新读取它。分析器支持最大 16 MiB 的标准 Zstd 窗口和最大 256 MiB 的单个 JFR Chunk。

手动和自动录制结束后，游戏在后台压缩，并解压临时文件与原件逐字节比对。校验和写入成功后才移除本次录制的原件，失败时保留原件并记录原因。压缩期间需要容纳两份文件的磁盘空间。归档只减小单份文件体积，保留分段数量，不处理历史文件。独立基准工具继续输出原始 JFR。

### 采集档位与模式

[采集周期与游戏开销](docs/sampling-precision.md) 记录了本机 2 ms 到 100 µs 对照、仅记录事件的战斗短测与局限。`profiler.preset` 控制业务观测事件详细度，`profiler.event` 独立控制调用栈采集方式。

| 采集档位（`profiler.preset`） | 记录内容 | 适用场景 |
| --- | --- | --- |
| `basic` 基础采样 | 所选模式的采样栈、JVM 停顿（`jdk.GCPhasePause`/`jdk.SafepointBegin`）、线程生命周期、每秒资源与分池内存（`sso.MemoryPool`）、会话/环境/模组/线程池元数据与场景阶段 | 轻量排查采样热点与系统资源变化 |
| `frame` 帧分析（默认） | 在 `basic` 基础上增加帧边界与战斗推进量（`sso.Frame`）、粗粒度工作区段与限帧等待（`sso.Work`/`sso.WaitTotal`，含 `FramePacer` 联动）、加载/存读档阶段（`sso.LoadStage`/`sso.SaveStage`/`sso.TexturePrepStats`）、场景与堆外内存统计、Flare2D 提交/回放/呈递/统计/GPU 计时/诊断（`flare2d.Submission`/`Replay`/`Present`/`Stats`/`GpuTiming`/`Diagnostics`）以及 Stride 按帧汇总与 ≥ 250 µs 慢批次 | 日常定位慢帧、帧尾反压、渲染批次与并行瓶颈 |
| `detailed` 详细诊断 | 在 `frame` 基础上将 `stride.Batch` 阈值降为 0，并开启逐段阻塞等待（`flare2d.Wait`，含调用栈）与并行工作切片明细（`stride.Slice`/`stride.Wait`） | 短时深挖具体阻塞来源、长尾切片与依赖链 |

| 模式（`profiler.event`） | 数据与限制 |
| --- | --- |
| `events` 仅记录事件 | 所有平台均可用。关闭周期性抓栈，配合 `frame` 直接查看帧、GC、渲染和调度 |
| `cpu` 标准分析 | 支持 AP 的平台由 AP 采集 CPU 与 Wall，JFR 同步记录业务事件、GC 与超过阈值的等待。Windows 使用 JDK 执行栈和等待事件 |
| `cpu-only` 轻量执行 | 保留执行栈和所选档位的业务事件，不额外采集 Wall 或标准模式的 JVM 等待 |
| `wall` 等待诊断 | AP 同时抓 CPU 和 Wall，均用 `intervalMs`，优先查看 Wall |
| `cpu-clock` 高频 CPU | Linux 用户态 perf，`cpuIntervalUs` 范围 100–10000，Wall 另用 `wallIntervalMs` |
| `alloc`、`live` | Java 分配与存活对象。Windows 支持分配，存活对象需要 AP |
| `lock`、`nativelock` | 监视器竞争与原生锁竞争，后者需要 AP。阈值与采集间隔会影响覆盖 |
| `nativemem` | AP 原生分配与释放。按地址与时间配对，未释放仅表示录制结束前未观测到释放 |
| `trace` | AP 追踪指定运行时方法签名，使用右键菜单复制到 `profiler.traceMethod`。阈值为 `intervalMs` |
| `hardware` | Linux perf 硬件计数器，按 `hardwareEvent` 和 `hardwarePeriod` 采集。只比较同一计数器的占比 |

Linux 和 macOS 使用打包的 AP，实际可用能力取决于平台和系统权限。AP 录制与基准工具独立启用的 AP 互斥。联合录制的 256 MiB 滚动上限只约束 JDK 部分，停止时追加的 AP 数据可能更大。高频档宜短录。

## 目录结构

- `crates/core`：列式索引、时间窗口统计、采样热点、调用树、帧时间与 1%/0.1% Low、等待互斥拆解、系统资源与内存明细、GC 并集与录制对比。
- `crates/jfr`：基于 `jfr 0.1.0` 的单 Chunk 流式 JFR 解码器、`.jfr.zst`/`.ssojfr` 归档解压校验与预算守卫。
- `crates/starsector`：Tiny v2 映射读取（兼容 `JvmMemberNames` 非法名别名）、三维语义归类、基于类索引的模组归属与跨帧反压因果链分析。
- `crates/cli`：`sso-profile` 原生 CLI（18 个子命令）与 MCP `2025-11-25` stdio 服务器（19 个工具）。
- `crates/wasm`：面向浏览器 Web Worker 的 `wasm-bindgen` 多录制工作区与交互式合成战斗示例。
- `web/`：Vite + React + TypeScript 静态前端（8 个分析视图、纯本地分析不上传文件、内置中英双语与离线 PWA）。
- `schemas/`：事件词典 `events-v1.json` 与查询协议 `query-v1.json`。

## 原生 CLI 与 MCP stdio

```bash
cd tools/profile
cargo build --locked --release -p sso-profile-cli

# 单文件分析子命令（共 15 个）
./target/release/sso-profile summary recording.jfr.zst
./target/release/sso-profile hotspots recording.jfr --thread-role main --metric inclusive --limit 20
./target/release/sso-profile call-tree recording.jfr --thread-role main --depth 4 --limit 20
./target/release/sso-profile callers recording.jfr --method-id m1 --depth 4
./target/release/sso-profile timeline recording.jfr --buckets 60
./target/release/sso-profile frames recording.jfr --worst 1% --require frames
./target/release/sso-profile frame recording.jfr --id 42 --context 2
./target/release/sso-profile waits recording.jfr --thread-role main
./target/release/sso-profile render-stats recording.jfr
./target/release/sso-profile worker-stats recording.jfr
./target/release/sso-profile stages recording.jfr
./target/release/sso-profile memory-stats recording.jfr
./target/release/sso-profile system-stats recording.jfr.zst --json
./target/release/sso-profile attribution recording.jfr
./target/release/sso-profile resolve-symbol recording.jfr --method-id m1

# 录制对比与统一请求文件执行
./target/release/sso-profile diff before.jfr after.jfr.zst --group-by subsystem
./target/release/sso-profile query --input run=recording.jfr --request req.json

# 启动 MCP stdio 服务（严格白名单别名，协议 2025-11-25，提供 19 个工具）
./target/release/sso-profile mcp \
  --input before=/path/to/before.jfr \
  --input after=/path/to/after.jfr \
  --mapping rc8=../../mappings/windows-rc8-subset.tiny.gz \
  --mapping rc10=../../mappings/windows-0985-rc10-subset.tiny.gz
```

MCP stdio 服务器提供以下 19 个工具：`get_context`、`open_recording`、`close_recording`、`get_summary`、`get_hotspots`、`get_call_tree`、`get_callers`、`get_timeline`、`find_slow_frames`、`inspect_frame`、`analyze_waits`、`get_render_stats`、`get_worker_stats`、`get_stages`、`get_memory_stats`、`get_system_stats`、`get_attribution`、`compare_profiles`、`resolve_symbol`。

CLI 退出码：`0` 成功、`2` 参数或请求非法、`3` 文件或解析失败、`4` `--require` 声明的必需证据缺失、`5` 超出解码资源预算。

## Web 分析工作区

[前端设计与组件规范](web/DESIGN.md) 包含界面层级、统计定义、动效、组件选型、接口约定和发布检查。

从首页点击「打开 JFR」、按 Ctrl / ⌘ + O 或直接拖入录制即可开始分析。没有录制时，点击「查看交互示例」体验合成战斗录制，导入真实 JFR 后自动释放示例。点击工作区左上角的 SSO Profiler 可返回首页，点击「继续分析」回到当前录制。可同时拖入一份 `.tiny` 或 `.tiny.gz`，也可从「符号映射」菜单选择内置的两份双 ABI 公开子集映射：`0.98a-RC8`（`windows-rc8-subset.tiny.gz`）或 `0.98.5-RC10`（`windows-0985-rc10-subset.tiny.gz`）。录制与用户映射只在当前浏览器会话中使用，刷新后清空。

- **8 个分析视图**：主导航保留「调用树」「热点方法」「帧分析」，「高级选项」提供「火焰图」「渲染与等待」「并行与加载」「开销归属」「录制对比」。
- **时间轴**：上轨默认显示逐帧耗时和滚动 FPS，下轨在同一百分比轴上比较逻辑和渲染。色带表示差距，悬停查看帧号、毫秒、FPS 和逻辑、渲染各自的时长与占比。点击单帧或拖选范围，也可以从时间分段明细精确选择。右键时间轴或点击时间范围标签清除时间限制，旁边的回退按钮可恢复上一次选择。渲染占比取自帧线程的 `RENDER` 阶段。缺少帧边界时显示执行或分配开销的时间分布。
- **环境信息与内存明细**：在有资源读数时默认显示 CPU 与内存趋势，图例分别标明选区 CPU 均值和内存峰值。拖选曲线可缩小时间范围，切到「内存明细」可查看各项末次读数、已提交容量、上限和回收后用量。进程 RSS、JVM 堆、JVM 非堆存在重叠，不能相加。非堆包括元空间、代码缓存等，直接缓冲和纹理另见「渲染与等待」。
- **设备、JVM 参数、遥测与模组**：「设备」展示系统、CPU、GPU、驱动和显示设置。「JVM 参数」展示 Java 版本、堆上限、观察到的 GC 和按启动顺序记录的 JVM 性能选项。新录制在 `sso.Environment.jvmOptions` 中只保留 JVM 开关和数值类调优选项，排除系统属性、代理和路径；旧录制缺少该字段时无法还原启动参数。「遥测」展示整份录制的事件组、阈值、开销来源和事件计数，战斗实体峰值随选区变化按 `sso.SceneStats` 各类型独立取最大值，缺测项不显示。「模组」可搜索名称、版本、ID、JAR 和包前缀，清单来自 `sso.ModCodeSource`，与调用树的精确类归属索引分开统计，仅有 `modsSummary` 时显示摘要并提示可能不完整。
- **分池内存采集与查询**：所有录制档位每秒由 JFR 周期线程写入 `sso.MemoryPool`。旧录制可从 `jdk.GCHeapSummary` 读取选区内最近一次 GC 后的整堆用量；没有分池事件时无法还原各池容量。同时支持从其他 JFR 的 `jdk.GCHeapMemoryPoolUsage` 读取堆池。CLI 使用 `sso-profile system-stats recording.jfr.zst --json`，MCP 与 WASM 使用 `get_system_stats`；返回的 `memorySnapshots` 按内存类型和池名保留窗口内最后一条记录，空名称表示整堆或非堆总量；分池的 `afterGcUsedBytes` 是读取时 JVM 报告的该池最近一次回收后用量（回收可能发生在选区之前），仅整堆的 GC 摘要包含实际时间和 GC 编号。
- **采样与等待统计**：CPU、Wall、JDK 执行分布和分配分别统计。JDK 执行分布等权合并 Java 与 Native，可能包含阻塞的系统调用。AP 保留同栈中的 Java、Native、C++、内核与 JVM 桩，实际内容取决于录制和可用符号。在「环境信息 → 遥测」核对采集引擎和周期。「渲染与等待」可选择单个线程或线程池，并分别查看 CPU 占用与 Wall 状态。`analyze_waits` 在每个线程内去重等待，再累加全部所选线程的时间，以有效观测时长之和为分母。
- **线程选择与调用树**：线程选择框支持搜索线程名、Java ID 和录制 ID，默认按 `sso.ThreadPool` 声明及可识别池名合并同一角色下的线程池。选择池可查看全部成员的开销，取消选择框或树表头的「合并线程池」可在同一范围内对比各成员。选择框显示池内总人数，调用树显示当前选区与事件下命中的人数。默认展开最重线程中的主路径，遇到分叉停下；连续单分支可合并为一行，点击可还原各层。占比默认跟随缩进显示在方法名前，可在显示设置中切到方法末尾。标签数字是累计开销占选区的比例，青色底线是该节点自身开销占节点累计开销的比例。整行控制展开，按 `/` 搜索已加载路径，右键、`Shift + F10` 或行末菜单可打开详情、深入分支或固定多个分析根。火焰图点击聚焦，按 `I` 查看详情。
- **热点、归属、帧分析与对比**：热点行可直接展开上游调用者。点击「开销归属」中的子系统或模组，可查看该组对应的调用树；聚焦、反查和分组均保留当前选区的分母。进入「帧分析」选择慢帧或相邻帧，下方直接显示本帧调用树，「等待与提交」显示工作与同步明细，只有点击「聚焦此段」才会修改全局选区。在「录制对比」中可打开另一份录制，或将当前选区与同一份完整录制比较，先检查可比性和两侧的统计条件。

### JFR 内嵌的模组归属

使用包含类索引的 SSO 启动器、宿主和游戏端重新录制，正常停止并导出 JFR。Web、CLI 和 MCP 自动读取 `sso.ModClass`。在「录制详情」查看索引规模，在调用树、热点或开销归属中搜索模组，玩家只需打开 JFR。

该索引按宿主读取的类字节来源生成，包括录制开始前读取的类。索引包含模组 ID、显示名称与运行时类名，分享录制前请注意这些信息可见。动态生成类、非受管加载器的类和同名冲突类可能无法归属，插件包名不参与匹配。

缺少 `sso.ModClass` 时，Web 显示缺测说明。已有独立类名清单的开发者仍可对这类文件使用 CLI、`query` 或 MCP 的 `--mod-index`。清单格式见 `schemas/query-v1.json` 的 `WasmModIndex`。录制内嵌索引不可覆盖。

```bash
./target/release/sso-profile attribution recording.jfr --mod-index mod-index.json
./target/release/sso-profile mcp --input run=recording.jfr --mod-index run=mod-index.json
```

## Web 前端本地构建

前置条件：Rust `wasm32-unknown-unknown` target、`wasm-bindgen-cli 0.2.100`、Node.js 与 `pnpm`。

```bash
cd tools/profile/web
pnpm install --frozen-lockfile
pnpm run build:wasm
mkdir -p public/mappings && cp ../../../mappings/*-subset.tiny.gz public/mappings/
pnpm run typecheck
pnpm run dev
```

普通静态构建用 `pnpm run build`。下面的浏览器回归使用 Pages 子路径产物，测试会自动启动 5196 端口的预览服务。首次运行先执行 `pnpm exec playwright install chromium`，已有 Chromium 可通过 `CHROMIUM_PATH` 指定可执行文件。

```bash
# 在 tools/profile/web 目录执行
VITE_BASE_PATH=/SSOptimizer/profile/ pnpm run build
pnpm run test:browser

# 可选。分别传入含帧及 Java 采样的战斗录制、无帧事件但有 Java 采样的旧录制
PROFILE_COMBAT_JFR=/path/to/combat.jfr PROFILE_LEGACY_JFR=/path/to/legacy.jfr pnpm run test:browser

# 可选。使用热点中包含 itable stub 和上游 Java 方法的 async-profiler 录制
PROFILE_ASYNC_JFR=/path/to/async-profiler.jfr pnpm run test:browser

# 可选。使用最慢帧有模组方法的 SSO 新录制，另可提供含长单分支的战斗录制
PROFILE_MOD_JFR=/path/to/indexed.jfr PROFILE_CHAIN_JFR=/path/to/combat.jfr pnpm run test:browser

# 可选。无帧的 CPU + Wall + ThreadPark 联合录制、方法追踪、仅事件帧录制、100 µs perf + 10 ms Wall
PROFILE_SYNC_JFR=/path/to/sync.jfr PROFILE_TRACE_JFR=/path/to/trace.jfr PROFILE_EVENTS_JFR=/path/to/events.jfr PROFILE_FAST_JFR=/path/to/fast.jfr pnpm run test:browser

# 手动检查同一份生产产物
pnpm run preview --base /SSOptimizer/profile/
```

Service Worker 仅在生产构建注册。在线完成首次缓存后，可断网重新打开分析工作区。发布产物只允许静态资源与两份公开子集映射（`windows-rc8-subset.tiny.gz`、`windows-0985-rc10-subset.tiny.gz`）。
