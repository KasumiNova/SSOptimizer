package github.kasuminova.ssoptimizer.common.render;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.flare2d.bridge.opengl.state.TextureDeleteNotifier;
import github.kasuminova.ssoptimizer.api.render.RenderThreadExecutor;
import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import java.util.function.Supplier;

public final class RenderThreadExecutorImpl implements RenderThreadExecutor {

    private static final RenderThreadExecutorImpl INSTANCE = new RenderThreadExecutorImpl();

    private static final CopyOnWriteArrayList<IntPredicate> EXTRA_PENDING_UPGRADE_PREDICATES = new CopyOnWriteArrayList<>();

    private RenderThreadExecutorImpl() {
    }

    public static RenderThreadExecutor shared() {
        return INSTANCE;
    }

    public static void registerPendingUpgradePredicate(final IntPredicate predicate) {
        Objects.requireNonNull(predicate, "predicate");
        EXTRA_PENDING_UPGRADE_PREDICATES.add(predicate);
    }

    @Override
    @Deprecated(forRemoval = true)
    @SuppressWarnings("removal")
    public boolean isRenderThreadEnabled() {
        return BridgeSupport.installedQueue() != null;
    }

    @Override
    public void submit(final Runnable command) {
        Objects.requireNonNull(command, "command");
        if (BridgeSupport.installedQueue() == null) {
            command.run();
            return;
        }
        BridgeSupport.submitWithStateImpact(() -> {
            try {
                command.run();
            } finally {
                if (GlDispatch.isRenderThread()) {
                    GlDispatch.onExternalGlStateChange();
                }
            }
        }, GlDispatch.STATE_IMPACT_ALL);
    }

    @Override
    public <T extends @Nullable Object> T invokeAndWait(final Supplier<T> task) {
        Objects.requireNonNull(task, "task");
        if (BridgeSupport.installedQueue() == null) {
            return task.get();
        }
        try {
            return BridgeSupport.blockingGetResource(() -> {
                try {
                    return task.get();
                } finally {
                    if (GlDispatch.isRenderThread()) {
                        GlDispatch.onExternalGlStateChange();
                    }
                }
            });
        } finally {
            BridgeSupport.invalidateStateDedup();
        }
    }

    @Override
    public void runAndWait(final Runnable task) {
        Objects.requireNonNull(task, "task");
        if (BridgeSupport.installedQueue() == null) {
            task.run();
            return;
        }
        try {
            BridgeSupport.blockingWaitResource(() -> {
                try {
                    task.run();
                } finally {
                    if (GlDispatch.isRenderThread()) {
                        GlDispatch.onExternalGlStateChange();
                    }
                }
            });
        } finally {
            BridgeSupport.invalidateStateDedup();
        }
    }

    @Override
    public AutoCloseable registerTextureDeleteListener(final IntConsumer listener) {
        return TextureDeleteNotifier.register(listener);
    }

    @Override
    public boolean isTexturePendingUpgrade(final int textureId) {
        if (textureId <= 0) {
            return false;
        }
        for (final IntPredicate predicate : EXTRA_PENDING_UPGRADE_PREDICATES) {
            if (predicate.test(textureId)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void deleteTexture(final int textureId) {
        if (textureId <= 0) {
            return;
        }
        BridgeSupport.deleteTextureAsync(textureId);
    }

    @Override
    public float displayPixelScaleFactor() {
        return BridgeSupport.displayPixelScaleFactor();
    }

}
