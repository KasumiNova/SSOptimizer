# 战斗逻辑与渲染优化架构

本文档记录 SSOptimizer 战斗逻辑与战斗渲染优化从首轮原型演进至 `v0.9.3` 的完整现状，涵盖帧内并行调度、战斗 AI 与自动开火并行、碰撞查询与物理宽阶段、无锁容器与状态对象瘦身、全链路 NaN 与死循环防护、Flare2D 战斗渲染合批与并行编码，以及当前统一配置项。

首轮原型（`feat/deobf-game` 分支）中基于旧固定管线和独立系统属性的方案（例如 `EngineRenderHelper`、`vbo|immediate` 双档、护盾 `raycast` 运行时切换、`GLListManager.buildingList` 立即模式回退以及旧版独立线程池）均已演进替换或清理。

## 总体演进与模块归属

战斗侧优化由四个模块协作提供：

- `:modules:common:stride`：零依赖帧内任务调度库（`JobScheduler` / `StrideSchedulerImpl`），基于 128 字节缓存行隔离、零分配环形槽位、引导区间切分、64 位休眠位图树状级联唤醒与自适应等待。
- `:modules:common:sso-core`：通过 `SharedFrameWorkers` 向全仓暴露全局共享帧内 `JobScheduler` 单例（工作线程名 `SSOptimizer-Shared`，默认线程数 `min(12, max(1, availableProcessors - 2))`，可由 `runtime.workerThreads` 覆盖，配置为 `IdlePolicy.ADAPTIVE` 与 `FailurePolicy.RERUN_ON_CALLER_ONCE`）。
- `:modules:features:sso-combat`：承载战斗并行 AI、并行自动开火、碰撞网格 BVH、1D Sweep-and-Prune 物理碰撞宽阶段、`Bounds` 位姿缓存、无锁 `ObjectRepository`、紧凑 `MutableStat`/`StatBonus` 映射、`ShipStats` 懒初始化以及全链路两阶段 NaN 与死循环防护。
- `:modules:features:sso-render`：基于 Flare2D（`CommandEncoder` / `CommandSegment` / `Standard2DPipelines`）承载战斗实体并行渲染、引擎尾焰与光晕合批、护盾渲染、船体遮罩三角化缓存、粒子并行推进与合批、战斗尾迹并行推进与合批，以及战术界面命令连线合批。`sso-render` 不直接引用 `org.lwjgl.opengl.*` 或 `flare2d.bridge.opengl.mirror.*`，由 `auditGlCalls` 构建门禁强制检查。

## 一、帧内并行调度与战斗 AI 并行

### 1.1 LPT 任务规划与白名单分类

- **Mixin**：`CombatEngineAiParallelMixin`（以及 `ai/` 包下并发容器与快照保护 Mixin，在 `CombatMixinConfigPlugin` 中受 `combat.aiParallel` 控制）。
- **核心类**：`ParallelAiDispatcher`、`AiTaskBatchPlanner`、`AiPhaseCacheEpoch`、`AiThreadLocals`。
- **调度流程**：
  1. `ParallelAiDispatcher` 经 `ClassValue` 缓存 AI 类型分类结果，区分原版舰船 AI（`BasicShipAI`）、无人机 AI（`DroneAI`）、战机 AI（`FighterAI`）、纯制导导弹 AI（`MissileAI`、`HeatseekerAI`、`RocketAI`）、包装器（`Ship.ShipAIWrapper`、`Missile.MissileAIWrapper`、`Missile.GuidedMissileAIWrapper`）与第三方模组 AI。会修改其他导弹目标或直接生成/引爆实体的导弹 AI（如 `SeekerFlareAI`、`ProximityFuseAI`、`MirvAI`）留在主线程执行。
  2. `AiTaskBatchPlanner` 在主线程将单帧任务按舰船复杂度（船体尺寸与武器组数量）降序排列（LPT，重船优先），将同联队战机按 `FighterWing` 聚合成批，将制导导弹按每批 32 枚聚合后排在尾部填补多核尾延迟。
  3. `awaitAll()` 开启 `AiPhaseCacheEpoch` 只读窗口，经 `SharedFrameWorkers.get().executeBatch("combat.ai", ...)` 并行执行全部可并行批次；屏障结束后在主线程顺序执行延迟的串行模组 AI，避免与工作线程争抢锁。

