package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport.Format;

import java.util.Locale;

/**
 * 追踪后台 BC 纹理压缩的批次进度与剩余时间估算。
 * 使用按 4x4 块数、目标格式与质量档加权的工作量计算进度和吞吐速率，避免大小图混排时进度跳变。
 */
public final class TextureCompressionProgressTracker {
    static final long SHOW_DELAY_NANOS = 150_000_000L;
    static final long FADE_IN_NANOS = 180_000_000L;
    static final long COMPLETION_HOLD_NANOS = 600_000_000L;
    static final long FADE_OUT_NANOS = 400_000_000L;
    static final long BATCH_MERGE_WINDOW_NANOS = 150_000_000L;
    static final long RATE_WINDOW_NANOS = 500_000_000L;
    static final long SHOW_IMMEDIATE_TASK_THRESHOLD = 4L;
    private static final double EARLY_CPU_BLEND_WINDOW_SECONDS = 1.0;
    private static final long MIN_ACTIVE_ETA_MILLIS = 500L;

    public record ProgressSnapshot(boolean visible,
                                   float alpha,
                                   float progress,
                                   long completedTasks,
                                   long failedTasks,
                                   long totalTasks,
                                   long activeTasks,
                                   long estimatedRemainingMillis,
                                   boolean completed) {
        public static final ProgressSnapshot HIDDEN =
                new ProgressSnapshot(false, 0.0f, 0.0f, 0L, 0L, 0L, 0L, -1L, false);
    }

    private final Object lock = new Object();

    private int workerThreadCount = 1;
    private boolean hasBatch;
    private boolean everShown;
    private long batchStartNanos;
    private long shownSinceNanos;
    private long idleSinceNanos;

    private long totalTasks;
    private long completedTasks;
    private long failedTasks;
    private long activeTasks;

    private long totalWorkUnits;
    private long completedWorkUnits;
    private long totalWorkerBusyNanos;

    private long rateWindowStartNanos;
    private long rateWindowWorkUnits;
    private double recentRateWorkPerSec = Double.NaN;

    private long etaAnchorNanos;
    private long etaAnchorMillis = -1L;

    public void setWorkerThreadCount(final int threads) {
        synchronized (lock) {
            workerThreadCount = Math.max(1, threads);
        }
    }

    public void onTaskSubmitted(final long workUnits, final long nowNanos) {
        final long safeWork = Math.max(1L, workUnits);
        synchronized (lock) {
            if (!hasBatch || (activeTasks == 0L && nowNanos - idleSinceNanos > BATCH_MERGE_WINDOW_NANOS)) {
                resetBatchLocked(nowNanos);
            } else if (activeTasks == 0L) {
                idleSinceNanos = 0L;
            }

            final long previousRemainingWork = Math.max(0L, totalWorkUnits - completedWorkUnits);
            totalTasks++;
            activeTasks++;
            totalWorkUnits += safeWork;

            // 新任务增加待压总量时，同步更新 ETA 锚点，避免预计时间滞后偏小或停留在已完成状态。
            if (etaAnchorMillis >= 0L) {
                final long newRemainingWork = Math.max(0L, totalWorkUnits - completedWorkUnits);
                if (previousRemainingWork > 0L) {
                    final long currentCountdown = currentCountdownMillisLocked(nowNanos);
                    if (currentCountdown >= 0L) {
                        final long scaled = Math.round(currentCountdown * ((double) newRemainingWork / previousRemainingWork));
                        etaAnchorMillis = Math.max(currentCountdown, scaled);
                        etaAnchorNanos = nowNanos;
                    }
                } else {
                    etaAnchorMillis = -1L;
                    updateEtaLocked(nowNanos);
                }
            }

            if (!everShown && totalTasks >= SHOW_IMMEDIATE_TASK_THRESHOLD) {
                everShown = true;
                shownSinceNanos = nowNanos;
            }
        }
    }

