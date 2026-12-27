# 战斗实体现代化并行渲染设计

## 1. 背景与设计目标

此前基于拦截活对象 `render()` 配合 `SecondarySliceRecorder` 的并行方案已下线，根本原因有两点：一是原版 `render()` 在录制期修改了大量对象字段与共享状态，无法满足只读并行安全约束；二是即使并行录制成功，产出仍为兼容域 `GL11` 镜像指令流，渲染线程仍需承受 `VertexStream.replayBody` 与主线程 `flushVertexStream` / `SimulatedGlState` 的额外开销。

本方案采用全新的设计路线：

1. **保留原版 `render()` 不变，新增现代并行渲染接口**：目标实体通过 Mixin 实现独立的现代渲染接口，直接向 Flare2D `CommandEncoder` 写入世界空间顶点与声明式管线命令，完全绕开 `GL11` 镜像与 `VertexStream`。外部模组或 FBO 捕获路径直接调用 `entity.render(...)` 时，行为与原版完全一致。
2. **彻底消除渲染期副作用**：把原版 `render()` 中为复用旧精灵而产生的原地写操作全部改为局部变量计算；将极少数有逻辑意义的状态更新前移到 `advance()` 或主线程视锥裁剪阶段；纹理查询走纯只读快路径，冷纹理首帧退回原版完成上传。
3. **跨层并行调度与主线程串行重叠执行**：在 `LayeredRenderer` 入口对连续无强屏障图层做统一分流与 LPT 派发；利用 Stride 新增的 `executeWithCallerWork` 让工作线程并行编码现代实体，同时让主线程把已知无跨实体副作用的串行实体录进独立的复合 `CommandSegment` 槽位，屏障结束后严格按原始 `(layerOrdinal, originalIndex)` 顺序提交到 `RenderFrame`。
4. **范围与渐进接管**：初版面向原版 `BaseEntity` 全量 15 个具体子类分级处理，先建立完整基座并切换全部轻量实体，再将 `Ship` 各子部件逐一接入现代并行编码，任何未覆盖或存在外部挂钩的边界都保持自动走串行原版。

---

## 2. `BaseEntity` 全量子类分级与处理策略

经扫描 0.98a-RC8 与 0.985-RC10 重映射后的 `starfarer_obf.jar`，`com.fs.starfarer.combat.entities.BaseEntity` 下共有 15 个具体子类，按渲染开销与特征分为四类：

| 分级 | 子类 | 活跃图层 | 处理策略 |
| --- | --- | --- | --- |
| **核心现代并行目标（轻实体，连续微块）** | `BallisticProjectile`、`PlasmaShot`、`Missile`、`Asteroid` | `ASTEROIDS_LAYER`、`ABOVE_SHIPS_LAYER`、`ABOVE_SHIPS_AND_MISSILES_LAYER`、`FF_INDICATORS_LAYER` | 全面实现现代并行编码；相邻同类或同层轻实体按连续微块共享一个 `CommandEncoder`，减少段切换与池竞争。 |
| **核心现代并行目标（重实体，单船任务）** | `Ship` | `BELOW_SHIPS_LAYER` ~ `ABOVE_SHIPS_LAYER`、`FF_INDICATORS_LAYER` | 按子部件完整重写为 Flare2D 世界空间编码（船体、D-Hull、ExtraOverlay、五类武器与机库/炮管/动画/辉光、引擎、贴花与槽盖模板、护盾、残影、Jitter、EMP、友军指示器）；起飞裁剪期、相位分身、通风与武器受损等极少数状态自动走原版。 |
| **空实现（零开销跳过）** | `DamagingExplosion`、`BattlefieldWaypoint`、`Flare`、`AttackRunManeuver$AttackRunLineEntity` | 无绘制 | 原版 `render()` 为空方法，调度器识别后直接跳过，不占槽位也不派发任务。 |
| **固定主线程串行** | `CustomCombatEntity`（强屏障）；`Planet`、`Billboard`、`BattleObjective`、`EmpArcEntity`、`EmpArcVisual`（安全串行） | 任意层 / `PLANET_LAYER` / UI 文字层 / `ABOVE_SHIPS_LAYER` | `CustomCombatEntity` 委托任意第三方 `CombatLayeredRenderingPlugin`，作为强屏障单独在主线程执行；`Planet`、`Billboard`、`BattleObjective` 数量极少且成本低，`EmpArcEntity` 与 `EmpArcVisual` 内部依赖未映射混淆字段的 `EmpArcGraphic`，统一留在主线程安全串行槽位执行，与同段并行任务重叠。 |

