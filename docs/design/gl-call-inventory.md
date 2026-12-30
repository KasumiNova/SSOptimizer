# GL 调用盘点：早期 Bridge 调研与现行覆盖现状

> **文档性质与当前状态（v0.9.3）：早期调研基线保留，现行架构已实现全量镜像与 Flare2D 统一绘制** · 2026-12-30
>
> 本文档最初用于首轮渲染线程分离切入点调研（承接 [render-logic-separation-entrypoints.md](render-logic-separation-entrypoints.md)），记录游戏本体、早期 SSOptimizer 与外部模组回归样本（GraphicsLib、BoxUtil）的 OpenGL 调用分布。下表保留原始盘点数据，并在各节同步标注 `v0.9.3` 源码中的最终实现状态。
>
> 运行时严格依据 OpenGL 调用语义与上下文状态处理所有类，禁止按第三方模组 ID、包名或白名单特判；GraphicsLib 与 BoxUtil 仅作为调用覆盖面的外部回归样本。

## 1. 游戏本体：纯固定管线

原始调查结论：游戏本体零着色器、零 GL15/GL30 核心调用，全部渲染走 GL11 固定管线配合少量扩展。

| 调用面 | 盘点规模与位置 | 现行架构处理方式（v0.9.3） |
| --- | --- | --- |
| GL11 immediate 顶点流 | `glVertex2f` ×1252、`glBegin` / `glEnd` ×527、`glTexCoord2f` ×476、`glColor4ub` 等 | 由 `flare2d-glbridge` 的 `GL11` 录制进紧凑 `VertexStream`；Sprite 路径由 `SpriteStreamEmitter` + `ModernSpriteBackend`（`INSTANCED` / `QUAD_MULTI` / `VBO` 三模式）现代合批；其余即时模式由 `VertexArrayBatch` 与 `ImmediateVertexSink` 保序回放 |
| GL11 状态与矩阵 | `glEnable` ×359、`glPush` / `PopMatrix` ×396、`glBlendFunc` ×308、`glOrtho` / `glViewport` / `glClear` 等 | 录制侧由 `SimulatedGlState` + `StateDedup`（shadow-state 跨命令去重）与 `VertexStream` 流内矩阵/状态指令处理；回放侧由 Flare2D `GlStateTracker` 统一做最小差分提交，`ModernSpriteBackend` 额外对 2D 仿射矩阵做 CPU 折叠 |
| GL14 `glBlendEquation` | ×18 | 由手写 `mirror.GL14` 与 `GenerateGlBridgeTask` 完整覆盖并接入 `GlStateTracker` |
| `ARBVertexBufferObject` 5 件套 | `com.fs.graphics.SpriteBatch` | 由手写 `mirror.ARBVertexBufferObject` + `BufferMapEmulator` 覆盖；游戏主体 Sprite 绘制同时已被现代管线接管 |
| `EXTFramebufferObject` | `com.fs.graphics.FrameBufferObject` | 由手写 `mirror.EXTFramebufferObject`（连同 `ARBFramebufferObject` / `GL30` 三路径）同步跟踪读写 FBO 状态 |
| `Display` 全生命周期 | `create` / `update` / `isCloseRequested` / 尺寸与刷新率查询 | 由手写 `mirror.Display` 接管上下文创建、帧交换、背压同步、高精度帧步调与 `DisplayPresentationGuard` 最小化恢复保护 |
| Display List 5 方法 | `GLListManager` / `BitmapFontRenderer` 等路径 | 已完整支持：`DisplayListEffectTracker` 追踪显示列表副作用，`RenderExecutionState` 维护编译窗口，`RetainedListManager` / `RetainedStreamCache` 处理静态列表留存 |

## 2. SSOptimizer 自身模块（历史盘点 vs v0.9.3 现状）

早期调研时 SSOptimizer 自身仍存在 `DynamicVbo`、各渲染助手的 GL11/GL14/GL15/GL30 直调以及 `RadarCompositeCache` 的 `EXTFramebufferObject` 调用。在 `v0.9.3` 架构中，这一状况已彻底改变：

| 历史位置 | 早期调研记录 | v0.9.3 现行实现 |
| --- | --- | --- |
| `DynamicVbo` 与各 C++ / Java 渲染助手 | 直接调用 GL11 / GL14 / GL15 / GL30 环形 VBO | 已全面移除旧 `DynamicVbo` 与 C++ 绘制辅助层；统一迁入 Flare2D `StreamingRingBuffer`（持久映射 + 非持久动态 VBO 与延迟合并上传）、`Standard2DPipelines` 与 `CommandEncoder` / `CommandSegment` |
| `RadarCompositeCache` | 直接调用 `EXTFramebufferObject` | 已迁入 Flare2D `RenderTarget` 与 `FlareDevice` 声明式离屏渲染，零直接 LWJGL 调用 |
| `:modules:features:sso-render` 整体 | 混用直接 GL 与桥接录制 | 由构建期 `auditGlCalls` 硬门禁禁止直接引用 `org/lwjgl/opengl/` 与 `mirror/`；仅保留 `ShipMaskMeshCache` 用于纯 CPU 的 GLU 凹多边形一次性剖分（零 OpenGL GPU 调用） |
| `FramebufferCapture` / `DebugFrameCapture` | 基准截图调用 `glReadPixels` | 位于 `:modules:features:sso-automation`（作为白名单内的 `native-interop`），通过 `Display.update` 渲染线程回调在渲染线程直接完成像素读回与帧状态采集 |
| 字体与存读档界面 | 原先走 GL11 固定管线或显示列表 | `sso-font` 已重做为 TTF 动态字形图集 + Flare2D 现代绘制（`FontDraw`）；`sso-save` 进度覆盖层同样经 Flare2D 提交，两模块均不再依赖 `sso-render` |

