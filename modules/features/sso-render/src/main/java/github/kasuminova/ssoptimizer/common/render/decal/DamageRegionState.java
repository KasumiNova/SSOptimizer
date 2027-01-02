package github.kasuminova.ssoptimizer.common.render.decal;

public interface DamageRegionState {

    /**
     * 静止快路径：当 dt > 0、factor 与上次调用一致且冷却尚未到期时，
     * 仅扣减冷却并对残余 intensity 做衰减，返回处理后的 intensity；
     * 返回负值（-1.0f）表示本帧需回退到完整 {@code advance} 逻辑（冷却到期/因子变化/首次采样）。
     */
    float ssoptimizer$fastAdvance(float dt, float factor);

    void ssoptimizer$fastForwardOffscreen(float totalDt);

    void ssoptimizer$reseedForClone();

}