接口不绑定 `BaseEntity` 继承树，而是独立定义 `ModernParallelEntity`，调度器面向 `LayeredRenderable` 工作，便于未来平滑扩展至 `BeamWeaponRay`、`MovingRay` 或其他图层渲染器。

---

## 3. 无副作用化改造方案

### 3.1 重写后直接消除的伪副作用

原版 `render()` 中的绝大多数写入只是为了配合旧绘制方法复用可变对象，改用现代编码器后全部用局部变量计算，不再写回原对象：

- `Ship` 在 `copyLocation != null` 时原地修改再还原 `facing`、`location`、`extraAlphaMult`：改为把 `(x, y, facing, alpha)` 当局部变量传入编码函数。
- `Ship`、`Missile`、`PlasmaShot`、`Asteroid`、`BeamWeapon`、`MissileWeapon`、`PlasmaWeapon`、`EmpArcRenderer` 中的全部 `Sprite.set*`、`PlasmaShot.updateSpriteSize`、`Shield.set*`、`ShipSlotEntity.set*`、`FfIndicator.setX`：直接读取字段和图集 UV，用局部 `float` 和 `Standard2DPipelines.packAbgr` 展开顶点。
- `EmpArcRenderer.advance(float)`：该方法不推进计时器，仅做矩阵变换与精灵绘制，现代版直接改为纯只读绘制。
- `EmpArcEntity.offset` 与 `EmpArcVisual.fromOffset` / `fromSlot.getNode().setLocation(...)`：这些槽位是电弧实例私有的辅助对象，现代版直接在局部变量计算起点与终点世界坐标，消除写回与临时 `Vector2f` 分配。
- `Ship.render` 中的 `Bounds.rotateAndTranslate`：仅在 `renderBounds` 调试线框分支触发，DevMode 或调试线框开启时直接走串行原版。

### 3.2 必须保留的 3 个状态更新

1. **`Ship.visible`**：原版在 `Ship.render` 开头置 `false`，通过视口检测后置 `true`。改为在主线程扫描 `LayeredRenderer` 进行分流与视锥裁剪时，顺手更新 `ship.visible`（仅一次 `boolean` 赋值），工作线程只读。
2. **`JitterRenderer.seed` 与共享 `Random`**：将 `JitterRenderer.updateSeed()`（非暂停时每帧更新）前移至 `Ship.advance(dt)` 与 `Missile.advance(dt)`；工作线程只读取 `long seed`，使用与 `java.util.Random` 相同乘加常数的栈上本地 48 位线性同余器计算偏移，不碰共享 `Random` 实例，无堆分配且结果一致。
3. **`DecalRendererCommonMixin.ssoptimizer$prepareForRender()`**：将纹理引用初始化和离屏动画追赶（`ssoptimizer$pendingOffscreenDt`）提前到 `advance(dt)` 与主线程初始化阶段；现代并行编码期只读 `ssoptimizer$decalList`；若检测到存在未追平的 `pendingOffscreenDt`，主线程在规划阶段就地完成追赶。

### 3.3 纯只读显存纹理查询与冷纹理首帧预热

为遵守单向依赖规则（`sso-core -> sso-combat -> sso-campaign -> sso-render -> sso-loading -> sso-app`），在 `sso-core` 定义最小接口：