    public void onTaskFinished(final long workUnits,
                               final long taskDurationNanos,
                               final boolean succeeded,
                               final long nowNanos) {
        final long safeWork = Math.max(1L, workUnits);
        final long safeDuration = Math.max(1L, taskDurationNanos);
        synchronized (lock) {
            if (!hasBatch) {
                return;
            }
            if (activeTasks > 0L) {
                activeTasks--;
            }
            completedTasks++;
            if (!succeeded) {
                failedTasks++;
            }
            completedWorkUnits = Math.min(totalWorkUnits, completedWorkUnits + safeWork);
            totalWorkerBusyNanos += safeDuration;

            if (rateWindowStartNanos == 0L) {
                rateWindowStartNanos = batchStartNanos;
            }
            rateWindowWorkUnits += safeWork;
            final long windowElapsedNanos = nowNanos - rateWindowStartNanos;
            if (windowElapsedNanos >= RATE_WINDOW_NANOS) {
                final double sampledRate = rateWindowWorkUnits / (windowElapsedNanos / 1_000_000_000.0);
                recentRateWorkPerSec = Double.isFinite(recentRateWorkPerSec)
                        ? recentRateWorkPerSec * 0.45 + sampledRate * 0.55
                        : sampledRate;
                rateWindowStartNanos = nowNanos;
                rateWindowWorkUnits = 0L;
            }

            if (activeTasks == 0L) {
                idleSinceNanos = nowNanos;
                etaAnchorMillis = 0L;
                etaAnchorNanos = nowNanos;
            } else {
                updateEtaLocked(nowNanos);
            }
        }
    }

    public void onTaskDropped(final long workUnits, final long nowNanos) {
        final long safeWork = Math.max(1L, workUnits);
        synchronized (lock) {
            if (!hasBatch) {
                return;
            }
            if (activeTasks > 0L) {
                activeTasks--;
            }
            if (totalTasks > completedTasks) {
                totalTasks--;
            }
            totalWorkUnits = Math.max(completedWorkUnits, totalWorkUnits - safeWork);
            if (activeTasks == 0L) {
                if (completedTasks == 0L) {
                    clearLocked();
                } else {
                    idleSinceNanos = nowNanos;
                    etaAnchorMillis = 0L;
                    etaAnchorNanos = nowNanos;
                }
            }
        }
    }

    public void reset() {
        synchronized (lock) {
            clearLocked();
        }
    }

    public ProgressSnapshot snapshot(final long nowNanos) {
        synchronized (lock) {
            if (!hasBatch || totalTasks <= 0L) {
                return ProgressSnapshot.HIDDEN;
            }

            if (activeTasks > 0L) {
                if (!everShown) {
                    if (nowNanos - batchStartNanos < SHOW_DELAY_NANOS) {
                        return ProgressSnapshot.HIDDEN;
                    }
                    everShown = true;
                    shownSinceNanos = nowNanos;
                }

                final float alpha = clamp01((nowNanos - shownSinceNanos) / (float) FADE_IN_NANOS);
                final float rawProgress = totalWorkUnits > 0L
                        ? (float) ((double) completedWorkUnits / (double) totalWorkUnits)
                        : 0.0f;
                // 仍有任务在压缩时，进度条上限保持在 99%，直到全部完成。
                final float progress = Math.min(0.99f, clamp01(rawProgress));
                final long remainingMillis = currentCountdownMillisLocked(nowNanos);
                return new ProgressSnapshot(
                        true,
                        alpha,
                        progress,
                        completedTasks,
                        failedTasks,
                        totalTasks,
                        activeTasks,
                        remainingMillis,
                        false
                );
            }

            if (!everShown) {
                clearLocked();
                return ProgressSnapshot.HIDDEN;
            }

            final long idleElapsed = Math.max(0L, nowNanos - idleSinceNanos);
            if (idleElapsed >= COMPLETION_HOLD_NANOS + FADE_OUT_NANOS) {
                clearLocked();
                return ProgressSnapshot.HIDDEN;
            }

            final float fadeInAlpha = clamp01((nowNanos - shownSinceNanos) / (float) FADE_IN_NANOS);
            final float fadeOutAlpha = idleElapsed <= COMPLETION_HOLD_NANOS
                    ? 1.0f
                    : clamp01(1.0f - (idleElapsed - COMPLETION_HOLD_NANOS) / (float) FADE_OUT_NANOS);
            final float alpha = Math.min(fadeInAlpha, fadeOutAlpha);
            return new ProgressSnapshot(
                    true,
                    alpha,
                    1.0f,
                    completedTasks,
                    failedTasks,
                    totalTasks,
                    0L,
                    0L,
                    true
            );
        }
    }

