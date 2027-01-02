package github.kasuminova.ssoptimizer.common.render.atlas;

import org.junit.jupiter.api.Test;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AtlasPagePixelsTest {

    @Test
    void composesColorAndZeroesTransparentPixelsWithBottomUpRows() {
        RawRgbaImage first = new RawRgbaImage(2, 2, new byte[] {
                0x11, 0x22, 0x33, 0x40,
                0x44, 0x55, 0x66, 0x00,
                0x50, 0x40, 0x30, (byte) 0xFF,
                0x77, 0x55, 0x33, (byte) 0x80
        });
        RawRgbaImage second = new RawRgbaImage(1, 1, new byte[] {
                (byte) 0xCC, (byte) 0xAA, (byte) 0x99, (byte) 0xFF
        });

        int pageSize = 5;
        AtlasPacker.Placement p1 = new AtlasPacker.Placement("first", 0, 0, 1, 2, 2);
        AtlasPacker.Placement p2 = new AtlasPacker.Placement("second", 0, 4, 4, 1, 1);
        AtlasPacker.Page page = new AtlasPacker.Page(0, List.of(p1, p2));

        ByteBuffer rgba = AtlasPagePixels.compose(page, new HashMap<>(Map.of("first", first, "second", second)), pageSize, 0);
        assertEquals(0, rgba.position());
        assertEquals(pageSize * pageSize * Integer.BYTES, rgba.limit());
        assertEquals(0x11223340, pixel(rgba, pageSize, 0, 3));
        assertEquals(0, pixel(rgba, pageSize, 1, 3));
        assertEquals(0x504030FF, pixel(rgba, pageSize, 0, 2));
        assertEquals(0x77553380, pixel(rgba, pageSize, 1, 2));
        assertEquals(0xCCAA99FF, pixel(rgba, pageSize, 4, 0));
        assertEquals(0, pixel(rgba, pageSize, 3, 0));
        assertEquals(0, pixel(rgba, pageSize, 3, 2));
        assertEquals(0, pixel(rgba, pageSize, 0, 4));
    }

    @Test
    void repeatsEdgeAndCornerPixelsForTheEntirePadding() {
        BufferedImage sprite = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB_PRE);
        sprite.setRGB(0, 0, 0x40142864);
        sprite.setRGB(1, 0, 0xFF3A7239);
        sprite.setRGB(0, 1, 0xFF2299AA);
        sprite.setRGB(1, 1, 0x00012345);

        int pageSize = 36;
        int padding = 16;
        AtlasPacker.Placement placement = new AtlasPacker.Placement("sprite", 0, 17, 17, 2, 2);
        AtlasPacker.Page page = new AtlasPacker.Page(0, List.of(placement));
        RawRgbaImage raw = RawRgbaImage.fromBufferedImage(sprite);

        ByteBuffer rgba = AtlasPagePixels.compose(page, new HashMap<>(Map.of("sprite", raw)), pageSize, padding);
        for (int y = 0; y < pageSize; y++) {
            for (int x = 0; x < pageSize; x++) {
                int expected = 0;
                if (x > 0 && x < pageSize - 1 && y > 0 && y < pageSize - 1) {
                    int sx = x > placement.x() ? 1 : 0;
                    int sy = y > placement.y() ? 1 : 0;
                    int argb = sprite.getRGB(sx, sy);
                    expected = (argb >>> 24) == 0 ? 0 : Integer.rotateLeft(argb, Byte.SIZE);
                }
                assertEquals(expected, pixel(rgba, pageSize, x, pageSize - 1 - y),
                        "像素 (" + x + ", " + y + ")");
            }
        }
    }

    @Test
    void handlesSinglePixelSpriteWithFullPadding() {
        int pageSize = 40;
        int padding = 16;
        RawRgbaImage dot = RawRgbaImage.fromArgb(1, 1, new int[] {0xC0ABCDEF});
        AtlasPacker.Placement placement = new AtlasPacker.Placement("dot", 0, 18, 19, 1, 1);
        AtlasPacker.Page page = new AtlasPacker.Page(0, List.of(placement));

        ByteBuffer rgba = AtlasPagePixels.compose(page, new HashMap<>(Map.of("dot", dot)), pageSize, padding);
        for (int y = 0; y < pageSize; y++) {
            for (int x = 0; x < pageSize; x++) {
                boolean inside = x >= placement.x() - padding && x < placement.x() + 1 + padding
                        && y >= placement.y() - padding && y < placement.y() + 1 + padding;
                int expected = inside ? 0xABCDEFC0 : 0;
                assertEquals(expected, pixel(rgba, pageSize, x, pageSize - 1 - y),
                        "像素 (" + x + ", " + y + ")");
            }
        }
    }

    @Test
    void matchesLegacyBufferedImageComposeAndEncodeByteForByte() {
        Random random = new Random(20261212L);
        int pageSize = 128;
        int padding = 16;

        BufferedImage imgA = randomArgbImage(random, 7, 5);
        BufferedImage imgB = randomArgbImage(random, 1, 9);
        BufferedImage imgC = randomArgbImage(random, 13, 1);

        List<AtlasPacker.Placement> placements = List.of(
                new AtlasPacker.Placement("a", 0, 16, 16, 7, 5),
                new AtlasPacker.Placement("b", 0, 64, 16, 1, 9),
                new AtlasPacker.Placement("c", 0, 20, 68, 13, 1)
        );
        AtlasPacker.Page page = new AtlasPacker.Page(0, placements);

        ByteBuffer expected = legacyComposeAndEncode(
                page,
                new HashMap<>(Map.of("a", imgA, "b", imgB, "c", imgC)),
                pageSize,
                padding
        );
        ByteBuffer actual = AtlasPagePixels.compose(
                page,
                new HashMap<>(Map.of(
                        "a", RawRgbaImage.fromBufferedImage(imgA),
                        "b", RawRgbaImage.fromBufferedImage(imgB),
                        "c", RawRgbaImage.fromBufferedImage(imgC)
                )),
                pageSize,
                padding
        );

        assertEquals(expected.capacity(), actual.capacity());
        for (int i = 0; i < expected.capacity(); i++) {
            assertEquals(expected.get(i), actual.get(i), "字节偏移 " + i);
        }
    }

    private static BufferedImage randomArgbImage(Random random, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int mode = random.nextInt(4);
                int alpha = switch (mode) {
                    case 0 -> 0x00;
                    case 1 -> 0xFF;
                    default -> 1 + random.nextInt(254);
                };
                int rgb = random.nextInt(0x1000000);
                image.setRGB(x, y, (alpha << 24) | rgb);
            }
        }
        return image;
    }

    private static ByteBuffer legacyComposeAndEncode(AtlasPacker.Page page,
                                                     Map<String, BufferedImage> images,
                                                     int pageSize,
                                                     int padding) {
        BufferedImage atlas = new BufferedImage(pageSize, pageSize, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = atlas.createGraphics();
        try {
            // 使用 Src 避免 Java2D 默认 SrcOver 对半透明像素引入预乘往返 ±1 舍入误差。
            graphics.setComposite(AlphaComposite.Src);
            for (AtlasPacker.Placement placement : page.placements()) {
                BufferedImage image = images.remove(placement.path());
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
        } finally {
            graphics.dispose();
        }
        int[] argb = ((DataBufferInt) atlas.getRaster().getDataBuffer()).getData();
        ByteBuffer rgba = ByteBuffer.allocateDirect(pageSize * pageSize * Integer.BYTES);
        IntBuffer pixels = rgba.order(ByteOrder.BIG_ENDIAN).asIntBuffer();
        for (AtlasPacker.Placement placement : page.placements()) {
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

    private static int pixel(ByteBuffer rgba, int rowWidth, int x, int y) {
        int offset = (y * rowWidth + x) * 4;
        return (Byte.toUnsignedInt(rgba.get(offset)) << 24)
                | (Byte.toUnsignedInt(rgba.get(offset + 1)) << 16)
                | (Byte.toUnsignedInt(rgba.get(offset + 2)) << 8)
                | Byte.toUnsignedInt(rgba.get(offset + 3));
    }

}
