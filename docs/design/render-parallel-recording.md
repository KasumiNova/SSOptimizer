# 渲染并行编码演进记录与现行架构（冻结提取 + 确定性槽位提交）

> **当前状态（v0.9.3）：已交付并稳定运行，已由早期「活对象分段录制」彻底转型为「主线程冻结提取 + Stride 并行纯编码 + 逻辑槽位按序提交」** · 2026-12-30
>
> 本文档原为 2026-08 渲染并行化规划跟踪记录。下文保留原始背景与决策脉络，并完整同步 `v0.9.3` 源码中最终交付的并行编码架构、回放端与字体重做兑现情况，以及历史偶发撕裂问题的根治结果。

## 1. 历史背景与早期决策演进

2026-08 性能采样（主线程 render 占比约 42%、渲染线程回放占用约 63.8%）确认了三项关键方向：

1. **严格保留模组回调顺序**：第三方模组渲染回调必须在主线程按原版顺序执行，并行区间不得跨越未知回调边界。
2. **分阶段解决录制与回放瓶颈**：先降低主线程绘制编码耗时，再同步推进回放端批处理与上传优化。
3. **重做字体渲染**：后续版本彻底脱离旧 immediate / 显示列表字体路径，引入现代动态图集管线。

### 早期「活对象分段录制」路线的试水与彻底下线

2026-08 规划初稿曾设想让多个工作线程各自持有独立 `RecordingContext` / `VertexStream` 并直接并发调用 `Ship`、`Missile`、`BallisticProjectile` 等活游戏对象的 `render()` 方法（即曾经短期存在过的 `ParallelShipSliceCoordinator` 与 `SecondarySliceRecorder` 方案），并在遇到冲突时丢弃切片回主线程重录。

在后续审查与实机验证中，该路线暴露出无法根治的语义缺陷：

- 游戏对象与模组扩展的 `render()` 并非纯只读函数，可能写入实体字段、触发一次性回调或修改共享缓存；
- 切片冲突时丢弃已录制的 GL 命令无法撤销已经发生的 Java 副作用，回主线程重录会造成副作用重复执行或跨串行回调乱序。

因此，项目在 **0.7.0 审查修订中彻底下线并删除了 `ParallelShipSliceCoordinator` 与 `SecondarySliceRecorder` 全链路**，转向数据驱动的「冻结提取 + Stride 并行纯编码」模型。

## 2. 现行并行编码架构（v0.9.3）

### 2.1 Flare2D 并行编排原语（`:modules:common:flare2d`）

在 `modules/common/flare2d/src/main/java/github/kasuminova/flare2d/parallel/` 下提供四项零游戏依赖的基础原语：

- [SlotState](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/parallel/SlotState.java)：明确区分每个逻辑槽位的状态（未完成、已就绪、空段、失败、取消）。
- [CommandEncoderPool](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/parallel/CommandEncoderPool.java)：为工作线程提供独占 `CommandEncoder` 与堆内 CPU 数据页复用池，支持 `acquire()`、`sealToPool(...)` 与异常路径的 `releaseUnused(...)`，回放消费完毕后自动归还数据页。
- [OrderedSlotBatch](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/parallel/OrderedSlotBatch.java) 与 [FrozenFramePlan](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/parallel/FrozenFramePlan.java)：按逻辑遍历位置预留确定性槽位，汇总并发完成的只读 `CommandSegment` 并严格按槽位索引顺序发布。

### 2.2 战斗图层跨层强屏障调度器（`:modules:features:sso-render`）

[ModernEntityRenderDispatcher](../../modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/entity/ModernEntityRenderDispatcher.java) 是现行战斗主渲染的并行调度中枢（配置开关为 `SsoConfigSchema.RENDER_MODERN_ENTITY_PARALLEL`，取代旧构想的 `-Dssoptimizer.render.parallel`）：

