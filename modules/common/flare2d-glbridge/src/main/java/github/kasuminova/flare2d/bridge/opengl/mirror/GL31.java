package github.kasuminova.flare2d.bridge.opengl.mirror;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;

public final class GL31 extends GL31Gen {
    private GL31() {
    }

    public static int glGetUniformBlockIndex(int program, CharSequence uniformBlockName) {
        String name = uniformBlockName.toString();
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL31.glGetUniformBlockIndex(program, name));
    }

    public static int glGetUniformBlockIndex(int program, java.nio.ByteBuffer uniformBlockName) {
        String name = readNullTerminatedName(uniformBlockName);
        return BridgeSupport.blockingGetResource(() -> org.lwjgl.opengl.GL31.glGetUniformBlockIndex(program, name));
    }

    private static String readNullTerminatedName(java.nio.ByteBuffer name) {
        java.nio.ByteBuffer view = name.duplicate();
        StringBuilder sb = new StringBuilder(view.remaining());
        while (view.hasRemaining()) {
            byte b = view.get();
            if (b == 0) {
                break;
            }
            sb.append((char) (b & 0xFF));
        }
        return sb.toString();
    }
}