## 3. 外部回归样本：GraphicsLib 与 BoxUtil

### 3.1 GraphicsLib

| 调用面 | 盘点规模 | 现行架构处理方式（v0.9.3） |
| --- | --- | --- |
| GL11 常规固定管线 | 常规绘制与状态 | 由 `flare2d-glbridge` 镜像录制与 `ModernSpriteBackend` / `ReplaySession` 协同回放 |
| GL13 `glActiveTexture` | ×17 | 由手写 `mirror.GL13` 追踪活动纹理单元并同步 `SimulatedGlState`、`StateDedup` 与 `GlStateTracker` |
| GL20 着色器全族 | `glUseProgram` / `glUniform*` / `glGetUniformLocation` / 编译链接回读 | 已全量覆盖；`UniformLookup` 在渲染线程执行并缓存 Uniform 位置查询，减少运行期阻塞 |
| FBO 三路径 | `GL30` / `ARBFramebufferObject` / `EXTFramebufferObject` | 三条路径全部由手写镜像子类完整覆写并统一同步到 `GlStateTracker` |
| 内置 SSOMod 专项加速 | MRT、光照、泛光与后处理 | 仓库内置 `:mods:sso-graphicslib` 通过 `SsoModContext.findService(FlareDevice.class)` 接入 Flare2D 声明式 `RenderPass` 与批量提交，大幅削减逐实体固定管线往返 |

### 3.2 BoxUtil（辅助共享上下文与真实 GPU Fence）

BoxUtil 的调用面横跨 GL11～GL44 高端特性（VAO、`glMapBufferRange`、Compute Shader、`glMemoryBarrier`、`glBufferStorage`、实例化、NV/ARB Bindless Texture、GL32 `glFenceSync` / `glWaitSync` / `glDeleteSync`），并在初始化期创建多个 `SharedDrawable` 后台线程，以 Java 同步原语配合 GPU `GLSync` fence 协调数据可见性。

现行 `flare2d-glbridge` 对这类共享上下文模组的通用处理方式如下：

- **真实共享上下文与 aux 原生线程**：[SharedDrawable](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/mirror/SharedDrawable.java) 创建真实共享 GL 上下文，在 `makeCurrent()` 成功后将该线程标记为 `auxNative` 线程；此后该线程上的桥接 GL 调用直接内联执行真实 GL，不混入主线程录制队列，并通过 `AUX_SUBMISSION_EPOCH` 通知主录制线程刷新受影响的状态缓存。
- **Windows Intel 驱动互斥保护**：当 `GlDriverProfile.requireSharedContextLock()` 为 `true` 时，在主渲染线程任务边界与 aux 原生调用之间加 `executionLock` 互斥，避免并发进入 Windows Intel OpenGL ICD 触发显存或表面损坏。
- **真实双层 Fence 同步**：`SignalFenceCommand` 在渲染队列序列点创建真实 GL sync 并附着到 `FrameFence`，`WaitFenceCommand` 放行后追加真实 `glWaitSync` 建立跨上下文 GPU 序；`GL32` / `ARBSync` 完整支持零超时轮询、`GL_SYNC_STATUS` 查询以及 `NativeSyncOpsImpl`（`native-render` glad 直调）加速。

## 4. 覆盖面结论与 Getter 处理现状

早期文档将 GL20、GL30+、Display List 与低频 Getter 划为「可推迟项」；截至 `v0.9.3`，**`GenerateGlBridgeTask` 已在构建期一次性全量镜像游戏 `lwjgl.jar` 内的全部 OpenGL 调用类（208 个生成源码类 + 6 个基础设施手写类，共 214 个类写入 `META-INF/ssoptimizer-gl-mirrors.list`）**，不再存在按版本分批推迟的覆盖缺口。

| Getter 类别 | 实际用途 | 现行处理策略（v0.9.3） |
| --- | --- | --- |
| `glGetString`（`GL_VERSION` / `GL_VENDOR` / `GL_RENDERER` / `GL_EXTENSIONS`） | 启动期与驱动能力探测 | 渲染线程初始化上下文后通过 `GlStateSnapshot` 与 `GlDriverProfile` 一次性采集缓存，主线程直接读缓存 |
| `glGetInteger` / `glGetFloat` / `glGetBoolean` / `glGetDouble` / `glGetInteger64` | 能力常量、矩阵、绑定状态、裁剪与视口查询 | 常用 pname 与绑定态由 `SimulatedGlState` 直接回答（零队列阻塞）；未覆盖 pname 走阻塞通道并经 `GetBufferFill` 绕过 LWJGL 2 固定下限 16 的缓冲长度检查，同时由 `StallDetector` 统计阻塞热点并限频告警 |
| `glReadPixels` | 帧捕获截图与个别读回逻辑 | 阻塞等待前置命令完成后读取，或直接放在渲染线程帧尾回调执行 |
| 着色器编译与链接回读（`glGetShader*` / `glGetProgram*` / `InfoLog`） | 加载期着色器编译校验 | 阻塞通道等待编译完成；`glGetUniformLocation*` 由 `UniformLookup` 缓存以消除运行期重复查询 |
| `glGetError` | 模组健康校验与调试诊断 | 阻塞读取（`Util.checkGLError` 同样经桥接镜像转发）；渲染队列另提供可选 `GlErrorProbe` 诊断探针 |
