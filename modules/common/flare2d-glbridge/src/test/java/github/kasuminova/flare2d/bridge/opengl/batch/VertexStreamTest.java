package github.kasuminova.flare2d.bridge.opengl.batch;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VertexStreamTest {

    private static void replayInto(VertexStream stream, VertexSink sink) {
        byte[] data = new byte[stream.length()];
        stream.copyTo(data);
        VertexStream.replay(data, data.length, sink);
    }

    private static final class RecordingSink implements VertexSink {
        final List<String> calls = new ArrayList<>();

        @Override
        public void begin(int mode) {
            calls.add("begin:" + mode);
        }

        @Override
        public void end() {
            calls.add("end");
        }

        @Override
        public void vertex2f(float x, float y) {
            calls.add("vertex2f:" + x + "," + y);
        }

        @Override
        public void vertex3f(float x, float y, float z) {
            calls.add("vertex3f:" + x + "," + y + "," + z);
        }

        @Override
        public void vertex2d(double x, double y) {
            calls.add("vertex2d:" + x + "," + y);
        }

        @Override
        public void vertex3d(double x, double y, double z) {
            calls.add("vertex3d:" + x + "," + y + "," + z);
        }

        @Override
        public void texCoord2f(float s, float t) {
            calls.add("texCoord2f:" + s + "," + t);
        }

        @Override
        public void texCoord2d(double s, double t) {
            calls.add("texCoord2d:" + s + "," + t);
        }

        @Override
        public void color4ub(byte red, byte green, byte blue, byte alpha) {
            calls.add("color4ub:" + red + "," + green + "," + blue + "," + alpha);
        }

        @Override
        public void color3ub(byte red, byte green, byte blue) {
            calls.add("color3ub:" + red + "," + green + "," + blue);
        }

        @Override
        public void color3f(float red, float green, float blue) {
            calls.add("color3f:" + red + "," + green + "," + blue);
        }

        @Override
        public void color4f(float red, float green, float blue, float alpha) {
            calls.add("color4f:" + red + "," + green + "," + blue + "," + alpha);
        }

        @Override
        public void color3d(double red, double green, double blue) {
            calls.add("color3d:" + red + "," + green + "," + blue);
        }

        @Override
        public void normal3f(float nx, float ny, float nz) {
            calls.add("normal3f:" + nx + "," + ny + "," + nz);
        }

        @Override
        public void enable(int cap) {
            calls.add("enable:" + cap);
        }

        @Override
        public void disable(int cap) {
            calls.add("disable:" + cap);
        }

        @Override
        public void blendFunc(int src, int dst) {
            calls.add("blendFunc:" + src + "," + dst);
        }

        @Override
        public void bindTexture(int texture) {
            calls.add("bindTexture:" + texture);
        }

        @Override
        public void sprite(int flags, int textureId, int rgba, int blendSrc, int blendDest,
                           float x, float y, float width, float height,
                           float centerX, float centerY, float angle,
                           float u, float v, float texWidth, float texHeight) {
            calls.add("sprite:" + flags + "," + textureId + "," + rgba + "," + blendSrc + "," + blendDest
                    + "," + x + "," + y + "," + width + "," + height
                    + "," + centerX + "," + centerY + "," + angle
                    + "," + u + "," + v + "," + texWidth + "," + texHeight);
        }
    }

    @Test
    void allOpsRoundtripExactly() {
        VertexStream stream = new VertexStream();
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        stream.texCoord2f(0.25f, 0.75f);
        stream.color4ub((byte) 255, (byte) 128, (byte) -1, (byte) 0);
        stream.color3ub((byte) -128, (byte) 1, (byte) 127);
        stream.color4f(1f, 0.5f, 0.25f, 0.125f);
        stream.color3f(0.1f, 0.2f, 0.3f);
        stream.color3d(0.123456789, -0.987654321, 1e300);
        stream.normal3f(0f, 0f, 1f);
        stream.vertex2f(3.5f, -4.25f);
        stream.vertex3f(1f, 2f, 3f);
        stream.vertex2d(123456.789, -987654.321);
        stream.vertex3d(1e-300, 1.7e308, -3.5);
        stream.texCoord2d(0.3333333333333333, 0.6666666666666666);
        stream.end();

        RecordingSink sink = new RecordingSink();
        replayInto(stream, sink);

        assertEquals(List.of(
                "begin:" + org.lwjgl.opengl.GL11.GL_QUADS,
                "texCoord2f:0.25,0.75",
                "color4ub:-1,-128,-1,0",
                "color3ub:-128,1,127",
                "color4f:1.0,0.5,0.25,0.125",
                "color3f:0.1,0.2,0.3",
                "color3d:0.123456789,-0.987654321,1.0E300",
                "normal3f:0.0,0.0,1.0",
                "vertex2f:3.5,-4.25",
                "vertex3f:1.0,2.0,3.0",
                "vertex2d:123456.789,-987654.321",
                "vertex3d:1.0E-300,1.7E308,-3.5",
                "texCoord2d:0.3333333333333333,0.6666666666666666",
                "end"), sink.calls);
    }

    @Test
    void growthAcrossCapacityPreservesAllOps() {
        VertexStream stream = new VertexStream();
        int count = 10000;
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        for (int i = 0; i < count; i++) {
            stream.vertex2f(i, -i);
        }
        stream.end();

        RecordingSink sink = new RecordingSink();
        replayInto(stream, sink);
        assertEquals(count + 2, sink.calls.size());
        assertEquals("begin:" + org.lwjgl.opengl.GL11.GL_QUADS, sink.calls.get(0));
        assertEquals("vertex2f:0.0,0.0", sink.calls.get(1));
        assertEquals("vertex2f:" + (float) (count - 1) + "," + (float) -(count - 1), sink.calls.get(count));
        assertEquals("end", sink.calls.get(count + 1));
    }

    @Test
    void copyOutThenResetKeepsCopiedContentIntact() {
        VertexStream stream = new VertexStream();
        stream.begin(org.lwjgl.opengl.GL11.GL_TRIANGLES);
        stream.vertex2f(1f, 1f);
        stream.end();
        byte[] firstCopy = new byte[stream.length()];
        stream.copyTo(firstCopy);
        stream.reset();
        assertTrue(stream.isEmpty(), "reset 后流必须为空");
        assertEquals(0, stream.length());

        stream.begin(org.lwjgl.opengl.GL11.GL_LINES);
        stream.vertex2f(9f, 9f);
        stream.end();

        RecordingSink firstSink = new RecordingSink();
        VertexStream.replay(firstCopy, firstCopy.length, firstSink);
        RecordingSink secondSink = new RecordingSink();
        replayInto(stream, secondSink);
        assertEquals(List.of("begin:" + org.lwjgl.opengl.GL11.GL_TRIANGLES, "vertex2f:1.0,1.0", "end"),
                firstSink.calls);
        assertEquals(List.of("begin:" + org.lwjgl.opengl.GL11.GL_LINES, "vertex2f:9.0,9.0", "end"),
                secondSink.calls);
    }

    @Test
    void transferBufferHandsOffContentAndStreamContinuesFresh() {
        VertexStream stream = new VertexStream();
        stream.begin(org.lwjgl.opengl.GL11.GL_TRIANGLES);
        stream.vertex2f(1f, 2f);
        stream.vertex2f(3f, 4f);
        stream.end();
        int handedLength = stream.length();
        byte[] handed = stream.transferBuffer();

        RecordingSink firstSink = new RecordingSink();
        VertexStream.replay(handed, handedLength, firstSink);
        assertEquals(List.of(
                "begin:" + org.lwjgl.opengl.GL11.GL_TRIANGLES,
                "vertex2f:1.0,2.0",
                "vertex2f:3.0,4.0",
                "end"), firstSink.calls);
        assertTrue(stream.isEmpty(), "移交后流必须为空");
        assertEquals(0, stream.length());

        stream.begin(org.lwjgl.opengl.GL11.GL_LINES);
        stream.vertex2f(9f, 9f);
        stream.end();
        RecordingSink firstAgain = new RecordingSink();
        VertexStream.replay(handed, handedLength, firstAgain);
        assertEquals(List.of(
                "begin:" + org.lwjgl.opengl.GL11.GL_TRIANGLES,
                "vertex2f:1.0,2.0",
                "vertex2f:3.0,4.0",
                "end"), firstAgain.calls);
    }

    @Test
    void streamStateInstructionsRoundtripInOrder() {
        VertexStream stream = new VertexStream();
        stream.bindTexture(42);
        stream.enable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        stream.enable(org.lwjgl.opengl.GL11.GL_BLEND);
        stream.blendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE);
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        stream.color4ub((byte) 255, (byte) 128, (byte) 64, (byte) 32);
        stream.texCoord2f(0f, 0f);
        stream.vertex2f(0f, 0f);
        stream.texCoord2f(1f, 0f);
        stream.vertex2f(1f, 0f);
        stream.end();
        stream.disable(org.lwjgl.opengl.GL11.GL_BLEND);

        RecordingSink sink = new RecordingSink();
        replayInto(stream, sink);
        assertEquals(List.of(
                "bindTexture:42",
                "enable:" + org.lwjgl.opengl.GL11.GL_TEXTURE_2D,
                "enable:" + org.lwjgl.opengl.GL11.GL_BLEND,
                "blendFunc:" + org.lwjgl.opengl.GL11.GL_SRC_ALPHA + "," + org.lwjgl.opengl.GL11.GL_ONE,
                "begin:" + org.lwjgl.opengl.GL11.GL_QUADS,
                "color4ub:-1,-128,64,32",
                "texCoord2f:0.0,0.0",
                "vertex2f:0.0,0.0",
                "texCoord2f:1.0,0.0",
                "vertex2f:1.0,0.0",
                "end",
                "disable:" + org.lwjgl.opengl.GL11.GL_BLEND), sink.calls);
    }

    @Test
    void consecutiveQuadsShareOneStreamBuffer() {
        VertexStream stream = new VertexStream();
        for (int quad = 0; quad < 2; quad++) {
            stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
            stream.texCoord2f(0f, 0f);
            stream.vertex2f(quad, 0f);
            stream.texCoord2f(1f, 0f);
            stream.vertex2f(quad, 1f);
            stream.end();
        }
        int length = stream.length();
        byte[] handed = stream.transferBuffer();

        RecordingSink sink = new RecordingSink();
        VertexStream.replay(handed, length, sink);
        assertEquals(List.of(
                "begin:" + org.lwjgl.opengl.GL11.GL_QUADS,
                "texCoord2f:0.0,0.0", "vertex2f:0.0,0.0",
                "texCoord2f:1.0,0.0", "vertex2f:0.0,1.0",
                "end",
                "begin:" + org.lwjgl.opengl.GL11.GL_QUADS,
                "texCoord2f:0.0,0.0", "vertex2f:1.0,0.0",
                "texCoord2f:1.0,0.0", "vertex2f:1.0,1.0",
                "end"), sink.calls);
    }

    @Test
    void prewarmCapacityTracksRecentBatchPeak() {
        VertexStream stream = new VertexStream();
        int initial = stream.prewarmCapacity();

        stream.begin(org.lwjgl.opengl.GL11.GL_LINES);
        stream.vertex2f(1f, 2f);
        stream.end();
        stream.transferBuffer();
        assertEquals(initial, stream.prewarmCapacity(), "小批次不得改变预热容量");

        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        for (int i = 0; i < 2000; i++) {
            stream.vertex2f(i, -i);
        }
        stream.end();
        int large = stream.length();
        stream.transferBuffer();
        assertTrue(stream.prewarmCapacity() >= large, "大批次必须撑大预热容量到实际字节数");
    }

    @Test
    void prewarmPeakEvictsAfterWindowSlidesPast() {
        VertexStream stream = new VertexStream();
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        for (int i = 0; i < 2000; i++) {
            stream.vertex2f(i, -i);
        }
        stream.end();
        int large = stream.length();
        stream.transferBuffer();
        assertTrue(stream.prewarmCapacity() >= large);

        for (int i = 0; i < VertexStream.PREWARM_WINDOW; i++) {
            stream.begin(org.lwjgl.opengl.GL11.GL_LINES);
            stream.vertex2f(1f, 2f);
            stream.end();
            stream.transferBuffer();
        }
        assertTrue(stream.prewarmCapacity() < large, "峰值滑出窗口后预热容量必须回落");
    }

    @Test
    void prewarmCapacityIsCappedAtMaxPrewarmCapacity() {
        VertexStream stream = new VertexStream();
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        for (int i = 0; i < 6000; i++) {
            stream.vertex3d(i, i, i);
        }
        stream.end();
        assertTrue(stream.length() > 128 * 1024, "测试批次应超过 128KB");

        byte[] handed = stream.transferBuffer();
        assertNotNull(handed);
        assertEquals(VertexStream.MAX_PREWARM_CAPACITY, stream.prewarmCapacity(),
                "超大批次后预热容量必须封顶在 MAX_PREWARM_CAPACITY，避免向后续小批扩散大缓冲");
    }

    @Test
    void opSpriteEncodes62BytesAndRoundtripsExactPayloadAndFlags() {
        VertexStream stream = new VertexStream();
        int flags = VertexStream.SPRITE_FLAG_BIND_TEXTURE | VertexStream.SPRITE_FLAG_CLAMP;
        int rgba = 0x12345678;
        stream.sprite(flags, 777, rgba,
                org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE,
                12.5f, -34.25f, 64f, 32f, 16f, 8f, 45.5f,
                0.125f, 0.25f, 0.5f, 0.75f);
        assertEquals(VertexStream.OP_SPRITE_BYTES, stream.length());
        assertEquals(1, stream.spriteCount());
        assertTrue(stream.hasPendingMatrixOps());
        assertFalse(stream.hasPendingUntrackedStateOps());

        RecordingSink sink = new RecordingSink();
        replayInto(stream, sink);
        assertEquals(List.of("sprite:" + flags + ",777," + rgba + ","
                + org.lwjgl.opengl.GL11.GL_SRC_ALPHA + "," + org.lwjgl.opengl.GL11.GL_ONE
                + ",12.5,-34.25,64.0,32.0,16.0,8.0,45.5,0.125,0.25,0.5,0.75"), sink.calls);

        stream.transferBuffer();
        assertEquals(0, stream.spriteCount());
    }

    @Test
    void nestedBeginIsIgnoredAndSingleEndClosesPrimitive() {
        VertexStream stream = new VertexStream();
        stream.begin(org.lwjgl.opengl.GL11.GL_LINES);
        assertTrue(stream.hasOpenSegment());
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        assertTrue(stream.hasOpenSegment());
        stream.vertex2f(1f, 2f);
        stream.end();
        assertFalse(stream.hasOpenSegment());

        RecordingSink sink = new RecordingSink();
        replayInto(stream, sink);
        assertEquals(List.of(
                "begin:" + org.lwjgl.opengl.GL11.GL_LINES,
                "vertex2f:1.0,2.0",
                "end"), sink.calls);
    }

    @Test
    void strayEndIsIgnoredAndDoesNotBreakSubsequentBegin() {
        VertexStream stream = new VertexStream();
        assertFalse(stream.hasOpenSegment());
        stream.end();
        assertFalse(stream.hasOpenSegment());
        assertTrue(stream.isEmpty());

        stream.begin(org.lwjgl.opengl.GL11.GL_TRIANGLES);
        assertTrue(stream.hasOpenSegment());
        stream.vertex2f(3f, 4f);
        stream.end();
        assertFalse(stream.hasOpenSegment());

        RecordingSink sink = new RecordingSink();
        replayInto(stream, sink);
        assertEquals(List.of(
                "begin:" + org.lwjgl.opengl.GL11.GL_TRIANGLES,
                "vertex2f:3.0,4.0",
                "end"), sink.calls);
    }

    @Test
    void resetClearsOpenPrimitiveState() {
        VertexStream stream = new VertexStream();
        stream.begin(org.lwjgl.opengl.GL11.GL_QUADS);
        stream.vertex2f(1f, 2f);
        assertTrue(stream.hasOpenSegment());

        stream.reset();
        assertFalse(stream.hasOpenSegment());
        assertTrue(stream.isEmpty());

        stream.begin(org.lwjgl.opengl.GL11.GL_LINES);
        stream.vertex2f(5f, 6f);
        stream.end();

        RecordingSink sink = new RecordingSink();
        replayInto(stream, sink);
        assertEquals(List.of(
                "begin:" + org.lwjgl.opengl.GL11.GL_LINES,
                "vertex2f:5.0,6.0",
                "end"), sink.calls);
    }
}
