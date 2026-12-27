# sso-profile 调用规范

从仓库根执行，沿用 [分析流程](../SKILL.md) 中的 `P` 与 `JFR`。工具清单以 [MCP 实现](../../../../tools/profile/crates/cli/src/mcp.rs) 的 `tools/list` 为准，命令选项见 [CLI 实现](../../../../tools/profile/crates/cli/src/main.rs)。Web 的选区与 stdio 会话互相独立。

## 选择调用方式

三种入口都可直接传入 `.jfr.zst`、`.jfr` 和实验性 `.ssojfr`。需要用外部工具核对时，从 Web「录制详情」导出原始 JFR。只有标准 `.jfr.zst` 可用通用 `zstd -d` 直接解压。`summary.fileBytes` 表示还原后的 JFR 大小。

- CLI 直接传文件，每次重新解码，标准输出为 JSON。先检查退出码，再读结果。需要保留失败状态的 Bash 管道必须启用 `set -o pipefail`。
- `query` 读取一个包含 `tool` 和 `arguments` 的请求文件，按 `--input` 声明顺序预先打开录制。单录制查询省略 `recordingId` 时使用首份录制。首个 `--mapping` 应用于全部输入。成功时只输出工具的结构化结果。失败时按退出码检查标准输出中的错误对象或标准错误中的诊断信息。进程结束后句柄失效。不同映射、连续翻页或多录制分段对比优先用 MCP。

```bash
(
  set -eu
  request=$(mktemp)
  trap 'rm -f "$request"' EXIT
  printf '%s\n' '{"tool":"get_hotspots","arguments":{"threadRole":"main","metric":"self","limit":10}}' > "$request"
  "$P" query --input "run=$JFR" --request "$request"
)
```

- MCP 客户端以 `"$P" mcp --input "run=$JFR"` 启动子进程。按需重复 `--input`，以及 `--mapping 别名=路径`、`--mod-index 录制别名=路径`。客户端工作目录不固定时使用绝对路径。禁止在工具参数中传文件路径，否则无法按已配置别名打开录制。

## MCP stdio 会话

1. 每行一个 JSON-RPC 2.0 消息。完成 `initialize`（协议 `2025-11-25`）和 `notifications/initialized`，再请求 `tools/list`。已连接的客户端直接调用工具。
2. `get_context({})` 读取 `availableInputs`、`availableMappings` 与 `recordings`。确认别名和映射一致后可复用打开的录制。需要新会话时用 `open_recording`，只传 `alias` 和可选的 `mappingAlias`。启动时声明映射不会为 MCP 自动绑定映射。
3. 以下为 `tools/call` 的开文件示例。后续单录制查询传返回的 `recordingId` 和 `revision`，不要猜测编号。先检查顶层 `error` 和 `result.isError`，再读 `result.structuredContent`。`content` 仅为简述。

```json
{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"open_recording","arguments":{"alias":"run"}}}
```

4. 先查 `get_summary`。从 `find_slow_frames.frames[]` 取 `frameId` 给 `inspect_frame`，取 `startNs` 和 `endNs` 组成 `window` 给 `get_hotspots`。把 `rows[].methodId` 传给 `get_callers`，沿用原窗口、线程和事件。查询结束用 `close_recording` 传 `recordingId`，只关闭本次自行打开的录制。

## 命令与工具参数

表中列出各查询支持的筛选条件和专用参数。只给支持相应条件的命令传参，部分命令会忽略无关选项。

| CLI | MCP 或 query 工具 | 参数与用途 |
| --- | --- | --- |
| `summary` | `get_summary` | 窗口。核对 `capabilities` 与实际事件 |
| `timeline` | `get_timeline` | 窗口、线程、事件、`--buckets` / `buckets`。`buckets[].weight` 按响应 `unit` 解读 |
| `frames` | `find_slow_frames` | 窗口、`--worst 1%` / `worstRatio: 0.01`、`--budget-ms` / `budgetMs`、`limit`。预算仅计算超出量，列表按耗时降序，最多 200 帧 |
| `frame` | `inspect_frame` | `--id` / `frameId` 字符串、`--context` / `context`，每侧最多 20 帧 |
| `hotspots` | `get_hotspots` | 窗口、线程、事件、符号、指标、`target`、`offset`、`limit`，工具另支持 `cursor` |
| `call-tree`、`callers` | `get_call_tree`、`get_callers` | 窗口、线程、事件、符号、`--root-method` / `methodId`、`depth`、`limit` |
| `resolve-symbol` | `resolve_symbol` | 符号、`--method-id` / `methodId` |
| `attribution` | `get_attribution` | 窗口、线程、事件、符号、指标。分别读 `subsystems` 和 `mods` |
| `waits` | `analyze_waits` | 窗口、单个线程。检查 `source` 与 `byReasonNs` |
| `render-stats`、`worker-stats` | `get_render_stats`、`get_worker_stats` | 窗口。按提交统计渲染，按 `dataSource` 和 `byTag` 判断批次范围，禁止将慢批次再次加进全量汇总 |
| `stages`、`memory-stats` | `get_stages`、`get_memory_stats` | 窗口。分阶段或缩短区间读取长时间序列 |
| `diff` | `compare_profiles` | 事件、指标、`--group-by` / `groupBy` 取 `method` 或 `subsystem`、`limit`。CLI 依次传前后文件，工具另支持符号和两侧独立筛选 |

