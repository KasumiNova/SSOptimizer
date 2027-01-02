package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.queue.DiscardableGlCommand;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * 池化 draw 命令。录制线程设置参数，渲染线程执行后在 finally 中归还快照、快照组与命令对象。
 */
public final class DrawCommand implements DiscardableGlCommand {

    // sso-audit:ignore-field-alignment
    public static final int DRAW_ARRAYS                  = 0;
    public static final int DRAW_ELEMENTS_SNAPSHOT       = 1;
    public static final int DRAW_ELEMENTS_OFFSET         = 2;
    public static final int ARRAY_ELEMENT                = 3;
    public static final int DRAW_RANGE_ELEMENTS_SNAPSHOT = 4;
    public static final int DRAW_RANGE_ELEMENTS_OFFSET   = 5;

    public static final int VIEW_BYTE  = 0;
    public static final int VIEW_INT   = 1;
    public static final int VIEW_SHORT = 2;

    private int  variant;
    private int  a;
    private int  b;
    private int  c;
    private long offset;
    private int  d;
    private int  e;

    private @Nullable ByteBuffer indexSnapshot;

    private int indexView;

    private @Nullable PointerSnapshotGroup group;

    public void setDrawArrays(int mode, int first, int count, PointerSnapshotGroup group) {
        this.variant = DRAW_ARRAYS;
        this.a = mode;
        this.b = first;
        this.c = count;
        this.group = group;
    }

    public void setDrawElementsSnapshot(int mode, ByteBuffer snapshot, int view, PointerSnapshotGroup group) {
        this.variant = DRAW_ELEMENTS_SNAPSHOT;
        this.a = mode;
        this.indexSnapshot = snapshot;
        this.indexView = view;
        this.group = group;
    }

    public void setDrawElementsOffset(int mode, int count, int type, long offset, PointerSnapshotGroup group) {
        this.variant = DRAW_ELEMENTS_OFFSET;
        this.a = mode;
        this.b = count;
        this.c = type;
        this.offset = offset;
        this.group = group;
    }

    public void setArrayElement(int index, PointerSnapshotGroup group) {
        this.variant = ARRAY_ELEMENT;
        this.a = index;
        this.group = group;
    }

    public void setDrawRangeElementsSnapshot(int mode, int start, int end, ByteBuffer snapshot, int view,
                                             PointerSnapshotGroup group) {
        this.variant = DRAW_RANGE_ELEMENTS_SNAPSHOT;
        this.a = mode;
        this.b = start;
        this.c = end;
        this.indexSnapshot = snapshot;
        this.indexView = view;
        this.group = group;
    }

    public void setDrawRangeElementsOffset(int mode, int start, int end, int count, int type, long offset,
                                           PointerSnapshotGroup group) {
        this.variant = DRAW_RANGE_ELEMENTS_OFFSET;
        this.a = mode;
        this.b = start;
        this.c = end;
        this.d = count;
        this.e = type;
        this.offset = offset;
        this.group = group;
    }

    @Override
    public void execute() {
        try {
            final PointerSnapshotGroup activeGroup = Objects.requireNonNull(group);
            if (BridgeSupport.isCompilingDisplayList() && DrawCommandImmediateDecoder.canDecode(activeGroup)) {
                // display list 只捕获客户端数组指针，池化快照必须在编译窗口内解码为按值捕获的 immediate 调用
                switch (variant) {
                    case DRAW_ARRAYS -> DrawCommandImmediateDecoder.replayDrawArrays(
                            activeGroup, a, b, c, ImmediateVertexSink.INSTANCE);
                    case DRAW_ELEMENTS_SNAPSHOT -> DrawCommandImmediateDecoder.replayDrawElements(
                            activeGroup, a, Objects.requireNonNull(indexSnapshot), indexView, ImmediateVertexSink.INSTANCE);
                    case ARRAY_ELEMENT -> DrawCommandImmediateDecoder.replayArrayElement(
                            activeGroup, a, ImmediateVertexSink.INSTANCE);
                    default -> throw new IllegalStateException(
                            "[SSOptimizer] 编译窗口内 draw 变体不可解码：" + variant);
                }
                return;
            }
            // 绑定非零 VAO 时跳过固定管线客户端指针重放，防止把 VAO 0 的遗留指针写入现代 VAO。
            if (BridgeSupport.executionState().boundVao() == 0) {
                activeGroup.apply();
            }
            switch (variant) {
                case DRAW_ARRAYS -> org.lwjgl.opengl.GL11.glDrawArrays(a, b, c);
                case DRAW_ELEMENTS_SNAPSHOT -> {
                    final ByteBuffer snapshot = Objects.requireNonNull(indexSnapshot);
                    switch (indexView) {
                        case VIEW_BYTE -> org.lwjgl.opengl.GL11.glDrawElements(a, snapshot);
                        case VIEW_INT -> org.lwjgl.opengl.GL11.glDrawElements(a, snapshot.asIntBuffer());
                        case VIEW_SHORT -> org.lwjgl.opengl.GL11.glDrawElements(a, snapshot.asShortBuffer());
                        default -> throw new IllegalStateException("[SSOptimizer] 未知索引快照视图种类 " + indexView);
                    }
                }
                case DRAW_ELEMENTS_OFFSET -> org.lwjgl.opengl.GL11.glDrawElements(a, b, c, offset);
                case DRAW_RANGE_ELEMENTS_SNAPSHOT -> {
                    final ByteBuffer snapshot = Objects.requireNonNull(indexSnapshot);
                    switch (indexView) {
                        case VIEW_BYTE -> org.lwjgl.opengl.GL12.glDrawRangeElements(a, b, c, snapshot);
                        case VIEW_INT -> org.lwjgl.opengl.GL12.glDrawRangeElements(a, b, c, snapshot.asIntBuffer());
                        case VIEW_SHORT -> org.lwjgl.opengl.GL12.glDrawRangeElements(a, b, c, snapshot.asShortBuffer());
                        default -> throw new IllegalStateException("[SSOptimizer] 未知索引快照视图种类 " + indexView);
                    }
                }
                case DRAW_RANGE_ELEMENTS_OFFSET -> org.lwjgl.opengl.GL12.glDrawRangeElements(a, b, c, d, e, offset);
                case ARRAY_ELEMENT -> org.lwjgl.opengl.GL11.glArrayElement(a);
                default -> throw new IllegalStateException("[SSOptimizer] 未知 draw 命令变体 " + variant);
            }
        } finally {
            releaseResources();
        }
    }

    @Override
    public void discard() {
        releaseResources();
    }

    private void releaseResources() {
        if (group != null) {
            group.release();
        }
        if (indexSnapshot != null) {
            BridgeSupport.releaseSnapshot(indexSnapshot);
        }
        clear();
        BridgeSupport.releaseDrawCommand(this);
    }

    private void clear() {
        group = null;
        indexSnapshot = null;
        offset = 0;
    }

}
