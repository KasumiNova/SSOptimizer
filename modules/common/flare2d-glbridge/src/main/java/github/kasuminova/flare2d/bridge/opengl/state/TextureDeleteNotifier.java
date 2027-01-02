package github.kasuminova.flare2d.bridge.opengl.state;

import org.apache.log4j.Logger;

import java.nio.IntBuffer;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

public final class TextureDeleteNotifier {

    private static final Logger LOGGER = Logger.getLogger(TextureDeleteNotifier.class);

    private static final CopyOnWriteArrayList<IntConsumer> LISTENERS = new CopyOnWriteArrayList<>();

    private TextureDeleteNotifier() {
    }

    public static AutoCloseable register(final IntConsumer listener) {
        Objects.requireNonNull(listener, "listener");
        LISTENERS.add(listener);
        final AtomicBoolean closed = new AtomicBoolean(false);
        return () -> {
            if (closed.compareAndSet(false, true)) {
                LISTENERS.remove(listener);
            }
        };
    }

    public static void notifyBeforeDelete(final int textureId) {
        if (textureId <= 0 || LISTENERS.isEmpty()) {
            return;
        }
        for (final IntConsumer listener : LISTENERS) {
            try {
                listener.accept(textureId);
            } catch (RuntimeException | Error failure) {
                LOGGER.warn("[SSOptimizer] 纹理删除前监听器执行失败: textureId=" + textureId, failure);
            }
        }
    }

    public static void notifyBeforeDelete(final IntBuffer textures) {
        if (textures == null || LISTENERS.isEmpty()) {
            return;
        }
        for (int i = textures.position(), limit = textures.limit(); i < limit; i++) {
            notifyBeforeDelete(textures.get(i));
        }
    }

}
