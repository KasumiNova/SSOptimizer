package github.kasuminova.flare2d.bridge.opengl.state;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TexImageStorageChecksTest {

    @Test
    void computesBytesPerPixelAndRequiredElementsAcrossFormatsAndTypes() {
        assertEquals(4, TexImageStorageChecks.bytesPerPixel(GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE));
        assertEquals(3, TexImageStorageChecks.bytesPerPixel(GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE));
        assertEquals(1, TexImageStorageChecks.bytesPerPixel(GL11.GL_ALPHA, GL11.GL_UNSIGNED_BYTE));
        assertEquals(2, TexImageStorageChecks.bytesPerPixel(GL11.GL_LUMINANCE_ALPHA, GL11.GL_UNSIGNED_BYTE));
        assertEquals(16, TexImageStorageChecks.bytesPerPixel(GL11.GL_RGBA, GL11.GL_FLOAT));
        assertEquals(6, TexImageStorageChecks.bytesPerPixel(GL12.GL_BGR, GL11.GL_UNSIGNED_SHORT));
        assertEquals(0, TexImageStorageChecks.bytesPerPixel(0x1903, GL11.GL_UNSIGNED_BYTE));
        assertEquals(0, TexImageStorageChecks.bytesPerPixel(GL11.GL_RGBA, 0x8035));

        assertEquals(9_461_760L, TexImageStorageChecks.requiredElements(
                2048, 1155, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0));
        assertEquals(4L * 16L * 8L, TexImageStorageChecks.requiredElements(
                16, 8, GL11.GL_RGBA, GL11.GL_FLOAT, 2));
        assertEquals(2L * 16L * 8L, TexImageStorageChecks.requiredElements(
                16, 8, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 1));
        assertEquals(Long.MAX_VALUE, TexImageStorageChecks.requiredElements(
                1_000_000_000, 1_000_000_000, GL11.GL_RGBA, GL11.GL_FLOAT, 0));
    }

    @Test
    void rejectsUndersizedBufferAndReportsDiagnostics() {
        final ByteBuffer undersized = ByteBuffer.allocate(16 * 16 * 3);
        final IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> TexImageStorageChecks.checkTexImage2D(
                "glTexImage2D", GL11.GL_TEXTURE_2D, 0, 16, 16,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, undersized, 0));
        final String message = error.getMessage();
        assertNotNull(message);
        assertTrue(message.contains("remaining=768"));
        assertTrue(message.contains("required=1024"));
        assertTrue(message.contains("width=16"));
        assertTrue(message.contains("height=16"));
    }

    @Test
    void accountsForNonZeroPositionAndTypedBufferElementShifts() {
        final ByteBuffer shifted = ByteBuffer.allocate(64);
        shifted.position(16);
        assertThrows(IllegalArgumentException.class, () -> TexImageStorageChecks.checkTexImage2D(
                "glTexSubImage2D", GL11.GL_TEXTURE_2D, 0, 4, 4,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, shifted, 0));

        final FloatBuffer floats = FloatBuffer.allocate(4 * 4 * 4);
        assertDoesNotThrow(() -> TexImageStorageChecks.checkTexImage2D(
                "glTexImage2D", GL11.GL_TEXTURE_2D, 0, 4, 4,
                GL11.GL_RGBA, GL11.GL_FLOAT, floats, 2));

        final ShortBuffer shorts = ShortBuffer.allocate(4 * 4 * 2 - 1);
        assertThrows(IllegalArgumentException.class, () -> TexImageStorageChecks.checkTexImage2D(
                "glTexImage2D", GL11.GL_TEXTURE_2D, 0, 4, 4,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, shorts, 1));
    }

    @Test
    void skipsNullBufferZeroDimensionsAndUnrecognizedFormatOrType() {
        final ByteBuffer tiny = ByteBuffer.allocate(1);
        assertDoesNotThrow(() -> TexImageStorageChecks.checkTexImage2D(
                "glTexImage2D", GL11.GL_TEXTURE_2D, 0, 2048, 1155,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, null, 0));
        assertDoesNotThrow(() -> TexImageStorageChecks.checkTexImage2D(
                "glTexImage2D", GL11.GL_TEXTURE_2D, 0, 0, 16,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, tiny, 0));
        assertDoesNotThrow(() -> TexImageStorageChecks.checkTexImage2D(
                "glTexImage2D", GL11.GL_TEXTURE_2D, 0, 16, 16,
                0x1903, GL11.GL_UNSIGNED_BYTE, tiny, 0));
        assertDoesNotThrow(() -> TexImageStorageChecks.checkTexImage2D(
                "glTexImage2D", GL11.GL_TEXTURE_2D, 0, 16, 16,
                GL11.GL_RGBA, 0x8035, tiny, 0));
    }

}
