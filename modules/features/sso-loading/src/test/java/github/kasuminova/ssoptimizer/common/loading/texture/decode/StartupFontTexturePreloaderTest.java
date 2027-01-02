package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class StartupFontTexturePreloaderTest {

    @Test
    void parsesQuotedAndUnquotedFirstPageTexturePath() throws Exception {
        final String quotedFnt = """
                info face="Orbitron" size=20 bold=1 italic=0
                common lineHeight=25 base=20 scaleW=256 scaleH=256 pages=2 packed=0
                page id=1 file="orbitron20_1.png"
                page id=0 file="orbitron20_0.png"
                chars count=10
                """;
        assertEquals(
                "graphics/fonts/orbitron20_0.png",
                StartupFontTexturePreloader.parseFirstPageTexturePath(
                        "graphics/fonts/orbitron20bold.fnt",
                        new ByteArrayInputStream(quotedFnt.getBytes(StandardCharsets.UTF_8))));

        final String unquotedFnt = """
                info face="Arial" size=12
                common lineHeight=14 base=11 scaleW=128 scaleH=128 pages=1
                page id=0 file=arial12_0.png
                char id=65 x=0 y=0
                """;
        assertEquals(
                "graphics/fonts/arial12_0.png",
                StartupFontTexturePreloader.parseFirstPageTexturePath(
                        "graphics\\fonts\\arial12.fnt",
                        new ByteArrayInputStream(unquotedFnt.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void returnsNullWhenPageMissingOrMalformed() throws Exception {
        final String noPage = """
                info face="Broken" size=12
                chars count=0
                """;
        assertNull(StartupFontTexturePreloader.parseFirstPageTexturePath(
                "graphics/fonts/broken.fnt",
                new ByteArrayInputStream(noPage.getBytes(StandardCharsets.UTF_8))));

        final String emptyFile = "page id=0 file=\"\"\n";
        assertNull(StartupFontTexturePreloader.parseFirstPageTexturePath(
                "graphics/fonts/empty.fnt",
                new ByteArrayInputStream(emptyFile.getBytes(StandardCharsets.UTF_8))));

        final String bomAndTrickyFileName = "\uFEFFpage file=\"font_id=1_0.png\" id=0\n";
        assertEquals(
                "graphics/fonts/font_id=1_0.png",
                StartupFontTexturePreloader.parseFirstPageTexturePath(
                        "graphics/fonts/tricky.fnt",
                        new ByteArrayInputStream(bomAndTrickyFileName.getBytes(StandardCharsets.UTF_8))));
    }

}
