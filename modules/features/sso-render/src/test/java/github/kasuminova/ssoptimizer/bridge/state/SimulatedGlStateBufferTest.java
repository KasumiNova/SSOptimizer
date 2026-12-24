package github.kasuminova.ssoptimizer.bridge.state;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SimulatedGlStateBufferTest {

    @Test
    void getIntegerViewportPreservesPositionAndSentinels() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onViewport(10, 20, 1280, 720);

        final IntBuffer directZero = ByteBuffer.allocateDirect(6 * Integer.BYTES)
                .order(ByteOrder.nativeOrder()).asIntBuffer();
        fillIntSentinel(directZero, -999);
        directZero.position(0).limit(4);
        assertTrue(state.getInteger(GL11.GL_VIEWPORT, directZero));
        assertEquals(0, directZero.position());
        assertEquals(4, directZero.limit());
        directZero.limit(directZero.capacity());
        assertEquals(10, directZero.get(0));
        assertEquals(20, directZero.get(1));
        assertEquals(1280, directZero.get(2));
        assertEquals(720, directZero.get(3));
        assertEquals(-999, directZero.get(4));
        assertEquals(-999, directZero.get(5));

        final IntBuffer heapOffset = IntBuffer.allocate(8);
        fillIntSentinel(heapOffset, -777);
        heapOffset.position(2).limit(6);
        assertTrue(state.getInteger(GL11.GL_VIEWPORT, heapOffset));
        assertEquals(2, heapOffset.position());
        assertEquals(6, heapOffset.limit());
        heapOffset.limit(heapOffset.capacity());
        assertEquals(-777, heapOffset.get(0));
        assertEquals(-777, heapOffset.get(1));
        assertEquals(10, heapOffset.get(2));
        assertEquals(20, heapOffset.get(3));
        assertEquals(1280, heapOffset.get(4));
        assertEquals(720, heapOffset.get(5));
        assertEquals(-777, heapOffset.get(6));
        assertEquals(-777, heapOffset.get(7));

        heapOffset.position(5).limit(8);
        assertFalse(state.getInteger(GL11.GL_VIEWPORT, heapOffset));
        assertEquals(5, heapOffset.position());
        assertEquals(8, heapOffset.limit());
        assertEquals(-777, heapOffset.get(6));
    }

    @Test
    void getFloatAlphaRefPreservesPositionAndSentinels() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onAlphaFunc(GL11.GL_GREATER, 0.375f);

        final FloatBuffer zeroPos = FloatBuffer.allocate(3);
        fillFloatSentinel(zeroPos, -12.5f);
        zeroPos.position(0).limit(1);
        assertTrue(state.getFloat(GL11.GL_ALPHA_TEST_REF, zeroPos));
        assertEquals(0, zeroPos.position());
        assertEquals(1, zeroPos.limit());
        zeroPos.limit(zeroPos.capacity());
        assertEquals(0.375f, zeroPos.get(0));
        assertEquals(-12.5f, zeroPos.get(1));

        final FloatBuffer directOffset = ByteBuffer.allocateDirect(5 * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        fillFloatSentinel(directOffset, -33.25f);
        directOffset.position(2).limit(3);
        assertTrue(state.getFloat(GL11.GL_ALPHA_TEST_REF, directOffset));
        assertEquals(2, directOffset.position());
        assertEquals(3, directOffset.limit());
        directOffset.limit(directOffset.capacity());
        assertEquals(-33.25f, directOffset.get(0));
        assertEquals(-33.25f, directOffset.get(1));
        assertEquals(0.375f, directOffset.get(2));
        assertEquals(-33.25f, directOffset.get(3));
        assertEquals(-33.25f, directOffset.get(4));

        directOffset.position(3).limit(3);
        assertFalse(state.getFloat(GL11.GL_ALPHA_TEST_REF, directOffset));
        assertEquals(3, directOffset.position());
        assertEquals(3, directOffset.limit());
    }

    @Test
    void getFloatMatricesPreservePositionAndSentinels() {
        final SimulatedGlState state = new SimulatedGlState();
        state.onMatrixMode(GL11.GL_MODELVIEW);
        state.onTranslate(3.0, 4.0, 5.0);
        state.onMatrixMode(GL11.GL_PROJECTION);
        state.onScale(2.0, 3.0, 4.0);
        state.onMatrixMode(GL11.GL_TEXTURE);
        state.onTranslate(0.5, 0.25, 0.0);

        final float[] expectedModelview = {
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                3f, 4f, 5f, 1f
        };
        final float[] expectedProjection = {
                2f, 0f, 0f, 0f,
                0f, 3f, 0f, 0f,
                0f, 0f, 4f, 0f,
                0f, 0f, 0f, 1f
        };
        final float[] expectedTexture = {
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0.5f, 0.25f, 0f, 1f
        };

        assertMatrixRead(state, GL11.GL_MODELVIEW_MATRIX, expectedModelview, true, 0);
        assertMatrixRead(state, GL11.GL_MODELVIEW_MATRIX, expectedModelview, true, 3);
        assertMatrixRead(state, GL11.GL_PROJECTION_MATRIX, expectedProjection, false, 2);
        assertMatrixRead(state, GL11.GL_TEXTURE_MATRIX, expectedTexture, true, 4);

        final FloatBuffer tooSmall = FloatBuffer.allocate(18);
        fillFloatSentinel(tooSmall, -55.0f);
        tooSmall.position(3).limit(18);
        assertFalse(state.getFloat(GL11.GL_MODELVIEW_MATRIX, tooSmall));
        assertEquals(3, tooSmall.position());
        assertEquals(18, tooSmall.limit());
        for (int i = 0; i < tooSmall.capacity(); i++) {
            assertEquals(-55.0f, tooSmall.get(i));
        }
    }

    @Test
    void capabilityTrackingAndInvalidationMatchStateTransitions() {
        final SimulatedGlState state = new SimulatedGlState();
        for (final int cap : SimulatedGlState.TRACKED_CAPS) {
            assertEquals(Boolean.FALSE, state.getBoolean(cap));
        }
        assertNull(state.getBoolean(GL11.GL_DEPTH_TEST));

        state.onEnable(GL11.GL_BLEND);
        state.onEnable(GL11.GL_SCISSOR_TEST);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_SCISSOR_TEST));

        state.onPushAttrib(GL11.GL_COLOR_BUFFER_BIT);
        state.onDisable(GL11.GL_BLEND);
        state.onDisable(GL11.GL_SCISSOR_TEST);
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_SCISSOR_TEST));

        state.onPopAttrib();
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        assertEquals(Boolean.FALSE, state.getBoolean(GL11.GL_SCISSOR_TEST));

        state.onCallList(999);
        assertNull(state.getBoolean(GL11.GL_BLEND));
        assertNull(state.getBoolean(GL11.GL_SCISSOR_TEST));

        state.adoptBoolean(GL11.GL_BLEND, true);
        assertEquals(Boolean.TRUE, state.getBoolean(GL11.GL_BLEND));
        assertNull(state.getBoolean(GL11.GL_SCISSOR_TEST));
    }

    private static void assertMatrixRead(final SimulatedGlState state, final int pname,
                                         final float[] expected, final boolean direct, final int offset) {
        final int total = offset + 16 + 2;
        final FloatBuffer buf = direct
                ? ByteBuffer.allocateDirect(total * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
                : FloatBuffer.allocate(total);
        fillFloatSentinel(buf, -88.5f);
        buf.position(offset).limit(offset + 16);

        assertTrue(state.getFloat(pname, buf));
        assertEquals(offset, buf.position());
        assertEquals(offset + 16, buf.limit());
        buf.limit(total);

        for (int i = 0; i < offset; i++) {
            assertEquals(-88.5f, buf.get(i));
        }
        for (int i = 0; i < 16; i++) {
            assertEquals(expected[i], buf.get(offset + i), 1e-6f);
        }
        for (int i = offset + 16; i < total; i++) {
            assertEquals(-88.5f, buf.get(i));
        }
    }

    private static void fillIntSentinel(final IntBuffer buf, final int sentinel) {
        for (int i = 0; i < buf.capacity(); i++) {
            buf.put(i, sentinel);
        }
    }

    private static void fillFloatSentinel(final FloatBuffer buf, final float sentinel) {
        for (int i = 0; i < buf.capacity(); i++) {
            buf.put(i, sentinel);
        }
    }
}
