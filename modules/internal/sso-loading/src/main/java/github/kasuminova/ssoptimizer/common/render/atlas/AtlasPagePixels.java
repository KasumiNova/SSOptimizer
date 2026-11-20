package github.kasuminova.ssoptimizer.common.render.atlas;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.List;
import java.util.Map;

final class AtlasPagePixels {
    private AtlasPagePixels() {
    }

    static BufferedImage compose(AtlasPacker.Page page, Map<String, BufferedImage> images,
                                 int pageSize, int padding) {
        BufferedImage atlas = new BufferedImage(pageSize, pageSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = atlas.createGraphics();
        try {
            for (AtlasPacker.Placement placement : page.placements()) {
                drawWithPadding(graphics, images.remove(placement.path()), placement, padding);
            }
        } finally {
            graphics.dispose();
        }
        return atlas;
    }

    static ByteBuffer encode(BufferedImage atlas, List<AtlasPacker.Placement> placements, int padding) {
        int pageSize = atlas.getWidth();
        int[] argb = ((DataBufferInt) atlas.getRaster().getDataBuffer()).getData();
        ByteBuffer rgba = ByteBuffer.allocateDirect(pageSize * pageSize * Integer.BYTES);
        IntBuffer pixels = rgba.order(ByteOrder.BIG_ENDIAN).asIntBuffer();

        // 新缓冲已清零，只需写有内容的摆放单元及其边缘。
        for (AtlasPacker.Placement placement : placements) {
            int left = placement.x() - padding;
            int top = placement.y() - padding;
            int bottom = placement.y() + placement.height() + padding;
            int width = placement.width() + padding * 2;
            int src = top * pageSize + left;
            int dst = (pageSize - 1 - top) * pageSize + left;
            for (int y = top; y < bottom; y++) {
                for (int x = 0; x < width; x++) {
                    int pixel = argb[src + x];
                    if (pixel >>> 24 != 0) {
                        pixels.put(dst + x, Integer.rotateLeft(pixel, Byte.SIZE));
                    }
                }
                src += pageSize;
                dst -= pageSize;
            }
        }
        return rgba;
    }

    static void drawWithPadding(Graphics2D graphics, BufferedImage image,
                                AtlasPacker.Placement placement, int padding) {
        int x = placement.x();
        int y = placement.y();
        int w = placement.width();
        int h = placement.height();
        graphics.drawImage(image, x, y, x + w, y + h, 0, 0, w, h, null);
        graphics.drawImage(image, x - padding, y, x, y + h, 0, 0, 1, h, null);
        graphics.drawImage(image, x + w, y, x + w + padding, y + h, w - 1, 0, w, h, null);
        graphics.drawImage(image, x, y - padding, x + w, y, 0, 0, w, 1, null);
        graphics.drawImage(image, x, y + h, x + w, y + h + padding, 0, h - 1, w, h, null);
        graphics.drawImage(image, x - padding, y - padding, x, y, 0, 0, 1, 1, null);
        graphics.drawImage(image, x + w, y - padding, x + w + padding, y, w - 1, 0, w, 1, null);
        graphics.drawImage(image, x - padding, y + h, x, y + h + padding, 0, h - 1, 1, h, null);
        graphics.drawImage(image, x + w, y + h, x + w + padding, y + h + padding, w - 1, h - 1, w, h, null);
    }
}
