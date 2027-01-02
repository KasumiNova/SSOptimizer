package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.AlphaKind;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureDimensionSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TexturePixelConverterTest {

    @AfterEach
    void tearDown() {
        TextureDimensionSupport.resetCachedSupport();
    }

    @Test
    void convertsArgbImageWithVerticalFlipAndTransparentSkip() {
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, new Color(255, 0, 0, 255).getRGB());
        image.setRGB(1, 0, new Color(255, 255, 255, 0).getRGB());
        image.setRGB(0, 1, new Color(0, 255, 0, 255).getRGB());
        image.setRGB(1, 1, new Color(0, 0, 255, 255).getRGB());

        TexturePixelConversionResult result = TexturePixelConverter.convert(image);
        ByteBuffer buffer = result.buffer();

        assertEquals(2, result.textureWidth());
        assertEquals(2, result.textureHeight());
        assertEquals(85, result.averageColor().getRed());
        assertEquals(85, result.averageColor().getGreen());
        assertEquals(85, result.averageColor().getBlue());

        assertEquals(0, Byte.toUnsignedInt(buffer.get(0)));
        assertEquals(255, Byte.toUnsignedInt(buffer.get(1)));
        assertEquals(0, Byte.toUnsignedInt(buffer.get(2)));
        assertEquals(255, Byte.toUnsignedInt(buffer.get(3)));

        assertEquals(0, Byte.toUnsignedInt(buffer.get(4)));
        assertEquals(0, Byte.toUnsignedInt(buffer.get(5)));
        assertEquals(255, Byte.toUnsignedInt(buffer.get(6)));
        assertEquals(255, Byte.toUnsignedInt(buffer.get(7)));

        assertEquals(255, Byte.toUnsignedInt(buffer.get(8)));
        assertEquals(0, Byte.toUnsignedInt(buffer.get(9)));
        assertEquals(0, Byte.toUnsignedInt(buffer.get(10)));
        assertEquals(255, Byte.toUnsignedInt(buffer.get(11)));

        assertEquals(0, Byte.toUnsignedInt(buffer.get(12)));
        assertEquals(0, Byte.toUnsignedInt(buffer.get(13)));
        assertEquals(0, Byte.toUnsignedInt(buffer.get(14)));
        assertEquals(0, Byte.toUnsignedInt(buffer.get(15)));
    }

    @Test
    void convertsRgbImageToThreeComponentTextureBuffer() {
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, new Color(12, 34, 56).getRGB());

        TexturePixelConversionResult result = TexturePixelConverter.convert(image);
        ByteBuffer buffer = result.buffer();

        assertEquals(2, result.textureWidth());
        assertEquals(2, result.textureHeight());
        assertEquals(12, Byte.toUnsignedInt(buffer.get(0)));
        assertEquals(34, Byte.toUnsignedInt(buffer.get(1)));
        assertEquals(56, Byte.toUnsignedInt(buffer.get(2)));
    }

    @Test
    void detectsActualPixelAlphaContent() {
        final BufferedImage rgb = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        assertEquals(AlphaKind.OPAQUE, TexturePixelConverter.convert(rgb).alphaKind());

        final BufferedImage opaqueArgb = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        for (int x = 0; x < 2; x++) {
            for (int y = 0; y < 2; y++) {
                opaqueArgb.setRGB(x, y, new Color(10 + x, 20 + y, 30, 255).getRGB());
            }
        }
        assertEquals(AlphaKind.OPAQUE, TexturePixelConverter.convert(opaqueArgb).alphaKind());

        final BufferedImage binaryArgb = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        binaryArgb.setRGB(0, 0, new Color(255, 0, 0, 255).getRGB());
        binaryArgb.setRGB(1, 0, new Color(0, 255, 0, 0).getRGB());
        binaryArgb.setRGB(0, 1, new Color(0, 0, 255, 255).getRGB());
        binaryArgb.setRGB(1, 1, new Color(255, 255, 0, 255).getRGB());
        assertEquals(AlphaKind.BINARY, TexturePixelConverter.convert(binaryArgb).alphaKind());

        final BufferedImage fullArgb = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        fullArgb.setRGB(0, 0, new Color(255, 0, 0, 128).getRGB());
        fullArgb.setRGB(1, 0, new Color(0, 255, 0, 255).getRGB());
        fullArgb.setRGB(0, 1, new Color(0, 0, 255, 255).getRGB());
        fullArgb.setRGB(1, 1, new Color(255, 255, 0, 0).getRGB());
        assertEquals(AlphaKind.FULL, TexturePixelConverter.convert(fullArgb).alphaKind());

        final BufferedImage fullyTransparent = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        assertEquals(AlphaKind.BINARY, TexturePixelConverter.convert(fullyTransparent).alphaKind());
    }

    @Test
    void alphaKindOfPureFunction() {
        assertEquals(AlphaKind.OPAQUE, TexturePixelConverter.alphaKindOf(false, false, false));
        assertEquals(AlphaKind.OPAQUE, TexturePixelConverter.alphaKindOf(false, true, true));
        assertEquals(AlphaKind.OPAQUE, TexturePixelConverter.alphaKindOf(true, false, false));
        assertEquals(AlphaKind.BINARY, TexturePixelConverter.alphaKindOf(true, true, false));
        assertEquals(AlphaKind.FULL, TexturePixelConverter.alphaKindOf(true, false, true));
        assertEquals(AlphaKind.FULL, TexturePixelConverter.alphaKindOf(true, true, true));
    }

    @Test
    void byteBgrAndAbgrFastPathsMatchGenericConversion() {
        final BufferedImage bgr = new BufferedImage(3, 2, BufferedImage.TYPE_3BYTE_BGR);
        final BufferedImage rgbRef = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        final int[] colors = {
                new Color(12, 34, 56).getRGB(),
                new Color(90, 120, 150).getRGB(),
                new Color(200, 10, 250).getRGB(),
                new Color(5, 255, 80).getRGB(),
                new Color(128, 64, 32).getRGB(),
                new Color(240, 220, 180).getRGB()
        };
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 3; x++) {
                final int c = colors[y * 3 + x];
                bgr.setRGB(x, y, c);
                rgbRef.setRGB(x, y, c);
            }
        }
        final TexturePixelConversionResult bgrResult = TexturePixelConverter.convert(bgr);
        final TexturePixelConversionResult rgbResult = TexturePixelConverter.convert(rgbRef);
        assertEquals(rgbResult.averageColor(), bgrResult.averageColor());
        assertEquals(rgbResult.upperHalfColor(), bgrResult.upperHalfColor());
        assertEquals(rgbResult.lowerHalfColor(), bgrResult.lowerHalfColor());
        assertEquals(rgbResult.buffer(), bgrResult.buffer());

        final BufferedImage abgr = new BufferedImage(2, 2, BufferedImage.TYPE_4BYTE_ABGR);
        final BufferedImage argbRef = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        final int[] argbColors = {
                new Color(255, 10, 20, 255).getRGB(),
                new Color(11, 22, 33, 0).getRGB(),
                new Color(40, 180, 90, 128).getRGB(),
                new Color(70, 80, 210, 255).getRGB()
        };
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 2; x++) {
                final int c = argbColors[y * 2 + x];
                abgr.setRGB(x, y, c);
                argbRef.setRGB(x, y, c);
            }
        }
        final TexturePixelConversionResult abgrResult = TexturePixelConverter.convert(abgr);
        final TexturePixelConversionResult argbResult = TexturePixelConverter.convert(argbRef);
        assertEquals(argbResult.alphaKind(), abgrResult.alphaKind());
        assertEquals(argbResult.averageColor(), abgrResult.averageColor());
        assertEquals(argbResult.upperHalfColor(), abgrResult.upperHalfColor());
        assertEquals(argbResult.lowerHalfColor(), abgrResult.lowerHalfColor());
        assertEquals(argbResult.buffer(), abgrResult.buffer());
    }

    @Test
    void computesUpperAndLowerHalfColorPercentilesAcrossAllChannels() {
        final BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, new Color(10, 30, 20, 255).getRGB());
        image.setRGB(1, 0, new Color(40, 60, 50, 255).getRGB());
        image.setRGB(0, 1, new Color(180, 190, 200, 255).getRGB());
        image.setRGB(1, 1, new Color(220, 230, 240, 255).getRGB());

        final TexturePixelConversionResult result = TexturePixelConverter.convert(image);

        assertEquals(new Color(180, 190, 200, 255), result.upperHalfColor());
        assertEquals(new Color(40, 60, 50, 255), result.lowerHalfColor());
    }

}
