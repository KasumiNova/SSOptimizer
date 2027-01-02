package github.kasuminova.flare2d.bridge.opengl.batch;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import org.jctools.queues.SpscArrayQueue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VertexStreamGrowthAccountingTest {

    @BeforeEach
    void resetBridgeStatics() {
        BridgeSupport.uninstall();
    }

    @Test
    void growthReturnsReplacedBufferToPool() {
        VertexStreamBufferPool pool = BridgeSupport.vertexStreamBufferPool();
        VertexStream stream = new VertexStream(null);

        encode(stream, 6_000);
        assertEquals(1, pool.pooledBufferCount(),
                "扩容被替换的缓冲必须归还全局池（旧实现 copyOf 丢弃在册缓冲，借出计数永久挂账）");

        BridgeSupport.releaseVertexStreamBuffer(stream.transferBuffer(), null);
        assertEquals(0, pool.droppedBufferCount(), "扩容借还全程不得丢弃，实际 " + pool.droppedBufferCount());
    }

    @Test
    void refillEvictsStaleStackEntries() {
        SpscArrayQueue<byte[]> inbox = new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);
        VertexStream stream = new VertexStream(inbox);
        VertexStreamBufferPool pool = BridgeSupport.vertexStreamBufferPool();

        for (int cycle = 0; cycle < 200; cycle++) {
            List<byte[]> frame = new ArrayList<>(65);
            for (int i = 0; i < 64; i++) {
                frame.add(recordBatch(stream, 15_000));
            }
            frame.add(recordBatch(stream, 30_000));
            for (byte[] data : frame) {
                BridgeSupport.releaseVertexStreamBuffer(data, inbox);
            }
        }

        assertEquals(0, pool.droppedBufferCount(),
                "补货路径不得卡死导致缓冲丢弃，实际丢弃 " + pool.droppedBufferCount());
        assertTrue(pool.pooledBufferCount() <= VertexStreamBufferPool.RETENTION_SLACK + 160,
                "保留量不得超出真实借出水平与余量之和，实际 " + pool.pooledBufferCount());
    }

    @Test
    void growthWithInboxReusesLocalCacheWithoutGlobalAllocations() {
        SpscArrayQueue<byte[]> inbox = new SpscArrayQueue<>(VertexStreamBufferPool.RETURN_INBOX_CAPACITY);
        VertexStream stream = new VertexStream(inbox);
        VertexStreamBufferPool pool = BridgeSupport.vertexStreamBufferPool();

        // 首次扩容创建 4KB -> 8KB，旧 4KB 放回同线程 L1 缓存（不进全局池）
        encode(stream, 6_000);
        assertEquals(0, pool.pooledBufferCount(), "带 inbox 扩容应将旧缓冲放回 L1 本地缓存而非全局池");
        byte[] handed = stream.transferBuffer();
        BridgeSupport.releaseVertexStreamBuffer(handed, inbox);
        int allocAfterWarmup = pool.totalAllocations();

        // 再次录制同等规模批次及申请 4KB 缓冲应直接命中 L1/L2 缓存，不再产生新数组分配或丢弃
        encode(stream, 6_000);
        BridgeSupport.releaseVertexStreamBuffer(stream.transferBuffer(), inbox);
        byte[] reused4k = BridgeSupport.acquireVertexStreamBuffer(4096, inbox);
        BridgeSupport.releaseVertexStreamBufferLocal(reused4k);
        assertEquals(allocAfterWarmup, pool.totalAllocations(),
                "带 inbox 扩容后同线程再次借取应直接复用 L1/L2 缓存");
        assertEquals(0, pool.droppedBufferCount(), "本地扩容回收路径不得触发丢弃");
    }

    private static byte[] recordBatch(VertexStream stream, int bytes) {
        encode(stream, bytes);
        return stream.transferBuffer();
    }

    private static void encode(VertexStream stream, int bytes) {
        final int ops = bytes / 25;
        stream.begin(7);
        for (int i = 0; i < ops; i++) {
            stream.vertex3d(i, i, i);
        }
        stream.end();
    }

}
