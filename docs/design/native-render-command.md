# Native 渲染命令化与录制链路降载设计（演进记录）

> **当前状态（v0.9.3）：设计一与设计三已纳入 `:modules:common:flare2d-glbridge` 长期运行，设计二的 C++ JNI 批量绘制已被 Flare2D `CommandEncoder` / `CommandSegment` 体系全面取代** · 2026-12-30
>
> 本文档记录分离模式早期针对三组热点（LWJGL `ThreadLocal` 能力查找、引擎渲染 Java 回退、顶点流缓冲池跨核竞争）提出的降载方案，并逐项说明各项设计在 `v0.9.3` 源码中的最终归宿。

## 1. 历史背景与三组原始热点

早期战斗场景性能采样（渲染线程分离模式）曾暴露三组相关热点：

1. **渲染线程 LWJGL 能力查找**：`RealSyncOpsImpl` 调用 `GL42.glMemoryBarrier` 与 `GL32` 同步方法时，每次调用都会经 `GLContext.getCapabilities()` 做 `ThreadLocal.get` 取函数指针。
2. **引擎渲染退回逐条录制**：早期分离模式下主线程无 GL 上下文，旧版 C++ JNI 引擎合批链路被整体关闭，退回每个 pass 逐条录制 `glBegin` / `glEnd` 的高开销路径。
3. **顶点流缓冲池跨核竞争**：渲染线程归还与主线程借出全部经过全局 MPMC 队列，高频小批次放大了原子计数与缓存行争用。

## 2. 设计一：渲染线程原生同步基座（已保留并迁入 `flare2d-glbridge`）

### 2.1 原生库位置与 glad 初始化

- 原生同步子模块 `native-render` 已随桥接层迁入 [modules/common/flare2d-glbridge/native/](../../modules/common/flare2d-glbridge/native/)，构建产物为 `libssoptimizer_render.so` / `ssoptimizer_render.dll`，仅包含四个精简 C++ 源文件：
  - `glad.cpp`（只加载实际调用的少数 GL 符号）
  - `ssoptimizer_gl_init.cpp`（`nativeRenderAbiVersion` 与幂等 `nativeInitGl`）
  - `ssoptimizer_sync_ops.cpp`（`fenceSync`、`waitSync`、`clientWaitSync`、`deleteSync`、`memoryBarrier` 与支持性探测）
  - `ssoptimizer_window_state.cpp`（供 Windows `DisplayPresentationGuard` 使用的最小化窗口状态探测 `NativeWindowState`）
- 加载与初始化入口已从旧 `NativeRuntime` 迁至 [GlBridgeNativeRuntime](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/runtime/GlBridgeNativeRuntime.java)，由与 `NativeSyncOpsImpl`、`NativeWindowState` 相同的系统类加载器加载原生库，避免跨类加载域 JNI 符号解析问题。
- 渲染线程在 `RenderQueueImpl.renderLoop` 启动上下文后调用 `GlBridgeNativeRuntime.ensureQueueGlReady()` 完成一次 glad 加载并缓存结果；若初始化失败则记录日志并继续使用 `RealSyncOpsImpl`（LWJGL 路径）。

### 2.2 `NativeSyncOpsImpl`

- 位于 [NativeSyncOpsImpl.java](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/memory/NativeSyncOpsImpl.java)，实现 `RealSyncOps` 接口，将 `fenceSync`、`waitSync`、`clientWaitSync`、`deleteSync`、`memoryBarrier` 经单次 JNI 直接派发到 glad 函数指针（sync 句柄以 `long` 传递），消除热点路径的 LWJGL `ThreadLocal` 查找；`getSyncStatus` 委托给 `GL32C.glGetSynci`，`flush` 委托给 `GL11.glFlush`。
- 渲染线程 glad 就绪且 `NativeSyncOpsImpl.isSupported()` 返回 `true` 后，经 `BridgeSupport.installSyncOps` 替换默认的 `RealSyncOpsImpl`。

## 3. 设计二：从 `NativeRenderCommand` 到 Flare2D `CommandSegment`（已被现代管线取代）

### 3.1 历史方案回顾

早期阶段曾提出定义 `NativeRenderCommand` 与 `NativeRenderExecutor`，让录制线程将引擎批次写入池化 direct 缓冲，渲染线程再调用 C++ `EngineBatchNative.nativeFlushBatch` 执行绘制，并计划将 `SpriteBatchNative`、`ParticleBatchHelper` 与 `TexturedStripRenderHelper` 陆续接入同一套 JNI 通道。