```java
public interface ResidentTextureState {
    int ssoptimizer$peekResidentTextureId(long expectedContextGen);
}
```

在 `sso-core` 增加 `ResidentTextureLookup` 服务接口（或由 `sso-loading` 在启动期注册进 `ServiceRegistry`），供主线程在每帧并行窗口开启前调用一次 `captureParallelReadyGeneration()`：

- 当主线程确认当前未处于上下文重载、非严格追踪模式、无待升级压缩纹理且当前 GL 上下文 token 匹配时，返回当前 `fastReadyContextGen`（正整数）；否则返回 `0L`。
- `TextureObjectMixin`（位于 `sso-loading`）实现 `ResidentTextureState`，工作线程仅执行一次 `volatile long` 比较和 `int textureId` 读取，不调用 `GLContext`、`TextureResidency.ensureTextureReady` 或 `GL11`。
- `SpriteAtlasMixin`（位于 `sso-render`）补充纯只读方法 `ssoptimizer$peekAtlasOrResidentTextureId(long expectedContextGen)`：
  - 若 `texture` 已校验且命中图集，直接返回 `atlasTextureId`；
  - 若尚未校验但 `ShipWeaponAtlas.lookup(path)` 命中且 UV 与原始值一致，按只读方式推算图集 UV 或返回未就绪哨兵（`-1`）；
  - 若未命中图集，则对 `TextureObject` 走 `ResidentTextureState.ssoptimizer$peekResidentTextureId(expectedContextGen)`；
  - 凡返回 `<= 0`（首次出现的冷纹理、自定义 `TextureObject` 子类或图集尚未重映射的精灵），编码器立即中止当前实体编码、回滚编码器写游标并返回 `NEEDS_MAIN_FALLBACK`，由主线程回退跑一次原版 `render()` 完成预热，下一帧起自动进入纯只读并行路径。

---

## 4. 跨模块架构与核心原语

### 4.1 `stride`：主线程重叠执行与同线程重入保护

在 [JobScheduler.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/common/stride/src/main/java/github/kasuminova/stride/JobScheduler.java) 新增显式方法：

```java
void executeWithCallerWork(int count, IntConsumer parallelTask, Runnable callerWork);
```

行为规范：
1. 若 `count <= 0`，直接执行 `callerWork`（若非空）后返回。
2. 若当前线程是工作线程，或当前线程正是已占用当前 `JobScheduler` 外部批次的**同一主线程**（同线程嵌套重入，例如串行实体内部调用了 `ContrailLayerRenderer` 或 `ParticleParallelCoordinator`），直接原地顺序执行 `parallelTask` 与 `callerWork`，不再抛 `IllegalStateException`；若为其他外部线程并发抢占，仍抛 `IllegalStateException` 维持单外部发布者不变量。
3. 正常主线程派发时：
   - 唤醒 `Math.min(workerCount, count)` 个工作线程（不再因为主线程立即偷任务而少唤醒 1 个）；
   - 主线程在 `try` 块内执行 `callerWork.run()`；
   - 无论 `callerWork` 正常结束还是抛出异常，`finally` 中都要先确保主线程协助排空或等待工作线程完成全部批次任务并释放 `PUBLISHED_EPOCH` 与槽位，绝不遗留运行中的工作线程或泄漏 `callerBusy`；若 `callerWork` 与工作线程均抛异常，保留主异常并将次异常记为 `suppressed`。
   - `callerWork` 正常完成后，若工作线程尚未领完并行任务，主线程立刻进入 `drainSlot` 协助完成尾任务，消除尾延迟。

### 4.2 `flare2d-glbridge`：主线程串行实体保序录制

在 `RecordingContext` 增加受控字段 `CommandEncoder serialCaptureEncoder`（仅限主录制线程使用），在 `BridgeSupport` 新增作用域 API：

```java
public static CommandSegment captureSerialSegment(Runnable action);
```

