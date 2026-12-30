# 战斗实体现代化并行渲染设计

> 状态：**已实现**。全套跨层强屏障并行调度器、无副作用世界空间 Flare2D 编码器、武器受损模板波次规划与 EMP 电弧三阶段合批编码均已合入 `sso-render`、`stride` 与 `flare2d-glbridge`，由配置项 `render.modernEntityParallel`（`SsoConfigSchema.RENDER_MODERN_ENTITY_PARALLEL`，默认 `true`，支持运行期即时生效）控制。

## 1. 背景与设计目标

此前基于拦截活对象 `render()` 并配合 `SecondarySliceRecorder` 的并行方案已经下线，原因有两点：一是原版 `render()` 在绘制期间会修改大量对象字段与共享状态，无法满足只读并行安全要求；二是即便并行录制成功，产出的仍是兼容域 `GL11` 镜像指令流，渲染线程仍需承担 `VertexStream.replayBody` 以及主线程 `flushVertexStream` 和 `SimulatedGlState` 的额外开销。

当前方案采用以下架构设计：

1. **保留原版 `render()` 不变，新增独立现代并行接口**：目标实体通过 Mixin 实现 `ModernParallelEntity`（或专用子接口），直接向 Flare2D `CommandEncoder` 写入世界空间顶点与声明式管线命令，完全绕开 `GL11` 镜像与 `VertexStream`。外部模组或 FBO 捕获路径直接调用 `entity.render(...)` 时，行为与原版保持完全一致。
2. **消除渲染期副作用**：把原版 `render()` 中为复用旧 `Sprite` 而产生的原地写操作改为局部变量计算；将具有外部可见意义的状态同步（如 `Ship.visible`、`JitterRenderer.updateSeed()`、`DecalRenderer` 离屏追赶、武器精灵角度与后坐力偏移同步）集中到主线程规划阶段完成；工作线程只读状态并经纯只读快速路径查询显存纹理句柄，冷纹理首帧退回主线程安全串行路径完成预热。
3. **跨层并行调度与主线程串行重叠执行**：在 `LayeredRendererModernMixin` 入口对连续无强屏障图层做统一分流与 LPT 派发；利用 Stride 的 `JobScheduler.executeWithCallerWork` 让工作线程并行编码现代实体，同时让主线程把已知无跨实体副作用的安全串行实体录制到复合 `CommandSegment` 槽位中，同步屏障结束后严格按原始 `(layerOrdinal, originalIndex)` 顺序提交。
4. **全量覆盖与精细安全边界**：覆盖战斗场景全部核心实体（`Ship`、五类武器与机库、受损武器与贴花、`Asteroid`、`PlasmaShot`、`BallisticProjectile`、`Missile`、`EmpArcEntity`、`EmpArcVisual` 及 `Ship` 激活中的 `EmpSystem`），对极少数未覆盖状态或外部模组插件自动划入安全串行或强屏障，保证渲染结果与原版等价。

---

## 2. 战斗实体分类与处理现状

针对 `com.fs.starfarer.combat.entities.BaseEntity` 全量子类及其他战斗图层 `LayeredRenderable`，`ModernEntityRenderDispatcher.classifyItem` 采用五类分流策略：

