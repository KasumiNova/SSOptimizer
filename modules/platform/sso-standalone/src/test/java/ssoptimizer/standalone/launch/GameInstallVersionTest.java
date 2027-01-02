package ssoptimizer.standalone.launch;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GameInstallVersionTest {

    @Test
    void parsesStarsectorVersionFromConstantPool() throws IOException {
        byte[] bytes098 = buildConstantPoolClass("Version", "0.98a-RC8", "Starsector 0.98a-RC8", "Starsector 0.98a-RC8p");
        byte[] bytes0985 = buildConstantPoolClass("Version", "0.98.5a-RC10", "Starsector 0.98.5a-RC10", "Starsector 0.98.5a-RC10p");
        byte[] fallbackOnly = buildConstantPoolClass("Version", "0.98.5a-RC11");
        byte[] unknown = buildConstantPoolClass("Version", "other");

        assertEquals("0.98a-RC8", GameInstall.parseVersionFromClassBytes(bytes098));
        assertEquals("0.98.5a-RC10", GameInstall.parseVersionFromClassBytes(bytes0985));
        assertEquals("0.98.5a-RC11", GameInstall.parseVersionFromClassBytes(fallbackOnly));
        assertEquals("unknown", GameInstall.parseVersionFromClassBytes(unknown));
    }

    private static byte[] buildConstantPoolClass(String... utfEntries) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DataOutputStream data = new DataOutputStream(out)) {
            data.writeInt(0xCAFEBABE);
            data.writeShort(0);
            data.writeShort(61);
            data.writeShort(utfEntries.length + 1);
            for (String s : utfEntries) {
                data.writeByte(1);
                data.writeUTF(s);
            }
        }
        return out.toByteArray();
    }

}
