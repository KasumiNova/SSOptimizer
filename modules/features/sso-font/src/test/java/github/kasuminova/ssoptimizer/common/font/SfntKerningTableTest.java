package github.kasuminova.ssoptimizer.common.font;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SfntKerningTableTest {

    @TempDir
    Path tempDir;

    @Test
    void detectsPresenceAndAbsenceOfKernTableInSfnt() throws Exception {
        final Path withKern = tempDir.resolve("with-kern.ttf");
        Files.write(withKern, buildSfnt(0x00010000, "cmap", "head", "kern", "hmtx"));
        assertTrue(SfntKerningTable.mayHaveKernTable(withKern, 0));

        final Path withoutKern = tempDir.resolve("without-kern.otf");
        Files.write(withoutKern, buildSfnt(0x4F54544F, "CFF ", "GPOS", "cmap", "head"));
        assertFalse(SfntKerningTable.mayHaveKernTable(withoutKern, 0));
    }

    @Test
    void inspectsTargetFaceIndexInsideTrueTypeCollection() throws Exception {
        final byte[] face0 = buildSfnt(0x00010000, "cmap", "head");
        final byte[] face1 = buildSfnt(0x00010000, "cmap", "kern");
        final int headerSize = 12 + 8;
        final ByteBuffer ttc = ByteBuffer.allocate(headerSize + face0.length + face1.length)
                .order(ByteOrder.BIG_ENDIAN);
        ttc.putInt(0x74746366); // ttcf
        ttc.putInt(0x00010000);
        ttc.putInt(2);
        ttc.putInt(headerSize);
        ttc.putInt(headerSize + face0.length);
        ttc.put(face0);
        ttc.put(face1);

        final Path ttcFile = tempDir.resolve("family.ttc");
        Files.write(ttcFile, ttc.array());

        assertFalse(SfntKerningTable.mayHaveKernTable(ttcFile, 0));
        assertTrue(SfntKerningTable.mayHaveKernTable(ttcFile, 1));
        assertTrue(SfntKerningTable.mayHaveKernTable(ttcFile, 2));
    }

    @Test
    void malformedOrTruncatedFilesConservativelyReturnTrue() throws Exception {
        final Path empty = tempDir.resolve("empty.ttf");
        Files.write(empty, new byte[0]);
        assertTrue(SfntKerningTable.mayHaveKernTable(empty, 0));

        final Path truncated = tempDir.resolve("truncated.ttf");
        final ByteBuffer buf = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(0x00010000);
        buf.putShort((short) 4);
        Files.write(truncated, buf.array());
        assertTrue(SfntKerningTable.mayHaveKernTable(truncated, 0));

        final Path unknownMagic = tempDir.resolve("unknown.bin");
        Files.write(unknownMagic, new byte[64]);
        assertTrue(SfntKerningTable.mayHaveKernTable(unknownMagic, 0));
    }

    private static byte[] buildSfnt(final int magic, final String... tags) {
        final ByteBuffer buf = ByteBuffer.allocate(12 + tags.length * 16).order(ByteOrder.BIG_ENDIAN);
        buf.putInt(magic);
        buf.putShort((short) tags.length);
        buf.putShort((short) 0);
        buf.putShort((short) 0);
        buf.putShort((short) 0);
        for (final String tag : tags) {
            final int packedTag = ((tag.charAt(0) & 0xFF) << 24)
                    | ((tag.charAt(1) & 0xFF) << 16)
                    | ((tag.charAt(2) & 0xFF) << 8)
                    | (tag.charAt(3) & 0xFF);
            buf.putInt(packedTag);
            buf.putInt(0);
            buf.putInt(0);
            buf.putInt(0);
        }
        return buf.array();
    }

}