| 分类（`ModernEntityKind`） | 目标类型与接入 Mixin | 处理方式 |
| --- | --- | --- |
| **跳过（`SKIP`）** | `DamagingExplosion`、`BattlefieldWaypoint`、`Flare`、`doNotRender == true` 的 `Ship`，以及主线程视锥裁剪判定不可见的现代实体 | 直接跳过，不占输出槽位也不派发任务；不可见的 `Ship` 同步置 `visible = false`。 |
| **现代并行重实体（`PARALLEL_HEAVY`）** | `Ship`（`ShipModernMixin` + `ShipModernEncoder` + `WeaponModernEncoder` + `WeaponStencilWavePlanner`） | 单船独立占 1 个输出槽位与 1 个并行任务；覆盖敌我标识、残影、底层/顶层抖动、底层/上层引擎、船体精灵、D-Hull 与 Extra 覆层、起飞阴影（`1.0f <= sinceLaunch < 4.0f`）、槽位盖、舰体受损贴花、EMP 覆层与激活态 `EmpSystem`、五类武器与机库、受损武器模板波次和护盾。 |
| **现代并行轻实体（`PARALLEL_LIGHT`）** | `Asteroid`（`AsteroidModernMixin`）、`PlasmaShot`（`PlasmaShotModernMixin`）、`BallisticProjectile`（`BallisticProjectileModernMixin` + `BallisticProjectileEncoder`）、`Missile`（`MissileModernMixin`）、`EmpArcEntity`（`EmpArcEntityRenderMixin` + `EmpArcModernEncoder`）、`EmpArcVisual`（`EmpArcVisualModernMixin` + `EmpArcModernEncoder`） | 同层相邻轻实体按数量上限（默认 32 个）与权重上限（默认 64）合并为连续微块共享 1 个 `CommandEncoder`；同一槽位内连续 `>= 2` 条 `BallisticProjectileModernEntity` 或 `EmpArcModernEntity` 自动走批量编码路径。 |
| **安全串行（`SAFE_SERIAL`）** | `Planet`、`Billboard`、`BattleObjective`、`MovingRay`、`BeamWeaponRay`；以及因冷纹理未就绪或单船特殊状态回退的现代实体 | 相邻安全串行条目合并为连续串行槽位，在主线程通过 `BridgeSupport.captureSerialSegment` 录成复合 `CommandSegment`，与工作线程的并行编码重叠执行。 |
| **强屏障（`STRONG_BARRIER`）** | `CustomCombatEntity`、未知 `LayeredRenderable`、跨层系统渲染器（如 `ContrailLayerRenderer`、`CloudLayerRenderer`）、存在激活中全局 `ShipRenderListener` 或激活中非 EMP `ShipSystemBase` 的 `Ship` | 遇到强屏障时先执行并提交此前累积的整个区间，再在主线程原位直接调用该条目的原版 `render(layer, viewport)`。 |

接口不绑定 `BaseEntity` 继承树，调度器直接面向 `LayeredRenderable` 与 `ModernParallelEntity` 工作，同时兼容 Starsector 0.98 与 0.985 的图层容器与接口差异。

---

## 3. 无副作用化改造与状态同步

### 3.1 渲染期写入消除与主线程预同步

原版 `render()` 中大量写操作源于复用可变 `Sprite`、`Shield`、`Vector2f` 等对象，当前实现将其拆分为两部分处理：

- **编码期纯只读计算**：`ShipModernEncoder`、`WeaponModernEncoder`、`BallisticProjectileEncoder`、`EmpArcModernEncoder` 与轻量实体 Mixin 全部使用局部浮点变量、栈上 48 位线性同余随机数器 `JitterPrng` 和 `ModernSpriteGeometry` 直接展开世界空间顶点，不修改游戏对象状态。
- **主线程可见性与兼容状态预同步**：在 `ssoptimizer$prepareMainThreadVisibility(layer, viewport)` 中，主线程顺带完成极少数外部可观察状态的更新：
  - 更新 `Ship.visible`；
  - 对船体、D-Hull、Extra 覆层、起飞阴影与电弧辉光提前执行 `ModernSpriteGeometry.prepareAtlasRemap(...)`，避免工作线程触发图集延迟重映射；
  - 调用 `WeaponModernEncoder.prepareMainThread(slot, combinedAlpha)` 设置 `WeaponDamageEffect.forceShowDamage = true`、推进外露导弹挂架 `perBarrelFlash` 亮度，并将原版每帧写回的武器 `Sprite` 角度、透明度、混合模式与后坐力中心偏移同步好，确保依赖 `WeaponAPI.getSprite()` 的第三方模组读到一致状态；
  - 调用 `DecalRendererState.ssoptimizer$prepareForRender()` 完成受损贴花纹理初始化与离屏动画追赶；
  - 对未暂停且存在残影的船体同步 `jitterUnder.updateSeed()`；对 `EmpArcEntity` / `EmpArcVisual` 在主线程提前计算 `fromX/Y`、`toX/Y`、`alphaMult` 并写入 `graphic.setCoreWidthOverride(...)`。

### 3.2 纯只读显存纹理查询与冷纹理回退

为维持严格单向模块依赖（`sso-core -> sso-combat -> sso-campaign -> sso-render -> sso-loading -> sso-app`），纹理只读查询通过 `sso-core` 的最小服务接口解耦：

