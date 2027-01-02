package github.kasuminova.ssoptimizer.common.render.entity;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureObject;
import com.fs.starfarer.combat.entities.TrailExtender;
import com.fs.starfarer.loading.specs.ProjectileSpec;
import com.fs.starfarer.renderers.ProjectileRenderer;
import com.fs.starfarer.renderers.ShineRenderer;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.atlas.ShipWeaponAtlas;
import github.kasuminova.ssoptimizer.mixin.render.accessor.ShineRendererAccessor;
import github.kasuminova.ssoptimizer.mixin.render.accessor.SpriteUvAccessor;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.nio.ByteBuffer;

/**
 * {@link ProjectileRenderer#render} 的无副作用世界空间 Flare2D 顶点展开实现。
 * 零临时 {@link Color}/{@link Vector2f} 分配，将原版多组 {@code GL_QUAD_STRIP} 与
 * {@code GL_TRIANGLE_FAN} 统一编码为标准三角形，便于跨弹丸自动合批。
 */
public final class BallisticProjectileEncoder {

    private static final int VBYTES = Standard2DPipelines.POS_UV_COLOR_SLOT_VERTEX_BYTES;

    // sso-audit:ignore-field-alignment
    private static final int PASS_ALL                     = 0;
    private static final int PASS_CUSTOM_HEAD             = 1;
    private static final int PASS_CUSTOM_TRAIL            = 2;
    private static final int PASS_STANDARD_TRAIL          = 3;
    private static final int PASS_STANDARD_BODY           = 4;
    private static final int MAX_RETAINED_SCRATCH_ENTRIES = 256;

    private static final ThreadLocal<BatchScratch>  BATCH_SCRATCH  = ThreadLocal.withInitial(BatchScratch::new);
    private static final ThreadLocal<EncodeWriters> ENCODE_WRITERS = ThreadLocal.withInitial(EncodeWriters::new);

    /**
     * 同线程复用的无捕获写入器集合；inUse 守卫保证同线程重入时退化为独立局部实例。
     */
    private static final class EncodeWriters {

        boolean                      inUse;
        final CustomHeadQuadWriter   customHead    = new CustomHeadQuadWriter();
        final CustomTrailQuadWriter  customTrail   = new CustomTrailQuadWriter();
        final StandardTrailFanWriter standardTrail = new StandardTrailFanWriter();
        final StandardBodyFanWriter  standardBody  = new StandardBodyFanWriter();

    }

    private static final class BatchArrays {

        final int[] shineIndices;
        final int[] shineTexIds;
        final int[] customHeadIndices;
        final int[] customHeadTexIds;
        final int[] customTrailIndices;
        final int[] customTrailTexIds;
        final int[] stdTrailIndices;
        final int[] stdTrailTexIds;
        final int[] stdBodyIndices;
        final int[] stdBodyTexIds;

        BatchArrays(final int cap) {
            this.shineIndices = new int[cap];
            this.shineTexIds = new int[cap];
            this.customHeadIndices = new int[cap];
            this.customHeadTexIds = new int[cap];
            this.customTrailIndices = new int[cap];
            this.customTrailTexIds = new int[cap];
            this.stdTrailIndices = new int[cap];
            this.stdTrailTexIds = new int[cap];
            this.stdBodyIndices = new int[cap];
            this.stdBodyTexIds = new int[cap];
        }

        int capacity() {
            return shineIndices.length;
        }

    }

    /**
     * 同线程复用的批编码索引暂存；int[] 仅存下标与纹理 ID，不持有任何游戏对象引用。
     */
    private static final class BatchScratch {

        boolean inUse;

        @Nullable
        BatchArrays arrays;

        BatchArrays ensureCapacity(final int count) {
            BatchArrays cur = this.arrays;
            if (cur == null || cur.capacity() < count) {
                // 超出 MAX_RETAINED_SCRATCH_ENTRIES 的调用仍按需扩容以防止越界，但 finally 会立即丢弃不再驻留。
                cur = new BatchArrays(Math.max(count, 4));
                this.arrays = cur;
            }
            return cur;
        }

        void dropArrays() {
            arrays = null;
        }

    }

    /**
     * 无捕获四边形写入器：直接写入编码器数据页，不分配回调闭包。
     */
    private static final class CustomHeadQuadWriter implements CommandEncoder.InstanceWriter {

        float tipLx;
        float tipLy;
        float tipRx;
        float tipRy;
        float headLx;
        float headLy;
        float headRx;
        float headRy;
        float uScale;
        float vScale;
        int   coreAbgr;

        @Override
        public void write(final ByteBuffer dst, final int off) {
            ModernSpriteGeometry.writeTexVertex(dst, off, tipLx, tipLy, 0.0f, vScale, coreAbgr);
            ModernSpriteGeometry.writeTexVertex(dst, off + VBYTES, tipRx, tipRy, uScale, vScale, coreAbgr);
            ModernSpriteGeometry.writeTexVertex(dst, off + VBYTES * 2, headRx, headRy, uScale, 0.0f, coreAbgr);
            ModernSpriteGeometry.writeTexVertex(dst, off + VBYTES * 3, headLx, headLy, 0.0f, 0.0f, coreAbgr);
        }

    }

