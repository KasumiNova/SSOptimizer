package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.jctools.queues.MpmcUnboundedXaddArrayQueue;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 在录制时深拷贝 client pointer 数据；偏移形式同时记录当时的 VBO 绑定。
 */
public final class PointerSnapshot {

    /**
     * 录制线程与渲染线程均可归还，因此使用 MPMC 池。
     */
    private static final MpmcUnboundedXaddArrayQueue<PointerSnapshot> POOL = new MpmcUnboundedXaddArrayQueue<>(1024);

    public enum Kind {
        VERTEX,
        COLOR,
        TEX_COORD,
        NORMAL,
        INTERLEAVED
    }

    public Kind kind = Kind.VERTEX;
    public int  size;
    public int  type;
    public int  stride;
    public long offset;
    public int  vboId;

    public @Nullable ByteBuffer data;

    /**
     * 录制侧状态持有一份引用，每条 draw 再持有一份；归零后归还缓冲与对象。
     */
    private final AtomicInteger pendingDraws = new AtomicInteger();

    private PointerSnapshot() {
    }

    public static PointerSnapshot ofBuffer(Kind kind, int size, int type, int stride, ByteBuffer data) {
        final PointerSnapshot snapshot = acquire();
        snapshot.kind = kind;
        snapshot.size = size;
        snapshot.type = type;
        snapshot.stride = stride;
        snapshot.data = data;
        snapshot.offset = 0;
        snapshot.vboId = 0;
        snapshot.pendingDraws.set(1);
        return snapshot;
    }

    public static PointerSnapshot ofOffset(Kind kind, int size, int type, int stride, long offset, int vboId) {
        final PointerSnapshot snapshot = acquire();
        snapshot.kind = kind;
        snapshot.size = size;
        snapshot.type = type;
        snapshot.stride = stride;
        snapshot.data = null;
        snapshot.offset = offset;
        snapshot.vboId = vboId;
        snapshot.pendingDraws.set(1);
        return snapshot;
    }

    private static PointerSnapshot acquire() {
        final PointerSnapshot pooled = POOL.poll();
        return pooled != null ? pooled : new PointerSnapshot();
    }

    public void retain() {
        pendingDraws.incrementAndGet();
    }

    /**
     * 最后一份引用释放后对象可立即复用，调用方不得再访问。
     */
    public void release() {
        if (pendingDraws.decrementAndGet() == 0) {
            if (data != null) {
                BridgeSupport.releaseSnapshot(data);
                data = null;
            }
            offset = 0L;
            vboId = 0;
            POOL.offer(this);
        }
    }

    int refCount() {
        return pendingDraws.get();
    }

    public void apply() {
        switch (kind) {
            case VERTEX :
                if (data != null) {
                    org.lwjgl.opengl.GL11.glVertexPointer(size, type, stride, data);
                } else {
                    org.lwjgl.opengl.GL11.glVertexPointer(size, type, stride, offset);
                }
                break;
            case COLOR :
                if (data != null) {
                    org.lwjgl.opengl.GL11.glColorPointer(size, type, stride, data);
                } else {
                    org.lwjgl.opengl.GL11.glColorPointer(size, type, stride, offset);
                }
                break;
            case TEX_COORD :
                if (data != null) {
                    org.lwjgl.opengl.GL11.glTexCoordPointer(size, type, stride, data);
                } else {
                    org.lwjgl.opengl.GL11.glTexCoordPointer(size, type, stride, offset);
                }
                break;
            case NORMAL :
                if (data != null) {
                    org.lwjgl.opengl.GL11.glNormalPointer(type, stride, data);
                } else {
                    org.lwjgl.opengl.GL11.glNormalPointer(type, stride, offset);
                }
                break;
            case INTERLEAVED :
                org.lwjgl.opengl.GL11.glInterleavedArrays(size, stride, Objects.requireNonNull(data));
                break;
            default :
                throw new IllegalStateException("[SSOptimizer] 未知 pointer 快照种类 " + kind);
        }
    }

}
