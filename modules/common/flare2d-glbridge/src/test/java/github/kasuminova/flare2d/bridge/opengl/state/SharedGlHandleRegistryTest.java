package github.kasuminova.flare2d.bridge.opengl.state;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SharedGlHandleRegistryTest {

    @Test
    void tracksFastAndOverflowTextureAndProgramHandlesAcrossLifecycle() {
        final SharedGlHandleRegistry registry = new SharedGlHandleRegistry();

        assertFalse(registry.isTextureLive(0));
        assertFalse(registry.isTextureLive(-1));
        assertFalse(registry.isProgramLive(0));

        // 快速位图区与溢出区句柄均能正确登记、查询与移除。
        registry.addTexture(42);
        registry.addTexture(70000);
        registry.addProgram(7);
        registry.addProgram(80000);

        assertTrue(registry.isTextureLive(42));
        assertTrue(registry.isTextureLive(70000));
        assertTrue(registry.isProgramLive(7));
        assertTrue(registry.isProgramLive(80000));
        assertFalse(registry.wasTextureDeleted(42));
        assertFalse(registry.wasProgramDeleted(7));

        registry.removeTexture(42);
        registry.removeTexture(70000);
        registry.removeProgram(7);
        registry.removeProgram(80000);

        assertFalse(registry.isTextureLive(42));
        assertFalse(registry.isTextureLive(70000));
        assertTrue(registry.wasTextureDeleted(42));
        assertTrue(registry.wasTextureDeleted(70000));
        assertFalse(registry.isProgramLive(7));
        assertFalse(registry.isProgramLive(80000));
        assertTrue(registry.wasProgramDeleted(7));
        assertTrue(registry.wasProgramDeleted(80000));

        // 同 ID 再次创建后清除已删除标记。
        registry.addTexture(42);
        assertTrue(registry.isTextureLive(42));
        assertFalse(registry.wasTextureDeleted(42));

        // 缺失缓存按 aux 纪元隔离，纪元推进后自动失效。
        registry.markTextureAbsent(99, 1L);
        assertTrue(registry.isTextureKnownAbsent(99, 1L));
        assertFalse(registry.isTextureKnownAbsent(99, 2L));
        registry.markTextureAbsent(100, 2L);
        assertFalse(registry.isTextureKnownAbsent(99, 2L));
        assertTrue(registry.isTextureKnownAbsent(100, 2L));

        // 上下文重建清空全部登记表。
        registry.markAuxActivity();
        assertTrue(registry.hasAuxActivityObserved());
        registry.clear();
        assertFalse(registry.isTextureLive(42));
        assertFalse(registry.wasTextureDeleted(70000));
        assertFalse(registry.isTextureKnownAbsent(100, 2L));
        assertFalse(registry.hasAuxActivityObserved());
    }

    @Test
    void publishesHandlesRegisteredOnAuxThreadToMainThread() throws Exception {
        final SharedGlHandleRegistry registry = new SharedGlHandleRegistry();
        final CountDownLatch done = new CountDownLatch(1);

        final Thread aux = new Thread(() -> {
            for (int id = 1; id <= 256; id++) {
                registry.addTexture(id);
            }
            registry.addTexture(90001);
            registry.addProgram(15);
            registry.markAuxActivity();
            done.countDown();
        }, "aux-handle-writer");
        aux.start();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        aux.join(5_000L);

        assertTrue(registry.hasAuxActivityObserved());
        for (int id = 1; id <= 256; id++) {
            assertTrue(registry.isTextureLive(id));
        }
        assertTrue(registry.isTextureLive(90001));
        assertTrue(registry.isProgramLive(15));
    }

    @Test
    void repeatedHandleRegistrationAndRemovalKeepBitsetAccurate() {
        final SharedGlHandleRegistry registry = new SharedGlHandleRegistry();
        for (int round = 0; round < 4; round++) {
            for (int id = 1; id <= 2048; id++) {
                registry.addTexture(id);
                registry.addTexture(id);
            }
        }
        for (int id = 1; id <= 2048; id++) {
            assertTrue(registry.isTextureLive(id));
            assertFalse(registry.wasTextureDeleted(id));
        }
        registry.removeTexture(100);
        registry.removeTexture(100);
        assertFalse(registry.isTextureLive(100));
        assertTrue(registry.wasTextureDeleted(100));
        assertTrue(registry.isTextureLive(101));
        registry.addTexture(100);
        assertTrue(registry.isTextureLive(100));
        assertFalse(registry.wasTextureDeleted(100));
    }

}
