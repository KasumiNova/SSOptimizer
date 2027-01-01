package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.Bounds;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.renderers.FfIndicator;
import com.fs.starfarer.renderers.JitterRenderer;
import com.fs.starfarer.renderers.ShineRenderer;
import com.fs.starfarer.renderers.damage.EmpArcRenderer;
import com.fs.starfarer.renderers.damage.Flicker;
import com.fs.starfarer.renderers.fx.HitGlowEmitter;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendEquation;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.common.render.decal.DecalModernEncoder;
import github.kasuminova.ssoptimizer.common.render.tessellation.ShipMaskMeshCache;
import github.kasuminova.ssoptimizer.common.runtime.ResidentTextureState;
import github.kasuminova.ssoptimizer.mixin.render.accessor.EmpArcRendererAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.FfIndicatorAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.HitGlowEmitterAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.JitterRendererAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShineRendererAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.nio.ByteBuffer;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 战斗实体共享的无副作用世界空间 Flare2D 顶点展开原语。
 * 所有方法均为纯只读，严禁调用任何 {@code Sprite.set*} 或触发纹理上传。
 */
public final class ModernSpriteGeometry {
    private static final int GL_SRC_ALPHA = BlendFactor.SRC_ALPHA.glFactor();
    private static final int GL_ONE = BlendFactor.ONE.glFactor();
    private static final int GL_ONE_MINUS_SRC_ALPHA = BlendFactor.ONE_MINUS_SRC_ALPHA.glFactor();
    private static final int TEX_VERTEX_BYTES = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;
    private static final int SOLID_VERTEX_BYTES = Standard2DPipelines.POS_COLOR_VERTEX_BYTES;
    private static final int TEX_QUAD_BYTES = TEX_VERTEX_BYTES * 4;
    private static final int SOLID_QUAD_BYTES = SOLID_VERTEX_BYTES * 4;

    /**
     * 每线程复用的顶点暂存 byte[]：{@code drawQuads(byte[], ...)} 会在调用线程内立即复制进
     * {@link CommandEncoder} 数据页，因此 ThreadLocal 隔离即可保证并发编码安全。
     */
    private static final ThreadLocal<byte[]> TEX_QUAD_SCRATCH = new ThreadLocal<>();
    private static final ThreadLocal<byte[]> FF_SOLID_SCRATCH = new ThreadLocal<>();
    private static final ThreadLocal<float[]> REGION_UV_SCRATCH = ThreadLocal.withInitial(() -> new float[4]);
    private static final ThreadLocal<float[]> JITTER_OFFSET = ThreadLocal.withInitial(() -> new float[2]);

    private ModernSpriteGeometry() {
    }

    private static byte[] texQuadScratch() {
        byte[] scratch = TEX_QUAD_SCRATCH.get();
        if (scratch == null) {
            scratch = new byte[TEX_QUAD_BYTES];
            TEX_QUAD_SCRATCH.set(scratch);
        }
        return scratch;
    }

    private static byte[] ffSolidScratch(final int bytes) {
        byte[] scratch = FF_SOLID_SCRATCH.get();
        if (scratch == null || scratch.length < bytes) {
            scratch = new byte[bytes];
            FF_SOLID_SCRATCH.set(scratch);
        }
        return scratch;
    }

    public static int peekSpriteTextureId(final Sprite sprite, final long readyTexGen) {
        if (sprite == null) {
            return 0;
        }
        return ((AtlasUvState) sprite).ssoptimizer$peekSpriteTextureId(readyTexGen);
    }

    /** 在主线程预先完成新构造精灵的图集 UV 重映射检查（纯 CPU 查表，不触碰 OpenGL），避免首帧进入工作线程后回退。 */
    public static void prepareAtlasRemap(final Sprite sprite) {
        if (sprite != null) {
            ((AtlasUvState) sprite).ssoptimizer$ensureAtlasRemapped("modernPrepare");
        }
    }

    /** 在主线程预先完成 {@link ShineRenderer} 内部辉光精灵的图集检查。 */
    public static void prepareShineAtlasRemap(final ShineRenderer shine) {
        if (shine != null) {
            prepareAtlasRemap(((ShineRendererAccessor) shine).ssoptimizer$getGlowSprite());
        }
    }

    public static int peekRawTextureId(final TextureObject texture, final long readyTexGen) {
        if (texture == null) {
            return 0;
        }
        if (texture.getClass() != TextureObject.class) {
            return -1;
        }
        if (texture instanceof ResidentTextureState resident) {
            final int id = resident.ssoptimizer$peekResidentTextureId(readyTexGen);
            return id > 0 ? id : -1;
        }
        return -1;
    }

    /** 纯只读获取纹理平均色；非标准纹理或尚未解析时返回 {@code null}，不触发磁盘解码。 */
    public static Color peekAverageColor(final TextureObject texture) {
        if (texture == null || texture.getClass() != TextureObject.class) {
            return null;
        }
        if (texture instanceof ResidentTextureState resident) {
            return resident.ssoptimizer$peekAverageColor();
        }
        return null;
    }

    /** 纯只读获取纹理上半区平均色；非标准纹理或尚未解析时返回 {@code null}，不触发磁盘解码。 */
    public static Color peekUpperHalfColor(final TextureObject texture) {
        if (texture == null || texture.getClass() != TextureObject.class) {
            return null;
        }
        if (texture instanceof ResidentTextureState resident) {
            return resident.ssoptimizer$peekUpperHalfColor();
        }
        return null;
    }

    public static BlendMode resolveBlendMode(final int src, final int dst) {
        if (src == GL_SRC_ALPHA) {
            if (dst == GL_ONE_MINUS_SRC_ALPHA) {
                return BlendMode.ALPHA;
            }
            if (dst == GL_ONE) {
                return BlendMode.ADDITIVE;
            }
        } else if (src == GL_ONE && dst == GL_ONE_MINUS_SRC_ALPHA) {
            return BlendMode.PREMULTIPLIED_ALPHA;
        }
        final int addEq = BlendEquation.ADD.glEquation();
        return new BlendMode(true, src, dst, src, dst, addEq, addEq);
    }

