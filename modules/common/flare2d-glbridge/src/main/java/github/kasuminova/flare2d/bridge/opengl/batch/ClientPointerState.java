package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 单个录制线程的 client pointer 状态。离散 pointer 与 interleaved 快照互斥；
 * 实例非线程安全，每个生产者线程独立持有。
 */
public final class ClientPointerState {

    private static final Logger LOGGER = Logger.getLogger(ClientPointerState.class);

    private static final int           MAX_STACK_WARN_LOGS      = 8;
    private static final AtomicInteger PUSH_OVERFLOW_WARN_COUNT = new AtomicInteger();
    private static final AtomicInteger POP_UNDERFLOW_WARN_COUNT = new AtomicInteger();

    private static final int CAP_VERTEX    = 1;
    private static final int CAP_COLOR     = 1 << 1;
    private static final int CAP_TEX_COORD = 1 << 2;
    private static final int CAP_NORMAL    = 1 << 3;

    private @Nullable PointerSnapshot vertex;
    private @Nullable PointerSnapshot color;
    private @Nullable PointerSnapshot texCoord;
    private @Nullable PointerSnapshot normal;
    private @Nullable PointerSnapshot interleaved;

    private int arrayBufferBinding;
    private int enabledClientCaps;

    private static final int ATTRIB_STACK_MAX = 64;

    private final int[] attribMasks       = new int[ATTRIB_STACK_MAX];
    private final int[] attribArrayBuffer = new int[ATTRIB_STACK_MAX];
    private final int[] attribEnabledCaps = new int[ATTRIB_STACK_MAX];

    private final @Nullable PointerSnapshot[] attribVertex      = new PointerSnapshot[ATTRIB_STACK_MAX];
    private final @Nullable PointerSnapshot[] attribColor       = new PointerSnapshot[ATTRIB_STACK_MAX];
    private final @Nullable PointerSnapshot[] attribTexCoord    = new PointerSnapshot[ATTRIB_STACK_MAX];
    private final @Nullable PointerSnapshot[] attribNormal      = new PointerSnapshot[ATTRIB_STACK_MAX];
    private final @Nullable PointerSnapshot[] attribInterleaved = new PointerSnapshot[ATTRIB_STACK_MAX];

    private int attribDepth;

    public int arrayBufferBinding() {
        return arrayBufferBinding;
    }

    public void setArrayBufferBinding(int buffer) {
        this.arrayBufferBinding = buffer;
    }

    public void setClientStateEnabled(final int arrayCap, final boolean enabled) {
        final int bit = capBit(arrayCap);
        if (bit == 0) {
            return;
        }
        if (enabled) {
            enabledClientCaps |= bit;
        } else {
            enabledClientCaps &= ~bit;
        }
    }

    boolean isClientStateEnabled(final int arrayCap) {
        final int bit = capBit(arrayCap);
        return bit != 0 && (enabledClientCaps & bit) != 0;
    }

    int attribDepth() {
        return attribDepth;
    }

    public void onDeleteBuffer(final int bufferId) {
        if (bufferId <= 0) {
            return;
        }
        if (arrayBufferBinding == bufferId) {
            arrayBufferBinding = 0;
        }
        vertex = clearIfDeletedBuffer(vertex, bufferId);
        color = clearIfDeletedBuffer(color, bufferId);
        texCoord = clearIfDeletedBuffer(texCoord, bufferId);
        normal = clearIfDeletedBuffer(normal, bufferId);
        interleaved = clearIfDeletedBuffer(interleaved, bufferId);

        for (int i = 0; i < attribDepth; i++) {
            if ((attribMasks[i] & GL11.GL_CLIENT_VERTEX_ARRAY_BIT) == 0) {
                continue;
            }
            if (attribArrayBuffer[i] == bufferId) {
                attribArrayBuffer[i] = 0;
            }
            attribVertex[i] = clearIfDeletedBuffer(attribVertex[i], bufferId);
            attribColor[i] = clearIfDeletedBuffer(attribColor[i], bufferId);
            attribTexCoord[i] = clearIfDeletedBuffer(attribTexCoord[i], bufferId);
            attribNormal[i] = clearIfDeletedBuffer(attribNormal[i], bufferId);
            attribInterleaved[i] = clearIfDeletedBuffer(attribInterleaved[i], bufferId);
        }
    }

