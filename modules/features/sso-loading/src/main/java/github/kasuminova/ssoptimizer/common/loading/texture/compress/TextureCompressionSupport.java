package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.VramProbe;
import github.kasuminova.ssoptimizer.common.render.RenderThreadExecutorImpl;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * GL 能力查询失败时不缓存结果，后续在持有 GL 上下文的线程上重试。
 */
public final class TextureCompressionSupport {

    private static final Logger LOGGER = Logger.getLogger(TextureCompressionSupport.class);

    private static final String EXT_BPTC = "GL_ARB_texture_compression_bptc";
    private static final String EXT_S3TC = "GL_EXT_texture_compression_s3tc";

    private static volatile @Nullable ProbeResult cachedProbe;

    private static final AtomicBoolean PROBE_FAILURE_LOGGED = new AtomicBoolean(false);

    public enum Format {

        NONE(32, "none", 6408, 0),
        BC1(4, "bc1", 0x83F1, NativeTextureCompressor.FORMAT_BC1),
        BC3(8, "bc3", 0x83F3,
                NativeTextureCompressor.FORMAT_BC3),
        BC7(8, "bc7", 0x8E8C, NativeTextureCompressor.FORMAT_BC7);

        private final int    bitsPerPixel;
        private final String tag;
        private final int    glInternalFormat;
        private final int    nativeId;

        Format(final int bitsPerPixel,
               final String tag,
               final int glInternalFormat,
               final int nativeId) {
            this.bitsPerPixel = bitsPerPixel;
            this.tag = tag;
            this.glInternalFormat = glInternalFormat;
            this.nativeId = nativeId;
        }

        public int bitsPerPixel() {
            return bitsPerPixel;
        }

        public String tag() {
            return tag;
        }

        public int glInternalFormat() {
            return glInternalFormat;
        }

        public int nativeId() {
            return nativeId;
        }

        public static @Nullable Format fromNativeId(final int nativeId) {
            for (final Format format : values()) {
                if (format.nativeId == nativeId && format != NONE) {
                    return format;
                }
            }
            return null;
        }

    }

    private TextureCompressionSupport() {
    }

    public static boolean isBc7Available() {
        return isEnabled() && probeOnce().bptc();
    }

    public static boolean isS3tcAvailable() {
        return isEnabled() && probeOnce().s3tc();
    }

    public static Format preferredFormat() {
        if (!isEnabled()) {
            return Format.NONE;
        }
        final ProbeResult probe = probeOnce();
        return decideFormat(true, SsoConfig.getString(SsoConfigSchema.LOADING_TEX_COMPRESS_FORMAT),
                probe.bptc(), probe.s3tc());
    }

    public static boolean isEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.LOADING_TEX_COMPRESS);
    }

    public static boolean isBc1ForOpaqueEnabled() {
        return SsoConfig.getBoolean(SsoConfigSchema.LOADING_TEX_COMPRESS_BC1_OPAQUE);
    }

    public static boolean isEagerMode() {
        return false;
    }

    static boolean parseMode(final @Nullable String modeProperty) {
        return modeProperty != null && "eager".equals(modeProperty.trim().toLowerCase(Locale.ROOT));
    }

    private static ProbeResult probeOnce() {
        final ProbeResult cached = cachedProbe;
        if (cached != null) {
            return cached;
        }
        synchronized (TextureCompressionSupport.class) {
            final ProbeResult locked = cachedProbe;
            if (locked != null) {
                return locked;
            }
            final ProbeResult result = doProbe();
            if (result == null) {
                if (PROBE_FAILURE_LOGGED.compareAndSet(false, true)) {
                    LOGGER.warn("[SSOptimizer] 纹理压缩能力探测失败（当前线程无 GL 上下文），"
                            + "本次按全不支持处理，将在持上下文线程上重试");
                }
                return new ProbeResult(false, false);
            }
            cachedProbe = result;
            LOGGER.debug("[SSOptimizer] 纹理压缩 GL 能力探测：bc7(bptc)=" + result.bptc()
                    + " bc3/bc1(s3tc)=" + result.s3tc()
                    + " enabled=" + isEnabled()
                    + " preferred=" + preferredFormat());
            final String vram = VramProbe.queryStatus();
            if (vram != null) {
                LOGGER.debug("[SSOptimizer] VRAM 基线: " + vram);
            }
            return result;
        }
    }

    private static @Nullable ProbeResult doProbe() {
        try {
            final GlCapabilitiesProfile caps = RenderThreadExecutorImpl.shared().invokeAndWait(
                    () -> GlBackend.lwjgl3().probeCapabilities());
            if (caps == GlCapabilitiesProfile.UNKNOWN) {
                return null;
            }
            return new ProbeResult(caps.textureCompressionBptc(), caps.textureCompressionS3tc());
        } catch (Throwable t) {
            LOGGER.debug("[SSOptimizer] 纹理压缩能力探测异常: " + t.getMessage());
            return null;
        }
    }

    static ProbeResult parseExtensionSupport(final @Nullable String extensions) {
        if (extensions == null || extensions.isBlank()) {
            return new ProbeResult(false, false);
        }
        final String padded = ' ' + extensions + ' ';
        return new ProbeResult(
                padded.contains(' ' + EXT_BPTC + ' '),
                padded.contains(' ' + EXT_S3TC + ' '));
    }

    static Format decideFormat(final boolean enabled,
                               final @Nullable String formatProperty,
                               final boolean bptcSupported,
                               final boolean s3tcSupported) {
        if (!enabled) {
            return Format.NONE;
        }
        final String mode = formatProperty == null
                ? "auto"
                : formatProperty.trim().toLowerCase(Locale.ROOT);
        return switch (mode) {
            case "bc7" -> bptcSupported ? Format.BC7 : Format.NONE;
            case "bc3" -> s3tcSupported ? Format.BC3 : Format.NONE;
            default -> bptcSupported ? Format.BC7 : (s3tcSupported ? Format.BC3 : Format.NONE);
        };
    }

    record ProbeResult(
            boolean bptc,
            boolean s3tc
    ) {
    }

}
