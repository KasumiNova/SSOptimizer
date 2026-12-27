package github.kasuminova.ssoptimizer.common.runtime;

/**
 * 由 {@code LayeredRendererFastMixin} 实现的轻量脏层刷新接口，
 * 供 0.98 渲染调度器在直接读取 {@code LayeredRenderer.layers} 前完成延迟批量删除压缩。
 */
public interface LayeredRendererDirtyFlusher {
    void ssoptimizer$flushDirtyLayer(Enum<?> layer);
}