    public void pushClientAttrib(int mask) {
        if (attribDepth >= ATTRIB_STACK_MAX) {
            if (PUSH_OVERFLOW_WARN_COUNT.get() < MAX_STACK_WARN_LOGS) {
                final int count = PUSH_OVERFLOW_WARN_COUNT.incrementAndGet();
                if (count <= MAX_STACK_WARN_LOGS) {
                    LOGGER.warn("[SSOptimizer] ClientPointerState 属性栈溢出（depth=" + attribDepth
                            + "），跳过本次 pushClientAttrib（第 " + count + " 次）");
                }
            }
            return;
        }
        final int slot = attribDepth;
        attribMasks[slot] = mask;
        if ((mask & GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0) {
            attribArrayBuffer[slot] = arrayBufferBinding;
            attribEnabledCaps[slot] = enabledClientCaps;
            attribVertex[slot] = retainHeld(vertex);
            attribColor[slot] = retainHeld(color);
            attribTexCoord[slot] = retainHeld(texCoord);
            attribNormal[slot] = retainHeld(normal);
            attribInterleaved[slot] = retainHeld(interleaved);
        }
        attribDepth = slot + 1;
    }

    public void popClientAttrib() {
        if (attribDepth <= 0) {
            if (POP_UNDERFLOW_WARN_COUNT.get() < MAX_STACK_WARN_LOGS) {
                final int count = POP_UNDERFLOW_WARN_COUNT.incrementAndGet();
                if (count <= MAX_STACK_WARN_LOGS) {
                    LOGGER.warn("[SSOptimizer] ClientPointerState 属性栈下溢，忽略孤立 popClientAttrib（第 "
                            + count + " 次）");
                }
            }
            return;
        }
        final int slot = --attribDepth;
        final int mask = attribMasks[slot];
        if ((mask & GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0) {
            final PointerSnapshot savedVertex = attribVertex[slot];
            final PointerSnapshot savedColor = attribColor[slot];
            final PointerSnapshot savedTexCoord = attribTexCoord[slot];
            final PointerSnapshot savedNormal = attribNormal[slot];
            final PointerSnapshot savedInterleaved = attribInterleaved[slot];
            attribVertex[slot] = null;
            attribColor[slot] = null;
            attribTexCoord[slot] = null;
            attribNormal[slot] = null;
            attribInterleaved[slot] = null;

            releaseHeld(vertex);
            releaseHeld(color);
            releaseHeld(texCoord);
            releaseHeld(normal);
            releaseHeld(interleaved);

            vertex = savedVertex;
            color = savedColor;
            texCoord = savedTexCoord;
            normal = savedNormal;
            interleaved = savedInterleaved;
            arrayBufferBinding = attribArrayBuffer[slot];
            enabledClientCaps = attribEnabledCaps[slot];
        }
    }

    public void setVertex(@Nullable PointerSnapshot snapshot) {
        releaseHeld(vertex);
        releaseHeld(interleaved);
        vertex = snapshot;
        interleaved = null;
    }

    public void setColor(@Nullable PointerSnapshot snapshot) {
        releaseHeld(color);
        releaseHeld(interleaved);
        color = snapshot;
        interleaved = null;
    }

    public void setTexCoord(@Nullable PointerSnapshot snapshot) {
        releaseHeld(texCoord);
        releaseHeld(interleaved);
        texCoord = snapshot;
        interleaved = null;
    }

    public @Nullable PointerSnapshot retainNormal() {
        if (normal != null) {
            normal.retain();
        }
        return normal;
    }

    public void setNormal(@Nullable PointerSnapshot snapshot) {
        releaseHeld(normal);
        releaseHeld(interleaved);
        normal = snapshot;
        interleaved = null;
    }

    public void setInterleaved(@Nullable PointerSnapshot snapshot) {
        releaseHeld(vertex);
        releaseHeld(color);
        releaseHeld(texCoord);
        releaseHeld(normal);
        releaseHeld(interleaved);
        interleaved = snapshot;
        vertex = null;
        color = null;
        texCoord = null;
        normal = null;
        if (snapshot != null) {
            enabledClientCaps = interleavedCapsMask(snapshot.size);
        }
    }

    private static int capBit(final int arrayCap) {
        return switch (arrayCap) {
            case GL11.GL_VERTEX_ARRAY -> CAP_VERTEX;
            case GL11.GL_COLOR_ARRAY -> CAP_COLOR;
            case GL11.GL_TEXTURE_COORD_ARRAY -> CAP_TEX_COORD;
            case GL11.GL_NORMAL_ARRAY -> CAP_NORMAL;
            default -> 0;
        };
    }

    private static int interleavedCapsMask(final int format) {
        return switch (format) {
            case GL11.GL_V2F, GL11.GL_V3F -> CAP_VERTEX;
            case GL11.GL_C4UB_V2F, GL11.GL_C4UB_V3F, GL11.GL_C3F_V3F -> CAP_COLOR | CAP_VERTEX;
            case GL11.GL_N3F_V3F -> CAP_NORMAL | CAP_VERTEX;
            case GL11.GL_C4F_N3F_V3F -> CAP_COLOR | CAP_NORMAL | CAP_VERTEX;
            case GL11.GL_T2F_V3F, GL11.GL_T4F_V4F -> CAP_TEX_COORD | CAP_VERTEX;
            case GL11.GL_T2F_C4UB_V3F, GL11.GL_T2F_C3F_V3F -> CAP_TEX_COORD | CAP_COLOR | CAP_VERTEX;
            case GL11.GL_T2F_N3F_V3F -> CAP_TEX_COORD | CAP_NORMAL | CAP_VERTEX;
            case GL11.GL_T2F_C4F_N3F_V3F, GL11.GL_T4F_C4F_N3F_V4F ->
                CAP_TEX_COORD | CAP_COLOR | CAP_NORMAL | CAP_VERTEX;
            default -> CAP_VERTEX;
        };
    }

    private static @Nullable PointerSnapshot retainHeld(final @Nullable PointerSnapshot snapshot) {
        if (snapshot != null) {
            snapshot.retain();
        }
        return snapshot;
    }

    private static @Nullable PointerSnapshot clearIfDeletedBuffer(final @Nullable PointerSnapshot snapshot, final int bufferId) {
        if (snapshot != null && snapshot.data == null && snapshot.vboId == bufferId) {
            snapshot.release();
            return null;
        }
        return snapshot;
    }

    private static void releaseHeld(@Nullable PointerSnapshot snapshot) {
        if (snapshot != null) {
            snapshot.release();
        }
    }

    /**
     * 捕获当前已启用的快照组并增加各快照的引用计数；draw 执行完后由
     * {@link PointerSnapshotGroup#release()} 配对归还。
     *
     * @return 当前快照组（无已启用指针时为空组）
     */
    public PointerSnapshotGroup capture() {
        PointerSnapshotGroup group = BridgeSupport.acquireSnapshotGroup();
        if (interleaved != null) {
            if (enabledClientCaps != 0) {
                interleaved.retain();
                group.add(interleaved);
            }
            return group;
        }
        if (vertex != null && (enabledClientCaps & CAP_VERTEX) != 0) {
            vertex.retain();
            group.add(vertex);
        }
        if (color != null && (enabledClientCaps & CAP_COLOR) != 0) {
            color.retain();
            group.add(color);
        }
        if (texCoord != null && (enabledClientCaps & CAP_TEX_COORD) != 0) {
            texCoord.retain();
            group.add(texCoord);
        }
        if (normal != null && (enabledClientCaps & CAP_NORMAL) != 0) {
            normal.retain();
            group.add(normal);
        }
        return group;
    }

}