### 3.2 v0.9.3 现行取代方案

随着 Flare2D 统一渲染架构（P1～P6）完成，整套 C++ JNI 批量绘制链路（`EngineBatchNative`、`SpriteBatchNative`、粒子 C++ 绘制层）及其旧系统开关（`-Dssoptimizer.render.shipengine.queue`）均已彻底删除，由更通用的纯 Java 声明式现代管线取代：

- **引擎绘制**：[EngineNativeExecutor](../../modules/features/sso-render/src/main/java/github/kasuminova/ssoptimizer/common/render/engine/EngineNativeExecutor.java) 不再编码到堆外快照缓冲走 JNI，而是通过 `Standard2DPipelines.encoderPool()` 获取独占 `CommandEncoder`，将条带、核心与辉光实例写入堆内 CPU 数据页（`encoder.drawQuads(...)`），封口为 `CommandSegment` 提交给 `BridgeSupport.submitCommandSegment(...)`。渲染线程通过 Flare2D `ReplaySession` 统一回放，自动享受 Tier 1 / Tier 2A / Tier 2B 三级后端、4 槽多纹理、预乘归并合批与非持久延迟合并上传。
- **精灵、粒子、尾迹、条带与字体**：全部已迁入 Flare2D `CommandEncoder` / `CommandSegment` 或 `ModernSpriteBackend`；`sso-render` 经 `auditGlCalls` 硬门禁保证零直接 OpenGL 调用。
- **缓冲池归属**：旧 `BufferSnapshotPoolImpl` 已重整为 `sso-util` 的 `BufferSnapshotPool`，底层统一委托给 `DirectBufferPool`，通过 `DirectBufferLease` 确定性释放原生内存。
- **`NativeRenderCommand` 接口现状**：[NativeRenderCommand](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/queue/NativeRenderCommand.java) 在 `flare2d-glbridge` 中仅保留为极简标记接口（继承 `GlCommand`，约定不得同时实现 `MergedBatchCommand`、不得在显示列表编译窗口入队），当前仓库生产代码已无实现类。

## 4. 设计三：顶点流缓冲 SPSC 返还通道（已实现并强化）

[VertexStreamBufferPool](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/batch/VertexStreamBufferPool.java)（现位于 `:modules:common:flare2d-glbridge`）在原始 SPSC 返还通道基础上进一步演化为四级分配与按桶隔离架构：

1. **按 2 的幂分 14 个独立桶**：覆盖 `512 B` 到 `4 MiB`（`MIN_CAPACITY = 512`，`MAX_CAPACITY = 4 MiB`），大桶（`>= 64 KiB`）总保留上限单独约束为 `16 MiB`，防止大块数组挤占小块热工作集；全池总保留字节严格受 `MAX_TOTAL_POOLED_BYTES = 128 MiB` 限制。
2. **L1 线程本地按桶分栈**：每个线程按桶独立维护本地缓存栈（主录制线程走无 `ThreadLocal` 开销的 `primaryCache` 快速路径），避免不同尺寸互相驱逐，O(1) 弹出无需跨线程内存屏障。
3. **L2 来源线程 SPSC 返还队列**：每个 `RecordingContext` 持有有界 `SpscArrayQueue<byte[]>`（容量已由初版的 `32` 扩大至 `RETURN_INBOX_CAPACITY = 2048`）。渲染线程执行完 `VertexBatchCommand` 后优先将缓冲 `offer` 回来源线程的 inbox（单生产者对单消费者，无 CAS）；inbox 已满时才回退到全局池 `release`。
4. **L3 全局 MPMC 批量补货与 L4 新建**：L1 与 L2 未命中时，从全局 `MpmcUnboundedXaddArrayQueue` 对应桶批量补货并按整批合并更新 `inFlight` 与 `peakInFlight` 原子计数，大幅削减跨核原子争用；全局池为空时再分配新数组。
5. **精确容量裁剪语义**：保留逐次检查每桶保留上限与全局 128 MiB 字节上限的精确行为，不采用近似采样丢弃。

相关算法单元测试位于 `:modules:common:flare2d-glbridge` 的 `VertexStreamBufferPoolTest`、`VertexStreamGrowthAccountingTest` 与 `VertexStreamTest`。
