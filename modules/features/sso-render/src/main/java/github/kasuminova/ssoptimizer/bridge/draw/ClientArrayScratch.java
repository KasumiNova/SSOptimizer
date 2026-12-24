package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.batch.PointerSnapshot;
import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

public final class ClientArrayScratch {
    private ByteBuffer colors;
    private FloatBuffer xy;
    private FloatBuffer uv;

    public void ensureVertexCapacity(final int vertices) {
        if (colors != null && colors.capacity() >= vertices * 4) {
            return;
        }
        final int capacity = MathBits.nextPowerOfTwo(Math.max(32, vertices));
        colors = ByteBuffer.allocateDirect(capacity * 4).order(ByteOrder.nativeOrder());
        xy = ByteBuffer.allocateDirect(capacity * 2 * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        uv = ByteBuffer.allocateDirect(capacity * 2 * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }

    public void clear() {
        colors.clear();
        xy.clear();
        uv.clear();
    }

    public void flip() {
        colors.flip();
        xy.flip();
        uv.flip();
    }

    public void put(final float x, final float y, final float u, final float v, final int rgba) {
        xy.put(x).put(y);
        uv.put(u).put(v);
        colors.put((byte) (rgba >>> 24)).put((byte) (rgba >>> 16)).put((byte) (rgba >>> 8)).put((byte) rgba);
    }

    public ByteBuffer colors() {
        return colors;
    }

    public FloatBuffer xy() {
        return xy;
    }

    public FloatBuffer uv() {
        return uv;
    }

    public static int prepareArrayBufferForClientPointers(final int currentBinding, final PointerSnapshot normal) {
        int binding = currentBinding;
        if (normal != null) {
            final int required = normal.data == null ? normal.vboId : 0;
            if (binding != required) {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, required);
                binding = required;
            }
            normal.apply();
        }
        if (binding != 0) {
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            binding = 0;
        }
        return binding;
    }

    public static void enableColorVertexTexCoordArrays() {
        GL11.glEnableClientState(GL11.GL_COLOR_ARRAY);
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
    }

    public static void bindSeparatePointers(final ByteBuffer colors, final FloatBuffer xy, final FloatBuffer uv) {
        GL11.glColorPointer(4, true, 0, colors);
        GL11.glVertexPointer(2, 0, xy);
        GL11.glTexCoordPointer(2, 0, uv);
    }

    public static void bindInterleavedPointers(final ByteBuffer vertices, final int stride) {
        vertices.position(0);
        GL11.glVertexPointer(2, GL11.GL_FLOAT, stride, vertices);
        vertices.position(8);
        GL11.glTexCoordPointer(2, GL11.GL_FLOAT, stride, vertices);
        vertices.position(16);
        GL11.glColorPointer(4, true, stride, vertices);
    }

    public static void drawArrays(final int mode, final int count, final boolean compilingDisplayList) {
        if (compilingDisplayList) {
            // 显示列表编译期间按值录制顶点，避免列表引用后续被复用的客户端数组。
            GL11.glBegin(mode);
            try {
                for (int i = 0; i < count; i++) {
                    GL11.glArrayElement(i);
                }
            } finally {
                GL11.glEnd();
            }
        } else {
            GL11.glDrawArrays(mode, 0, count);
        }
    }
}
