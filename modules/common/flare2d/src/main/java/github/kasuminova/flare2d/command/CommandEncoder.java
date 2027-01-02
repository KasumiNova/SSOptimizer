package github.kasuminova.flare2d.command;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.function.Consumer;

/**
 * 录制线程独占的现代绘制命令编码器。
 *
 * <p>编码器维护可复用的 CPU 数据页：通过 {@link InstanceWriter} 允许调用方在数据页内原地打包顶点或实例数据，
 * 避免中间数组二次拷贝。调用 {@link #seal()} 后进入只读封口态，禁止继续写入，直至消费完成后调用 {@link #reset()} 复用。
 */
@ExperimentalFlareApi
public interface CommandEncoder {

    /**
     * 纹理 ID 哨兵值：表示采样当前兼容域纹理单元 0 上已绑定的 2D 纹理，不改写兼容域纹理绑定。
     */
    int TEXTURE_INHERIT_LEGACY = -1;

    /**
     * 在编码器预留的 CPU 数据页区间内原地写入顶点或实例字节的回调。
     */
    @FunctionalInterface
    interface InstanceWriter { void write(ByteBuffer dst, int byteOffset); }

    /**
     * 预留连续 CPU 数据页空间并原地编码一条实例化绘制条目。
     * 若 {@code writer} 抛出异常，不推进写游标也不追加条目，编码器维持调用前状态。
     */
    void drawInstanced(
                       RenderPipeline pipeline,
                       @Nullable BlendMode blendOverride,
                       int textureId,
                       int instanceCount,
                       InstanceWriter writer
    );

    /**
     * 从已有字节数组复制并编码一条实例化绘制条目。
     */
    void drawInstanced(
                       RenderPipeline pipeline,
                       @Nullable BlendMode blendOverride,
                       int textureId,
                       byte[] instanceData,
                       int offset,
                       int byteLength,
                       int instanceCount
    );

    /**
     * 预留连续 CPU 数据页空间并原地编码一条显式多纹理绑定表的实例化绘制条目（不做自动分槽）。
     */
    void drawInstanced(
                       RenderPipeline pipeline,
                       @Nullable BlendMode blendOverride,
                       int @Nullable [] textures,
                       int textureCount,
                       int instanceCount,
                       InstanceWriter writer
    );

    /**
     * 开启一条声明式渲染通道。同一编码器内禁止嵌套开启通道，且封口前必须调用 {@link #endRenderPass()}。
     */
    void beginRenderPass(RenderPassDescriptor descriptor);

    /**
     * 结束当前已开启的渲染通道。
     */
    void endRenderPass();

    /**
     * 返回当前是否处于已开启的渲染通道内。
     */
    boolean isInRenderPass();

    /**
     * 预留连续 CPU 数据页空间并原地编码一条非实例化顶点数组绘制条目。
     */
    void drawArrays(
                    RenderPipeline pipeline,
                    @Nullable BlendMode blendOverride,
                    int textureId,
                    int vertexCount,
                    InstanceWriter writer
    );

    /**
     * 预留连续 CPU 数据页空间并原地编码一条显式多纹理绑定表的非实例化顶点数组绘制条目。
     */
    void drawArrays(
                    RenderPipeline pipeline,
                    @Nullable BlendMode blendOverride,
                    int @Nullable [] textures,
                    int textureCount,
                    int vertexCount,
                    InstanceWriter writer
    );

    /**
     * 预留连续 CPU 数据页空间并原地编码一条四边形索引绘制条目（每四边形 4 个顶点，使用设备共享静态 Quad EBO 自动展开为三角形）。
     */
    void drawQuads(
                   RenderPipeline pipeline,
                   @Nullable BlendMode blendOverride,
                   int textureId,
                   int quadCount,
                   InstanceWriter writer
    );

    /**
     * 从已打包好的交错顶点字节数组直接复制并编码一条四边形索引绘制条目（免回调分配与逐顶点写入）。
     */
    void drawQuads(
                   RenderPipeline pipeline,
                   @Nullable BlendMode blendOverride,
                   int textureId,
                   byte[] vertexData,
                   int offset,
                   int byteLength,
                   int quadCount
    );

    /**
     * 预留连续 CPU 数据页空间并原地编码一条显式多纹理绑定表的四边形索引绘制条目。
     */
    void drawQuads(
                   RenderPipeline pipeline,
                   @Nullable BlendMode blendOverride,
                   int @Nullable [] textures,
                   int textureCount,
                   int quadCount,
                   InstanceWriter writer
    );

    /**
     * 预留连续 CPU 数据页空间并原地编码一条索引绘制条目（顶点数据来自数据页，索引由调用方指定 EBO）。
     */
    void drawIndexed(
                     RenderPipeline pipeline,
                     @Nullable BlendMode blendOverride,
                     int textureId,
                     int elementBufferId,
                     int indexCount,
                     int indexType,
                     long indicesOffset,
                     int vertexCount,
                     InstanceWriter writer
    );

    /**
     * 预留连续 CPU 数据页空间并原地编码一条显式多纹理绑定表的索引绘制条目。
     */
    void drawIndexed(
                     RenderPipeline pipeline,
                     @Nullable BlendMode blendOverride,
                     int @Nullable [] textures,
                     int textureCount,
                     int elementBufferId,
                     int indexCount,
                     int indexType,
                     long indicesOffset,
                     int vertexCount,
                     InstanceWriter writer
    );

