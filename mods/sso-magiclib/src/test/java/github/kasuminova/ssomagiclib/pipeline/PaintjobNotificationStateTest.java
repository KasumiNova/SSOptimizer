package github.kasuminova.ssomagiclib.pipeline;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PaintjobNotificationStateTest {

    @Test
    void staysCleanUntilVersionOrSizeFingerprintChanges() {
        PaintjobNotificationState state = new PaintjobNotificationState();
        assertTrue(state.needsScan(2, 5, 1));

        long version = state.currentVersion();
        state.markSynced(version, 2, 5, 1, false);
        assertFalse(state.needsScan(2, 5, 1));

        assertTrue(state.needsScan(3, 5, 1));
        assertTrue(state.needsScan(2, 6, 1));
        assertTrue(state.needsScan(2, 5, 2));

        state.markDirty();
        assertTrue(state.needsScan(2, 5, 1));
    }

    @Test
    void remainsDirtyOnScanErrorOrReentrantMutation() {
        PaintjobNotificationState state = new PaintjobNotificationState();
        long startVersion = state.currentVersion();

        state.markSynced(startVersion, 1, 2, 1, true);
        assertTrue(state.needsScan(1, 2, 1));

        long nextStart = state.currentVersion();
        state.markDirty();
        state.markSynced(nextStart, 1, 2, 1, false);
        assertTrue(state.needsScan(1, 2, 1));

        long cleanStart = state.currentVersion();
        state.markSynced(cleanStart, 1, 2, 1, false);
        assertFalse(state.needsScan(1, 2, 1));
    }

    @Test
    void rebuildsNotifiedIndexOnInvalidationAndExternalSizeDrift() {
        PaintjobNotificationState state = new PaintjobNotificationState();
        List<String> notifiedList = new ArrayList<>();
        notifiedList.add("pj_a");

        state.ensureNotifiedIndex(notifiedList);
        assertTrue(state.isNotified("pj_a"));
        assertFalse(state.isNotified("pj_b"));

        notifiedList.add("pj_b");
        state.recordNotified("pj_b", notifiedList);
        assertTrue(state.isNotified("pj_b"));

        // 模拟外部直接修改通知列表（绕过 markNotifiedDirty）导致长度漂移
        notifiedList.clear();
        notifiedList.add("pj_c");
        state.ensureNotifiedIndex(notifiedList);
        assertFalse(state.isNotified("pj_a"));
        assertFalse(state.isNotified("pj_b"));
        assertTrue(state.isNotified("pj_c"));

        // 模拟 markAsAlreadyNotifiedPlayerOfNewUnlock 等长度替换
        notifiedList.set(0, "pj_d");
        state.markNotifiedDirty();
        state.ensureNotifiedIndex(notifiedList);
        assertFalse(state.isNotified("pj_c"));
        assertTrue(state.isNotified("pj_d"));
    }

    @Test
    void recordNotifiedResyncsWhenReentrantCallAltersList() {
        PaintjobNotificationState state = new PaintjobNotificationState();
        List<String> notifiedList = new ArrayList<>();
        notifiedList.add("pj_old");
        state.ensureNotifiedIndex(notifiedList);

        // 模拟回调中先清空并重写通知列表，再追加新通知项
        notifiedList.clear();
        notifiedList.add("pj_reentrant");
        state.markNotifiedDirty();
        notifiedList.add("pj_new");
        state.recordNotified("pj_new", notifiedList);

        assertFalse(state.isNotified("pj_old"));
        assertTrue(state.isNotified("pj_reentrant"));
        assertTrue(state.isNotified("pj_new"));
    }

}
