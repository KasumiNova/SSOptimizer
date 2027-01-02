package github.kasuminova.ssoptimizer.common.render.ui;

import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.campaign.ui.UITable;
import com.fs.starfarer.settings.DisplaySettings;
import com.fs.starfarer.settings.StarfarerSettings;
import com.fs.starfarer.ui.Button;
import com.fs.starfarer.ui.LabelImpl;
import com.fs.starfarer.ui.PositionImpl;
import com.fs.starfarer.ui.ScrollPanelImpl;
import com.fs.starfarer.ui.TablePanel;
import com.fs.starfarer.ui.UIComponent;
import com.fs.starfarer.util.ScissorStack;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.SimulatedGlState;
import github.kasuminova.ssoptimizer.common.diagnostics.crash.CrashRecoveryCoordinator;
import org.jspecify.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.EmptyStackException;

/**
 * 以无锁 {@link ArrayDeque} 托管 {@code ScissorStack} 裁剪栈，并追踪对应的 UI 逻辑坐标裁剪框，
 * 向滚动视口与面板渲染提供层级视口裁剪判断。仅限 UI 渲染主线程调用。
 */
public final class UiScissorClip {

    private static final float SCROLL_CHILD_PAD = 12.0f;
    private static final float TABLE_PAD        = 12.0f;
    private static final float BUTTON_PAD       = 8.0f;
    private static final float LABEL_STROKE_PAD = 12.0f;

    private static final ArrayDeque<ScissorStack.ScissorRect> RECT_DEQUE = new ArrayDeque<>(16);

    private static @Nullable UiClipBounds activeTopBounds;

    private static float activeScreenUiWidth;
    private static float activeScreenUiHeight;

    private static final float[] TX_TY_SCRATCH        = new float[2];
    private static final float[] LABEL_SIZE_SCRATCH   = new float[2];
    private static final float[] LABEL_BOUNDS_SCRATCH = new float[4];

    static {
        CrashRecoveryCoordinator.registerScissorStackResetAction(UiScissorClip::resetForCrashRecovery);
    }

    private UiScissorClip() {
    }

    /**
     * 挂接在 {@code ScissorStack$ScissorRect} 上的 UI 逻辑裁剪框视图。
     */
    public interface UiClipBounds {

        void ssoptimizer$setUiBounds(float x, float y, float right, float bottom);

        boolean ssoptimizer$hasUiBounds();

        float ssoptimizer$uiX();

        float ssoptimizer$uiY();

        float ssoptimizer$uiRight();

        float ssoptimizer$uiBottom();

    }

    /**
     * 挂接在 {@code LabelImpl} 上的裁剪辅助信息视图。
     */
    public interface LabelClipInfo {

        boolean ssoptimizer$hasActiveTooltip();

        boolean ssoptimizer$resolveTextSize(float[] outSize2);

        @Nullable
        Alignment ssoptimizer$alignment();

        float ssoptimizer$bgExtraLeft();

        float ssoptimizer$bgExtraRight();

        float ssoptimizer$popOffsetX();

        float ssoptimizer$popOffsetY();

    }

    public static ScissorStack.ScissorRect peekRect() {
        final ScissorStack.ScissorRect top = RECT_DEQUE.peekLast();
        if (top == null) {
            throw new EmptyStackException();
        }
        return top;
    }

    public static void pushRect(final int uiX, final int uiY, final int uiWidth, final int uiHeight) {
        final DisplaySettings displaySettings = StarfarerSettings.getDisplaySettings();
        final int px = Math.round(displaySettings.convertFromUiY(uiX));
        final int pw = Math.round(displaySettings.convertFromUiY(uiWidth));
        final int py = Math.round(displaySettings.convertFromUiX(uiY));
        final int ph = Math.round(displaySettings.convertFromUiX(uiHeight));
        final ScissorStack.ScissorRect rect = new ScissorStack.ScissorRect(px, py, pw, ph);
        final ScissorStack.ScissorRect prev = RECT_DEQUE.peekLast();
        if (prev != null) {
            rect.union(prev);
        }

        if (rect instanceof UiClipBounds topBounds) {
            float x = uiX;
            float y = uiY;
            float right = uiX + Math.max(0, uiWidth);
            float bottom = uiY + Math.max(0, uiHeight);
            if (prev instanceof UiClipBounds prevBounds && prevBounds.ssoptimizer$hasUiBounds()) {
                x = Math.max(x, prevBounds.ssoptimizer$uiX());
                y = Math.max(y, prevBounds.ssoptimizer$uiY());
                right = Math.min(right, prevBounds.ssoptimizer$uiRight());
                bottom = Math.min(bottom, prevBounds.ssoptimizer$uiBottom());
                if (right < x) {
                    right = x;
                }
                if (bottom < y) {
                    bottom = y;
                }
            }
            topBounds.ssoptimizer$setUiBounds(x, y, right, bottom);
        }

        RECT_DEQUE.addLast(rect);
        activeScreenUiWidth = displaySettings.getUiWidth();
        activeScreenUiHeight = displaySettings.getUiHeight();
        rect.apply();
        activateTop(rect);
    }

