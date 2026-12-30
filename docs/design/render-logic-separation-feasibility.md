# 渲染与逻辑线程分离可行性结论（首轮调研与现状对照）

> **文档性质与当前状态（v0.9.3）：历史首轮调研结论保留，现行架构已采用「主线程逻辑与录制 + 独立渲染线程回放 + Stride 冻结提取并行编码」常驻方案** · 2026-12-30
>
> 本文档记录项目早期对 Starsector `com.fs.starfarer.*` 反编译源码开展的首轮代码级调查。调查证伪了「把 `advance` 与 `render` 直接拆成双线程并加帧屏障」的朴素设想，明确列出了 5 项代码级硬阻塞；后续架构正是基于这份调查结论，在第二轮调研（见 [render-logic-separation-entrypoints.md](render-logic-separation-entrypoints.md)）中转向了「GL 执行迁往独立渲染线程」，并进一步演进为当前的 Flare2D 与 `flare2d-glbridge` 统一架构（见 [flare2d-render-architecture.md](flare2d-render-architecture.md)）。

## 1. 主循环原始结构（调研证据）

- `AppDriver.begin()`（`AppDriver.java:30-49`）是主线程顺序状态机；原版 `Display` 与 OpenGL 上下文均在主线程创建和绑定（`CombatMain.java:169`）。
- `CombatState.traverse()`（`CombatState.java:552-1535`）每帧按顺序执行：相机数学 -> 渲染段（752-1002：`engine.renderBG` / `engine.render` / UI）-> 输入收集 -> UI advance -> 引擎 advance（1143，`combatStepsPerFrame` 循环）-> 输入处理（1158-1440，直接写引擎状态）-> `glFlush` / `glFinish` / `Display.update` 屏障（1473-1487）-> 帧末实测步长供下一帧使用。
- 尽管渲染画面滞后一帧（绘制上一帧 advance 完的状态），但 render、输入、UI 与 advance 在同一个巨型方法里共享 `targetReticleRenderer`、`arcRenderer` 与 `viewport` 等可变对象，无法直接切分成两个并行推进的线程。

## 2. 直接拆分 `advance` / `render` 双线程的 5 项硬阻塞

### 2.1 render 路径不是只读的

游戏渲染路径普遍对实体和渲染对象做「修改字段 -> 调用 GL -> 恢复字段」的无锁写入，若与 `advance` 并行必然产生数据竞争：

- `Ship.render`（`Ship.java:2923-2935`、`3378`、`3453`、`3512-3514`）直接修改 `visible`、`facing`、`location`、`extraAlphaMult`、`combinedAlphaMult` 及 `sprite` 的尺寸、透明度与角度；
- `ShipDamageDecal.render`（`ShipDamageDecal.java:128-143`）写共享四边形的 alpha 与 color，而 `advance` 同时写 `brightness` / `flicker`（111-126）；
- `NebulaParticle.render`（`NebulaParticle.java:104`）写 `fullyFadedIn`，而 `advance` 同时写 `size`；
- `CombatEngine.renderBG`（`CombatEngine.java:905`、`916`）修改 viewport 后恢复。

### 2.2 advance 路径间接执行 GL 调用

原版 LWJGL 2 的 OpenGL 上下文严格绑定在创建线程上，`advance` 脱离 GL 线程就会立刻报错：

- 新船部署链路：`advanceInner -> executeAdds -> addObjectToEngine -> Ship.init -> SpriteBatch.allocateBuffers`（`SpriteBatch.java:85-98`，调用 `glGenBuffersARB` / `glBufferDataARB`）；
- 残骸清理链路：`advance -> cleanUpShipsInHolo -> Ship.cleanup -> SpriteBatch.destroy`（383-387，调用 `glDeleteBuffersARB`）；
- `GLListManager` 依赖全局静态标志 `buildingList`，不支持跨线程并发编译显示列表。

### 2.3 实体容器并发必然触发 `ConcurrentModificationException`

- `ObjectRepository.getList`（`ObjectRepository.java:63-71`）直接暴露内部 `ArrayList`，无任何同步保护；`executeAdds` / `executeRemoves` 在 `advanceInner` 中每帧最多修改容器 3 次，渲染侧直接迭代同一列表；
- `LayeredRenderer`、`DynamicParticleGroup` 与 `FloatingTextManager` 同样存在「`advance` 修改结构、`render` 遍历迭代」的冲突。

### 2.4 AI 与 advance 触发间接结构性修改

AI 计算本身不调用 GL，但通过引擎 API 触发 `addObject` / `spawnProjectile` / 粒子添加，所有结构性修改都集中在主线程 `advance` 屏障后统一执行（这也是 `sso-combat` 并行 AI 的安全前提）。