- `sso-core` 定义 `ResidentTextureState` 与 `ResidentTextureLookup` 服务接口，`sso-loading` 在启动期将实现注册进 `ServiceRegistry`。
- 每轮进入 `ModernEntityRenderDispatcher.renderLayersMask` 时，主线程一次性调用 `ResidentTextureLookup.captureParallelReadyGeneration()` 获取当前 `readyTexGen`。当未处于上下文重载、无待升级压缩纹理且 GL 上下文 token 匹配时返回正数世代号，否则返回 `0L`。
- `TextureObjectMixin`（位于 `sso-loading`）实现 `ResidentTextureState.ssoptimizer$peekResidentTextureId(long expectedContextGen)`，工作线程仅做一次 `volatile long` 对比和 `int textureId` 读取，不触碰 `GLContext` 或 `GL11`。
- `SpriteAtlasMixin`（位于 `sso-render`）提供 `ssoptimizer$peekSpriteTextureId(long expectedContextGen)`：
  - 若 `texture` 已校验且命中 `ShipWeaponAtlas`，直接返回 `atlasTextureId`；
  - 若加载完成后 `texture` 尚未校验且确认不属于图集，直接走 `ResidentTextureState` 读取驻留句柄，避免新创建精灵在首帧退回串行；
  - 凡返回 `<= 0`（冷纹理未驻留、自定义 `TextureObject` 子类或图集尚未重映射），主线程预检阶段（`ssoptimizer$areTexturesReady`）直接将该实体归入 `SAFE_SERIAL`，或者编码器在写入前返回 `ModernRenderOutcome.NEEDS_MAIN_FALLBACK`，待同步屏障结束后由主线程原位运行一次原版 `render()` 完成预热。

---

## 4. 跨模块架构与调度流程

### 4.1 `stride`：主线程重叠执行与同线程重入保护

[JobScheduler.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/common/stride/src/main/java/github/kasuminova/stride/JobScheduler.java) 提供显式重叠执行入口：

```java
void executeWithCallerWork(String label, int count, IntConsumer parallelTask, Runnable callerWork);
```

核心语义：
1. 若 `count <= 0`，直接运行 `callerWork` 后返回；
2. 若当前线程为工作线程，或为已持有当前批次的同一主线程（同线程嵌套重入），原地顺序执行 `parallelTask` 与 `callerWork`；其他外部线程并发抢占仍抛出 `IllegalStateException`；
3. 正常派发时唤醒 `Math.min(workerCount, count)` 个工作线程，主线程在 `try` 块中运行 `callerWork`，结束后立即协助排空未领完的并行尾任务；无论是否抛异常，`finally` 均保证工作线程批次完全结束并正确传播主异常与抑制异常。

### 4.2 `flare2d-glbridge`：主线程安全串行保序捕获

`BridgeSupport.captureSerialSegment(Runnable action)` 在主录制线程开启串行捕获窗口（`RecordingContext.serialCaptureEncoder`）：

1. 进入前确认位于主录制线程、非 `auxNative`、非显示列表编译态、无嵌套捕获且无未关闭的即时顶点流；先刷出前序顶点并失效状态去重缓存；
2. 捕获期间将传统 `GlCommand` 写入 `recordExternal`，将 Flare2D `CommandSegment` 展开拼入同一单层复合段，并跳过跨段状态去重；
3. 退出时刷出尾随顶点、恢复上下文并失效状态去重；若捕获期间意外触发阻塞查询导致异常，安全释放已录制资源并由调度器退回至同步屏障结束后的主线程原位执行。

由于并行段只包含纯 Flare2D 声明式渲染命令，GPU 回放器在进入任何传统命令前都会通过 `ensureLegacy()` 还原兼容域 GL 状态，因此主线程连续执行同一区间内的多个安全串行实体所见的兼容域状态与严格串行执行完全等价。

### 4.3 `sso-render`：跨层强屏障调度器与自适应派发

[LayeredRendererModernMixin.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/mixin/render/LayeredRendererModernMixin.java) 拦截 `LayeredRenderer.renderExcluding`、`renderOnly` 以及 0.985 的 `renderRange`，将编排委托给 [ModernEntityRenderDispatcher.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/entity/ModernEntityRenderDispatcher.java) 与状态机 [ModernEntityPlan.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/entity/ModernEntityPlan.java)：

