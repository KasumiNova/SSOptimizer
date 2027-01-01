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
    private static final int VERTEX_BYTES = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    private static final int TRI_BYTES = VERTEX_BYTES * 3;
    private static final int QUAD_BYTES = VERTEX_BYTES * 6;
    private static final ThreadLocal<ShieldScratch> SCRATCH = ThreadLocal.withInitial(ShieldScratch::new);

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
        final ShieldScratch scratch = SCRATCH.get();
        try {
            if (p.innerColor != null) {
                scratch.setFan(arcDeg, p.radius, p.innerAngle, damageMult, p.segmentAlphaMax, p.innerColor,
                        p.segmentAlpha, count, offsetX, offsetY, cosStart, sinStart);
                encodeFan(encoder, scratch, count, innerTexId, maxDrawBytes);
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
                final BlendMode bandBlend = p.renderAdditive ? BlendMode.ADDITIVE : BlendMode.ALPHA;
                scratch.setBand(bandArcRad, p.radius, bandWidth, scale, p.ringAngle, damageMult,
                        p.segmentAlphaMax, p.ringColor, p.segmentAlpha, count, offsetX, offsetY, cosStart, sinStart);
                encodeBand(encoder, scratch, count, bandBlend, bandTexId, maxDrawBytes);
                encoded = true;
            }
        } finally {
            scratch.clearRefs();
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
                                  final ShieldScratch scratch,
                                  final int count,
                                  final int textureId,
                                  final int maxDrawBytes) {
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        final int totalTris = count - 1;
        final int maxTrisPerChunk = Math.max(1, maxDrawBytes / TRI_BYTES);
        for (int pass = 0; pass < 2; pass++) {
            scratch.currentPass = pass;
            int startTri = 0;
            while (startTri < totalTris) {
                final int chunkTris = Math.min(totalTris - startTri, maxTrisPerChunk);
                scratch.blockStart = startTri;
                scratch.chunkCount = chunkTris;
                encoder.drawArrays(pipeline, BlendMode.ADDITIVE, textureId, chunkTris * 3, scratch.fanWriter);
                startTri += chunkTris;
            }
        }
    }

    private static void encodeBand(final CommandEncoder encoder,
                                   final ShieldScratch scratch,
                                   final int count,
                                   final BlendMode blend,
                                   final int textureId,
                                   final int maxDrawBytes) {
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        final int totalQuads = count - 1;
        final int maxQuadsPerChunk = Math.max(1, maxDrawBytes / QUAD_BYTES);
        int startQuad = 0;
        while (startQuad < totalQuads) {
            final int chunkQuads = Math.min(totalQuads - startQuad, maxQuadsPerChunk);
            scratch.blockStart = startQuad;
            scratch.chunkCount = chunkQuads;
            encoder.drawArrays(pipeline, blend, textureId, chunkQuads * 6, scratch.bandWriter);
            startQuad += chunkQuads;
        }
    }

    /** 单线程同步写入复用的护盾网格状态，避免每次 encodeInto 构造 Fan/Band 及捕获 lambda。 */
    private static final class ShieldScratch {
        final CommandEncoder.InstanceWriter fanWriter = this::writeFanChunk;
        final CommandEncoder.InstanceWriter bandWriter = this::writeBandChunk;
        float arc;
        float radius;
        float width;
        float scale;
        float angle;
        float damage;
        float alphaMax;
        int red;
        int green;
        int blue;
        int colorAlpha;
        float[] alpha;
        int totalCount;
        float offsetX;
        float offsetY;
        float cosStart;
        float sinStart;
        int currentPass;
        int blockStart;
        int chunkCount;

        void setFan(final float arc, final float radius, final float angle, final float damage,
                    final float alphaMax, final Color color, final float[] alpha, final int totalCount,
                    final float offsetX, final float offsetY, final float cosStart, final float sinStart) {
            this.arc = arc;
            this.radius = radius;
            this.angle = angle;
            this.damage = damage;
            this.alphaMax = alphaMax;
            this.red = color.getRed();
            this.green = color.getGreen();
            this.blue = color.getBlue();
            this.colorAlpha = color.getAlpha();
            this.alpha = alpha;
            this.totalCount = totalCount;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            this.cosStart = cosStart;
            this.sinStart = sinStart;
        }

        void setBand(final float arc, final float radius, final float width, final float scale, final float angle,
                     final float damage, final float alphaMax, final Color color, final float[] alpha,
                     final int totalCount, final float offsetX, final float offsetY,
                     final float cosStart, final float sinStart) {
            this.arc = arc;
            this.radius = radius;
            this.width = width;
            this.scale = scale;
            this.angle = angle;
            this.damage = damage;
            this.alphaMax = alphaMax;
            this.red = color.getRed();
            this.green = color.getGreen();
            this.blue = color.getBlue();
            this.alpha = alpha;
            this.totalCount = totalCount;
            this.offsetX = offsetX;
            this.offsetY = offsetY;
            this.cosStart = cosStart;
            this.sinStart = sinStart;
        }

        void clearRefs() {
            this.alpha = null;
        }

        private void writeFanChunk(final ByteBuffer dst, final int byteOffset) {
            writeFanPassTriangles(dst, byteOffset, arc, radius, angle, damage, alphaMax,
                    red, green, blue, colorAlpha, alpha, blockStart, chunkCount, totalCount,
                    currentPass, offsetX, offsetY, cosStart, sinStart);
        }

        private void writeBandChunk(final ByteBuffer dst, final int byteOffset) {
            writeBandTriangles(dst, byteOffset, arc, radius, width, scale, angle, damage, alphaMax,
                    red, green, blue, alpha, blockStart, chunkCount, totalCount,
                    offsetX, offsetY, cosStart, sinStart);
        }
    }

    record Fan(float arc, float radius, float angle, float damage, float alphaMax, Color color) {
        void writePassTriangles(final ByteBuffer dst, final int byteOffset, final float[] alpha,
                                final int count, final int pass) {
            writePassTriangles(dst, byteOffset, alpha, 0, count - 1, count, pass, 0.0F, 0.0F, 1.0F, 0.0F);
        }

        void writePassTriangles(final ByteBuffer dst, final int byteOffset, final float[] alpha,
                                final int startTri, final int triCount, final int totalCount, final int pass,
                                final float offsetX, final float offsetY, final float cosStart, final float sinStart) {
            writeFanPassTriangles(dst, byteOffset, arc, radius, angle, damage, alphaMax,
                    color.getRed(), color.getGreen(), color.getBlue(), color.getAlpha(),
                    alpha, startTri, triCount, totalCount, pass, offsetX, offsetY, cosStart, sinStart);
        }
    }

    record Band(float arc, float radius, float width, float scale, float angle,
                float damage, float alphaMax, Color color) {
        void writeTriangles(final ByteBuffer dst, final int byteOffset, final float[] alpha, final int count) {
            writeTriangles(dst, byteOffset, alpha, 0, count - 1, count, 0.0F, 0.0F, 1.0F, 0.0F);
        }

        void writeTriangles(final ByteBuffer dst, final int byteOffset, final float[] alpha,
                            final int startQuad, final int quadCount, final int totalCount,
                            final float offsetX, final float offsetY, final float cosStart, final float sinStart) {
            writeBandTriangles(dst, byteOffset, arc, radius, width, scale, angle, damage, alphaMax,
                    color.getRed(), color.getGreen(), color.getBlue(),
                    alpha, startQuad, quadCount, totalCount, offsetX, offsetY, cosStart, sinStart);
        }
    }

    static void writeFanPassTriangles(final ByteBuffer dst, final int byteOffset,
                                      final float arc, final float radius, final float angle,
                                      final float damage, final float alphaMax,
                                      final int red, final int green, final int blue, final int colorAlpha,
                                      final float[] alpha, final int startTri, final int triCount,
                                      final int totalCount, final int pass,
                                      final float offsetX, final float offsetY,
                                      final float cosStart, final float sinStart) {
        final float delta = (float) Math.toRadians(arc) / (totalCount - 1);
        final float r = radius * 1.07F;
        final float phase = (pass == 0 ? angle : -angle) - (float) Math.toRadians(arc / 2.0F);
        final int centerAbgr = Standard2DPipelines.packAbgr(red, green, blue, 0);

        float prevAngle = startTri * delta;
        float prevLx = r * (float) Math.cos(prevAngle);
        float prevLy = r * (float) Math.sin(prevAngle);
        float prevWx = offsetX + prevLx * cosStart - prevLy * sinStart;
        float prevWy = offsetY + prevLx * sinStart + prevLy * cosStart;
        float prevU = 0.5F + (float) Math.cos(prevAngle + phase) / 2.0F;
        float prevV = 0.5F + (float) Math.sin(prevAngle + phase) / 2.0F;
        int prevAbgr = Standard2DPipelines.packAbgr(red, green, blue,
                ShieldArcGeometry.fanVertexAlpha(startTri, totalCount, arc,
                        damage, alpha[startTri], alphaMax, colorAlpha));

        int p = byteOffset;
        final int endIndex = startTri + triCount;
        for (int k = startTri + 1; k <= endIndex; k++) {
            final float a = k * delta;
            final float lx = r * (float) Math.cos(a);
            final float ly = r * (float) Math.sin(a);
            final float wx = offsetX + lx * cosStart - ly * sinStart;
            final float wy = offsetY + lx * sinStart + ly * cosStart;
            final float u = 0.5F + (float) Math.cos(a + phase) / 2.0F;
            final float v = 0.5F + (float) Math.sin(a + phase) / 2.0F;
            final int abgr = Standard2DPipelines.packAbgr(red, green, blue,
                    ShieldArcGeometry.fanVertexAlpha(k, totalCount, arc,
                            damage, alpha[k], alphaMax, colorAlpha));

            putVertex(dst, p, offsetX, offsetY, 0.5F, 0.5F, centerAbgr);
            p += VERTEX_BYTES;
            putVertex(dst, p, prevWx, prevWy, prevU, prevV, prevAbgr);
            p += VERTEX_BYTES;
            putVertex(dst, p, wx, wy, u, v, abgr);
            p += VERTEX_BYTES;

            prevWx = wx;
            prevWy = wy;
            prevU = u;
            prevV = v;
            prevAbgr = abgr;
        }
    }

    static void writeBandTriangles(final ByteBuffer dst, final int byteOffset,
                                   final float arc, final float radius, final float width,
                                   final float scale, final float angle,
                                   final float damage, final float alphaMax,
                                   final int red, final int green, final int blue,
                                   final float[] alpha, final int startQuad, final int quadCount,
                                   final int totalCount, final float offsetX, final float offsetY,
                                   final float cosStart, final float sinStart) {
        final float delta = arc / (totalCount - 1);

        float prevR = radius + scale * (float) Math.sin(angle * 10.0F + startQuad * delta * 10.0F);
        int prevAbgr = Standard2DPipelines.packAbgr(red, green, blue,
                ShieldArcGeometry.bandAlpha(startQuad, totalCount, arc, damage, alpha[startQuad], alphaMax));
        float prevC = (float) Math.cos(delta * startQuad);
        float prevS = (float) Math.sin(delta * startQuad);
        float prevDx = prevC * cosStart - prevS * sinStart;
        float prevDy = prevC * sinStart + prevS * cosStart;
        float prevRInner = prevR - width;
        float prevOx = offsetX + prevDx * prevR;
        float prevOy = offsetY + prevDy * prevR;
        float prevIx = offsetX + prevDx * prevRInner;
        float prevIy = offsetY + prevDy * prevRInner;

        int p = byteOffset;
        final int endIndex = startQuad + quadCount;
        for (int k = startQuad + 1; k <= endIndex; k++) {
            final float r = radius + scale * (float) Math.sin(angle * 10.0F + k * delta * 10.0F);
            final int abgr = Standard2DPipelines.packAbgr(red, green, blue,
                    ShieldArcGeometry.bandAlpha(k, totalCount, arc, damage, alpha[k], alphaMax));
            final float c = (float) Math.cos(delta * k);
            final float s = (float) Math.sin(delta * k);
            final float dx = c * cosStart - s * sinStart;
            final float dy = c * sinStart + s * cosStart;
            final float rInner = r - width;
            final float ox = offsetX + dx * r;
            final float oy = offsetY + dy * r;
            final float ix = offsetX + dx * rInner;
            final float iy = offsetY + dy * rInner;

            // 保持与原 TRIANGLE_STRIP (O0, I0, O1, I1) 相同的缠绕顺序：(O0, I0, O1) 与 (O1, I0, I1)。
            putVertex(dst, p, prevOx, prevOy, 0.0F, 0.0F, prevAbgr);
            p += VERTEX_BYTES;
            putVertex(dst, p, prevIx, prevIy, 0.0F, 1.0F, prevAbgr);
            p += VERTEX_BYTES;
            putVertex(dst, p, ox, oy, 0.0F, 0.0F, abgr);
            p += VERTEX_BYTES;

            putVertex(dst, p, ox, oy, 0.0F, 0.0F, abgr);
            p += VERTEX_BYTES;
            putVertex(dst, p, prevIx, prevIy, 0.0F, 1.0F, prevAbgr);
            p += VERTEX_BYTES;
            putVertex(dst, p, ix, iy, 0.0F, 1.0F, abgr);
            p += VERTEX_BYTES;

            prevOx = ox;
            prevOy = oy;
            prevIx = ix;
            prevIy = iy;
            prevAbgr = abgr;
        }
    }

    private static void putVertex(final ByteBuffer dst, final int offset,
                                  final float x, final float y, final float u, final float v, final int abgr) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.putInt(offset + 16, abgr);
        dst.putFloat(offset + 20, 0.0F);
    }
}