    /**
     * 无捕获自定义弹道两四边形写入器（GL_QUAD_STRIP 3 对点等价展开）。
     */
    private static final class CustomTrailQuadWriter implements CommandEncoder.InstanceWriter {

        float tipLx;
        float tipLy;
        float tipRx;
        float tipRy;
        float headLx;
        float headLy;
        float headRx;
        float headRy;
        float tailLx;
        float tailLy;
        float tailRx;
        float tailRy;
        float uTip;
        float texOff;
        float uTail;
        int   fringeZeroAbgr;
        int   fringeAbgr;

        @Override
        public void write(final ByteBuffer dst, final int off) {
            ModernSpriteGeometry.writeTexVertex(dst, off, tipLx, tipLy, uTip, 0.0f, fringeZeroAbgr);
            ModernSpriteGeometry.writeTexVertex(dst, off + VBYTES, tipRx, tipRy, uTip, 1.0f, fringeZeroAbgr);
            ModernSpriteGeometry.writeTexVertex(dst, off + VBYTES * 2, headRx, headRy, texOff, 1.0f, fringeAbgr);
            ModernSpriteGeometry.writeTexVertex(dst, off + VBYTES * 3, headLx, headLy, texOff, 0.0f, fringeAbgr);

            final int q2 = off + VBYTES * 4;
            ModernSpriteGeometry.writeTexVertex(dst, q2, headLx, headLy, texOff, 0.0f, fringeAbgr);
            ModernSpriteGeometry.writeTexVertex(dst, q2 + VBYTES, headRx, headRy, texOff, 1.0f, fringeAbgr);
            ModernSpriteGeometry.writeTexVertex(dst, q2 + VBYTES * 2, tailRx, tailRy, uTail, 1.0f, fringeZeroAbgr);
            ModernSpriteGeometry.writeTexVertex(dst, q2 + VBYTES * 3, tailLx, tailLy, uTail, 0.0f, fringeZeroAbgr);
        }

    }

    /**
     * 无捕获标准弹道外缘两片 4 三角形扇面（24 顶点）写入器。
     */
    private static final class StandardTrailFanWriter implements CommandEncoder.InstanceWriter {

        final StandardFanGeometry g = new StandardFanGeometry();
        int                       midFringeAbgr;

        @Override
        public void write(final ByteBuffer dst, final int off) {
            int p = writeFourTriFan(dst, off,
                    g.tailCenterX, g.tailCenterY, g.tailCenterU, 0.5f, midFringeAbgr,
                    g.headLX, g.headLY, g.texOff, 0.0f, g.fringeAbgr,
                    g.headRX, g.headRY, g.texOff, 1.0f, g.fringeAbgr,
                    g.tailNarrowRX, g.tailNarrowRY, g.uTail, 1.0f, g.fringeZeroAbgr,
                    g.tailNarrowLX, g.tailNarrowLY, g.uTail, 0.0f, g.fringeZeroAbgr);
            writeFourTriFan(dst, p,
                    g.tipCenterX, g.tipCenterY, g.tipCenterU, 0.5f, midFringeAbgr,
                    g.tipNarrowLX, g.tipNarrowLY, g.uTip, 0.0f, g.fringeZeroAbgr,
                    g.tipNarrowRX, g.tipNarrowRY, g.uTip, 1.0f, g.fringeZeroAbgr,
                    g.headRX, g.headRY, g.texOff, 1.0f, g.fringeAbgr,
                    g.headLX, g.headLY, g.texOff, 0.0f, g.fringeAbgr);
        }

    }

    /**
     * 无捕获标准弹道核心两遍写入器（每遍两片 4 三角形扇面，共 48 顶点）。
     */
    private static final class StandardBodyFanWriter implements CommandEncoder.InstanceWriter {

        final StandardFanGeometry g = new StandardFanGeometry();
        int                       midCoreAbgr;
        int                       coreAbgr;

        @Override
        public void write(final ByteBuffer dst, final int off) {
            int p = off;
            for (int passIdx = 0; passIdx < 2; passIdx++) {
                p = writeFourTriFan(dst, p,
                        g.tailCenterX, g.tailCenterY, g.tailCenterU, 0.5f, midCoreAbgr,
                        g.headLX, g.headLY, g.texOff, 0.0f, coreAbgr,
                        g.headRX, g.headRY, g.texOff, 1.0f, coreAbgr,
                        g.tailNarrowRX, g.tailNarrowRY, g.uTail, 1.0f, 0,
                        g.tailNarrowLX, g.tailNarrowLY, g.uTail, 0.0f, 0);
                p = writeFourTriFan(dst, p,
                        g.tipCenterX, g.tipCenterY, g.tipCenterU, 0.5f, midCoreAbgr,
                        g.tipNarrowLX, g.tipNarrowLY, g.uTip, 0.0f, 0,
                        g.tipNarrowRX, g.tipNarrowRY, g.uTip, 1.0f, 0,
                        g.headRX, g.headRY, g.texOff, 1.0f, coreAbgr,
                        g.headLX, g.headLY, g.texOff, 0.0f, coreAbgr);
            }
        }

    }

