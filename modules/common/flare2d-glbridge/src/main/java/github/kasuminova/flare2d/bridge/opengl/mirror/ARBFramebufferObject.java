package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;

public final class ARBFramebufferObject extends ARBFramebufferObjectGen {

    private ARBFramebufferObject() {
    }

    public static void glBindFramebuffer(int target, int framebuffer) {
        BridgeSupport.simulatedState().onBindFramebuffer(target, framebuffer);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.ARBFramebufferObject.glBindFramebuffer(target, framebuffer);
            BridgeSupport.onExecutedBindFramebuffer(target, framebuffer);
        });
    }

    public static int glCheckFramebufferStatus(int target) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.ARBFramebufferObject.glCheckFramebufferStatus(target));
    }

}
