# Flare2D 统一渲染架构与迁移计划

> **代码交付状态（v0.9.3）：P0～P6 及 0.7～0.9 渲染架构演进已全部完成** · **验证状态：算法单元测试、`auditGlCalls` 与 `auditDirectBuffers` 门禁全绿，离线真实 GL 基准（`tools/flare2d-bench`）与跨平台实机对照持续维护** · 2026-12-30
>
> 本文档涵盖常驻启用的渲染线程分离架构、Flare2D（`:modules:common:flare2d`）、独立桥接库（`:modules:common:flare2d-glbridge`）、游戏渲染模块（`:modules:features:sso-render`）以及仓库内接入 Flare2D 的内置 SSOMod。下文把历史基线盘点、现行模块边界、核心特性与分阶段实施记录分开说明，性能结论均以实测数据为准。

## 1. 架构决策总览

**核心原则：由 Flare2D 统一定义绘制、资源、状态与回放规则，同时保留 SSO 唯一一条物理渲染队列。** `flare2d-glbridge` 继续为游戏本体与第三方模组解释 LWJGL 调用。现代绘制与 Legacy 操作共享同一条有序执行流，各自使用最合适的数据布局。

**规划范围**：本轮规划完整覆盖 **P0～P6**（从基线盘点、统一绘制提交、消除重复状态与直调，推进到无展平命令段交接与数据驱动的多线程指令编码），并在 0.7～0.9 版本中进一步补齐了三级回放后端、预乘归并合批、非持久延迟合并上传、Windows Intel 核显兼容保护、直接内存治理与 GPU 计时诊断。**P7（局部 RenderGraph）与 P8（独立 Vulkan 后端）**仍列为远期备选，因此现代接口保持轻量 GL 隔离（使用框架枚举与强类型句柄，着色器保持 GLSL），不为远期 Vulkan 提前引入重型抽象。

| 编号 | 已确认决策 | 关键约束 |
| --- | --- | --- |
| D1 | Flare2D 负责回放与状态，SSO 负责物理队列和上下文线程 | 帧中查询、跨线程 `FrameFence`、挂起续跑继续在同一物理队列内推进，不另建第二条渲染线程或队列 |
| D2 | 由 Flare2D 提供帧级 `ReplaySession` 与复合 `CommandSegment`，`RenderFrame` 持有有序异构条目 | 整帧共享一个打开中的 `ReplaySession`，不再在每个切片退出时强制调用 `ensureLegacy()`；Bridge 字节流原样交接，不逐条包装为独立对象 |
| D3 | 录制端模拟状态归 Bridge，回放端唯一状态基线与实际绑定归 `GlStateTracker` | 删除 `RenderExecutionState` 中与 `GlStateTracker` 重合的状态字段；遇到 `unknown` 且现代绘制必须覆写时，先按需执行一次单字段 `glGet` 建立准确基线，绝不把 `0` 或 `false` 当作通用恢复值 |
| D4 | 编码器独占 CPU 数据页消除二次拷贝；普通绘制在回放期统一分槽合批，专项多纹理或索引绘制按显式绑定表直接上传 | 淘汰业务层重复分槽器；普通绘制支持跨切片合批并在写入 GPU 流缓冲时填入槽位与混合编码；Engine、MRT、Trail 等按显式绑定表或共享 Quad EBO 提交 |
| D5 | 拆分公开 `FlareDevice` 与受限宿主接口 `FlareGlHost` | 公开给业务层与 SSOMod 的 `FlareDevice` 仅暴露能力快照、管线与资源管理、`CommandEncoder` 和显式 `NativeInterop`；`GlBackend`、`GlStateTracker`、`ReplaySession` 与 `StreamingRingBuffer` 收进受限宿主接口 `FlareGlHost` |
| D6 | 采用渐进式、数据驱动的多线程编码 | 战斗实体、粒子、引擎、尾迹与专项 SSOMod 均走「主线程冻结提取 -> Stride 并行纯编码 -> 按逻辑槽位顺序发布」；早期在工作线程直接调用活对象 `render()` 的次级切片路径已彻底移除 |
| D7 | 严格区分 GPU fence 等待失败与超时；构建期字节码审计门禁常驻 `check` | `GL_WAIT_FAILED` 直接报错走帧失败恢复路径；超时重试至上限后记录 `ERROR`、废弃当前持久环缓冲并切换到非持久动态 VBO，绝不覆写旧区间；`auditGlCalls` 与 `auditDirectBuffers` 常驻 `check` 校验 |

## 2. 历史基线盘点与当前审计现状

### 2.1 P0 历史基线与现行演进对照

下表记录 P0 盘点时的主要痛点，以及这些入口在 `v0.9.3` 中的最终归属与现状：

| 入口（历史 -> 现行） | P0 时的主要痛点 | 现行实现（v0.9.3） |
| --- | --- | --- |
| 旧 `FlareDeviceImpl` -> [FlareDevice](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/FlareDevice.java)、[FlareGlHostImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/host/FlareGlHostImpl.java) | 公开接口直接暴露底层后端与状态跟踪器，每次退出都强制恢复 Legacy | 已拆分为公开视图 `PublicFlareDeviceView` 与受限宿主 `FlareGlHost`；整帧共享 `ReplaySession`，支持跨段合批与三级回放后端 |
| 旧 `CommandListImpl` -> [CommandEncoderImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/command/CommandEncoderImpl.java)、[CommandSegment](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/command/CommandSegment.java) | 录制与回放多次 `arraycopy` | 已彻底移除 `CommandListImpl`；编码器原地写入可复用堆内 CPU 数据页，封口后交接只读复合 `CommandSegment` |
| [ModernSpriteBackend](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/sprite/ModernSpriteBackend.java)、[EngineNativeExecutor](../../modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/engine/EngineNativeExecutor.java) | 各自编译管线、手写上传与重复状态写入 | `ModernSpriteBackend` 迁入 `flare2d-glbridge`，支持 `INSTANCED` / `QUAD_MULTI` / `VBO` 三模式与延迟合并上传；`EngineNativeExecutor` 全面改为通过 `CommandEncoderPool` 编码进 `CommandSegment` |
| [RenderExecutionState](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/RenderExecutionState.java)、[GlStateTrackerImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/state/GlStateTrackerImpl.java) | 两处存在大面积重复字段与双写，`unknown` 状态会被误重置为 `0` | `RenderExecutionState` 已删除所有重合字段，仅保留纹理矩阵栈、属性栈、显示列表副作用与纹理类型表；回放端统一以 `GlStateTracker` 为唯一事实源 |
| [GL11](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/mirror/GL11.java)、[VertexBatchCommand](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/batch/VertexBatchCommand.java) | 主线程与次级切片规则分散，开放图元与显示列表易受状态恢复干扰 | 已迁入 `flare2d-glbridge`；配合 `DisplayListEffectTracker`、`StateDedup`（升级为 shadow-state 跨命令去重）与 `LegacyFixedFunctionDraw` 保持精确语义 |
| [RenderThreadExecutorImpl](../../modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/RenderThreadExecutorImpl.java)、[DirectMrtRenderer](../../mods/sso-graphicslib/src/main/java/github/kasuminova/ssoglib/render/direct/DirectMrtRenderer.java) | 原生段手工 `glPushAttrib`、自管 FBO 与着色器编译，状态失效分散 | `DirectMrtRenderer`、`DirectLightAndBloomRenderer` 与 `DirectTrailRenderer` 均已接入 `FlareDevice`、声明式 `RenderPass` 与受控原生互操作 |
| 旧 `ParallelShipSliceCoordinator` / `SecondarySliceRecorder` -> [ModernEntityRenderDispatcher](../../modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/entity/ModernEntityRenderDispatcher.java) | 工作线程直接调用活对象 `render()`，失败重录存在重复 Java 副作用 | 旧活对象次级切片路径已彻底移除；改为跨层强屏障调度器 + 冻结提取 + Stride 并行纯编码 |
| [RenderQueueImpl](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/queue/RenderQueueImpl.java)、[RenderFrame](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/queue/RenderFrame.java) | 挂起续跑时原帧仍会回池并提前完成 Future | 已迁入 `flare2d-glbridge`；支持有序异构条目、双层游标跨段合批、`ContinuationTask` 独立接管未消费段游标与释放权，并集成 `RenderGpuTimer` 与 `FlareJfrEvents` |
| [StreamingRingBufferImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/memory/StreamingRingBufferImpl.java) | fence 超时或失败时仅打告警就继续覆写区间 | 已严格区分 `GL_WAIT_FAILED` 与超时，超时废弃旧持久缓冲并切动态非持久 VBO，同时支持 `GL_MAP_UNSYNCHRONIZED_BIT` 线性追加与固定容量 orphan 回退 |

