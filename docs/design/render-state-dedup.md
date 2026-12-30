# 录制侧状态命令去重（render-state-dedup）

> **当前状态（v0.9.3）：已迁入 `:modules:common:flare2d-glbridge`，并由初版「单槽相邻去重」升级为「Shadow-State 跨命令去重 + 单槽相邻去重回退 + 按影响掩码局部失效」** · 2026-12-30
>
> 本文档说明录制侧 [StateDedup](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/StateDedup.java) 的无副作用边界、shadow-state 跨命令去重算法、与 `VertexStream` 流内指令和 Flare2D `CommandSegment` 的协同机制，以及运行期配置与测试覆盖。

## 1. 背景与目标

在渲染线程分离架构下，游戏本体与第三方模组的固定管线录制路径中存在大量重复的状态设置调用（例如 `glBindTexture`、`glEnable` / `glDisable`、`glBlendFunc`、`glColorMask`、`glStencilFunc`、`glAlphaFunc` 等）。录制侧去重的目标是：在确保与真实 OpenGL 状态严格一致的前提下，在主录制线程直接跳过冗余状态命令，减少入队对象与顶点流体积，减轻队列与回放端负担；同时，回放端由 Flare2D `GlStateTracker` 作为 Modern / Legacy 双域唯一状态事实源，在真正向驱动提交时再做一次最小差分过滤。

## 2. 无副作用边界与旁路审计（v0.9.3）

去重成立的前提是：跳过一条状态命令时，渲染线程执行到该位置时的真实 GL 状态必须等于该命令的目标值。现行架构下的各执行路径审计结论如下：

### 2.1 纯录制与受控交接路径

- **主录制线程的游戏与第三方模组 GL 调用**：所有经 Launch 域加载的游戏类、模组类与动态脚本均由 `:modules:common:sso-core` 的 [RenderThreadRedirector](../../modules/common/sso-core/src/main/java/github/kasuminova/ssoptimizer/asm/render/RenderThreadRedirector.java) 改写到 `:modules:common:flare2d-glbridge` 的 `mirror/` 镜像（构建期全量生成 208 个镜像源码类，连同 6 个基础设施手写类共索引 214 个类）。
- **共享上下文 aux 原生线程**：通过 `mirror.SharedDrawable` 创建真实共享 GL 上下文并在 `makeCurrent()` 成功后标记为 `auxNative` 的线程，其 GL 调用直接内联执行真实 GL，与主线程录制流完全隔离；跨线程同步或提交通道通过 `AUX_SUBMISSION_EPOCH` 通知主录制线程失效受影响的状态缓存。
- **Flare2D 现代绘制与内部渲染模块**：早期文档提到的旧 C++ JNI 批量绘制 helper（`ContrailBatchHelper` / `SpriteBatchNative` / `EngineBatchNative` / `BitmapFontRendererHelper`）均已移除。现行 `sso-render`、`sso-font`、`sso-save`、`sso-loading` 及 `sso-graphicslib` / `sso-magiclib` 统一经 Flare2D `CommandEncoder` / `CommandSegment` 或 `ModernSpriteBackend` 提交；提交命令段时通过 `BridgeSupport` 与 `StateDedup.applyStateImpact(int mask)`（配合 `GlDispatch.STATE_IMPACT_*` 位掩码）或 `recordFontTextState` / `recordStreamSpriteState` 精确同步或局部失效录制侧状态，不再无差别清空整份状态表。
- **FBO、`Display` 消息泵与窗口呈递**：
  - `GL30`、`ARBFramebufferObject` 与 `EXTFramebufferObject` 的 `bindFramebuffer*` 均同步追踪 `SimulatedGlState` 的读写 FBO 绑定并按序入队。
  - `Display.update` 在渲染线程按窗口可见性与 `DisplayPresentationGuard` 状态机决定是否交换缓冲（最小化时跳过，恢复后重绑并执行 4 帧串行同步），随后处理窗口消息；独立调用 `Display.processMessages()` 时同样等待渲染线程完成消息泵再返回（Win32 `PeekMessage` 只读取创建窗口所在线程的消息队列，因此必须在持有窗口的渲染线程执行，确保失焦空闲轮询下仍能及时处理重新激活事件）。
- **`GluSupport` / `Util` / `GLContext`**：`GluSupport.enqueueSphereDraw` 整段入队至渲染线程 `GluSphereMeshCache`；`Util` 走阻塞检查通道；`GLContext.getCapabilities` 首次初始化后缓存。

