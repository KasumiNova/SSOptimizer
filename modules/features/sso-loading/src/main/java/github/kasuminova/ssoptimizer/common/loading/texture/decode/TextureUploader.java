package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.CompressedTextureCache;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.NativeTextureCompressor;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.SsobcContainer;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionEligibility;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionScheduler;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureSourceFingerprint;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureBinding;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResidency;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResourceLoader;
import com.fs.graphics.TextureLoader;
import github.kasuminova.flare2d.bridge.opengl.mirror.GL11;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.apache.log4j.Logger;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.List;

/**
 * 纹理的 GL 上传、压缩纹理上传与压缩调度、mipmap 判定和显存估算。不持有驻留状态，纹理 ID 经 TextureResidency 读写。
 */
public final class TextureUploader {
    private static final Logger LOGGER = Logger.getLogger(TextureUploader.class);
    private static final int TARGET_2D = 3553;
    private static final int INTERNAL_FORMAT_RGBA = 6408;
    private static final int FORMAT_RGB = 6407;
    private static final int FORMAT_RGBA = 6408;
    private static final int FILTER_LINEAR_MIPMAP_LINEAR = 9987;
    private static final int GENERATE_MIPMAP = 33169;
    private static final int TYPE_UNSIGNED_BYTE = 5121;

    private TextureUploader() {
    }

    public static TextureCompressionSupport.Format uploadConverted(
            final com.fs.graphics.TextureObject texture,
            final int target,
            final String resourcePath,
            final String sourceHash,
            final DecodedTextureData cached) {
        final TexturePixelConversionResult result = cached.conversionResult();
        final int textureId = allocateOrReadTextureId(texture);

        bindTexture(target, textureId);
        final boolean generateMipmaps = shouldGenerateMipmaps(resourcePath, cached.imageWidth(), cached.imageHeight());

        final SsobcContainer compressed = TextureCompressionEligibility.resolveCompressedUpload(
                resourcePath,
                result.textureWidth(),
                result.textureHeight(),
                result.alphaKind(),
                TextureCompressionSupport.preferredFormat(),
                TextureCompressionSupport.isS3tcAvailable(),
                sourceHash,
                generateMipmaps,
                CompressedTextureCache::load);
        if (compressed != null) {
            uploadCompressedLevels(target, resourcePath, generateMipmaps, compressed);
            return compressed.format();
        }

        if (TextureCompressionSupport.isEagerMode()) {
            final SsobcContainer eagerCompressed = compressSynchronously(
                    resourcePath, sourceHash, generateMipmaps, cached, result);
            if (eagerCompressed != null) {
                uploadCompressedLevels(target, resourcePath, generateMipmaps, eagerCompressed);
                return eagerCompressed.format();
            }
        }

        if (generateMipmaps) {
            texParameteri(target, 10241, FILTER_LINEAR_MIPMAP_LINEAR);
            texParameteri(target, 10240, TextureBinding.magFilterForResourcePath(resourcePath));
            texParameteri(target, GENERATE_MIPMAP, 1);
        } else {
            texParameteri(target, 10241, TextureBinding.minFilterForResourcePath(resourcePath));
            texParameteri(target, 10240, TextureBinding.magFilterForResourcePath(resourcePath));
            texParameteri(target, GENERATE_MIPMAP, 0);
        }

        final int format = cached.hasAlpha() ? FORMAT_RGBA : FORMAT_RGB;
        final ByteBuffer pixelBuffer = result.buffer();
        final long requiredBytes = (long) result.textureWidth() * (long) result.textureHeight()
                * (cached.hasAlpha() ? 4L : 3L);
        if (pixelBuffer == null || (long) pixelBuffer.remaining() < requiredBytes) {
            final String message = "[SSOptimizer] TextureUploader 像素缓冲区尺寸不匹配: path=" + resourcePath
                    + ", sourceHash=" + sourceHash
                    + ", image=" + cached.imageWidth() + 'x' + cached.imageHeight()
                    + ", texture=" + result.textureWidth() + 'x' + result.textureHeight()
                    + ", hasAlpha=" + cached.hasAlpha()
                    + ", requiredBytes=" + requiredBytes
                    + ", remaining=" + (pixelBuffer == null ? -1 : pixelBuffer.remaining())
                    + ", position=" + (pixelBuffer == null ? -1 : pixelBuffer.position())
                    + ", limit=" + (pixelBuffer == null ? -1 : pixelBuffer.limit())
                    + ", capacity=" + (pixelBuffer == null ? -1 : pixelBuffer.capacity());
            LOGGER.error(message);
            throw new IllegalArgumentException(message);
        }
        TextureUploadHelper.glTexImage2D(target, 0, INTERNAL_FORMAT_RGBA,
                result.textureWidth(), result.textureHeight(), 0,
                format, TYPE_UNSIGNED_BYTE, pixelBuffer);

        maybeScheduleCompression(resourcePath, sourceHash, generateMipmaps, result);
        return TextureCompressionSupport.Format.NONE;
    }

