package github.kasuminova.ssoptimizer.common.font;

import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.runtime.NativeRuntime;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public final class NativeFontRasterizer {

    private static final Logger LOGGER = Logger.getLogger(NativeFontRasterizer.class);

    private static volatile boolean availabilityChecked = false;
    private static volatile boolean available           = false;

    private NativeFontRasterizer() {
    }

    public static RasterizerMode requestedMode() {
        return "native".equals(SsoConfig.getString(SsoConfigSchema.FONT_RASTERIZER))
                ? RasterizerMode.NATIVE
                : RasterizerMode.AUTO;
    }

    public static boolean isAvailable() {
        if (availabilityChecked) {
            return available;
        }

        synchronized (NativeFontRasterizer.class) {
            if (availabilityChecked) {
                return available;
            }

            boolean resolved = false;
            try {
                if (NativeRuntime.loadModule("font")) {
                    resolved = nativeIsAvailable();
                }
            } catch (UnsatisfiedLinkError | NoClassDefFoundError | SecurityException e) {
                LOGGER.warn("[SSOptimizer] Native font rasterizer load probe failed: " + e.getMessage());
                resolved = false;
            }

            available = resolved;
            availabilityChecked = true;
            return available;
        }
    }

    public static String describeSettings(final boolean antiAlias) {
        final HintMode hintMode = resolvedHintMode(antiAlias);
        final boolean forceAutoHint = resolvedForceAutoHint(antiAlias, hintMode);
        return "hint=" + hintMode.configValue()
                + ", forceAutoHint=" + forceAutoHint
                + ", antialias=" + antiAlias
                + ", embeddedBitmaps=false";
    }

    public static long createFace(final @Nullable Path sourcePath,
                                  final float pixelSize,
                                  final boolean antiAlias) {
        return createFace(sourcePath, 0, 0, 0, pixelSize, antiAlias, 1.0f, 0.0f, null);
    }

    public static long createFace(final @Nullable Path sourcePath,
                                  final int faceIndex,
                                  final float pixelSize,
                                  final boolean antiAlias,
                                  final float gamma,
                                  final float emboldenPx) {
        return createFace(sourcePath, faceIndex, 0, 0, pixelSize, antiAlias, gamma, emboldenPx, null);
    }

    public static long createFace(final @Nullable Path sourcePath,
                                  final int faceIndex,
                                  final int namedInstanceIndex,
                                  final int weightOverride,
                                  final float pixelSize,
                                  final boolean antiAlias,
                                  final float gamma,
                                  final float emboldenPx,
                                  final @Nullable String hintingOverride) {
        if (sourcePath == null || !isAvailable() || !Float.isFinite(pixelSize) || pixelSize <= 0.0f) {
            return 0L;
        }

        try {
            final HintMode hintMode = resolvedHintMode(antiAlias, hintingOverride);
            final boolean forceAutoHint = resolvedForceAutoHint(antiAlias, hintMode);
            final float clampedGamma = Float.isFinite(gamma) ? Math.max(1.0f, Math.min(3.0f, gamma)) : 1.0f;
            final float clampedEmbolden = Float.isFinite(emboldenPx)
                    ? Math.max(0.0f, Math.min(2.0f, emboldenPx))
                    : 0.0f;
            final int clampedWeight = weightOverride > 0 ? Math.max(100, Math.min(1000, weightOverride)) : 0;
            return nativeCreateFace(
                    sourcePath.toAbsolutePath().normalize().toString(),
                    Math.max(0, faceIndex),
                    Math.max(0, namedInstanceIndex),
                    clampedWeight,
                    pixelSize,
                    hintMode.nativeCode(),
                    forceAutoHint,
                    antiAlias,
                    false,
                    clampedGamma,
                    clampedEmbolden
            );
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Native font rasterizer createFace failed: " + e.getMessage());
            markUnavailable();
            return 0L;
        }
    }

    public static @Nullable NativeGlyphBitmap rasterizeGlyph(final long faceHandle,
                                                             final int codePoint,
                                                             final int baseline) {
        if (faceHandle == 0L || !isAvailable()) {
            return null;
        }

        try {
            return nativeRasterizeGlyph(faceHandle, codePoint, baseline);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Native font rasterizer rasterizeGlyph failed: " + e.getMessage());
            markUnavailable();
            return null;
        }
    }

    public static @Nullable NativeGlyphBitmap rasterizeGlyphStroked(final long faceHandle,
                                                                    final int codePoint,
                                                                    final int baseline,
                                                                    final float strokeWidthPx) {
        if (faceHandle == 0L || !isAvailable()) {
            return null;
        }

        try {
            return nativeRasterizeGlyphStroked(faceHandle, codePoint, baseline, strokeWidthPx);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Native font rasterizer rasterizeGlyphStroked failed: " + e.getMessage());
            markUnavailable();
            return null;
        }
    }

    public static @Nullable NativeGlyphBitmap @Nullable [] rasterizeGlyphs(final long faceHandle,
                                                                           final int @Nullable [] codePoints,
                                                                           final int baseline,
                                                                           final float strokeWidthPx) {
        if (faceHandle == 0L || codePoints == null || !isAvailable()) {
            return null;
        }

        try {
            return nativeRasterizeGlyphs(faceHandle, codePoints, baseline, strokeWidthPx);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Native font rasterizer rasterizeGlyphs failed: " + e.getMessage());
            markUnavailable();
            return null;
        }
    }

    public static @Nullable NativeGlyphMetrics measureGlyph(final long faceHandle,
                                                            final int codePoint,
                                                            final int baseline) {
        if (faceHandle == 0L || !isAvailable()) {
            return null;
        }
        try {
            final int[] raw = nativeMeasureGlyph(faceHandle, codePoint, baseline);
            if (raw == null || raw.length < 5) {
                return null;
            }
            return new NativeGlyphMetrics(raw[0], raw[1], raw[2], raw[3], raw[4]);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Native font rasterizer measureGlyph failed: " + e.getMessage());
            markUnavailable();
            return null;
        }
    }

    public static int getKerning(final long faceHandle,
                                 final int leftCodePoint,
                                 final int rightCodePoint) {
        if (faceHandle == 0L || leftCodePoint <= 0 || rightCodePoint <= 0 || !isAvailable()) {
            return 0;
        }
        try {
            return nativeGetKerning(faceHandle, leftCodePoint, rightCodePoint);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Native font rasterizer getKerning failed: " + e.getMessage());
            markUnavailable();
            return 0;
        }
    }

    public static List<NativeFontFaceInfo> inspectFontFaces(final @Nullable Path sourcePath) {
        if (sourcePath == null || !isAvailable()) {
            return List.of();
        }
        try {
            final @Nullable NativeFontFaceInfo[] faces = nativeInspectFontFaces(
                    sourcePath.toAbsolutePath().normalize().toString());
            if (faces == null || faces.length == 0) {
                return List.of();
            }
            final List<NativeFontFaceInfo> valid = new ArrayList<>(faces.length);
            for (final NativeFontFaceInfo face : faces) {
                if (face != null) {
                    valid.add(face);
                }
            }
            return List.copyOf(valid);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Native font rasterizer inspectFontFaces failed: " + e.getMessage());
            return List.of();
        }
    }

    public static boolean hasGlyph(final long faceHandle,
                                   final int codePoint) {
        if (faceHandle == 0L || codePoint == 0 || !isAvailable()) {
            return false;
        }

        try {
            return nativeHasGlyph(faceHandle, codePoint);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Native font rasterizer hasGlyph failed: " + e.getMessage());
            markUnavailable();
            return false;
        }
    }

    public static void destroyFace(final long faceHandle) {
        if (faceHandle == 0L || !isAvailable()) {
            return;
        }

        try {
            nativeDestroyFace(faceHandle);
        } catch (UnsatisfiedLinkError | RuntimeException e) {
            LOGGER.warn("[SSOptimizer] Native font rasterizer destroyFace failed: " + e.getMessage());
            markUnavailable();
        }
    }

    private static void markUnavailable() {
        available = false;
        availabilityChecked = true;
    }

    private static HintMode resolvedHintMode(final boolean antiAlias) {
        return resolvedHintMode(antiAlias, null);
    }

    private static HintMode resolvedHintMode(final boolean antiAlias, final @Nullable String hintingOverride) {
        final String raw = (hintingOverride != null && !hintingOverride.isBlank())
                ? hintingOverride
                : SsoConfig.getString(SsoConfigSchema.FONT_HINTING);
        return switch (raw) {
            case "light" -> HintMode.LIGHT;
            case "normal" -> HintMode.NORMAL;
            case "mono" -> HintMode.MONO;
            case "none" -> HintMode.NONE;
            default -> {
                if (!antiAlias) {
                    yield HintMode.MONO;
                }
                yield HintMode.LIGHT;
            }
        };
    }

    private static boolean resolvedForceAutoHint(final boolean antiAlias,
                                                 final HintMode hintMode) {
        return antiAlias && (hintMode == HintMode.LIGHT || hintMode == HintMode.NORMAL);
    }

    private static native boolean nativeIsAvailable();

    private static native long nativeCreateFace(String fontPath,
                                                int faceIndex,
                                                int namedInstanceIndex,
                                                int weightOverride,
                                                float pixelSize,
                                                int hintMode,
                                                boolean forceAutoHint,
                                                boolean antiAlias,
                                                boolean embeddedBitmaps,
                                                float gamma,
                                                float emboldenPx);

    private static native @Nullable NativeGlyphBitmap nativeRasterizeGlyph(long faceHandle,
                                                                           int codePoint,
                                                                           int baseline);

    private static native @Nullable NativeGlyphBitmap nativeRasterizeGlyphStroked(long faceHandle,
                                                                                  int codePoint,
                                                                                  int baseline,
                                                                                  float strokeWidthPx);

    private static native @Nullable NativeGlyphBitmap @Nullable [] nativeRasterizeGlyphs(long faceHandle,
                                                                                         int[] codePoints,
                                                                                         int baseline,
                                                                                         float strokeWidthPx);

    private static native int @Nullable [] nativeMeasureGlyph(long faceHandle,
                                                              int codePoint,
                                                              int baseline);

    private static native int nativeGetKerning(long faceHandle,
                                               int leftCodePoint,
                                               int rightCodePoint);

    private static native @Nullable NativeFontFaceInfo @Nullable [] nativeInspectFontFaces(String fontPath);

    private static native boolean nativeHasGlyph(long faceHandle,
                                                 int codePoint);

    private static native void nativeDestroyFace(long faceHandle);

    public enum RasterizerMode {
        AUTO,
        NATIVE
    }

    private enum HintMode {

        LIGHT(1, "light"),
        NORMAL(2, "normal"),
        MONO(3, "mono"),
        NONE(4, "none");

        private final int    nativeCode;
        private final String configValue;

        HintMode(final int nativeCode,
                 final String configValue) {
            this.nativeCode = nativeCode;
            this.configValue = configValue;
        }

        int nativeCode() {
            return nativeCode;
        }

        String configValue() {
            return configValue;
        }

    }

}
