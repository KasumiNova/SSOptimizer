package github.kasuminova.ssoptimizer.common.render.list;

import com.fs.graphics.util.GLListManager;
import com.fs.graphics.util.GLListManager.GLListToken;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RetainedStreamCache;
import org.jspecify.annotations.Nullable;

/**
 * 将游戏原版 {@link GLListManager} 适配至 {@link RetainedStreamCache}，避免驱动 Display List 开销。
 */
public final class RetainedListManager {

    public static final int TEXTURED_LIST_MAX_AGE_FRAMES = RetainedStreamCache.TEXTURED_LIST_MAX_AGE_FRAMES;

    private static final Runnable SET_BUILDING_FLAG   = () -> GLListManager.buildingList = true;
    private static final Runnable CLEAR_BUILDING_FLAG = () -> GLListManager.buildingList = false;

    static {
        RetainedStreamCache.registerResetListener(CLEAR_BUILDING_FLAG);
    }

    static final class RetainedListToken extends GLListToken {

        final RetainedStreamCache.Entry entry;

        RetainedListToken(final RetainedStreamCache.Entry entry) {
            super(-1);
            this.entry = entry;
        }

    }

    private RetainedListManager() {
    }

    public static boolean isRecordingList() {
        if (BridgeSupport.installedQueue() == null) {
            return GLListManager.buildingList;
        }
        return RetainedStreamCache.isRecording();
    }

    public static @Nullable GLListToken beginList() {
        if (GLListManager.suspend) {
            return null;
        }
        final RetainedStreamCache.Entry entry = RetainedStreamCache.beginCapture(SET_BUILDING_FLAG);
        return entry != null ? new RetainedListToken(entry) : null;
    }

    public static void endList() {
        if (GLListManager.suspend) {
            return;
        }
        RetainedStreamCache.endCapture(CLEAR_BUILDING_FLAG);
    }

    public static boolean callList(final @Nullable GLListToken rawToken) {
        if (GLListManager.suspend || !(rawToken instanceof RetainedListToken token)) {
            return false;
        }
        return RetainedStreamCache.replay(token.entry);
    }

    public static void invalidateList(final @Nullable GLListToken rawToken) {
        if (rawToken instanceof RetainedListToken token) {
            RetainedStreamCache.invalidate(token.entry);
        }
    }

    public static void nextFrame() {
        RetainedStreamCache.nextFrame(CLEAR_BUILDING_FLAG);
    }

    public static void reset() {
        RetainedStreamCache.reset();
        GLListManager.buildingList = false;
    }

    public static void invalidateTexturedLists() {
        RetainedStreamCache.invalidateTextured();
    }

    public static void clearIncompleteCaptureIfActive() {
        RetainedStreamCache.clearIncompleteCaptureIfActive(CLEAR_BUILDING_FLAG);
    }

}