### 1.2 第三方 `ShipAIPlugin` 包装器动态穿透释锁

许多模组通过自定义 `ShipAIPlugin` 包装原版核心 AI（`BasicShipAI`、`FighterAI`、`DroneAI`）。直接全部串行会严重拖慢大规模模组战斗，而无保护并行又可能触发模组外层代码的线程安全问题。当前实现采用三件套协同处理：

- **运行时行为探测（`ModAiParallelClassifier`）**：第三方 `ShipAIPlugin` 初始处于 `PROBING` 状态，在主线程探测窗口内运行。若确认其实际委托进入了原版核心 AI 且外层未触发不安全的全局引擎写入，则晋升为 `WRAPPER_PARALLEL`；若触发全局写入、连续 3 次探测未委托原版 AI，或在并行执行期间抛出异常，则永久降级为 `SERIAL_ONLY` 并记录单次告警日志。
- **双锁顺序与临时释锁（`ModAiLockGate` / `ModAiParallelBridge`）**：全局互斥锁顺序固定为 `MOD_SCRIPT_LOCK -> MOD_SHIP_AI_LOCK`。进入 `WRAPPER_PARALLEL` 包装器时依次获取两把锁，保证第三方外层逻辑互斥；一旦控制流进入原版核心 AI 且不处于模组系统脚本嵌套保护期内，`onVanillaAiEnter()` 按逆序释放两把锁并将原有重入次数编码在返回的整型 token 中，使原版核心 AI 在多核上真正并行执行；退出时 `onVanillaAiExit(token)` 按正序恢复原有持锁次数。
- **异常安全织入（`VanillaAiPassThroughProcessor`）**：ASM 处理器在 `BasicShipAI`、`FighterAI`、`DroneAI` 的 `advance(float)` 入口与全部退出路径原地织入 `try/finally`，确保无论是正常返回还是异常抛出（供模组外层 `catch` 捕获）都能成对恢复锁状态。因为 Mixin 的 `@Inject(at = @At("RETURN"))` 无法覆盖异常退出路径，此步使用 ASM 实现。

### 1.3 并行自动开火（Autofire Batch）

- **Mixin**：`WeaponGroupAutofireBatchMixin`、`WeaponOptMixin`。
- **核心类**：`AutofireBatchRunner`、`AutofireSlotHolder`、`WeaponGroupBatchMarker`。
- **机制**：
  - 由 `combat.autofireBatch`（默认 `true`）和 `combat.autofireMode`（`all` / `vanilla` / `off`，默认 `all`）实时控制。
  - 主线程在舰船 AI 屏障后按舰船聚合启用自动开火的插件，按每舰插件数量降序（LPT）经 `JobScheduler.executeIndexed("combat.autofire", ...)` 并行推进；同时提供 `collectAndComputeSubset` 支持 fast-time 切片按单舰缩放步长预计算。
  - 每件武器通过 `AutofireSlotHolder` 直接持有跨帧复用的 `DecisionSlot`，写入 `fire`、`aim`、`targetShip` 与当前单调递增 `epoch`。主线程执行武器组更新时单次消费并立即清零 `epoch` 与敌舰引用，避免跨帧滞留或同帧快进重复复用。
  - 任一 `AutofireAIPlugin` 在并行阶段抛出异常时，按类加入 `SERIAL_FALLBACK_CLASSES` 自动降级为主线程串行执行，并记录一次告警日志。

## 二、空间查询与物理碰撞宽阶段

### 2.1 2D Morton 码扁平 BVH（`CollisionGridBvh`）

