package github.kasuminova.ssoptimizer.common.render.decal;

public interface ShipDamageDecalState {

    void ssoptimizer$advance(float dt, float hpFraction, boolean isLiveFighter);

    void ssoptimizer$catchUpOffscreen(float totalDt, float hpFraction, boolean isLiveFighter);

    float ssoptimizer$getAlpha();

    float ssoptimizer$getFlickerValue();

    int ssoptimizer$computeGlowLevel(float alphaMult, float flicker);

    void ssoptimizer$syncQuad2Glow(int glowLevel);

}
