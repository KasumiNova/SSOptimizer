package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;

public final class EXTFramebufferObject extends EXTFramebufferObjectGen {

    private EXTFramebufferObject() {
    }

    public static void glBindFramebufferEXT(int target, int framebuffer) {
        BridgeSupport.simulatedState().onBindFramebuffer(target, framebuffer);
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.EXTFramebufferObject.glBindFramebufferEXT(target, framebuffer);
            BridgeSupport.onExecutedBindFramebuffer(target, framebuffer);
        });
    }

    public static int glCheckFramebufferStatusEXT(int target) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.EXTFramebufferObject.glCheckFramebufferStatusEXT(target));
    }

}