- **Mixin**：`CollisionGridQueryMixin`（实现 `CollisionGridBvhAccess`）。
- **核心类**：`common/combat/ai/grid/` 下的 `CollisionGridBvh`、`CollisionGridBvhBuild`、`CollisionGridQueryHelper`、`CollisionGridCollectors`。
- **机制**：
  - 受 `combat.collisionBvh`（默认 `true`）控制。启用时，构造期通过 `@Redirect` 跳过原版二维桶数组 `List[][]` 的内存分配；关闭时回退至原版均匀网格写入并由 `CollisionGridQueryHelper`（fastutil 收集器）完成查询。
  - `addObject` 仅向紧凑原始缓冲区追加 cell 整数包围盒（向零截断与边界 clamp 与原版一致），不立即建树。首次查询或主线程调用 `ensureBuilt()` 时，计算格心 2D Morton 码并执行基数排序，一次性物化出只读扁平 BVH 快照（`int[]` 节点数组、无递归显式栈遍历），供并行 AI 线程无锁并发读取。
  - 支持 `updateObject` 原地更新：对象未跨格时 O(1) 返回，已构建快照时原地更新叶节点并沿 `parentOff` 向上扩张受影响的祖先边界，累计 refit 次数超过阈值时再触发整树重建。帧内追加少量条目进溢出区线性补扫，达到 `OVERFLOW_REBUILD_THRESHOLD`（32）后标记重建。
  - `removeObject` 按移除矩形逐格扣减条目的可用矩形集合，保留原版桶内插入顺序删除语义；同时保留 `null` 条目处理、查询去重（对未覆写 `equals`/`hashCode` 的对象启用零哈希快速路径）、快照迭代以及迭代器 `remove()` 抛 `UnsupportedOperationException` 等等价行为。

### 2.2 1D Sweep-and-Prune 物理碰撞宽阶段（`CollisionBroadPhaseSap`）

- **Mixin**：`CollisionEngineMixin`、`CollisionHandlerImplMixin`、`CollisionPairMixin`。
- **核心类**：`CollisionBroadPhaseSap`、`CollisionGeometry`、`CollisionHandlerTable`。
- **机制**：
  - `CollisionEngineMixin.processCollisions` 先将活跃可碰撞实体按 `shieldShips -> others -> projectiles` 分区写入跨帧复用的有序数组，并通过 `CollisionHandlerTable` 用二维整型查找表替代碰撞处理器的哈希查找。
  - 当 `combat.collisionBvh` 开启时，物理碰撞不再构建整帧 `CollisionGridQuery`，而是改为构建基于精确浮点坐标的 1D Sweep-and-Prune（`CollisionBroadPhaseSap`）：为每个实体登记本体圆与开启护盾圆的并集 AABB，按坐标方差选择 X 轴或 Y 轴为主轴，将 IEEE 754 `float` 映射为保序无符号整数做 4 轮基数排序（小规模用插入排序），生成排序区间与前缀最大值数组 `prefixMaxP`。
  - 建表阶段一次性扫出全对全有序重叠候选边表（邻接链表存储于 `pairHead` / `pairNext` / `pairTarget`），全帧复用缓冲零分配。碰撞响应导致实体移动超出已记录包围盒时，动态调用 `queryCircleCandidatesAfter` 补扫后续下标。
  - 光束检测（`checkBeamCollisions`）调用 `sap.queryBeamCandidates`，先用二分检索 `prefixMaxP` 与 `sortedMinP` 缩窄区间，再执行 2D 射线 Slab 相交测试（短光束自动延伸至 50 单位覆盖近距护盾检测点）。

### 2.3 `Bounds` 位姿缓存