行为规范：
1. 进入前检查：仅限主录制线程、非 `auxNative`、非显示列表编译态、无嵌套 `serialCaptureEncoder` 且无开放的 `glBegin/glEnd` 顶点流。先 `flushVertexStream(ctx)` 使前序顶点进入原目标，再使 `ctx.stateDedup.invalidate()`。
2. 捕获期间：
   - `enqueue`、`submitWithStateImpact`、`flushVertexStream` 产生的 `GlCommand` 写入 `serialCaptureEncoder.recordExternal(cmd, RenderQueueImpl::discardExternalCommand)`；
   - `submitCommandSegment(seg)` 产生的 Flare2D `CommandSegment` 写入 `serialCaptureEncoder.appendSegment(seg)`（若传入的 `seg` 本身含 external 条目，先展开其子项保持单层复合结构，与 `RenderQueueImpl.runOrRequeue` 的单层扫描模型完全匹配）；
   - `enqueueState` 跳过状态去重直接录制，避免与尚未提交的并行段产生错误去重假设。
3. 退出时（`finally`）：
   - 先 `flushVertexStream(ctx)` 把尾随即时顶点刷进捕获段，再清空 `ctx.serialCaptureEncoder = null` 并使 `ctx.stateDedup.invalidate()`；
   - 若 `action` 正常返回且捕获段非空，封口并返回只读复合 `CommandSegment`（若为空则直接释放返回 `null`）；
   - 若 `action` 抛出异常，立即封口并调用 `segment.release()` 释放全部已录制的一次性 `DiscardableGlCommand` 与子 `CommandSegment`，确保零泄漏。
4. 顺序与状态一致性证明：
   - 同一无强屏障区间内，设原始顺序为 `[并行 A, 串行 B, 并行 C, 串行 D]`。
   - 并行段 `A` 与 `C` 是纯 Flare2D 声明式命令段（不含 `recordLegacy`），GPU 回放 `ReplaySession` 在切换到任何传统命令前都会调用 `ensureLegacy()` 完整还原兼容域 GL 状态。
   - 因此 `B` 看到的兼容域 GL 状态与 `A` 之前完全一致，`D` 看到的兼容域 GL 状态与 `B` 之后完全一致；主线程顺序执行 `B -> D` 维护的 `SimulatedGlState` 与串行顺序执行 `A -> B -> C -> D` 完全等价。
   - 唯一例外是可能触发阻塞读像素或跨实体副作用的第三方插件（`CustomCombatEntity`），它们始终作为强屏障放在区间外部，绝不参与重叠。

### 4.3 `sso-render`：跨层强屏障调度器与分流规则

在 `sso-render` 新增 `LayeredRendererModernMixin`（拦截 `LayeredRenderer.renderExcluding`、`renderOnly`，以及 0.985 的 `renderRange`），并把全部编排逻辑放在纯 Java 协调器 `ModernEntityRenderDispatcher` 中：

1. **兼容 0.98 与 0.985 的图层读取**：
   - 通过 [LayeredRendererFastMixin.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-combat/src/main/java/github/kasuminova/ssoptimizer/mixin/combat/LayeredRendererFastMixin.java) 在 `sso-core` 侧暴露轻量接口（或直接通过 `LayeredRenderer.getList(layer)` 的 Shadow/Invoker 访问），确保在 0.98 下读取每层前自动刷新 `LayeredRendererIndex` 的脏层，在 0.985 下直接遍历 `LinkedHashSet` 而无类型假设。