    public static TextureCompressionSupport.Format uploadPreloadedCompressed(
            final com.fs.graphics.TextureObject texture,
            final int target,
            final String resourcePath,
            final int imageWidth,
            final int imageHeight,
            final SsobcContainer compressed) {
        final int textureId = allocateOrReadTextureId(texture);
        bindTexture(target, textureId);
        final boolean generateMipmaps = shouldGenerateMipmaps(resourcePath, imageWidth, imageHeight);
        uploadCompressedLevels(target, resourcePath, generateMipmaps, compressed);
        return compressed.format();
    }

    private static int allocateOrReadTextureId(final com.fs.graphics.TextureObject texture) {
        int textureId = TextureResidency.readTextureId(texture, -1);
        if (textureId == -1) {
            try (DirectBufferLease lease = DirectBufferPool.global().borrow(Integer.BYTES)) {
                final IntBuffer ids = lease.buffer().asIntBuffer();
                ids.limit(1);
                GL11.glGenTextures(ids);
                textureId = ids.get(0);
            }
            TextureResidency.setTextureId(texture, textureId);
        }
        return textureId;
    }

    public static void uploadCompressedLevels(final int target,
                                       final String resourcePath,
                                       final boolean generateMipmaps,
                                       final SsobcContainer container) {
        final List<SsobcContainer.Level> levels = container.levels();
        if (levels.isEmpty()) {
            LOGGER.warn("[SSOptimizer] 跳过压缩纹理上传：容器不含任何 mip 层级（" + resourcePath + "）");
            return;
        }
        final boolean mipChainUploaded = generateMipmaps && levels.size() > 1;
        if (generateMipmaps && !mipChainUploaded) {
            LOGGER.warn("[SSOptimizer] 压缩纹理缺少 mip 链（" + resourcePath
                    + "，levels=" + levels.size() + "），min filter 回退 LINEAR");
        }

        final int minFilter = mipChainUploaded
                ? FILTER_LINEAR_MIPMAP_LINEAR
                : TextureBinding.minFilterForResourcePath(resourcePath);
        final int magFilter = TextureBinding.magFilterForResourcePath(resourcePath);
        final byte[] raw = container.raw();
        final int dataRegionOffset = container.dataRegionOffset();
        final int dataLength = raw.length - dataRegionOffset;
        final int internalFormat = container.format().glInternalFormat();
        final int levelCount = levels.size();
        final int[] levelWidths = new int[levelCount];
        final int[] levelHeights = new int[levelCount];
        final int[] levelOffsets = new int[levelCount];
        final int[] levelLengths = new int[levelCount];
        for (int level = 0; level < levelCount; level++) {
            final SsobcContainer.Level entry = levels.get(level);
            levelWidths[level] = entry.width();
            levelHeights[level] = entry.height();
            levelOffsets[level] = entry.dataOffset() - dataRegionOffset;
            levelLengths[level] = entry.dataLength();
        }
        BridgeSupport.enqueueCompressedTextureUpload(
                target,
                resourcePath,
                minFilter,
                magFilter,
                internalFormat,
                levelWidths,
                levelHeights,
                levelOffsets,
                levelLengths,
                raw,
                dataRegionOffset,
                dataLength);
    }