- **Mixin**：`BoundsMixin`、`BoundsSegmentMixin`。
- **核心类**：`BoundsPoseCache`、`BoundsFastAccess`、`BoundsSegmentOwnerAccess`。
- **机制**：`Bounds.rotateAndTranslate(angle, loc)` 命中 `(angle, loc.x, loc.y, origSegments.size())` 时直接返回，避免每帧碰撞检测与射线检测重复旋转全部轮廓线段；未命中时对 `Bounds` 实例加锁重算世界坐标线段数组与世界 AABB，供窄阶段快速包盒剔除。`addSegment` 与线段直接修改会通过属主引用即时失效缓存，`clone()` 返回后为克隆体分配独立 `BoundsPoseCache` 并重绑线段属主，防止浅拷贝污染。

## 三、无锁分类容器与状态对象瘦身

### 3.1 `ObjectRepository` 无锁分页槽位表

- **Mixin**：`ObjectRepositoryOptMixin`（实现 `BatchRemovable`）。
- **核心类**：`ClassSlotRegistry`、`PagedClassListTable`、`FlatObjectHashSet`、`ObjectRepositoryBatchCompactor`。
- **机制**：
  - 使用 `ClassSlotRegistry` 为每个已注册类分配全局单调递增的整型槽位 ID，并预计算默认 `FastIterationClassifier` 的类继承层级槽位数组；`PagedClassListTable` 以分页数组替代 `HashMap<Class, List>`，使 `getList(Class)` 退化为无锁数组索引读取。
  - 使用开放定址集合 `FlatObjectHashSet` 替代原版 `HashSet` 的成员判重，兼顾 0.985 新增的 `getForFastContains()`（按需同步内容到原版 `HashSet`）。
  - 集成 `ObjectRepositoryBatchCompactor`，在战斗批量清理过期实体时将多次 `ArrayList.remove` 合并为单次保序线性压缩。
  - 所有新增加速字段均为 `transient` 并在 `readResolve()` 中按 `saved` 列表懒重建，保持与原版 XStream 存档完全一致。

### 3.2 `MutableStat` / `StatBonus` 三态紧凑映射

- **ASM 处理器**：`CompactStatMapProcessor`（配合 `MutableStatMutationMixin`）。
- **核心类**：`CompactStatModMap`、`SyncCompactStatModMap`、`CompactStatOps`、`CompactStatMapOwner`。
- **机制**：
  - `CompactStatMapProcessor` 将 `MutableStat` 的 `flatMods`/`percentMods`/`multMods` 字段改写为 `CompactStatModMap`，将 `StatBonus` 的 `flatBonuses`/`percentBonuses`/`multBonuses` 改写为线程安全的 `volatile SyncCompactStatModMap`，同时去除 `MutableStatWithTempMods` 构造期对空 `tempMods` 的预分配。
  - `CompactStatModMap` 采用三态自适应存储：空状态不分配容器；仅 1 项时直接内联在对象字段内（不分配数组）；2 到 8 项使用交错扁平 `Object[]` 保持插入顺序；超过 8 项时自动升级为 `LinkedHashMap`。在战斗与战役大量舰船/武器属性仅含 0 到 3 个修正项的典型场景下，大幅削减内存占用与 GC 压力。

### 3.3 `ShipStats` 按需双重检查锁懒初始化

- **ASM 处理器**：`ShipStatsLazyInitProcessor`（配合 `DynamicStatsLazyMixin`）。
- **机制**：在类加载阶段对 `ShipStats` 全部构造器、`readResolve` 与 getter 执行静态数据流分析，筛选出所有无外部构造依赖且仅通过简单 getter 访问的 `MutableStat`、`StatBonus` 与 `DynamicStats` 私有字段，移除构造器与 `readResolve` 中的热分配，改为 `volatile` 字段配合双重检查锁（DCL）在首次访问时创建，并在 `writeReplace()` 中补全所有延迟字段以确保存档序列化与原版完全兼容。

## 四、全链路两阶段 NaN 与死循环防护

为防止第三方模组或极端数值运算引入 `NaN`/`Infinity` 后经运动积分、伤害公式或朝向循环扩散，造成舰船消失、护盾/结构锁死或主线程角度归一化死循环，战斗模块构建了覆盖入口与内部结算的两阶段防护体系：

