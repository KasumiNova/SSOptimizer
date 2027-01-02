package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.texture.decode.FastResourceImageDecoder;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.ParallelImagePreloadCoordinator;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.ParallelImagePreloadQueueTracker;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.ParallelImagePreloadWorker;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.StartupFontTexturePreloader;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TexturePreparationRegistry;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;

@Mixin(targets = GameClassNames.PARALLEL_IMAGE_PRELOADER_DOTTED)
public abstract class ParallelImagePreloaderMixin {

    @Shadow(remap = false, aliases = "imageQueue")
    private static List<String> ssoptimizer$imageQueue;

    @Shadow(remap = false, aliases = "imageResults")
    private static Map<String, BufferedImage> ssoptimizer$imageResults;

    @Shadow(remap = false, aliases = "byteQueue")
    private static List<String> ssoptimizer$byteQueue;

    @Shadow(remap = false, aliases = "byteResults")
    private static Map<String, byte[]> ssoptimizer$byteResults;

    @Shadow(remap = false, aliases = "imageSentinel")
    private static BufferedImage ssoptimizer$imageSentinel;

    @Shadow(remap = false, aliases = "byteSentinel")
    private static byte[] ssoptimizer$byteSentinel;

    @Shadow(remap = false)
    private static BufferedImage decodeImage(final String path) throws IOException {
        throw new UnsupportedOperationException("shadow");
    }

    @Shadow(remap = false)
    private static byte[] loadBytes(final String path) throws IOException {
        throw new UnsupportedOperationException("shadow");
    }

    @Unique
    private static void ssoptimizer$ensureWorkerAccessInstalled() {
        ParallelImagePreloadWorker.installAccess(
                ssoptimizer$imageQueue,
                ssoptimizer$imageResults,
                ssoptimizer$byteQueue,
                ssoptimizer$byteResults,
                ssoptimizer$imageSentinel,
                ssoptimizer$byteSentinel,
                ParallelImagePreloaderMixin::decodeImage,
                ParallelImagePreloaderMixin::loadBytes);
        TexturePreparationRegistry.setForegroundClaimer(ParallelImagePreloadWorker::tryClaimAndProcessNow);
    }

    @Overwrite(remap = false)
    public static void start() {
        ssoptimizer$ensureWorkerAccessInstalled();
        StartupFontTexturePreloader.enqueuePendingFontTextures(ParallelImagePreloaderMixin::ssoptimizer$enqueueImageInternal);
        ParallelImagePreloadCoordinator.startWorkers();
    }

    @Overwrite(remap = false)
    public static void shutdown() {
        final long clearedGeneration = TexturePreparationRegistry.advanceGeneration();
        ParallelImagePreloadCoordinator.stopWorkers();
        TexturePreparationRegistry.clearUpTo(clearedGeneration);
        ParallelImagePreloadQueueTracker.clearPendingUpTo(clearedGeneration);
        ssoptimizer$imageResults.clear();
        ssoptimizer$byteResults.clear();
        ssoptimizer$imageQueue.clear();
        ssoptimizer$byteQueue.clear();
    }

    @Overwrite(remap = false)
    public static void enqueueImage(final String path) {
        ssoptimizer$ensureWorkerAccessInstalled();
        ssoptimizer$enqueueImageInternal(path);
    }

    @Unique
    private static void ssoptimizer$enqueueImageInternal(final String path) {
        final long generation = TexturePreparationRegistry.currentGeneration();
        // 在同一队列锁内先登记 PENDING 再入队，防止后台 worker 抢先完成或前台认领扑空。
        final Runnable trackAction = TexturePreparationRegistry.isEnabled()
                ? () -> TexturePreparationRegistry.trackForGeneration(generation, path)
                : null;
        ParallelImagePreloadQueueTracker.enqueueImage(ssoptimizer$imageQueue, path, generation, trackAction);
    }

    @Overwrite(remap = false)
    public static void enqueueBytes(final String path) {
        ParallelImagePreloadQueueTracker.enqueueBytes(ssoptimizer$byteQueue, path);
    }

    @Overwrite(remap = false)
    public static byte @Nullable [] awaitBytes(final String path) {
        return ParallelImagePreloadQueueTracker.awaitBytes(ssoptimizer$byteResults, path, ssoptimizer$byteSentinel);
    }

    @Overwrite(remap = false)
    public static @Nullable BufferedImage awaitImage(final String path) {
        // 仅在驻留准备通道关闭时由原版入口直接认领，避免拦截应由 TexturePreparationRegistry 消费的缓冲。
        if (!TexturePreparationRegistry.isEnabled()) {
            ParallelImagePreloadWorker.tryClaimAndProcessNow(path, TexturePreparationRegistry.currentGeneration());
        }
        return ParallelImagePreloadQueueTracker.awaitImage(ssoptimizer$imageResults, path, ssoptimizer$imageSentinel);
    }

    @Redirect(
            method = "decodeImage",
            at = @At(
                    value = "INVOKE",
                    target = "Ljavax/imageio/ImageIO;read(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"
            ),
            remap = false
    )
    private static @Nullable BufferedImage ssoptimizer$redirectImageRead(final InputStream inputStream,
                                                                         final String path)
            throws IOException {
        return FastResourceImageDecoder.decode(path, inputStream);
    }

}