1. **强屏障切分**：在主线程按 `CombatEngineLayers` 顺序扫描实体，遇到第三方插件、`CustomCombatEntity`、全局 `ShipRenderListener` 或跨层系统渲染器时作为强屏障切分，绝不跨越回调边界重排。
2. **主线程冻结提取 + 重叠并行编码**：在安全区间内，主线程先提取实体的只读几何、变换、颜色、状态与纹理句柄，再借助 Stride 工作池（`SharedFrameWorkers` 的 `JobScheduler.executeWithCallerWork`）将工作线程的纯 CPU 顶点编码与主线程上的安全串行实体绘制重叠执行，兼顾多核吞吐与低调度延迟。
3. **现行覆盖的并行/冻结编码链路**：
   - 现代战斗实体：`ShipModernEncoder`、`WeaponModernEncoder`（配合 `WeaponStencilWavePlanner`）、`BallisticProjectileEncoder`、`EmpArcModernEncoder` 以及导弹、等离子弹、小行星等现代编码器；
   - 粒子与特效：`ParticleParallelCoordinator`（粒子环缓冲并行编码）、战斗尾迹（`ContrailBatchHelper` 族）与舰船引擎尾焰（`EngineNativeExecutor.encodeBatchInto`）；
   - 内置 SSOMod：`:mods:sso-graphicslib` 的 MRT 与光照切片编码、`:mods:sso-magiclib` 的拖尾批编码同样遵循冻结数据后经 Flare2D 编码提交。
4. **安全回退与零副作用重入**：工作线程只读取冻结快照并写入独占堆内 CPU 数据页，不触碰任何游戏活对象，也不阻塞等待渲染线程或并发写 GPU 映射内存；主线程严格按原始槽位顺序调用 `BridgeSupport.submitCommandSegment` 交接只读段引用，无展平拷贝。

## 3. 原「阶段 3 顺延项」的现行兑现状态

2026-08 文档列为顺延的两项大型工作均已在 `v0.9.3` 中完成：

1. **回放侧与显存上传优化**：
   - Flare2D 上线三级回放后端（Tier 1 现代 GL 3.3+、Tier 2A 标准 2D 兼容加速、Tier 2B GL 2.1 自定义着色器回退），配合 4 槽多纹理着色器与 Alpha / Additive 预乘归并合批、动态模板参考值，显著压低回放端绘制调用次数；
   - `ModernSpriteBackend` 提供 `INSTANCED` / `QUAD_MULTI` / `VBO` 三模式与 2D 仿射矩阵折叠；
   - 在非持久流缓冲模式下，`FlareGlHostImpl` 与 `ModernSpriteBackend` 均实现 Deferred Upload 延迟合并上传，将多个小批次合并为单次 `glMapBufferRange(GL_MAP_UNSYNCHRONIZED_BIT)` 写入。
2. **字体渲染重做**：
   - 已独立建立 `:modules:features:sso-font` 模块（TTF 动态字形图集与文本排版），经由 `FontDraw` 直接向 Flare2D 提交现代绘制命令，彻底摆脱旧显示列表与逐字 immediate 路径，且不再依赖 `sso-render`。

## 4. 历史已知问题追踪：「极度偶发画面撕裂」已根治

2026-08 记录的「一帧画面上下两半混入相邻两帧内容」的偶发撕裂问题，经后续排查确认为三处帧边界与呈递竞态叠加所致，并已在 P5 与 0.8～0.9 演进中全部根治：

1. **续跑期间原帧提前回池**：早期 `RenderQueueImpl` 在挂起续跑时仍让原帧完成并回池，可能导致主线程复用尚未执行完毕的缓冲。P5 重构 `ContinuationTask` 独立接管未消费条目列表、双层段游标与完成凭证，原帧安全归还 `FramePool`，彻底消除跨帧缓冲覆写。
2. **持久环形缓冲 Fence 等待保护**：`StreamingRingBufferImpl` 现严格区分 `GL_WAIT_FAILED` 与等待超时，超时后绝不覆写 GPU 仍在读取的区间，而是废弃旧持久缓冲并切换到新的可变动态 VBO。
3. **窗口最小化与恢复呈递竞态**：在 Windows 平台新增 `DisplayPresentationGuard` 与 `NativeWindowState`，窗口最小化期间跳过 `SwapBuffers`，恢复时跳过过渡帧、重绑上下文表面并连续 4 帧串行同步，消除与 DWM / SwapChain 重建交错引起的撕裂或黑屏。

相关算法单元测试位于 `:modules:common:flare2d` 的 `FrozenFramePlanTest`、`CommandEncoderPoolTest`，以及 `:modules:features:sso-render` 的 `ModernEntityPlanAndPrngTest`、`WeaponStencilWavePlannerTest`、`ParticleRingBufferParallelTest`。