### 2.2 必须失效的旁路边界

| 旁路来源 | 机制说明 | 去重失效处理 |
| --- | --- | --- |
| `glCallList` 显示列表 | 显示列表在渲染线程执行真实 GL，内部可能修改任意状态，且调用时刻消费当前属性 | `glCallList` 作为帧命令插入队列并递增 `commitSeq`（或触发全量影响掩码），打断相邻性与 shadow-state 连续性 |
| `VertexStream` 流内状态与矩阵指令 | 开启 `streamStateOpsEnabled` / `streamMatrixOpsEnabled` 时，高频状态与矩阵指令直接编码进顶点流字节缓冲而非独立帧命令 | 编码流内指令时同步调用 `StateDedup.recordStream*`（包括 `recordStreamSpriteState`、`recordStreamEnable/Disable`、`recordStreamBlendFunc`、`recordStreamBindTexture`、`recordStreamMatrixMode`、`recordStreamStencilFunc/Op`、`recordStreamColorMask`、`recordStreamAlphaFunc`、`recordStreamLineWidth`、`recordStreamHint`），使去重状态与顶点流保持同步 |
| 多缓冲扩展与索引状态修改 | `glBlendFunc*i*`、`glColorMaskIndexedEXT`、`glEnableIndexedEXT`、`glBindTextures`、`glBindTextureUnit` 等 | `GenerateGlBridgeTask` 与手写镜像子类在入队前显式调用 `BridgeSupport.invalidateState*` 使对应分组失效 |
| 未镜像 GL 调用 | 仅当出现不在 214 个镜像类清单内的新调用时才会保留原 owner | 构建期全量镜像配合运行期告警确保正常环境下为 0；属于已知边界 |
| 帧边界（`swap`）与 aux 插队 | 跨帧或有其他生产者向同一 `RenderFrame` 提交命令 | 切换 `RenderFrame` 或 `commitSeq != expectedCommitSeq` 时立即全量 `invalidate()` |

## 3. 去重模型：Shadow-State 跨命令追踪 + 单槽相邻回退

现行 [StateDedup](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/StateDedup.java) 实例归属于每个生产者线程的 `RecordingContext`，以 `RenderFrame.commitSeq()` 作为全局插队检测锚点，支持两层机制：

### 3.1 `commitSeq` 与 `expectedCommitSeq` 连续性判定

- `RenderFrame` 维护单调递增的 `commitSeq`（任何命令或命令段入队均递增）。
- `StateDedup` 记录当前追踪的 `trackedFrame` 与 `expectedCommitSeq`。
- 当主线程提交不会破坏状态表的普通命令时，通过 `onMainCommandSubmitted(frame, seqBefore, seqAfter)` 验证 `seqBefore == expectedCommitSeq` 且 `seqAfter == seqBefore + 1`，验证通过后同步推进 `expectedCommitSeq`（同时清除单槽相邻缓存 `lastType = UNKNOWN`），从而**允许 shadow-state 跨越非冲突绘制命令继续生效**。
- 一旦检测到切换了 `RenderFrame`，或 `frame.commitSeq() != expectedCommitSeq`（说明有 aux 线程并发提交或其他未同步路径插队），立即执行全量 `invalidate()`。

### 3.2 Shadow-State 跨命令去重（默认开启）

当 `BridgeSupport.shadowStateDedupEnabled` 为 `true` 时，对高频核心状态维护轻量级本地影子表，只要目标值与当前已知影子值完全一致即可跳过入队，不要求与上一条命令严格相邻：

- **能力开关位掩码**：追踪 `GL_BLEND`、`GL_DEPTH_TEST`、`GL_ALPHA_TEST`、`GL_SCISSOR_TEST`、`GL_CULL_FACE`、`GL_STENCIL_TEST`、`GL_LIGHTING`、`GL_LINE_SMOOTH` 8 项通用开关，以及 8 个纹理单元（`MAX_TRACKED_TEX_UNITS = 8`）各自独立的 `GL_TEXTURE_2D` 开关（含活动单元未知但稳定时的单槽追踪 `UNIT_UNKNOWN_STABLE`）。
- **2D 纹理绑定表**：追踪 8 个纹理单元的 2D 纹理 ID，配合 `onActiveTexture` 切换当前单元、`onDeleteTexture` 清理被删除纹理对应的缓存槽位；`recordStreamSpriteState` 额外保留槽位 0 并清理可能被多纹理合批触碰的 `TEXTURE1..7` 缓存。
- **混合、模板、颜色掩码与常用标量状态**：追踪 `BlendFunc` / `BlendFuncSeparate`（统一归一化为 `srcRgb / dstRgb / srcAlpha / dstAlpha` 四元组）、`ColorMask`（4 bit 压缩）、`StencilFunc`、`StencilOp`、`AlphaFunc`、`DepthMask`、`MatrixMode`、`LineWidth` 以及动态扩容的 `Hint` 目标表。
- **按位掩码局部失效**：`applyStateImpact(int mask)` 支持按 `STATE_IMPACT_TEXTURE_2D`、`STATE_IMPACT_BLEND`、`STATE_IMPACT_BLEND_FUNC`、`STATE_IMPACT_ACTIVE_TEX_2D`、`STATE_IMPACT_COLOR_MASK`、`STATE_IMPACT_MATRIX_MODE` 精确失效对应字段，仅在 `STATE_IMPACT_ALL` 时清空整表。

