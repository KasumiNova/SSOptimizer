package github.kasuminova.ssomagiclib.pipeline;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class PaintjobNotificationState {

    private long    mutationVersion;
    private boolean clean;
    private long    syncedVersion;
    private int     lastUnlockedSize  = -1;
    private int     lastPaintjobsSize = -1;
    private int     lastNotifiedSize  = -1;

    private final Set<String> notifiedIds = new HashSet<>();

    private boolean notifiedIndexValid;
    private int     indexedNotifiedListSize = -1;

    public long currentVersion() {
        return mutationVersion;
    }

    public void markDirty() {
        mutationVersion++;
        clean = false;
    }

    public void markNotifiedDirty() {
        mutationVersion++;
        clean = false;
        notifiedIndexValid = false;
    }

    public boolean needsScan(int unlockedSize, int paintjobsSize, int notifiedSize) {
        if (!clean || syncedVersion != mutationVersion) {
            return true;
        }
        return unlockedSize != lastUnlockedSize
                || paintjobsSize != lastPaintjobsSize
                || notifiedSize != lastNotifiedSize;
    }

    public void ensureNotifiedIndex(List<String> notifiedList) {
        int currentSize = notifiedList.size();
        if (notifiedIndexValid && currentSize == indexedNotifiedListSize) {
            return;
        }
        notifiedIds.clear();
        for (int i = 0; i < currentSize; i++) {
            notifiedIds.add(notifiedList.get(i));
        }
        notifiedIndexValid = true;
        indexedNotifiedListSize = currentSize;
    }

    public boolean isNotified(String paintjobId) {
        return notifiedIds.contains(paintjobId);
    }

    public void recordNotified(String paintjobId, List<String> notifiedList) {
        int currentSize = notifiedList.size();
        if (notifiedIndexValid && currentSize == indexedNotifiedListSize + 1) {
            notifiedIds.add(paintjobId);
            indexedNotifiedListSize = currentSize;
        } else {
            notifiedIndexValid = false;
            ensureNotifiedIndex(notifiedList);
        }
    }

    public void markSynced(long scanStartVersion,
                           int unlockedSize,
                           int paintjobsSize,
                           int notifiedSize,
                           boolean hadError) {
        // 仅当本轮无异常且扫描期间没有发生重入写入时，才允许进入 clean 短路状态。
        if (hadError || scanStartVersion != mutationVersion) {
            clean = false;
            return;
        }
        clean = true;
        syncedVersion = scanStartVersion;
        lastUnlockedSize = unlockedSize;
        lastPaintjobsSize = paintjobsSize;
        lastNotifiedSize = notifiedSize;
    }

}
