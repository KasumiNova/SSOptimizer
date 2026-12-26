package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.ssoptimizer.common.runtime.RenderThreadMode;

import java.nio.ByteBuffer;

public final class TextureUploadHelper {
    private static final int GL_UNPACK_ROW_LENGTH  = 3314;
    private static final int GL_UNPACK_SKIP_ROWS   = 3315;
    private static final int GL_UNPACK_SKIP_PIXELS = 3316;
    private static final int GL_UNPACK_ALIGNMENT   = 3317;

    private TextureUploadHelper() {
    }

    public static void glTexImage2D(final int target,
                                    final int level,
                                    final int internalFormat,
                                    final int width,
                                    final int height,
                                    final int border,
                                    final int format,
                                    final int type,
                                    final ByteBuffer pixels) {
        if (RenderThreadMode.isEnabled()) {
            prepareUnpackStateBridge();
            try {
                GL11.glTexImage2D(target, level, internalFormat, width, height, border, format, type, pixels);
            } finally {
                restoreUnpackStateBridge();
            }
            return;
        }
        final GlBackend backend = GlBackend.lwjgl3();
        prepareUnpackStateDirect(backend);
        try {
            backend.texImage2d(target, level, internalFormat, width, height, format, type, pixels);
        } finally {
            restoreUnpackStateDirect(backend);
        }
    }

    public static void glTexSubImage2D(final int target,
                                       final int level,
                                       final int xOffset,
                                       final int yOffset,
                                       final int width,
                                       final int height,
                                       final int format,
                                       final int type,
                                       final ByteBuffer pixels) {
        if (RenderThreadMode.isEnabled()) {
            prepareUnpackStateBridge();
            try {
                GL11.glTexSubImage2D(target, level, xOffset, yOffset, width, height, format, type, pixels);
            } finally {
                restoreUnpackStateBridge();
            }
            return;
        }
        final GlBackend backend = GlBackend.lwjgl3();
        prepareUnpackStateDirect(backend);
        try {
            backend.texSubImage2d(target, level, xOffset, yOffset, width, height, format, type, pixels);
        } finally {
            restoreUnpackStateDirect(backend);
        }
    }

    private static void prepareUnpackStateBridge() {
        GL11.glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    }

    private static void restoreUnpackStateBridge() {
        GL11.glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        GL11.glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
        GL11.glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
        GL11.glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    }

    private static void prepareUnpackStateDirect(final GlBackend backend) {
        backend.pixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        backend.pixelStorei(GL_UNPACK_SKIP_ROWS, 0);
        backend.pixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
        backend.pixelStorei(GL_UNPACK_ALIGNMENT, 1);
    }

    private static void restoreUnpackStateDirect(final GlBackend backend) {
        backend.pixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        backend.pixelStorei(GL_UNPACK_SKIP_ROWS, 0);
        backend.pixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
        backend.pixelStorei(GL_UNPACK_ALIGNMENT, 4);
    }
}