- **窗口**用录制相对纳秒，左闭右开。CLI 传 `--from-ns` 和 `--to-ns`，工具传 `"window":{"startNs":"1000000000","endNs":"2000000000"}`。必须保留整数精度，禁止加上 `originEpochNanos`，否则会查到错误区间。
- **线程**用 `--thread-role` / `threadRole`（`main`、`render`、`shared_worker`、`jvm`、`other`）或 `--thread-id t34` / `"threadIds":["t34"]`。从摘要选内部 ID，纯数字字符串按 Java 线程 ID 匹配。角色和 ID 取并集。等待查询必须指定一个已核实的线程，禁止传一组线程，否则只分析最小内部 ID，空匹配还可能选中主线程。
- **事件**用 `--event` / `eventType`。CLI、query、MCP 与 Web 默认使用 `summary.sampleSources` 首项。无开销来源时查帧、阶段、GC 等业务数据。先查 `engine` 与 `intervalNs`，各块周期不同时按块折算，无法确定周期时只给相对权重。`unit` 决定分母、热点、时间轴和树的权重单位。
- **执行与等待**分开查 `cpu`、`execution`、`profiler.WallClockSample`。`execution` 等权合并 JDK 的 `jdk.ExecutionSample` 与 `jdk.NativeMethodSample`，可单查后两者。AP 的同名执行事件按块设置归入 CPU、Wall 或硬件，不能仅从事件名推断。`waits` 合并 `jdk.ThreadPark`、`jdk.ThreadSleep`、`jdk.JavaMonitorEnter` 和 `jdk.JavaMonitorWait`，原生锁单查 `profiler.NativeLock`。这些栈按持续时间聚合，区间可能重叠。命令 `waits` / `analyze_waits` 才查询按线程拆解的等待。
- **分配**按字节查 `jdk.ObjectAllocationSample` 或 `tlab`（新 TLAB 容量与外部分配），不可相加。`profiler.LiveObject` 查末尾存活，`profiler.Malloc` 查原生分配，`profiler.Free` 查配对成功的释放。`outstanding` 统计窗口内分配且整份录制结束时仍未配对的字节，不代表泄漏。
- **专项**使用 `hardware` 时核对 `counter`，不同计数器不可比。`jdk.MethodTrace` 时长按窗口裁剪，`trace.calls`、`trace.p95Ns` 和 `trace.p99Ns` 只计完整目标事件。`traceTarget` 是可直接交给游戏设置的运行期签名。`frameType` 区分 `native`、`cpp`、`kernel`、`stub`。
- **指标**用 `--metric` / `metric`。默认 `self` 只看栈顶，`inclusive` 计入经过该方法的栈。后者可重叠，禁止相加。检查 `stacklessWeight`，`share` 乘 100 显示百分比。热点的 `target` 保留原分母。
- **符号**用 `--mode` / `symbolMode`，可选 `raw`、`named`（默认）、`both`。文件命令用 `--mapping` 指定匹配游戏构建的 Tiny v2 文件。检查 `mapped`。热点精确过滤用原始 JVM 签名，如 `--target 'java.lang.String.length()I'` 或 `"target":{"owner":"java/lang/String","name":"length","descriptor":"()I"}`。
- **归属**优先读 `sso.ModClass`，核对 `hasModIndex`、`matchedClassCount` 和方法的 `modId`。仅当录制缺少内嵌索引且已有可信清单时用 [独立类索引](../../../../tools/profile/README.md#jfr-内嵌的模组归属)。禁止按包名猜测归属，否则会误判共用命名空间的模组。
- **分页和路径**用 `--limit` / `limit`、`--offset` / `offset` 或 `--depth` / `depth`，按表选用。热点每页最多 200 行，工具将 `nextCursor` 原样传给 `cursor`。更改条件后从第一页重查。树节点 `method_id` 为数字，重新查询用带 `m` 前缀的字符串。`has_more` 为真时可增加深度或以该方法为根重查，后者会合并多条路径。
- **对比**用 `beforeRecordingId`、`afterRecordingId`，按需分别给 `beforeWindow`、`afterWindow` 以及 `beforeThreadRole`、`afterThreadRole` 或 `beforeThreadIds`、`afterThreadIds`。禁止跨录制复用线程或方法编号，否则可能指向其他对象。

## 失败处理

| 结果 | 动作 |
| --- | --- |
| CLI 退出码 2 或 `INVALID_ARGUMENT`、`INVALID_CURSOR` | 检查参数、窗口字符串和分页条件，游标失效从首行重查 |
| CLI 退出码 3 | 查标准错误和返回的错误对象，核实文件、映射、索引及解码错误。`query` 也会以此码报告部分工具错误 |
| CLI 退出码 4 | 单文件命令的 `--require` 检测到所需能力或响应不可用。仍需核对已输出的 JSON，部分覆盖也可能返回成功 |
| CLI 退出码 5 或 `RESOURCE_LIMIT` | 缩短录制再导出。查询时间窗在解码后生效，不能降低解码预算 |
| `UNKNOWN_HANDLE`、`STALE_REVISION` | 重新读取上下文并核对句柄和版本，必要时重开，重新获取 ID 和游标 |
| `PERMISSION_DENIED`、`CORRUPT_INPUT` | 核对启动时声明的普通文件、别名及格式，保留具体错误。禁止对相同输入无限重试 |

## Checklist

- [ ] 已选择 CLI、单次请求或持久会话，核对别名、映射和索引。
- [ ] 已按命令选择窗口、线程、事件和指标，保留录制内的标识与分页条件。
- [ ] 已检查退出状态或工具错误、覆盖程度和权重分母，仅关闭自行打开的会话。
