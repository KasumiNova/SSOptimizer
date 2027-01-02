package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureCompressionSupport.Format;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureBinding;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.function.Function;

public final class TextureCompressionEligibility {

    static final int    MIN_MAX_DIMENSION      = 64;
    static final long   MIN_RGBA_BYTES         = 16L * 1024;
    static final int    BC1_MIN_MAX_DIMENSION  = 256;
    static final String DEFAULT_EXCLUDED_PATHS = "background,starscape,nebula,illustration,/fx/,/normal/,/material/,/surface/";

    private static final String[] DEFAULT_EXCLUDED_PATH_PATTERNS = TextureCompressionScheduler.splitPatterns(DEFAULT_EXCLUDED_PATHS);
    private static final String[] EXCLUDED_NAME_SUFFIXES         = {"_normal", "_surface", "_material"};

    private TextureCompressionEligibility() {
    }

    public static Format selectFormat(final @Nullable String resourcePath,
                                      final int width,
                                      final int height,
                                      final @Nullable AlphaKind alphaKind,
                                      final @Nullable Format glPreferredFormat) {
        return selectFormat(resourcePath, width, height, alphaKind,
                glPreferredFormat, TextureCompressionSupport.isS3tcAvailable(),
                TextureCompressionSupport.isBc1ForOpaqueEnabled());
    }

    public static Format selectFormat(final @Nullable String resourcePath,
                                      final int width,
                                      final int height,
                                      final @Nullable AlphaKind alphaKind,
                                      final @Nullable Format glPreferredFormat,
                                      final boolean s3tcAvailable,
                                      final boolean bc1ForOpaque) {
        return selectFormat(resourcePath, width, height, alphaKind, glPreferredFormat,
                s3tcAvailable, bc1ForOpaque, DEFAULT_EXCLUDED_PATH_PATTERNS);
    }

    public static boolean isPotentiallyEligible(final @Nullable String resourcePath,
                                                final int width,
                                                final int height) {
        return isPotentiallyEligible(resourcePath, width, height, DEFAULT_EXCLUDED_PATH_PATTERNS);
    }

    static boolean isPotentiallyEligible(final @Nullable String resourcePath,
                                         final int width,
                                         final int height,
                                         final String[] excludedPathPatterns) {
        if (Math.max(width, height) < MIN_MAX_DIMENSION) {
            return false;
        }
        if ((long) width * height * 4L < MIN_RGBA_BYTES) {
            return false;
        }
        final String path = resourcePath == null ? "" : resourcePath;
        if (hasExcludedNameSuffix(path)) {
            return false;
        }
        if (TextureCompressionScheduler.pathMatchesAny(path, excludedPathPatterns)) {
            return false;
        }
        return !TextureBinding.isFontAtlasWithoutMipmaps(path);
    }

    static Format selectFormat(final @Nullable String resourcePath,
                               final int width,
                               final int height,
                               final @Nullable AlphaKind alphaKind,
                               final @Nullable Format glPreferredFormat,
                               final boolean s3tcAvailable,
                               final boolean bc1ForOpaque,
                               final String[] excludedPathPatterns) {
        if (glPreferredFormat == null || glPreferredFormat == Format.NONE) {
            return Format.NONE;
        }
        if (!isPotentiallyEligible(resourcePath, width, height, excludedPathPatterns)) {
            return Format.NONE;
        }

        final int maxDimension = Math.max(width, height);
        final AlphaKind kind = alphaKind == null ? AlphaKind.FULL : alphaKind;
        final boolean bc1Eligible = maxDimension >= BC1_MIN_MAX_DIMENSION && s3tcAvailable;
        if (glPreferredFormat == Format.BC3) {
            if (bc1Eligible && kind != AlphaKind.FULL) {
                return Format.BC1;
            }
            return Format.BC3;
        }
        if (bc1ForOpaque && bc1Eligible && kind == AlphaKind.OPAQUE) {
            return Format.BC1;
        }
        return glPreferredFormat;
    }

    public static boolean usesPunchThroughAlpha(final Format format, final AlphaKind alphaKind) {
        return format == Format.BC1 && alphaKind == AlphaKind.BINARY;
    }

    public static @Nullable SsobcContainer resolveCompressedUpload(final @Nullable String resourcePath,
                                                                   final int textureWidth,
                                                                   final int textureHeight,
                                                                   final @Nullable AlphaKind alphaKind,
                                                                   final @Nullable Format glPreferredFormat,
                                                                   final boolean s3tcAvailable,
                                                                   final @Nullable String sourceHash,
                                                                   final boolean mipmaps,
                                                                   final Function<CompressedTextureCache.Key, @Nullable SsobcContainer> cacheLookup) {
        final Format format = selectFormat(
                resourcePath, textureWidth, textureHeight, alphaKind, glPreferredFormat, s3tcAvailable,
                TextureCompressionSupport.isBc1ForOpaqueEnabled());
        if (format == Format.NONE || sourceHash == null || sourceHash.isBlank()) {
            return null;
        }
        return cacheLookup.apply(
                new CompressedTextureCache.Key(sourceHash, textureWidth, textureHeight, mipmaps, format,
                        TextureCompressionScheduler.resolveQuality(resourcePath)));
    }

    static boolean isPathExcluded(final String resourcePath) {
        return TextureCompressionScheduler.pathMatchesAny(resourcePath, DEFAULT_EXCLUDED_PATH_PATTERNS);
    }

    private static boolean hasExcludedNameSuffix(final String resourcePath) {
        final String normalized = resourcePath.replace('\\', '/');
        final int slash = normalized.lastIndexOf('/');
        final String fileName = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        final int dot = fileName.lastIndexOf('.');
        final String baseName = (dot > 0 ? fileName.substring(0, dot) : fileName).toLowerCase(Locale.ROOT);
        for (final String suffix : EXCLUDED_NAME_SUFFIXES) {
            if (baseName.endsWith(suffix)) {
                return true;
            }
        }
        return false;
    }

}
