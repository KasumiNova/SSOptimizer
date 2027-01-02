package github.kasuminova.ssoptimizer.common.campaign;

public final class TacticalRangeCull {

    private TacticalRangeCull() {
    }

    public static boolean isOutOfMaxSensorRange(final float selfX,
                                                final float selfY,
                                                final float selfRadius,
                                                final float otherX,
                                                final float otherY,
                                                final float otherRadius,
                                                final float sensorRangeMax,
                                                final float extendedDetectedAtRange) {
        final double effectiveLimit = (double) sensorRangeMax + (double) extendedDetectedAtRange;
        if (effectiveLimit < 0.0) {
            return true;
        }
        final double maxRange = effectiveLimit + (double) selfRadius + (double) otherRadius;
        final double dx = Math.abs((double) otherX - (double) selfX);
        if (dx > maxRange) {
            return true;
        }
        final double dy = Math.abs((double) otherY - (double) selfY);
        if (dy > maxRange) {
            return true;
        }
        return dx * dx + dy * dy > maxRange * maxRange;
    }

}