1. **帧级准入（O(1)）**：检查 `render.modernEntityParallel` 开启、无重入、`layerEnumClass == CombatEngineLayers.class`、位于主录制线程且未在串行捕获中、未开启原版 Profiler、未录制保留列表或显示列表、未收集战术连线、未渲染到 FBO 且非 `DevMode`。
2. **跨版本图层刷新**：在读取每层集合前，若 `LayeredRenderer` 实现了 `LayeredRendererDirtyFlusher`（由 `sso-combat` 的 `LayeredRendererFastMixin` 提供），自动刷新 0.98 索引脏层；在 0.985 下直接遍历图层集合。
3. **区间规划与权重估计**：
   - 依据实体类型与图层估算权重（如主力舰 1000、巡洋舰 700、驱逐舰 500、护卫舰 350、空间站武器层 250、战机 180、导弹 16、实弹 8、EMP 电弧按顶点数估算）；
   - `ModernEntityPlan` 为每个重实体、轻量微块（最多 32 项且累计权重不超过 64）与连续安全串行段分配严格递增的输出槽位 `0 .. slotCount - 1`，再对并行槽位做原地插入 LPT 降序排序。
4. **自适应内联与并行重叠执行**：
   - 当无安全串行项且仅 1 个并行任务或总并行权重 `< 256`（`MIN_PARALLEL_DISPATCH_WEIGHT`），或者存在安全串行项但总并行权重 `< 128`（`MIN_OVERLAP_PARALLEL_WEIGHT`），或 `SharedFrameWorkers` 并行度 `<= 1` 时，直接在主线程内联执行 `executeIntervalInline`，省去线程唤醒开销；
   - 达到并行阈值后，无安全串行项时调用 `scheduler.executeIndexed("render.entity.parallel", ...)`，存在安全串行项时调用 `scheduler.executeWithCallerWork("render.entity.mixed", ...)` 让主线程同步录制全部安全串行槽位；
   - 同步屏障结束后，主线程严格按 `slot = 0 .. slotCount - 1` 顺序提交 `Standard2DPipelines.submitSegment(seg)`，对标记回退的槽位原位补跑原版 `render()`，异常时在 `finally` 统一释放全部未提交的 `CommandSegment`。
5. **帧级统计集成**：当 `GameFrameTelemetry.isEntityRenderStatsEnabled()` 开启时，通过 `EntityRenderFrameStats` 记录区间数、并行槽位、安全串行槽位、强屏障来源与各类回退原因，随帧尾钩子汇总输出。

---

## 5. 各类实体现代编码实现要点

### 5.1 轻量实体与批量编码

- **`Asteroid`（`AsteroidModernMixin`）**：只读读取精灵尺寸、中心、颜色、透明度与图集/纹理，在世界空间展开单个四边形。
- **`PlasmaShot`（`PlasmaShotModernMixin` + `PlasmaShotModernState`）**：按原版公式计算动态宽高与四角顶点颜色，在世界空间展开带角点颜色的四边形。
- **`BallisticProjectile`（`BallisticProjectileModernMixin` + `BallisticProjectileEncoder`）**：复刻核心条带与外缘渐变几何以及 `ShineRenderer` 辉光；槽位内连续 `>= 2` 发实弹由 `BallisticProjectileEncoder.encodeBatch` 合并为单批次绘制减少管线切换。
- **`Missile`（`MissileModernMixin`）**：完整编码弹体精灵、引擎尾焰、`ShineRenderer`、本地 48 位 LCG 抖动、`EmpArcRenderer` 以及 `FF_INDICATORS_LAYER` 上的敌我标识。
- **`EmpArcEntity` 与 `EmpArcVisual`（`EmpArcEntityRenderMixin`、`EmpArcVisualModernMixin`、`EmpArcModernEncoder`）**：通过 `EmpArcGraphicAccessor` 与 `EmpSystemAccessor` 读取电弧路径点、`BeamVisual` 纹理与端点辉光，在世界空间展开条带和端点四边形；当同一槽位存在连续 `>= 2` 条加法混合电弧时，`EmpArcModernEncoder.encodeBatch` 按 `Pass 1 全部 fringe -> Pass 2 全部 core -> Pass 3 全部端点辉光` 三阶段合批编码，充分利用共享的平滑光束与辉光贴图。`EmpArcEntityRenderMixin` 同时保留 `target == null` 防护避免空指针崩溃。

### 5.2 `Ship` 全层级与武器受损模板波次

[ShipModernEncoder.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/entity/ShipModernEncoder.java) 与 [WeaponModernEncoder.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/entity/WeaponModernEncoder.java) 按原版层内绘制顺序在单个 `CommandEncoder` 中依次写入全部几何：

