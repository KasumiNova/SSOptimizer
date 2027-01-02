package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class FastPngEncoderTest {

    @Test
    void roundTripsRgbaPixelsLosslesslyThroughImageIo(@TempDir Path tempDir) throws Exception {
        int[][] dimensions = {{1, 1}, {13, 19}, {64, 37}};
        try (FastPngEncoder encoder = new FastPngEncoder()) {
            for (int[] dim : dimensions) {
                int w = dim[0];
                int h = dim[1];
                byte[] rgba = new byte[w * h * 4];
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        int i = (y * w + x) * 4;
                        rgba[i] = (byte) ((x * 31 + y * 17) & 0xFF);
                        rgba[i + 1] = (byte) ((x * 7 + y * 53) & 0xFF);
                        rgba[i + 2] = (byte) ((x * 13 ^ y * 29) & 0xFF);
                        rgba[i + 3] = (byte) (((x + y) % 5 == 0) ? 0 : (120 + ((x * 11 + y * 3) % 136)));
                    }
                }

                byte[] encoded = encoder.encodeRgba(w, h, rgba);
                PngHeaderReader.ImageSize headerSize = PngHeaderReader.parseHeader(encoded, encoded.length);
                assertNotNull(headerSize);
                assertEquals(w, headerSize.width());
                assertEquals(h, headerSize.height());

                BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(encoded));
                assertNotNull(decoded);
                assertEquals(w, decoded.getWidth());
                assertEquals(h, decoded.getHeight());
                byte[] roundTripped = NormalMapBaker.extractRgba(decoded, null);
                assertArrayEquals(rgba, roundTripped);

                Path outFile = tempDir.resolve("out_" + w + "x" + h + ".png");
                encoder.writeRgbaPng(outFile, w, h, rgba);
                PngHeaderReader.ImageSize fileSize = PngHeaderReader.readSize(outFile);
                assertNotNull(fileSize);
                assertEquals(w, fileSize.width());
                assertEquals(h, fileSize.height());
            }
        }
    }

}
