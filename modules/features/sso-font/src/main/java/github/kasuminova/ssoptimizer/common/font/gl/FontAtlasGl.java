package github.kasuminova.ssoptimizer.common.font.gl;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.bridge.opengl.state.TextureDeleteNotifier;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL21;

import java.nio.ByteBuffer;
import java.util.List;

/**
 * 仅在持有 GL 上下文的线程调用。此包排除 GL 字节码改写。
 */
public final class FontAtlasGl {

    private FontAtlasGl() {
    }

    private static int unbindUnpackBuffer(final GlBackend backend) {
        if (!backend.probeCapabilities().pixelBufferObject()) {
            return 0;
        }
        final int buffer = backend.getInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        if (buffer != 0) {
            backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
        }
        return buffer;
    }

    public static int createAlphaTexture(final int size) {
        return createAlphaTexture(size, false);
    }

    public static int createAlphaTexture(final int size, final boolean nearest) {
        if (GlDispatch.isRenderThread()) {
            BridgeSupport.flareHost().stateTracker().ensureLegacy();
        }
        final GlBackend backend = GlBackend.lwjgl3();
        final int previousBinding = backend.getInteger(GL11.GL_TEXTURE_BINDING_2D);
        final int unpackBuffer = unbindUnpackBuffer(backend);
        final int filter = nearest ? GL11.GL_NEAREST : GL11.GL_LINEAR;
        try {
            final int id = backend.createTexture();
            backend.bindTexture2d(id);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, filter);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, filter);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            backend.texImage2dNull(GL11.GL_TEXTURE_2D, 0, GL11.GL_ALPHA8, size, size,
                    GL11.GL_ALPHA, GL11.GL_UNSIGNED_BYTE);
            BridgeSupport.onExecutedCreateTexture(GL11.GL_TEXTURE_2D, id);
            return id;
        } finally {
            if (unpackBuffer != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            }
            backend.bindTexture2d(previousBinding);
        }
    }

    /**
     * payloads 必须是指向矩形原点的页内视图，并在命令执行期间保持底层内存有效。
     */
    public static void uploadAlphaRects(final int textureId,
                                        final int pageSize,
                                        final List<int[]> rects,
                                        final List<ByteBuffer> payloads) {
        if (rects.size() != payloads.size()) {
            throw new IllegalStateException("[SSOptimizer] 图集上传 rects/payloads 不等长: "
                    + rects.size() + "/" + payloads.size());
        }
        final GlBackend backend = GlBackend.lwjgl3();
        withUnpackState(backend, textureId, pageSize, () -> {
            for (int i = 0; i < rects.size(); i++) {
                final int[] rect = rects.get(i);
                uploadRect(backend, pageSize, rect[0], rect[1], rect[2], rect[3], payloads.get(i));
            }
        });
    }

    public static void uploadAlphaRect(final int textureId, final int pageSize, final int x, final int y,
                                       final int width, final int height, final ByteBuffer packed) {
        if (!packed.isDirect() || (long) width * height != packed.remaining()) {
            throw new IllegalArgumentException("字形上传需要与矩形尺寸一致的直接缓冲区");
        }
        final GlBackend backend = GlBackend.lwjgl3();
        withUnpackState(backend, textureId, 0, () -> uploadRect(backend, pageSize, x, y, width, height, packed));
    }

    private static void uploadRect(final GlBackend backend, final int pageSize, final int x, final int y,
                                   final int width, final int height, final ByteBuffer payload) {
        if (x < 0 || y < 0 || width <= 0 || height <= 0 || width > pageSize - x || height > pageSize - y) {
            throw new IllegalStateException("图集脏矩形越界: rect=" + x + "," + y + "," + width + "," + height
                    + " pageSize=" + pageSize);
        }
        backend.texSubImage2d(GL11.GL_TEXTURE_2D, 0, x, y, width, height,
                GL11.GL_ALPHA, GL11.GL_UNSIGNED_BYTE, payload);
    }

    private static void withUnpackState(final GlBackend backend, final int textureId,
                                        final int rowLength, final Runnable upload) {
        if (GlDispatch.isRenderThread()) {
            BridgeSupport.flareHost().stateTracker().ensureLegacy();
        }
        final int previousBinding = backend.getInteger(GL11.GL_TEXTURE_BINDING_2D);
        final int previousAlignment = backend.getInteger(GL11.GL_UNPACK_ALIGNMENT);
        final int previousRowLength = backend.getInteger(GL11.GL_UNPACK_ROW_LENGTH);
        final int previousSkipRows = backend.getInteger(GL11.GL_UNPACK_SKIP_ROWS);
        final int previousSkipPixels = backend.getInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        final int unpackBuffer = unbindUnpackBuffer(backend);
        try {
            backend.bindTexture2d(textureId);
            backend.pixelStorei(GL11.GL_UNPACK_ROW_LENGTH, rowLength);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);
            backend.pixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            upload.run();
        } finally {
            backend.bindTexture2d(previousBinding);
            backend.pixelStorei(GL11.GL_UNPACK_ALIGNMENT, previousAlignment);
            backend.pixelStorei(GL11.GL_UNPACK_ROW_LENGTH, previousRowLength);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_ROWS, previousSkipRows);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, previousSkipPixels);
            if (unpackBuffer != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            }
        }
    }

    public static void deleteTexture(final int textureId) {
        if (textureId != 0) {
            TextureDeleteNotifier.notifyBeforeDelete(textureId);
            GlBackend.lwjgl3().deleteTexture(textureId);
            BridgeSupport.onExecutedDeleteTexture(textureId);
        }
    }

}
