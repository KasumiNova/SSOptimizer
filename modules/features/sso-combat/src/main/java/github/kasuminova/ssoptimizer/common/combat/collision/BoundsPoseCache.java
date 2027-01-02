package github.kasuminova.ssoptimizer.common.combat.collision;

import com.fs.starfarer.combat.Bounds;
import org.jspecify.annotations.Nullable;

import java.util.List;

public final class BoundsPoseCache {

    private static final float[]   EMPTY_FLOATS   = new float[0];
    private static final boolean[] EMPTY_BOOLEANS = new boolean[0];

    private float[]   origSegs       = EMPTY_FLOATS;
    private boolean[] origBreakEdges = EMPTY_BOOLEANS;
    private float[]   worldSegs      = EMPTY_FLOATS;
    private int       worldSegCount;

    private float worldMinX = Float.POSITIVE_INFINITY;
    private float worldMinY = Float.POSITIVE_INFINITY;
    private float worldMaxX = Float.NEGATIVE_INFINITY;
    private float worldMaxY = Float.NEGATIVE_INFINITY;

    private int   modVersion;
    private int   origSegsVersion = -1;
    private int   origSegsCount   = -1;
    private int   cachedVersion   = -1;
    private int   cachedSegCount  = -1;
    private float cachedFacing;
    private float cachedLocX;
    private float cachedLocY;

    private volatile boolean cachedValid;

    public boolean isPoseHit(final float angle, final float locX, final float locY, final int segCount) {
        return this.cachedValid
                && this.cachedVersion == this.modVersion
                && this.cachedSegCount == segCount
                && this.cachedFacing == angle
                && this.cachedLocX == locX
                && this.cachedLocY == locY;
    }

    public void invalidate() {
        this.cachedValid = false;
        this.modVersion++;
    }

    public void clearBounds() {
        this.worldSegCount = 0;
        this.worldMinX = Float.POSITIVE_INFINITY;
        this.worldMinY = Float.POSITIVE_INFINITY;
        this.worldMaxX = Float.NEGATIVE_INFINITY;
        this.worldMaxY = Float.NEGATIVE_INFINITY;
        invalidate();
    }

    public void recomputeWorld(final float angle,
                               final float locX,
                               final float locY,
                               final List<Bounds.BoundsSegment> origSegments,
                               final List<Bounds.BoundsSegment> worldSegments,
                               final @Nullable BoundsFastAccess ownerToBind) {
        this.cachedValid = false;
        final int version = this.modVersion;
        final int n = origSegments.size();

        if (n == 0) {
            this.worldSegCount = 0;
            this.worldMinX = Float.POSITIVE_INFINITY;
            this.worldMinY = Float.POSITIVE_INFINITY;
            this.worldMaxX = Float.NEGATIVE_INFINITY;
            this.worldMaxY = Float.NEGATIVE_INFINITY;
            this.cachedFacing = angle;
            this.cachedLocX = locX;
            this.cachedLocY = locY;
            this.cachedVersion = version;
            this.cachedSegCount = 0;
            this.cachedValid = true;
            return;
        }

        final int neededFloats = n << 2;
        float[] orig = this.origSegs;
        boolean[] breakEdges = this.origBreakEdges;
        if (orig == null || orig.length < neededFloats
                || this.origSegsVersion != version
                || this.origSegsCount != n) {
            if (orig == null || orig.length < neededFloats) {
                orig = new float[neededFloats];
                this.origSegs = orig;
            }
            if (breakEdges == null || breakEdges.length < n) {
                breakEdges = new boolean[n];
                this.origBreakEdges = breakEdges;
            }
            for (int i = 0, b = 0; i < n; i++, b += 4) {
                final Bounds.BoundsSegment os = origSegments.get(i);
                if (ownerToBind != null && (Object) os instanceof BoundsSegmentOwnerAccess access) {
                    access.ssoptimizer$setOwner(ownerToBind);
                }
                orig[b] = os.x1;
                orig[b + 1] = os.y1;
                orig[b + 2] = os.x2;
                orig[b + 3] = os.y2;
                breakEdges[i] = os.isBreakEdge;
            }
            this.origSegsVersion = version;
            this.origSegsCount = n;
        }

        float[] world = this.worldSegs;
        if (world == null || world.length < neededFloats) {
            world = new float[neededFloats];
            this.worldSegs = world;
        }

        final double rad = Math.toRadians(angle);
        final float cos = (float) Math.cos(rad);
        final float sin = (float) Math.sin(rad);

        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;

        for (int i = 0, b = 0; i < n; i++, b += 4) {
            final float ox1 = orig[b];
            final float oy1 = orig[b + 1];
            final float ox2 = orig[b + 2];
            final float oy2 = orig[b + 3];

            final float wx1 = ox1 * cos - oy1 * sin + locX;
            final float wy1 = ox1 * sin + oy1 * cos + locY;
            final float wx2 = ox2 * cos - oy2 * sin + locX;
            final float wy2 = ox2 * sin + oy2 * cos + locY;

            world[b] = wx1;
            world[b + 1] = wy1;
            world[b + 2] = wx2;
            world[b + 3] = wy2;

            final Bounds.BoundsSegment seg = worldSegments.get(i);
            seg.isBreakEdge = breakEdges[i];
            seg.x1 = wx1;
            seg.y1 = wy1;
            seg.x2 = wx2;
            seg.y2 = wy2;
            seg.p1.set(wx1, wy1);
            seg.p2.set(wx2, wy2);

            if (wx1 < minX) {
                minX = wx1;
            }
            if (wx1 > maxX) {
                maxX = wx1;
            }
            if (wx2 < minX) {
                minX = wx2;
            }
            if (wx2 > maxX) {
                maxX = wx2;
            }
            if (wy1 < minY) {
                minY = wy1;
            }
            if (wy1 > maxY) {
                maxY = wy1;
            }
            if (wy2 < minY) {
                minY = wy2;
            }
            if (wy2 > maxY) {
                maxY = wy2;
            }
        }

        this.worldSegCount = n;
        this.worldMinX = minX;
        this.worldMinY = minY;
        this.worldMaxX = maxX;
        this.worldMaxY = maxY;
        this.cachedFacing = angle;
        this.cachedLocX = locX;
        this.cachedLocY = locY;
        this.cachedVersion = version;
        this.cachedSegCount = n;
        this.cachedValid = true;
    }

