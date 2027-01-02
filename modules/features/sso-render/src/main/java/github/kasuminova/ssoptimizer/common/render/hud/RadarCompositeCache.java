package github.kasuminova.ssoptimizer.common.render.hud;

import com.fs.graphics.Sprite;
import com.fs.graphics.TextureManager;
import com.fs.graphics.TextureObject;
import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.pass.LoadOp;
import github.kasuminova.flare2d.pass.RenderPassDescriptor;
import github.kasuminova.flare2d.pass.RenderTarget;
import github.kasuminova.flare2d.pass.RenderTargetDescriptor;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.texture.PixelFormat;
import github.kasuminova.flare2d.texture.Texture2D;
import github.kasuminova.flare2d.texture.Texture2DDescriptor;
import github.kasuminova.flare2d.texture.TextureFilter;
import github.kasuminova.flare2d.texture.TextureWrap;
import github.kasuminova.ssoptimizer.common.render.RenderThreadExecutorImpl;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.util.collection.CellPool;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;

import java.awt.Color;
import java.nio.ByteBuffer;

public final class RadarCompositeCache {

    private static final Logger LOGGER = Logger.getLogger(RadarCompositeCache.class);

    private static final RadarCompositeCache INSTANCE = new RadarCompositeCache();

    static final int TEXTURE_SIZE = 2048;
    static final int CELL_SIZE    = 128;

    private static final int COLUMNS    = TEXTURE_SIZE / CELL_SIZE;
    private static final int CELL_COUNT = COLUMNS * COLUMNS;

    private static final BlendMode BLEND_MASK_PORTRAIT       = BlendMode.of(BlendFactor.SRC_ALPHA, BlendFactor.ZERO);
    private static final BlendMode BLEND_MASK_SPOTLIGHT      = BlendMode.of(BlendFactor.ZERO, BlendFactor.SRC_ALPHA);
    private static final BlendMode BLEND_COMPOSITE_DST_ALPHA = BlendMode.of(BlendFactor.DST_ALPHA, BlendFactor.ONE);

    /**
     * 正交投影矩阵：ortho(0, CELL_SIZE, 0, CELL_SIZE, -1000, 1000)（列主序）。
     */
    private static final float[] ORTHO_CELL = createOrthoCellMatrix();

    private volatile boolean initAttempted;
    private volatile boolean available;
    private volatile boolean contextListenerRegistered;

    private volatile @Nullable RenderTarget  renderTarget;
    private volatile @Nullable TextureObject compositeTexture;

    private @Nullable Sprite spotlight;
    private @Nullable Sprite grid;

    private float gridSize;

    private volatile CellPool cells    = new CellPool(CELL_COUNT, System::nanoTime);
    private final int[]       contentX = new int[CELL_COUNT];
    private final int[]       contentY = new int[CELL_COUNT];
    private final int[]       contentW = new int[CELL_COUNT];
    private final int[]       contentH = new int[CELL_COUNT];

    private RadarCompositeCache() {
    }

    public static RadarCompositeCache getInstance() {
        return INSTANCE;
    }

    public boolean isAvailable() {
        ensureInit();
        return available;
    }

    public int acquireCell(final Object owner) {
        ensureInit();
        if (!available) {
            return -1;
        }
        final CellPool pool = cells;
        final int cell = pool.acquire(owner);
        if (cell < 0 && pool.pollExhaustionEvent()) {
            LOGGER.warn("[SSOptimizer] Radar composite cache exhausted (" + CELL_COUNT
                    + " cells), fallback to stencil path for new icons");
        }
        return cell;
    }

    public boolean touchCell(final int cell, final Object owner) {
        return cells.touch(cell, owner);
    }