    public static long estimateWorkUnits(final int width,
                                         final int height,
                                         final int mipLevels,
                                         final Format format,
                                         final int quality) {
        final int safeWidth = Math.max(1, width);
        final int safeHeight = Math.max(1, height);
        final int maxLevels = Math.max(1, mipLevels);

        long totalBlocks = 0L;
        int levelW = safeWidth;
        int levelH = safeHeight;
        for (int level = 0; level < maxLevels; level++) {
            final long bx = (levelW + 3L) >> 2;
            final long by = (levelH + 3L) >> 2;
            totalBlocks += Math.max(1L, bx) * Math.max(1L, by);
            if (levelW == 1 && levelH == 1) {
                break;
            }
            levelW = Math.max(1, levelW >> 1);
            levelH = Math.max(1, levelH >> 1);
        }

        final long formatWeight = switch (format == null ? Format.NONE : format) {
            case BC1 -> 2L;
            case BC3 -> 3L;
            case BC7 -> 16L;
            case NONE -> 1L;
        };
        final long qualityWeight = switch (quality) {
            case NativeTextureCompressor.QUALITY_FAST -> 6L;
            case NativeTextureCompressor.QUALITY_HIGH -> 20L;
            default -> 10L;
        };
        return Math.max(1L, totalBlocks * formatWeight * qualityWeight);
    }

    public static String formatStatusText(final ProgressSnapshot snapshot) {
        if (snapshot == null || !snapshot.visible()) {
            return "";
        }
        if (snapshot.completed()) {
            return "BC纹理压缩完成 (" + snapshot.completedTasks() + "/" + snapshot.totalTasks() + ")";
        }
        final int percent = Math.max(0, Math.min(99, Math.round(snapshot.progress() * 100.0f)));
        return "BC纹理压缩 " + percent + "% (" + snapshot.completedTasks() + "/" + snapshot.totalTasks()
                + ") · 预计剩余 " + formatRemainingTime(snapshot.estimatedRemainingMillis());
    }

    public static String formatRemainingTime(final long remainingMillis) {
        if (remainingMillis < 0L) {
            return "计算中...";
        }
        if (remainingMillis < 1_000L) {
            return "< 1秒";
        }
        final long totalSeconds = Math.max(1L, (remainingMillis + 500L) / 1_000L);
        if (totalSeconds < 60L) {
            return totalSeconds + "秒";
        }
        final long totalMinutes = totalSeconds / 60L;
        final long seconds = totalSeconds % 60L;
        if (totalMinutes < 60L) {
            return totalMinutes + "分" + String.format(Locale.ROOT, "%02d", seconds) + "秒";
        }
        final long hours = totalMinutes / 60L;
        final long minutes = totalMinutes % 60L;
        return hours + "小时" + String.format(Locale.ROOT, "%02d", minutes) + "分";
    }

