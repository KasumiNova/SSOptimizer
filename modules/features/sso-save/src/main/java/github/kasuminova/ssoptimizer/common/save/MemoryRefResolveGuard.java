package github.kasuminova.ssoptimizer.common.save;

import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * 新引擎安装前阻止 Memory 引用解析删除键，并在安装后重放。
 */
public final class MemoryRefResolveGuard {

    private static final Logger LOGGER = Logger.getLogger(MemoryRefResolveGuard.class);

    public interface PendingResolution { void ssoptimizer$rerunResolution(); }

    private static volatile boolean unsafeWindow;

    private static volatile @Nullable Object engineAtHead;

    private static final Object PENDING_LOCK = new Object();

    private static final List<PendingResolution> PENDING_ORDERED = new ArrayList<>();
    private static final Set<PendingResolution>  PENDING_SEEN    = Collections.newSetFromMap(new IdentityHashMap<>());

    private MemoryRefResolveGuard() {
    }

    public static void enterLoad() {
        enterLoad(com.fs.starfarer.campaign.CampaignEngine.getInstance());
    }

    static void enterLoad(final @Nullable Object currentEngine) {
        synchronized (PENDING_LOCK) {
            PENDING_ORDERED.clear();
            PENDING_SEEN.clear();
            engineAtHead = currentEngine;
            unsafeWindow = true;
        }
    }

    public static void onEngineInstalled(final @Nullable Object installedEngine) {
        final List<PendingResolution> batch;
        synchronized (PENDING_LOCK) {
            if (!unsafeWindow || installedEngine == engineAtHead) {
                return;
            }
            unsafeWindow = false;
            batch = drainLocked();
        }
        runFixups(batch);
    }

    public static void loadFinished() {
        synchronized (PENDING_LOCK) {
            unsafeWindow = false;
            engineAtHead = null;
            PENDING_ORDERED.clear();
            PENDING_SEEN.clear();
        }
    }

    public static boolean recordIfUnsafeWindow(final PendingResolution memory) {
        if (!unsafeWindow) {
            return false;
        }
        synchronized (PENDING_LOCK) {
            if (!unsafeWindow) {
                return false;
            }
            if (PENDING_SEEN.add(memory)) {
                PENDING_ORDERED.add(memory);
            }
            return true;
        }
    }

    private static List<PendingResolution> drainLocked() {
        if (PENDING_ORDERED.isEmpty()) {
            return List.of();
        }
        final List<PendingResolution> batch = new ArrayList<>(PENDING_ORDERED);
        PENDING_ORDERED.clear();
        PENDING_SEEN.clear();
        return batch;
    }

    private static void runFixups(final List<PendingResolution> batch) {
        if (batch.isEmpty()) {
            return;
        }
        int failures = 0;
        for (final PendingResolution memory : batch) {
            try {
                memory.ssoptimizer$rerunResolution();
            } catch (Throwable t) {
                failures++;
                LOGGER.error("[SSOptimizer] Memory 引用重放解析失败", t);
            }
        }
        final String summary = String.format(
                "[SSOptimizer] 读档窗口守卫：重放 %d 个 Memory 的引用解析（失败 %d）", batch.size(), failures);
        if (failures > 0) {
            LOGGER.warn(summary);
        } else {
            LOGGER.debug(summary);
        }
    }

}
