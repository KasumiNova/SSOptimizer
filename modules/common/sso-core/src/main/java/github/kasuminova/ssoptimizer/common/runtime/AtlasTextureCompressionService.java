package github.kasuminova.ssoptimizer.common.runtime;

import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 供 {@code sso-render} 侧图集模块按单向依赖调用的 BC 压缩与缓存服务，由 {@code sso-loading} 实现并经 {@link ServiceRegistry} 注册。
 */
public interface AtlasTextureCompressionService {

    record CompressedMipLevel(int width, int height, int dataOffset, int dataLength) {
    }

    record CompressedPageData(
            int glInternalFormat,
            int width,
            int height,
            byte[] rawContainer,
            int dataRegionOffset,
            List<CompressedMipLevel> levels
    ) {
    }

    /**
     * 仅当纹理压缩已开启且当前 GPU 支持高质量 BC7 格式时返回 {@code true}。
     */
    boolean isAtlasCompressionEnabled();

    /**
     * 尝试按页内容指纹加载已缓存的 BC7 压缩图集页；未命中或未启用时返回 {@code null}。
     */
    @Nullable
    CompressedPageData loadCachedPage(String pageHash, int pageSize);

    /**
     * 登记一页图集的后台 BC7 压缩任务，在游戏进入主循环后按单页峰值内存逐页合成并并行编码。
     * 压缩完成后写入磁盘缓存，并通过 {@code onCompressed} 回调通知图集在安全点原地升级显存纹理。
     */
    void schedulePageCompression(String pageLabel,
                                 String pageHash,
                                 int pageSize,
                                 Supplier<@Nullable ByteBuffer> pixelSupplier,
                                 @Nullable Consumer<@Nullable CompressedPageData> onCompressed);

}
