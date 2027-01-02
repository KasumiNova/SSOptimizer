package github.kasuminova.ssoptimizer.common.render.contrail;

import java.awt.Color;

public interface ContrailGroupBoundsBridge {

    boolean ssoptimizer$isBoundsValid();

    float ssoptimizer$getBoundsMinX();

    float ssoptimizer$getBoundsMinY();

    float ssoptimizer$getBoundsMaxX();

    float ssoptimizer$getBoundsMaxY();

    float ssoptimizer$getBoundsMaxHalfWidth();

    void ssoptimizer$setBounds(float minX, float minY, float maxX, float maxY, float maxHalfWidth);

    void ssoptimizer$expandBounds(float x, float y, float halfWidth);

    void ssoptimizer$invalidateBounds();

    default int ssoptimizer$packColorArgb(Color color) {
        return (color.getAlpha() << 24) | (color.getRed() << 16) | (color.getGreen() << 8) | color.getBlue();
    }

}
