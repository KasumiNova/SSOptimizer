---
name: workflow-ssoptimizer-profiler
description: 分析 Starsector 或 SSOptimizer 的 JFR 录制、排查慢帧与战斗推进速度、调用树、渲染等待、模组开销或性能回归时加载，使用 SSO Profiler 的 sso-profile、query 与 MCP stdio 查询并核验证据。
---

# SSO Profiler 性能分析

## 选择输入和入口

1. 优先分析用户指定的录制。多份文件先核对场景、构建和对比顺序。仅需分析已有文件时，直接离线读取。禁止上传 JFR、私有映射或把它们加入 Git，录制中可能包含本机信息及模组清单。
2. 需要补录时，在 SSO 设置中选「开始录制」，复现后「停止并导出」，通过「打开目录」查看配置文件同级的 `profiles/`。启动、战役与战斗、存读档自动录制分别用 `profiler.autoStartup`（重启生效）、`profiler.autoGameplay`、`profiler.autoSaveLoad`。需要启动游戏时先读 [游戏测试规范](../spec-game-testing/SKILL.md)。
3. 普通录制默认已包含完整的帧边界、渲染回放/呈递/阻塞等待、共享上下文慢同步与调度汇总事件（不再区分 `profiler.preset`）。需要专项切换采样方式时，在高级设置调整 `profiler.event`（`events` 仅记录事件、`cpu` 标准分析、`cpu-only` 查执行栈、`wall` 细查线程时间、`cpu-clock` 在 Linux 做高频短录）。见[模式表](../../../tools/profile/README.md#默认事件与录制模式)和[采集开销](../../../tools/profile/docs/sampling-precision.md)。复测核对实际后端、区间、周期与阈值。
4. 单次查询用 CLI，结构化请求复现用 `query`，同一文件反复钻取优先用 MCP，人工查看用 [Web 工作区](../../../tools/profile/README.md#web-分析工作区)。Agent 的参数、会话及报错处理见 [调用规范](reference/invocation.md)。

## 先确认能回答什么

从仓库根执行。以下 Bash 示例使用 `jq`，`JFR` 指向已完成导出的 `.jfr.zst`（默认）、`.jfr` 或实验性 `.ssojfr`。游戏仍在后台压缩时先等校验完成，避免读取即将移除的中间文件。Windows 原生程序名为 `sso-profile.exe`。

```bash
cargo build --locked --release --manifest-path tools/profile/Cargo.toml -p sso-profile-cli
P=tools/profile/target/release/sso-profile
"$P" summary "${JFR:?请设置录制文件路径}" |
  jq '{session,environment,window,capabilities,sampleSources,eventTypeCounts,limitations,frameMetrics,gcPauseUnionNs,threads}'
```

- 必须先查 `session`、`environment`、`eventTypeCounts` 和 `threads[].roleBasis`。摘要中的事件计数与能力描述整份录制，窗口内是否有证据还要查对应响应的 `coverage`、分母和 `limitations`。
- `partial` 写明缺失部分，`unavailable` 或空分母标为缺测。禁止把缺测写成零开销，否则会误判瓶颈。普通 JFR 或 async-profiler 文件缺少帧边界时，改查时间分布和有栈事件，禁止推算逐帧 FPS。
- 必须区分 `evidenceKind`、具体数据来源和推断。先看 `sampleSources` 的 `unit`、`engine`、`intervalNs`。`cpu` 反映处理器开销，`execution` 含可能阻塞的 Native，`profiler.WallClockSample` 包含挂起时间。不要删除空闲线程或将 Wall 减 CPU 当作实测等待。`ns` 可以显示毫秒，但采集估计值始终标注为估算。`bytes` 用字节，`samples` 和 `events` 用占比。禁止把栈权重解释为调用次数。
- 仅事件录制的 `sampleSources` 为空，直接查帧、等待与调度。追踪只统计完整落入窗口的目标调用，`trace.calls`、P95 和 P99 会受阈值影响。需要复录时用 `traceTarget` 原始签名，避免复制映射后的名称。

## 按问题查询

| 问题 | 查询顺序与核验 |
| --- | --- |
| 持续低帧、战斗推进慢 | `stages` 核对阶段，`timeline` 定位异常区间，`frames` 查完整帧的平均 FPS、P95/P99 帧耗时、1% Low 与战斗推进速度。对照相同阶段的正常区间。 |
| 偶发卡顿 | `frames` 选多个慢帧，`frame` 查相邻帧、工作区间、提交和等待。用目标帧的起止时间查 `summary` 的 GC 暂停并集及分线程调用树。单帧栈稀疏时扩大窗口并注明范围。 |
| 热点与模组 | 先按线程查 `hotspots` 自身开销，再用 `callers` 找上游、`call-tree` 查下游、`attribution` 查归属。用 `resolve-symbol` 核对原始签名和映射后名称，区分直接执行者与调用者。 |
| 主线程与渲染同步 | 对每个目标线程单独查 `waits`，结合 `frame` 的 `waits[].targetSourceFrameId`、`referencedSubmissions` 和 `render-stats` 核对跨帧等待、回放、交换及同步读回。 |
| 并行工作、内存或加载 | `worker-stats` 查批次与切片，`memory-stats` 查直接内存、环形缓冲和纹理，分配热点按来源查 `jdk.ObjectAllocationSample` 或 `tlab`。启动、加载与存档按 `stages` 返回的区间查热点。 |
| 优化前后对比 | 两侧各查摘要和帧指标。整份录制用 `diff`，分段或分线程用 `compare_profiles`。核对场景负载、分辨率、帧率限制、模组、事件和映射。 |

### 从慢帧到调用者

确认存在完整帧和主线程 CPU 或执行栈后执行。预算按目标 FPS 计算，示例取 60 FPS。保留同一时间窗口及线程条件。

```bash
(
  set -eo pipefail
  frames=$("$P" frames "$JFR" --worst 1% --budget-ms 16.67 --limit 10 --require frames)
  jq '{metrics,frames}' <<<"$frames"
  frame=$(jq -ce '.frames[0]' <<<"$frames")
  "$P" frame "$JFR" --id "$(jq -r .frameId <<<"$frame")" --context 2
  scope=(--from-ns "$(jq -r .startNs <<<"$frame")" --to-ns "$(jq -r .endNs <<<"$frame")")
  "$P" summary "$JFR" "${scope[@]}" | jq '{window,gcPauseUnionNs,limitations}'
  source=$("$P" summary "$JFR" | jq -er '[.sampleSources[].eventType | select(. == "cpu" or . == "execution")][0]')
  scope+=(--thread-role main --event "$source")
  hot=$("$P" hotspots "$JFR" "${scope[@]}" --metric self --limit 10)
  jq '{coverage,limitations,unit,denominator,rows}' <<<"$hot"
  method=$(jq -er '.rows[0].methodId' <<<"$hot")
  "$P" callers "$JFR" "${scope[@]}" --root-method "$method" --depth 4 --limit 5
)
```

## 判读与交付

- `frameMetrics` 排除暂停和不完整帧。1% Low 为 1000 除以最慢 1% 帧的平均毫秒数，同时报告 `low_1pct_tail_frames`。战斗推进速度 `combat_sim_speed_pct` 取未暂停且推进量为正的完整帧，按累计推进量除以累计实际时长再乘 100。核对 `timeScale`，空值不参与比较。
- 等待比例用同线程的 `totalWaitNs / denominatorNs`，`jdk_threshold_lower_bound` 只给下界。`unclassifiedNs` 不能直接算作工作时间。禁止累加重叠等待与回放，否则会重复计算。仅凭主机端 `Present`、栅栏或驱动栈不能判定 GPU 耗时。
- 对比先读 `comparability` 和 `environment_differences`。`conditional` 列明限制，`incomparable` 分开报告。`delta_pct_points` 是后者减前者的占比百分点差。必须用帧耗时、推进速度或相关实测区间验证收益，禁止把占比下降直接写成加速倍数。
- 先给结论及影响，再列文件别名、场景、区间或帧号、线程、事件和可复现命令。用数字区分观测与推断，指出最值得验证的调用路径、缺失证据与复测条件。

## Checklist

- [ ] 已核对输入、采集设置、能力、窗口和线程，保留可复现的调用。
- [ ] 已区分执行占比、分配字节与实测时间，标明截断、缺测和等待下界。
- [ ] 已核对相关调用路径或提交关系，对比时说明可比性及实际体验指标。
- [ ] 已列出结论依据、限制和复测条件，原始录制与私有映射保留在本地。
