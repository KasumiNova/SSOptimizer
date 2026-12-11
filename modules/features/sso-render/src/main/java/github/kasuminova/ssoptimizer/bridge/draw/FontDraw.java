package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;
import github.kasuminova.ssoptimizer.bridge.batch.VertexBatchCommand;
import java.util.List;
import java.util.function.Function;

public final class FontDraw {
    private FontDraw() {
    }

    public static <P> boolean trySubmit(final List<P> passes,
                                        final Function<? super P, ? extends List<? extends GlyphVertices>> glyphs,
                                        final boolean atlas, final int blendSrc, final int blendDst) {
        if (!GlDispatch.canSubmitOwnedDraw()) {
            return false;
        }
        final FontTextDraw draw = FontTextDraw.capture(passes, glyphs, atlas, blendSrc, blendDst);
        if (draw == null) {
            return false;
        }
        GlDispatch.submit(VertexBatchCommand.owned(draw::replay), GlDispatch.STATE_IMPACT_NONE);
        draw.updateRecordingState(BridgeSupport.recordingContext());
        return true;
    }

    /** 按原绘制顺序提供四组位置及 UV、ARGB 颜色及纹理 ID。实例必须允许渲染线程延后读取。 */
    public interface GlyphVertices {
        float x1();
        float y1();
        float u1();
        float v1();

        float x2();
        float y2();
        float u2();
        float v2();

        float x3();
        float y3();
        float u3();
        float v3();

        float x4();
        float y4();
        float u4();
        float v4();

        int color();
        int textureId();
    }
}
