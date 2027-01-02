package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientPointerStateTest {

    private static PointerSnapshot bufferSnapshot(final PointerSnapshot.Kind kind, final int size) {
        final ByteBuffer src = ByteBuffer.allocate(16);
        final ByteBuffer pooled = BridgeSupport.pool().snapshot(src);
        return PointerSnapshot.ofBuffer(kind, size, GL11.GL_FLOAT, 0, pooled);
    }

    private static PointerSnapshot offsetSnapshot(final PointerSnapshot.Kind kind, final long offset, final int vboId) {
        return PointerSnapshot.ofOffset(kind, 2, GL11.GL_FLOAT, 0, offset, vboId);
    }

    @Test
    void captureOnlyIncludesEnabledClientArraysAndRespectsDisable() {
        final ClientPointerState state = new ClientPointerState();
        final PointerSnapshot vertex = offsetSnapshot(PointerSnapshot.Kind.VERTEX, 0L, 10);
        final PointerSnapshot color = offsetSnapshot(PointerSnapshot.Kind.COLOR, 16L, 10);
        final PointerSnapshot texCoord = offsetSnapshot(PointerSnapshot.Kind.TEX_COORD, 32L, 10);
        final PointerSnapshot normal = offsetSnapshot(PointerSnapshot.Kind.NORMAL, 48L, 10);

        state.setVertex(vertex);
        state.setColor(color);
        state.setTexCoord(texCoord);
        state.setNormal(normal);

        // OpenGL 默认全部客户端数组禁用，未启用前不得打包进快照组。
        final PointerSnapshotGroup emptyGroup = state.capture();
        assertEquals(0, emptyGroup.size());
        emptyGroup.release();

        state.setClientStateEnabled(GL11.GL_VERTEX_ARRAY, true);
        state.setClientStateEnabled(GL11.GL_COLOR_ARRAY, true);
        final PointerSnapshotGroup vcGroup = state.capture();
        assertEquals(2, vcGroup.size());
        assertSame(vertex, vcGroup.get(0));
        assertSame(color, vcGroup.get(1));
        assertEquals(2, vertex.refCount());
        assertEquals(2, color.refCount());
        assertEquals(1, texCoord.refCount());
        vcGroup.release();
        assertEquals(1, vertex.refCount());
        assertEquals(1, color.refCount());

        state.setClientStateEnabled(GL11.GL_COLOR_ARRAY, false);
        final PointerSnapshotGroup vertexOnly = state.capture();
        assertEquals(1, vertexOnly.size());
        assertSame(vertex, vertexOnly.get(0));
        vertexOnly.release();

        state.setVertex(null);
        state.setColor(null);
        state.setTexCoord(null);
        state.setNormal(null);
    }

    @Test
    void pushAndPopClientAttribRestoresPointersBindingsCapsAndRefCounts() {
        final ClientPointerState state = new ClientPointerState();
        final PointerSnapshot v1 = bufferSnapshot(PointerSnapshot.Kind.VERTEX, 2);
        final PointerSnapshot c1 = offsetSnapshot(PointerSnapshot.Kind.COLOR, 8L, 5);
        state.setArrayBufferBinding(5);
        state.setClientStateEnabled(GL11.GL_VERTEX_ARRAY, true);
        state.setClientStateEnabled(GL11.GL_COLOR_ARRAY, true);
        state.setVertex(v1);
        state.setColor(c1);

        state.pushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        assertEquals(1, state.attribDepth());
        assertEquals(2, v1.refCount());
        assertEquals(2, c1.refCount());

        // 不含 GL_CLIENT_VERTEX_ARRAY_BIT 的 push/pop 不应干扰数组指针与启用态。
        state.pushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        final PointerSnapshot v2 = offsetSnapshot(PointerSnapshot.Kind.VERTEX, 64L, 9);
        state.setArrayBufferBinding(9);
        state.setClientStateEnabled(GL11.GL_COLOR_ARRAY, false);
        state.setClientStateEnabled(GL11.GL_TEXTURE_COORD_ARRAY, true);
        state.setVertex(v2);
        assertEquals(1, v1.refCount());
        assertEquals(1, v2.refCount());

        state.popClientAttrib();
        assertEquals(9, state.arrayBufferBinding());
        assertFalse(state.isClientStateEnabled(GL11.GL_COLOR_ARRAY));
        assertTrue(state.isClientStateEnabled(GL11.GL_TEXTURE_COORD_ARRAY));

        // 弹出保存了 GL_CLIENT_VERTEX_ARRAY_BIT 的栈帧，应释放 v2 并完整还原 v1、c1、绑定与启用位。
        state.popClientAttrib();
        assertEquals(0, state.attribDepth());
        assertEquals(5, state.arrayBufferBinding());
        assertTrue(state.isClientStateEnabled(GL11.GL_VERTEX_ARRAY));
        assertTrue(state.isClientStateEnabled(GL11.GL_COLOR_ARRAY));
        assertFalse(state.isClientStateEnabled(GL11.GL_TEXTURE_COORD_ARRAY));
        assertEquals(0, v2.refCount());
        assertEquals(1, v1.refCount());
        assertEquals(1, c1.refCount());

        final PointerSnapshotGroup restored = state.capture();
        assertEquals(2, restored.size());
        assertSame(v1, restored.get(0));
        assertSame(c1, restored.get(1));
        restored.release();

        state.setVertex(null);
        state.setColor(null);
    }

    @Test
    void onDeleteBufferClearsMatchingVboSnapshotsInActiveAndStackedFrames() {
        final ClientPointerState state = new ClientPointerState();
        final PointerSnapshot vbo17Vertex = offsetSnapshot(PointerSnapshot.Kind.VERTEX, 0L, 17);
        final PointerSnapshot vbo23Color = offsetSnapshot(PointerSnapshot.Kind.COLOR, 12L, 23);
        final PointerSnapshot memTexCoord = bufferSnapshot(PointerSnapshot.Kind.TEX_COORD, 2);

        state.setArrayBufferBinding(17);
        state.setClientStateEnabled(GL11.GL_VERTEX_ARRAY, true);
        state.setClientStateEnabled(GL11.GL_COLOR_ARRAY, true);
        state.setClientStateEnabled(GL11.GL_TEXTURE_COORD_ARRAY, true);
        state.setVertex(vbo17Vertex);
        state.setColor(vbo23Color);
        state.setTexCoord(memTexCoord);

        state.pushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        assertEquals(2, vbo17Vertex.refCount());

        // 栈顶再换一个指向同一 VBO 17 的法线快照
        final PointerSnapshot vbo17Normal = offsetSnapshot(PointerSnapshot.Kind.NORMAL, 24L, 17);
        state.setClientStateEnabled(GL11.GL_NORMAL_ARRAY, true);
        state.setNormal(vbo17Normal);

        state.onDeleteBuffer(17);

        assertEquals(0, state.arrayBufferBinding());
        assertEquals(0, vbo17Vertex.refCount());
        assertEquals(0, vbo17Normal.refCount());
        assertEquals(2, vbo23Color.refCount());
        assertEquals(2, memTexCoord.refCount());

        final PointerSnapshotGroup activeAfterDelete = state.capture();
        assertEquals(2, activeAfterDelete.size());
        assertSame(vbo23Color, activeAfterDelete.get(0));
        assertSame(memTexCoord, activeAfterDelete.get(1));
        activeAfterDelete.release();

        state.popClientAttrib();
        assertEquals(0, state.arrayBufferBinding());
        final PointerSnapshotGroup poppedAfterDelete = state.capture();
        assertEquals(2, poppedAfterDelete.size());
        assertSame(vbo23Color, poppedAfterDelete.get(0));
        assertSame(memTexCoord, poppedAfterDelete.get(1));
        poppedAfterDelete.release();

        state.setColor(null);
        state.setTexCoord(null);
    }

    @Test
    void interleavedArraysUpdatesEnabledCapsAndRestoresOnPop() {
        final ClientPointerState state = new ClientPointerState();
        final PointerSnapshot discreteVertex = offsetSnapshot(PointerSnapshot.Kind.VERTEX, 0L, 3);
        state.setClientStateEnabled(GL11.GL_VERTEX_ARRAY, true);
        state.setVertex(discreteVertex);

        state.pushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);

        final PointerSnapshot interleaved = bufferSnapshot(PointerSnapshot.Kind.INTERLEAVED, GL11.GL_T2F_V3F);
        state.setInterleaved(interleaved);
        assertTrue(state.isClientStateEnabled(GL11.GL_VERTEX_ARRAY));
        assertTrue(state.isClientStateEnabled(GL11.GL_TEXTURE_COORD_ARRAY));
        assertFalse(state.isClientStateEnabled(GL11.GL_COLOR_ARRAY));

        final PointerSnapshotGroup interleavedGroup = state.capture();
        assertEquals(1, interleavedGroup.size());
        assertSame(interleaved, interleavedGroup.get(0));
        interleavedGroup.release();

        // 全部关闭后 capture 返回空组
        state.setClientStateEnabled(GL11.GL_VERTEX_ARRAY, false);
        state.setClientStateEnabled(GL11.GL_TEXTURE_COORD_ARRAY, false);
        final PointerSnapshotGroup disabledGroup = state.capture();
        assertEquals(0, disabledGroup.size());
        disabledGroup.release();

        state.popClientAttrib();
        assertEquals(0, interleaved.refCount());
        assertTrue(state.isClientStateEnabled(GL11.GL_VERTEX_ARRAY));
        assertFalse(state.isClientStateEnabled(GL11.GL_TEXTURE_COORD_ARRAY));
        final PointerSnapshotGroup restored = state.capture();
        assertEquals(1, restored.size());
        assertSame(discreteVertex, restored.get(0));
        restored.release();

        state.setVertex(null);
    }

}