    public static void popRect() {
        if (RECT_DEQUE.isEmpty()) {
            throw new EmptyStackException();
        }
        RECT_DEQUE.removeLast();
        final ScissorStack.ScissorRect top = RECT_DEQUE.peekLast();
        if (top != null) {
            top.apply();
            activateTop(top);
        } else {
            activeTopBounds = null;
            ScissorStack.disableScissor();
        }
    }

    public static void applyCurrentRect() {
        final ScissorStack.ScissorRect top = RECT_DEQUE.peekLast();
        if (top != null) {
            top.apply();
            activateTop(top);
        } else {
            activeTopBounds = null;
            ScissorStack.disableScissor();
        }
    }

    public static void onDisable() {
        activeTopBounds = null;
    }

    private static void resetForCrashRecovery() {
        RECT_DEQUE.clear();
        activeTopBounds = null;
    }

    private static void activateTop(final ScissorStack.ScissorRect top) {
        if (top instanceof UiClipBounds bounds && bounds.ssoptimizer$hasUiBounds()) {
            activeTopBounds = bounds;
        } else {
            activeTopBounds = null;
        }
    }

    /**
     * 判断指定组件边界是否与当前激活的外层 {@code ScissorStack} UI 裁剪框相交。
     * 未激活裁剪、投影不是标准 UI 正交投影、{@code GL_MODELVIEW} 含缩放/旋转或未知状态，或组件宽高非正时一律返回 {@code true} 放行。
     */
    public static boolean intersectsActiveClip(final @Nullable PositionImpl pos) {
        return intersectsActiveClip(pos, SCROLL_CHILD_PAD);
    }

    public static boolean intersectsActiveClip(final @Nullable PositionImpl pos, final float pad) {
        if (pos == null) {
            return true;
        }
        final UiClipBounds clip = resolveActiveClipWithTranslation(TX_TY_SCRATCH);
        if (clip == null) {
            return true;
        }
        final float width = pos.getWidth();
        final float height = pos.getHeight();
        if (width <= 0.0f || height <= 0.0f) {
            return true;
        }
        return intersectsRect(
                pos.getX() + TX_TY_SCRATCH[0],
                pos.getY() + TX_TY_SCRATCH[1],
                width, height,
                clip.ssoptimizer$uiX(), clip.ssoptimizer$uiY(),
                clip.ssoptimizer$uiRight(), clip.ssoptimizer$uiBottom(),
                pad, pad);
    }