- **统一守卫与限流日志（`CombatNaNGuard`）**：
  - 提供各检查点拦截逻辑，以及 O(1) 朝向归一化 `normalizeFacing`（消除极端大朝向值触发原版 `while (angle >= 360) angle -= 360` 死循环的风险）。
  - 日志按「检查点位 + 过滤后的业务调用栈签名」分组并按弱引用实体去重：同一签名仅完整打印前 3 个样本的追溯栈，其后输出单条抑制提示，并每 60 秒输出一次周期汇总。
- **第一阶段（Mixin 入口与状态写入防护）**：
  - `CombatEngineNaNGuardMixin`：在运动积分前扫描 `CollisionEntity` 的速度、角速度与朝向，归零非法速度/角速度/朝向（位置无安全恢复值仅记录日志）。
  - `BaseEntityNaNGuardMixin`、`FluxTrackerNaNGuardMixin`、`ShipDamageNaNGuardMixin`、`CollisionImpulseNaNTraceMixin`：分别拦截非法的结构值、朝向、角速度、辐能写入，在伤害入口丢弃已为 `NaN`/`Inf` 的伤害事件，并在碰撞冲量入口追踪异常输入。
  - `ShipFacingGuardMixin`、`WeaponFireControlFacingGuardMixin`：在 AI 与火控角度循环前清洗非法与超大朝向，消除死循环。
- **第二阶段（ASM 方法中部结算防护）**：
  - `ShipDamageStageTwoProcessor`：在 `Ship.applyDamageInner` 完成各类修正系数计算后、护盾与装甲首次产生副作用前，通过 8 指令滚动窗口定位两处唯一锚点，分别调用 `CombatNaNGuard.shouldDiscardShieldDamage` 与 `shouldDiscardArmorDamage`（专门放行原版纯 EMP 光束 `dealt == 0` 导致 `armorDealt` 为 `0/0` 的合法分支，避免误丢正常 EMP 伤害）；命中坏值时先配对调用 `Profiler.end()` 再返回空 `ApplyDamageResult`。
  - `CollisionImpulseClampProcessor`：在 `CollisionHandlerImpl.applyCollisionImpulse` 写入冲量标量槽位 16 后检查 `NaN`/`Inf`，命中时跳过速度写入并返回 `0F`。

## 五、Flare2D 战斗渲染合批与并行编码

战斗渲染已全面迁移至 Flare2D 声明式管线与 `CommandEncoder` / `CommandSegment` 提交体系，不再保留旧固定管线立即模式与多套手工 VBO 变体：

### 5.1 战斗实体现代并行渲染

- **Mixin**：`LayeredRendererModernMixin`、`ShipModernMixin`、`AsteroidModernMixin`、`PlasmaShotModernMixin`、`BallisticProjectileModernMixin`、`MissileModernMixin`、`EmpArcEntityRenderMixin`、`EmpArcVisualModernMixin`。
- **核心类**：`ModernEntityRenderDispatcher`、`ModernEntityPlan`、`ShipModernEncoder`、`WeaponModernEncoder`、`WeaponStencilWavePlanner`、`BallisticProjectileEncoder`、`EmpArcModernEncoder`。
- **机制**：受 `render.modernEntityParallel`（默认 `true`）控制。主线程按 `CombatEngineLayers` 图层顺序扫描实体，遇到第三方自定义渲染器或跨层系统渲染器作为强屏障切分，在区间内利用 Stride 的 `executeWithCallerWork` 让工作线程并行编码无副作用实体（舰船、武器、弹道、导弹、电弧、小行星等）的同时，主线程重叠执行安全串行实体，最后严格按原始槽位顺序提交 `CommandSegment`。遇到未驻留冷纹理或动态不满足条件的实体时，按槽位标记 `NEEDS_MAIN_FALLBACK` 由主线程按序补画。详细架构参见[现代战斗实体并行渲染](modern-entity-parallel-rendering.md)与[舰船与武器合批渲染](ship-weapon-batch-render.md)。