### 3.3 单槽相邻去重（回退与补充）

- 对未纳入 shadow-state 的命令类型（如 `glViewport`、`glScissor`、`glClearColor`、`glClearStencil`、`glClearDepth`、`glDepthRange`、`glStencilMask`、`glDepthFunc`、`glCullFace`、`glFrontFace`、`glShadeModel`、`glPointSize`、`glPolygonMode`、`glPixelStorei`），或当 `shadowStateDedupEnabled` 关闭时，回退使用单槽相邻指纹（`lastType` + 4 个 `int` 参数槽 + `lastAdjacentCommitSeq`）。
- 仅当类型与 4 个参数位模式完全相同且 `commitSeq == lastAdjacentCommitSeq` 时跳过。

## 4. 纳入状态类型与运行期标志

`StateDedup` 共定义了 **27 种**状态类型（`TYPE_BIND_TEXTURE` 至 `TYPE_BLEND_FUNC_SEPARATE`）：

`glBindTexture`、`glEnable`、`glDisable`、`glBlendFunc`、`glBlendFuncSeparate`、`glAlphaFunc`、`glShadeModel`、`glLineWidth`、`glPointSize`、`glPolygonMode`、`glHint`、`glDepthMask`、`glDepthFunc`、`glCullFace`、`glFrontFace`、`glColorMask`、`glStencilFunc`、`glStencilOp`、`glStencilMask`、`glScissor`、`glViewport`、`glClearColor`、`glClearStencil`、`glClearDepth`、`glDepthRange`、`glPixelStorei`、`glMatrixMode`。

矩阵变换类（`glPushMatrix` / `glPopMatrix` / `glLoadIdentity` / `glTranslatef` / `glRotatef` / `glScalef` / `glMatrixMode`）在 `BridgeSupport.streamMatrixOpsEnabled = true` 时直接编码为 `VertexStream` 流内矩阵指令，并由 `ModernSpriteBackend` 在渲染线程进一步对 2D 仿射变换执行 CPU 折叠，不再走逐条帧命令去重；`glTranslated` / `glOrtho` / `glLoadMatrix` / `glMultMatrix` 等低频路径保持普通入队。

运行期控制标志位于 [BridgeSupport](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/BridgeSupport.java)（均默认开启，供内部与单元测试切换）：

- `BridgeSupport.stateDedupEnabled = true`
- `BridgeSupport.shadowStateDedupEnabled = true`
- `BridgeSupport.streamMatrixOpsEnabled = true`
- `BridgeSupport.streamStateOpsEnabled = true`

## 5. 测试覆盖

核心状态机与跨命令去重逻辑由 `:modules:common:flare2d-glbridge` 下的算法单元测试覆盖：

- [StateDedupTest](../../modules/common/flare2d-glbridge/src/test/java/github/kasuminova/flare2d/bridge/opengl/state/StateDedupTest.java)：验证相邻相同去重、参数或类型变化不跳过、shadow-state 跨非冲突命令去重、多纹理单元切换与删除失效、流内指令同步、aux 插队触发 `commitSeq` 失配失效以及局部影响掩码失效。
- [StreamMatrixOpsTest](../../modules/common/flare2d-glbridge/src/test/java/github/kasuminova/flare2d/bridge/opengl/batch/StreamMatrixOpsTest.java) 与 [VertexStreamStencilOpsTest](../../modules/common/flare2d-glbridge/src/test/java/github/kasuminova/flare2d/bridge/opengl/batch/VertexStreamStencilOpsTest.java)：验证流内矩阵与模板状态指令的编解码及状态同步语义。
