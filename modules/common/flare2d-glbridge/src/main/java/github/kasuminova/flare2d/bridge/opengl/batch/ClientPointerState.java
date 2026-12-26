package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;

/**
 * 单个录制线程的 client pointer 状态。离散 pointer 与 interleaved 快照互斥；
 * 实例非线程安全，每个生产者线程独立持有。
 */
public final class ClientPointerState {
    private PointerSnapshot vertex;
    private PointerSnapshot color;
    private PointerSnapshot texCoord;
    private PointerSnapshot normal;
    private PointerSnapshot interleaved;
    private int arrayBufferBinding;
    private static final int ATTRIB_STACK_MAX = 64;
    private final int[] attribMasks       = new int[ATTRIB_STACK_MAX];
    private final int[] attribArrayBuffer = new int[ATTRIB_STACK_MAX];
    private int attribDepth;

    public int arrayBufferBinding() {
        return arrayBufferBinding;
    }

    public void setArrayBufferBinding(int buffer) {
        this.arrayBufferBinding = buffer;
    }

    public void pushClientAttrib(int mask) {
        if (attribDepth >= ATTRIB_STACK_MAX) {
            return;
        }
        attribMasks[attribDepth] = mask;
        attribArrayBuffer[attribDepth] = arrayBufferBinding;
        attribDepth++;
    }

    public void popClientAttrib() {
        if (attribDepth <= 0) {
            return;
        }
        final int mask = attribMasks[--attribDepth];
        if ((mask & org.lwjgl.opengl.GL11.GL_CLIENT_VERTEX_ARRAY_BIT) != 0) {
            arrayBufferBinding = attribArrayBuffer[attribDepth];
        }
    }

    public void setVertex(PointerSnapshot snapshot) {
        releaseHeld(vertex);
        releaseHeld(interleaved);
        vertex = snapshot;
        interleaved = null;
    }

    public void setColor(PointerSnapshot snapshot) {
        releaseHeld(color);
        releaseHeld(interleaved);
        color = snapshot;
        interleaved = null;
    }

    public void setTexCoord(PointerSnapshot snapshot) {
        releaseHeld(texCoord);
        releaseHeld(interleaved);
        texCoord = snapshot;
        interleaved = null;
    }

    public PointerSnapshot retainNormal() {
        if (normal != null) {
            normal.retain();
        }
        return normal;
    }

    public void setNormal(PointerSnapshot snapshot) {
        releaseHeld(normal);
        releaseHeld(interleaved);
        normal = snapshot;
        interleaved = null;
    }

    public void setInterleaved(PointerSnapshot snapshot) {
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
    }

    private static void releaseHeld(PointerSnapshot snapshot) {
        if (snapshot != null) {
            snapshot.release();
        }
    }

    /** 释放次级切片期间滞留的全部客户端数组快照并复位属性栈，防止池泄漏或污染后续切片。 */
    public void resetForSecondarySlice() {
        releaseHeld(vertex);
        releaseHeld(color);
        releaseHeld(texCoord);
        releaseHeld(normal);
        releaseHeld(interleaved);
        vertex = null;
        color = null;
        texCoord = null;
        normal = null;
        interleaved = null;
        arrayBufferBinding = 0;
        attribDepth = 0;
    }

    /**
     * 捕获当前快照组并增加各快照的引用计数；draw 执行完后由
     * {@link PointerSnapshotGroup#release()} 配对归还。
     *
     * @return 当前快照组（全未设置时为空组）
     */
    public PointerSnapshotGroup capture() {
        PointerSnapshotGroup group = BridgeSupport.acquireSnapshotGroup();
        if (interleaved != null) {
            interleaved.retain();
            group.add(interleaved);
            return group;
        }
        if (vertex != null) {
            vertex.retain();
            group.add(vertex);
        }
        if (color != null) {
            color.retain();
            group.add(color);
        }
        if (texCoord != null) {
            texCoord.retain();
            group.add(texCoord);
        }
        if (normal != null) {
            normal.retain();
            group.add(normal);
        }
        return group;
    }
}
