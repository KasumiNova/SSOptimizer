package github.kasuminova.ssoglib.pipeline;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class PngHeaderReaderTest {

    @Test
    void parseValidIhdrAndRejectMalformedInputs() {
        byte[] valid = new byte[] {
                (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x00, 0x00, 0x0D,
                'I', 'H', 'D', 'R',
                0x00, 0x00, 0x01, 0x40, // 320
                0x00, 0x00, 0x00, (byte) 0xF0 // 240
        };
        PngHeaderReader.ImageSize size = PngHeaderReader.parseHeader(valid, valid.length);
        assertNotNull(size);
        assertEquals(320, size.width());
        assertEquals(240, size.height());

        assertNull(PngHeaderReader.parseHeader(valid, 23));
        byte[] badSig = valid.clone();
        badSig[0] = 0;
        assertNull(PngHeaderReader.parseHeader(badSig, badSig.length));

        byte[] badChunk = valid.clone();
        badChunk[12] = 'X';
        assertNull(PngHeaderReader.parseHeader(badChunk, badChunk.length));

        byte[] zeroDim = valid.clone();
        zeroDim[18] = 0;
        zeroDim[19] = 0;
        assertNull(PngHeaderReader.parseHeader(zeroDim, zeroDim.length));
    }

    @Test
    void estimateVramUsesNextPowerOfTwo(@TempDir Path tempDir) throws Exception {
        assertEquals(Math.round((16.0 * 128 * 256) / 3.0), PngHeaderReader.estimateVramBytes(108, 163));
        assertEquals(Math.round((16.0 * 256 * 256) / 3.0), PngHeaderReader.estimateVramBytes(256, 256));
        assertEquals(0L, PngHeaderReader.estimateVramBytes(0, 64));

        Path truncated = tempDir.resolve("bad.png");
        Files.write(truncated, new byte[] {1, 2, 3, 4});
        assertNull(PngHeaderReader.readSize(truncated));
    }

}