    private static final class StandardFanGeometry {

        float tailCenterX;
        float tailCenterY;
        float tailCenterU;
        float tipCenterX;
        float tipCenterY;
        float tipCenterU;
        float headLX;
        float headLY;
        float headRX;
        float headRY;
        float tailNarrowLX;
        float tailNarrowLY;
        float tailNarrowRX;
        float tailNarrowRY;
        float tipNarrowLX;
        float tipNarrowLY;
        float tipNarrowRX;
        float tipNarrowRY;
        float texOff;
        float uTail;
        float uTip;
        int   fringeAbgr;
        int   fringeZeroAbgr;

    }

    private BallisticProjectileEncoder() {
    }

    /**
     * 对连续的 {@link BallisticProjectileModernEntity} 区间按渲染通道与纹理 ID 分组编码。
     * 弹丸全部通道均使用 {@link BlendMode#ADDITIVE}（严格满足加法交换律），按纹理分组输出后可让
     * Flare2D 自动跨调用合批，把数百发弹丸的数百次 draw 合并为少量批次。
     */
    public static ModernRenderOutcome encodeBatch(final ModernEntityPlan plan,
                                                  final int start,
                                                  final int end,
                                                  final long readyTexGen,
                                                  final CommandEncoder encoder) {
        final int count = end - start;
        if (count <= 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        final BatchScratch pooled = BATCH_SCRATCH.get();
        final BatchScratch scratch;
        final boolean pooledUsed;
        if (pooled.inUse) {
            // 同线程重入：退化为独立局部暂存，绝不与在途调用互相踩脏。
            scratch = new BatchScratch();
            pooledUsed = false;
        } else {
            pooled.inUse = true;
            pooledUsed = true;
            scratch = pooled;
        }
        try {
            return encodeBatchWithScratch(plan, start, end, count, readyTexGen, encoder, scratch);
        } finally {
            if (pooledUsed) {
                pooled.inUse = false;
                final BatchArrays retained = pooled.arrays;
                if (retained != null && retained.capacity() > MAX_RETAINED_SCRATCH_ENTRIES) {
                    pooled.dropArrays();
                }
            }
        }
    }

    private static ModernRenderOutcome encodeBatchWithScratch(final ModernEntityPlan plan,
                                                              final int start,
                                                              final int end,
                                                              final int count,
                                                              final long readyTexGen,
                                                              final CommandEncoder encoder,
                                                              final BatchScratch scratch) {
        final BatchArrays arrays = scratch.ensureCapacity(count);
        // 仅使用 [0, count) 前缀，计数从 0 开始自然覆盖旧值，无需整表清零。
        final int[] shineIndices = arrays.shineIndices;
        final int[] shineTexIds = arrays.shineTexIds;
        int shineCount = 0;

        final int[] customHeadIndices = arrays.customHeadIndices;
        final int[] customHeadTexIds = arrays.customHeadTexIds;
        int customHeadCount = 0;

        final int[] customTrailIndices = arrays.customTrailIndices;
        final int[] customTrailTexIds = arrays.customTrailTexIds;
        int customTrailCount = 0;

        final int[] stdTrailIndices = arrays.stdTrailIndices;
        final int[] stdTrailTexIds = arrays.stdTrailTexIds;
        int stdTrailCount = 0;

        final int[] stdBodyIndices = arrays.stdBodyIndices;
        final int[] stdBodyTexIds = arrays.stdBodyTexIds;
        int stdBodyCount = 0;

        for (int idx = start; idx < end; idx++) {
            final BallisticProjectileModernEntity entity = (BallisticProjectileModernEntity) plan.itemAt(idx);
            final ProjectileSpec spec = entity.ssoptimizer$ballisticSpec();
            final ProjectileRenderer.ProjectileAnimator animator = entity.ssoptimizer$ballisticAnimator();
            final TrailExtender trailExtender = entity.ssoptimizer$ballisticTrailExtender();
            if (spec == null || animator == null || trailExtender == null) {
                continue;
            }
            final ShineRenderer shine = entity.ssoptimizer$ballisticShine();
            if (shine != null) {
                final Sprite glow = ((ShineRendererAccessor) shine).ssoptimizer$getGlowSprite();
                if (glow != null) {
                    if (((SpriteUvAccessor) glow).ssoptimizer$isTexClamp()) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    final int glowTexId = ModernSpriteGeometry.peekSpriteTextureId(glow, readyTexGen);
                    if (glowTexId < 0) {
                        return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                    }
                    if (glowTexId > 0) {
                        shineIndices[shineCount] = idx;
                        shineTexIds[shineCount] = glowTexId;
                        shineCount++;
                    }
                }
            }
            final Vector2f loc = entity.ssoptimizer$ballisticLocation();
            final Vector2f tailPos = trailExtender.getTailPos();
            if (loc == null || tailPos == null || spec.getFringeColor() == null || spec.getCoreColor() == null) {
                continue;
            }
            final float rawDx = tailPos.x - loc.x;
            final float rawDy = tailPos.y - loc.y;
            if ((double) rawDx * rawDx + (double) rawDy * rawDy <= 0.01) {
                continue;
            }
            final TextureObject customTex = animator.getCustomTexture();
            final TextureObject trailTex = animator.getTrailTexture();
            final TextureObject bodyTex = animator.getBodyTexture();
            final int customTexId = customTex != null ? ModernSpriteGeometry.peekRawTextureId(customTex, readyTexGen) : 0;
            final int trailTexId = trailTex != null ? ModernSpriteGeometry.peekRawTextureId(trailTex, readyTexGen) : 0;
            final int bodyTexId = (customTex == null && bodyTex != null)
                    ? ModernSpriteGeometry.peekRawTextureId(bodyTex, readyTexGen)
                    : 0;
            if (customTexId < 0 || trailTexId < 0 || bodyTexId < 0) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            if (customTex != null) {
                if (customTexId > 0) {
                    customHeadIndices[customHeadCount] = idx;
                    customHeadTexIds[customHeadCount] = customTexId;
                    customHeadCount++;
                }
                if (trailTexId > 0) {
                    customTrailIndices[customTrailCount] = idx;
                    customTrailTexIds[customTrailCount] = trailTexId;
                    customTrailCount++;
                }
            } else {
                if (trailTexId > 0) {
                    stdTrailIndices[stdTrailCount] = idx;
                    stdTrailTexIds[stdTrailCount] = trailTexId;
                    stdTrailCount++;
                }
                if (bodyTexId > 0) {
                    stdBodyIndices[stdBodyCount] = idx;
                    stdBodyTexIds[stdBodyCount] = bodyTexId;
                    stdBodyCount++;
                }
            }
        }

        boolean encodedAny = false;
        if (shineCount > 0) {
            sortByTextureId(shineIndices, shineTexIds, shineCount);
            for (int i = 0; i < shineCount; i++) {
                final BallisticProjectileModernEntity entity = (BallisticProjectileModernEntity) plan.itemAt(shineIndices[i]);
                final Vector2f loc = entity.ssoptimizer$ballisticLocation();
                final float brightness = entity.ssoptimizer$ballisticTrailExtender().getBrightnessMult();
                final ModernRenderOutcome out = ModernSpriteGeometry.emitShine(
                        encoder, entity.ssoptimizer$ballisticShine(), readyTexGen, loc.x, loc.y, brightness, false);
                if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                    return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
                }
                encodedAny |= out == ModernRenderOutcome.ENCODED;
            }
        }

        final ModernRenderOutcome customHeadOut = emitGroupedPass(
                plan, customHeadIndices, customHeadTexIds, customHeadCount, PASS_CUSTOM_HEAD, readyTexGen, encoder);
        if (customHeadOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        encodedAny |= customHeadOut == ModernRenderOutcome.ENCODED;

        final ModernRenderOutcome customTrailOut = emitGroupedPass(
                plan, customTrailIndices, customTrailTexIds, customTrailCount, PASS_CUSTOM_TRAIL, readyTexGen, encoder);
        if (customTrailOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        encodedAny |= customTrailOut == ModernRenderOutcome.ENCODED;

        final ModernRenderOutcome stdTrailOut = emitGroupedPass(
                plan, stdTrailIndices, stdTrailTexIds, stdTrailCount, PASS_STANDARD_TRAIL, readyTexGen, encoder);
        if (stdTrailOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        encodedAny |= stdTrailOut == ModernRenderOutcome.ENCODED;

        final ModernRenderOutcome stdBodyOut = emitGroupedPass(
                plan, stdBodyIndices, stdBodyTexIds, stdBodyCount, PASS_STANDARD_BODY, readyTexGen, encoder);
        if (stdBodyOut == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }
        encodedAny |= stdBodyOut == ModernRenderOutcome.ENCODED;
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static ModernRenderOutcome emitGroupedPass(final ModernEntityPlan plan,
                                                       final int[] indices,
                                                       final int[] texIds,
                                                       final int count,
                                                       final int pass,
                                                       final long readyTexGen,
                                                       final CommandEncoder encoder) {
        if (count <= 0) {
            return ModernRenderOutcome.SKIPPED;
        }
        sortByTextureId(indices, texIds, count);
        boolean encodedAny = false;
        for (int i = 0; i < count; i++) {
            final BallisticProjectileModernEntity entity = (BallisticProjectileModernEntity) plan.itemAt(indices[i]);
            final ProjectileSpec spec = entity.ssoptimizer$ballisticSpec();
            final TrailExtender trailExtender = entity.ssoptimizer$ballisticTrailExtender();
            final ModernRenderOutcome out = encodeInternal(
                    encoder,
                    entity.ssoptimizer$ballisticAnimator(),
                    entity.ssoptimizer$ballisticVelocity(),
                    spec.getFringeColor(),
                    spec.getCoreColor(),
                    entity.ssoptimizer$ballisticLocation(),
                    trailExtender.getTailPos(),
                    spec.getWidth(),
                    spec.getCoreWidthMult(),
                    trailExtender.getBrightnessMult(),
                    readyTexGen,
                    pass
            );
            if (out == ModernRenderOutcome.NEEDS_MAIN_FALLBACK) {
                return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
            }
            encodedAny |= out == ModernRenderOutcome.ENCODED;
        }
        return encodedAny ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    /**
     * 按纹理 ID 做稳定插入排序（弹丸纹理种类通常仅 2~12 种，几乎有序，零额外堆分配）。
     */
    static void sortByTextureId(final int[] indices, final int[] texIds, final int count) {
        for (int i = 1; i < count; i++) {
            final int keyTex = texIds[i];
            final int keyIdx = indices[i];
            int j = i - 1;
            if (texIds[j] <= keyTex) {
                continue;
            }
            while (j >= 0 && texIds[j] > keyTex) {
                texIds[j + 1] = texIds[j];
                indices[j + 1] = indices[j];
                j--;
            }
            texIds[j + 1] = keyTex;
            indices[j + 1] = keyIdx;
        }
    }

    /**
     * 纯只读检查弹丸所需贴图句柄是否全部就绪，供主线程分类阶段前置隔离未就绪弹丸。
     */
    public static boolean areTexturesReady(final ProjectileRenderer.@Nullable ProjectileAnimator animator,
                                           final long readyTexGen) {
        if (animator == null) {
            return true;
        }
        final TextureObject customTex = animator.getCustomTexture();
        final TextureObject trailTex = animator.getTrailTexture();
        final TextureObject bodyTex = animator.getBodyTexture();
        if (customTex != null && ModernSpriteGeometry.peekRawTextureId(customTex, readyTexGen) < 0) {
            return false;
        }
        if (trailTex != null && ModernSpriteGeometry.peekRawTextureId(trailTex, readyTexGen) < 0) {
            return false;
        }
        return customTex != null || bodyTex == null || ModernSpriteGeometry.peekRawTextureId(bodyTex, readyTexGen) >= 0;
    }

    /**
     * 仅在开启诊断且 {@link #areTexturesReady} 返回 {@code false} 时调用，细化未就绪的具体贴图与成因。
     */
    public static String describeUnreadyTexture(final ProjectileRenderer.ProjectileAnimator animator,
                                                final long readyTexGen) {
        if (animator == null) {
            return "ballistic:nullAnimator";
        }
        final TextureObject customTex = animator.getCustomTexture();
        if (customTex != null && ModernSpriteGeometry.peekRawTextureId(customTex, readyTexGen) < 0) {
            return "ballistic:customTex:" + classifyRawTexIssue(customTex, readyTexGen);
        }
        final TextureObject trailTex = animator.getTrailTexture();
        if (trailTex != null && ModernSpriteGeometry.peekRawTextureId(trailTex, readyTexGen) < 0) {
            return "ballistic:trailTex:" + classifyRawTexIssue(trailTex, readyTexGen);
        }
        final TextureObject bodyTex = animator.getBodyTexture();
        if (customTex == null && bodyTex != null && ModernSpriteGeometry.peekRawTextureId(bodyTex, readyTexGen) < 0) {
            return "ballistic:bodyTex:" + classifyRawTexIssue(bodyTex, readyTexGen);
        }
        return "ballistic:texOther";
    }

    private static String classifyRawTexIssue(final TextureObject tex, final long readyTexGen) {
        if (readyTexGen <= 0L) {
            return "gen0";
        }
        if (tex.getClass() != TextureObject.class) {
            return "subclass:" + tex.getClass().getSimpleName();
        }
        if (ShipWeaponAtlas.lookup(tex.getTexturePath()) != null) {
            return "inAtlas";
        }
        return "unready";
    }

    public static ModernRenderOutcome encode(final CommandEncoder encoder,
                                             final ProjectileRenderer.ProjectileAnimator animator,
                                             final @Nullable Vector2f velocity,
                                             final Color fringeColor,
                                             final Color coreColor,
                                             final Vector2f loc,
                                             final Vector2f tailPos,
                                             final float width,
                                             final float coreWidthMult,
                                             final float brightnessMult,
                                             final long readyTexGen) {
        return encodeInternal(encoder, animator, velocity, fringeColor, coreColor,
                loc, tailPos, width, coreWidthMult, brightnessMult, readyTexGen, PASS_ALL);
    }

    private static ModernRenderOutcome encodeInternal(final CommandEncoder encoder,
                                                      final ProjectileRenderer.ProjectileAnimator animator,
                                                      final @Nullable Vector2f velocity,
                                                      final Color fringeColor,
                                                      final Color coreColor,
                                                      final Vector2f loc,
                                                      final Vector2f tailPos,
                                                      final float width,
                                                      final float coreWidthMult,
                                                      final float brightnessMult,
                                                      final long readyTexGen,
                                                      final int pass) {
        final EncodeWriters pooled = ENCODE_WRITERS.get();
        final EncodeWriters writers;
        final boolean pooledUsed;
        if (pooled.inUse) {
            writers = new EncodeWriters();
            pooledUsed = false;
        } else {
            pooled.inUse = true;
            pooledUsed = true;
            writers = pooled;
        }
        try {
            return encodeInternalWithWriters(encoder, animator, velocity, fringeColor, coreColor,
                    loc, tailPos, width, coreWidthMult, brightnessMult, readyTexGen, pass, writers);
        } finally {
            if (pooledUsed) {
                pooled.inUse = false;
            }
        }
    }

    private static ModernRenderOutcome encodeInternalWithWriters(final CommandEncoder encoder,
                                                                 final ProjectileRenderer.ProjectileAnimator animator,
                                                                 final @Nullable Vector2f velocity,
                                                                 final Color fringeColor,
                                                                 final Color coreColor,
                                                                 final Vector2f loc,
                                                                 final Vector2f tailPos,
                                                                 final float width,
                                                                 final float coreWidthMult,
                                                                 final float brightnessMult,
                                                                 final long readyTexGen,
                                                                 final int pass,
                                                                 final EncodeWriters writers) {
        if (animator == null || loc == null || tailPos == null || fringeColor == null || coreColor == null) {
            return ModernRenderOutcome.SKIPPED;
        }
        final float rawDx = tailPos.x - loc.x;
        final float rawDy = tailPos.y - loc.y;
        final float rawLen = (float) Math.sqrt((double) rawDx * rawDx + (double) rawDy * rawDy);
        if (rawLen <= 0.1f) {
            return ModernRenderOutcome.SKIPPED;
        }

        final TextureObject customTex = animator.getCustomTexture();
        final TextureObject trailTex = animator.getTrailTexture();
        final TextureObject bodyTex = animator.getBodyTexture();
        final int customTexId = customTex != null ? ModernSpriteGeometry.peekRawTextureId(customTex, readyTexGen) : 0;
        final int trailTexId = trailTex != null ? ModernSpriteGeometry.peekRawTextureId(trailTex, readyTexGen) : 0;
        final int bodyTexId = (customTex == null && bodyTex != null)
                ? ModernSpriteGeometry.peekRawTextureId(bodyTex, readyTexGen)
                : 0;
        if (customTexId < 0 || trailTexId < 0 || bodyTexId < 0) {
            return ModernRenderOutcome.NEEDS_MAIN_FALLBACK;
        }

        final float halfW = width * 0.5f;
        final float texOff = animator.getTextureOffset();

        final int baseAlpha = (int) (255.0f * brightnessMult);
        final float coreAlphaFrac = coreColor.getAlpha() / 255.0f;
        final float fringeAlphaFrac = fringeColor.getAlpha() / 255.0f;

        final int midCoreAbgr = ModernSpriteGeometry.packColorWithAlpha(
                coreColor, ((int) (baseAlpha * coreAlphaFrac)) / 2);
        final int midFringeAbgr = ModernSpriteGeometry.packColorWithAlpha(
                fringeColor, ((int) (baseAlpha * fringeAlphaFrac)) / 2);

        final int sqAlpha = (int) (255.0 * Math.pow(baseAlpha / 255.0f, 2.0));
        final int coreAbgr = ModernSpriteGeometry.packColorWithAlpha(coreColor, (int) (sqAlpha * coreAlphaFrac));
        final int fringeAbgr = ModernSpriteGeometry.packColorWithAlpha(fringeColor, (int) (sqAlpha * fringeAlphaFrac));
        final int fringeZeroAbgr = ModernSpriteGeometry.packColorWithAlpha(fringeColor, 0);

        final boolean zeroDir;
        float dirX;
        float dirY;
        if (rawDx != 0.0f || rawDy != 0.0f) {
            zeroDir = false;
            final float inv = 1.0f / rawLen;
            dirX = rawDx * inv;
            dirY = rawDy * inv;
        } else {
            zeroDir = true;
            final float vx = velocity != null ? velocity.x : 0.0f;
            final float vy = velocity != null ? velocity.y : 0.0f;
            final float vLen = (float) Math.sqrt((double) vx * vx + (double) vy * vy);
            if (vLen > 0.0f) {
                dirX = -vx / vLen;
                dirY = -vy / vLen;
            } else {
                dirX = 0.0f;
                dirY = 0.0f;
            }
        }

        final float perpX = -dirY * halfW;
        final float perpY = dirX * halfW;
        final float tipLen;
        if (customTex != null) {
            tipLen = ((float) customTex.getImageHeight() / (float) customTex.getImageWidth()) * width;
        } else {
            tipLen = Math.max(halfW, rawLen * 0.2f);
        }

        final float uTail = rawLen / 128.0f + texOff;
        final float uTip = texOff - tipLen / 128.0f;

        final float headLX = loc.x - perpX;
        final float headRX = loc.x + perpX;
        final float headLY = loc.y - perpY;
        final float headRY = loc.y + perpY;

        final float tailLX = tailPos.x - perpX;
        final float tailRX = tailPos.x + perpX;
        final float tailLY = tailPos.y - perpY;
        final float tailRY = tailPos.y + perpY;

        final float tipLX = headLX - dirX * tipLen;
        final float tipRX = headRX - dirX * tipLen;
        final float tipLY = headLY - dirY * tipLen;
        final float tipRY = headRY - dirY * tipLen;

        final float halfPerpX = perpX * 0.5f;
        final float halfPerpY = perpY * 0.5f;
        final float tailNarrowLX = tailPos.x - halfPerpX;
        final float tailNarrowRX = tailPos.x + halfPerpX;
        final float tailNarrowLY = tailPos.y - halfPerpY;
        final float tailNarrowRY = tailPos.y + halfPerpY;

        final float tipNarrowLX = loc.x - halfPerpX - dirX * tipLen;
        final float tipNarrowRX = loc.x + halfPerpX - dirX * tipLen;
        final float tipNarrowLY = loc.y - halfPerpY - dirY * tipLen;
        final float tipNarrowRY = loc.y + halfPerpY - dirY * tipLen;

        final RenderPipeline pipeline = Standard2DPipelines.texturedWorldTriangles();

        if ((pass == PASS_ALL || pass == PASS_CUSTOM_HEAD) && customTex != null && customTexId > 0) {
            final float cwX = perpX * coreWidthMult;
            final float cwY = perpY * coreWidthMult;
            final float cTipLX = loc.x - cwX - dirX * tipLen;
            final float cTipRX = loc.x + cwX - dirX * tipLen;
            final float cTipLY = loc.y - cwY - dirY * tipLen;
            final float cTipRY = loc.y + cwY - dirY * tipLen;
            final float cHeadLX = loc.x - cwX;
            final float cHeadRX = loc.x + cwX;
            final float cHeadLY = loc.y - cwY;
            final float cHeadRY = loc.y + cwY;
            final float uScale = customTex.getUScale();
            final float vScale = customTex.getVScale();

            final CustomHeadQuadWriter headWriter = writers.customHead;
            headWriter.tipLx = cTipLX;
            headWriter.tipLy = cTipLY;
            headWriter.tipRx = cTipRX;
            headWriter.tipRy = cTipRY;
            headWriter.headLx = cHeadLX;
            headWriter.headLy = cHeadLY;
            headWriter.headRx = cHeadRX;
            headWriter.headRy = cHeadRY;
            headWriter.uScale = uScale;
            headWriter.vScale = vScale;
            headWriter.coreAbgr = coreAbgr;
            encoder.drawQuads(pipeline, BlendMode.ADDITIVE, customTexId, 1, headWriter);
            if (pass == PASS_CUSTOM_HEAD) {
                return ModernRenderOutcome.ENCODED;
            }
        } else if (pass == PASS_CUSTOM_HEAD) {
            return ModernRenderOutcome.SKIPPED;
        }

        if (zeroDir) {
            return (pass == PASS_ALL && customTexId > 0) ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
        }

        if (customTex != null) {
            if ((pass == PASS_ALL || pass == PASS_CUSTOM_TRAIL) && trailTexId > 0) {
                // 3 对点的 GL_QUAD_STRIP 等价于 2 个四边形。
                final CustomTrailQuadWriter trailWriter = writers.customTrail;
                trailWriter.tipLx = tipLX;
                trailWriter.tipLy = tipLY;
                trailWriter.tipRx = tipRX;
                trailWriter.tipRy = tipRY;
                trailWriter.headLx = headLX;
                trailWriter.headLy = headLY;
                trailWriter.headRx = headRX;
                trailWriter.headRy = headRY;
                trailWriter.tailLx = tailLX;
                trailWriter.tailLy = tailLY;
                trailWriter.tailRx = tailRX;
                trailWriter.tailRy = tailRY;
                trailWriter.uTip = uTip;
                trailWriter.texOff = texOff;
                trailWriter.uTail = uTail;
                trailWriter.fringeZeroAbgr = fringeZeroAbgr;
                trailWriter.fringeAbgr = fringeAbgr;
                encoder.drawQuads(pipeline, BlendMode.ADDITIVE, trailTexId, 2, trailWriter);
                return ModernRenderOutcome.ENCODED;
            }
            return pass == PASS_ALL && customTexId > 0 ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
        }

        final float tailCenterX = (headLX + tailLX + headRX + tailRX) * 0.25f;
        final float tailCenterY = (headLY + tailLY + headRY + tailRY) * 0.25f;
        final float tailCenterU = (uTail + texOff) * 0.5f;

        final float tipCenterX = (tipNarrowLX + tipNarrowRX + headLX + headRX) * 0.25f;
        final float tipCenterY = (tipNarrowLY + tipNarrowRY + headLY + headRY) * 0.25f;
        final float tipCenterU = (uTip + texOff) * 0.5f;

        // 外缘两片 4 三角形扇面（24 顶点）。
        boolean encoded = false;
        if ((pass == PASS_ALL || pass == PASS_STANDARD_TRAIL) && trailTexId > 0) {
            final StandardTrailFanWriter fanWriter = writers.standardTrail;
            final StandardFanGeometry g = fanWriter.g;
            g.tailCenterX = tailCenterX;
            g.tailCenterY = tailCenterY;
            g.tailCenterU = tailCenterU;
            g.tipCenterX = tipCenterX;
            g.tipCenterY = tipCenterY;
            g.tipCenterU = tipCenterU;
            g.headLX = headLX;
            g.headLY = headLY;
            g.headRX = headRX;
            g.headRY = headRY;
            g.tailNarrowLX = tailNarrowLX;
            g.tailNarrowLY = tailNarrowLY;
            g.tailNarrowRX = tailNarrowRX;
            g.tailNarrowRY = tailNarrowRY;
            g.tipNarrowLX = tipNarrowLX;
            g.tipNarrowLY = tipNarrowLY;
            g.tipNarrowRX = tipNarrowRX;
            g.tipNarrowRY = tipNarrowRY;
            g.texOff = texOff;
            g.uTail = uTail;
            g.uTip = uTip;
            g.fringeAbgr = fringeAbgr;
            g.fringeZeroAbgr = fringeZeroAbgr;
            fanWriter.midFringeAbgr = midFringeAbgr;
            encoder.drawArrays(pipeline, BlendMode.ADDITIVE, trailTexId, 24, fanWriter);
            encoded = true;
            if (pass == PASS_STANDARD_TRAIL) {
                return ModernRenderOutcome.ENCODED;
            }
        } else if (pass == PASS_STANDARD_TRAIL) {
            return ModernRenderOutcome.SKIPPED;
        }

        // 核心两遍（每遍两片 4 三角形扇面，共 48 顶点）。
        if ((pass == PASS_ALL || pass == PASS_STANDARD_BODY) && bodyTexId > 0) {
            final StandardBodyFanWriter bodyWriter = writers.standardBody;
            final StandardFanGeometry g = bodyWriter.g;
            g.tailCenterX = tailCenterX;
            g.tailCenterY = tailCenterY;
            g.tailCenterU = tailCenterU;
            g.tipCenterX = tipCenterX;
            g.tipCenterY = tipCenterY;
            g.tipCenterU = tipCenterU;
            g.headLX = headLX;
            g.headLY = headLY;
            g.headRX = headRX;
            g.headRY = headRY;
            g.tailNarrowLX = tailNarrowLX;
            g.tailNarrowLY = tailNarrowLY;
            g.tailNarrowRX = tailNarrowRX;
            g.tailNarrowRY = tailNarrowRY;
            g.tipNarrowLX = tipNarrowLX;
            g.tipNarrowLY = tipNarrowLY;
            g.tipNarrowRX = tipNarrowRX;
            g.tipNarrowRY = tipNarrowRY;
            g.texOff = texOff;
            g.uTail = uTail;
            g.uTip = uTip;
            bodyWriter.midCoreAbgr = midCoreAbgr;
            bodyWriter.coreAbgr = coreAbgr;
            encoder.drawArrays(pipeline, BlendMode.ADDITIVE, bodyTexId, 48, bodyWriter);
            encoded = true;
        }
        return encoded ? ModernRenderOutcome.ENCODED : ModernRenderOutcome.SKIPPED;
    }

    private static int writeFourTriFan(final ByteBuffer dst, final int off,
                                       final float cx, final float cy, final float cu, final float cv, final int cCol,
                                       final float x0, final float y0, final float u0, final float v0, final int col0,
                                       final float x1, final float y1, final float u1, final float v1, final int col1,
                                       final float x2, final float y2, final float u2, final float v2, final int col2,
                                       final float x3, final float y3, final float u3, final float v3, final int col3) {
        int p = off;
        p = writeTri(dst, p, cx, cy, cu, cv, cCol, x0, y0, u0, v0, col0, x1, y1, u1, v1, col1);
        p = writeTri(dst, p, cx, cy, cu, cv, cCol, x1, y1, u1, v1, col1, x2, y2, u2, v2, col2);
        p = writeTri(dst, p, cx, cy, cu, cv, cCol, x2, y2, u2, v2, col2, x3, y3, u3, v3, col3);
        p = writeTri(dst, p, cx, cy, cu, cv, cCol, x3, y3, u3, v3, col3, x0, y0, u0, v0, col0);
        return p;
    }

    private static int writeTri(final ByteBuffer dst, final int off,
                                final float ax, final float ay, final float au, final float av, final int aCol,
                                final float bx, final float by, final float bu, final float bv, final int bCol,
                                final float cx, final float cy, final float cu, final float cv, final int cCol) {
        ModernSpriteGeometry.writeTexVertex(dst, off, ax, ay, au, av, aCol);
        ModernSpriteGeometry.writeTexVertex(dst, off + VBYTES, bx, by, bu, bv, bCol);
        ModernSpriteGeometry.writeTexVertex(dst, off + VBYTES * 2, cx, cy, cu, cv, cCol);
        return off + VBYTES * 3;
    }

}