    private static void bindTexture(final int target, final int textureId) {
        GL11.glBindTexture(target, textureId);
    }

    private static void texParameteri(final int target, final int pname, final int param) {
        GL11.glTexParameteri(target, pname, param);
    }

    private static SsobcContainer compressSynchronously(
            final String resourcePath,
            final String sourceHash,
            final boolean generateMipmaps,
            final DecodedTextureData cached,
            final TexturePixelConversionResult result) {
        if (sourceHash == null || sourceHash.isBlank()) {
            return null;
        }
        final TextureCompressionSupport.Format format = TextureCompressionEligibility.selectFormat(
                resourcePath, result.textureWidth(), result.textureHeight(),
                result.alphaKind(), TextureCompressionSupport.preferredFormat());
        if (format == TextureCompressionSupport.Format.NONE) {
            return null;
        }

        final byte[] rgbaPixels = TextureCompressionScheduler.copyAsRgba8(
                result.buffer(), result.textureWidth(), result.textureHeight());
        if (rgbaPixels == null) {
            LOGGER.warn("[SSOptimizer] Texture compression failed at pixel-buffer conversion for " + resourcePath
                    + " (" + result.textureWidth() + 'x' + result.textureHeight()
                    + "); falling back to uncompressed upload");
            return null;
        }
        final int mipLevels = generateMipmaps
                ? SsobcContainer.fullChainLevels(result.textureWidth(), result.textureHeight())
                : 1;
        final byte[] containerBytes;
        try (DirectBufferLease lease = DirectBufferPool.global().borrow(rgbaPixels.length)) {
            final ByteBuffer directPixels = lease.buffer();
            directPixels.put(rgbaPixels);
            directPixels.flip();
            containerBytes = NativeTextureCompressor.compress(format.nativeId(), directPixels,
                    result.textureWidth(), result.textureHeight(), mipLevels,
                    TextureCompressionScheduler.resolveQuality(resourcePath),
                    TextureCompressionEligibility.usesPunchThroughAlpha(format, result.alphaKind()));
        }
        if (containerBytes == null) {
            LOGGER.warn("[SSOptimizer] Synchronous native texture compression failed for " + resourcePath
                    + " (" + result.textureWidth() + 'x' + result.textureHeight()
                    + "); falling back to uncompressed upload");
            return null;
        }

        CompressedTextureCache.store(
                new CompressedTextureCache.Key(sourceHash,
                        result.textureWidth(), result.textureHeight(), generateMipmaps, format,
                        TextureCompressionScheduler.resolveQuality(resourcePath)),
                containerBytes, resourcePath,
                TextureResourceLoader.probeManagedFingerprint(resourcePath, resourcePath));
        return SsobcContainer.parse(containerBytes);
    }

    private static void maybeScheduleCompression(final String resourcePath,
                                                 final String sourceHash,
                                                 final boolean generateMipmaps,
                                                 final TexturePixelConversionResult result) {
        final TextureCompressionSupport.Format format = TextureCompressionEligibility.selectFormat(
                resourcePath,
                result.textureWidth(),
                result.textureHeight(),
                result.alphaKind(),
                TextureCompressionSupport.preferredFormat());
        if (format == TextureCompressionSupport.Format.NONE) {
            return;
        }
        TextureCompressionScheduler.submit(resourcePath, sourceHash,
                result.textureWidth(), result.textureHeight(), generateMipmaps, format,
                TextureCompressionEligibility.usesPunchThroughAlpha(format, result.alphaKind()),
                result.buffer());
    }