2. **帧级准入检查（主线程 O(1)）**：
   - 功能开关启用（`SsoConfigSchema.RENDER_MODERN_ENTITY_PARALLEL`，默认开启）；
   - 位于主录制线程，非 `auxNative`、非显示列表编译态、非 `RetainedListManager` 捕获态、非 `WarroomTaskLineBatch` 收集态、非 `FrameBufferObject.renderingToFbo`、非 `StarfarerSettings.isDevMode()`、非 `ProfilerStateTracker.isProfilerEnabled()`；
   - `CombatEngine.getInstance() != null` 且当前 `LayeredRenderer` 确为战斗引擎实例（`layerEnumClass == CombatEngineLayers.class`）；
   - 一次性查询本帧 `long readyTexGen = ResidentTextureLookup.captureParallelReadyGeneration()` 与 `boolean hasGlobalShipRenderListener = ShipRenderListenerDetector.hasActiveGlobalListener(engine)`（0.98 下常量 `false`，0.985 下单次 `hasListenerOfClass` 查询）。
3. **跨层区间切分（强屏障分段）**：
   - 按目标图层顺序遍历，把连续图层内的全部条目分类为四种：
     - `SKIP`：空实现实体（`DamagingExplosion`、`BattlefieldWaypoint`、`Flare`、`AttackRunLineEntity`），或已在主线程视锥裁剪阶段确认不可见的现代实体（同时更新 `Ship.visible = false`）；
     - `PARALLEL_HEAVY`：可现代并行的 `Ship`（且 `!hasGlobalShipRenderListener`）；
     - `PARALLEL_LIGHT`：可现代并行的轻量实体（`BallisticProjectile`、`PlasmaShot`、`Missile`、`Asteroid`），相邻连续的轻实体合并为微块（默认每块最多 32 个实体共享 1 个逻辑槽位与 1 个 `CommandEncoder`）；
     - `SAFE_SERIAL`：已知无跨实体副作用的串行实体（`Planet`、`Billboard`、`BattleObjective`、`EmpArcEntity`、`EmpArcVisual`，以及单船自身原因回退的 `Ship` 如起降动画期、通风动画期、相位分身、激活系统层、武器受损阶段或自定义槽位，且不涉及全局强屏障）；
     - `STRONG_BARRIER`：`CustomCombatEntity`、未知 `LayeredRenderable`、`CombatEngine$ContrailLayerRenderer`、`CloudLayerRenderer`、`AboveShipsLayerRenderer` 等。
   - 每当遇到 `STRONG_BARRIER` 或扫描到最后一层：
     1. 先执行并提交当前累积区间的并行 + 安全串行计划；
     2. 再在主线程原位直接调用强屏障条目的 `render(layer, viewport)`；
     3. 清空当前区间缓冲，继续扫描下一区间。
4. **单区间执行流程（重叠 + LPT + 保序合并）**：
   - 为本区间内每个逻辑输出单元分配递增槽位 `0 .. outputSlotCount - 1`（严格保持原始层序与层内顺序）：
     - 每个 `PARALLEL_HEAVY`（单船）占 1 个槽位；
     - 每个连续 `PARALLEL_LIGHT` 微块占 1 个槽位；
     - 每个 `SAFE_SERIAL` 实体占 1 个槽位。
   - 为并行任务建立 LPT 派发顺序数组（`Ship` 主力舰/巡洋舰靠前，护卫舰/战机居中，轻量微块垫后），映射回各自的 `outputSlotIndex`。
   - 调用 `SharedFrameWorkers.scheduler().executeWithCallerWork(parallelTaskCount, parallelWorker, serialRunner)`：
     - **工作线程 (`parallelWorker`)**：从 `Standard2DPipelines.encoderPool()` 借出独占 `CommandEncoder`，只读编码当前槽位内的单个重实体或轻量微块；
       - 全部成功且非空：封口成 `CommandSegment` 写入 `slotResults[outputSlot]`；
       - 全部成功但无几何输出：标记为空并归还编码器；
       - 遇到冷纹理未驻留或只读图集未就绪（`NEEDS_MAIN_FALLBACK`）：归还编码器，在 `slotFallback[outputSlot]` 标记需主线程补跑；
       - 发生意外异常：记录节流错误日志、归还编码器，同样标记 `slotFallback[outputSlot]` 由主线程原版补跑（严禁空 `catch`）。
     - **主线程 (`serialRunner`)**：遍历本区间全部 `SAFE_SERIAL` 项，每项通过 `BridgeSupport.captureSerialSegment(() -> item.render(layer, viewport))` 录进对应的 `slotResults[outputSlot]`。
   - **屏障结束后（主线程单遍按序提交）**：
     - 严格按 `slot = 0 .. outputSlotCount - 1` 顺序遍历：
       - 若 `slotResults[slot] != null`：调用 `BridgeSupport.submitCommandSegment(seg)` 提交；
       - 若 `slotFallback[slot]` 被置位：直接按原始实体顺序在主线程原地调用对应实体（或微块内实体）的原版 `item.render(layer, viewport)` 完成冷纹理预热或回退绘制；
       - 若中途抛出异常，`finally` 统一释放全部尚未提交的 `CommandSegment`，杜绝编码器池泄漏。