### 2.2 全仓字节码审计门禁（`auditGlCalls` 与 `auditDirectBuffers`）

通过 `build-logic` 中的 ASM 字节码审计任务（[AuditGlCallsTask.kt](../../build-logic/src/main/kotlin/sso/AuditGlCallsTask.kt) 与 [AuditDirectBuffersTask.kt](../../build-logic/src/main/kotlin/sso/AuditDirectBuffersTask.kt)）扫描全部 `:modules:*` 与 `:mods:*` 的主源码编译产物，门禁任务已挂入 `check` 与 `qualityGateLocal`。

1. **`auditGlCalls`（LWJGL 直接调用审计）**：
   - 仅统计字节码中实际访问 `org.lwjgl.opengl.*` 与 `org.lwjgl.util.glu.*` 方法、字段或 `InvokeDynamic` 句柄的顶层类（编译期常量内联不计入）。
   - **额外硬约束**：对 `:modules:features:sso-render` 显式禁止直接引用 `org/lwjgl/opengl/` 与 `github/kasuminova/flare2d/bridge/opengl/mirror/`。
   - **构建期自动生成镜像**：`GenerateGlBridgeTask` 产出 `208` 个生成源码类（18 个 `*Gen` 基类 + 190 个纯生成类，任务按生成目录精确核对，不进入白名单，不使用通配符放行）。
   - **白名单现状**（[gl-call-audit-allowlist.json](../../gradle/gl-call-audit-allowlist.json)）：已由 P0 基线的 `94` 个顶层类压降至 **`45` 个顶层类**，全部 `targetPhase` 为 `keep`，未授权 `0`，过期条目 `0`。

| 分类 | P0 基线类数 | v0.9.3 类数 | 说明 |
| --- | ---: | ---: | --- |
| `gl-backend` | 1 | 1 | `Lwjgl3GlBackend`，Flare2D 唯一底层 GL 实现 |
| `window-host` | 2 | 2 | `SdlSharedContext`、`SdlWindowBridge`，SDL3 窗口与上下文宿主 |
| `bridge-mirror` | 20 | 20 | `:modules:common:flare2d-glbridge` 下的手写 LWJGL 镜像子类与 `Display` / `GLContext` / `SharedDrawable` / `Util` |
| `bridge-interpreter` | 14 | 14 | 均位于 `:modules:common:flare2d-glbridge`（顶点批回放器、`LegacyFixedFunctionDraw`、同步与映射仿真、`BridgeSupport`、`GlStateSnapshot`、`GluSupport`、`UniformLookup`、`RenderQueueImpl` 错误探针） |
| `direct-required` | 5 | 5 | 第三方录制流衔接或窗口状态读取入口（`DistortionShaderMixin`、`LightShaderMixin`、`InputStateModifierSyncMixin`、`ImeCandidatePanelRenderer`、`ImeCaretLocator`） |
| `native-interop` | 11 | 3 | `DebugFrameCapture`、`FramebufferCapture`（`sso-automation` 帧捕获读回）以及 `ShipMaskMeshCache`（`sso-render` 纯 CPU GLU 凹多边形剖分，零 OpenGL GPU 调用） |
| `legacy-migrate` | 41 | 0 | 全部 41 个旧业务直调类已完成迁移或清理 |

2. **`auditDirectBuffers`（直接内存与堆外缓冲审计）**：
   - 全仓生产代码禁止散落调用 `ByteBuffer.allocateDirect(...)`、`BufferUtils.create*Buffer(...)`、`MemoryUtil.memAlloc*/memAlignedAlloc*/memCalloc*/memRealloc*` 或绕过统一池私自创建 `java.lang.foreign.Arena`（白名单仅限 `DirectBufferPool` 与 `LwjglNativeBufferAllocator`）。
   - 纯 CPU 暂存与跨线程命令录制一律使用堆内 `ByteBuffer.allocate(...)` 或 `byte[]`；OpenGL / JNI 边界统一经 `sso-util` 的 `DirectBufferPool`（短生命周期 `try (DirectBufferLease ...)`、长生命周期可扩容 `ResizableDirectBuffer`、极小进程单例 `allocatePermanent`，独立 SSOMod 经 Flare2D 的 `NativeDirectBuffers` 门面复用全局池）申请并在 `close()` 中确定性归还原生内存。

### 2.3 双设备性能基线引用

同机对照沿用标准化实机基准流程（`sb_modded_std` 1000 DP、`1920x1080` 窗口化、`-Xms8g -Xmx8g -XX:+UseZGC`、预热 30s + 采样 275s），同时在 `tools/flare2d-bench/` 维护离线真实 OpenGL 微基准套件用于快速验证驱动开销与合批效率：

| 设备 | 历史 P0 基线报告 | 模组数 | SSO 默认（Avg / P50 / 1% Low） | SSO BC7（Avg / P50 / 1% Low） |
| --- | --- | ---: | --- | --- |
| Linux 台式机（Ryzen 9 9950X / RX 7900 XT / Mesa 26.3.1） | [report.md](../../tools/bench/results/bench_20261226_175225/report.md) | 100 | 117.8 / 125.6 / 52.7 FPS | 127.7 / 134.1 / 57.7 FPS |
| Windows 笔记本（i5-12500H / RTX 3060 Laptop / Driver 576.02） | 本地基线记录（未入库目录） | 103 | 45.2 / 49.1 / 19.3 FPS | 53.1 / 56.6 / 21.2 FPS |

