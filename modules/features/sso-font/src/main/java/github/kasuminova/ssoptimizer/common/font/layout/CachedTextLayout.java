package github.kasuminova.ssoptimizer.common.font.layout;

import github.kasuminova.ssoptimizer.common.font.gl.FontDraw.PackedText;

/**
 * 不可变的相对坐标文本布局结果，可按渲染器跨帧缓存。
 * 渲染时传入本次绘制的平移坐标与三色参数，避免重复排版与逐帧对象分配。
 */
public final class CachedTextLayout {

    public static final CachedTextLayout EMPTY = new CachedTextLayout(PackedText.EMPTY, 0f, 0, true);

    private final PackedText packed;
    private final float      snapGrid;
    private final int        passCount;
    private final boolean    cacheable;

    public CachedTextLayout(final PackedText packed,
                            final float snapGrid,
                            final int passCount,
                            final boolean cacheable) {
        this.packed = packed;
        this.snapGrid = snapGrid;
        this.passCount = passCount;
        this.cacheable = cacheable;
    }

    public PackedText packed() {
        return packed;
    }

    public float snapGrid() {
        return snapGrid;
    }

    public int passCount() {
        return passCount;
    }

    public int quadCount() {
        return packed.quadCount();
    }

    public boolean isEmpty() {
        return packed.isEmpty();
    }

    public boolean cacheable() {
        return cacheable;
    }

    /**
     * 静止文本按设备像素网格整句对齐平移，飘字与斜体文本保持亚像素连续平移。
     */
    public float resolveOffsetX(final float drawX) {
        return snapGrid > 0f ? Math.round(drawX * snapGrid) / snapGrid : drawX;
    }

    public float resolveOffsetY(final float drawY) {
        return snapGrid > 0f ? Math.round(drawY * snapGrid) / snapGrid : drawY;
    }

}
