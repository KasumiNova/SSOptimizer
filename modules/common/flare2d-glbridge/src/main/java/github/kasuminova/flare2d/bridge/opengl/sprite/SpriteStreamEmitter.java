package github.kasuminova.flare2d.bridge.opengl.sprite;

import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;

/**
 * 在同批次中直接向 {@link RecordingContext} 追加精灵记录的内部接口。
 * 调用方传入上一条记录返回的 {@code lastTexId} 即可在同一纹理与同一混合模式下跳过重复的状态簿记；
 * 当混合模式变化或中断批处理时，必须重新传入 {@link #UNTRACKED_TEX_ID}。
 */
public interface SpriteStreamEmitter {

    int UNTRACKED_TEX_ID = -1;

    int ssoptimizer$emitCenterWithAlpha(
                                        RecordingContext batchCtx, float alphaMultOverride,
                                        int blendSrcOverride, int blendDestOverride,
                                        float centerX, float centerY, int lastTexId);

    int ssoptimizer$emitCenterWithGlow(
                                       RecordingContext batchCtx, int glowLevel,
                                       int blendSrcOverride, int blendDestOverride,
                                       float centerX, float centerY, int lastTexId);

}
