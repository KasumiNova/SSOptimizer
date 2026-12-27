package github.kasuminova.ssoptimizer.common.render.shield;

import com.fs.graphics.TextureObject;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import org.apache.log4j.Logger;

import java.awt.Color;
import java.nio.ByteBuffer;

public final class ShieldRenderHelper {
    private static final Logger LOGGER = Logger.getLogger(ShieldRenderHelper.class);
    private static final int VERTEX_BYTES = Standard2DPipelines.POS_UV_COLOR_VERTEX_BYTES;

    private static volatile boolean enabled = SsoConfig.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT);

    static {
        SsoConfig.addChangeListener(cfg -> enabled = cfg.getBoolean(SsoConfigSchema.RENDER_SHIELD_OPT));
        LOGGER.debug("[SSOptimizer] 护盾渲染优化已" + (enabled ? "启用" : "禁用"));
    }

    private ShieldRenderHelper() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static final class Params {
        public float amount;
        public float arc;
        public float radius;
        public int segmentCount;
        public float[] segmentAlpha;
        public float segmentAlphaMax;
        public Color innerColor;
        public Color ringColor;
        public float ringAngle;
        public float innerAngle;
        public float textureScale;
        public boolean renderAdditive;
        public boolean shipFighter;
        public boolean shipFrigate;
        public float offsetX;
        public float offsetY;
        public float facing;
        public float chargeLevel;
        public float chargeDamageMult;
        public float effectBrightness;
        public float effectStrength;
        public float effectSizeMult;
        public float effectRadiusMult;
        public TextureObject innerTexture;
        public TextureObject bandTexture;
    }

    public static void render(final Params p) {
        final float arcDeg = (p.arc + 10.0F) * p.chargeLevel;
        final int count = p.segmentCount;
        if (arcDeg <= 0.0F || count < 2 || p.segmentAlpha == null) {
            return;
        }

        final int innerTexId = p.innerColor != null ? resolveTextureId(p.innerTexture) : 0;
        final int bandTexId = p.ringColor != null ? resolveTextureId(p.bandTexture) : 0;

        final CommandEncoderPool pool = Standard2DPipelines.encoderPool();
        final CommandEncoder encoder = pool.acquire();
        final CommandSegment segment;
        try {
            if (!encodeInto(encoder, p, innerTexId, bandTexId) || encoder.isEmpty()) {
                pool.releaseUnused(encoder);
                return;
            }
            segment = pool.sealToPool(encoder);
        } catch (RuntimeException | Error failure) {
            if (!encoder.isSealed()) {
                pool.releaseUnused(encoder);
            }
            throw failure;
        }

        boolean submitted = false;
        try {
            BridgeSupport.submitCommandSegment(segment);
            submitted = true;
        } finally {
            if (!submitted) {
                segment.release();
            }
        }
    }

    /**
     * 将护盾内层扇面与外环条带直接编码进指定的 {@link CommandEncoder}，供主线程单次提交与并行舰船渲染共用。
     *
     * @return 是否写入了至少一条绘制命令
     */
    public static boolean encodeInto(final CommandEncoder encoder,
                                     final Params p,
                                     final int innerTexId,
                                     final int bandTexId) {
        final float arcDeg = (p.arc + 10.0F) * p.chargeLevel;
        final int count = p.segmentCount;
        if (arcDeg <= 0.0F || count < 2 || p.segmentAlpha == null) {
            return false;
        }

        final float damageMult = p.chargeDamageMult * p.amount;
        final float startDeg = p.facing - arcDeg / 2.0F;
        final double startRad = Math.toRadians(startDeg);
        final float cosStart = (float) Math.cos(startRad);
        final float sinStart = (float) Math.sin(startRad);
        final float offsetX = p.offsetX;
        final float offsetY = p.offsetY;
        final int maxDrawBytes = Standard2DPipelines.maxDrawBytes();
        boolean encoded = false;

        if (p.innerColor != null) {
            final Fan fan = new Fan(arcDeg, p.radius, p.innerAngle, damageMult, p.segmentAlphaMax, p.innerColor);
            encodeFan(encoder, fan, p.segmentAlpha, count, innerTexId, offsetX, offsetY, cosStart, sinStart, maxDrawBytes);
            encoded = true;
        }
        if (p.ringColor != null) {
            float bandWidth = 5.0F;
            if (p.shipFighter) {
                bandWidth = 3.0F;
            }
            if (p.shipFrigate) {
                bandWidth = 4.0F;
            }
            bandWidth = bandWidth + bandWidth * p.effectStrength * p.effectSizeMult * p.effectBrightness;

            final float bandArcRad = ShieldArcGeometry.bandArcRadians(startDeg, arcDeg);
            final float scale = p.textureScale + p.textureScale * p.effectStrength * p.effectRadiusMult * p.effectBrightness;
            final Band band = new Band(bandArcRad, p.radius, bandWidth, scale, p.ringAngle, damageMult,
                    p.segmentAlphaMax, p.ringColor);
            final BlendMode bandBlend = p.renderAdditive ? BlendMode.ADDITIVE : BlendMode.ALPHA;
            encodeBand(encoder, band, p.segmentAlpha, count, bandBlend, bandTexId,
                    offsetX, offsetY, cosStart, sinStart, maxDrawBytes);
            encoded = true;
        }
        return encoded;
    }

    private static int resolveTextureId(final TextureObject tex) {
        if (tex == null) {
            return 0;
        }
        if (tex.getClass() == TextureObject.class) {
            return tex.getTextureId();
        }
        tex.bind();
        return BridgeSupport.currentRecordingTexture2d();
    }

    private static void encodeFan(final CommandEncoder encoder,
                                  final Fan fan,
                                  final float[] alpha,
                                  final int count,
                                  final int textureId,
                                  final float offsetX,
                                  final float offsetY,
                                  final float cosStart,
                                  final float sinStart,
                                  final int maxDrawBytes) {
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangleFan();
        final int maxPerimeterPerChunk = Math.max(2, maxDrawBytes / VERTEX_BYTES - 1);
        for (int pass = 0; pass < 2; pass++) {
            final int currentPass = pass;
            int start = 0;
            while (start < count) {
                final int chunkPerimeter = Math.min(count - start, maxPerimeterPerChunk);
                if (chunkPerimeter < 2) {
                    break;
                }
                final int blockStart = start;
                encoder.drawArrays(pipeline, BlendMode.ADDITIVE, textureId, chunkPerimeter + 1,
                        (dst, byteOffset) -> fan.writePass(dst, byteOffset, alpha, blockStart, chunkPerimeter, count,
                                currentPass, offsetX, offsetY, cosStart, sinStart));
                if (start + chunkPerimeter >= count) {
                    break;
                }
                start += chunkPerimeter - 1;
            }
        }
    }

    private static void encodeBand(final CommandEncoder encoder,
                                   final Band band,
                                   final float[] alpha,
                                   final int count,
                                   final BlendMode blend,
                                   final int textureId,
                                   final float offsetX,
                                   final float offsetY,
                                   final float cosStart,
                                   final float sinStart,
                                   final int maxDrawBytes) {
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangleStrip();
        final int maxPairsPerChunk = Math.max(2, maxDrawBytes / (VERTEX_BYTES * 2));
        int start = 0;
        while (start < count) {
            final int chunkPairs = Math.min(count - start, maxPairsPerChunk);
            if (chunkPairs < 2) {
                break;
            }
            final int blockStart = start;
            encoder.drawArrays(pipeline, blend, textureId, chunkPairs * 2,
                    (dst, byteOffset) -> band.writeStrip(dst, byteOffset, alpha, blockStart, chunkPairs, count,
                            offsetX, offsetY, cosStart, sinStart));
            if (start + chunkPairs >= count) {
                break;
            }
            start += chunkPairs - 1;
        }
    }

    record Fan(float arc, float radius, float angle, float damage, float alphaMax, Color color) {
        void writePass(final ByteBuffer dst, final int byteOffset, final float[] alpha, final int count, final int pass) {
            writePass(dst, byteOffset, alpha, 0, count, count, pass, 0.0F, 0.0F, 1.0F, 0.0F);
        }

        void writePass(final ByteBuffer dst, final int byteOffset, final float[] alpha,
                       final int startIndex, final int perimeterCount, final int totalCount, final int pass,
                       final float offsetX, final float offsetY, final float cosStart, final float sinStart) {
            final float delta = (float) Math.toRadians(arc) / (totalCount - 1);
            final float r = radius * 1.07F;
            final float phase = (pass == 0 ? angle : -angle) - (float) Math.toRadians(arc / 2.0F);
            final int red = color.getRed();
            final int green = color.getGreen();
            final int blue = color.getBlue();
            final int colorAlpha = color.getAlpha();

            int p = byteOffset;
            putVertex(dst, p, offsetX, offsetY, 0.5F, 0.5F, Standard2DPipelines.packAbgr(red, green, blue, 0));
            p += VERTEX_BYTES;

            final int endIndex = startIndex + perimeterCount;
            for (int k = startIndex; k < endIndex; k++) {
                final int vertexAlpha = ShieldArcGeometry.fanVertexAlpha(k, totalCount, arc,
                        damage, alpha[k], alphaMax, colorAlpha);
                final float a = k * delta;
                final float lx = r * (float) Math.cos(a);
                final float ly = r * (float) Math.sin(a);
                final float wx = offsetX + lx * cosStart - ly * sinStart;
                final float wy = offsetY + lx * sinStart + ly * cosStart;
                final float u = 0.5F + (float) Math.cos(a + phase) / 2.0F;
                final float v = 0.5F + (float) Math.sin(a + phase) / 2.0F;
                putVertex(dst, p, wx, wy, u, v, Standard2DPipelines.packAbgr(red, green, blue, vertexAlpha));
                p += VERTEX_BYTES;
            }
        }
    }

    record Band(float arc, float radius, float width, float scale, float angle,
                float damage, float alphaMax, Color color) {
        void writeStrip(final ByteBuffer dst, final int byteOffset, final float[] alpha, final int count) {
            writeStrip(dst, byteOffset, alpha, 0, count, count, 0.0F, 0.0F, 1.0F, 0.0F);
        }

        void writeStrip(final ByteBuffer dst, final int byteOffset, final float[] alpha,
                        final int startIndex, final int pairCount, final int totalCount,
                        final float offsetX, final float offsetY, final float cosStart, final float sinStart) {
            final float delta = arc / (totalCount - 1);
            final int red = color.getRed();
            final int green = color.getGreen();
            final int blue = color.getBlue();

            int p = byteOffset;
            final int endIndex = startIndex + pairCount;
            for (int k = startIndex; k < endIndex; k++) {
                final float r = radius + scale * (float) Math.sin(angle * 10.0F + k * delta * 10.0F);
                final int abgr = Standard2DPipelines.packAbgr(red, green, blue,
                        ShieldArcGeometry.bandAlpha(k, totalCount, arc, damage, alpha[k], alphaMax));
                final float c = (float) Math.cos(delta * k);
                final float s = (float) Math.sin(delta * k);
                final float dx = c * cosStart - s * sinStart;
                final float dy = c * sinStart + s * cosStart;
                final float rInner = r - width;

                putVertex(dst, p, offsetX + dx * r, offsetY + dy * r, 0.0F, 0.0F, abgr);
                p += VERTEX_BYTES;
                putVertex(dst, p, offsetX + dx * rInner, offsetY + dy * rInner, 0.0F, 1.0F, abgr);
                p += VERTEX_BYTES;
            }
        }
    }

    private static void putVertex(final ByteBuffer dst, final int offset,
                                  final float x, final float y, final float u, final float v, final int abgr) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.putInt(offset + 16, abgr);
    }
}
