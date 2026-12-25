package github.kasuminova.ssoptimizer.common.runtime;

/**
 * 供渲染层在直接遍历 {@code LayeredRenderer.layers} 前刷新待压缩的懒删除图层。
 */
public interface LayerDirtyFlusher {
    void ssoptimizer$flushLayerIfDirty(Enum<?> layer);
}
