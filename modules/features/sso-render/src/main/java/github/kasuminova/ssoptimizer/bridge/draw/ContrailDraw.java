package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.batch.PointerSnapshot;
import github.kasuminova.ssoptimizer.bridge.batch.VertexBatchCommand;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.render.queue.DiscardableGlCommand;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;

public abstract class ContrailDraw implements DiscardableGlCommand {
    protected static final int VERTEX_BYTES = 4 * Float.BYTES + 4;
    protected static final int STRIP_LIMIT = 262_144;
    private PointerSnapshot normal;
    protected CurrentColor currentColor;

    // 同一次 render 的条带在执行线程依序写入末色，所有纹理绑定之后才更新 OpenGL current color。
    public static final class CurrentColor {
        private byte r, g, b, a;

        public void restore(boolean queued) {
            if (queued) {
                GlDispatch.submit(VertexBatchCommand.owned(sink -> sink.color4ub(r, g, b, a)),
                        GlDispatch.STATE_IMPACT_NONE);
            } else {
                GL11.glColor4ub(r, g, b, a);
            }
        }
    }

    protected abstract ByteBuffer expand();

    protected abstract void releaseParameters();

    protected final void submitRecorded() {
        try {
            normal = BridgeSupport.pointerState().retainNormal();
        } catch (RuntimeException | Error failure) {
            discard();
            throw failure;
        }
        GlDispatch.submit(this, GlDispatch.STATE_IMPACT_NONE);
    }

    @Override
    public final void execute() {
        draw(true);
    }

    protected final void draw(boolean queued) {
        try {
            drawArrays(expand(), queued);
        } finally {
            try {
                if (queued) {
                    GlDispatch.onExternalGlStateChange();
                }
            } finally {
                discard();
            }
        }
    }

    @Override
    public final void discard() {
        try {
            if (normal != null) {
                normal.release();
            }
        } finally {
            normal = null;
            currentColor = null;
            releaseParameters();
        }
    }

    private void drawArrays(ByteBuffer vertices, boolean queued) {
        int initialBinding = queued ? BridgeSupport.executedArrayBufferBinding() : 0;
        int binding = initialBinding;
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            if (!queued) {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
            }
            binding = ClientArrayScratch.prepareArrayBufferForClientPointers(binding, normal);
            ClientArrayScratch.enableColorVertexTexCoordArrays();
            ClientArrayScratch.bindInterleavedPointers(vertices, VERTEX_BYTES);
            int count = vertices.limit() / VERTEX_BYTES;
            ClientArrayScratch.drawArrays(GL11.GL_QUAD_STRIP, count, queued && BridgeSupport.isCompilingDisplayList());
            int color = vertices.limit() - 4;
            currentColor.r = vertices.get(color);
            currentColor.g = vertices.get(color + 1);
            currentColor.b = vertices.get(color + 2);
            currentColor.a = vertices.get(color + 3);
        } finally {
            try {
                if (queued && binding != initialBinding) {
                    GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, initialBinding);
                }
            } finally {
                GL11.glPopClientAttrib();
            }
        }
    }
}