    /**
     * 录制一条指定管线的 1 分量浮点 Uniform 更新命令。
     */
    void uniform1f(RenderPipeline pipeline, String uniformName, float x);

    /**
     * 录制一条指定管线的 2 分量浮点 Uniform 更新命令。
     */
    void uniform2f(RenderPipeline pipeline, String uniformName, float x, float y);

    /**
     * 录制一条指定管线的 4 分量浮点 Uniform 更新命令。
     */
    void uniform4f(RenderPipeline pipeline, String uniformName, float x, float y, float z, float w);

    /**
     * 录制一条指定管线的 4x4 列主序浮点矩阵 Uniform 更新命令（录制期拷贝 16 个 float 快照）。
     */
    void uniformMatrix4f(RenderPipeline pipeline, String uniformName, float[] matrix16);

    /**
     * 预留连续 CPU 数据页空间并录制一条缓冲子区间更新命令。
     */
    void uploadBuffer(
                      int target,
                      int bufferId,
                      long dstOffset,
                      int byteLength,
                      InstanceWriter writer
    );

    /**
     * 录制一条 GPU 缓冲区到缓冲区的子区间复制命令。
     */
    void copyBuffer(int srcBufferId, long srcOffset, int dstBufferId, long dstOffset, long byteLength);

    /**
     * 录制一条帧缓冲像素读回命令，目标缓冲必须为直接 {@link ByteBuffer}。
     */
    void readPixels(int x, int y, int width, int height, int format, int type, ByteBuffer dst);

    /**
     * 推进回放期的动态模板参考值（{@code 1..maxRef}），供后续启用了 {@code dynamicStencilRef} 的管线共享同一裁剪区域。
     * 录制期不依赖全局状态，支持多线程 worker 并发调用；回放期在参考值耗尽或跨过兼容域模板修改时自动执行全屏模板清零。
     */
    void nextStencilRef();

    /**
     * 在当前逻辑位置插入一条兼容域动作；回放时先刷出挂起的现代合批并还原兼容域状态后再执行。
     * 禁止在开放的渲染通道内调用。
     */
    void recordLegacy(Runnable legacyAction);

    /**
     * 登记一条推迟至离开现代域前再执行的兼容域退出动作，调用本身不打断当前现代合批，也不立即切回兼容域。
     *
     * <p>若 {@code mergeKey} 非空，且回放器尚未退出到兼容域前已登记过同一引用键（按 {@code ==} 判定），
     * 则用本次 {@code exitAction} 替换旧条目并移至队列末尾；当回放器即将执行常规兼容域动作、显式调用
     * {@link github.kasuminova.flare2d.host.ReplaySession#ensureLegacy()} 或采样继承兼容域的纹理
     * （{@link #TEXTURE_INHERIT_LEGACY}）时，先刷出挂起批次并切回兼容域，再依次执行所有待执行退出动作。
     * 禁止在开放的渲染通道内调用。
     */
    default void recordDeferredLegacyExit(final @Nullable Object mergeKey, final Runnable exitAction) {
        recordLegacy(exitAction);
    }

    /**
     * 在当前逻辑位置插入一条外部宿主载荷（例如兼容桥命令），由宿主回放器消费；
     * 若命令段在消费前被中止或丢弃，将调用 {@code onDiscard} 归还该条目持有的资源。
     * 同一编码器仅允许录制外部载荷与子命令段（复合段），不得与常规绘制或资源命令混录。
     */
    void recordExternal(Object payload, @Nullable Consumer<Object> onDiscard);

    /**
     * 在当前逻辑位置追加一个已封口的子命令段，所有权随外层命令段转移；
     * 若外层命令段被中止或丢弃，将自动释放尚未消费的子命令段。
     * 同一编码器仅允许录制外部载荷与子命令段（复合段），不得与常规绘制或资源命令混录。
     */
    void appendSegment(CommandSegment child);

    /**
     * 返回当前是否尚未录制任何条目。
     */
    boolean isEmpty();

    /**
     * 返回当前已录制的条目数。
     */
    int entryCount();

    /**
     * 返回编码器是否处于已封口只读态。
     */
    boolean isSealed();

    /**
     * 封口当前编码内容并返回只读 {@link CommandSegment}。
     * 封口后禁止继续写入，重复调用返回同一只读视图直至 {@link #reset()}。
     */
    CommandSegment seal();

    /**
     * 封口当前编码内容并返回只读 {@link CommandSegment}，同时绑定一次性释放回调。
     * 当消费者回放完毕、异常中止或丢弃该段并调用 {@link CommandSegment#release()} 时，{@code onRelease} 恰好执行一次。
     * 仅允许在未封口状态调用；若编码器已封口，调用此重载会抛出 {@link IllegalStateException}。
     */
    CommandSegment seal(@Nullable Runnable onRelease);

    /**
     * 返回当前数据页已分配的字节容量（尚未写入二进制数据的编码器返回 0）。
     */
    int dataPageCapacity();

    /**
     * 清空已录制条目并解除封口状态，保留内部数据页容量供下一轮复用。
     */
    void reset();

    /**
     * 创建新的独占命令编码器。
     */
    static CommandEncoder create() {
        return new CommandEncoderImpl();
    }

    /**
     * 创建指定初始条目容量与初始数据页容量的独占命令编码器（数据页按需懒分配）。
     */
    static CommandEncoder create(final int initialEntryCapacity, final int initialDataCapacity) {
        return new CommandEncoderImpl(initialEntryCapacity, initialDataCapacity);
    }

}
