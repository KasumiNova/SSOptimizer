# Flare2D 统一渲染架构与迁移计划

> **状态　已评审，P0～P3 已完成，待启动 P4**　·　2026-12-27　·　源码基线 `b7c802b7`
>
> 适用范围为 SSO 渲染线程分离模式、Flare2D 和仓库内使用它的 SSOMod。下文将基线行为、已确认架构决策与分阶段实施计划分开描述。所有性能收益均以实测为准。

## 1. 架构决策总览

**核心原则：让 Flare2D 统一定义绘制、资源、状态与回放规则，同时保留 SSO 现有的一条物理渲染队列。** RenderBridge 继续为原版与第三方模组解释 LWJGL 调用。现代绘制与 Legacy 操作共享同一条有序执行流，各自采用最合适的数据布局。

**规划范围**：本轮规划完整覆盖 **P0～P6**（从基线盘点、统一绘制提交、消除重复状态与直调，一直推进到无展平命令段交接与数据驱动的多线程指令编码）。**P7（局部 RenderGraph）与 P8（独立 Vulkan 后端）**列为远期备选，因此现代接口只做轻量 GL 隔离（使用框架枚举与强类型句柄，着色器保持 GLSL），不为远期 Vulkan 提前引入重型抽象。

| 编号 | 已确认决策 | 关键约束 |
| --- | --- | --- |
| D1 | Flare2D 管回放与状态，SSO 管物理队列和上下文线程 | 帧中查询、跨线程 `FrameFence`、挂起续跑继续在同一物理队列内推进，不另建第二条渲染线程或队列 |
| D2 | P1～P4 由 Flare2D 提供帧级 `ReplaySession` 与只读 `CommandSegment`，`RenderFrame` 持有有序异构段；P5 再评估是否将 Legacy 载荷合并进 `CommandList` | 整帧共享一个打开中的 `ReplaySession`，不再每片退出都强制调用 `ensureLegacy()`；Bridge 字节流原样交接，避免逐调用包装 |
| D3 | 录制端模拟状态归 Bridge，回放端唯一状态基线与实际绑定归 `GlStateTracker` | 删除 `RenderExecutionState` 中与 `GlStateTracker` 重合的状态字段；遇 `unknown` 且现代绘制必须覆写时，先按需单字段 `glGet` 一次建立权威基线，绝不把 `0`/`false` 当作通用恢复值 |
| D4 | 编码器写线程独占 CPU 数据页消除二次拷贝；普通绘制由回放期统一分槽合批，专项多纹理/索引绘制按显式绑定表直接上传 | 淘汰业务层重复分槽器；普通单纹理绘制支持跨切片合批并在写入 GPU 映射环缓冲时顺手填槽位；Engine、MRT、Trail 等按显式绑定表提交不做重分槽 |
| D5 | 拆分 `FlareDevice` 公开权限与受限宿主接口 | 公开给业务层与 SSOMod 的 `FlareDevice` 仅暴露能力快照、管线/资源管理、`CommandEncoder` 和显式 `NativeInterop`；`GlBackend`、`GlStateTracker`、`ReplaySession` 收进受限宿主接口 |
| D6 | P6 采用渐进式、数据驱动的多线程编码 | 先把粒子、引擎、尾迹、弹丸、导弹、MRT 等迁入“主线程冻结提取 -> Stride 纯编码 -> 槽位按序发布”；`Ship.render()` 在 P5 后按 JFR 热点再决定拆分子项提取或移除活对象并行 |
| D7 | 明确区分 GPU fence 等待失败与超时；构建期字节码审计门禁常驻 `check` | `GL_WAIT_FAILED` 直接报错走帧失败通道；超时重试至上限后记录 ERROR、废弃当前持久环缓冲并切到 orphan 流缓冲，绝不覆写旧区间；`auditGlCalls` 禁止白名单外任何新增 LWJGL 直接调用 |

## 2. 基线现状与 P0 盘点结果

下表链接指向仓库当前文件（基线 `b7c802b7`）。

### 2.1 核心模块现状与痛点

