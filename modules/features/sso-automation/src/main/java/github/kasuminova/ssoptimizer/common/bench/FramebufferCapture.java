package github.kasuminova.ssoptimizer.common.bench;

import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import github.kasuminova.ssoptimizer.util.buffer.ResizableDirectBuffer;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

public final class FramebufferCapture {

    private FramebufferCapture() {
    }

    public static Path captureToPng(final Path outputPath) throws IOException {
        final BufferedImage image = capture();
        final Path parent = outputPath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (!ImageIO.write(image, "png", outputPath.toFile())) {
            throw new IOException("No PNG writer available");
        }
        return outputPath;
    }

    public static BufferedImage capture() throws IOException {
        return capture(GL11.GL_BACK);
    }

    public static BufferedImage capture(final int readBuffer) throws IOException {
        final int width = Display.getWidth();
        final int height = Display.getHeight();
        if (width <= 0 || height <= 0) {
            throw new IOException("Display size is invalid: " + width + "x" + height);
        }

        final int pixelCount = Math.multiplyExact(width, height);
        final int totalBytes = Math.multiplyExact(pixelCount, 4);
        final int[] argb = new int[pixelCount];
        try (DirectBufferLease lease = DirectBufferPool.global().borrow(totalBytes)) {
            final ByteBuffer pixels = lease.buffer();
            pixels.limit(totalBytes);
            readPixelsPreservingState(readBuffer, width, height, pixels);

            for (int y = 0; y < height; y++) {
                final int srcRow = y * width;
                final int dstRow = (height - y - 1) * width;
                for (int x = 0; x < width; x++) {
                    final int index = (srcRow + x) * 4;
                    // 无 alpha 平面的 GLX 视觉会将 alpha 读为 0，因此截图像素固定为不透明。
                    argb[dstRow + x] = 0xFF000000
                            | ((pixels.get(index) & 0xFF) << 16)
                            | ((pixels.get(index + 1) & 0xFF) << 8)
                            | (pixels.get(index + 2) & 0xFF);
                }
            }
        }

        final BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, width, height, argb, 0, width);
        return image;
    }

    static boolean isDisplayCreated() {
        return Display.isCreated();
    }

    static int displayWidth() {
        return Display.getWidth();
    }

    static int displayHeight() {
        return Display.getHeight();
    }

    /**
     * 在持有 OpenGL 上下文的渲染线程读取 {@code GL_BACK} 原始 RGBA 字节流并写入调用方复用数组，
     * 读取期间保存并还原 {@code GL_READ_BUFFER} 与 {@code GL_PACK_ALIGNMENT}。
     */
    static void readBackBufferRawRgba(final int width,
                                      final int height,
                                      final byte[] dst,
                                      final ResizableDirectBuffer staging)
            throws IOException {
        if (width <= 0 || height <= 0) {
            throw new IOException("Display size is invalid: " + width + "x" + height);
        }
        final int pixelCount = Math.multiplyExact(width, height);
        final int totalBytes = Math.multiplyExact(pixelCount, 4);
        if (dst == null || dst.length < totalBytes) {
            throw new IllegalArgumentException("Destination buffer too small: need " + totalBytes);
        }
        final ByteBuffer pixels = staging.ensureCapacity(totalBytes);
        pixels.clear();
        pixels.limit(totalBytes);
        readPixelsPreservingState(GL11.GL_BACK, width, height, pixels);
        pixels.position(0);
        pixels.get(dst, 0, totalBytes);
    }

    private static void readPixelsPreservingState(final int readBuffer,
                                                  final int width,
                                                  final int height,
                                                  final ByteBuffer dst) {
        final int prevReadBuffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
        final int prevPackAlignment = GL11.glGetInteger(GL11.GL_PACK_ALIGNMENT);
        try {
            if (prevReadBuffer != readBuffer) {
                GL11.glReadBuffer(readBuffer);
            }
            if (prevPackAlignment != 1) {
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            }
            GL11.glReadPixels(0, 0, width, height, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, dst);
        } finally {
            if (prevPackAlignment != 1) {
                GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, prevPackAlignment);
            }
            if (prevReadBuffer != readBuffer) {
                GL11.glReadBuffer(prevReadBuffer);
            }
        }
    }

}