    public static int packColor(final Color color, final float alphaMult) {
        if (color == null) {
            final int a = clampByte(Math.round(255.0f * alphaMult));
            return Standard2DPipelines.packAbgr(255, 255, 255, a);
        }
        final int a = clampByte((int) (color.getAlpha() * alphaMult));
        return Standard2DPipelines.packAbgr(color.getRed(), color.getGreen(), color.getBlue(), a);
    }

    public static int packColorWithAlpha(final Color color, final int alpha) {
        final int clamped = clampByte(alpha);
        if (color == null) {
            return Standard2DPipelines.packAbgr(255, 255, 255, clamped);
        }
        return Standard2DPipelines.packAbgr(color.getRed(), color.getGreen(), color.getBlue(), clamped);
    }

    public static int clampByte(final int v) {
        if (v <= 0) {
            return 0;
        }
        return Math.min(255, v);
    }

    /**
     * 按 {@code Sprite.renderAtCenter(worldX, worldY)} 精确几何语义将单个精灵展开为世界空间四边形。
     * 所有覆盖参数直接通过形参传入，不修改 {@code sprite} 任何字段。
     */
    public static ModernRenderOutcome emitSpriteAtCenter(final CommandEncoder encoder,
                                                         final RenderPipeline pipeline,
                                                         final Sprite sprite,
                                                         final long readyTexGen,
                                                         final float worldX,
                                                         final float worldY,
                                                         final float widthOverride,
                                                         final float heightOverride,
                                                         final float centerXOverride,
                                                         final float centerYOverride,
                                                         final float angleDeg,
                                                         final int abgr,
                                                         final BlendMode blendOverride) {
        if (sprite == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final SpriteUvAccessor acc = (SpriteUvAccessor) sprite;
        if (acc.ssoptimizer$isTexClamp()) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final int texId = peekSpriteTextureId(sprite, readyTexGen);
        if (texId == 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        if (texId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }

        final float w = widthOverride >= 0.0f ? widthOverride : acc.ssoptimizer$getWidth();
        final float h = heightOverride >= 0.0f ? heightOverride : acc.ssoptimizer$getHeight();
        if (w <= 0.0f || h <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float rawCx = centerXOverride != Float.NEGATIVE_INFINITY ? centerXOverride : acc.ssoptimizer$getCenterX();
        final float rawCy = centerYOverride != Float.NEGATIVE_INFINITY ? centerYOverride : acc.ssoptimizer$getCenterY();
        final boolean hasCenter = rawCx != -1.0f && rawCy != -1.0f;
        final float cx = hasCenter ? rawCx : w * 0.5f;
        final float cy = hasCenter ? rawCy : h * 0.5f;

        final float pivotX = worldX + acc.ssoptimizer$getOffsetX();
        final float pivotY = worldY + acc.ssoptimizer$getOffsetY();

        final AtlasUvState uv = (AtlasUvState) sprite;
        final float u0 = uv.ssoptimizer$rawTexX();
        final float v0 = uv.ssoptimizer$rawTexY();
        final float u1 = u0 + uv.ssoptimizer$rawTexWidth();
        final float v1 = v0 + uv.ssoptimizer$rawTexHeight();

        final BlendMode blend = blendOverride != null
                ? blendOverride
                : resolveBlendMode(acc.ssoptimizer$getBlendSrc(), acc.ssoptimizer$getBlendDest());

        emitRotatedQuad(encoder, pipeline, blend, texId,
                pivotX, pivotY, -cx, -cy, w - cx, h - cy, angleDeg,
                u0, v0, u1, v1, abgr, abgr, abgr, abgr);
        return ModernRenderOutcome.ENCODED;
    }

    /**
     * 按 {@code Sprite.renderRegionAtCenter(worldX, worldY, regionX, regionY, regionW, regionH)}
     * 及 {@code SpriteMixin.renderRegion} 精确公式展开区域裁剪精灵，不修改精灵任何状态。
     */
    public static ModernRenderOutcome emitSpriteRegionAtCenter(final CommandEncoder encoder,
                                                               final RenderPipeline pipeline,
                                                               final Sprite sprite,
                                                               final long readyTexGen,
                                                               final float worldX,
                                                               final float worldY,
                                                               final float centerXOverride,
                                                               final float centerYOverride,
                                                               final float angleDeg,
                                                               final float regionX,
                                                               final float regionY,
                                                               final float regionW,
                                                               final float regionH,
                                                               final int abgr,
                                                               final BlendMode blendOverride) {
        if (sprite == null || regionW <= 0.0f || regionH <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final SpriteUvAccessor acc = (SpriteUvAccessor) sprite;
        if (acc.ssoptimizer$isTexClamp()) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final int texId = peekSpriteTextureId(sprite, readyTexGen);
        if (texId == 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        if (texId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final float w = acc.ssoptimizer$getWidth();
        final float h = acc.ssoptimizer$getHeight();
        if (w <= 0.0f || h <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float rawCx = centerXOverride != Float.NEGATIVE_INFINITY ? centerXOverride : acc.ssoptimizer$getCenterX();
        final float rawCy = centerYOverride != Float.NEGATIVE_INFINITY ? centerYOverride : acc.ssoptimizer$getCenterY();
        final boolean hasCenter = rawCx != -1.0f && rawCy != -1.0f;
        final float cx = hasCenter ? rawCx : w * 0.5f;
        final float cy = hasCenter ? rawCy : h * 0.5f;

        final float pivotX = worldX + acc.ssoptimizer$getOffsetX();
        final float pivotY = worldY + acc.ssoptimizer$getOffsetY();
        final float lx0 = regionX * w - cx;
        final float ly0 = regionY * h - cy;
        final float lx1 = (regionX + regionW) * w - cx;
        final float ly1 = (regionY + regionH) * h - cy;

        final AtlasUvState uv = (AtlasUvState) sprite;
        final boolean remapped = uv.ssoptimizer$isAtlasRemapped();
        final float[] uvBounds = computeRegionUvScratch(
                regionX, regionY, regionW, regionH,
                uv.ssoptimizer$rawTexX(), uv.ssoptimizer$rawTexY(),
                uv.ssoptimizer$rawTexWidth(), uv.ssoptimizer$rawTexHeight(),
                remapped,
                remapped ? uv.ssoptimizer$atlasInsetU() : 0.001f,
                remapped ? uv.ssoptimizer$atlasInsetV() : 0.001f);

        final BlendMode blend = blendOverride != null
                ? blendOverride
                : resolveBlendMode(acc.ssoptimizer$getBlendSrc(), acc.ssoptimizer$getBlendDest());
        emitRotatedQuad(encoder, pipeline, blend, texId,
                pivotX, pivotY, lx0, ly0, lx1, ly1, angleDeg,
                uvBounds[0], uvBounds[1], uvBounds[2], uvBounds[3],
                abgr, abgr, abgr, abgr);
        return ModernRenderOutcome.ENCODED;
    }

    /** 计算区域精灵的 UV 矩形 {@code [u0, v0, u1, v1]}，兼容图集重映射与非图集内缩。 */
    public static float[] computeRegionUv(final float regionX,
                                          final float regionY,
                                          final float regionW,
                                          final float regionH,
                                          final float texX,
                                          final float texY,
                                          final float texW,
                                          final float texH,
                                          final boolean atlasRemapped,
                                          final float insetU,
                                          final float insetV) {
        return computeRegionUvScratch(regionX, regionY, regionW, regionH,
                texX, texY, texW, texH, atlasRemapped, insetU, insetV);
    }

    /** 每线程复用 UV 暂存，消除 {@link #emitSpriteRegionAtCenter} 热路径的 {@code new float[4]}。 */
    private static float[] computeRegionUvScratch(final float regionX,
                                                  final float regionY,
                                                  final float regionW,
                                                  final float regionH,
                                                  final float texX,
                                                  final float texY,
                                                  final float texW,
                                                  final float texH,
                                                  final boolean atlasRemapped,
                                                  final float insetU,
                                                  final float insetV) {
        final float[] out = REGION_UV_SCRATCH.get();
        float u0 = regionX * texW + insetU;
        float v0 = regionY * texH + insetV;
        float u1 = (regionX + regionW) * texW - insetU;
        float v1 = (regionY + regionH) * texH - insetV;
        if (atlasRemapped) {
            u0 += texX;
            u1 += texX;
            v0 += texY;
            v1 += texY;
        }
        out[0] = u0;
        out[1] = v0;
        out[2] = u1;
        out[3] = v1;
        return out;
    }

    /**
     * 按 {@code JitterRenderer.render(Sprite, x, y, minRange, maxRange, copies)} 精确语义展开精灵抖动副本。
     * 调用方传入栈上 {@link JitterPrng}；若 {@code resetSeed} 为 true 则按 {@code jitter.seed} 重置序列。
     */
    public static ModernRenderOutcome emitJitteredSprite(final CommandEncoder encoder,
                                                         final RenderPipeline pipeline,
                                                         final JitterRenderer jitter,
                                                         final JitterPrng prng,
                                                         final boolean resetSeed,
                                                         final Sprite sprite,
                                                         final long readyTexGen,
                                                         final float worldX,
                                                         final float worldY,
                                                         final float widthOverride,
                                                         final float heightOverride,
                                                         final float centerXOverride,
                                                         final float centerYOverride,
                                                         final float angleDeg,
                                                         final int abgr,
                                                         final BlendMode blendOverride,
                                                         final float minRange,
                                                         final float maxRange,
                                                         final int copies) {
        if (sprite == null || copies <= 0 || jitter == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final JitterRendererAccessor jAcc = (JitterRendererAccessor) jitter;
        if (resetSeed) {
            prng.setSeed(jAcc.ssoptimizer$getSeed());
        }
        final boolean circular = jAcc.ssoptimizer$isCircular();
        final Vector2f dir = jAcc.ssoptimizer$getJitterDirection();
        final boolean hasDir = dir != null;
        final float dirX = hasDir ? dir.x : 0.0f;
        final float dirY = hasDir ? dir.y : 0.0f;
        final float jitterLength = jAcc.ssoptimizer$getJitterLength();
        final float[] off = JITTER_OFFSET.get();
        boolean encodedAny = false;
        for (int i = 0; i < copies; i++) {
            prng.nextJitterOffset(minRange, maxRange, circular, hasDir, dirX, dirY, jitterLength, off);
            final ModernRenderOutcome out = emitSpriteAtCenter(encoder, pipeline, sprite, readyTexGen,
                    worldX + off[0], worldY + off[1],
                    widthOverride, heightOverride, centerXOverride, centerYOverride,
                    angleDeg, abgr, blendOverride);
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (out == ModernRenderOutcome.ENCODED) {
                encodedAny = true;
            }
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    /**
     * 按静态方法 {@code JitterRenderer.renderWithJitter(Sprite, x, y, range, copies)} 语义展开无状态随机抖动，
     * 使用 {@link ThreadLocalRandom} 替代全局同步的 {@code Math.random()}。
     */
    public static ModernRenderOutcome emitJitteredSpriteStateless(final CommandEncoder encoder,
                                                                  final Sprite sprite,
                                                                  final long readyTexGen,
                                                                  final float worldX,
                                                                  final float worldY,
                                                                  final float widthOverride,
                                                                  final float heightOverride,
                                                                  final float angleDeg,
                                                                  final int abgr,
                                                                  final BlendMode blendOverride,
                                                                  final float range,
                                                                  final int copies) {
        if (sprite == null || copies <= 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        final ThreadLocalRandom rng = ThreadLocalRandom.current();
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        boolean encodedAny = false;
        for (int i = 0; i < copies; i++) {
            final float ox = range != 0.0f ? rng.nextFloat() * range - range * 0.5f : 0.0f;
            final float oy = range != 0.0f ? rng.nextFloat() * range - range * 0.5f : 0.0f;
            final ModernRenderOutcome out = emitSpriteAtCenter(encoder, pipeline, sprite, readyTexGen,
                    worldX + ox, worldY + oy,
                    widthOverride, heightOverride,
                    Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    angleDeg, abgr, blendOverride);
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (out == ModernRenderOutcome.ENCODED) {
                encodedAny = true;
            }
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    /** 展开 {@link HitGlowEmitter#render(Vector2f, float)} 的大小双层受击辉光精灵。 */
    public static ModernRenderOutcome emitHitGlowEmitter(final CommandEncoder encoder,
                                                         final HitGlowEmitter emitter,
                                                         final long readyTexGen,
                                                         final float worldX,
                                                         final float worldY,
                                                         final float alphaMult) {
        if (emitter == null || alphaMult <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final HitGlowEmitterAccessor acc = (HitGlowEmitterAccessor) emitter;
        final Flicker flicker = acc.ssoptimizer$getFlicker();
        if (flicker == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float alpha = flicker.getAlpha() * alphaMult;
        if (alpha <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final Sprite big = acc.ssoptimizer$getGlowSprite();
        final Sprite small = acc.ssoptimizer$getSmallGlowSprite();
        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();
        boolean encoded = false;
        if (big != null) {
            final SpriteUvAccessor bigAcc = (SpriteUvAccessor) big;
            final ModernRenderOutcome out = emitSpriteAtCenter(encoder, pipeline, big, readyTexGen,
                    worldX, worldY, -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    bigAcc.ssoptimizer$getAngle(), packColor(bigAcc.ssoptimizer$getColor(), alpha), null);
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (out == ModernRenderOutcome.ENCODED) {
                encoded = true;
            }
        }
        if (small != null) {
            final SpriteUvAccessor smallAcc = (SpriteUvAccessor) small;
            final ModernRenderOutcome out = emitSpriteAtCenter(encoder, pipeline, small, readyTexGen,
                    worldX, worldY, -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    smallAcc.ssoptimizer$getAngle(), packColor(smallAcc.ssoptimizer$getColor(), alpha), null);
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (out == ModernRenderOutcome.ENCODED) {
                encoded = true;
            }
        }
        return encoded ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    /**
     * 按 {@code Sprite.renderAtCenterWithCornerColors} 精确语义展开带四角颜色与 0.001f UV 内缩的四边形。
     */
    public static ModernRenderOutcome emitSpriteCornerColorsAtCenter(final CommandEncoder encoder,
                                                                     final Sprite sprite,
                                                                     final long readyTexGen,
                                                                     final float worldX,
                                                                     final float worldY,
                                                                     final float width,
                                                                     final float height,
                                                                     final float centerX,
                                                                     final float centerY,
                                                                     final float angleDeg,
                                                                     final int abgrLL,
                                                                     final int abgrUL,
                                                                     final int abgrUR,
                                                                     final int abgrLR) {
        if (sprite == null || width <= 0.0f || height <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final SpriteUvAccessor acc = (SpriteUvAccessor) sprite;
        if (acc.ssoptimizer$isTexClamp()) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final int texId = peekSpriteTextureId(sprite, readyTexGen);
        if (texId == 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        if (texId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final boolean hasCenter = centerX != -1.0f && centerY != -1.0f;
        final float cx = hasCenter ? centerX : width * 0.5f;
        final float cy = hasCenter ? centerY : height * 0.5f;
        final float pivotX = worldX + acc.ssoptimizer$getOffsetX();
        final float pivotY = worldY + acc.ssoptimizer$getOffsetY();

        final AtlasUvState uv = (AtlasUvState) sprite;
        final float inset = 0.001f;
        final float u0;
        final float v0;
        final float u1;
        final float v1;
        if (uv.ssoptimizer$isAtlasRemapped()) {
            final float originU = uv.ssoptimizer$rawTexX();
            final float originV = uv.ssoptimizer$rawTexY();
            u0 = originU + inset;
            v0 = originV + inset;
            u1 = originU + uv.ssoptimizer$rawTexWidth() - inset;
            v1 = originV + uv.ssoptimizer$rawTexHeight() - inset;
        } else {
            u0 = inset;
            v0 = inset;
            u1 = uv.ssoptimizer$rawTexWidth() - inset;
            v1 = uv.ssoptimizer$rawTexHeight() - inset;
        }
        final BlendMode blend = resolveBlendMode(acc.ssoptimizer$getBlendSrc(), acc.ssoptimizer$getBlendDest());
        emitRotatedQuad(encoder, Standard2DPipelines.texturedWorldTriangles(), blend, texId,
                pivotX, pivotY, -cx, -cy, width - cx, height - cy, angleDeg,
                u0, v0, u1, v1, abgrLL, abgrUL, abgrUR, abgrLR);
        return ModernRenderOutcome.ENCODED;
    }

    /** 展开旋转后的纹理四边形（顶点顺序 BL -> TL -> TR -> BR）。 */
    public static void emitRotatedQuad(final CommandEncoder encoder,
                                       final RenderPipeline pipeline,
                                       final BlendMode blend,
                                       final int texId,
                                       final float pivotX,
                                       final float pivotY,
                                       final float lx0,
                                       final float ly0,
                                       final float lx1,
                                       final float ly1,
                                       final float angleDeg,
                                       final float u0,
                                       final float v0,
                                       final float u1,
                                       final float v1,
                                       final int abgrBL,
                                       final int abgrTL,
                                       final int abgrTR,
                                       final int abgrBR) {
        final float x0;
        final float y0;
        final float x1;
        final float y1;
        final float x2;
        final float y2;
        final float x3;
        final float y3;
        if (angleDeg == 0.0f) {
            x0 = pivotX + lx0;
            y0 = pivotY + ly0;
            x1 = pivotX + lx0;
            y1 = pivotY + ly1;
            x2 = pivotX + lx1;
            y2 = pivotY + ly1;
            x3 = pivotX + lx1;
            y3 = pivotY + ly0;
        } else {
            final double rad = Math.toRadians(angleDeg);
            final float cos = (float) Math.cos(rad);
            final float sin = (float) Math.sin(rad);
            x0 = pivotX + lx0 * cos - ly0 * sin;
            y0 = pivotY + lx0 * sin + ly0 * cos;
            x1 = pivotX + lx0 * cos - ly1 * sin;
            y1 = pivotY + lx0 * sin + ly1 * cos;
            x2 = pivotX + lx1 * cos - ly1 * sin;
            y2 = pivotY + lx1 * sin + ly1 * cos;
            x3 = pivotX + lx1 * cos - ly0 * sin;
            y3 = pivotY + lx1 * sin + ly0 * cos;
        }
        final byte[] quad = texQuadScratch();
        Standard2DPipelines.putPosUvColorSlot0(quad, 0, x0, y0, u0, v0, abgrBL);
        Standard2DPipelines.putPosUvColorSlot0(quad, TEX_VERTEX_BYTES, x1, y1, u0, v1, abgrTL);
        Standard2DPipelines.putPosUvColorSlot0(quad, TEX_VERTEX_BYTES * 2, x2, y2, u1, v1, abgrTR);
        Standard2DPipelines.putPosUvColorSlot0(quad, TEX_VERTEX_BYTES * 3, x3, y3, u1, v0, abgrBR);
        encoder.drawQuads(pipeline, blend, texId, quad, 0, TEX_QUAD_BYTES, 1);
    }

    /** 展开 {@link ShineRenderer#render(float, float, float, boolean)} 的两层加色辉光。 */
    public static ModernRenderOutcome emitShine(final CommandEncoder encoder,
                                                final ShineRenderer shine,
                                                final long readyTexGen,
                                                final float worldX,
                                                final float worldY,
                                                final float alphaScale,
                                                final boolean mineNoSprite) {
        if (shine == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final ShineRendererAccessor acc = (ShineRendererAccessor) shine;
        final Sprite glowSprite = acc.ssoptimizer$getGlowSprite();
        final float alpha = alphaScale * acc.ssoptimizer$getAlphaMult();
        if (glowSprite == null || alpha <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float size = acc.ssoptimizer$getSize();
        final float outerDim = mineNoSprite ? size * 2.5f : size * 2.0f;
        final float innerDim = mineNoSprite ? size * 0.85f : acc.ssoptimizer$getCoreSize();
        final float innerAlpha = mineNoSprite ? alpha : alpha * 0.5f;

        final int outerAbgr = packColor(acc.ssoptimizer$getColor(), alpha);
        final int innerAbgr = packColor(Color.WHITE, innerAlpha);

        final ModernRenderOutcome r1 = emitSpriteAtCenter(
                encoder, Standard2DPipelines.texturedWorldTriangles(), glowSprite, readyTexGen,
                worldX, worldY, outerDim, outerDim, outerDim * 0.5f, outerDim * 0.5f,
                0.0f, outerAbgr, BlendMode.ADDITIVE);
        if (r1 == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        final ModernRenderOutcome r2 = emitSpriteAtCenter(
                encoder, Standard2DPipelines.texturedWorldTriangles(), glowSprite, readyTexGen,
                worldX, worldY, innerDim, innerDim, innerDim * 0.5f, innerDim * 0.5f,
                0.0f, innerAbgr, BlendMode.ADDITIVE);
        if (r2 == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        return (r1 == ModernRenderOutcome.ENCODED || r2 == ModernRenderOutcome.ENCODED)
                ? ModernRenderOutcome.ENCODED
                : ModernRenderOutcome.SKIPPED;
    }

    /** 展开 {@link FfIndicator#render(float, float, float)} 的三层纯色轮廓框（菱形、方形或圆环）。 */
    public static ModernRenderOutcome emitFfIndicator(final CommandEncoder encoder,
                                                      final FfIndicator indicator,
                                                      final float worldX,
                                                      final float worldY,
                                                      final float alphaArg,
                                                      final float xOverride) {
        if (indicator == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final FfIndicatorAccessor acc = (FfIndicatorAccessor) indicator;
        final Fader fader = acc.ssoptimizer$getFader();
        final Color color = acc.ssoptimizer$getColor();
        final FfIndicator.Status status = acc.ssoptimizer$getStatus();
        if (fader == null || color == null || status == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float brightness = fader.getBrightness();
        final float effectiveAlpha = alphaArg * brightness * 0.3f * 0.37f;
        if (brightness <= 0.0f || effectiveAlpha <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final int abgr = packColor(color, effectiveAlpha);
        final BlendMode blend = resolveBlendMode(acc.ssoptimizer$getBlendSrcFunc(), acc.ssoptimizer$getBlendDstFunc());
        final float baseX = xOverride >= 0.0f ? xOverride : acc.ssoptimizer$getX();
        final float baseY = acc.ssoptimizer$getY();

        if (status == FfIndicator.Status.FOE) {
            emitFfDiamond(encoder, blend, worldX, worldY, brightness, baseX, baseY, abgr);
            return ModernRenderOutcome.ENCODED;
        }
        if (status == FfIndicator.Status.FRIEND || status == FfIndicator.Status.PLAYER) {
            emitFfSquare(encoder, blend, worldX, worldY, brightness, baseX, baseY, abgr);
            return ModernRenderOutcome.ENCODED;
        }
        if (status == FfIndicator.Status.ALLY || status == FfIndicator.Status.NEUTRAL || status == FfIndicator.Status.TARGET) {
            emitFfCircle(encoder, blend, worldX, worldY, brightness, baseX, baseY, abgr);
            return ModernRenderOutcome.ENCODED;
        }
        return ModernRenderOutcome.SKIPPED;
    }

    private static void emitFfDiamond(final CommandEncoder encoder,
                                      final BlendMode blend,
                                      final float wx, final float wy, final float scale,
                                      final float baseX, final float baseY, final int abgr) {
        // 3 个嵌套菱形环，每环 4 段（12 个四边形）；写入线程本地 byte[] 后直接提交，无 lambda 与 float[] 分配。
        final byte[] scratch = ffSolidScratch(12 * SOLID_QUAD_BYTES);
        int p = 0;
        for (int ring = 0; ring < 3; ring++) {
            final float r = (baseX - ring * 0.25f) * 1.3f * scale;
            final float t = (baseY - ring * 0.5f) * 1.414f * scale;
            for (int s = 0; s < 4; s++) {
                final float oxS = oxDiamond(r, s);
                final float oyS = oyDiamond(r, s);
                final float ixS = ixDiamond(r, t, s);
                final float iyS = iyDiamond(r, t, s);
                final float ixN = ixDiamond(r, t, s + 1);
                final float iyN = iyDiamond(r, t, s + 1);
                final float oxN = oxDiamond(r, s + 1);
                final float oyN = oyDiamond(r, s + 1);
                p = writeSolidQuadBytes(scratch, p,
                        wx + oxS, wy + oyS,
                        wx + ixS, wy + iyS,
                        wx + ixN, wy + iyN,
                        wx + oxN, wy + oyN, abgr);
            }
        }
        encoder.drawQuads(Standard2DPipelines.solidWorldTriangles(), blend, 0, scratch, 0, 12 * SOLID_QUAD_BYTES, 12);
    }

    /** 菱形 5 点轮廓的 X 偏移（s=0..3 取顶点 s 与 s+1，顶点 4 与顶点 0 重合）。 */
    private static float oxDiamond(final float r, final int index) {
        final int i = index & 3;
        return i == 0 || i == 2 ? (i == 0 ? -r : r) : 0.0f;
    }

    /** 菱形 5 点轮廓的 Y 偏移。 */
    private static float oyDiamond(final float r, final int index) {
        final int i = index & 3;
        return i == 1 || i == 3 ? (i == 1 ? r : -r) : 0.0f;
    }

    /** 菱形内环 5 点轮廓的 X 偏移：{@code {-r+t, 0, r-t, 0, -r+t}}。 */
    private static float ixDiamond(final float r, final float t, final int index) {
        final int i = index & 3;
        if (i == 0) {
            return -r + t;
        }
        if (i == 2) {
            return r - t;
        }
        return 0.0f;
    }

    /** 菱形内环 5 点轮廓的 Y 偏移：{@code {0, r-t, 0, -r+t, 0}}。 */
    private static float iyDiamond(final float r, final float t, final int index) {
        final int i = index & 3;
        if (i == 1) {
            return r - t;
        }
        if (i == 3) {
            return -r + t;
        }
        return 0.0f;
    }

    private static void emitFfSquare(final CommandEncoder encoder,
                                     final BlendMode blend,
                                     final float wx, final float wy, final float scale,
                                     final float baseX, final float baseY, final int abgr) {
        final byte[] scratch = ffSolidScratch(12 * SOLID_QUAD_BYTES);
        int p = 0;
        for (int ring = 0; ring < 3; ring++) {
            final float half = (baseX - ring * 0.25f) * scale;
            final float t = (baseY - ring * 0.5f) * scale;
            for (int s = 0; s < 4; s++) {
                final float oxS = oxSquare(half, s);
                final float oyS = oySquare(half, s);
                final float ixS = oxSquareInner(half, t, s);
                final float iyS = oySquareInner(half, t, s);
                final float ixN = oxSquareInner(half, t, s + 1);
                final float iyN = oySquareInner(half, t, s + 1);
                final float oxN = oxSquare(half, s + 1);
                final float oyN = oySquare(half, s + 1);
                p = writeSolidQuadBytes(scratch, p,
                        wx + oxS, wy + oyS,
                        wx + ixS, wy + iyS,
                        wx + ixN, wy + iyN,
                        wx + oxN, wy + oyN, abgr);
            }
        }
        encoder.drawQuads(Standard2DPipelines.solidWorldTriangles(), blend, 0, scratch, 0, 12 * SOLID_QUAD_BYTES, 12);
    }

    private static float oxSquare(final float half, final int index) {
        final int i = index & 3;
        return i < 2 ? -half : half;
    }

    private static float oySquare(final float half, final int index) {
        final int i = index & 3;
        return i == 0 || i == 3 ? -half : half;
    }

    private static float oxSquareInner(final float half, final float t, final int index) {
        final int i = index & 3;
        return i < 2 ? -half + t : half - t;
    }

    private static float oySquareInner(final float half, final float t, final int index) {
        final int i = index & 3;
        return i == 0 || i == 3 ? -half + t : half - t;
    }

    private static void emitFfCircle(final CommandEncoder encoder,
                                     final BlendMode blend,
                                     final float wx, final float wy, final float scale,
                                     final float baseX, final float baseY, final int abgr) {
        int totalQuads = 0;
        for (int ring = 0; ring < 3; ring++) {
            final float r = baseX - ring * 0.25f;
            final float circ = 2.0f * (float) Math.PI * r;
            final int segs = (int) Math.max((int) (circ / 15.0f), 36.0f);
            totalQuads += segs;
        }
        final byte[] scratch = ffSolidScratch(totalQuads * SOLID_QUAD_BYTES);
        int p = 0;
        for (int ring = 0; ring < 3; ring++) {
            final float rOut = (baseX - ring * 0.25f) * scale;
            final float rIn = ((baseX - ring * 0.25f) - (baseY - ring * 0.5f)) * scale;
            final float r = baseX - ring * 0.25f;
            final float circ = 2.0f * (float) Math.PI * r;
            final int segs = (int) Math.max((int) (circ / 15.0f), 36.0f);
            final float step = (float) (Math.PI * 2.0) / segs;
            float prevCos = 1.0f;
            float prevSin = 0.0f;
            for (int s = 1; s <= segs; s++) {
                final float a = step * s;
                final float cos = (float) Math.cos(a);
                final float sin = (float) Math.sin(a);
                p = writeSolidQuadBytes(scratch, p,
                        wx + prevCos * rOut, wy + prevSin * rOut,
                        wx + prevCos * rIn, wy + prevSin * rIn,
                        wx + cos * rIn, wy + sin * rIn,
                        wx + cos * rOut, wy + sin * rOut, abgr);
                prevCos = cos;
                prevSin = sin;
            }
        }
        encoder.drawQuads(Standard2DPipelines.solidWorldTriangles(), blend, 0, scratch, 0, totalQuads * SOLID_QUAD_BYTES, totalQuads);
    }

    private static int writeSolidQuadBytes(final byte[] dst,
                                           final int offset,
                                           final float x0, final float y0,
                                           final float x1, final float y1,
                                           final float x2, final float y2,
                                           final float x3, final float y3,
                                           final int abgr) {
        LittleEndianBytes.putPosColorVertex(dst, offset, x0, y0, abgr);
        LittleEndianBytes.putPosColorVertex(dst, offset + SOLID_VERTEX_BYTES, x1, y1, abgr);
        LittleEndianBytes.putPosColorVertex(dst, offset + SOLID_VERTEX_BYTES * 2, x2, y2, abgr);
        LittleEndianBytes.putPosColorVertex(dst, offset + SOLID_VERTEX_BYTES * 3, x3, y3, abgr);
        return offset + SOLID_QUAD_BYTES;
    }

    /**
     * 展开 {@link EmpArcRenderer#advance(float)} 的无副作用现代模板裁剪电弧覆层。
     * 无 {@code visualBounds} 时使用基底精灵写模板 1；带 {@code visualBounds} 时使用缓存多边形三角化写模板 1。
     */
    public static ModernRenderOutcome emitEmpArcOverlay(final CommandEncoder encoder,
                                                        final EmpArcRenderer empRenderer,
                                                        final long readyTexGen,
                                                        final float worldX,
                                                        final float worldY,
                                                        final float facingDeg) {
        return emitEmpArcOverlay(encoder, empRenderer, readyTexGen, worldX, worldY, facingDeg, 1.0f, null);
    }

    public static ModernRenderOutcome emitEmpArcOverlay(final CommandEncoder encoder,
                                                        final EmpArcRenderer empRenderer,
                                                        final long readyTexGen,
                                                        final float worldX,
                                                        final float worldY,
                                                        final float facingDeg,
                                                        final float alphaMult,
                                                        final DecalModernEncoder.SlotCoverStencilEmitter slotCoverStencilEmitter) {
        if (empRenderer == null || alphaMult <= 0.0f) {
            return ModernRenderOutcome.SKIPPED;
        }
        final EmpArcRendererAccessor acc = (EmpArcRendererAccessor) empRenderer;
        final EmpArcRenderer.EmpArcTarget target = acc.ssoptimizer$getTarget();
        final Sprite arcSprite = acc.ssoptimizer$getArcSprite();
        final Sprite baseSprite = acc.ssoptimizer$getBaseSprite();
        final Flicker flicker = acc.ssoptimizer$getFlicker();
        if (target == null || arcSprite == null || flicker == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final int arcTexId = peekSpriteTextureId(arcSprite, readyTexGen);
        if (arcTexId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        if (arcTexId == 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        final SpriteUvAccessor arcAcc = (SpriteUvAccessor) arcSprite;
        if (arcAcc.ssoptimizer$isTexClamp()) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }

        final float rotDeg = facingDeg - 90.0f;
        final Bounds visualBounds = target.getVisualBounds();
        if (visualBounds != null) {
            final float[] triangles = ShipMaskMeshCache.resolveTriangles(visualBounds);
            if (triangles == null) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encoder.nextStencilRef();
            if (slotCoverStencilEmitter != null) {
                final ModernRenderOutcome coverOutcome = slotCoverStencilEmitter.emitToStencil(encoder, worldX, worldY);
                if (coverOutcome == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
            }
            ShipMaskMeshCache.encodeTrianglesTransformed(
                    encoder, Standard2DPipelines.solidWorldStencilWriteRef(), BlendMode.DISABLED,
                    triangles, worldX, worldY, facingDeg, 0xFFFFFFFF);
        } else {
            if (baseSprite == null) {
                return ModernRenderOutcome.SKIPPED;
            }
            final int baseTexId = peekSpriteTextureId(baseSprite, readyTexGen);
            if (baseTexId < 0) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (baseTexId == 0) {
                return ModernRenderOutcome.SKIPPED;
            }
            final SpriteUvAccessor baseAcc = (SpriteUvAccessor) baseSprite;
            if (baseAcc.ssoptimizer$isTexClamp()) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encoder.nextStencilRef();
            final ModernRenderOutcome maskOut = emitSpriteAtCenter(
                    encoder, Standard2DPipelines.texturedWorldStencilWriteRefAlphaDiscard(),
                    baseSprite, readyTexGen, worldX, worldY, -1.0f, -1.0f,
                    Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                    rotDeg + baseAcc.ssoptimizer$getAngle(), 0xFFFFFFFF, BlendMode.DISABLED);
            if (maskOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
        }

        final int arcAbgr = packColor(arcAcc.ssoptimizer$getColor(), flicker.getAlpha() * alphaMult);
        final BlendMode arcBlend = resolveBlendMode(arcAcc.ssoptimizer$getBlendSrc(), arcAcc.ssoptimizer$getBlendDest());
        final RenderPipeline eqRef = Standard2DPipelines.texturedWorldStencilEqualRef();
        final float baseAngle = rotDeg + flicker.getAngle();
        if (acc.ssoptimizer$isLarge()) {
            final double rad = Math.toRadians(rotDeg);
            final float cos = (float) Math.cos(rad);
            final float sin = (float) Math.sin(rad);
            final float d = 96.0f;
            if (emitEmpTile(encoder, eqRef, arcSprite, readyTexGen, worldX, worldY, -d, -d, cos, sin, baseAngle, arcAbgr, arcBlend) == ModernRenderOutcome.NEEDS_MAIN_FALLBACK
                    || emitEmpTile(encoder, eqRef, arcSprite, readyTexGen, worldX, worldY, -d, d, cos, sin, baseAngle + 90.0f, arcAbgr, arcBlend) == ModernRenderOutcome.NEEDS_MAIN_FALLBACK
                    || emitEmpTile(encoder, eqRef, arcSprite, readyTexGen, worldX, worldY, d, d, cos, sin, baseAngle + 180.0f, arcAbgr, arcBlend) == ModernRenderOutcome.NEEDS_MAIN_FALLBACK
                    || emitEmpTile(encoder, eqRef, arcSprite, readyTexGen, worldX, worldY, d, -d, cos, sin, baseAngle + 270.0f, arcAbgr, arcBlend) == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            return ModernRenderOutcome.ENCODED;
        }
        return emitSpriteAtCenter(encoder, eqRef, arcSprite, readyTexGen, worldX, worldY,
                -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                baseAngle, arcAbgr, arcBlend);
    }

    private static ModernRenderOutcome emitEmpTile(final CommandEncoder encoder,
                                                   final RenderPipeline pipeline,
                                                   final Sprite sprite,
                                                   final long readyTexGen,
                                                   final float originX,
                                                   final float originY,
                                                   final float lx,
                                                   final float ly,
                                                   final float cos,
                                                   final float sin,
                                                   final float angleDeg,
                                                   final int abgr,
                                                   final BlendMode blend) {
        final float wx = originX + lx * cos - ly * sin;
        final float wy = originY + lx * sin + ly * cos;
        return emitSpriteAtCenter(encoder, pipeline, sprite, readyTexGen, wx, wy,
                -1.0f, -1.0f, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY,
                angleDeg, abgr, blend);
    }

    public static void writeTexVertex(final ByteBuffer dst,
                                      final int offset,
                                      final float x,
                                      final float y,
                                      final float u,
                                      final float v,
                                      final int abgr) {
        if (LittleEndianBytes.isLittleEndianHeap(dst)) {
            final int base = LittleEndianBytes.checkHeapSliceBounds(dst, offset, TEX_VERTEX_BYTES);
            Standard2DPipelines.putPosUvColorSlot0(dst.array(), base, x, y, u, v, abgr);
            return;
        }
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.putInt(offset + 16, abgr);
        dst.putFloat(offset + 20, 0.0f);
    }

    public static int writeSolidQuad(final ByteBuffer dst,
                                     final int offset,
                                     final float x0, final float y0,
                                     final float x1, final float y1,
                                     final float x2, final float y2,
                                     final float x3, final float y3,
                                     final int abgr) {
        if (LittleEndianBytes.isLittleEndianHeap(dst)) {
            final byte[] arr = dst.array();
            final int base = LittleEndianBytes.checkHeapSliceBounds(dst, offset, SOLID_VERTEX_BYTES * 4);
            LittleEndianBytes.putPosColorVertex(arr, base, x0, y0, abgr);
            LittleEndianBytes.putPosColorVertex(arr, base + SOLID_VERTEX_BYTES, x1, y1, abgr);
            LittleEndianBytes.putPosColorVertex(arr, base + SOLID_VERTEX_BYTES * 2, x2, y2, abgr);
            LittleEndianBytes.putPosColorVertex(arr, base + SOLID_VERTEX_BYTES * 3, x3, y3, abgr);
            return offset + SOLID_VERTEX_BYTES * 4;
        }
        writeSolidVertex(dst, offset, x0, y0, abgr);
        writeSolidVertex(dst, offset + SOLID_VERTEX_BYTES, x1, y1, abgr);
        writeSolidVertex(dst, offset + SOLID_VERTEX_BYTES * 2, x2, y2, abgr);
        writeSolidVertex(dst, offset + SOLID_VERTEX_BYTES * 3, x3, y3, abgr);
        return offset + SOLID_VERTEX_BYTES * 4;
    }

    public static void writeSolidVertex(final ByteBuffer dst,
                                        final int offset,
                                        final float x,
                                        final float y,
                                        final int abgr) {
        if (LittleEndianBytes.isLittleEndianHeap(dst)) {
            final int base = LittleEndianBytes.checkHeapSliceBounds(dst, offset, SOLID_VERTEX_BYTES);
            LittleEndianBytes.putPosColorVertex(dst.array(), base, x, y, abgr);
            return;
        }
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putInt(offset + 8, abgr);
    }

    /** 旋转一个 2D 向量（角度制，逆时针，与 {@code Utils.rotate} 一致）并将结果写入 {@code out[0..1]}。 */
    public static void rotateVec(final Vector2f v, final float angleDeg, final float[] out) {
        if (v == null) {
            out[0] = 0.0f;
            out[1] = 0.0f;
            return;
        }
        if (angleDeg == 0.0f) {
            out[0] = v.x;
            out[1] = v.y;
            return;
        }
        final double rad = Math.toRadians(angleDeg);
        final float cos = (float) Math.cos(rad);
        final float sin = (float) Math.sin(rad);
        out[0] = v.x * cos - v.y * sin;
        out[1] = v.x * sin + v.y * cos;
    }
}
