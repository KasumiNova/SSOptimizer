package github.kasuminova.ssoglib.pipeline;

import org.lwjgl.util.vector.Vector2f;

import java.util.Arrays;

public final class MrtSliceWorkspace {
    public static final int PARALLEL_SHIP_THRESHOLD = 12;
    public static final int MIN_SHIPS_PER_SLICE = 4;

    private MrtFrameData[] frames = new MrtFrameData[0];
    private BarrelCaptureSprite[] barrelCaptures = new BarrelCaptureSprite[0];
    private Vector2f[] scratchPositions = new Vector2f[0];

    public static int computeSliceCount(int itemCount, int workerCount) {
        if (itemCount < PARALLEL_SHIP_THRESHOLD || workerCount <= 1) {
            return 1;
        }
        int targetByItems = Math.max(2, itemCount / MIN_SHIPS_PER_SLICE);
        return Math.min(workerCount + 1, Math.min(itemCount, targetByItems));
    }

    public static int sliceStart(int itemCount, int sliceCount, int sliceIndex) {
        if (itemCount <= 0 || sliceCount <= 0) {
            return 0;
        }
        return (int) (((long) sliceIndex * itemCount) / sliceCount);
    }

    public static int sliceEnd(int itemCount, int sliceCount, int sliceIndex) {
        if (itemCount <= 0 || sliceCount <= 0) {
            return 0;
        }
        return (int) (((long) (sliceIndex + 1) * itemCount) / sliceCount);
    }

    public void ensureCapacity(int sliceCount) {
        if (sliceCount <= frames.length) {
            return;
        }
        int oldLen = frames.length;
        frames = Arrays.copyOf(frames, sliceCount);
        barrelCaptures = Arrays.copyOf(barrelCaptures, sliceCount);
        scratchPositions = Arrays.copyOf(scratchPositions, sliceCount);
        for (int i = oldLen; i < sliceCount; i++) {
            frames[i] = new MrtFrameData();
            barrelCaptures[i] = new BarrelCaptureSprite();
            scratchPositions[i] = new Vector2f();
        }
    }

    public MrtFrameData frame(int sliceIndex) {
        return frames[sliceIndex];
    }

    public BarrelCaptureSprite barrelCapture(int sliceIndex) {
        return barrelCaptures[sliceIndex];
    }

    public Vector2f scratchPos(int sliceIndex) {
        return scratchPositions[sliceIndex];
    }

    public void mergeIntoAndReset(MrtFrameData target, int sliceCount) {
        int addInstances = 0;
        int addSegments = 0;
        int addStencils = 0;
        for (int i = 0; i < sliceCount; i++) {
            MrtFrameData slice = frames[i];
            addInstances += slice.instanceCount();
            addSegments += slice.segmentCount();
            addStencils += slice.stencilCount();
        }
        target.reserveAdditional(addInstances, addSegments, addStencils);
        for (int i = 0; i < sliceCount; i++) {
            MrtFrameData slice = frames[i];
            target.appendFrom(slice);
            slice.reset();
        }
    }

    public void resetAll() {
        for (int i = 0; i < frames.length; i++) {
            frames[i].reset();
            barrelCaptures[i].endCapture();
        }
    }
}