---

## 5. `Ship` 与轻量实体现代编码要点

### 5.1 轻量实体编码要点

- **`Asteroid`**：读取 `sprite`（尺寸、中心、颜色、透明度、图集/纹理）与 `location`/`facing`，世界空间旋转展开 1 个 Quad。
- **`PlasmaShot`**：复刻原版 `updateSpriteSize` 公式计算动态宽高与四角顶点颜色（`colorLL`/`colorLR`/`colorUL`/`colorUR` + `alphaMult`），在世界空间展开 1 个带角点颜色的 Quad（`BlendMode.ADDITIVE` 或按精灵混合模式）。
- **`BallisticProjectile`**：复刻 `ProjectileRenderer` 的核心条带与外缘渐变几何（利用 `location`、`tailPos`、`width`、`length`、`coreWidthMult`、`fringeColor`、`coreColor`、`brightnessMult`），叠加 `ShineRenderer` 辉光 Quad。
- **`EmpArcEntity` / `EmpArcVisual`**：由于内部 `EmpSystem$EmpArcGraphic` 含有未映射混淆字段，不强读其私有字段，归入主线程安全串行槽位与同段并行任务重叠执行。
- **`Missile`**：编码弹体精灵、引擎尾焰（复用 `EngineInstanceCollector` 纯只读几何计算）、`ShineRenderer`、抖动（本地 48 位 LCG）、`EmpArcRenderer`（无副作用现代版）以及 `FF_INDICATORS_LAYER` 上的 `FfIndicator`。

### 5.2 `Ship` 现代编码要点（严格按原版层内先后顺序）

在同一 `CommandEncoder` 内按原版渲染顺序依次编码，充分利用 Flare2D 跨段与段内自动合批：

1. **`FF_INDICATORS_LAYER`**：编码 `FfIndicator` 指示器（检查 `CombatUI.isHideHud()` 与 `isForceHideFFOverlay()`）。
2. **舰体主层（`CAPITAL_SHIPS_LAYER` ~ `FIGHTERS_LAYER` / `PHASED_SHIPS_LAYER` / `UNDER_SHIPS_LAYER` / `BELOW_SHIPS_LAYER`）**：
   - `renderAfterimages(false)`（底层残影，纯只读坐标/颜色/混合展开）；
   - `renderJitterUnder`（用本地 48 位 LCG 展开多次偏移顶点，不使用 `GLListManager`）；
   - 底层引擎（`renderEnginesUnder` 开启时，复用 `EngineInstanceCollector` + `EngineNativeExecutor` 顶点展开）；
   - 船体主精灵 + `dHullOverlay` + `extraOverlay`（在 `visualBounds != null` 时走自包含模板裁剪或按原版顺序叠加）；
   - 槽位盖与底层武器（`ShipSlotEntity.renderUnder`）；
   - 舰体受损贴花（复用 `DecalModernEncoder` 顶点展开，并把 `renderSlotCovers` 同步改写为 `Standard2DPipelines.texturedWorldStencilWriteOneAlphaDiscard()` 写入，彻底脱离 `BridgeSupport.recordStencilWriteOneBegin`）；
   - 上层引擎（复用引擎现代展开）；
   - EMP 弧覆盖（`EmpArcRenderer` 现代无副作用版）；
   - 武器与机库主体（`BeamWeapon`、`MissileWeapon`、`PlasmaWeapon`、`FighterBay`、`FighterLaunchBay`，完整覆盖 `underSprite`、`barrelSprite`、`renderBarrelBelow`、`MultiBarrelRecoilTracker`、动画帧、`glowSprite`、充能预览与 `HitGlowEmitter`）；
   - 顶层残影（`renderAfterimages(true)`）；
   - 护盾（复用 `ShieldRenderHelper` 的 `Fan`/`Band` 顶点写入到当前 `CommandEncoder`，避免二次借池）；
   - 顶层 Jitter（含船体、槽位盖、武器与 `jitterShields`，并在船体抖动后复位种子与原版对齐）。
