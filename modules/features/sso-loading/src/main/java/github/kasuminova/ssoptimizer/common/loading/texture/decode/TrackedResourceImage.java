package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureConversionCache;
import github.kasuminova.ssoptimizer.util.digest.Digests;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public final class TrackedResourceImage extends BufferedImage {
    private static final ColorModel RGB_COLOR_MODEL  = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).getColorModel();
    private static final ColorModel ARGB_COLOR_MODEL = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).getColorModel();

    private final String                       resourcePath;
    private final String                       sourceHash;
    private final byte[]                       sourceBytes;
    private final TextureConversionCache.TextureSourceFingerprint sourceFingerprint;
    private final int                          imageWidth;
    private final int                          imageHeight;
    private final boolean                      hasAlpha;
    private final TextureConversionCache.CachedTextureMetadata cachedMetadata;

    private volatile BufferedImage delegate;

    private TrackedResourceImage(final BufferedImage delegate,
                                 final String resourcePath,
                                 final String sourceHash,
                                 final TextureConversionCache.TextureSourceFingerprint sourceFingerprint) {
        super(delegate.getColorModel(), delegate.getRaster(), delegate.isAlphaPremultiplied(), null);
        this.resourcePath = resourcePath;
        this.sourceHash = sourceHash;
        this.sourceBytes = null;
        this.sourceFingerprint = sourceFingerprint;
        this.imageWidth = delegate.getWidth();
        this.imageHeight = delegate.getHeight();
        this.hasAlpha = delegate.getColorModel().hasAlpha();
        this.cachedMetadata = null;
        this.delegate = delegate;
    }

    private TrackedResourceImage(final String resourcePath,
                                 final String sourceHash,
                                 final byte[] sourceBytes,
                                 final TextureConversionCache.CachedTextureMetadata cachedMetadata,
                                 final TextureConversionCache.TextureSourceFingerprint sourceFingerprint) {
        super(1, 1, cachedMetadata.hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
        this.resourcePath = resourcePath;
        this.sourceHash = sourceHash;
        this.sourceBytes = sourceBytes;
        this.sourceFingerprint = sourceFingerprint;
        this.imageWidth = cachedMetadata.imageWidth();
        this.imageHeight = cachedMetadata.imageHeight();
        this.hasAlpha = cachedMetadata.hasAlpha();
        this.cachedMetadata = cachedMetadata;
    }

    public static BufferedImage wrap(final String resourcePath,
                              final String sourceHash,
                              final BufferedImage image) {
        return wrap(resourcePath, sourceHash, image, null);
    }

    public static BufferedImage wrap(final String resourcePath,
                              final String sourceHash,
                              final BufferedImage image,
                              final TextureConversionCache.TextureSourceFingerprint sourceFingerprint) {
        if (image == null) {
            return null;
        }
        if (!TextureConversionCache.isEnabled()) {
            return image;
        }
        if (image instanceof TrackedResourceImage) {
            return image;
        }

        return new TrackedResourceImage(
                image,
                resourcePath != null ? resourcePath : "",
                sourceHash != null ? sourceHash : "",
                sourceFingerprint
        );
    }

    public static BufferedImage cached(final String resourcePath,
                                final String sourceHash,
                                final byte[] sourceBytes,
                                final TextureConversionCache.CachedTextureMetadata cachedMetadata) {
        return cached(resourcePath, sourceHash, sourceBytes, cachedMetadata, null);
    }

    public static BufferedImage cached(final String resourcePath,
                                final String sourceHash,
                                final byte[] sourceBytes,
                                final TextureConversionCache.CachedTextureMetadata cachedMetadata,
                                final TextureConversionCache.TextureSourceFingerprint sourceFingerprint) {
        if (!TextureConversionCache.isEnabled()) {
            return null;
        }
        return new TrackedResourceImage(
                resourcePath != null ? resourcePath : "",
                sourceHash,
                sourceBytes,
                cachedMetadata,
                sourceFingerprint
        );
    }

    public static String computeSourceHash(final byte[] bytes) {
        return Digests.sha256Hex(bytes);
    }

    public String resourcePath() {
        return resourcePath;
    }

    public String sourceHash() {
        return sourceHash;
    }

    public TextureConversionCache.CachedTextureMetadata cachedMetadata() {
        return cachedMetadata;
    }

    public TextureConversionCache.TextureSourceFingerprint sourceFingerprint() {
        return sourceFingerprint;
    }

    public long sourceByteLength() {
        if (sourceFingerprint != null) {
            return sourceFingerprint.byteLength();
        }
        return sourceBytes != null ? sourceBytes.length : -1L;
    }

    @Override
    public int getWidth() {
        return imageWidth;
    }

    @Override
    public int getHeight() {
        return imageHeight;
    }

    @Override
    public ColorModel getColorModel() {
        if (cachedMetadata != null) {
            return hasAlpha ? ARGB_COLOR_MODEL : RGB_COLOR_MODEL;
        }
        BufferedImage current = delegate;
        if (current != null) {
            return current.getColorModel();
        }
        return hasAlpha ? ARGB_COLOR_MODEL : RGB_COLOR_MODEL;
    }

    @Override
    public int getType() {
        if (cachedMetadata != null) {
            return hasAlpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        }
        BufferedImage current = delegate;
        if (current != null) {
            return current.getType();
        }
        return hasAlpha ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
    }

    @Override
    public boolean isAlphaPremultiplied() {
        if (cachedMetadata != null) {
            return false;
        }
        BufferedImage current = delegate;
        return current != null && current.isAlphaPremultiplied();
    }

    @Override
    public Raster getData() {
        return materialize().getData();
    }

    @Override
    public WritableRaster copyData(final WritableRaster outRaster) {
        return materialize().copyData(outRaster);
    }

    @Override
    public WritableRaster getRaster() {
        return materialize().getRaster();
    }

    @Override
    public int getRGB(final int x, final int y) {
        return materialize().getRGB(x, y);
    }

    @Override
    public int[] getRGB(final int startX,
                        final int startY,
                        final int w,
                        final int h,
                        final int[] rgbArray,
                        final int offset,
                        final int scansize) {
        return materialize().getRGB(startX, startY, w, h, rgbArray, offset, scansize);
    }

    @Override
    public void setRGB(final int x, final int y, final int rgb) {
        materialize().setRGB(x, y, rgb);
    }

    @Override
    public void setRGB(final int startX,
                       final int startY,
                       final int w,
                       final int h,
                       final int[] rgbArray,
                       final int offset,
                       final int scansize) {
        materialize().setRGB(startX, startY, w, h, rgbArray, offset, scansize);
    }

    @Override
    public Graphics getGraphics() {
        return materialize().getGraphics();
    }

    @Override
    public Graphics2D createGraphics() {
        return materialize().createGraphics();
    }

    @Override
    public BufferedImage getSubimage(final int x, final int y, final int w, final int h) {
        return materialize().getSubimage(x, y, w, h);
    }

    @Override
    public void flush() {
        BufferedImage current = delegate;
        if (current != null) {
            current.flush();
        }
        super.flush();
    }

    private BufferedImage materialize() {
        BufferedImage current = delegate;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            current = delegate;
            if (current != null) {
                return current;
            }
            try {
                current = FastResourceImageDecoder.decodeUntracked(loadMaterializationBytes());
            } catch (IOException e) {
                throw new IllegalStateException("Failed to materialize tracked resource image: " + resourcePath, e);
            }
            delegate = current;
            return current;
        }
    }

    private byte[] loadMaterializationBytes() throws IOException {
        if (sourceBytes != null) {
            return sourceBytes;
        }
        if (sourceFingerprint != null) {
            return Files.readAllBytes(Path.of(sourceFingerprint.resolvedSourcePath()));
        }
        throw new IOException("No tracked source bytes available for " + resourcePath);
    }
}