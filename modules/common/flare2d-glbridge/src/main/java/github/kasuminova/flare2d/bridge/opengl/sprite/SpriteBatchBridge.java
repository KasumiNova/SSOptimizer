package github.kasuminova.flare2d.bridge.opengl.sprite;

import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import org.jspecify.annotations.Nullable;

/**
 * 面向业务模块的去镜像精灵流式合批门面。
 * 业务代码通过本类向 Flare2D 精灵管线批量提交精灵，无需直接导入 {@code mirror.GL11}。
 */
public final class SpriteBatchBridge {

    private SpriteBatchBridge() {
    }

    public static @Nullable RecordingContext tryBeginBatch() {
        return GL11.tryBeginSpriteBatch();
    }

    public static void recordBatchState(final RecordingContext ctx,
                                        final boolean bindTexture,
                                        final int textureId,
                                        final int blendSrc,
                                        final int blendDest) {
        GL11.recordSpriteBatchState(ctx, bindTexture, textureId, blendSrc, blendDest);
    }

    public static void appendBatchItem(final RecordingContext ctx,
                                       final int flags,
                                       final int textureId,
                                       final int rgba,
                                       final int blendSrc,
                                       final int blendDest,
                                       final float x,
                                       final float y,
                                       final float width,
                                       final float height,
                                       final float centerX,
                                       final float centerY,
                                       final float angle,
                                       final float u,
                                       final float v,
                                       final float texWidth,
                                       final float texHeight) {
        GL11.appendSpriteBatchItem(ctx, flags, textureId, rgba, blendSrc, blendDest,
                x, y, width, height, centerX, centerY, angle, u, v, texWidth, texHeight);
    }

    public static void streamSprite(final int textureId,
                                    final boolean bindTexture,
                                    final boolean clamp,
                                    final int rgba,
                                    final int blendSrc,
                                    final int blendDest,
                                    final float x,
                                    final float y,
                                    final float width,
                                    final float height,
                                    final float centerX,
                                    final float centerY,
                                    final float angle,
                                    final float u,
                                    final float v,
                                    final float texWidth,
                                    final float texHeight) {
        GL11.streamSprite(textureId, bindTexture, clamp, rgba, blendSrc, blendDest,
                x, y, width, height, centerX, centerY, angle, u, v, texWidth, texHeight);
    }

    public static void setTexCoord2f(final float u, final float v) {
        GL11.glTexCoord2f(u, v);
    }

}