相关专题文档包括 [并行录制演进](render-parallel-recording.md)、[状态去重](render-state-dedup.md)、[GL 全量镜像生成](gl-bridge-full-mirror.md)、[原生渲染命令演进](native-render-command.md) 与 [持久映射写入桥归档](mapped-write-bridge.md)。历史文档中的旧数字与阶段性待办不作为当前验收基线。

## 3. 模块边界与一帧的数据流

借鉴 Blaze3D 将场景提取和绘制分开的思路，SSO 显式划分了冻结提取、多线程纯编码、队列交接与帧级连续回放四个阶段。由于第三方回调可能修改后续场景，主线程在遇到未知插件回调或强屏障时切分提取区间。

```text
游戏遍历与窗口生命周期                                       SSO / Flare2D
  ├─ 自有绘制 -> 冻结几何、相机、材质数据 -> Stride 纯编码 ┐
  ├─ 第三方回调 -> flare2d-glbridge 捕获并解释 LWJGL 调用  ├─ 按逻辑槽位顺序交接
  └─ SSOMod -> 声明式绘制、传输或受控 NativeInterop 段     ┘
                             ↓
            封口的只读复合 CommandSegment 与控制事件         Flare2D / Bridge
                             ↓
            RenderQueue 交接、背压、唤醒与呈递守护           flare2d-glbridge
                             ↓
            帧级 ReplaySession 连续回放、预乘合批与延迟上传   Flare2D
                             ↓
            GL 上下文线程提交 -> GPU Fence 完成后回收区间    Lwjgl3GlBackend
```

