package github.kasuminova.ssoptimizer.common.render.decal;

import com.fs.graphics.Sprite;

public interface DamageDecalState {
    int ssoptimizer$computeGlowLevel(float alphaMult);

    Sprite ssoptimizer$prepareGlowSprite(int glowLevel);
}