### 2.5 `traverse` 内输入处理与渲染共享状态对象

输入处理段直接调用 `engine.setPaused`、`setTargetShip` 等写接口，渲染段又调用 `targetReticleRenderer.addReticle` 等共享渲染器，无法在不重构原版循环的前提下安全隔离。

## 3. 架构演进：现行方案如何绕开并解决上述阻塞（v0.9.3）

首轮调查后，项目没有继续沿用「把整个 `advance` 与 `render` 拆成双线程」的设想，而是通过以下三层设计彻底规避了全部 5 项阻塞：

1. **常驻渲染线程分离（`:modules:common:flare2d-glbridge`）**：游戏主循环（`advance`、实体容器增删、输入处理、第三方回调与原版 `render` 遍历）全部留在主线程执行；所有 OpenGL 调用由 ASM 重定向器 `RenderThreadRedirector` 改写为桥接命令录制，真正的 OpenGL 上下文和绘制执行完全迁往独立的 `SSOptimizer-Render` 渲染线程，双缓冲形成一帧流水线重叠。由于游戏对象读写全部留在主线程，第 2.1、2.3、2.5 节的数据竞争天然不发生。
2. **GL 资源分配与销毁队列化**：`GlIdStash` 为 Buffer、Texture、VAO、FBO、RBO 与 Sampler 六类对象在主线程维护预取 ID 池，创建与删除操作异步提交至渲染线程执行；`DisplayListEffectTracker` 与 `RenderExecutionState` 完整接管显示列表编译窗口，彻底解除了第 2.2 节的阻塞。
3. **数据驱动的冻结提取与 Stride 并行纯编码（`:modules:common:flare2d` + `:modules:features:sso-render`）**：对于粒子（`ParticleParallelCoordinator`）、引擎尾焰、战斗尾迹以及舰船/武器/弹丸/电弧等现代实体（`ModernEntityRenderDispatcher`），不再等待全盘改造原版实体容器为双缓冲，而是由主线程在安全区间内先冻结只读几何、材质与纹理句柄数据，再由 Stride 工作池并行向独占 `CommandEncoder` 写入堆内 CPU 数据页并按逻辑槽位顺序提交只读 `CommandSegment`。

## 4. 历史备选与已封存路线的当前结论

### 4.1 历史远期候选：native 共享内存消费队列（已搁置，不再作为目标路线）

早期曾构想把整条渲染队列改为堆外共享环形内存并由独立 C++ native 线程自旋消费和执行 `swapBuffers`。现行架构下该方向已不再必要：

- 经过 Flare2D 三级回放后端（Tier 1 / Tier 2A / Tier 2B）、4 槽多纹理 + Alpha/Additive 预乘归并合批、`ModernSpriteBackend` 三模式以及非持久 Deferred Upload 延迟合并上传优化后，Java 侧编码与回放开销已显著下降；
- 独立 `native-render` 子模块（`modules/common/flare2d-glbridge/native/`）目前保持极简定位，仅提供 `NativeSyncOpsImpl`（`glad` 同步原语，消除 LWJGL `ThreadLocal` 能力查找）与 `NativeWindowState`（Win32 最小化窗口状态探测），不再把完整渲染循环与第三方模组回调兼容复杂性下放进 C++ 消费线程。

### 4.2 历史封存尝试：纯回放侧将通用 immediate 顶点强行数组化（留存教训与现行方案）

早期曾尝试直接把 `VertexStream.replay` 中的全部逐顶点调用替换为 `glVertexPointer` + `glDrawArrays`，但因 `glCallList` 显示列表交错读取调用时刻的 current color 导致黑屏而回滚。这一教训直接塑造了现行分层处理方案：

- 高频的 Sprite、实体、粒子、尾迹与字体路径已跳过旧 immediate 模式，改为经 `ModernSpriteBackend`（`INSTANCED` / `QUAD_MULTI` / `VBO` 三模式）或 Flare2D `CommandEncoder` / `CommandSegment` 走现代批处理管线；
- 保留给原版与第三方模组的通用 immediate 顶点流由 `VertexArrayBatch` 配合 `GlStateTracker`、`RenderExecutionState` 与 `DisplayListEffectTracker` 精确追踪 current 属性与显示列表副作用；在 Windows Intel 核显兼容上下文下，`GlDriverProfile.avoidClientVertexArrays()` 会自动令批内 `OP_DRAW` 改走 `ImmediateVertexSink` 安全回放，避免驱动顶点步长异常。