    /**
     * 在 {@code Panel.renderImpl} 遍历子组件前判断能否安全跳过屏幕外标准组件。
     * 仅对已知绘制受限于自身边界且无跨帧副作用的标准控件执行裁剪；容器面板、自定义面板及非标准 2D 平移变换下的一律放行。
     */
    public static boolean shouldSkipPanelChild(final @Nullable UIComponent child) {
        if (child == null) {
            return false;
        }
        final UiClipBounds clip = resolveActiveClipWithTranslation(TX_TY_SCRATCH);
        if (clip == null) {
            return false;
        }
        final float tx = TX_TY_SCRATCH[0];
        final float ty = TX_TY_SCRATCH[1];
        if (child instanceof UITable || child instanceof TablePanel) {
            return isOutsideClip(child.getPosition(), tx, ty, clip, TABLE_PAD, TABLE_PAD);
        }
        if (child instanceof Button) {
            return isOutsideClip(child.getPosition(), tx, ty, clip, BUTTON_PAD, BUTTON_PAD);
        }
        if (child instanceof LabelImpl) {
            if (child instanceof LabelClipInfo info) {
                if (info.ssoptimizer$hasActiveTooltip()) {
                    return false;
                }
                final PositionImpl pos = child.getPosition();
                if (pos == null) {
                    return false;
                }
                final float width = pos.getWidth();
                final float height = pos.getHeight();
                if (width <= 0.0f || height <= 0.0f) {
                    return false;
                }
                if (!info.ssoptimizer$resolveTextSize(LABEL_SIZE_SCRATCH)) {
                    return false;
                }
                computeLabelBounds(
                        pos.getX() + tx, pos.getY() + ty, width, height,
                        LABEL_SIZE_SCRATCH[0], LABEL_SIZE_SCRATCH[1],
                        alignmentHorizontalCode(info.ssoptimizer$alignment()),
                        alignmentVerticalCode(info.ssoptimizer$alignment()),
                        info.ssoptimizer$bgExtraLeft(), info.ssoptimizer$bgExtraRight(),
                        info.ssoptimizer$popOffsetX(), info.ssoptimizer$popOffsetY(),
                        LABEL_BOUNDS_SCRATCH);
                return !intersectsRect(
                        LABEL_BOUNDS_SCRATCH[0],
                        LABEL_BOUNDS_SCRATCH[1],
                        LABEL_BOUNDS_SCRATCH[2] - LABEL_BOUNDS_SCRATCH[0],
                        LABEL_BOUNDS_SCRATCH[3] - LABEL_BOUNDS_SCRATCH[1],
                        clip.ssoptimizer$uiX(), clip.ssoptimizer$uiY(),
                        clip.ssoptimizer$uiRight(), clip.ssoptimizer$uiBottom(),
                        LABEL_STROKE_PAD, LABEL_STROKE_PAD);
            }
            return false;
        }
        return false;
    }

    /**
     * 对跳过的子组件按 {@code ScrollViewport} 语义补发 {@code DidNotRenderListener} 回调。
     */
    public static void notifySkippedChild(final @Nullable UIComponent child) {
        if (child instanceof ScrollPanelImpl.DidNotRenderListener listener) {
            listener.notifyDidNotRender();
        }
    }

    private static int alignmentHorizontalCode(final @Nullable Alignment alignment) {
        if (alignment == null) {
            return 0;
        }
        return switch (alignment) {
            case BR, TR, RMID -> 2;
            case BMID, TMID, MID -> 1;
            default -> 0;
        };
    }

    private static int alignmentVerticalCode(final @Nullable Alignment alignment) {
        if (alignment == null) {
            return 0;
        }
        return switch (alignment) {
            case TL, TR, TMID -> 2;
            case MID, LMID, RMID -> 1;
            default -> 0;
        };
    }

    private static boolean isOutsideClip(final @Nullable PositionImpl pos,
                                         final float tx,
                                         final float ty,
                                         final UiClipBounds clip,
                                         final float padX,
                                         final float padY) {
        if (pos == null) {
            return false;
        }
        final float width = pos.getWidth();
        final float height = pos.getHeight();
        if (width <= 0.0f || height <= 0.0f) {
            return false;
        }
        return !intersectsRect(
                pos.getX() + tx, pos.getY() + ty, width, height,
                clip.ssoptimizer$uiX(), clip.ssoptimizer$uiY(),
                clip.ssoptimizer$uiRight(), clip.ssoptimizer$uiBottom(),
                padX, padY);
    }

    private static @Nullable UiClipBounds resolveActiveClipWithTranslation(final float[] outTxTy) {
        final UiClipBounds clip = activeTopBounds;
        if (clip == null) {
            return null;
        }
        final SimulatedGlState glState = BridgeSupport.simulatedState();
        // 仅在标准屏幕 UI 正交投影且 GL_MODELVIEW 为纯 2D 平移（如原版 0.01f 偏移或拖拽平移）时执行裁剪。
        if (!glState.isStandardUiOrthoProjection(activeScreenUiWidth, activeScreenUiHeight)
                || !glState.readModelViewPureTranslation2d(outTxTy)) {
            return null;
        }
        return clip;
    }