3. **单船安全回退判据**：
   - 任何当前层尚未覆盖的冷门状态（如起降动画与阴影期 `isAnimatedLaunch && sinceLaunch < 4.0f`、相位分身 `copyLocation != null`、通风动画期 `VentingAnimation`、武器受损渲染阶段、非标准 `ShipSlotEntity`、激活的 `ShipSystemBase` 图层渲染、或 0.985 全局 `ShipRenderListener` 激活），由 `ssoptimizer$canRenderModernParallel` 直接返回 `false`，交由安全串行槽位或强屏障在主线程执行原版 `Ship.render`。

---

## 6. 单元测试与验证范围

遵循 JVM 编码规范，仅对算法与状态机核心编写单元测试：

1. `stride`：`StrideSchedulerImpl` 的 `executeWithCallerWork` 并发语义、异常传播（主线程异常与工作线程异常叠加）、以及同线程嵌套重入安全降级状态机测试。
2. `flare2d-glbridge`：`BridgeSupport.captureSerialSegment` 的命令捕获、子 `CommandSegment` 扁平化、异常回滚资源释放以及与 `RenderQueueImpl` 混合回放顺序测试。
3. `sso-render`：
   - `ModernEntityPlanBuilder` 的强屏障分段、空实体跳过、连续轻量微块合并、LPT 排序与原始槽位保序还原状态机测试；
   - `JitterPrng`（本地 48 位 LCG）与 `java.util.Random` 的数值等价性测试；
   - `ModernSpriteGeometry` 旋转/缩放/图集 UV/四角颜色顶点展开算法测试。

---

## 7. 实施路线

1. **阶段 1（并发与桥接基座）**：实现 `Stride` `executeWithCallerWork` + 同线程重入保护、`BridgeSupport.captureSerialSegment`、`ResidentTextureState` 纯只读查询与 `SpriteAtlasMixin` 只读查询。
2. **阶段 2（跨层调度器 + 轻量实体全量切换）**：实现 `ModernEntityRenderDispatcher`、`LayeredRendererModernMixin`（兼容 0.98 与 0.985）、0.985 无反射 `ShipRenderListener` 检测，以及 `Asteroid`、`PlasmaShot`、`BallisticProjectile`、`Missile` 现代并行编码、`EmpArcEntity`/`EmpArcVisual` 安全串行重叠与 4 个空实体快速跳过。
3. **阶段 3（`Ship` 现代并行渲染与副作用前移）**：将 `JitterRenderer.updateSeed()` 与 `DecalRenderer` 离屏追赶前移，重构 `EngineNativeExecutor` / `ShieldRenderHelper` / `DecalRendererMixin` 暴露无状态 `CommandEncoder` 写入入口，完成 `Ship` 全部件现代并行编码。
4. **阶段 4（门禁与复审）**：运行全仓单元测试、`auditGlCalls` 门禁、子集映射更新，并派发只读审查子代理完成规范与缺陷复审。