| 基线入口 | 目前的职责 | 迁移时必须处理的细节 |
| --- | --- | --- |
| [FlareDevice](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/FlareDevice.java)、[FlareDeviceImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/FlareDeviceImpl.java#L315) | 注册管线、管理上下文纪元、上传实例并回放合批 | 仓库内尚无生产路径经由 `execute(CommandList)` 提交；公开接口直接暴露 `backend()`、`stateTracker()`、`streamingBuffer()`；每次 `executeAll` 退出都强制恢复 Legacy，切断跨片合批 |
| [CommandListImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/command/CommandListImpl.java#L66)、[FlareDeviceImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/FlareDeviceImpl.java#L248) | 数组分列存储实例绘制和 `Runnable`，录制与回放暂存各复制一次 | 现有提交路径会引发两次以上 `arraycopy`，必须改为编码器原地写入可复用 CPU 数据页并一次拷贝到 GPU 环缓冲 |
| [ModernSpriteBackend](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/sprite/ModernSpriteBackend.java#L482)、[EngineNativeExecutor](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/draw/EngineNativeExecutor.java#L527) | 自行准备管线、控制上传、绑定与绘制 | Sprite 会话结束时必须保留最后逻辑纹理、混合参数和当前颜色；Engine 使用索引绘制且直接写持久映射缓冲 |
| [RenderExecutionState](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/RenderExecutionState.java#L882)、[GlStateTrackerImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/state/GlStateTrackerImpl.java#L423) | 前者维护并双写大量 GL 字段，后者跟踪双域差异 | 存在大面积重复字段与双写；`GlStateTrackerImpl.ensureLegacy()` 当前会把 `unknown` 状态重置为 `0`/`false` 并改标为已知 |
| [GL11](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/mirror/GL11.java#L1194)、[VertexBatchCommand](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/batch/VertexBatchCommand.java#L39) | 主录制线程模拟查询，次级切片拒绝部分查询，开放图元与显示列表有专用规则 | 不能在开放图元或显示列表编译窗口内插入状态恢复，不能将查询推迟到帧尾 |
| [RenderThreadExecutorImpl](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/internal/RenderThreadExecutorImpl.java#L39)、[DirectMrtRenderer](../../mods/sso-graphicslib/src/main/java/github/kasuminova/ssoglib/render/direct/DirectMrtRenderer.java#L356) | 提供原生提交通道，专项绘制自行保存并恢复 FBO 与属性栈 | 录制端去重失效、回放端状态跟踪与局部缓存失效三处分散维护，需要统一按原生段声明的实际影响同步 |
| [ParallelShipSliceCoordinator](../../modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/parallel/ParallelShipSliceCoordinator.java#L371)、[SecondarySliceRecorder](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/SecondarySliceRecorder.java#L56) | Stride 线程直接调用 `Ship`/`Missile`/`BallisticProjectile` 活对象 `render()`，失败时丢弃切片回主线程重跑 | 已调用的 Java 对象可能已有副作用，丢弃 GL 命令无法撤销副作用；汇合时 `submitBatch` 会展平复制 `ArrayList<GlCommand>` |
| [RenderQueueImpl](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/queue/RenderQueueImpl.java#L476)、[RenderFrame](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/queue/RenderFrame.java#L47) | 持 `frameLock` 追加命令，负责合并相邻同类命令、挂起续跑与失败丢弃 | `runOrRequeue` 把尾部交给 `ContinuationTask` 后原帧仍会执行 `frame.complete()` 并回池，P5 必须让续跑任务接管未消费段游标与数据页所有权 |
| [StreamingRingBufferImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/memory/StreamingRingBufferImpl.java#L222)、[RenderThreadExecutor](../../modules/api/sso-api/src/main/java/github/kasuminova/ssoptimizer/api/render/RenderThreadExecutor.java) | 段复用依赖 GPU fence，外部纹理有删除前监听与待升级查询 | `waitAndDeleteSync` 在超时或 `GL_WAIT_FAILED` 时仅打告警就继续发放同一区间，存在覆写 GPU 在读内存的风险 |

### 2.2 P0 全仓字节码审计基线（已纳入 `auditGlCalls` 门禁）

通过 `build-logic` 中的 ASM 字节码审计任务（[AuditGlCallsTask.kt](../../build-logic/src/main/kotlin/sso/AuditGlCallsTask.kt)）扫描全部 `:modules:*` 与 `:mods:*` 的主源码编译产物，基线白名单记录在 [gl-call-audit-allowlist.json](../../gradle/gl-call-audit-allowlist.json)。编译期常量内联不计入调用，仅统计字节码中实际访问 `org.lwjgl.opengl.*` 与 `org.lwjgl.util.glu.*` 方法、字段或 `InvokeDynamic` 句柄的顶层类。

- **构建期自动生成镜像**：`207` 个类（来自 `GenerateGlBridgeTask` 产物，由任务按生成目录精确核对，不入白名单，不使用通配符放行）。
- **已登记生效白名单**：`94` 个顶层类，未授权 `0`，过期条目 `0`。

| 分类 | 类数 | 说明 | 目标阶段分布 |
| --- | ---: | --- | --- |
| `gl-backend` | 1 | `Lwjgl3GlBackend`，Flare2D 唯一底层 GL 实现 | `keep`: 1 |
| `window-host` | 2 | `SdlSharedContext`、`SdlWindowBridge`，SDL3 窗口与上下文宿主 | `keep`: 2 |
| `bridge-mirror` | 20 | `bridge/opengl/` 下的手写 LWJGL 镜像子类与 `Display`/`GLContext`/`SharedDrawable`/`Util` | `keep`: 20 |
| `bridge-interpreter` | 14 | 顶点批回放器、同步/映射仿真、`BridgeSupport`、`RenderExecutionState`、`RenderQueueImpl` 错误探针 | `keep`: 12，`P3`: 2（`VertexArrayBatch`、`RenderExecutionState`） |
| `direct-required` | 5 | 非分离 Direct 模式或窗口状态必需入口（`DirectTextEmitter`、`SpriteAtlasMixin`、`InputStateModifierSyncMixin`、`ImeCaretLocator`、`SaveProgressOverlayCoordinator`） | `keep`: 5 |
| `native-interop` | 11 | 显存/能力探测、纹理按需驻留、帧捕获读回、RBO 回收、GLU 辅助 | `keep`: 1（`VramProbe`），`P4`: 10 |
| `legacy-migrate` | 41 | 需迁移至 Flare2D 的业务绘制、状态辅助、纹理上传与专项 SSOMod 渲染器 | `P1`: 3，`P2`: 2，`P4`: 36 |

**同步点与资源归还基线清单**：
- **原生提交入口**：`NativeRenderCommand`（`EngineNativeRenderCommand`、`RenderThreadExecutorImpl`）、`RenderThreadExecutor`（`GlibRuntimeBridge`、`MagicLibRuntimeBridge`、`DirectMrtRenderer`、`DirectLightAndBloomRenderer`、`DirectTrailRenderer`、`LightShaderMixin`）。
- **状态追踪写入点**：`GlStateTracker`、`RenderExecutionState`、`StateDedup`、`SimulatedGlState`。
- **同步与释放点**：`RenderQueue.swapFramesAndSync` / `flushFrameSegment`、`FrameFence`（`SignalFenceCommand`、`WaitFenceCommand`）、`DiscardableGlCommand`（`DrawCommand`、`VertexBatchCommand`、`CampaignArrayDraw`、`ContrailDraw`、`ParticleBatchGl`、`WeaponAtlasTextureUpload`）、`StreamingRingBuffer`、`RenderThreadExecutor.registerTextureDeleteListener` 与 `TextureResidency.isTexturePendingUpgrade`。

### 2.3 P0 双设备性能基线引用

同机对照沿用 0.6.0 已采集的实机标准基准报告（`sb_modded_std` 1000 DP、`1920x1080` 窗口化、`-Xms8g -Xmx8g -XX:+UseZGC`、预热 30s + 采样 275s）：

| 设备 | 报告路径 | 模组数 | SSO 默认（Avg / P50 / 1% Low） | SSO BC7（Avg / P50 / 1% Low） |
| --- | --- | ---: | --- | --- |
| Linux 台式机（Ryzen 9 9950X / RX 7900 XT / Mesa 26.3.1） | [report.md](../../tools/bench/results/bench_20261226_175225/report.md) | 100 | 117.8 / 125.6 / 52.7 FPS | 127.7 / 134.1 / 57.7 FPS |
| Windows 笔记本（i5-12500H / RTX 3060 Laptop / Driver 576.02） | `.dev/bench_20261226_163635/report.md`（本地未入库目录） | 103 | 45.2 / 49.1 / 19.3 FPS | 53.1 / 56.6 / 21.2 FPS |

相关历史设计包括 [并行录制](render-parallel-recording.md)、[状态去重](render-state-dedup.md)、[GL 镜像生成](gl-bridge-full-mirror.md)、[原生命令](native-render-command.md) 和 [持久映射写入](mapped-write-bridge.md)。历史文档中的待办与旧数字不作为当前验收基线。

## 3. 模块边界与一帧的数据流

借鉴 Blaze3D 将场景提取和绘制分开的思路，SSO 额外显式划分命令编码阶段。每个第三方回调都可能修改后续场景，因此提取与编码按区间交替发生。

```text
游戏遍历与窗口生命周期                                      SSO
  ├─ 自有绘制 → 冻结几何、相机、材质数据 → Stride 编码 ┐
  ├─ 第三方回调 → RenderBridge 捕获并解释 LWJGL 调用    ├─ 按逻辑位置交接
  └─ SSOMod → 声明式绘制、传输或受控原生段             ┘
                             ↓
            封口的命令段与控制事件                         Flare2D / SSO
                             ↓
            RenderQueue 交接、背压、唤醒和呈现              SSO
                             ↓
            帧级 ReplaySession 连续回放、合批与状态切换     Flare2D
                             ↓
            GL 上下文线程提交 → GPU 完成后回收区间          GL 后端
```

| 位置 | 拥有的决策 | 边界 |
| --- | --- | --- |
| `:modules:common:flare2d` | 公开设备、受限宿主接口、资源视图、管线、编码器、合批规划、帧级回放会话、GL 后端与 GPU 区间回收 | 保持零游戏依赖，沿用独立 JAR。不得引用 SSO、游戏类、Mixin 或 SSOMod |
| `:modules:features:sso-render` | 游戏顺序、对象分类、冻结提取、Stride 任务分派、Bridge 解释器、物理队列和上下文 | 将游戏对象转换为冻结值或受生命周期管理的引用；通过受限宿主接口驱动 `ReplaySession` |
| `:modules:api:sso-api` 与 `:modules:platform:sso-app` | 前者保留零第三方依赖，后者在 [SharedBootstrap](../../modules/platform/sso-app/src/main/java/github/kasuminova/ssoptimizer/bootstrap/SharedBootstrap.java#L139) 注册服务 | 沿用 `SsoModContext` 获取服务；公开注册 `FlareDevice`，受限宿主接口仅供 `sso-render` 内部使用 |
| `sso-loading`、`sso-font`、`sso-ime`、SSOMod | 资源内容、布局、专项算法、绘制参数 | 正常绘制经 `CommandEncoder` 提交；原生操作走显式声明状态的 `NativeInterop` 入口，不另建渲染队列 |

**接入约束**：保持 [AGENTS.md](../../AGENTS.md) 的单向依赖、Mixin 优先与生成代码规则。GL 镜像入口的变化集中在 [GenerateGlBridgeTask](../../build-logic/src/main/kotlin/sso/GenerateGlBridgeTask.kt)，不手改生成类。核心依据调用语义选择处理方式，不按第三方模组 ID、版本或类名特判。关闭渲染线程分离时维持原版 Direct 模式与已有必需行为，不维护第二套优化执行器。

## 4. 现代绘制接口蓝图

### 4.1 权限分层：公开 `FlareDevice` 与受限 `FlareGlHost`

现代描述层采用轻量 GL 隔离：公开接口使用框架自带枚举与强类型资源句柄，不暴露 `GL11.*` 整数常量与原生 OpenGL 句柄；着色器继续直接采用 GLSL 源码，不提前引入 SPIR-V。

| 接口或数据 | 可见范围 | 核心职责与保证 |
| --- | --- | --- |
| `FlareDevice`（公开） | 业务模块与 SSOMod | 只读能力快照 `capabilities()`、管线注册/注销、纹理/缓冲/Pass 目标管理、`createEncoder()` 申请独占编码器、显式 `NativeInteropDescriptor` 声明入口。不暴露 `GlBackend`、`GlStateTracker`、`ReplaySession` 与 `StreamingRingBuffer` |
| `FlareGlHost`（受限内部接口） | 仅 `sso-render` 队列回放器与 Bridge 解释器 | 持有 `GlBackend`、`GlStateTracker`、`StreamingRingBuffer`、上下文纪元切换 `onContextRecreated()` 与创建/驱动帧级 `ReplaySession` |
| `CommandEncoder` | 录制线程独占 | 提供可复用 CPU 数据页的原地写入区间（消除二次拷贝），编码普通绘制、索引绘制、实例化绘制、显式绑定表绘制、上传/复制/清除/读回以及受控 `NativeInterop` 段；封口后禁止再写，产出只读 `CommandSegment` |
| `CommandSegment` | 只读交接单元 | 携带已封口的命令流、CPU 数据页引用、资源引用代次、可选出口逻辑状态摘要与页归还钩子；封口后线程安全只读，不要求每段退出恢复 GL 状态 |
| `ReplaySession` | 仅渲染线程（每帧一个） | 跨连续 `CommandSegment` 维持当前活跃管线、合并窗口和现代域状态；仅在遇到冲突的 Legacy/原生段、查询或帧尾时刷出挂起批次并按需同步 Legacy 状态 |
| `RenderPass` | `CommandEncoder` 内作用域 | 声明有序颜色附件、深度模板附件、加载与保存行为（Clear / Load / DontCare、Store / DontCare）、视口与裁剪；校验附件尺寸与格式兼容性，跨段不得重复清除需保留的内容 |
| `RenderPipelineDescriptor` | 管线注册时提供 | GLSL 源码、顶点布局、图元拓扑、静态混合/深度/模板/AlphaTest 状态、采样器槽位声明与多纹理重映射策略；设备拥有线程串行注册并发布不可变快照，真实 GL 编译留在上下文线程懒执行 |

每个编码器同一时刻至多有一个开放 `RenderPass`。结束 Pass 关闭附件使用范围，封口命令段结束写入，提交将所有权交给队列，三者均不隐含 GPU 等待。跨切片合批只适用于同一逻辑 Pass 内的连续兼容绘制。

### 4.2 数据页、合批规划与两种提交模式

为彻底消除现有 `CommandListImpl` 与 `FlareDeviceImpl` 之间的多次 `arraycopy`，所有绘制按两种明确模式提交：

1. **自动合批单纹理模式（Sprite、粒子、文字、简单 2D 图元）**：
   - 编码期：调用方从 `CommandEncoder` 申请页内原地写入区间，直接写入打包后的实例/顶点字节，并附带逻辑纹理引用、混合模式与状态摘要；业务层不再维护独立纹理分槽器。
   - 回放期：`ReplaySession` 内的统一合批规划器合并相邻兼容绘制（包括跨切片的同类绘制），在将 CPU 页数据一次性写入 GPU 持久映射环缓冲时顺手写入分配好的纹理槽位索引，避免中间 `stagingBuffer` 拷贝。
   - 合批判定顺序：先检查目标 Pass、顺序、副作用与资源写入冲突（同一纹理原地改写前后不得合并），再比较管线、视口、裁剪、混合、模板、参数与几何布局，最后检查槽位与单批容量上限。严禁对透明绘制跨对象重排。
2. **显式绑定表与索引模式（Engine、GraphicsLib MRT、MagicLib Trail）**：
   - 编码期：调用方原地写入几何或实例数据页，并显式提供纹理绑定表（或 Bindless SSBO 范围）、静态/动态索引缓冲与 `baseVertex` / `baseInstance` 参数。
   - 回放期：`ReplaySession` 不重新分配纹理槽位，直接完成管线准备、状态差分、一次上传与索引/实例化绘制。

**首两条验证路径要消除的重复逻辑**：
- **P1（Sprite + Engine）**：保留上层对图集 UV、矩阵、颜色与 `renderNoBind` 的语义解释，将实例范围、逻辑纹理和出口可见状态（最后绑定纹理、混合参数、当前颜色）交给框架统一执行；合并 `ModernSpriteBackend` 与 `EngineNativeExecutor` 中重复的管线懒编译、VAO 配置、状态追踪和上传逻辑，删除旧分槽器和重复状态写入。
- **P2（GraphicsLib MRT）**：以 `DirectMrtRenderer` 验证 `RenderPass`（3 颜色附件 + 模板 + 逐附件写掩码 + Clear/Load 语义）与显式绑定表/Bindless 提交，删除 `DirectMrtRenderer` 内部手工 `glPushAttrib`、FBO 保存恢复和着色器编译工具。

### 4.3 物理队列与回放器的分阶段交接

- **P1～P4 形态**：`RenderQueueImpl` 的 `RenderFrame` 演进为持有有序异构段（`FlareCommandSegment`、`BridgeLegacySegment`、`NativeInteropSegment`）与控制事件。渲染线程开始回放一帧时，从 `FlareGlHost` 打开一个帧级 `ReplaySession`：
  - 遇到 `FlareCommandSegment` 直接交由 `session.execute(segment)` 连续消费与跨段合批；
  - 遇到 `BridgeLegacySegment` 由 `sso-render` 的 Bridge 解释器消费；可现代化的 Sprite 绘制直接经 `session` 增量入口并入当前活跃批次，真正需要传统 GL 的操作先通知 `session` 按需刷出冲突批次并同步依赖的 Legacy 状态；
  - 遇到 `NativeInteropSegment` 先同步它声明读取的状态，执行完成后接纳它声明的确定写入并失效其余受影响字段。
- **P5 评估点**：当 P5 重构 `RenderFrame` 消除 `submitBatch` 展平拷贝并接管续跑段游标时，再依据 P1～P4 的实际代码复杂度决定是否把 Legacy 字节流载荷与回收钩子直接收编进统一的 `CommandSegment`，彻底移除 `RenderFrame` 中的两层段分发。

命令段的生命周期为 `写入中 -> 已封口 -> 已交接 -> 回放中 -> 已消费`。拒绝发生在交接前，取消由当前所有者释放一次性数据页；续跑保留当前段列表与段游标。上下文纪元变更后，禁止旧纪元段发布给新设备。

## 5. Legacy 与现代绘制如何共存

### 5.1 三套状态的单一事实源

| 状态 | 唯一维护者 | 职责 |
| --- | --- | --- |
| 录制端模拟状态 | Bridge 主录制线程（工作线程只读冻结输入） | 回答可模拟的 `glGet*` 查询与录制期去重 |
| 回放端 Legacy 基线 | Flare2D `GlStateTracker`（接收 Bridge 解释出的逻辑效果） | 记录原始调用执行到这里应当留下的状态 |
| 回放端实际绑定 | 同一个 `GlStateTracker`（由渲染线程更新） | 记录驱动当前实际绑定，计算最小差分提交 |

**状态治理规则**：
1. 逐组（纹理与活动单元、混合与颜色、程序与 VAO、缓冲、读写 FBO、深度模板与裁剪）把回放端状态彻底集中到 `GlStateTracker`，同步删除 `RenderExecutionState` 中所有重合的镜像字段与双写逻辑；`RenderExecutionState` 仅保留矩阵栈、属性栈、显示列表副作用与 2D 纹理类型表，向 `GlStateTracker` 提交可见效果。
2. **严格区分已知 `0` 与 `unknown`**：仓库内所有 `NativeInterop` 段必须显式声明自己读取、修改与保留的状态集合，尽量不制造 `unknown`；若仍遇到外部未知调用导致某字段变为 `unknown`，且现代绘制必须修改该字段（不能像高号纹理槽那样避让），则**在覆写前按需执行一次单字段 `glGet`**（读驱动 CPU 侧状态影子，建立权威基线），然后再写入现代值。正常经由 Bridge 的路径全程零 `glGet`，同时 100% 杜绝将未知第三方状态错误重置为 `0` 或 `false`。
3. 现代绘制临时借用物理纹理槽无需改写 Legacy 基线；但替代原版绘制所承诺的逻辑效果（例如 Sprite 最后一次逻辑绑定纹理、混合参数、当前颜色）必须写入 Legacy 基线，并延迟到下一位真正依赖它的消费者前才应用到驱动。
4. 录制端去重仅在同一连续区间内有效，保留 `commitSeq` 相邻性语义；外部原生写入、辅助线程提交与未知切片会切断受影响字段的去重。诊断探针不得吞掉调用方应当读取的 GL 错误。

### 5.2 Bridge 分类与作用域规则

保持现有紧凑字节流（`VertexStream`），不把每条 GL 调用拆成独立对象：

| 输入 | 处理方式 | 顺序与等待 |
| --- | --- | --- |
| 状态已知且可证明等价的完整图元 | 转为现代绘制，保留矩阵、混合、纹理与当前颜色等出口效果 | 经 `ReplaySession` 与相邻现代段合批 |
| 固定功能操作、外部 Shader、显示列表 | 参数快照留在紧凑 Legacy 字节流段，由 Bridge 解释器按序执行 | 保序回放，不阻塞主线程 |
| `glBegin` 至 `glEnd`、显示列表编译窗口 | 维持完整作用域，区分只编译与编译并执行 | 禁止在作用域内插入状态恢复、现代合批或查询 |
| 可模拟 `glGet*` 与能力常量 | 由录制端可信状态或本纪元能力快照直接回答 | 主线程本地返回；次级编码器只读冻结值 |
| 依赖驱动的查询、CPU 立即读像素 | 收齐至查询点的连续前缀，结束冲突批次后提交前缀与查询 | 仅等待该前缀完成并传播异常，不提前执行后续绘制 |
| PBO 异步读回 | 记录目标缓冲、偏移、范围与像素布局 | 延迟到真正读取数据时同步 |
| 显式原生 GL 段（`NativeInterop`） | 在受控入口执行，声明可读、可写与保留的状态和资源；未声明按未知影响处理 | 入口同步依赖，出口接纳确定写入并失效其余受影响字段 |
| 客户端数组与指针 | 在绘制消费时捕获所需数据；绑定 VBO/EBO/PBO 时按缓冲偏移解释 | 禁止跨线程借用可能被主线程改写的用户内存 |

### 5.3 混合序列判定样例

约定当前活动单元为 0，初始纹理为 A，以串行 GL 路径为对照核对返回值、像素与后续状态：

| 顺序 | 调用 | 必须观察到的结果 |
| --- | --- | --- |
| 1 | 绘制 Sprite A、B，逻辑上最后绑定 B | 物理槽 0 可暂留为 A，但逻辑绑定已更新为 B |
| 2 | 模组查询当前 2D 纹理 | 返回 B；已知模拟值不触发驱动等待 |
| 3 | 模组不重新绑定，直接绘制 | 采样 B；现代命令直接引用 B，原生操作前先将 B 应用到驱动 |
| 4 | 模组切换 FBO，绘制后立即读像素 | 读到此位置前的目标内容；区分读写 FBO，不得混入步骤 5 |
| 5 | 模组绑定 C 后返回，下一次绘制继承当前绑定 | 采样 C；恢复为进入模组前的 B 属于语义错误 |

## 6. 所有权、同步与故障处理

### 6.1 资源身份、有效期与 GPU Fence 故障策略

| 对象 | 所有者及有效期 | 回收与失效 |
| --- | --- | --- |
| 自有资源 | 设备创建，命令段引用资源及代次 | 注销后停止发放新引用；最后一次消费前不得复用其身份或存储 |
| 导入资源 | 外部拥有，互操作层记录类型、名称、上下文纪元与代次 | 观察删除前通知释放常驻句柄；同一数字 ID 再次出现必须递增代次，框架不得擅自删除外部资源 |
| 原地更新 | 同一资源身份内的有序内容修改 | 上传、复制、BC7 原地升级与绘制按顺序执行；复用 [TextureResidency](../../modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/residency/TextureResidency.java) 待升级信号，防止过早创建不可变 Bindless 句柄 |
| CPU 数据页 | 编码器独占，封口后随段转移所有权 | 最后一位 CPU 消费者读完或未执行段被丢弃后归还池；续跑引用的页继续保留 |
| GPU 上传区间 | 渲染线程分配，带偏移、长度、对齐与最后使用点 | 在最后一次引用它的绘制后建立 GPU fence，完成后才允许覆写；不得以帧 Future 推断 GPU 完成 |

**`StreamingRingBuffer` 故障处理策略（P1 实施）**：
- 严格区分等待成功、等待超时与 `GL_WAIT_FAILED`，**任何情况下绝不覆写未确认完成的持久缓冲区间**。
- 遇到 `GL_WAIT_FAILED`（表明上下文或同步对象异常）：立即删除失效同步对象，记录包含上下文纪元与区间信息的 `ERROR` 日志，直接抛出受控异常走渲染队列的帧失败与恢复通道。
- 遇到等待超时：先按有限次数分段重试；达到上限仍未完成时，记录 `ERROR` 日志，标记当前持久环缓冲作废（不再向其分配任何新区间，留待上下文重建或延迟确认后释放），并切换到安全的 orphan 流缓冲路径承接本次及后续上传，既避免覆写 GPU 在读内存，也避免偶发驱动长卡顿直接中断游戏。

上下文重建时停止发布旧纪元段，处理未完成查询、续跑与资源释放，作废全部管线、缓存与句柄后再发布新纪元能力。旧纪元段被拒绝时记录错误并通知等待者，不静默丢帧。

### 6.2 完成事件与续跑所有权

| 事件 | 已保证 | 不可推断 |
| --- | --- | --- |
| 段封口 | 编码结束，内容只读不可变 | 队列已接收 |
| 提交成功 | 队列取得段及数据页所有权 | 渲染线程已执行 |
| 帧间背压锚点完成 | 允许 `swapFramesAndSync` 按帧限流 | 续跑段、CPU 引用与 GPU 区间均已释放 |
| 查询返回或段回放完成 | 对应结果就绪，或该段 CPU 消费结束 | 其他段完成或 GPU 空闲 |
| GPU fence 完成 | fence 之前提交的 GPU 工作结束 | 后续引用也已结束 |

基线 [RenderQueueImpl](../../modules/features/sso-render/src/main/java/github/kasuminova/flare2d/bridge/opengl/queue/RenderQueueImpl.java#L476) 中，`runOrRequeue` 挂起续跑时原帧仍会完成并回池。P5 改为由续跑任务接管未消费段列表、当前段游标、依赖与结果通知，禁止从已回池帧取引用，也不得以原帧 Future 作为尾部完成凭证。

### 6.3 等待与失败规则

1. 提交返回成功才转移所有权；整段拒绝时调用方自行释放数据页，严禁双重释放。执行、丢弃、取消与队列关闭必须分别覆盖一次性资源。
2. 区分帧中 `flushFrameSegment` 与帧尾 `swapFramesAndSync`；同步查询只提交并等待自身所需前缀，不覆盖上一帧背压锚点。渲染线程内的合法同步调用原位执行。
3. 保留辅助生产者提交顺序、失效纪元与跨线程 `FrameFence`；禁止渲染线程持锁等待生产者。
4. 续跑游标只指向第一个尚未执行的安全控制点，不得重试持有一次性资源且已部分执行的绘制。保留 `GlDispatch.canSubmitOwnedDraw` 作用域限制与 `NativeRenderCommand` 禁止在显示列表编译期入队的约束。
5. 异常保留首个根因及清理异常，日志附带帧序号、命令段、指令位置、上下文纪元与资源身份；取消未发布任务并唤醒所有等待者，明确区分成功与失败结果。绝不重跑已产生 Java 副作用的回调。

## 7. 多线程指令构建（P5～P6）

### 7.1 场景切分与渐进式迁移策略

```text
主线程     提取 A、B 并预留槽 0、1 -> 执行模组回调 2 -> 提取 C 并预留槽 3
工作线程   编码 1 完成 -> 编码 0 完成 -> 编码 3 完成
回放顺序   0 -> 1 -> 2 -> 3
```

1. 按图层遍历位置预留逻辑槽位，只提前提取能证明不受中间回调影响的数据；相机、材质、矩阵、顶点与资源引用冻结后才交给 Stride 工作线程。
2. 未知第三方 Java 回调只在主线程原位置调用一次。回调内遇到同步查询时切分并提交前缀子段，查询绝不依赖未来槽位（避免回调等待槽 3 而槽 3 又等待回调返回的死锁）。
3. Stride 工作线程只执行纯计算与命令编码（写线程独占 CPU 数据页），禁止阻塞等待渲染线程、重入游戏对象或并发注册管线。
4. 槽位状态明确区分未完成、已就绪、空段、失败与取消。第一轮保留单次汇合点交接连续段引用；仅当实测汇合等待显著时，再按连续就绪前缀提前发布。
5. **对现有活对象并行的渐进处置**：P6 优先将粒子、引擎尾焰、尾迹、弹丸、导弹、GraphicsLib MRT 与 MagicLib Trail 全部迁入“冻结提取 -> Stride 纯编码 -> 槽位发布”。对于内部原版分支极深的 `Ship.render()`，先在 P5 接入无展平命令段交接并收紧回退规则，待 P5 实测 JFR 热点后，再决定是拆分高耗时子项（如船体/武器 Sprite）做冻结提取，还是直接移除整船活对象并行录制。

### 7.2 内存布局

沿用分列数组与紧凑字节流，每位编码者独占数据页与游标，跨段合流仅交接引用。工作线程只写 CPU 私有页，由渲染线程在回放时写入 GPU 持久映射环缓冲，不在工作线程直接并发写 GPU 映射内存。复用现有 Stride 工作池并维持帧间背压，不通过积压额外帧换取平均帧率。

## 8. 分阶段实施计划与完成条件

阶段按依赖顺序推进。每个阶段迁移完成即在同轮删除被替代的执行逻辑、旧配置与零引用映射常量，并同步删减 [gl-call-audit-allowlist.json](../../gradle/gl-call-audit-allowlist.json) 中的过期条目（由 `auditGlCalls` 双向校验强制保证）。

| 阶段 | 状态 | 改动范围与交付物 | 完成条件 | 验证 |
| --- | --- | --- | --- | --- |
| **P0　基线盘点与审计门禁** | **已完成** | 固定源码与双设备基准索引；在 `build-logic` 上线基于 ASM 的 `auditGlCalls` / `reportGlCallAudit` 任务与单元测试；建立 94 类精确白名单挂入 `check` 与 `qualityGateLocal` | `auditGlCalls` 零未授权、零过期条目；全仓 LWJGL 调用、原生入口、状态写入点与同步点均有归属 | `./gradlew -p build-logic test`、`auditGlCalls`、双设备基线报告 |
| **P1　权限拆分、安全环缓冲与 Sprite/Engine 统一提交** | **已完成** | 拆分公开 `FlareDevice` 与受限 `FlareGlHost`；修复 `StreamingRingBuffer` 超时与 `GL_WAIT_FAILED` 故障处理；引入 `ReplaySession`、`CommandEncoder` 原地数据页与统一合批规划；将 `ModernSpriteBackend`、`EngineNativeExecutor`、`EngineBatch` 迁入新路径并开始迁移对应回放状态与 `unknown` 按需单字段 `glGet` | Sprite 与 Engine 共用统一管线准备、上传、状态差分与提交；删除旧重复准备代码与 `gl-call-audit-allowlist.json` 中 P1 项（3 类清零，总白名单降至 92 类）；无新增二次打包拷贝 | T1、T2、T5、`auditGlCalls`（单元测试与字节码门禁已通过，实机回归待统一验收） |
| **P2　声明式 `RenderPass` 与 MRT 验证** | **已完成** | 在 `flare2d.pass` 实现 `RenderTarget`、`RenderPassDescriptor`、`RenderPassScope` 与 `LoadOp`/`StoreOp`；在 `VertexLayout`/`ShaderSource`/`RenderPipeline` 补齐整数顶点属性、`fragDataOutputs`、32 槽位与 uniform 缓存；在 `CommandEncoder`/`ReplaySession` 补齐通道、普通/索引绘制、缓冲更新复制与读回；迁移 `DirectMrtRenderer` 与 `DirectGlUtil` 并彻底消除 `useTracker` 双轨代码与 `glPushAttrib` | 单 Pass 附件严格按声明加载和保存一次；动态几何、MRT 与 Bindless 走同一回放会话；删除 `DirectMrtRenderer` 手工状态保存恢复与 P2 白名单项（2 类清零，总白名单降至 90 类） | T1、T3、T5、T6、`auditGlCalls`（单元测试与字节码门禁已通过，实机回归待统一验收） |
| **P3　合并 Legacy 与现代回放，完成状态去重** | **已完成** | `RenderFrame` 升级为有序异构条目容器（支持 `GlCommand` 与 `CommandSegment`），`RenderQueueImpl` 绑定整帧共享的 `ReplaySession` 并在连续现代段之间保持现代域与合批窗口、仅在 Legacy 边界/同步查询/续跑/帧尾按需 `ensureLegacy()`；`VertexArrayBatch` 迁入 `GlBackend` 与 `LegacyFixedFunctionDraw`；彻底删除 `RenderExecutionState` 中 40 余个与 `GlStateTracker` 重合的镜像字段与双写，仅保留纹理矩阵栈、属性栈、显示列表、程序管线与纹理类型表 | 单条物理队列内现代段与 Legacy 段连续回放，普通混合帧无逐片强制恢复；完成 P3 白名单缩减（2 类清零，总白名单降至 88 类） | T1～T7、`auditGlCalls`（单元测试与字节码门禁已通过，实机回归待统一验收） |
| **P4　全仓绘制与专项 SSOMod 规范化** | **已完成** | 扩展 `GlBackend` / `GlCapabilitiesProfile`（支持 `VertexLayout.EMPTY`、UBO 块索引、1D 纹理、帧缓冲抓图、Core/ARB/EXT FBO 分发、纹理上传与多重采样 Blit）及 `RenderThreadExecutor`；将 `DirectTrailRenderer`、`DirectLightAndBloomRenderer`、`GlibRuntimeBridge`、`ShaderLibMixin`、`TextureDataMixin`、`ClientArrayScratch`、`ContrailDraw`、`FontAtlasGl`、`ParticleBatchGl`、`SaveOverlayFrames`、`WeaponAtlasTextureUpload`、`ShipWeaponAtlas`、`DynamicGlyphAtlas` 与 `sso-loading/texture/*` 8 个类迁出直接 LWJGL 调用并删除零引用 `DirectGlUtil`；将粒子/尾迹/护盾/条带/战役引擎光晕的 15 个纯批处理与并行粒子 Mixin 纳入 `BRIDGE_ONLY_MIXINS` 并直连桥接录制入口；剩余与原版回调交织、GLU 几何细分或独立模块抓帧类按实际边界归入 `direct-required` / `bridge-interpreter` / `native-interop` | 白名单降至 51 类且全部为 `keep`，清零全部 `legacy-migrate` 与 P1～P4 待迁条目（`gl-backend=1`、`window-host=2`、`bridge-mirror=20`、`bridge-interpreter=14`、`direct-required=9`、`native-interop=5`）；全仓单元测试与 `auditGlCalls` 通过 | T1～T9、`auditGlCalls`（单元测试与字节码门禁已通过，实机回归待统一验收） |
| **P5　无展平命令段交接与续跑接管** | **已完成** | 在 `flare2d` 为 `CommandSegment` / `CommandEncoder` 补齐幂等释放协议（`release()` / `seal(onRelease)`），并在 `ReplaySessionImpl` 中追踪跨段滞留批次引用的命令段，确保数据页仅在合批冲刷或异常清理后精确释放一次；新增 `GlCommandChunk` 与 `SecondarySliceRecorder.detachChunk()` 实现零拷贝切片移交与底层数组池化复用，切片同时承载 `GlCommand` 与 `CommandSegment`（移除 `BridgeSupport` 切片内 `FLARE_HOST.execute` 包装与 `RenderFrame.addAllUnlocked` 展平接口）；`RenderQueueImpl` 升级为双层逻辑游标与跨切片 O(1) 前瞻合批，重构 `ContinuationTask` 独立接管脱壳后的未消费条目、双层游标、剩余 fence 与完成凭证 | 乱序、取消、拒绝、挂起续跑与队列关闭均不丢段、不双重释放、不复用回池帧引用；跨片合批与连续现代段回放不依赖物理展平数组；R2 评估确定为保留 `RenderFrame` 异构条目（`GlCommand` + `GlCommandChunk` + `CommandSegment`）与 `CommandEncoder.recordLegacy`，避免把数百个桥接方法硬塞进 `CommandSegment` | T4、T6、T7、T9（单元测试与字节码门禁已通过，实机回归待统一验收） |
| **P6　冻结提取与渐进式并行编码** | **已完成** | 在 `flare2d.parallel` 搭建通用并行编码框架（`SlotState`、`CommandEncoderPool`、`OrderedSlotBatch`、`FrozenFramePlan`），支持逻辑槽位状态机、自动回池 `CommandEncoder` 数据页与交错主线程回调屏障；将战斗尾迹（新增 `ContrailFrozenSnapshot` 并移除手写 `ContrailTaskSlot`）迁入纯原始数组冻结提取加 Stride 并行编码；剥离引擎尾焰（`EngineBatch` / `EngineNativeRenderCommand`）在渲染线程的 CPU 几何展开；消除 5 个粒子 Mixin 工作线程写活粒子缓存字段的副作用并将 `ParticleParallelCoordinator` 与 `MrtSliceWorkspace` 统一接入 `SlotState` / `OrderedSlotBatch`；MagicLib Trail 已保持冻结 SOA 加 Stride 并行展开；`Ship.render()` 维持 P5 无展平 `GlCommandChunk` 交接，按 R6 决策待实机 JFR 热点报告决定是否拆分子项或清理活对象并行 | 未知第三方回调严格只执行一次且同步查询绝不等待未来槽位；串行与随机乱序并行输出逐字节一致；工作线程对尾迹/引擎/Trail/粒子缓存零活对象写入；异常、取消与发布失败零泄漏零双重释放 | T1～T9、随机乱序回归、`auditGlCalls`（单元测试与字节码门禁已通过，实机回归待统一验收） |
| **P7（远期备选）　局部 RenderGraph 评估** | 远期 | 仅针对附件关系完整声明的光照/后处理区间对照顺序 Pass | 给出显存、同步与帧时收益对照，证据不足则维持顺序 Pass | T3、T5、T9 |
| **P8（远期备选）　独立纯现代 Vulkan 后端** | 远期 | 在纯现代子集上评估独立后端可行性 | 明确无法翻译的 Legacy 清单，不宣称任意第三方模组自动兼容 | 纯现代子集 T1/T3/T5/T6/T9 |

### 8.1 构建期规范审计规则

- 审计实现位于 [GlCallBytecodeScanner.kt](../../build-logic/src/main/kotlin/sso/GlCallBytecodeScanner.kt)、[GlCallAuditModel.kt](../../build-logic/src/main/kotlin/sso/GlCallAuditModel.kt)、[AuditGlCallsTask.kt](../../build-logic/src/main/kotlin/sso/AuditGlCallsTask.kt) 与 [GlCallAuditPlugin.kt](../../build-logic/src/main/kotlin/sso/GlCallAuditPlugin.kt)，算法与解析规则由 [GlCallAuditTest.kt](../../build-logic/src/test/kotlin/sso/GlCallAuditTest.kt) 覆盖。
- 审计直接扫描编译后 `.class` 的方法调用、字段访问和 `InvokeDynamic` 句柄，不依赖源码字符串、运行期反射或 javaagent。
- 白名单 [gl-call-audit-allowlist.json](../../gradle/gl-call-audit-allowlist.json) 严格要求精确到顶层类全限定名，禁止通配符、禁止按整个包或整个 SSOMod 放行；构建期同时校验**未授权新增调用**与**已迁移却未删除的过期条目**。
- 可随时执行 `./gradlew auditGlCalls`（门禁检查，已挂入 `check` 与 `qualityGateLocal`）或 `./gradlew reportGlCallAudit`（输出按分类与目标阶段统计的只读进度报告）。
- JNI 与持久映射内存写入的顺序正确性仍需在代码审查与专项集成验收中单独核对。

## 9. 验证设计与性能遥测

### 9.1 验收场景矩阵

单元测试严格遵守项目规范，只覆盖算法与结构解析（例如状态差分、未知基线读取决策、相邻合批判定、段顺序与槽位状态机、环形偏移分配、代次识别、字节码审计扫描与白名单解析），放在所属模块的 `src/test/` 下。真实驱动、线程交接、第三方回调与装配走集成运行和自动化采集。

| 编号 | 构造方式 | 通过证据 |
| --- | --- | --- |
| T1　绘制与合批 | 固定输入，连续绘制半透明 A、B、A，改变裁剪、混合与纹理槽容量，在兼容与不兼容边界切片 | 串行对照与目标像素完全一致；兼容切片边界不强制切批，记录每次切批原因 |
| T2　可见状态 | 执行第 5.3 节序列，叠加活动纹理单元切换、未知初值、颜色与混合继承 | 返回 B，后续分别采样 B、C；未知初值覆写前精确读取驱动值，无误重置为 `0`；已知查询无新增阻塞 |
| T3　附件与查询 | 多附件加模板遮罩，切换不同读写 FBO，交替使用 CPU 读回、PBO 延迟消费与原生段 | 读回对应位置的附件内容，后续写入不提前；记录前缀提交范围与等待时间 |
| T4　旧接口兼容 | 覆盖开放图元、嵌套属性栈、显示列表两种编译模式、客户端数组复用与缓冲偏移 | 对照像素、current 属性、GL 错误与列表副作用；数组绘制后修改不污染已捕获内容 |
| T5　资源代次与环缓冲 | 交错绘制、局部上传、BC7 升级、删除、数字 ID 复用、上下文重建；缩小环形容量迫使回绕，注入 GPU 超时与 `GL_WAIT_FAILED` | 旧绘制读旧内容、新绘制读新内容；`GL_WAIT_FAILED` 准确报帧失败，超时后废弃旧持久缓冲并切 orphan，绝不覆写 GPU 在读区间 |
| T6　失败与续跑 | 交替辅助上下文写入与主线程查询，延迟 fence、拒绝提交、取消工作、模拟管线编译失败、上下文丢失与关闭队列 | 已执行部分不重放，未消费数据页只释放一次；所有等待者收到结果或明确异常，无悬挂页与死锁 |
| T7　并行与副作用 | 固定输入和随机种子，打乱工作线程完成顺序并插入空段；合成回调累加计数、修改后续对象并执行同步查询 | 回调次数与顺序与串行一致，后续提取读取到修改值，查询不等待未来槽位，重复运行无死锁 |
| T8　装配与运行模式 | Windows、Linux 发行装配，覆盖分离模式开关、专项 SSOMod 启停、窗口重建与真实模组混用 | 无重复类定义或链接错误；分离模式走统一路径，Direct 模式保留原有行为 |
| T9　性能对照 | 同设备交替运行基线与候选版本，覆盖纯现代批次、现代/Legacy 高频交替、密集查询与 `sb_modded_std` 1000 DP 混战 | 记录每轮原始帧时间、中位数与波动范围，区分主线程、回放、等待与复制字节开销 |

模块算法测试命令：

```bash
./gradlew -p build-logic test
./gradlew :modules:common:flare2d:test :modules:features:sso-render:test
./gradlew :modules:features:sso-font:test :mods:sso-graphicslib:test :mods:sso-magiclib:test
./gradlew auditGlCalls
```

### 9.2 遥测维度

沿用 [Bench 工具](../../tools/bench/README.md) 同机交替对照流程（至少三对样本评估波动，不做单轮最佳值验收）：

| 维度 | 采集指标 | 重点排查的退化 |
| --- | --- | --- |
| 线程 | 提取、编码、最长任务、汇合等待、队列背压、回放与 GPU 时间 | 主线程减负却把成本转嫁给回放或拉高输入延迟 |
| 命令 | 逻辑绘制数、实际提交数、切批原因、跨片合批率、段数与状态恢复次数 | 碎片化切批或频繁退出/重入现代域 |
| Legacy | 转换、保序解释、原生段、模拟查询命中、同步查询次数与等待耗时 | 低频未知调用引发整帧阻塞或高频 `glGet` |
| 内存 | 每帧复制与上传字节、CPU 数据页峰值、环形回绕与 GPU fence 等待 | 重复打包、数据页泄漏或意外降级到 orphan |
| 玩家体验 | 帧时间 P50/P95/P99、1% Low、长帧数与战斗推进速度 | 均帧提升但交火尖刺加剧 |

## 10. 评审决策记录

本节记录 2026-12-26 评审中确认的全部架构决定；后续实施若需调整其中任何一项，须先补充反例或实测证据并同步更新本文档。

| 编号 | 评审议题 | 最终结论 | 关联阶段 | 验收依据 |
| --- | --- | --- | --- | --- |
| R1 | 目标范围与 Vulkan 预留深度 | 本轮规划到 P6；现代接口做轻量 GL 隔离（框架枚举与强类型句柄，着色器维持 GLSL）；P7 RenderGraph 与 P8 Vulkan 列为远期备选 | P0～P6 | 第 4 节接口清单与编译验证 |
| R2 | 物理队列与回放器对接方式 | P1～P4 由 Flare2D 提供帧级 `ReplaySession` 与只读 `CommandSegment`，`RenderFrame` 保存有序异构段；P5 评估后确认保留 `RenderFrame` 异构条目（`GlCommand`、`GlCommandChunk`、`CommandSegment`）+ `CommandEncoder.recordLegacy` 轻量互操作，并通过双层游标实现零展平跨片合批与续跑接管，不将全量 Legacy 桥接方法并入 `CommandSegment` | P1～P5 | T1、T4、T6、T9 |
| R3 | 数据页与多纹理合批模型 | 编码器提供可复用 CPU 页原地写入消除二次拷贝；普通单纹理绘制由 Flare2D 回放期统一合批并在写入 GPU 环缓冲时顺手填槽位；专项多纹理/索引/Bindless 绘制按显式绑定表直接上传 | P1、P2、P4 | T1、T9（每帧拷贝字节对照） |
| R4 | 重复状态与 `unknown` 恢复策略 | 删除 `RenderExecutionState` 重合镜像字段，仅保留矩阵栈、属性栈、显示列表与纹理类型表；内部原生段显式声明状态影响；遇到 `unknown` 且现代绘制必须覆写时，覆写前按需单字段 `glGet` 一次建立权威基线 | P1～P3 | T2、T3、T4 |
| R5 | SSOMod 与业务层 API 权限边界 | 拆分公开 `FlareDevice`（能力快照、管线/资源、`CommandEncoder`、显式 `NativeInterop`）与受限宿主接口 `FlareGlHost`（`GlBackend`、`GlStateTracker`、`ReplaySession`） | P1、P4 | 编译期类型边界 + `auditGlCalls` |
| R6 | P6 多线程构建与活对象并行处置 | 渐进式、数据驱动：先迁粒子、引擎、尾迹、弹丸、导弹、MRT、Trail 至冻结提取与 Stride 纯编码；`Ship.render()` 在 P5 接入无展平命令段后依据 JFR 热点再决定拆分子项提取或移除活对象并行 | P5、P6 | T7、T9、JFR 热点报告 |
| R7 | GPU fence 故障与构建期审计策略 | `StreamingRingBuffer` 遇 `GL_WAIT_FAILED` 抛异常走帧失败，遇超时重试至上限后记录 ERROR、废弃当前持久环缓冲并切 orphan；P0 上线精确到类的字节码白名单并挂入 `check` | P0、P1 | T5、`auditGlCalls`、`./gradlew -p build-logic test` |
