package github.kasuminova.ssoptimizer.common.render.atlas;

import org.jspecify.annotations.Nullable;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

/**
 * 图集原始图像字节解码器。
 * 实现必须支持多线程并发调用；对无法识别的图像格式返回 {@code null}。
 */
@FunctionalInterface
public interface RawImageDecoder {

    /**
     * 将已读入内存的图片原始字节解码为顶向下 RGBA 图像。
     *
     * @param  path         资源逻辑路径（用于日志记录）
     * @param  encodedBytes 原始编码字节数组
     * @return              解码后的 RGBA 图像；格式无法识别时返回 {@code null}
     * @throws IOException  读取或解码过程发生 I/O 错误时抛出
     */
    @Nullable
    RawRgbaImage decode(String path, byte[] encodedBytes) throws IOException;

    /**
     * 基于标准 {@link ImageIO} 的解码回退实现。
     */
    static @Nullable RawRgbaImage decodeWithImageIo(final String path,
                                                    final byte @Nullable [] encodedBytes)
            throws IOException {
        if (encodedBytes == null || encodedBytes.length == 0) {
            return null;
        }
        final BufferedImage image = ImageIO.read(new ByteArrayInputStream(encodedBytes));
        return image == null ? null : RawRgbaImage.fromBufferedImage(image);
    }

}