    public static void maybeScheduleDeferredPrepass(final String resourcePath,
                                             final String sourceHash,
                                             final TextureResourceLoader.LazyTextureMetadata metadata) {
        final TextureCompressionSupport.Format format = TextureCompressionEligibility.selectFormat(
                resourcePath,
                metadata.textureWidth,
                metadata.textureHeight,
                metadata.alphaKind,
                TextureCompressionSupport.preferredFormat());
        if (format == TextureCompressionSupport.Format.NONE) {
            return;
        }
        final boolean mipmaps = shouldGenerateMipmaps(resourcePath, metadata.imageWidth, metadata.imageHeight);
        TextureCompressionScheduler.submitDeferredPrepass(resourcePath, sourceHash,
                metadata.textureWidth, metadata.textureHeight, mipmaps, format,
                TextureCompressionEligibility.usesPunchThroughAlpha(format, metadata.alphaKind));
    }

    public static void maybeScheduleDeferredPrepass(final String resourcePath,
                                                    final TextureSourceFingerprint sourceFingerprint,
                                                    final TextureResourceLoader.LazyTextureMetadata metadata) {
        if (!TextureCompressionSupport.isEnabled() || metadata == null) {
            return;
        }
        final TextureCompressionSupport.Format preferredFormat = TextureCompressionSupport.preferredFormat();
        final boolean s3tcAvailable = TextureCompressionSupport.isS3tcAvailable();
        final boolean bc1ForOpaque = TextureCompressionSupport.isBc1ForOpaqueEnabled();
        final TextureCompressionSupport.Format estimatedFormat = TextureCompressionEligibility.selectFormat(
                resourcePath,
                metadata.textureWidth,
                metadata.textureHeight,
                metadata.alphaKind,
                preferredFormat,
                s3tcAvailable,
                bc1ForOpaque);
        if (estimatedFormat == TextureCompressionSupport.Format.NONE) {
            return;
        }
        final boolean mipmaps = shouldGenerateMipmaps(resourcePath, metadata.imageWidth, metadata.imageHeight);
        TextureCompressionScheduler.submitDeferredPrepass(
                resourcePath,
                sourceFingerprint,
                metadata.textureWidth,
                metadata.textureHeight,
                mipmaps,
                estimatedFormat,
                preferredFormat,
                s3tcAvailable,
                bc1ForOpaque);
    }

    public static boolean shouldGenerateMipmaps(final String resourcePath,
                                         final int imageWidth,
                                         final int imageHeight) {
        if (TextureBinding.isFontAtlasWithoutMipmaps(resourcePath)) {
            return false;
        }
        if (imageWidth <= 1024 && imageHeight <= 1024) {
            return true;
        }
        return TextureLoader.specialMipmapSet.contains(resourcePath);
    }

    public static long estimateTextureGpuBytes(final String resourcePath,
                                        final int imageWidth,
                                        final int imageHeight,
                                        final int textureWidth,
                                        final int textureHeight,
                                        final TextureCompressionSupport.Format compressionFormat) {
        long total = mipLevelBytes(textureWidth, textureHeight, compressionFormat);
        if (!shouldGenerateMipmaps(resourcePath, imageWidth, imageHeight)) {
            return total;
        }

        int width = textureWidth;
        int height = textureHeight;
        while (width > 1 || height > 1) {
            width = Math.max(1, width / 2);
            height = Math.max(1, height / 2);
            total += mipLevelBytes(width, height, compressionFormat);
        }
        return total;
    }

    private static long mipLevelBytes(final int textureWidth,
                                      final int textureHeight,
                                      final TextureCompressionSupport.Format compressionFormat) {
        return (long) Math.max(1, textureWidth) * (long) Math.max(1, textureHeight)
                * compressionFormat.bitsPerPixel() / 8L;
    }
}
