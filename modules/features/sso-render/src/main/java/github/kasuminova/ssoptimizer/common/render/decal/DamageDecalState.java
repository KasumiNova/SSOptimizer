package github.kasuminova.ssoptimizer.common.render.decal;

import com.fs.graphics.Sprite;

public interface DamageDecalState {

    Sprite ssoptimizer$getBaseSprite();

    Sprite ssoptimizer$getGlowSprite();

    float ssoptimizer$getInverseAlpha();

    int ssoptimizer$computeGlowLevel(float alphaMult);

}
