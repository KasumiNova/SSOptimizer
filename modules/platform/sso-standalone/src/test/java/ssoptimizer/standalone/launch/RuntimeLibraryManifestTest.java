package ssoptimizer.standalone.launch;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RuntimeLibraryManifestTest {

    @Test
    void parsesValidManifestWithBomCommentsAndCrlf() {
        String raw = "\ufeff# 运行依赖白名单\r\n"
                + "\r\n"
                + "lib RetroFuturaBootstrap-1.0.12.jar\r\n"
                + "lib sso-obf-0.4.1.jar\r\n"
                + "lib sso-util-0.4.1.jar\r\n"
                + "game-lib mxparser-1.2.2.jar\r\n"
                + "game-lib xstream-1.4.21.jar\r\n";

        RuntimeLibraryManifest manifest = RuntimeLibraryManifest.parse(raw);
        assertEquals(
                List.of("RetroFuturaBootstrap-1.0.12.jar", "sso-obf-0.4.1.jar", "sso-util-0.4.1.jar"),
                manifest.libJarNames());
        assertEquals(
                List.of("mxparser-1.2.2.jar", "xstream-1.4.21.jar"),
                manifest.gameLibJarNames());
    }

    @Test
    void rejectsMalformedAndUnsafeEntries() {
        assertThrows(IllegalArgumentException.class, () -> RuntimeLibraryManifest.parse(""));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLibraryManifest.parse("game-lib xstream-1.4.21.jar\n"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLibraryManifest.parse("unknown foo.jar\n"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLibraryManifest.parse("lib\n"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLibraryManifest.parse("lib not-a-jar.txt\n"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLibraryManifest.parse("lib ../escape.jar\n"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLibraryManifest.parse("lib sub/a.jar\n"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLibraryManifest.parse("lib sub\\a.jar\n"));
        assertThrows(IllegalArgumentException.class, () -> RuntimeLibraryManifest.parse("lib dup.jar\nlib dup.jar\n"));
    }

}