    public void bakeCell(final int cell, final Sprite portrait, final boolean withSpotlight,
                         final float gridShiftY) {
        if (!available) {
            return;
        }
        final RenderTarget target = renderTarget;
        final Sprite spot = spotlight;
        final Sprite grd = grid;
        if (target == null || spot == null || grd == null) {
            return;
        }

        final int cellX = (cell % COLUMNS) * CELL_SIZE;
        final int cellY = (cell / COLUMNS) * CELL_SIZE;
        final float pw = portrait.getWidth();
        final float ph = portrait.getHeight();
        final int innerW = Math.max(1, Math.round(pw - 2.0F));
        final int innerH = Math.max(1, Math.round(ph - 2.0F));
        final int scX = cellX + (CELL_SIZE - innerW) / 2;
        final int scY = cellY + (CELL_SIZE - innerH) / 2;
        contentX[cell] = scX;
        contentY[cell] = scY;
        contentW[cell] = innerW;
        contentH[cell] = innerH;

        final int portraitTexId = resolveSpriteTextureId(portrait);
        final int spotlightTexId = resolveSpriteTextureId(spot);
        final int gridTexId = resolveSpriteTextureId(grd);
        if (portraitTexId <= 0 || spotlightTexId <= 0 || gridTexId <= 0) {
            return;
        }

        final AtlasUvState portraitUv = (AtlasUvState) portrait;
        final AtlasUvState spotlightUv = (AtlasUvState) spot;
        final AtlasUvState gridUv = (AtlasUvState) grd;

        final float cx = CELL_SIZE * 0.5F;
        final float cy = CELL_SIZE * 0.5F;
        final float spotW = pw * 1.25F;
        final float spotH = ph * 1.25F;

        final int portraitColor = packColorFullAlpha(portrait.getColor());
        final int spotlightColor = packColorFullAlpha(spot.getColor());
        final int gridColor = packColorFullAlpha(grd.getColor());

        final RenderPipeline alphaOnly = Standard2DPipelines.texturedOrthoAlphaOnly();
        final RenderPipeline colorAll = Standard2DPipelines.texturedOrthoAll();

        final CommandEncoder encoder = Standard2DPipelines.encoderPool().acquire();
        boolean sealed = false;
        final CommandSegment segment;
        try {
            encoder.beginRenderPass(RenderPassDescriptor.builder(target)
                    .viewport(cellX, cellY, CELL_SIZE, CELL_SIZE)
                    .scissor(scX, scY, innerW, innerH)
                    .colorLoadOp(LoadOp.CLEAR)
                    .clearColor(0.0F, 0.0F, 0.0F, 0.0F)
                    .build());

            encoder.uniformMatrix4f(alphaOnly, "uMvp", ORTHO_CELL);
            emitCenteredQuad(encoder, alphaOnly, BLEND_MASK_PORTRAIT, portraitTexId,
                    cx, cy, pw, ph, portrait.getAngle(),
                    portraitUv.ssoptimizer$rawTexX(), portraitUv.ssoptimizer$rawTexY(),
                    portraitUv.ssoptimizer$rawTexWidth(), portraitUv.ssoptimizer$rawTexHeight(),
                    portraitColor);
            emitCenteredQuad(encoder, alphaOnly, BLEND_MASK_SPOTLIGHT, spotlightTexId,
                    cx, cy, spotW, spotH, 0.0F,
                    spotlightUv.ssoptimizer$rawTexX(), spotlightUv.ssoptimizer$rawTexY(),
                    spotlightUv.ssoptimizer$rawTexWidth(), spotlightUv.ssoptimizer$rawTexHeight(),
                    spotlightColor);

            encoder.uniformMatrix4f(colorAll, "uMvp", ORTHO_CELL);
            if (withSpotlight) {
                emitCenteredQuad(encoder, colorAll, BLEND_COMPOSITE_DST_ALPHA, spotlightTexId,
                        cx, cy, spotW, spotH, 0.0F,
                        spotlightUv.ssoptimizer$rawTexX(), spotlightUv.ssoptimizer$rawTexY(),
                        spotlightUv.ssoptimizer$rawTexWidth(), spotlightUv.ssoptimizer$rawTexHeight(),
                        spotlightColor);
            }
            emitCenteredQuad(encoder, colorAll, BLEND_COMPOSITE_DST_ALPHA, gridTexId,
                    cx - 0.5F, cy + gridShiftY, gridSize, gridSize, 0.0F,
                    gridUv.ssoptimizer$rawTexX(), gridUv.ssoptimizer$rawTexY(),
                    gridUv.ssoptimizer$rawTexWidth(), gridUv.ssoptimizer$rawTexHeight(),
                    gridColor);

            encoder.endRenderPass();
            segment = Standard2DPipelines.encoderPool().sealToPool(encoder);
            sealed = true;
        } finally {
            if (!sealed) {
                Standard2DPipelines.encoderPool().releaseUnused(encoder);
            }
        }
        Standard2DPipelines.submitSegment(segment);
    }

