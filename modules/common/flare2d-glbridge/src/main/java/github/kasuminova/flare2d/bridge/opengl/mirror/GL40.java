package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;

public final class GL40 extends GL40Gen {
    private GL40() {
    }

    public static void glBlendFunci(int buf, int src, int dst) {
        BridgeSupport.simulatedState().invalidateBlendFunc();
        BridgeSupport.invalidateStateBlend();
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL40.glBlendFunci(buf, src, dst);
            BridgeSupport.onExecutedBlendFuncUnknown();
        });
    }

    public static void glBlendFuncSeparatei(int buf, int srcRGB, int dstRGB, int srcAlpha, int dstAlpha) {
        BridgeSupport.simulatedState().invalidateBlendFunc();
        BridgeSupport.invalidateStateBlend();
        BridgeSupport.enqueue(() -> {
            org.lwjgl.opengl.GL40.glBlendFuncSeparatei(buf, srcRGB, dstRGB, srcAlpha, dstAlpha);
            BridgeSupport.onExecutedBlendFuncUnknown();
        });
    }

    public static int glGetSubroutineIndex(int program, int shadertype, CharSequence name) {
        String nameStr = name.toString();
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL40.glGetSubroutineIndex(program, shadertype, nameStr));
    }

    public static int glGetSubroutineUniformLocation(int program, int shadertype, CharSequence name) {
        String nameStr = name.toString();
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL40.glGetSubroutineUniformLocation(program, shadertype, nameStr));
    }
}