### 5.2 舰船引擎尾焰与光晕合批

- **Mixin**：`EngineRenderMixin`（`@Inject(method = "render(F)V", at = @At("HEAD"), cancellable = true)`，在 `RenderMixinConfigPlugin` 中受 `render.shipEngineBatch` 控制）。
- **核心类**：`EngineBatch`、`EngineInstanceCollector`、`EngineNativeExecutor`、`ShipEngineRenderToggle`。
- **机制**：
  - 收集整船引擎槽位的条带（primary/secondary）、核心火焰与喷口光晕，按阶段与纹理 ID 分组，经 `EngineNativeExecutor` 写入 Flare2D `CommandSegment` 提交。
  - 提供线程安全只读入口 `EngineBatch.tryEncodeWorldSpace`，允许 `ShipModernEncoder` 在工作线程中直接将引擎尾焰以世界坐标编码进舰船的 `CommandEncoder`，遇到冷纹理时返回 `NEEDS_MAIN_FALLBACK`。
  - 检测到软件录制列表（`RetainedListManager.isRecordingList()`）或显示列表编译窗口时，直接放行原流式渲染路径，确保列表录制行为一致。

### 5.3 护盾渲染优化

- **Mixin**：`ShieldRenderMixin`（位于 `sso-render`，实现 `ShieldModernState`，`@Inject(HEAD, cancellable = true)`）。
- **核心类**：`ShieldRenderHelper`、`ShieldArcGeometry`。
- **机制**：
  - 受 `render.shieldOpt`（默认 `true`，热生效）控制。
  - `ShieldArcGeometry` 使用复数旋转递推（每顶点 4 乘 2 加）替代逐点 `sin`/`cos`，并按 `(arcDegBits, segmentCount, radiusBits)` 缓存扇形顶点（上限 512 项）。历史基准对照表明射线法比递推慢约 8 倍，运行时开关已移除，`fillFanVerticesRaycast` 仅保留作测试对照。
  - 内层扇面（additive）与外环条带（按 `renderAdditive` 选择 additive 或 alpha 混合）统一经 `ShieldRenderHelper.encodeInto` 写入 Flare2D `CommandEncoder`；同时提供 `ShieldModernState.ssoptimizer$encodeWorldSpace` 供工作线程并行舰船编码直接复用。

### 5.4 舰船遮罩三角化缓存

- **Mixin**：`TesselatorMixin`（`@Overwrite(remap = false)` 静态 `Tesselator.renderTriangles`）。
- **核心类**：`ShipMaskMeshCache`、`ShipMaskTessellationToggle`，以及 `sso-util` 的 `EarClippingTriangulator`。
- **机制**：
  - 受 `render.shipMaskTess`（默认 `true`）控制。
  - 采用两级缓存：实例级 `WeakHashMap<Bounds, CachedMesh>`（附轮廓段数与逐段坐标位哈希指纹）叠加跨实例共享轮廓 LRU 缓存 `sharedContourCache`（上限 512 项），同船型多舰共享三角化结果。
  - 对简单多边形使用 `EarClippingTriangulator`（去重、共线简化、非相邻边自交预检、CCW 统一、凸包扇形快速路径与耳切）；对 `wasp.ship`、`paragon.ship` 等非简单轮廓解析失败时按 10 秒限频输出告警。
  - 所有三角形均经 `Standard2DPipelines.solidWorldTriangles()` 写入 Flare2D `CommandSegment` 提交（关闭开关走 `renderWithGlu` 时也通过 `GluTriangleCapture` 捕获 GLU 三角形后交 Flare2D 提交），并提供 `resolveTriangles` 与 `encodeTrianglesTransformed` 供工作线程舰船遮罩渲染复用。

### 5.5 粒子、战斗尾迹与战术界面连线合批

