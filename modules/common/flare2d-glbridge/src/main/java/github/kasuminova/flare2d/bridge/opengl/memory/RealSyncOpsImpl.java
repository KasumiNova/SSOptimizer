package github.kasuminova.flare2d.bridge.opengl.memory;

public final class RealSyncOpsImpl implements RealSyncOps {

    public static final RealSyncOpsImpl INSTANCE = new RealSyncOpsImpl();

    private RealSyncOpsImpl() {
    }

    @Override
    public Object fenceSync(final int condition, final int flags) {
        return org.lwjgl.opengl.GL32C.glFenceSync(condition, flags);
    }

    @Override
    public void waitSync(final Object sync, final int flags, final long timeout) {
        org.lwjgl.opengl.GL32C.glWaitSync((Long) sync, flags, timeout);
    }

    @Override
    public int clientWaitSync(final Object sync, final int flags, final long timeout) {
        return org.lwjgl.opengl.GL32C.glClientWaitSync((Long) sync, flags, timeout);
    }

    @Override
    public int getSyncStatus(final Object sync) {
        return org.lwjgl.opengl.GL32C.glGetSynci((Long) sync, org.lwjgl.opengl.GL32C.GL_SYNC_STATUS, null);
    }

    @Override
    public void deleteSync(final Object sync) {
        org.lwjgl.opengl.GL32C.glDeleteSync((Long) sync);
    }

    @Override
    public void memoryBarrier(final int barriers) {
        org.lwjgl.opengl.GL42.glMemoryBarrier(barriers);
    }

    @Override
    public void flush() {
        org.lwjgl.opengl.GL11.glFlush();
    }

}