1. **`FF_INDICATORS_LAYER`**：编码 `FfIndicator` 敌我标识（遵循 HUD 隐藏状态）。
2. **舰体与武器主层**：
   - 激活中的 `EmpSystem` 图层由 `EmpArcModernEncoder.encodeEmpSystem` 直接并行编码；
   - 起飞阴影（`1.0f <= sinceLaunch < 4.0f`）、底层残影、底层抖动（使用 `JitterPrng` 本地 48 位 LCG）、底层引擎；
   - 船体主精灵、`dHullOverlay`、`extraOverlay`（含 `visualBounds` 轮廓遮罩裁剪支持，复用 `ShipMaskMeshCache`）、槽位盖与底层武器；
   - 舰体受损贴花：调用 `DecalModernEncoder.encodeWorldSpace` 展开受损贴花，并传入槽位盖模板回调，使用 `Standard2DPipelines` 声明式模板管线直接写入模板值；
   - 上层引擎、舰体 EMP 弧覆层；
   - **武器主体与受损武器模板波次（`WeaponStencilWavePlanner`）**：支持 `BeamWeapon`、`MissileWeapon`、`PlasmaWeapon`、`FighterBay`、`FighterLaunchBay` 全部五类槽位实体（含 `underSprite`、`barrelSprite`、`renderBarrelBelow`、`MultiBarrelRecoilTracker`、多帧动画、`glowSprite`、充能预览、`HitGlowEmitter` 与外露导弹挂架）。针对受损武器，[WeaponStencilWavePlanner.java](file:///home/hikari_nova/VSCodeProjects/SSOptimizer/modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/entity/WeaponStencilWavePlanner.java) 按武器中心与影响半径把可见武器划分为尽量少的无冲突波次：波次内先绘制全部完好武器主体，再通过 `encoder.nextStencilRef()` 分配单次动态模板参考值，依次完成受损武器主体模板写入、受损暗化与受损贴花绘制，既杜绝遮挡反转和模板串扰，又避免频繁清空模板缓冲；
   - 顶层残影、护盾（`ShieldModernState` 直接写入当前 `CommandEncoder`）、顶层抖动（含船体、槽位盖、武器与护盾，保持与原版一致的种子复位时机）。
3. **单船精确回退边界（`ShipModernMixin.ssoptimizer$canRenderModernParallel`）**：
   - `Ship` 子类、`copyLocation != null`（相位分身）、起飞初期裁剪（`isAnimatedLaunch && sinceLaunch < 1.0f`）、调试线框（`renderBounds`）；
   - 激活中的非 EMP 主系统、相位斗篷或跃迁引擎图层、排气通风动画期（`ft.isVenting()`）、带 `visualBounds` 的 EMP 贴花阶段；
   - 挂载非标准自定义 AI（排除 `BasicShipAI`、`FighterAI`、`FighterWingLeaderAI`、`DroneAI`、`TransferCommandAI`、`ShipAIWrapper`）；
   - 存在自定义 `ShipSlotEntity` 子类、`PlasmaWeapon` 持有自定义 `PlasmaShot` 子类，或武器处于活跃电弧发光受损阶段（`hasActiveDamageGlowStage`）。
   - 以上命中全局监听器或激活系统层的船体走 `STRONG_BARRIER`，其余单船特殊状态走 `SAFE_SERIAL`，不影响同帧其他船只与实体的并行编码。

---

## 6. 单元测试覆盖

按照仓库测试规范，算法与状态机核心均在所属子模块配有单元测试：

- `stride`：`StrideSchedulerImpl` 的 `executeWithCallerWork` 并发语义、异常合并传播与同线程嵌套重入测试；
- `flare2d-glbridge`：`BridgeSupport.captureSerialSegment` 的命令捕获、复合段展开、异常释放与混合回放顺序测试；
- `sso-render`：
  - `ModernEntityPlan` 强屏障切分、轻量微块按数量与权重双阈值打包、连续安全串行合并、LPT 排序与保序还原测试；
  - `WeaponStencilWavePlannerTest` 受损武器波次冲突判定与最少波次划分测试；
  - `JitterPrng` 与 `java.util.Random` 48 位 LCG 数值等价性测试；
  - `ModernSpriteGeometry` 旋转、缩放、图集 UV 与四角颜色展开算法测试。