| 模块位置 | 核心职责 | 依赖与边界约束 |
| --- | --- | --- |
| `:modules:common:flare2d` | 公开 `FlareDevice`、受限 `FlareGlHost`、管线与资源管理、`CommandEncoder` / `CommandSegment`、三级回放后端（Tier 1 / Tier 2A / Tier 2B）、`ReplaySession`、预乘多纹理合批、延迟合并上传、并行编排原语（`flare2d.parallel`）、`Lwjgl3GlBackend`、`StreamingRingBuffer`、`NativeDirectBuffers` | 零游戏依赖，仅依赖 `stride` 与 `sso-util`，独立打包为 `ssoptimizer/lib/flare2d-<version>.jar` |
| `:modules:common:flare2d-glbridge` | 构建期生成的 LWJGL 镜像（`GenerateGlBridgeTask`）与手写桥接子类、物理渲染队列（`RenderQueueImpl`）、复合段回放调度、`SimulatedGlState` / `StateDedup` / `RenderExecutionState`、`ModernSpriteBackend`、异步句柄预取池（`GlIdStash`）、驱动档案（`GlDriverProfile`）、最小化呈递守护（`DisplayPresentationGuard`）、GPU 计时与 JFR 诊断，以及原生同步/窗口状态库 `native-render`（`modules/common/flare2d-glbridge/native/`） | 零游戏类与零 SSO 核心依赖，经 `api` 引入 `flare2d` 并仅依赖 `sso-util`，独立打包为 `ssoptimizer/lib/flare2d-glbridge-<version>.jar`；原生库由 `GlBridgeNativeRuntime` 在系统类加载域加载 |
| `:modules:features:sso-render` | Starsector 游戏对象渲染优化：`Standard2DPipelines`、`ModernEntityRenderDispatcher`、战斗/战役尾迹、引擎尾焰、粒子、护盾、贴花、雷达与船体遮罩 | 全面通过 Flare2D 与 `BridgeSupport` 渲染，严禁直接引用 `org.lwjgl.opengl.*` 或 `flare2d.bridge.opengl.mirror.*`，由 `auditGlCalls` 强制拦截 |
| `:modules:api:sso-api` 与 `:modules:platform:sso-app` | `sso-api` 保持零第三方依赖；`sso-app` 在 [SharedBootstrap](../../modules/platform/sso-app/src/main/java/github/kasuminova/ssoptimizer/bootstrap/SharedBootstrap.java#L139) 注册公开 `FlareDevice`、配置 `GlBridgeRuntime` 与 `RenderThreadExecutor` | 受限宿主接口 `FlareGlHost` 仅限内部桥接与回放器持有，公开 `FlareDevice` 无法强转回 `FlareGlHost` |
| `sso-loading`、`sso-font`、`sso-ime`、`sso-save`、内置 SSOMod | 资源加载与驻留、TTF 动态字形图集与文本绘制（`FontDraw`）、输入法候选框、存读档覆盖层、专项模组加速 | 仓库内三大内置 SSOMod 中，`sso-graphicslib`（MRT / 光照 / 泛光与法线）与 `sso-magiclib`（拖尾）均通过 `SsoModContext.findService(FlareDevice.class)` 接入 Flare2D；`sso-fwlib` 负责 FWLib 运行兼容，不涉及渲染提交 |

**接入约束**：严格遵守 [AGENTS.md](../../AGENTS.md) 的单向分层依赖、Mixin 优先与禁止提交生成代码规则。GL 镜像入口的变更集中在 [GenerateGlBridgeTask.kt](../../build-logic/src/main/kotlin/sso/GenerateGlBridgeTask.kt)。渲染线程分离是项目常驻基础能力，不再维护 Direct 双轨变体或平行固定管线回退；硬件能力差异与 Windows Intel 核显保护由 Flare2D 三级回放后端与 `GlDriverProfile` 统一处理。

## 4. 现代绘制接口与核心特性

### 4.1 权限分层：公开 `FlareDevice` 与受限 `FlareGlHost`

现代接口采用轻量 GL 隔离：公开 API 使用框架枚举与强类型句柄，不暴露原生 OpenGL 句柄；着色器继续直接采用 GLSL 源码。

| 接口或组件 | 可见范围 | 核心职责与保证 |
| --- | --- | --- |
| `FlareDevice`（公开） | 业务模块与 SSOMod | 暴露只读能力快照 `capabilities()`、管线注册与注销、2D 纹理上传与原地压缩替换、离屏 `RenderTarget` 创建、`createEncoder()` 与受控 `NativeInterop`。由 `PublicFlareDeviceView` 隔离实现，调用方无法强转为 `FlareGlHost` |
| `FlareGlHost`（受限内部接口） | 仅 `flare2d-glbridge` 队列回放器与 Sprite 后端 | 持有 `GlBackend`、`GlStateTracker`、`StreamingRingBuffer`、共享静态 Quad EBO（`sharedQuadEbo`）、非持久/兼容回退开关、上下文纪元切换 `onContextRecreated()` 与帧级 `ReplaySession` |
| `CommandEncoder` | 录制线程独占 | 复用堆内 CPU 数据页原地写入普通绘制、共享 Quad 绘制、索引绘制、实例化绘制、多纹理绘制、上传/复制/清除以及受控原生互操作段；封口后禁止再写，产出只读复合 `CommandSegment` |
| `CommandSegment` | 只读交接单元 | 携带封口后的命令流、CPU 数据页引用、可选出口逻辑状态摘要与幂等释放钩子；支持嵌套复合段零展平交接，不要求每段退出都恢复 GL 状态 |
| `ReplaySession` | 仅渲染线程（每帧共享） | 跨连续 `CommandSegment` 维持活跃批次、合并窗口与现代域状态；在遇到冲突的 Legacy 命令、查询或帧尾时刷出挂起批次并按需同步 Legacy 状态 |
| `RenderPassDescriptor` / `RenderPassScope` | `CommandEncoder` 内作用域 | 声明有序颜色附件、深度模板附件、`LoadOp`（Clear / Load / DontCare）与 `StoreOp`（Store / DontCare）、视口与裁剪，校验附件尺寸与格式兼容性 |
| `RenderPipelineDescriptor` | 管线注册时提供 | GLSL 源码（可选 GL 2.1 回退源码）、`Standard2DProfile` 声明、`VertexLayout`、`PrimitiveTopology`、混合/深度/模板/AlphaTest 状态与多纹理槽位声明；真实 GL 编译在渲染线程懒执行 |

### 4.2 三级回放后端（Tier 1 / Tier 2A / Tier 2B）

Flare2D 在 [FlareGlHostImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/host/FlareGlHostImpl.java) 与 [Tier2ReplayHelper](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/host/Tier2ReplayHelper.java) 中内置统一的三级回放后端，取代历史上的 Direct / 固定管线平行变体：

| 层级 | 触发条件 | 渲染实现机制 |
| --- | --- | --- |
| **Tier 1（现代 GL 3.3+）** | 驱动支持 GL 3.3 且未启用兼容回退 | 使用现代 GLSL 330 compatibility 着色器、每管线独立 VAO、`StreamingRingBuffer` 持久映射或非持久线性追加上传、多纹理采样器与预乘归并合批 |
| **Tier 2A（标准 2D 兼容加速）** | 驱动仅支持 GL 1.5～3.2 或开启兼容回退，且管线声明了 `Standard2DProfile`（`SOLID_COLOR` / `TEXTURED_COLOR` / `TEXTURED_COLOR_ALPHA_DISCARD`） | 绕过自定义着色器，复用 Flare2D 共享流 VBO + 共享静态 Quad EBO 与固定功能管线状态进行批量提交；支持 VAO 时启用私有 Tier2 VAO 隔离，无 VAO 时完整捕获并恢复客户端顶点/纹理坐标/颜色数组指针 |
| **Tier 2B（GL 2.1 自定义着色器回退）** | 驱动低于 GL 3.3 且非标准 2D 管线（如自定义特效），管线提供 `ShaderSource` GL 2.1 回退源码 | 使用 GL 2.1 兼容着色器配合私有 VAO 或无 VAO 通用顶点属性保存恢复逻辑执行绘制，保证特种着色器在老旧驱动上行为正确 |

### 4.3 合批规划、预乘归并、4 槽多纹理与延迟合并上传

1. **Alpha / Additive 预乘归并合批与 4 槽多纹理**：
   - 在 `Standard2DPipelines` 与 `FlareGlHostImpl` 中，支持将相邻的标准 Alpha（`SRC_ALPHA, ONE_MINUS_SRC_ALPHA`）与 Additive（`SRC_ALPHA, ONE`）绘制统一切换为预乘混合状态 `BlendMode.PREMULTIPLIED_ALPHA`（`ONE, ONE_MINUS_SRC_ALPHA`），把混合模式编码进顶点槽位属性（`slot | BLEND_MODE_CODE_ALPHA(0)` / `slot | BLEND_MODE_CODE_ADDITIVE(16)`），片段着色器输出 `vec4(c.rgb * c.a, c.a)` 或 `vec4(c.rgb * c.a, 0.0)`，从而在不打乱透明绘制顺序的前提下跨混合模式合批。
   - 标准世界空间 2D 管线与 `ModernSpriteBackend` 的 `QUAD_MULTI` 模式均采用 **4 槽位多纹理着色器**（`uTextures[4]` 配合分支树采样，避免老驱动动态索引采样器数组缺陷），配合**动态模板参考值**（`stencilRefOverride`）减少跨贴图与跨模板对象的切批次数。
2. **`ModernSpriteBackend` 三模式与 2D 仿射矩阵折叠**：
   - `ModernSpriteBackend`（位于 `flare2d-glbridge`）配合 `SpriteBatchPlanner` 与 `SpriteMatrixStack` 处理游戏与第三方模组的 Sprite 流，支持 2D 仿射平移/绕 Z 旋转/缩放折叠，并按驱动能力和状态自动选择三种会话模式：
     - **`INSTANCED`**：16 纹理槽位实例化着色器（48 字节/实例，依赖 `gl_VertexID` 与 `glDrawArraysInstancedBaseInstance`），适用于支持完整现代实例化的独立显卡驱动；
     - **`QUAD_MULTI`**：4 纹理槽位展开 Quad 着色器（24 字节/顶点，共享静态 Quad EBO），内置 Alpha / Additive 预乘归并，绕开部分驱动对纯实例无顶点属性 VAO 和 16 槽位 switch 的缺陷；
     - **`VBO`**：单纹理展开 Quad（20 字节/顶点）+ 静态 Quad EBO 回退路径，供自定义外部着色器或低能力驱动使用。
3. **非持久动态 VBO 与 Deferred Upload（延迟合并上传）**：
   - 当驱动不支持 `ARB_buffer_storage` 持久映射，或 `GlDriverProfile.avoidPersistentBufferMapping()` 主动关闭持久映射时，`StreamingRingBufferImpl` 自动切入动态非持久 VBO 路径：优先以 `glMapBufferRange(GL_MAP_WRITE_BIT | GL_MAP_UNSYNCHRONIZED_BIT)` 按步长对齐线性追加写入，到达尾部时整块 orphan（`glBufferData(null)`）重置游标；若驱动不支持无同步映射，则回退为固定容量 orphan + `glBufferSubData`。
   - 为降低非持久模式下逐小批调用 `glMapBufferRange` / `glUnmapBuffer` 的驱动往返成本，`FlareGlHostImpl`（`deferredBatchWriter`，单块上限 256 批 / 512 KiB）与 `ModernSpriteBackend`（`deferredVbo*`、`deferredQuadMulti*` 以及单批 `VertexArrayBatch` 级 `preUpload*` 预展开）会将多个兼容或异构小批次的顶点先拼装到堆内缓冲区，再一次性通过单次映射写入 GPU 流缓冲并连续发射多次绘制调用。

### 4.4 Windows Intel 核显保护与最小化呈递守护

1. **驱动特征档案（[GlDriverProfile](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/GlDriverProfile.java)）**：
   - 仅精确匹配 Windows 原生 Intel OpenGL ICD（排除 Linux Mesa、Zink、llvmpipe 软件/转换层），自动启用五项保护策略（可通过 `GlBridgeRuntime.configureForceModernPipelineOnIntel` 覆盖测试）：
     - `requireSharedContextLock()`：在主渲染线程任务边界与 `SharedDrawable` aux 原生调用之间加互斥锁，避免并发进入 Intel ICD 导致显存损坏；
     - `avoidClientVertexArrays()`：避开在 VAO 0 上交替提交持久化 VBO 与客户端顶点数组导致的星云/四边形拉伸，批内 `OP_DRAW` 改走 `ImmediateVertexSink`；
     - `avoidInstancedSpriteShader()`：禁用依赖 `gl_VertexID` 的纯实例 Sprite 着色器，改走 VBO / `QUAD_MULTI` + 静态 Quad EBO 路径；
     - `avoidPersistentBufferMapping()`：关闭持久映射缓冲（规避老代次一致性缺陷与 Gen12+ 上 `glFenceSync` 强制刷出停顿），切入非持久动态 VBO + 延迟合并上传；
     - `maxSafeAtlasTextureSize()`：将单张图集纹理安全边长限制为 `4096`（约 85 MiB，避免 8192 平方含 mipmap 在核显共享内存下分配失败）。
2. **最小化与恢复呈递状态机（[DisplayPresentationGuard](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/state/DisplayPresentationGuard.java)）**：
   - 配合 `native-render` 中的 `NativeWindowState`（Win32 `IsIconic` / `IsWindowVisible` / `GetClientRect` 探测），在窗口最小化或 0×0 尺寸期间跳过 `SwapBuffers`（`SKIP_MINIMIZED`）；窗口从最小化恢复后先跳过过渡帧并重绑上下文表面（`SKIP_AND_REBIND`），随后连续 4 帧执行 `glFinish` 并要求主录制线程等待本帧呈递完成（`PRESENT_SYNC`），消除与 Windows DWM / SwapChain 重建之间的竞态撕裂或黑屏。

### 4.5 物理队列与回放器的零展平交接

`RenderQueueImpl` 中的 `RenderFrame` 直接持有有序异构条目（`GlCommand` 与复合 `CommandSegment`）。渲染线程回放一帧时，使用从 `FlareGlHost` 获取的帧级 `ReplaySession`：

- 遇到 `CommandSegment` 时经双层逻辑游标直接连续消费并跨段合批，避免临时中间数组展平拷贝；
- 遇到 `VertexBatchCommand` 等 Legacy 桥接命令时，可现代化的 Sprite 流由 `ModernSpriteBackend` 直接并入活跃会话，需要固定管线或外部着色器的操作按需通知 `ReplaySession` 刷出挂起批次并同步所依赖的 Legacy 状态；
- 遇到受控原生互操作段时，先同步它声明读取的状态，执行结束后接纳确定写入并失效其余受影响字段。

命令段的生命周期为 `写入中 -> 已封口 -> 已交接 -> 回放中 -> 已消费`。提交失败由调用方释放数据页，回放结束或帧丢弃时释放权幂等唯一；挂起续跑时 `ContinuationTask` 独立接管未消费条目、双层游标与完成凭证，原帧安全归还 `FramePool`。

## 5. Legacy 与现代绘制如何共存

### 5.1 三套状态的单一事实源

| 状态 | 唯一维护者 | 职责 |
| --- | --- | --- |
| 录制端模拟状态 | `flare2d-glbridge` 主录制线程（`SimulatedGlState` + `StateDedup`） | 回答可模拟的 `glGet*` 查询与录制期 shadow-state 跨命令去重 |
| 回放端 Legacy 基线 | Flare2D `GlStateTracker`（接收 Bridge 与 `RenderExecutionState` 提交的逻辑效果） | 记录原始调用执行到当前位置应当留下的状态 |
| 回放端实际绑定 | 同一个 `GlStateTracker`（由渲染线程更新） | 记录驱动当前实际绑定，计算最小差分提交 |

**状态治理规则**：
1. 回放端通用状态（纹理与活动单元、混合因子与方程、颜色掩码、程序与 VAO、缓冲、读写 FBO、深度、双面模板与裁剪）全部集中到 `GlStateTracker`。`RenderExecutionState` 不再保存重复镜像字段，仅维护纹理矩阵栈、属性栈、显示列表副作用、程序管线绑定与纹理类型表。
2. **严格区分已知 `0` 与 `unknown`**：遇到外部未知调用导致某字段变为 `unknown`、且现代绘制必须覆写该字段时，覆写前按需执行一次单字段 `glGet` 建立准确基线，再写入现代值。正常经由 Bridge 的路径全程零 `glGet`，杜绝把未知第三方状态误重置为 `0` 或 `false`。
3. 现代绘制临时借用高号物理纹理槽无需改写 Legacy 基线；替代原版绘制所承诺的逻辑效果（例如 Sprite 最后绑定纹理、混合参数、当前颜色）必须写入 Legacy 基线，并延迟到下一位依赖它的消费者前再同步给驱动。
4. 录制端 `StateDedup` 在主线程连续提交非冲突命令时推进 `expectedCommitSeq` 实现跨命令 shadow-state 去重；外部原生写入、aux 辅助线程提交或未知影响会按 `GlDispatch.STATE_IMPACT_*` 局部或全量失效。

### 5.2 Bridge 分类与作用域规则

保持现有紧凑字节流（`VertexStream`），不把每条 GL 调用拆成独立对象：

| 输入 | 处理方式 | 顺序与等待 |
| --- | --- | --- |
| 状态已知且可证明等价的完整 Sprite 与 2D 图元 | 经 `SpriteStreamEmitter` / `ModernSpriteBackend` 或 `CommandEncoder` 转为现代绘制，保留出口逻辑效果 | 经 `ReplaySession` 或 Sprite 会话连续合批 |
| 固定功能操作、外部 Shader、显示列表 | 参数快照留在紧凑 Legacy 字节流段，由 Bridge 解释器按序执行 | 保序回放，不阻塞主线程 |
| `glBegin` 至 `glEnd`、显示列表编译窗口 | 维持完整作用域，区分只编译与编译并执行 | 禁止在作用域内插入状态恢复、现代合批或查询 |
| 可模拟 `glGet*` 与能力常量 | 由 `SimulatedGlState` 或本纪元能力快照直接回答 | 主线程本地返回 |
| 依赖驱动的查询、CPU 立即读像素 | 收齐至查询点的连续前缀，刷出冲突批次后提交前缀与查询 | 仅等待该前缀完成并传播异常，不提前执行后续绘制 |
| PBO 异步读回 | 记录目标缓冲、偏移、范围与像素布局 | 延迟到真正读取数据时同步 |
| 受控原生互操作段（`NativeInterop`） | 在受控入口执行，声明可读、可写与保留的状态和资源；未声明按未知影响处理 | 入口同步依赖，出口接纳确定写入并失效其余受影响字段 |
| 客户端数组与指针 | 在绘制消费时经 `PointerSnapshotGroup` 捕获数据；绑定 VBO/EBO/PBO 时按缓冲偏移解释 | 禁止跨线程借用可能被主线程改写的用户内存 |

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
| 导入资源 | 外部拥有，互操作层记录类型、名称、上下文纪元与代次 | 通过 `TextureDeleteNotifier` 监听删除前通知并释放常驻句柄；同一数字 ID 再次出现递增代次，框架不擅自删除外部资源 |
| 原地更新 | 同一资源身份内的有序内容修改 | 上传、复制、BC7 原地升级与绘制按顺序执行；复用 [TextureResidency](../../modules/features/sso-loading/src/main/java/github/kasuminova/ssoptimizer/common/loading/texture/residency/TextureResidency.java) 待升级信号，防止过早创建不可变 Bindless 句柄 |
| CPU 数据页 | 编码器独占（堆内分配），封口后随段转移所有权 | 最后一位 CPU 消费者读完或未执行段被丢弃后归还 `CommandEncoderPool`；续跑引用的页继续保留 |
| GPU 上传区间 | 渲染线程分配，带偏移、长度、对齐与最后使用点 | 在最后一次引用它的绘制后建立 GPU fence，完成后才允许覆写；不得以帧 Future 推断 GPU 完成 |

**`StreamingRingBuffer` 故障处理策略**：
- 严格区分等待成功、等待超时与 `GL_WAIT_FAILED`，任何情况下绝不覆写未确认完成的持久缓冲区间。
- 遇到 `GL_WAIT_FAILED`：立即删除失效同步对象，记录包含上下文纪元与区间信息的 `ERROR` 日志，抛出受控异常走渲染队列的帧失败恢复路径。
- 遇到等待超时：按有限次数分段重试（每段 1s，最多 10 次）；达到上限仍未完成时记录 `ERROR` 日志，将旧持久缓冲登记进 `retiredPersistentBuffers`（留待销毁或上下文重建时安全释放，不再分配任何新区间），并立刻创建新的可变动态 VBO 承接后续上传。

上下文重建时停止发布旧纪元段，处理未完成查询、续跑与资源释放，重置 `DisplayPresentationGuard`、作废全部管线、缓存与句柄后再发布新纪元能力。

### 6.2 完成事件与续跑所有权

| 事件 | 已保证 | 不可推断 |
| --- | --- | --- |
| 段封口 | 编码结束，内容只读不可变 | 队列已接收 |
| 提交成功 | 队列取得段及数据页所有权 | 渲染线程已执行 |
| 帧间背压锚点完成 | 允许 `swapFramesAndSync` 按帧限流 | 续跑段、CPU 引用与 GPU 区间均已释放 |
| 查询返回或段回放完成 | 对应结果就绪，或该段 CPU 消费结束 | 其他段完成或 GPU 空闲 |
| GPU fence 完成 | fence 之前提交的 GPU 工作结束 | 后续引用也已结束 |

在 `RenderQueueImpl` 中，当帧内命令因依赖未就绪挂起（`SuspendFrameException`）时，`ContinuationTask` 完整接管未消费条目列表、双层段游标、依赖与完成凭证；原帧立即安全归还 `FramePool`，绝不从已回池帧读取引用，也不以原帧 Future 替代尾部完成信号。

### 6.3 等待与失败规则

1. 提交返回成功才转移所有权；整段拒绝时调用方自行释放数据页，严禁双重释放。执行、丢弃、取消与队列关闭均幂等覆盖一次性资源。
2. 区分帧中 `flushFrameSegment` 与帧尾 `swapFramesAndSync`；同步查询只提交并等待自身所需前缀，不覆盖上一帧背压锚点。渲染线程内的合法同步调用原位执行。
3. 保留辅助生产者提交顺序、aux 提交纪元（`AUX_SUBMISSION_EPOCH`）与跨线程 `FrameFence`；禁止渲染线程持锁等待生产者。
4. 续跑游标只指向第一个尚未执行的安全控制点，不重试持有一次性资源且已部分执行的绘制。保留 `GlDispatch.canSubmitOwnedDraw` 作用域限制，并禁止在显示列表编译期提交现代命令段。
5. 异常保留首个根因及清理异常，日志附带帧序号、命令段、指令位置、上下文纪元与资源身份；取消未发布任务并唤醒所有等待者。绝不重跑已产生 Java 副作用的回调。

## 7. 多线程指令构建（P5～P6 及后续演进）

### 7.1 场景切分与冻结提取策略

```text
主线程     按图层扫描，冻结提取 A、B 并预留槽 0、1 -> 执行强屏障模组回调 2 -> 冻结提取 C 并预留槽 3
工作线程   Stride 并行纯编码 1 -> 编码 0 -> 编码 3（同时与主线程安全串行实体重叠）
回放顺序   0 -> 1 -> 2 -> 3
```

1. **战斗图层跨层强屏障调度**：[ModernEntityRenderDispatcher](../../modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/entity/ModernEntityRenderDispatcher.java) 在主线程按 `CombatEngineLayers` 顺序扫描实体，遇到第三方插件或跨层系统渲染器作为强屏障切分；在安全区间内利用 Stride `JobScheduler.executeWithCallerWork` 将现代并行编码与主线程安全串行实体重叠执行，并严格按原始槽位顺序提交 `CommandSegment`。
2. **数据驱动的纯编码**：舰船（`ShipModernEncoder`）、武器（`WeaponModernEncoder`、`WeaponStencilWavePlanner`）、导弹、实弹（`BallisticProjectileEncoder`）、等离子弹、电弧（`EmpArcModernEncoder`）、粒子（`ParticleParallelCoordinator`）、战斗尾迹、引擎尾焰以及 `sso-graphicslib` / `sso-magiclib` 均遵循「主线程冻结只读输入 -> Stride 工作线程独占 `CommandEncoder` 写入堆内 CPU 数据页 -> 按逻辑槽位顺序提交」。
3. **活对象并行的最终处置**：早期在工作线程直接调用活游戏对象 `render()` 并按失败丢弃重录的次级切片路径（旧 `ParallelShipSliceCoordinator` 与 `SecondarySliceRecorder`）已在 0.7.0 审查修订中彻底下线并删除，全面由上述冻结提取与 `ModernEntityRenderDispatcher` 取代。

### 7.2 内存布局与诊断观测

- 每位编码者从 `CommandEncoderPool` 独占获取编码器与堆内 CPU 数据页，跨段合流仅交接 `CommandSegment` 引用，零二次拷贝；GPU 上传全部由渲染线程统一完成，工作线程绝不直接写入 GPU 映射内存。
- 复用 `SharedFrameWorkers` 中的 Stride 工作池并维持帧间背压，不通过积压额外帧换取平均帧率。
- 渲染线程集成 `RenderGpuTimer`（异步硬件 `GL_TIMESTAMP` 查询环）与 `FlareJfrEvents`（`FlareGpuTimingEvent`、`FlareDiagnosticsEvent`），配合 `tools/flare2d-bench/` 离线真实 OpenGL 基准工具定位断批原因、驱动单调用成本与上传耗时。

## 8. 分阶段实施记录与交付状态

每个阶段迁移完成后均在同轮删除被替代的旧执行路径、旧配置与零引用映射常量，并同步删减 [gl-call-audit-allowlist.json](../../gradle/gl-call-audit-allowlist.json) 中的过期条目。

| 阶段 | 代码交付状态 | 验证状态 | 主要交付内容 |
| --- | --- | --- | --- |
| **P0　基线盘点与审计门禁** | 已交付 | 已通过 | 固定源码与双设备基准索引；在 `build-logic` 上线基于 ASM 的 `auditGlCalls` / `reportGlCallAudit` 任务与单元测试；建立精确白名单挂入 `check` 与 `qualityGateLocal` |
| **P1　权限拆分、安全环缓冲与 Sprite/Engine 统一提交** | 已交付 | 已通过 | 拆分公开 `FlareDevice` 与受限 `FlareGlHost`；完善 `StreamingRingBuffer` 超时与 `GL_WAIT_FAILED` 故障处理，支持动态非持久 VBO 线性追加；引入 `ReplaySession`、`CommandEncoder` 原地数据页与统一合批规划；迁入 `ModernSpriteBackend` 与 `EngineNativeExecutor` |
| **P2　声明式 `RenderPass` 与 MRT 验证** | 已交付 | 已通过 | 在 `flare2d.pass` 实现 `RenderTarget`、`RenderPassDescriptor`、`RenderPassScope` 与 `LoadOp` / `StoreOp`；补齐整数顶点属性、`fragDataOutputs`、32 槽位、uniform 缓存与双面模板分离保存恢复；迁移 `DirectMrtRenderer` |
| **P3　合并 Legacy 与现代回放，完成状态去重** | 已交付 | 已通过 | `RenderFrame` 升级为有序异构条目容器，`RenderQueueImpl` 绑定整帧共享的 `ReplaySession`；`VertexArrayBatch` 迁入 `GlBackend` 与 `LegacyFixedFunctionDraw`；删除 `RenderExecutionState` 重合镜像字段；补齐双面模板与混合方程 `INHERIT_EQUATION` 恢复 |
| **P4　全仓绘制规范化、独立 `flare2d-glbridge` 与分离常驻** | 已交付 | 已通过 | 拆出零游戏依赖的独立 `:modules:common:flare2d-glbridge` 库与 `native-render` 原生子模块；渲染线程分离升级为常驻能力并移除 Direct 双轨变体；彻底剔除 `sso-render`、`sso-font`、`sso-save`、`sso-loading` 与专项 SSOMod 中的直接 LWJGL 调用；上线 Flare2D 三级回放后端（Tier 1 / Tier 2A / Tier 2B）；生效白名单压降至 45 类 |
| **P5　无展平复合命令段交接与续跑接管** | 已交付 | 已通过 | `CommandSegment` / `CommandEncoder` 支持复合段与幂等释放；`RenderQueueImpl` 升级为双层逻辑游标与跨段前瞻合批，重构 `ContinuationTask` 独立接管未消费条目、游标与完成凭证；消除冗余 `glFlush` 并修复 `GL32` 零超时轮询、`GL_SYNC_STATUS` 与 aux 提交纪元同步 |
| **P6　冻结提取与渐进式并行编码** | 已交付 | 已通过 | 在 `flare2d.parallel` 建立 `SlotState`、`CommandEncoderPool`、`OrderedSlotBatch` 与 `FrozenFramePlan`；上线 `ModernEntityRenderDispatcher` 与现代实体/粒子/尾迹/引擎并行编码器，彻底移除旧活对象并行录制路径 |
| **0.8～0.9 渲染演进** | 已交付 | 已通过 | 上线 Alpha/Additive 预乘归并合批与 4 槽多纹理、`ModernSpriteBackend` 三模式（`INSTANCED` / `QUAD_MULTI` / `VBO`）与 2D 矩阵折叠、非持久 Deferred Upload 延迟合并上传、Windows Intel 核显保护（`GlDriverProfile`）与最小化恢复同步守护（`DisplayPresentationGuard`）、`DirectBufferPool` 与 `auditDirectBuffers` 硬门禁、`RenderGpuTimer` / `FlareJfrEvents` 诊断与 `tools/flare2d-bench` 离线基准 |
| **P7（远期备选）　局部 RenderGraph 评估** | 未启动 | 未开始 | 仅针对附件关系完整声明的光照/后处理区间对照顺序 Pass |
| **P8（远期备选）　独立纯现代 Vulkan 后端** | 未启动 | 未开始 | 在纯现代子集上评估独立后端可行性 |

### 8.1 构建期规范审计规则

- **GL 调用审计**：实现位于 [GlCallBytecodeScanner.kt](../../build-logic/src/main/kotlin/sso/GlCallBytecodeScanner.kt)、[GlCallAuditModel.kt](../../build-logic/src/main/kotlin/sso/GlCallAuditModel.kt)、[AuditGlCallsTask.kt](../../build-logic/src/main/kotlin/sso/AuditGlCallsTask.kt) 与 [GlCallAuditPlugin.kt](../../build-logic/src/main/kotlin/sso/GlCallAuditPlugin.kt)。白名单 [gl-call-audit-allowlist.json](../../gradle/gl-call-audit-allowlist.json) 精确到顶层类全限定名，构建期双向校验未授权新增调用与过期条目，并对 `:modules:features:sso-render` 额外禁止引用 `org/lwjgl/opengl/` 与 `mirror/`。
- **直接内存审计**：实现位于 [AuditDirectBuffersTask.kt](../../build-logic/src/main/kotlin/sso/AuditDirectBuffersTask.kt)，禁止白名单外任何生产类直接分配堆外缓冲或绕过 `DirectBufferPool` 私建 `Arena`。
- 可随时执行 `./gradlew auditGlCalls`、`./gradlew reportGlCallAudit` 与 `./gradlew auditDirectBuffers`。

## 9. 验证设计与性能遥测

### 9.1 验收场景矩阵

单元测试严格遵守项目规范，仅覆盖算法与结构解析逻辑（状态差分、未知基线读取决策、预乘与动态模板合批判定、Tier 2 回放状态机、段顺序与槽位状态机、环形偏移分配、驱动档案与最小化呈递状态机、字节码审计扫描与白名单解析），放在所属模块的 `src/test/` 下。

| 编号 | 构造方式 | 通过证据 |
| --- | --- | --- |
| T1　绘制与合批 | 固定输入，连续绘制半透明与 Additive A、B、A，覆盖 4 槽多纹理、预乘归并、动态模板与兼容/不兼容切片边界 | 串行对照与目标像素一致；兼容切片边界不强制切批，记录每次切批原因 |
| T2　可见状态 | 执行第 5.3 节序列，叠加活动纹理单元切换、未知初值、颜色与混合继承 | 返回 B，后续分别采样 B、C；未知初值覆写前精确读取驱动值，无误重置为 `0`；已知查询无新增阻塞 |
| T3　附件与查询 | 多附件加双面模板遮罩，切换不同读写 FBO，交替使用 CPU 读回、PBO 延迟消费与原生段 | 读回对应位置的附件内容，后续写入不提前；记录前缀提交范围与等待时间 |
| T4　旧接口兼容 | 覆盖开放图元、嵌套属性栈、显示列表两种编译模式、客户端数组复用与缓冲偏移 | 对照像素、current 属性、GL 错误与列表副作用；数组绘制后修改不污染已捕获内容 |
| T5　资源代次与环缓冲 | 交错绘制、局部上传、BC7 升级、删除、数字 ID 复用、上下文重建；缩小环形容量迫使回绕，注入 GPU 超时与 `GL_WAIT_FAILED`，验证非持久 Deferred Upload | 旧绘制读旧内容、新绘制读新内容；`GL_WAIT_FAILED` 准确报帧失败，超时后废弃旧持久缓冲并切动态 VBO，绝不覆写 GPU 在读区间 |
| T6　失败、续跑与最小化恢复 | 交替辅助上下文写入与主线程查询，延迟 fence、拒绝提交、模拟异常与队列关闭；反复最小化与恢复窗口 | 已执行部分不重放，未消费数据页只释放一次；`DisplayPresentationGuard` 正常触发跳过与 4 帧恢复同步，无黑屏或撕裂 |
| T7　并行与副作用 | 固定输入与随机种子，打乱工作线程完成顺序并插入强屏障回调与同步查询 | 回调次数与顺序与串行一致，后续提取读取到修改值，查询不等待未来槽位，重复运行无死锁 |
| T8　装配与三级后端 | Windows、Linux 发行装配，覆盖 Tier 1 / Tier 2A / Tier 2B、Windows Intel 驱动保护模式、专项 SSOMod 启停与窗口重建 | 无重复类定义或链接错误；各级回放后端像素一致，常驻分离模式运行稳定 |
| T9　性能对照 | 离线运行 `tools/flare2d-bench` 四组微基准 + 同设备交替运行游戏 `sb_modded_std` 1000 DP 混战 | 记录每轮原始帧时间、中位数与波动范围，区分主线程、回放、GPU 时间与上传字节开销 |

模块算法测试与门禁命令：

```bash
./gradlew -p build-logic test
./gradlew :modules:common:flare2d:test :modules:common:flare2d-glbridge:test :modules:features:sso-render:test
./gradlew :modules:features:sso-font:test :mods:sso-graphicslib:test :mods:sso-magiclib:test
./gradlew auditGlCalls auditDirectBuffers
```

### 9.2 遥测维度

沿用 [Bench 工具](../../tools/bench/README.md) 同机交替对照流程（至少三对样本评估波动，不做单轮最佳值验收），并结合 `RenderGpuTimer`、`FlareJfrEvents` 与 `tools/flare2d-bench/` 排查回归：

| 维度 | 采集指标 | 重点排查的退化 |
| --- | --- | --- |
| 线程 | 提取、编码、最长任务、汇合等待、队列背压、回放与 GPU 硬件时间戳 | 主线程减负却把成本转嫁给回放或拉高输入延迟 |
| 命令 | 逻辑绘制数、实际提交数、切批原因、跨片合批率、段数与状态恢复次数 | 碎片化切批或频繁退出/重入现代域 |
| Legacy | 转换、保序解释、原生段、模拟查询命中、同步查询次数与等待耗时 | 低频未知调用引发整帧阻塞或高频 `glGet` |
| 内存 | 每帧复制与上传字节、堆内数据页峰值、直接内存池峰值、环形回绕与 GPU fence 等待 | 重复打包、数据页泄漏或意外降级到 `glBufferSubData` |
| 玩家体验 | 帧时间 P50 / P95 / P99、1% Low、长帧数与战斗推进速度 | 均帧提升但交火尖刺加剧 |

## 10. 评审决策记录

本节记录评审中确认并已全部实装的核心架构决定；后续若需调整其中任何一项，须先补充反例或实测证据并同步更新本文档。

| 编号 | 评审议题 | 最终结论 | 关联阶段 | 验收依据 |
| --- | --- | --- | --- | --- |
| R1 | 目标范围与 Vulkan 预留深度 | 本轮覆盖 P0～P6 与 0.8～0.9 渲染演进；现代接口做轻量 GL 隔离（框架枚举与强类型句柄，着色器维持 GLSL）；P7 RenderGraph 与 P8 Vulkan 列为远期备选 | P0～P6 | 第 4 节接口清单与编译验证 |
| R2 | 物理队列与回放器对接方式 | 由 Flare2D 提供帧级 `ReplaySession` 与复合 `CommandSegment`，`RenderFrame` 持有有序异构条目（`GlCommand` 与复合 `CommandSegment`）配合双层游标实现零展平跨段合批与续跑接管，不将全量 Legacy 桥接方法并入 `CommandSegment` | P1～P5 | T1、T4、T6、T9 |
| R3 | 数据页、多纹理与非持久上传模型 | 编码器原地写入可复用堆内 CPU 数据页消除二次拷贝；普通绘制由回放期统一合批并支持 4 槽多纹理与预乘归并；非持久动态 VBO 启用 Deferred Upload 延迟合并上传降低驱动映射次数 | P1、P2、P4、0.8～0.9 | T1、T5、T9 |
| R4 | 重复状态与 `unknown` 恢复策略 | 删除 `RenderExecutionState` 重合镜像字段，统一以 `GlStateTracker` 为回放端唯一事实源；内部原生段显式声明状态影响；遇到 `unknown` 且现代绘制必须覆写时，覆写前按需单字段 `glGet` 一次建立准确基线 | P1～P3 | T2、T3、T4 |
| R5 | SSOMod 与业务层 API 权限边界 | 拆分公开 `FlareDevice` 与受限宿主接口 `FlareGlHost`，`sso-render` 经 `auditGlCalls` 硬禁止直接调用 `org.lwjgl.opengl.*` 与 `mirror.*` | P1、P4 | 编译期类型边界 + `auditGlCalls` |
| R6 | 并行编码与活对象并行处置 | 全部采用主线程冻结提取与 Stride 纯编码（`ModernEntityRenderDispatcher`、`flare2d.parallel`）；原活对象并行录制路径已彻底删除 | P5、P6 | T7、T9、JFR 热点报告 |
| R7 | GPU fence 故障、硬件兼容与审计策略 | `StreamingRingBuffer` 遇 `GL_WAIT_FAILED` 抛异常走帧失败，遇超时废弃旧持久缓冲并切动态 VBO；硬件与 Windows Intel 兼容由三级回放后端、`GlDriverProfile` 与 `DisplayPresentationGuard` 统一处理；`auditGlCalls` 与 `auditDirectBuffers` 挂入 `check` | P0、P1、P4、0.8～0.9 | T5、T6、T8、构建审计门禁 |
