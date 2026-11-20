package github.kasuminova.ssoptimizer.common.render.atlas;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AtlasPagePixelsTest {
    @Test
    void encodesColorAndTransparencyWithBottomUpTextureRows() {
        BufferedImage atlas = new BufferedImage(5, 5, BufferedImage.TYPE_INT_ARGB);
        AtlasPacker.Placement first = new AtlasPacker.Placement("first", 0, 0, 1, 2, 2);
        AtlasPacker.Placement second = new AtlasPacker.Placement("second", 0, 4, 4, 1, 1);
        atlas.setRGB(0, 1, 0x40112233);
        atlas.setRGB(1, 1, 0x00445566);
        atlas.setRGB(0, 2, 0xFF504030);
        atlas.setRGB(1, 2, 0x80775533);
        atlas.setRGB(4, 4, 0xFFCCAA99);

        int pageSize = atlas.getWidth();
        ByteBuffer rgba = AtlasPagePixels.encode(atlas, List.of(first, second), 0);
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
        BufferedImage atlas = AtlasPagePixels.compose(page, new HashMap<>(Map.of("sprite", sprite)), pageSize, padding);

        ByteBuffer rgba = AtlasPagePixels.encode(atlas, page.placements(), padding);
        for (int y = 0; y < pageSize; y++) {
            for (int x = 0; x < pageSize; x++) {
                int expected = 0;
                if (x > 0 && x < pageSize - 1 && y > 0 && y < pageSize - 1) {
                    int sx = x > placement.x() ? 1 : 0;
                    int sy = y > placement.y() ? 1 : 0;
                    expected = Integer.rotateLeft(sprite.getRGB(sx, sy), Byte.SIZE);
                }
                assertEquals(expected, pixel(rgba, pageSize, x, pageSize - 1 - y),
                        "像素 (" + x + ", " + y + ")");
            }
        }
    }

    private static int pixel(ByteBuffer rgba, int rowWidth, int x, int y) {
        int offset = (y * rowWidth + x) * 4;
        return (Byte.toUnsignedInt(rgba.get(offset)) << 24)
                | (Byte.toUnsignedInt(rgba.get(offset + 1)) << 16)
                | (Byte.toUnsignedInt(rgba.get(offset + 2)) << 8)
                | Byte.toUnsignedInt(rgba.get(offset + 3));
    }
}
