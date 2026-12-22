package github.kasuminova.ssoptimizer.bridge.draw;

import github.kasuminova.ssoptimizer.bridge.batch.VertexBatchCommand;
import github.kasuminova.ssoptimizer.bridge.state.BridgeSupport;
import github.kasuminova.ssoptimizer.bridge.state.GlDispatch;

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

    /**
     * 提交不可变的相对坐标紧凑文本布局，仅传入本次绘制的平移与三色参数。
     * 必须在主录制线程调用；{@code text} 底层数组提交后不得再被修改。
     */
    public static boolean trySubmit(final PackedText text,
                                    final float offsetX,
                                    final float offsetY,
                                    final int shadowColor,
                                    final int strokeColor,
                                    final int fillColor,
                                    final boolean atlas,
                                    final int blendSrc,
                                    final int blendDst) {
        if (text == null || text.isEmpty() || !GlDispatch.canSubmitOwnedDraw()) {
            return false;
        }
        final FontTextDraw draw = FontTextDraw.fromPacked(
                text, offsetX, offsetY, shadowColor, strokeColor, fillColor, atlas, blendSrc, blendDst);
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

    /**
     * 不可变的紧凑文本几何与纹理分段数据，允许跨帧缓存并由渲染线程延后读取。
     * <p>
     * 当 {@code axisAligned} 为 {@code true} 时，每个 quad 占 8 个 float：
     * {@code [x0, yTop, x1, yBottom, u0, v0, u1, v1]}；
     * 否则占 16 个 float，依次存 4 个顶点的 {@code (x, y, u, v)}。
     */
    public static final class PackedText {
        public static final byte COLOR_ROLE_SHADOW = 0;
        public static final byte COLOR_ROLE_STROKE = 1;
        public static final byte COLOR_ROLE_FILL = 2;
        public static final byte COLOR_ROLE_PER_QUAD = 3;

        public static final int AXIS_ALIGNED_STRIDE = 8;
        public static final int SHEARED_STRIDE = 16;

        public static final PackedText EMPTY = new PackedText(
                new float[0], true, 0, new int[0], new int[0], new byte[0], null);

        final float[] geometry;
        final boolean axisAligned;
        final int quadCount;
        final int[] runTextureIds;
        final int[] runEndQuads;
        final byte[] runColorRoles;
        final int[] perQuadColors;
        final int lastTextureId;

        public PackedText(final float[] geometry,
                          final boolean axisAligned,
                          final int quadCount,
                          final int[] runTextureIds,
                          final int[] runEndQuads,
                          final byte[] runColorRoles,
                          final int[] perQuadColors) {
            final int stride = axisAligned ? AXIS_ALIGNED_STRIDE : SHEARED_STRIDE;
            if (quadCount < 0 || geometry.length < quadCount * stride) {
                throw new IllegalArgumentException("紧凑文本几何数组长度不足: quads=" + quadCount + " len=" + geometry.length);
            }
            if (runTextureIds.length != runEndQuads.length || runTextureIds.length != runColorRoles.length) {
                throw new IllegalArgumentException("紧凑文本分段数组长度不一致");
            }
            if (perQuadColors != null && perQuadColors.length < quadCount) {
                throw new IllegalArgumentException("逐字颜色数组长度不足: quads=" + quadCount + " len=" + perQuadColors.length);
            }
            this.geometry = geometry;
            this.axisAligned = axisAligned;
            this.quadCount = quadCount;
            this.runTextureIds = runTextureIds;
            this.runEndQuads = runEndQuads;
            this.runColorRoles = runColorRoles;
            this.perQuadColors = perQuadColors;
            this.lastTextureId = runTextureIds.length == 0 ? 0 : runTextureIds[runTextureIds.length - 1];
        }

        public boolean isEmpty() {
            return quadCount == 0 || runEndQuads.length == 0;
        }

        public boolean axisAligned() {
            return axisAligned;
        }

        public int quadCount() {
            return quadCount;
        }

        public int runCount() {
            return runEndQuads.length;
        }

        public int runTextureId(final int runIndex) {
            return runTextureIds[runIndex];
        }

        public int runEndQuad(final int runIndex) {
            return runEndQuads[runIndex];
        }

        public byte runColorRole(final int runIndex) {
            return runColorRoles[runIndex];
        }

        public int lastTextureId() {
            return lastTextureId;
        }

        public float[] geometry() {
            return geometry;
        }

        public int[] perQuadColors() {
            return perQuadColors;
        }
    }
}
