package github.kasuminova.flare2d.bridge.opengl.state;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.Buffer;

/**
 * 在录制线程前置校验 glTexImage2D / glTexSubImage2D 的像素缓冲容量，与 LWJGL GLChecks 保持同一字节计算规则，
 * 使尺寸不匹配在入队前直接暴露录制端调用栈与完整参数，避免异常延迟到渲染线程才抛出。
 */
public final class TexImageStorageChecks {

    private static final Logger LOGGER = Logger.getLogger(TexImageStorageChecks.class);

    // sso-audit:ignore-field-alignment
    private static final int GL_BYTE           = 5120;
    private static final int GL_UNSIGNED_BYTE  = 5121;
    private static final int GL_SHORT          = 5122;
    private static final int GL_UNSIGNED_SHORT = 5123;
    private static final int GL_INT            = 5124;
    private static final int GL_UNSIGNED_INT   = 5125;
    private static final int GL_FLOAT          = 5126;

    // sso-audit:ignore-field-alignment
    private static final int GL_ALPHA           = 6406;
    private static final int GL_RGB             = 6407;
    private static final int GL_RGBA            = 6408;
    private static final int GL_LUMINANCE       = 6409;
    private static final int GL_LUMINANCE_ALPHA = 6410;
    private static final int GL_ABGR_EXT        = 32768;
    private static final int GL_BGR             = 32992;
    private static final int GL_BGRA            = 32993;

    private TexImageStorageChecks() {
    }

    public static void checkTexImage2D(final String methodName,
                                       final int target,
                                       final int level,
                                       final int width,
                                       final int height,
                                       final int format,
                                       final int type,
                                       final @Nullable Buffer pixels,
                                       final int elementSizeShift) {
        if (pixels == null || width <= 0 || height <= 0) {
            return;
        }
        final long requiredElements = requiredElements(width, height, format, type, elementSizeShift);
        if (requiredElements <= 0L) {
            return;
        }
        final int remaining = pixels.remaining();
        if ((long) remaining < requiredElements) {
            final int bytesPerPixel = bytesPerPixel(format, type);
            final String message = "[SSOptimizer] " + methodName + " 像素缓冲区剩余元素不足: "
                    + "remaining=" + remaining
                    + ", required=" + requiredElements
                    + ", width=" + width
                    + ", height=" + height
                    + ", format=0x" + Integer.toHexString(format)
                    + ", type=0x" + Integer.toHexString(type)
                    + ", bpp=" + bytesPerPixel
                    + ", target=0x" + Integer.toHexString(target)
                    + ", level=" + level
                    + ", position=" + pixels.position()
                    + ", limit=" + pixels.limit()
                    + ", capacity=" + pixels.capacity()
                    + ", thread=" + Thread.currentThread().getName();
            LOGGER.error(message);
            throw new IllegalArgumentException(message);
        }
    }

    static int bytesPerPixel(final int format, final int type) {
        final int bytesPerComponent = switch (type) {
            case GL_BYTE, GL_UNSIGNED_BYTE -> 1;
            case GL_SHORT, GL_UNSIGNED_SHORT -> 2;
            case GL_INT, GL_UNSIGNED_INT, GL_FLOAT -> 4;
            default -> 0;
        };
        if (bytesPerComponent == 0) {
            return 0;
        }
        final int components = switch (format) {
            case GL_ALPHA, GL_LUMINANCE -> 1;
            case GL_LUMINANCE_ALPHA -> 2;
            case GL_RGB, GL_BGR -> 3;
            case GL_RGBA, GL_ABGR_EXT, GL_BGRA -> 4;
            default -> 0;
        };
        return bytesPerComponent * components;
    }

    static long requiredElements(final int width,
                                 final int height,
                                 final int format,
                                 final int type,
                                 final int elementSizeShift) {
        if (width <= 0 || height <= 0 || elementSizeShift < 0) {
            return 0L;
        }
        final int bpp = bytesPerPixel(format, type);
        if (bpp <= 0) {
            return 0L;
        }
        final long pixelCount = (long) width * (long) height;
        if (pixelCount > Long.MAX_VALUE / (long) bpp) {
            return Long.MAX_VALUE;
        }
        return ((long) bpp * pixelCount) >>> elementSizeShift;
    }

}