    public int cellContentUv(final int cell, final float[] out) {
        out[0] = contentX[cell] / (float) TEXTURE_SIZE;
        out[1] = contentY[cell] / (float) TEXTURE_SIZE;
        out[2] = contentW[cell] / (float) TEXTURE_SIZE;
        out[3] = contentH[cell] / (float) TEXTURE_SIZE;
        return (contentW[cell] << 16) | contentH[cell];
    }

    public @Nullable TextureObject compositeTexture() {
        ensureInit();
        return compositeTexture;
    }

    private void ensureInit() {
        if (initAttempted) {
            return;
        }
        synchronized (this) {
            if (initAttempted) {
                return;
            }
            initAttempted = true;
            if (!contextListenerRegistered) {
                contextListenerRegistered = true;
                BridgeSupport.registerContextRecreatedListener(this::onContextRecreated);
            }

            final InitResult result = RenderThreadExecutorImpl.shared().invokeAndWait(this::initOnRenderThread);
            if (result == null || result.textureId <= 0) {
                return;
            }

            renderTarget = result.target;
            final TextureObject tex = new TextureObject(Texture2D.TARGET_2D, result.textureId);
            tex.setTextureWidth(TEXTURE_SIZE);
            tex.setTextureHeight(TEXTURE_SIZE);
            tex.setImageWidth(TEXTURE_SIZE);
            tex.setImageHeight(TEXTURE_SIZE);
            compositeTexture = tex;

            final Sprite spot = new Sprite(TextureManager.getTexture("graphics/hud/spotlight_small.png"));
            spot.setColor(new Color(255, 255, 0));
            spotlight = spot;
            final Sprite grd = new Sprite(TextureManager.getTexture("graphics/hud/grid_small.png"));
            grd.setColor(new Color(255, 210, 0));
            grd.setBlendFunc(BlendFactor.DST_ALPHA.glFactor(), BlendFactor.ONE.glFactor());
            grid = grd;
            gridSize = grd.getWidth();

            available = true;
            LOGGER.debug("[SSOptimizer] Radar composite cache initialized via Flare2D: " + TEXTURE_SIZE + "², "
                    + CELL_COUNT + " cells of " + CELL_SIZE + "²");
        }
    }

    private @Nullable InitResult initOnRenderThread() {
        final FlareDevice device = BridgeSupport.flareDevice();
        if (!device.capabilities().framebufferObject()) {
            LOGGER.warn("[SSOptimizer] Radar composite cache disabled: FBO unsupported");
            return null;
        }
        final RenderTarget target = device.createRenderTarget(RenderTargetDescriptor.builder("radar-composite")
                .size(TEXTURE_SIZE, TEXTURE_SIZE)
                .managedColorAttachments(Texture2DDescriptor.builder("radar-composite-color")
                        .size(TEXTURE_SIZE, TEXTURE_SIZE)
                        .format(PixelFormat.RGBA8)
                        .filter(TextureFilter.LINEAR, TextureFilter.LINEAR)
                        .wrap(TextureWrap.CLAMP_TO_EDGE, TextureWrap.CLAMP_TO_EDGE)
                        .build())
                .build());
        final CommandEncoder encoder = Standard2DPipelines.encoderPool().acquire();
        boolean sealed = false;
        try {
            encoder.beginRenderPass(RenderPassDescriptor.builder(target)
                    .colorLoadOp(LoadOp.CLEAR)
                    .clearColor(0.0F, 0.0F, 0.0F, 0.0F)
                    .build());
            encoder.endRenderPass();
            final CommandSegment initSegment = Standard2DPipelines.encoderPool().sealToPool(encoder);
            sealed = true;
            BridgeSupport.flareHost().execute(initSegment);
        } catch (RuntimeException failure) {
            LOGGER.warn("[SSOptimizer] Radar composite cache disabled: framebuffer initialization failed", failure);
            device.destroyRenderTarget(target);
            return null;
        } finally {
            if (!sealed) {
                Standard2DPipelines.encoderPool().releaseUnused(encoder);
            }
        }
        final int textureId = target.colorAttachmentTextureId(0);
        if (textureId <= 0) {
            LOGGER.warn("[SSOptimizer] Radar composite cache disabled: managed color attachment unavailable");
            device.destroyRenderTarget(target);
            return null;
        }
        return new InitResult(target, textureId);
    }

