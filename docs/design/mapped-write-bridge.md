# 持久映射有序写入桥（mapped-write-bridge，历史设计归档）

> **当前状态（v0.9.3）：写入桥已移除，仓库仅保留映射生命周期登记表 `RealMappingRegistry`** · 2026-12-30
>
> 本文档原为针对第三方模组直写持久映射 VBO 竞争问题的专项设计记录。随着项目确立「禁止按第三方模组编写专用注入与特化分支」的架构原则，早期的第三方模组 Mixin 注入、`MappedWriteBridge`、`MappedWriteBridgeImpl`、`FrameEndMarkerHook` 及其配套测试均已从代码库彻底移除。
>
> 现行代码保留了两个相关基础设施：
> 1. 位于 `:modules:common:flare2d-glbridge` 的 [RealMappingRegistry](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/memory/RealMappingRegistry.java)，继续在 `GL30.glMapBufferRange`、`GL15.glUnmapBuffer` 与 `BufferMapEmulator` 处追踪真实持久映射的生命周期失效；
> 2. SSO 自身与内置 SSOMod 的全部现代缓冲上传统一交由 Flare2D [StreamingRingBufferImpl](../../modules/common/flare2d/src/main/java/github/kasuminova/flare2d/memory/StreamingRingBufferImpl.java) 管理，通过 `RingOffsetAllocator` 帧级 GPU fence 隔离持久映射区间，并在不支持持久映射或 Windows Intel 驱动上切换为非持久动态 VBO 与延迟合并上传，从根源上消除跨帧并发写竞争。

以下内容作为历史问题分析与并发同步设计参考保留。

## 1. 历史背景与问题根因

在渲染线程分离的流水线模式下，当渲染线程正在回放第 N 帧绘制命令时，逻辑线程已经开始推进第 N+1 帧。如果某个调用方持有 `GL_MAP_WRITE_BIT | GL_MAP_PERSISTENT_BIT` 真实映射指针并直接在逻辑线程向该内存写入数据，这类写入不经过任何 OpenGL 调用，桥接录制层无法感知，从而导致 GPU 正在读取的在用缓冲与 CPU 写入并发竞争，表现为画面中偶发大面积三角形撕裂或闪烁。

历史外部回归样本中，BoxUtil 1.6.0 的静态尾迹内存池（`BUtil_StaticTrailMemoryPool`）曾暴露过这一典型跨帧写入竞争现象。

## 2. 历史流内有序上传设计（已移除）

当时的解决思路是将逻辑线程的直接映射写入改为两阶段提交：

1. **写入侧隔离**：写入方不再直接写入 GPU 映射指针，而是写入与映射等容的 CPU 暂存缓冲；写入结束后通过 `MappedWriteBridge.submitOrderedWrite` 将快照（由 `BufferSnapshotPool` 分配）、映射令牌与当前帧序号排入渲染队列。
2. **渲染线程执行顺序控制**：
   - **帧序检查**：若 `fullyExecutedSeq < frameSeq - 1`，说明上一帧因依赖未就绪被挂起进续跑任务，此时抛出 `SuspendFrameException` 挂起本帧重排，且该判断位于归还快照的 `finally` 保护之外，防止重试期间快照被提前归还造成别名污染。
   - **生命周期令牌校验**：提交后到执行前，映射可能因 VBO 扩容或销毁而失效；校验令牌失效时跳过写入并记录 `WARN` 日志。
   - **GPU 帧尾 Fence 等待**：等待上一帧帧尾发布的真实 `GL_SYNC_GPU_COMMANDS_COMPLETE` fence 完成（超时跳过并记录 `WARN`），确认 GPU 读完上一帧数据后再拷贝字节到持久映射内存。
   - **内存可见性屏障**：对非相干持久映射执行 `glMemoryBarrier(GL_CLIENT_MAPPED_BUFFER_BARRIER_BIT)`，确保 CPU 写入对后续 GPU 绘制可见。
3. **帧尾 Fence 发布（已移除的 `FrameEndMarkerHook`）**：仅在通道被首次使用时启用，在每帧末尾追加标记命令并维护 `latest` / `retiring` 双槽隔代删除 fence，未启用时零开销。

## 3. 现行保留组件与替代方案（v0.9.3）

### 3.1 保留的映射生命周期登记表：`RealMappingRegistry`

[RealMappingRegistry](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/memory/RealMappingRegistry.java) 现位于 `:modules:common:flare2d-glbridge`，维护 `(bufferId -> List<Token>)` 与 `(ByteBuffer -> Token)` 的双向索引：

- **登记点**：[GL30.java](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/mirror/GL30.java) 在 `glMapBufferRange` 走真实映射返回时调用 `RealMappingRegistry.track(bufferId, mapped)`；
- **失效点**：[GL15.java](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/mirror/GL15.java) 在执行真实 `glUnmapBuffer` 前调用 `RealMappingRegistry.invalidateBuffer(...)`，[BufferMapEmulator.java](../../modules/common/flare2d-glbridge/src/main/java/github/kasuminova/flare2d/bridge/opengl/memory/BufferMapEmulator.java) 在 `onDeleteBuffer` 与 `onBufferData`（存储重建）时同步失效对应缓冲令牌；
- **重置点**：上下文重建时随桥接状态一并重置。

### 3.2 现行流式缓冲安全写入机制：Flare2D `StreamingRingBuffer`

SSO 自身渲染模块与内置 SSOMod 不再在主录制线程持有任何 GPU 映射指针：

- 录制线程与 Stride 工作线程仅向 `CommandEncoder` 的堆内 CPU 数据页写入顶点或实例数据；
- 渲染线程在回放期通过 `StreamingRingBufferImpl` 独占写入 GPU 缓冲：
  - 持久映射路径由 `RingOffsetAllocator` 将环形缓冲切分为多段（默认 24 MiB / 4 段），在回绕复用旧段前等待对应 GPU fence 完成；若遇到 `GL_WAIT_FAILED` 直接报错走帧失败通道，若等待超时则废弃旧持久缓冲并切换到新的可变动态 VBO，绝不覆写 GPU 正在读取的内存；
  - 非持久路径（如 Windows Intel 核显或无 `ARB_buffer_storage` 驱动）使用 `GL_MAP_UNSYNCHRONIZED_BIT` 线性追加 + 满尾 orphan，配合 `FlareGlHostImpl` 与 `ModernSpriteBackend` 的延迟合并上传消除高频映射开销。

相关算法单元测试现位于 `:modules:common:flare2d` 的 `RingOffsetAllocatorTest` 与 `StreamingRingBufferDynamicTest`，以及 `:modules:common:flare2d-glbridge` 的 `BufferMapEmulatorTest`。
