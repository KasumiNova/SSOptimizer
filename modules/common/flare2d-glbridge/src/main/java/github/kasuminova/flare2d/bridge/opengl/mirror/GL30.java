package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.memory.BufferMapEmulator;
import github.kasuminova.flare2d.bridge.opengl.memory.RealMappingRegistry;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;

public final class GL30 extends GL30Gen {

    private GL30() {
    }

    public static void glBindFramebuffer(int target, int framebuffer) {
        BridgeSupport.simulatedState().onBindFramebuffer(target, framebuffer);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL30.glBindFramebuffer(target, framebuffer);
            BridgeSupport.onExecutedBindFramebuffer(target, framebuffer);
        });
    }

    public static int glCheckFramebufferStatus(int target) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL30.glCheckFramebufferStatus(target));
    }

    /**
     * 纯写映射使用录制侧仿真；读取、重入和未跟踪 target 阻塞映射真实 buffer。
     */
    public static @Nullable ByteBuffer glMapBufferRange(int target, long offset, long length, int access,
                                                        @Nullable ByteBuffer oldBuffer) {
        ByteBuffer mirror = BufferMapEmulator.tryEmulateMapRange(target, offset, length, access);
        if (mirror != null) {
            return mirror;
        }
        final ByteBuffer mapped = BridgeSupport.blockingGet(() -> org.lwjgl.opengl.GL30.glMapBufferRange(target, offset, length, access, oldBuffer));
        if (mapped != null) {
            RealMappingRegistry.track(BufferMapEmulator.boundBufferForCurrentThread(target), mapped);
        }
        return mapped;
    }

    public static void glBindFragDataLocation(int program, int colorNumber, CharSequence name) {
        String nameStr = name.toString();
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL30.glBindFragDataLocation(program, colorNumber, nameStr));
    }

    /**
     * 仿真映射由 unmap 整体上传，因此 flush 无需入队；真实映射仍按提交序执行。
     */
    public static void glFlushMappedBufferRange(int target, long offset, long length) {
        if (BufferMapEmulator.hasPendingMap(target)) {
            return;
        }
        BridgeSupport.enqueue(() -> org.lwjgl.opengl.GL30.glFlushMappedBufferRange(target, offset, length));
    }

}