    public boolean isWorldCacheFresh(final int segCount) {
        return this.cachedValid
                && this.cachedVersion == this.modVersion
                && this.cachedSegCount == segCount;
    }

    public boolean ensureWorldSegsReady(final List<Bounds.BoundsSegment> worldSegments) {
        final int segCount = worldSegments.size();
        if (isWorldCacheFresh(segCount)) {
            return this.worldSegCount > 0;
        }
        if (segCount == 0) {
            this.worldSegCount = 0;
            this.worldMinX = Float.POSITIVE_INFINITY;
            this.worldMinY = Float.POSITIVE_INFINITY;
            this.worldMaxX = Float.NEGATIVE_INFINITY;
            this.worldMaxY = Float.NEGATIVE_INFINITY;
            return false;
        }
        final int needed = segCount << 2;
        float[] world = this.worldSegs;
        if (world == null || world.length < needed) {
            world = new float[needed];
            this.worldSegs = world;
        }
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (int i = 0, b = 0; i < segCount; i++, b += 4) {
            final Bounds.BoundsSegment seg = worldSegments.get(i);
            final float x1 = seg.p1.x;
            final float y1 = seg.p1.y;
            final float x2 = seg.p2.x;
            final float y2 = seg.p2.y;
            world[b] = x1;
            world[b + 1] = y1;
            world[b + 2] = x2;
            world[b + 3] = y2;
            if (x1 < minX) {
                minX = x1;
            }
            if (x1 > maxX) {
                maxX = x1;
            }
            if (x2 < minX) {
                minX = x2;
            }
            if (x2 > maxX) {
                maxX = x2;
            }
            if (y1 < minY) {
                minY = y1;
            }
            if (y1 > maxY) {
                maxY = y1;
            }
            if (y2 < minY) {
                minY = y2;
            }
            if (y2 > maxY) {
                maxY = y2;
            }
        }
        this.worldSegCount = segCount;
        this.worldMinX = minX;
        this.worldMinY = minY;
        this.worldMaxX = maxX;
        this.worldMaxY = maxY;
        return true;
    }

    public float[] worldSegs() {
        return worldSegs;
    }

    public int worldSegCount() {
        return worldSegCount;
    }

    public float worldMinX() {
        return worldMinX;
    }

    public float worldMinY() {
        return worldMinY;
    }

    public float worldMaxX() {
        return worldMaxX;
    }

    public float worldMaxY() {
        return worldMaxY;
    }

    public int modVersion() {
        return modVersion;
    }

    public boolean isCachedValid() {
        return cachedValid;
    }

}
