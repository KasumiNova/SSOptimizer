package github.kasuminova.ssoglib.pipeline;

import github.kasuminova.flare2d.parallel.SlotState;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.util.Arrays;

public final class MrtSliceWorkspace {

    public static final int PARALLEL_SHIP_THRESHOLD   = 12;
    public static final int PARALLEL_WEIGHT_THRESHOLD = 48;
    public static final int MIN_WEIGHT_PER_SLICE      = 24;

    public static final int MAX_SLICES = 16;

    private int[] shipWeights = new int[128];
    private int[] sliceEnds   = new int[MAX_SLICES];
    private int   plannedSliceCount;

    private @Nullable MrtFrameData[] sliceFrames = new MrtFrameData[0];

    private BarrelCaptureSprite[] barrelCaptures = new BarrelCaptureSprite[0];

    private Vector2f[]  scratchPositions = new Vector2f[0];
    private SlotState[] sliceStates      = new SlotState[0];

    public int[] ensureShipWeightBuffer(int shipCount) {
        if (shipCount > shipWeights.length) {
            int next = shipWeights.length;
            while (next < shipCount) {
                next <<= 1;
            }
            shipWeights = new int[next];
        }
        return shipWeights;
    }

    public int planWeightedSlices(int itemCount, int workerCount) {
        if (itemCount <= 0) {
            plannedSliceCount = 0;
            return 0;
        }
        if (itemCount < PARALLEL_SHIP_THRESHOLD || workerCount <= 1) {
            sliceEnds[0] = itemCount;
            plannedSliceCount = 1;
            return 1;
        }
        int totalWeight = 0;
        for (int i = 0; i < itemCount; i++) {
            int w = shipWeights[i];
            totalWeight += w > 0 ? w : 1;
        }
        if (totalWeight < PARALLEL_WEIGHT_THRESHOLD) {
            sliceEnds[0] = itemCount;
            plannedSliceCount = 1;
            return 1;
        }
        int maxByWorkers = Math.min(MAX_SLICES, workerCount * 2);
        int targetByWeight = Math.max(2, totalWeight / MIN_WEIGHT_PER_SLICE);
        int desiredSlices = Math.min(maxByWorkers, Math.min(itemCount, targetByWeight));
        if (desiredSlices <= 1) {
            sliceEnds[0] = itemCount;
            plannedSliceCount = 1;
            return 1;
        }

        int remainingWeight = totalWeight;
        int idx = 0;
        int actualSlices = 0;
        while (idx < itemCount) {
            int remSlices = desiredSlices - actualSlices;
            int end;
            if (remSlices <= 1) {
                end = itemCount;
            } else {
                int target = Math.max(1, remainingWeight / remSlices);
                int maxEnd = itemCount - (remSlices - 1);
                int firstW = shipWeights[idx];
                int acc = firstW > 0 ? firstW : 1;
                end = idx + 1;
                while (end < maxEnd && acc < target) {
                    int nextRaw = shipWeights[end];
                    int nextW = nextRaw > 0 ? nextRaw : 1;
                    if ((acc + nextW) - target > target - acc) {
                        break;
                    }
                    acc += nextW;
                    end++;
                }
                remainingWeight -= acc;
            }
            sliceEnds[actualSlices++] = end;
            idx = end;
        }
        plannedSliceCount = actualSlices;
        return actualSlices;
    }

    public int sliceStart(int sliceIndex) {
        return sliceIndex <= 0 ? 0 : sliceEnds[sliceIndex - 1];
    }

    public int sliceEnd(int sliceIndex) {
        return sliceEnds[sliceIndex];
    }

    public int plannedSliceCount() {
        return plannedSliceCount;
    }

    public void ensureSliceCapacity(int sliceCount) {
        if (sliceCount <= barrelCaptures.length) {
            return;
        }
        int oldLen = barrelCaptures.length;
        sliceFrames = Arrays.copyOf(sliceFrames, sliceCount);
        barrelCaptures = Arrays.copyOf(barrelCaptures, sliceCount);
        scratchPositions = Arrays.copyOf(scratchPositions, sliceCount);
        sliceStates = Arrays.copyOf(sliceStates, sliceCount);
        for (int i = oldLen; i < sliceCount; i++) {
            barrelCaptures[i] = new BarrelCaptureSprite();
            scratchPositions[i] = new Vector2f();
            sliceStates[i] = SlotState.PENDING;
        }
    }

    public void acquireSliceFrames(MrtFrameData.Pool pool, int sliceCount) {
        ensureSliceCapacity(sliceCount);
        for (int i = 0; i < sliceCount; i++) {
            sliceFrames[i] = pool.acquire();
            sliceStates[i] = SlotState.PENDING;
        }
    }

    public @Nullable MrtFrameData sliceFrame(int sliceIndex) {
        return sliceFrames[sliceIndex];
    }

    public void detachSliceFramesInto(MrtFrameBatch batch, MrtFrameData.Pool pool, int sliceCount) {
        for (int i = 0; i < sliceCount; i++) {
            MrtFrameData slice = sliceFrames[i];
            sliceFrames[i] = null;
            sliceStates[i] = SlotState.PENDING;
            if (slice == null) {
                continue;
            }
            if (!slice.isEmpty()) {
                batch.addPart(slice);
            } else {
                pool.recycle(slice);
            }
        }
    }

    public void recycleUnattachedSliceFrames(MrtFrameData.Pool pool, int sliceCount) {
        int limit = Math.min(sliceCount, sliceFrames.length);
        for (int i = 0; i < limit; i++) {
            MrtFrameData slice = sliceFrames[i];
            if (slice != null) {
                sliceFrames[i] = null;
                pool.recycle(slice);
            }
            sliceStates[i] = SlotState.CANCELLED;
        }
    }

    public BarrelCaptureSprite barrelCapture(int sliceIndex) {
        return barrelCaptures[sliceIndex];
    }

    public Vector2f scratchPos(int sliceIndex) {
        return scratchPositions[sliceIndex];
    }

    public void markSliceCompleted(int sliceIndex, boolean nonEmpty) {
        sliceStates[sliceIndex] = nonEmpty ? SlotState.READY : SlotState.EMPTY;
    }

    public void markSliceFallbackNeeded(int sliceIndex) {
        sliceStates[sliceIndex] = SlotState.FAILED;
    }

    public boolean isSliceFallbackNeeded(int sliceIndex) {
        SlotState state = sliceStates[sliceIndex];
        return state == SlotState.FAILED || state == SlotState.CANCELLED || state == SlotState.PENDING;
    }

    public SlotState sliceState(int sliceIndex) {
        return sliceStates[sliceIndex];
    }

    public void cancelPending(int sliceCount) {
        int limit = Math.min(sliceCount, sliceStates.length);
        for (int i = 0; i < limit; i++) {
            if (sliceStates[i] == SlotState.PENDING) {
                sliceStates[i] = SlotState.CANCELLED;
            }
        }
    }

    public void resetAll() {
        for (int i = 0; i < barrelCaptures.length; i++) {
            sliceFrames[i] = null;
            sliceStates[i] = SlotState.PENDING;
            barrelCaptures[i].endCapture();
        }
        plannedSliceCount = 0;
    }

}
