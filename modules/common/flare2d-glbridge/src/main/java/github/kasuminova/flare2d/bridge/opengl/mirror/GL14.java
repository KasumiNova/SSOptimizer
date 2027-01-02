package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.StateDedup;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

public final class GL14 extends GL14Gen {

    private GL14() {
    }

    public static void glBlendEquation(int mode) {
        BridgeSupport.simulatedState().onBlendEquation(mode);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL14.glBlendEquation(mode);
            BridgeSupport.onExecutedBlendEquation(mode);
        });
    }

    public static void glBlendFuncSeparate(int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        BridgeSupport.simulatedState().onBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
        BridgeSupport.enqueueState(StateDedup.TYPE_BLEND_FUNC_SEPARATE, srcRGB, dstRGB, srcAlpha, dstAlpha, () -> {
            org.lwjgl.opengl.GL14.glBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
            BridgeSupport.onExecutedBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
        });
    }

    public static void glMultiDrawArrays(int mode, java.nio.IntBuffer firsts, java.nio.IntBuffer counts) {
        ByteBuffer firstsSnapshot = BridgeSupport.pool().snapshot(firsts);
        ByteBuffer countsSnapshot = BridgeSupport.pool().snapshot(counts);
        BridgeSupport.enqueue(new MultiDrawArraysCommand(mode, firstsSnapshot, countsSnapshot));
    }

    private static final class MultiDrawArraysCommand implements DiscardableGlCommand {

        private final int mode;

        private @Nullable ByteBuffer firstsSnapshot;
        private @Nullable ByteBuffer countsSnapshot;

        private MultiDrawArraysCommand(final int mode,
                                       final ByteBuffer firstsSnapshot,
                                       final ByteBuffer countsSnapshot) {
            this.mode = mode;
            this.firstsSnapshot = firstsSnapshot;
            this.countsSnapshot = countsSnapshot;
        }

        @Override
        public void execute() {
            final ByteBuffer firsts = this.firstsSnapshot;
            final ByteBuffer counts = this.countsSnapshot;
            this.firstsSnapshot = null;
            this.countsSnapshot = null;
            if (firsts == null || counts == null) {
                releaseIfPresent(firsts);
                releaseIfPresent(counts);
                return;
            }
            try {
                org.lwjgl.opengl.GL14.glMultiDrawArrays(mode, firsts.asIntBuffer(), counts.asIntBuffer());
            } finally {
                BridgeSupport.releaseSnapshot(firsts);
                BridgeSupport.releaseSnapshot(counts);
            }
        }

        @Override
        public void discard() {
            final ByteBuffer firsts = this.firstsSnapshot;
            final ByteBuffer counts = this.countsSnapshot;
            this.firstsSnapshot = null;
            this.countsSnapshot = null;
            releaseIfPresent(firsts);
            releaseIfPresent(counts);
        }

        private static void releaseIfPresent(final @Nullable ByteBuffer buf) {
            if (buf != null) {
                BridgeSupport.releaseSnapshot(buf);
            }
        }

    }

}
