package github.kasuminova.ssoptimizer.bridge.opengl;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;

public final class ARBFramebufferObject extends ARBFramebufferObjectGen {
    private ARBFramebufferObject() {
    }

    public static void glBindFramebuffer(int target, int framebuffer) {
        if (target == org.lwjgl.opengl.ARBFramebufferObject.GL_FRAMEBUFFER) {
            BridgeSupport.setFramebufferBinding(framebuffer);
        }
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.ARBFramebufferObject.glBindFramebuffer(target, framebuffer);
            BridgeSupport.onExecutedBindFramebuffer(target, framebuffer);
        });
    }

    public static int glCheckFramebufferStatus(int target) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.ARBFramebufferObject.glCheckFramebufferStatus(target));
    }
}
