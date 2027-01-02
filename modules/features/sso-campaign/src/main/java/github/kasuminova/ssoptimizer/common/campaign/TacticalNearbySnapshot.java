package github.kasuminova.ssoptimizer.common.campaign;

import org.jspecify.annotations.Nullable;

import java.util.Arrays;

public final class TacticalNearbySnapshot<F> {

    public static final byte RELATION_UNRESOLVED = 0;
    public static final byte RELATION_FRIENDLY   = 1;
    public static final byte RELATION_HOSTILE    = 2;
    public static final byte RELATION_NEUTRAL    = 3;

    private static final int    INITIAL_CAPACITY = 32;
    private static final double BOUNDARY_EPSILON = 1e-3D;
    private static final double RELATIVE_EPSILON = 1e-5D;

    private @Nullable Object activeOwner;
    private @Nullable Object populatedLocation;

    private long    activeFrame = Long.MIN_VALUE;
    private boolean populated;
    private int     count;

    private @Nullable Object[] fleets;

    private float[] x      = new float[INITIAL_CAPACITY];
    private float[] y      = new float[INITIAL_CAPACITY];
    private float[] radius = new float[INITIAL_CAPACITY];

    private int[]     fleetPoints   = new int[INITIAL_CAPACITY];
    private boolean[] playerFaction = new boolean[INITIAL_CAPACITY];
    private byte[]    relation      = new byte[INITIAL_CAPACITY];

    public TacticalNearbySnapshot() {
        this.fleets = new @Nullable Object[INITIAL_CAPACITY];
    }

    public void beginAdvance(final Object ownerModule, final long frame) {
        clearFleetRefs();
        this.activeOwner = ownerModule;
        this.activeFrame = frame;
        this.populatedLocation = null;
        this.populated = false;
        this.count = 0;
    }

    public void endAdvance(final @Nullable Object ownerModule) {
        if (this.activeOwner != ownerModule) {
            return;
        }
        clearFleetRefs();
        this.activeOwner = null;
        this.activeFrame = Long.MIN_VALUE;
        this.populatedLocation = null;
        this.populated = false;
        this.count = 0;
    }

    public boolean isActiveFor(final @Nullable Object ownerModule, final long frame) {
        return ownerModule != null && this.activeOwner == ownerModule && this.activeFrame == frame;
    }

    public boolean isPopulatedFor(final @Nullable Object location) {
        return this.populated && this.populatedLocation == location;
    }

    public void beginPopulate(final Object location) {
        clearFleetRefs();
        this.populatedLocation = location;
        this.populated = true;
        this.count = 0;
    }

    public void add(final F fleet,
                    final float fx,
                    final float fy,
                    final float fRadius,
                    final int fp,
                    final boolean isPlayerFaction) {
        final int idx = this.count;
        if (idx == this.fleets.length) {
            grow();
        }
        this.fleets[idx] = fleet;
        this.x[idx] = fx;
        this.y[idx] = fy;
        this.radius[idx] = fRadius;
        this.fleetPoints[idx] = fp;
        this.playerFaction[idx] = isPlayerFaction;
        this.relation[idx] = RELATION_UNRESOLVED;
        this.count = idx + 1;
    }

    public int size() {
        return this.count;
    }

    @SuppressWarnings("unchecked")
    public @Nullable F fleetAt(final int index) {
        return (F) this.fleets[index];
    }

    public int fleetPointsAt(final int index) {
        return this.fleetPoints[index];
    }

    public boolean isPlayerFactionAt(final int index) {
        return this.playerFaction[index];
    }

    public byte relationAt(final int index) {
        return this.relation[index];
    }

    public void setRelationAt(final int index, final byte rel) {
        this.relation[index] = rel;
    }

    public boolean isWithinRange(final int index,
                                 final float targetX,
                                 final float targetY,
                                 final float targetRadius,
                                 final float maxRange) {
        return isWithinRange(
                targetX, targetY, targetRadius,
                this.x[index], this.y[index], this.radius[index],
                maxRange);
    }

    public static boolean isWithinRange(final float targetX,
                                        final float targetY,
                                        final float targetRadius,
                                        final float otherX,
                                        final float otherY,
                                        final float otherRadius,
                                        final float maxRange) {
        final float maxCenter = maxRange + targetRadius + otherRadius;
        if (maxCenter < 0.0F) {
            return false;
        }
        final float dx = targetX - otherX;
        final float dy = targetY - otherY;
        final double distSq = (double) dx * dx + (double) dy * dy;
        final double maxCenterD = maxCenter;
        final double margin = Math.max(BOUNDARY_EPSILON, maxCenterD * RELATIVE_EPSILON);
        final double upper = maxCenterD + margin;
        if (distSq > upper * upper) {
            return false;
        }
        final double lower = maxCenterD - margin;
        if (lower >= 0.0D && distSq <= lower * lower) {
            return true;
        }
        final float exactDist = (float) Math.sqrt(dx * dx + dy * dy) - targetRadius - otherRadius;
        return !(exactDist > maxRange);
    }

    private void clearFleetRefs() {
        if (this.count > 0) {
            Arrays.fill(this.fleets, 0, this.count, null);
        }
    }

    private void grow() {
        final int newCap = this.fleets.length << 1;
        this.fleets = Arrays.copyOf(this.fleets, newCap);
        this.x = Arrays.copyOf(this.x, newCap);
        this.y = Arrays.copyOf(this.y, newCap);
        this.radius = Arrays.copyOf(this.radius, newCap);
        this.fleetPoints = Arrays.copyOf(this.fleetPoints, newCap);
        this.playerFaction = Arrays.copyOf(this.playerFaction, newCap);
        this.relation = Arrays.copyOf(this.relation, newCap);
    }

}
