package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class FastResourceImageDecoderTest {
    private static byte[] pngBytes(final Color color) throws Exception {
        BufferedImage source = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(0, 0, color.getRGB());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(source, "png", out);
        return out.toByteArray();
    }

    @Test
    void decodesPngViaNativePathWithoutLosingPixels() throws Exception {
        BufferedImage source = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(0, 0, new Color(255, 0, 0, 255).getRGB());
        source.setRGB(1, 0, new Color(0, 255, 0, 128).getRGB());
        source.setRGB(0, 1, new Color(0, 0, 255, 255).getRGB());
        source.setRGB(1, 1, new Color(255, 255, 0, 64).getRGB());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(source, "png", out);

        BufferedImage decoded = FastResourceImageDecoder.decode("graphics/test.png",
                new BufferedInputStream(new ByteArrayInputStream(out.toByteArray())));

        assertNotNull(decoded);
        assertEquals(source.getWidth(), decoded.getWidth());
        assertEquals(source.getHeight(), decoded.getHeight());
        assertEquals(source.getRGB(0, 0), decoded.getRGB(0, 0));
        assertEquals(source.getRGB(1, 0), decoded.getRGB(1, 0));
        assertEquals(source.getRGB(0, 1), decoded.getRGB(0, 1));
        assertEquals(source.getRGB(1, 1), decoded.getRGB(1, 1));
    }

    @Test
    void fallsBackToImageIoForBmpResources() throws Exception {
        BufferedImage source = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, new Color(12, 34, 56).getRGB());
        source.setRGB(1, 0, new Color(210, 220, 230).getRGB());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(source, "bmp", out);

        BufferedImage decoded = FastResourceImageDecoder.decode("graphics/test.bmp",
                new BufferedInputStream(new ByteArrayInputStream(out.toByteArray())));

        assertNotNull(decoded);
        assertEquals(source.getWidth(), decoded.getWidth());
        assertEquals(source.getHeight(), decoded.getHeight());
        assertEquals(source.getRGB(0, 0), decoded.getRGB(0, 0));
        assertEquals(source.getRGB(1, 0), decoded.getRGB(1, 0));
    }

    @Test
    void fallsBackToImageIoWhenPngExtensionHasNonPngPayload() throws Exception {
        BufferedImage source = new BufferedImage(2, 1, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, new Color(90, 80, 70).getRGB());
        source.setRGB(1, 0, new Color(60, 50, 40).getRGB());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(source, "bmp", out);

        BufferedImage decoded = FastResourceImageDecoder.decode("graphics/not_really_png.png",
                new BufferedInputStream(new ByteArrayInputStream(out.toByteArray())));

        assertNotNull(decoded);
        assertEquals(source.getWidth(), decoded.getWidth());
        assertEquals(source.getHeight(), decoded.getHeight());
        assertEquals(source.getRGB(0, 0), decoded.getRGB(0, 0));
        assertEquals(source.getRGB(1, 0), decoded.getRGB(1, 0));
    }

    @Test
    void fallsBackToImageIoWhenNativeDecoderRejectsVariant() throws Exception {
        BufferedImage source = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        source.setRGB(0, 0, new Color(10, 20, 30, 255).getRGB());
        source.setRGB(1, 0, new Color(40, 50, 60, 128).getRGB());
        source.setRGB(0, 1, new Color(70, 80, 90, 255).getRGB());
        source.setRGB(1, 1, new Color(100, 110, 120, 64).getRGB());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(source, "png", out);

        BufferedImage decoded = FastResourceImageDecoder.decode(
                "graphics/unsupported_variant.png",
                new BufferedInputStream(new ByteArrayInputStream(out.toByteArray())),
                imageBytes -> {
                    throw new UnsupportedOperationException("native decoder cannot handle this PNG variant");
                }
        );

        assertNotNull(decoded);
        assertEquals(source.getWidth(), decoded.getWidth());
        assertEquals(source.getHeight(), decoded.getHeight());
        assertEquals(source.getRGB(0, 0), decoded.getRGB(0, 0));
        assertEquals(source.getRGB(1, 0), decoded.getRGB(1, 0));
        assertEquals(source.getRGB(0, 1), decoded.getRGB(0, 1));
        assertEquals(source.getRGB(1, 1), decoded.getRGB(1, 1));
    }

    @Test
    void usesNativeDecoderWhenAvailable() throws Exception {
        byte[] imageBytes = pngBytes(new Color(15, 25, 35, 255));
        BufferedImage expected = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        expected.setRGB(0, 0, new Color(111, 122, 133, 144).getRGB());

        BufferedImage decoded = FastResourceImageDecoder.decode(
                "graphics/native_first.png",
                new BufferedInputStream(new ByteArrayInputStream(imageBytes)),
                bytes -> expected
        );

        assertEquals(expected.getWidth(), decoded.getWidth());
        assertEquals(expected.getHeight(), decoded.getHeight());
        assertEquals(expected.getRGB(0, 0), decoded.getRGB(0, 0));
    }
}