    private void updateEtaLocked(final long nowNanos) {
        if (completedWorkUnits <= 0L) {
            return;
        }
        final long remainingWork = Math.max(0L, totalWorkUnits - completedWorkUnits);
        if (remainingWork <= 0L) {
            etaAnchorMillis = MIN_ACTIVE_ETA_MILLIS;
            etaAnchorNanos = nowNanos;
            return;
        }

        final double elapsedWallSec = Math.max(0.001, (nowNanos - batchStartNanos) / 1_000_000_000.0);
        final double wallRate = completedWorkUnits / elapsedWallSec;

        final double effectiveRate;
        if (elapsedWallSec < EARLY_CPU_BLEND_WINDOW_SECONDS
                && completedTasks < workerThreadCount * 2L
                && totalWorkerBusyNanos > 0L) {
            final double cpuSeconds = Math.max(0.001, totalWorkerBusyNanos / 1_000_000_000.0);
            final double effectiveParallelism = Math.min(workerThreadCount, Math.max(1L, totalTasks));
            final double cpuRate = (completedWorkUnits / cpuSeconds) * effectiveParallelism;
            final double wallWeight = clamp01((float) (elapsedWallSec / EARLY_CPU_BLEND_WINDOW_SECONDS));
            effectiveRate = cpuRate * (1.0 - wallWeight) + wallRate * wallWeight;
        } else if (Double.isFinite(recentRateWorkPerSec) && recentRateWorkPerSec > 0.0) {
            effectiveRate = recentRateWorkPerSec * 0.6 + wallRate * 0.4;
        } else {
            effectiveRate = wallRate;
        }

        if (!Double.isFinite(effectiveRate) || effectiveRate <= 0.0) {
            return;
        }

        final long rawMillis = Math.max(MIN_ACTIVE_ETA_MILLIS, Math.round((remainingWork / effectiveRate) * 1_000.0));
        final long previousCountdown = currentCountdownMillisLocked(nowNanos);
        if (previousCountdown < 0L) {
            etaAnchorMillis = rawMillis;
        } else {
            etaAnchorMillis = Math.max(MIN_ACTIVE_ETA_MILLIS,
                    Math.round(previousCountdown * 0.65 + rawMillis * 0.35));
        }
        etaAnchorNanos = nowNanos;
    }

    private long currentCountdownMillisLocked(final long nowNanos) {
        if (etaAnchorMillis < 0L) {
            return -1L;
        }
        final long elapsedMillis = Math.max(0L, (nowNanos - etaAnchorNanos) / 1_000_000L);
        return Math.max(MIN_ACTIVE_ETA_MILLIS, etaAnchorMillis - elapsedMillis);
    }

    private void resetBatchLocked(final long nowNanos) {
        hasBatch = true;
        everShown = false;
        batchStartNanos = nowNanos;
        shownSinceNanos = 0L;
        idleSinceNanos = 0L;
        totalTasks = 0L;
        completedTasks = 0L;
        failedTasks = 0L;
        activeTasks = 0L;
        totalWorkUnits = 0L;
        completedWorkUnits = 0L;
        totalWorkerBusyNanos = 0L;
        rateWindowStartNanos = nowNanos;
        rateWindowWorkUnits = 0L;
        recentRateWorkPerSec = Double.NaN;
        etaAnchorNanos = 0L;
        etaAnchorMillis = -1L;
    }

    private void clearLocked() {
        hasBatch = false;
        everShown = false;
        batchStartNanos = 0L;
        shownSinceNanos = 0L;
        idleSinceNanos = 0L;
        totalTasks = 0L;
        completedTasks = 0L;
        failedTasks = 0L;
        activeTasks = 0L;
        totalWorkUnits = 0L;
        completedWorkUnits = 0L;
        totalWorkerBusyNanos = 0L;
        rateWindowStartNanos = 0L;
        rateWindowWorkUnits = 0L;
        recentRateWorkPerSec = Double.NaN;
        etaAnchorNanos = 0L;
        etaAnchorMillis = -1L;
    }

    private static float clamp01(final float value) {
        if (value <= 0.0f) {
            return 0.0f;
        }
        if (value >= 1.0f) {
            return 1.0f;
        }
        return value;
    }
}