- **粒子并行推进与合批**：`AnimationManagerMixin`、`DynamicParticleGroupMixin`、`DebrisParticleSystemMixin`、`ExplosionParticleSystemMixin`、`SmokeParticleMixin`、`DetailedSmokeParticleMixin`、`SmoothParticleMixin`、`NebulaParticleMixin`、`NegativeParticleMixin`、`GenericTextureParticleMixin`、`ContrailParticleMixin` 配合 `ParticleParallelCoordinator` 与 `ParticleBatchHelper`，在粒子数达到阈值（推进 512、压缩 1024、渲染 256）时经 Stride `JobScheduler` 与 Flare2D `OrderedSlotBatch` 并行推进和打包，再按原顺序提交至 Flare2D。
- **战斗尾迹并行推进与合批**：`ContrailEngineMixin`、`ContrailGroupMixin` 配合 `ContrailAdvanceHelper` 与 `ContrailBatchHelper`。当尾迹组数达到 64 且 `render.combatContrailParallel` 开启时，经 `SharedFrameWorkers` 按区间并行推进并在主线程移除过期组；渲染侧通过包围盒剔除并合批提交至 Flare2D。
- **战术界面命令连线合批**：`TaskIconManagerMixin` 与 `WarroomTaskLineBatch`（受 `render.warroomTasks` 控制，默认 `true`）在战术视图渲染边界内按纹理与混合模式合并舰队命令连线条带，跳过全透明残留条带。

## 六、当前配置总表（`SsoConfigSchema`）

所有开关已统一由 `SsoConfigSchema` 管理（支持配置文件与游戏内配置界面，旧版散落的 `-Dssoptimizer.render.shipengine.*`、`-Dssoptimizer.render.shield.algo`、`-Dssoptimizer.render.shipmasktess.enable` 与 `-Dssoptimizer.collisionGridBvh` 均不再作为独立开关维护）：

| 配置键 | 默认值 | 生效方式 | 作用 |
|---|---|---|---|
| `runtime.workerThreads` | `0`（自动） | 重启生效 | 共享帧内 Stride 任务池线程数；0 表示按 CPU 核心数自动计算（上限 12） |
| `combat.aiParallel` | `true` | 重启生效 | 启用战斗 AI 并行调度（含 LPT 规划与包装器穿透释锁） |
| `combat.autofireBatch` | `true` | 实时生效 | 按舰船聚合并行推进武器组自动开火 AI |
| `combat.autofireMode` | `all` | 实时生效 | 自动开火并行范围：`all` / `vanilla` / `off` |
| `combat.collisionBvh` | `true` | 重启生效 | 启用 `CollisionGridBvh` 扁平 BVH 与 `CollisionBroadPhaseSap` 1D SAP 物理碰撞宽阶段 |
| `render.modernEntityParallel` | `true` | 实时生效 | 启用 Flare2D 战斗实体跨层强屏障并行编码 |
| `render.shipEngineBatch` | `true` | 重启生效 | 启用舰船引擎尾焰与光晕 Flare2D 合批 |
| `render.shieldOpt` | `true` | 实时生效 | 启用护盾旋转递推与 Flare2D 合批 |
| `render.shipMaskTess` | `true` | 重启生效 | 启用舰船轮廓遮罩耳切三角化缓存 |
| `render.combatContrailParallel` | `true` | 实时生效 | 启用战斗尾迹工作线程并行推进 |
| `render.warroomTasks` | `true` | 重启生效 | 启用战术界面舰队命令连线合批 |

## 七、验证通道

- **算法与结构单元测试**：按模块归属运行 `./gradlew :modules:common:stride:test :modules:common:sso-util:test :modules:features:sso-combat:test :modules:features:sso-render:test`（覆盖 Stride 调度、BVH 随机 fuzz 对照、SAP 碰撞候选与射线 Slab、紧凑统计映射、耳切真实船体语料、护盾几何精度、两阶段 NaN 守卫、包装器锁状态机与并行实体规划器）。
- **端到端冒烟与性能分析**：通过 `tools/smoke_test_game_launch.sh`、automation 战斗基准与 JFR Profiler 验证帧时间、战斗推进速度与零 Mixin 织入错误。
