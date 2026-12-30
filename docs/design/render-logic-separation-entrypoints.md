# 渲染与逻辑线程分离：切入点调研与现行架构对照

> **文档性质与当前状态（v0.9.3）：第二轮切入点调研记录保留，现行分离架构已常驻启用并独立为 `:modules:common:flare2d-glbridge`** · 2026-12-30
>
> 本文档承接首轮可行性调研（[render-logic-separation-feasibility.md](render-logic-separation-feasibility.md)），记录早期参考 **starsector-render（Fast Rendering, FR v0.8.4）** 确立「主线程录制、独立渲染线程执行 GL」路线的核心思路，并逐项对照 `v0.9.3` 现行实现（已取消早期 `NanoForge`、`Direct` 双轨变体与旧 C++ JNI 批量绘制方案）。

## 1. 核心认知转折：从「双线程并行」转向「GL 执行迁移」

与把 `advance` 和 `render` 拆成两个并行线程不同，「GL 执行迁移」模型具备清晰的单线程游戏状态边界：

- **主线程**：保持游戏原版主循环不变（`advance`、实体增删、输入处理、第三方回调与原版 `render` 遍历全部留在主线程），唯一变化是所有 LWJGL OpenGL 调用被改写为命令录制，自有现代渲染路径则通过冻结提取和 `CommandEncoder` 提交只读 `CommandSegment`。
- **独立渲染线程（`SSOptimizer-Render`）**：唯一持有主 OpenGL 上下文的线程，负责顺序回放帧内异构条目（`GlCommand` 与复合 `CommandSegment`）以及执行 `Display.create` / `Display.update`；主线程从头到尾不持有 GL 上下文。
- **帧间同步**：双缓冲命令帧配合 `swapFramesAndSync`，提交第 N 帧后只等待第 N-1 帧的完成凭证，形成稳定的一帧流水线重叠。

由此，首轮调研发现的 5 项硬阻塞全部不触发：游戏实体状态读写依然单线程执行，渲染线程只读取快照后的字节流与不可变 CPU 数据页。

## 2. 参考机制与 v0.9.3 现行实现对照

| 机制维度 | 早期 FR 参考机制 | v0.9.3 现行实现（`flare2d` + `flare2d-glbridge` + `sso-core`） |
| --- | --- | --- |
| GL 调用接管 | javaagent 常量池改写（两套改写表） | 由 Standalone 宿主 RFB/LaunchWrapper 变换链中的 [RenderThreadRedirectTransformer](../../modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/asm/render/RenderThreadRedirectTransformer.java) 与 [RenderThreadRedirector](../../modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/asm/render/RenderThreadRedirector.java) 完成；禁止常规 `-javaagent:`；镜像类由 `GenerateGlBridgeTask` 在构建期全量生成到 `:modules:common:flare2d-glbridge` 并通过 `META-INF/ssoptimizer-gl-mirrors.list` 索引 |
| 命令队列与续跑 | `Executor/Frame/Pool` 双缓冲与 `swapFramesAndSync` | 位于 `:modules:common:flare2d-glbridge` 的 `queue/` 包：`RenderQueueImpl`、`RenderFrame`（支持有序异构条目与双层游标）、`FramePool`、`ContinuationTask`（挂起时独立接管未消费段游标与释放权，原帧安全回池） |
| Immediate 模式与现代绘制 | `VertexInterceptor` CPU 变换后转 `glDrawArrays` | 游戏本体、粒子、引擎、尾迹、护盾、字体与 SSOMod 全面迁入 Flare2D 声明式管线（`CommandEncoder` / `CommandSegment`、`Standard2DPipelines`、Tier 1 / 2A / 2B 三级回放后端）；桥接层对第三方与遗留 Sprite 流由 `SpriteStreamEmitter` + `ModernSpriteBackend`（`INSTANCED` / `QUAD_MULTI` / `VBO` 三模式）加速，通用即时模式由 `VertexArrayBatch` 与 `ImmediateVertexSink` 保序回放 |
| 矩阵与状态去重 | `TransformManager + MatrixStack` | 录制侧采用 `VertexStream` 流内矩阵与状态指令 + `StateDedup`（已升级为 shadow-state 跨命令去重）；`ModernSpriteBackend` 通过 `SpriteMatrixStack` 折叠 2D 仿射变换；回放侧由 Flare2D `GlStateTracker` 作为唯一双域状态事实源 |
| GL Getter 仿真 | 主线程 `AttribTracker` 等仿真，未知 pname 阻塞取回 | `SimulatedGlState` + `GlStateSnapshot` 缓存常用绑定与能力常量；未覆盖的固定下限 16 缓冲查询经 `GetBufferFill` 防护，阻塞热点由 `StallDetector` 统计 |
| 对象 ID 预取 | `ResourceGenerator` 预生成缓冲 ID | `GlIdStash` 覆盖 6 类对象（Buffer、Texture、VAO、FBO、RBO、Sampler），低水位批量向渲染线程预取，主线程无阻塞弹出 |
| Buffer 参数快照 | `BufferPool` 2 的幂分级池 | `sso-util` 的 `BufferSnapshotPool` 统一建立在 `DirectBufferPool` 之上，经 `DirectBufferLease` 确定性释放原生内存，并受 `auditDirectBuffers` 硬门禁校验 |
| 显示列表 | `ListManager` 命令帧重放 | `DisplayListEffectTracker` 精确记录显示列表状态副作用，`RenderExecutionState` 维护编译窗口，`RetainedListManager` / `RetainedStreamCache` 处理静态列表留存 |
| 阻塞告警策略 | `StallDetector` 触发直接崩溃 | `StallDetector` 保留滑动窗口检测，但仅输出限频 `WARN` 与调用点/pname 统计辅助定位（`RenderQueueImpl` 固定不因第三方模组同步查询崩溃，早期 `stallPolicy=crash` 构想已废弃） |
| 帧尾步调与呈递保护 | sleep + 自旋微秒级同步 | 由高精度帧步调器（内核纳秒级休眠）配合 `Display.update` 与 `DisplayPresentationGuard`（最小化跳过 + 恢复后重绑与 4 帧同步）稳定控制呈递 |

