package github.kasuminova.ssoptimizer.common.runtime;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FontChainCodecTest {

    @Test
    void encodeAndDecodePreserveOrderDeduplicateAndIgnoreDefaultTokens() {
        final String encoded = FontChainCodec.encode(List.of(
                "  fonts:Orbitron.ttf  ",
                "default",
                "fonts:MiSans.ttf#1",
                "fonts:Orbitron.ttf",
                "",
                "system:/usr/share/fonts/NotoSansCJK.ttc#2@wght=600"
        ));
        assertEquals("fonts:Orbitron.ttf|fonts:MiSans.ttf#1|system:/usr/share/fonts/NotoSansCJK.ttc#2@wght=600", encoded);
        assertEquals(
                List.of(
                        "fonts:Orbitron.ttf",
                        "fonts:MiSans.ttf#1",
                        "system:/usr/share/fonts/NotoSansCJK.ttc#2@wght=600"
                ),
                FontChainCodec.decode(encoded)
        );
    }

    @Test
    void encodeAndDecodeEscapeSeparatorAndBackslashWithoutCorruptingWindowsPaths() {
        final List<String> entries = List.of(
                "fonts:Pack|One\\Sub.ttf#0",
                "fonts:Normal.ttf"
        );
        final String encoded = FontChainCodec.encode(entries);
        assertEquals("fonts:Pack\\|One\\\\Sub.ttf#0|fonts:Normal.ttf", encoded);
        assertEquals(entries, FontChainCodec.decode(encoded));

        // 兼容手动写入的未转义 Windows 路径反斜杠。
        assertEquals(
                List.of("system:C:\\Windows\\Fonts\\msyh.ttc#1", "fonts:Fallback.ttf"),
                FontChainCodec.decode("system:C:\\Windows\\Fonts\\msyh.ttc#1|fonts:Fallback.ttf")
        );
    }

    @Test
    void decodeHandlesBlankAndDefaultAsEmptyList() {
        assertTrue(FontChainCodec.decode(null).isEmpty());
        assertTrue(FontChainCodec.decode("   ").isEmpty());
        assertTrue(FontChainCodec.decode("default").isEmpty());
        assertTrue(FontChainCodec.decode("DEFAULT").isEmpty());
        assertEquals("", FontChainCodec.encode(List.of("default", " ")));
    }

}
