# P0 游戏主循环与推进量切入点核查记录

本记录基于本地 `build/game-workspace/windows-rc8/named/starfarer_obf.jar`（0.98a-RC8）与 `build/game-workspace/windows-0985-rc10/named/starfarer_obf.jar`（0.985-RC10）的 `javap -c -p` 实测结果，两个版本在以下锚点上结构完全一致。

## 1. 逻辑帧边界

### 战斗场景：`com.fs.starfarer.combat.CombatState.traverse()`
- 初始化阶段（循环外）：调用 `CombatEngine.init()`、一次性 `Display.update()`（字节码 `54`）与初始 `CombatEngine.advance(...)`（字节码 `1434`）。
- 非活跃窗口休眠（循环内、帧前）：`if (!Display.isActive()) { Thread.sleep(50L); continue; }`（字节码 `1580–1589`），不会进入正常帧体。
- 单帧主体：
  1. 帧起始：`GLListManager.nextFrame()`（字节码 `1715`）紧接 `RenderStateUtils.beginFrame()`（字节码 `3058`）。
  2. 渲染录制：`CombatEngine.renderBG` / `CombatEngine.render` / `renderAboveWidgets*`。
  3. 逻辑推进：`CombatEngine.advance(float, InputEventList)`（字节码 `5710`）。
  4. 帧尾提交与呈递：`Display.update(boolean)`（字节码 `8113`，已被 `RenderThreadRedirectTransformer` 改写为 `flare2d.bridge.opengl.mirror.Display.update(Z)V`）。
  5. 主动限帧休眠：`Thread.sleep(long)`（RC8 字节码 `8295`，RC10 字节码 `8313`）。
  6. 帧收尾：`FPSDisplay.update(float)`（RC8 字节码 `8330`，RC10 字节码 `8348`）。

### 战役与主菜单场景：`com.fs.starfarer.BaseGameState.traverse()`
`CampaignState` 与 `TitleScreenState` 均继承自 `BaseGameState` 并复用其主循环：
- 非活跃窗口休眠（循环内、帧前）：`if (!Display.isActive()) { Thread.sleep(50L); ... continue; }`（字节码 `219–251`）。
- 单帧主体：
  1. 帧起始：`GLListManager.nextFrame()`（字节码 `285`）紧接 `RenderStateUtils.beginFrame()`（字节码 `291`）。
  2. 渲染录制：`this.render(fader.getBrightness())`（字节码 `302`）。
  3. 逻辑推进：`this.advance(float, InputEventList)`（字节码 `458`）与 `Fader.advance`（字节码 `466`）。
  4. 帧尾提交与呈递：`Display.update(boolean)`（字节码 `496`）。
  5. 帧统计与主动限帧休眠：`FPSDisplay.update(float)`（RC8 `625`，RC10 `643`）与 `Thread.sleep(long)`（RC8 `640`，RC10 `658`）。

### 帧闭合与异常安全规则
- 在 `GLListManager.nextFrame()` 处开启新逻辑帧（若上一帧因分支跳过未闭合，则先以 `INTERRUPTED` 闭合），在 `traverse()` 返回（`RETURN`）或异常退出时闭合活动帧。
- 位于 `Display.update(boolean)` 之后的主动限帧 `Thread.sleep(long)` 单独记录为 `sso.Work(kind="FRAME_LIMIT_SLEEP")`，使分析器能将主动限帧与卡顿工作明确区分。
- 任何在活动逻辑帧之外发生的 `Display.update`（如加载页或初始化阶段）仅生成 `flare2d.Submission` 与 `flare2d.Present`（`frameId = -1`），不会伪造逻辑帧。

## 2. 权威战斗推进量

核对 `com.fs.starfarer.combat.CombatEngine`：
- `advance(float amount, InputEventList events)` 先计算倍率 `timeMult` 并将 `amount * timeMult` 传入 `advanceInner(float, InputEventList)`。
- `advanceInner(float effectiveAmount, InputEventList events)`：
  - 字节码 `0–7`：`totalElapsedTimeIncludingPause += effectiveAmount`
  - 字节码 `10–99`：若 `isPaused()` 为真，仅更新 UI/地图/移除队列后直接 `return`，**不累加** `totalElapsedTime`
  - 字节码 `100–112`：未暂停时执行 `elapsedInLastFrame = effectiveAmount; totalElapsedTime += effectiveAmount;`
- 结论：在 `CombatEngine.advanceInner` 入口判断 `!isPaused()`，将 `effectiveAmount`（秒换算为纳秒 `Math.round(effectiveAmount * 1_000_000_000.0)`）累加到当前帧的 `simDeltaNs`，同时记录 `paused` 与 `getTimeMult().getModifiedValue()`。

## 3. 跨模块零耦合关联方案

遵循仓库单向分层依赖规则（`sso-util` / `stride` / `flare2d` / `flare2d-glbridge` 不反向依赖 `sso-core` 或游戏类）：
- `flare2d-glbridge` 提供轻量的无业务依赖线程本地/静态帧关联上下文（仅持有 `long currentFrameId` 与开关查询），由 `sso-core` 的主循环帧切入点设置和清理。
- `RenderQueueImpl` 在 `synchronized (frameLock)` 内为每个帧段提交和帧尾提交单调分配 `submissionId`，将 `submissionId` 与 `CompletableFuture<Void>` 一并封装在提交票据中，使 `swapFramesAndSync()` 中的 `flare2d.Wait` 与 `sso.WaitTotal` 严格绑定实际等待的 `previousCompletion` 对应的 `submissionId`，彻底避免用 `frameId - 1` 猜测。
- `stride` 独立提交 `stride.Batch`、`stride.Slice`、`stride.Wait`，批次 ID 在分发时返回给调用侧，由调用侧在 `sso.Work` 或 `sso.Link` 中关联到当前 `frameId`。
- `sso.Session`、`sso.Environment`、`sso.ModCodeSource` 注册为 JFR `beginChunk` 周期事件，确保 256 MiB 滚动淘汰头部后每个保留 Chunk 仍包含完整的会话与环境元数据。
