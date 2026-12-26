package github.kasuminova.ssoptimizer.bridge.opengl;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;

public final class EXTFramebufferObject extends EXTFramebufferObjectGen {
    private EXTFramebufferObject() {
    }

    public static void glBindFramebufferEXT(int target, int framebuffer) {
        if (target == org.lwjgl.opengl.EXTFramebufferObject.GL_FRAMEBUFFER_EXT) {
            BridgeSupport.setFramebufferBinding(framebuffer);
        }
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.EXTFramebufferObject.glBindFramebufferEXT(target, framebuffer);
            BridgeSupport.onExecutedBindFramebuffer(target, framebuffer);
        });
    }

    public static int glCheckFramebufferStatusEXT(int target) {
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.EXTFramebufferObject.glCheckFramebufferStatusEXT(target));
    }
}
