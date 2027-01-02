package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImageHeaderProbeTest {

    @TempDir
    Path tempDir;

    @Test
    void probesRgbaAndRgbPngHeaders() throws IOException {
        final byte[] rgbaPng = encodeImage(new BufferedImage(137, 89, BufferedImage.TYPE_INT_ARGB), "png");
        final ImageHeaderProbe.ImageHeader rgbaHeader = ImageHeaderProbe.probe(rgbaPng);
        assertEquals(new ImageHeaderProbe.ImageHeader(137, 89, true), rgbaHeader);

        final byte[] rgbPng = encodeImage(new BufferedImage(64, 32, BufferedImage.TYPE_INT_RGB), "png");
        final ImageHeaderProbe.ImageHeader rgbHeader = ImageHeaderProbe.probe(rgbPng);
        assertEquals(new ImageHeaderProbe.ImageHeader(64, 32, false), rgbHeader);
    }

    @Test
    void probesIndexedPngWithAndWithoutTransparencyChunk() throws IOException {
        final byte[] r = {0, (byte) 255};
        final byte[] g = {0, 0};
        final byte[] b = {0, 0};

        final IndexColorModel opaquePalette = new IndexColorModel(8, 2, r, g, b);
        final byte[] opaquePng = encodeImage(
                new BufferedImage(48, 24, BufferedImage.TYPE_BYTE_INDEXED, opaquePalette), "png");
        assertEquals(new ImageHeaderProbe.ImageHeader(48, 24, false), ImageHeaderProbe.probe(opaquePng));

        final IndexColorModel transparentPalette = new IndexColorModel(8, 2, r, g, b, 0);
        final byte[] transparentPng = encodeImage(
                new BufferedImage(48, 24, BufferedImage.TYPE_BYTE_INDEXED, transparentPalette), "png");
        assertEquals(new ImageHeaderProbe.ImageHeader(48, 24, true), ImageHeaderProbe.probe(transparentPng));
    }

    @Test
    void probesJpegHeaderFromBytesAndFile() throws IOException {
        final BufferedImage image = new BufferedImage(320, 180, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, Color.CYAN.getRGB());
        final byte[] jpeg = encodeImage(image, "jpg");

        assertEquals(new ImageHeaderProbe.ImageHeader(320, 180, false), ImageHeaderProbe.probe(jpeg));

        final Path file = tempDir.resolve("sample.jpg");
        Files.write(file, jpeg);
        assertEquals(new ImageHeaderProbe.ImageHeader(320, 180, false), ImageHeaderProbe.probe(file.toFile()));
    }

    @Test
    void skipsAppSegmentsBeforeJpegSofMarker() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        // SOI
        out.write(0xFF);
        out.write(0xD8);
        // APP1 segment (length = 6, 4 payload bytes)
        out.write(0xFF);
        out.write(0xE1);
        out.write(0x00);
        out.write(0x06);
        out.write(new byte[] {1, 2, 3, 4});
        // SOF2 progressive (length = 11, precision = 8, height = 512, width = 1024)
        out.write(0xFF);
        out.write(0xC2);
        out.write(0x00);
        out.write(0x0B);
        out.write(8);
        out.write(0x02);
        out.write(0x00);
        out.write(0x04);
        out.write(0x00);
        out.write(new byte[] {1, 1, 0x11, 0});

        assertEquals(new ImageHeaderProbe.ImageHeader(1024, 512, false), ImageHeaderProbe.probe(out.toByteArray()));
    }

    @Test
    void returnsNullForTruncatedOrUnsupportedInputs() throws IOException {
        assertNull(ImageHeaderProbe.probe((byte[]) null));
        assertNull(ImageHeaderProbe.probe(new byte[0]));
        assertNull(ImageHeaderProbe.probe(new byte[] {0x42, 0x4D, 0x00, 0x00}));
        assertNull(ImageHeaderProbe.probe(new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A}));
        assertNull(ImageHeaderProbe.probe(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xDA}));
    }

    private static byte[] encodeImage(final BufferedImage image, final String format) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, format, out));
        return out.toByteArray();
    }

}
