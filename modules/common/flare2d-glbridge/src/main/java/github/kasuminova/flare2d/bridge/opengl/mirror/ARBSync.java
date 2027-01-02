package github.kasuminova.flare2d.bridge.opengl.mirror;

import org.jspecify.annotations.Nullable;

import java.nio.IntBuffer;

public final class ARBSync extends ARBSyncGen {

    private ARBSync() {
    }

    public static GLSync glFenceSync(int condition, int flags) {
        return GL32.glFenceSync(condition, flags);
    }

    public static boolean glIsSync(@Nullable GLSync sync) {
        return GL32.glIsSync(sync);
    }

    public static void glDeleteSync(@Nullable GLSync sync) {
        GL32.glDeleteSync(sync);
    }

    public static int glClientWaitSync(GLSync sync, int flags, long timeout) {
        return GL32.glClientWaitSync(sync, flags, timeout);
    }

    public static void glWaitSync(GLSync sync, int flags, long timeout) {
        GL32.glWaitSync(sync, flags, timeout);
    }

    public static void glGetSync(GLSync sync, int pname, @Nullable IntBuffer length,
                                 IntBuffer values) {
        GL32.glGetSync(sync, pname, length, values);
    }

    public static int glGetSync(GLSync sync, int pname) {
        return GL32.glGetSync(sync, pname);
    }

    public static int glGetSynci(GLSync sync, int pname) {
        return GL32.glGetSynci(sync, pname);
    }

}