## 3. 模组兼容性问题与现行通用解法

所有进入变换链的游戏类与模组类一律遵循同一套 GL 镜像与上下文规则，禁止针对第三方模组编写白名单或特化分支；GraphicsLib、LazyLib 与 BoxUtil 仅作为外部回归验证样本。

1. **模组自建共享上下文线程（如 `SharedDrawable` + `GLSync`）**：早期曾尝试把 `SharedDrawable` 折叠为伪登记对象，但实机暴露双命令流交错污染纹理状态的问题。现行 [SharedDrawable](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/mirror/SharedDrawable.java) 创建真实共享 OpenGL 上下文，并将 `makeCurrent()` 成功的线程标记为 aux 原生线程（直接内联执行真实 GL），通过 `AUX_SUBMISSION_EPOCH` 失效主录制线程的受影响状态；`GL32` / `ARBSync` 使用双层 `FrameFence` + 真实 `glFenceSync` / `glWaitSync`（支持零超时轮询、`GL_SYNC_STATUS` 与 `NativeSyncOpsImpl` glad 加速）；在 Windows Intel 驱动上通过 `GlDriverProfile.requireSharedContextLock()` 对主渲染线程与 aux 线程加互斥保护。显示模式切换重建主上下文后，旧共享上下文按 OpenGL 规范失效，调用方须重新创建。
2. **模组每帧查询 GL 状态**：依靠 `SimulatedGlState` 扩大高频只读状态与绑定查询的本地命中率，并由 `UniformLookup` 缓存 `glGetUniformLocation*`，将阻塞回读压至极低频率。
3. **VBO 与缓冲映射**：现行架构不再使用旧 `DynamicVBO` 体系，也不欺骗原版隐藏扩展，而是由 Flare2D `StreamingRingBuffer` 统一管理现代流缓冲，桥接层由 `BufferMapEmulator` 与 `RealMappingRegistry` 维护遗留与外部映射语义。
4. **绕开 LWJGL 静态入口的原生调用**：若第三方模组通过反射或自绑原生库绕开 LWJGL 静态方法，任何字节码重定向方案均无法截获，声明为不支持范围。

## 4. 切入点四步计划的完成情况与后续演进

早期文档规划的四步切入路线已全部完成并超越初版目标：

1. **GL 调用全量覆盖与桥接骨架**：已完成并升级为构建期 `GenerateGlBridgeTask` 自动生成 208 个镜像源码类（索引 214 个镜像类），独立封装为 `:modules:common:flare2d-glbridge`。
2. **ASM 重定向与延迟上下文创建**：已由 `RenderThreadRedirectTransformer` / `RenderThreadRedirector` 与 `mirror.Display` 完成，渲染线程分离已成为项目常驻底层能力，不再维护旧 Direct 双轨变体。
3. **录制侧状态仿真、去重与顶点流**：`SimulatedGlState`、`StateDedup`（shadow-state 跨命令去重）、`GlIdStash` 与四级 `VertexStreamBufferPool`（含 L2 SPSC 返还队列）均已上线运行。
4. **既有优化资产迁移与后续并行路线**：早期设想的「保留旧 C++ JNI 批量绘制并仅改为渲染线程调用」已被更彻底的 Flare2D 现代渲染架构取代；`sso-render`、`sso-font`、`sso-save`、`sso-loading` 以及 `sso-graphicslib` / `sso-magiclib` 均已迁入 Flare2D 管线（`sso-render` 经 `auditGlCalls` 保证零直接 LWJGL 调用）。后续并行演进也未走高风险的活对象双缓冲路线，而是以「主线程冻结提取 -> Stride 并行纯编码 -> 按逻辑槽位顺序提交 `CommandSegment`」（`flare2d.parallel` + `ModernEntityRenderDispatcher`）完成交付。
