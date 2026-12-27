# SSOptimizer JFR Profiler (`tools/profile`)

面向 Starsector 与 SSOptimizer 的专用离线 JFR 性能分析器，与主 Gradle 构建完全解耦，由同一份 Rust 核心驱动原生 CLI、MCP stdio 与浏览器 Web/WASM 前端。

## 从录制开始

在 SSO 设置中选择帧分析档位，点击「开始录制」，复现问题后「停止并导出」。点击「打开目录」找到 JFR，拖入 [SSO Profiler](https://kasuminova.github.io/SSOptimizer/profile/)。需要分析具体的等待区间与并行切片时，使用详细诊断档位录制较短的片段。

Agent 从 [Profiler 使用技能](../../.agent/skills/workflow-ssoptimizer-profiler/SKILL.md) 开始，按 [CLI、query 与 MCP 调用规范](../../.agent/skills/workflow-ssoptimizer-profiler/reference/invocation.md) 查询。Web 默认合并 Java 和 Native 执行事件，CLI 与 MCP 默认查询 `jdk.ExecutionSample`。复核同一热点时注意事件、线程和时间范围。

## 目录结构

- `crates/core`：列式索引、时间窗口统计、采样热点、调用树、帧时间与 1%/0.1% Low、等待互斥拆解、GC 并集与录制对比。
- `crates/jfr`：基于 `jfr 0.1.0` 的单 Chunk 流式 JFR 解码器与预算守卫。
- `crates/starsector`：Tiny v2 映射读取（兼容 `JvmMemberNames` 非法名别名）、三维语义归类、基于类索引的模组归属与跨帧反压因果链分析。
- `crates/cli`：`sso-profile` 原生 CLI 与 MCP `2025-11-25` stdio 服务器。
- `crates/wasm`：面向浏览器 Web Worker 的 `wasm-bindgen` 多录制工作区。
- `web/`：Vite + React + TypeScript 静态前端（纯本地分析、不上传文件、内置中英双语与离线 PWA）。

## 原生 CLI 与 MCP stdio

```bash
cd tools/profile
cargo build --locked --release -p sso-profile-cli

# 常用 CLI 子命令
./target/release/sso-profile summary recording.jfr
./target/release/sso-profile hotspots recording.jfr --thread-role main --metric inclusive --limit 20
./target/release/sso-profile frames recording.jfr --worst 1% --require frames
./target/release/sso-profile frame recording.jfr --id 42 --context 2
./target/release/sso-profile waits recording.jfr --thread-role main
./target/release/sso-profile render-stats recording.jfr
./target/release/sso-profile worker-stats recording.jfr
./target/release/sso-profile stages recording.jfr
./target/release/sso-profile attribution recording.jfr
./target/release/sso-profile diff before.jfr after.jfr --group-by subsystem

# 启动 MCP stdio 服务（严格白名单别名）
./target/release/sso-profile mcp \
  --input before=/path/to/before.jfr \
  --input after=/path/to/after.jfr \
  --mapping rc8=../../mappings/windows-rc8-subset.tiny.gz
```

## Web 分析工作区

[前端设计与组件规范](web/DESIGN.md) 包含界面层级、指标口径、动效、组件选型、开发契约和发布检查。

从首页点击「打开 JFR」、按 Ctrl / ⌘ + O 或直接拖入录制即可开始分析。没有录制时，点击「查看交互示例」体验合成战斗录制。导入真实 JFR 后自动释放示例。点击工作区左上角的 SSO Profiler 可返回首页，点击「继续分析」回到当前录制。可同时拖入一份 `.tiny` 或 `.tiny.gz`，也可从「符号映射」选择对应版本的公开子集。录制与用户映射只在当前浏览器会话中使用，刷新后清空。

- 时间轴上轨默认显示逐帧耗时和滚动 FPS，下轨在同一百分比轴上比较逻辑和渲染。色带表示差距，悬停查看帧号、毫秒、FPS 和逻辑、渲染各自的时长与占比。点击单帧或拖选范围，也可以从时间分段明细精确选择。渲染占比取自帧线程的 RENDER 阶段。缺少帧边界时显示执行或分配开销的时间分布。
- 默认合并 Java 与 Native 执行事件，保留 async-profiler 的原生栈和 JVM 桩。占比按所选线程和时间区间内的执行事件等权估算，记录频率差异会影响估计。对象分配独立以字节和分配占比表示。
- 选择多个线程时，调用树按线程分支。默认合并名称可识别的同一线程池，取消表头的「合并线程池」可逐个检查。悬浮线程池查看成员，也可按成员名或 ID 搜索。单选线程直接展示方法。分支内深入、固定和反查保留对应线程，百分比仍以完整选区内所选线程的总开销计算。
- 默认展开最重线程中的主路径，遇到分叉停下。连续单分支可以合并为一行，点击可还原各层。占比默认跟随缩进显示在方法名前，在显示设置中可以切换到方法末尾。整行控制展开，按 / 搜索已加载的路径。右键、Shift + F10 或行末菜单可打开详情、深入当前分支或固定多个分析根。点击路径栏的任意祖先可返回该级。查子树、查调用者会重新聚合经过该方法的路径。火焰图点击聚焦，按 I 查看详情。
- 悬浮方法会高亮整段已展开子树。滚动时概览随页面移出，表头下可保留线程根和最近两级方法祖先。点击置顶行回到原节点，继续上滚恢复概览。同级开销前三项和并列项中，低于 1% 的非零占比以蓝色标出，数值仍按完整选区计算。
- 热点行直接展开上游调用者。点击「开销归属」中的子系统或模组，查看该组对应的调用树。聚焦、反查和分组均保留当前选区的分母。
- 进入「帧分析」选择慢帧或相邻帧，下方直接显示本帧调用树。「等待与提交」显示工作与同步明细。只有点击「聚焦此段」才会修改全局选区。在「录制对比」中打开另一份录制，或将当前选区与同一份完整录制比较。先检查可比性和两侧的统计条件。

### JFR 内嵌的模组归属

使用包含类索引的 SSO 启动器、宿主和游戏端重新录制，正常停止并导出 JFR。Web、CLI 和 MCP 自动读取 `sso.ModClass`。在「录制详情」查看索引规模，在调用树、热点或开销归属中搜索模组。玩家只需打开 JFR。

该索引按宿主读取的类字节来源生成，包括录制开始前读取的类。索引包含模组 ID、显示名称与运行时类名，分享录制前请注意这些信息可见。动态生成类、非受管加载器的类和同名冲突类可能无法归属。插件包名不参与匹配。

缺少 `sso.ModClass` 时，Web 显示缺测说明。已有独立类名清单的开发者仍可对这类文件使用 CLI、query 或 MCP 的 `--mod-index`。清单格式见 `schemas/query-v1.json` 的 `WasmModIndex`。录制内嵌索引不可覆盖。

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

# 手动检查同一份生产产物
pnpm run preview --base /SSOptimizer/profile/
```

Service Worker 仅在生产构建注册。在线完成首次缓存后，可断网重新打开分析工作区。发布产物只允许静态资源与两份公开子集映射。
