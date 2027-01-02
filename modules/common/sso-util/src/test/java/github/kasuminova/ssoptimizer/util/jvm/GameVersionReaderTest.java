package github.kasuminova.ssoptimizer.util.jvm;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class GameVersionReaderTest {

    @Test
    void readsVersionAndFallbackFromConstantPool() throws IOException {
        final byte[] bytes098 = buildConstantPoolClass("Version", "0.98a-RC8", "Starsector 0.98a-RC8", "Starsector 0.98a-RC8p");
        final byte[] bytes0985 = buildConstantPoolClass("Version", "0.98.5a-RC10", "Starsector 0.98.5a-RC10", "Starsector 0.98.5a-RC10p");
        final byte[] fallbackOnly = buildConstantPoolClass("Version", "0.98.5a-RC11");
        final byte[] unknown = buildConstantPoolClass("Version", "other");

        assertEquals("0.98a-RC8", GameVersionReader.readFromClassBytes(bytes098));
        assertEquals("0.98.5a-RC10", GameVersionReader.readFromClassBytes(bytes0985));
        assertEquals("0.98.5a-RC11", GameVersionReader.readFromClassBytes(fallbackOnly));
        assertEquals(GameVersionReader.UNKNOWN, GameVersionReader.readFromClassBytes(unknown));
    }

    @Test
    void handlesInvalidMagicShortBufferAndUnknownConstantTag() throws IOException {
        assertEquals(GameVersionReader.UNKNOWN, GameVersionReader.readFromClassBytes(new byte[] {1, 2, 3}));
        assertEquals(GameVersionReader.UNKNOWN, GameVersionReader.readFromClassBytes(new byte[12]));

        final ByteArrayOutputStream badTag = new ByteArrayOutputStream();
        try (DataOutputStream data = new DataOutputStream(badTag)) {
            data.writeInt(0xCAFEBABE);
            data.writeShort(0);
            data.writeShort(61);
            data.writeShort(2);
            data.writeByte(99);
        }
        assertThrows(IOException.class, () -> GameVersionReader.readFromClassBytes(badTag.toByteArray()));
    }

    private static byte[] buildConstantPoolClass(final String... utfEntries) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream data = new DataOutputStream(out)) {
            data.writeInt(0xCAFEBABE);
            data.writeShort(0);
            data.writeShort(61);
            data.writeShort(utfEntries.length + 1);
            for (final String s : utfEntries) {
                data.writeByte(1);
                data.writeUTF(s);
            }
        }
        return out.toByteArray();
    }

}