    /**
     * 按对齐模式计算 {@code LabelImpl} 背景框与实际文本绘制区域的并集包围盒，结果写入 {@code [minX, minY, maxX, maxY]}。
     * {@code horizontalAlign}: 0=左对齐, 1=水平居中, 2=右对齐；
     * {@code verticalAlign}: 0=底对齐, 1=垂直居中, 2=顶对齐。
     */
    public static void computeLabelBounds(final float x,
                                          final float y,
                                          final float width,
                                          final float height,
                                          final float textWidth,
                                          final float textHeight,
                                          final int horizontalAlign,
                                          final int verticalAlign,
                                          final float bgExtraLeft,
                                          final float bgExtraRight,
                                          final float popOffsetX,
                                          final float popOffsetY,
                                          final float[] outRect4) {
        final float safeTextW = Math.max(0.0f, textWidth);
        final float safeTextH = Math.max(0.0f, textHeight);
        final float bgMinX = x - Math.max(0.0f, bgExtraLeft);
        final float bgMaxX = x + width + Math.max(0.0f, bgExtraRight);

        final float textMinX;
        final float textMaxX;
        if (horizontalAlign == 2) {
            textMaxX = x + width;
            textMinX = textMaxX - safeTextW;
        } else if (horizontalAlign == 1) {
            final float centerX = x + width * 0.5f;
            final float halfW = safeTextW * 0.5f;
            textMinX = centerX - halfW;
            textMaxX = centerX + halfW;
        } else {
            textMinX = x - popOffsetX;
            textMaxX = textMinX + safeTextW;
        }

        final float textMinY;
        final float textMaxY;
        if (verticalAlign == 2) {
            textMaxY = y + height;
            textMinY = textMaxY - safeTextH;
        } else if (verticalAlign == 1) {
            final float centerY = y + height * 0.5f;
            final float halfH = safeTextH * 0.5f;
            textMinY = centerY - halfH;
            textMaxY = centerY + halfH;
        } else {
            textMinY = y;
            textMaxY = y + safeTextH;
        }

        final float absPopY = Math.abs(popOffsetY);
        outRect4[0] = Math.min(bgMinX, textMinX);
        outRect4[1] = Math.min(y, textMinY - absPopY);
        outRect4[2] = Math.max(bgMaxX, textMaxX);
        outRect4[3] = Math.max(y + height, textMaxY + absPopY);
    }

    /**
     * 纯几何相交判定：判断 {@code [x, x + w] x [y, y + h]} 与裁剪框
     * {@code [clipX - padX, clipRight + padX] x [clipY - padY, clipBottom + padY]} 是否相交。
     * 裁剪框为空面积（{@code clipRight <= clipX || clipBottom <= clipY}）时一律返回 {@code false}。
     */
    public static boolean intersectsRect(final float x,
                                         final float y,
                                         final float width,
                                         final float height,
                                         final float clipX,
                                         final float clipY,
                                         final float clipRight,
                                         final float clipBottom,
                                         final float padX,
                                         final float padY) {
        if (clipRight <= clipX || clipBottom <= clipY) {
            return false;
        }
        if (width <= 0.0f || height <= 0.0f) {
            return true;
        }
        return x + width >= clipX - padX
                && x <= clipRight + padX
                && y + height >= clipY - padY
                && y <= clipBottom + padY;
    }

    /**
     * 计算父级裁剪框与子级裁剪框的交集矩形并写入长度为 4 的输出数组 {@code [x, y, right, bottom]}。
     */
    public static void intersectClipRects(final float parentX,
                                          final float parentY,
                                          final float parentRight,
                                          final float parentBottom,
                                          final float childX,
                                          final float childY,
                                          final float childWidth,
                                          final float childHeight,
                                          final float[] outRect4) {
        final float cx = Math.max(parentX, childX);
        final float cy = Math.max(parentY, childY);
        final float cr = Math.min(parentRight, childX + Math.max(0.0f, childWidth));
        final float cb = Math.min(parentBottom, childY + Math.max(0.0f, childHeight));
        outRect4[0] = cx;
        outRect4[1] = cy;
        outRect4[2] = Math.max(cx, cr);
        outRect4[3] = Math.max(cy, cb);
    }

}
