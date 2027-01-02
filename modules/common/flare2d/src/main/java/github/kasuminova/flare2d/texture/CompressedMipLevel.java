package github.kasuminova.flare2d.texture;

import github.kasuminova.flare2d.ExperimentalFlareApi;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * 单个压缩纹理 mip 层级的块数据。
 */
@ExperimentalFlareApi
public record CompressedMipLevel(int width, int height, ByteBuffer data) {

    public CompressedMipLevel {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("压缩 mip 尺寸必须为正整数: " + width + "x" + height);
        }
        Objects.requireNonNull(data, "data");
    }

}