    private void onContextRecreated() {
        final RenderTarget oldTarget;
        synchronized (this) {
            oldTarget = renderTarget;
            available = false;
            initAttempted = false;
            renderTarget = null;
            compositeTexture = null;
            cells = new CellPool(CELL_COUNT, System::nanoTime);
        }
        if (oldTarget != null) {
            BridgeSupport.flareDevice().destroyRenderTarget(oldTarget);
        }
    }

    private static int resolveSpriteTextureId(final @Nullable Sprite sprite) {
        if (sprite == null) {
            return 0;
        }
        final AtlasUvState atlas = (AtlasUvState) sprite;
        final TextureObject rawTex = atlas.ssoptimizer$rawTexture();
        if (rawTex == null) {
            return 0;
        }
        if (rawTex.getClass() == TextureObject.class) {
            return atlas.ssoptimizer$resolveSpriteTextureId();
        }
        atlas.ssoptimizer$ensureAtlasRemapped("radarBake");
        rawTex.bind();
        return BridgeSupport.currentRecordingTexture2d();
    }

    private static int packColorFullAlpha(final @Nullable Color color) {
        if (color == null) {
            return 0xFFFFFFFF;
        }
        return Standard2DPipelines.packAbgr(color.getRed(), color.getGreen(), color.getBlue(), color.getAlpha());
    }

    private static void emitCenteredQuad(final CommandEncoder encoder,
                                         final RenderPipeline pipeline,
                                         final BlendMode blendMode,
                                         final int textureId,
                                         final float cx, final float cy,
                                         final float width, final float height,
                                         final float angleDeg,
                                         final float u0, final float v0,
                                         final float texWidth, final float texHeight,
                                         final int abgr) {
        final float u1 = u0 + texWidth;
        final float v1 = v0 + texHeight;
        final float hw = width * 0.5F;
        final float hh = height * 0.5F;
        final float ux;
        final float uy;
        final float vx;
        final float vy;
        if (angleDeg == 0.0F) {
            ux = width;
            uy = 0.0F;
            vx = 0.0F;
            vy = height;
        } else {
            final double rad = Math.toRadians(angleDeg);
            final float cos = (float) Math.cos(rad);
            final float sin = (float) Math.sin(rad);
            ux = width * cos;
            uy = width * sin;
            vx = -height * sin;
            vy = height * cos;
        }
        final float ox = cx - (ux * 0.5F + vx * 0.5F);
        final float oy = cy - (uy * 0.5F + vy * 0.5F);
        encoder.drawQuads(pipeline, blendMode, textureId, 1, (dst, off) -> {
            writeVertex(dst, off, ox, oy, u0, v0, abgr);
            writeVertex(dst, off + 20, ox + vx, oy + vy, u0, v1, abgr);
            writeVertex(dst, off + 40, ox + ux + vx, oy + uy + vy, u1, v1, abgr);
            writeVertex(dst, off + 60, ox + ux, oy + uy, u1, v0, abgr);
        });
    }

    private static void writeVertex(final ByteBuffer dst, final int offset,
                                    final float x, final float y,
                                    final float u, final float v,
                                    final int abgr) {
        dst.putFloat(offset, x);
        dst.putFloat(offset + 4, y);
        dst.putFloat(offset + 8, u);
        dst.putFloat(offset + 12, v);
        dst.putInt(offset + 16, abgr);
    }

    private static float[] createOrthoCellMatrix() {
        final float[] m = new float[16];
        m[0] = 2.0F / CELL_SIZE;
        m[5] = 2.0F / CELL_SIZE;
        m[10] = -2.0F / 2000.0F;
        m[12] = -1.0F;
        m[13] = -1.0F;
        m[15] = 1.0F;
        return m;
    }

    private record InitResult(RenderTarget target, int textureId) {
    }

}
