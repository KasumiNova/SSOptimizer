package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.TextureObject;
import github.kasuminova.flare2d.bridge.opengl.batch.VertexStream;
import github.kasuminova.flare2d.bridge.opengl.sprite.SpriteBatchBridge;
import github.kasuminova.flare2d.bridge.opengl.sprite.SpriteStreamEmitter;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RecordingContext;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvMapper;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.common.render.decal.DecalMath;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.awt.Color;

@Mixin(targets = GameClassNames.SPRITE_DOTTED)
public abstract class SpriteMixin implements SpriteStreamEmitter {

    @Shadow(remap = false)
    protected TextureObject texture;

    @Shadow(remap = false)
    private boolean texClamp;

    @Shadow(remap = false)
    private int offsetX;

    @Shadow(remap = false)
    private int offsetY;

    @Shadow(remap = false)
    protected float width;

    @Shadow(remap = false)
    protected float height;

    @Shadow(remap = false)
    private float centerX;

    @Shadow(remap = false)
    private float centerY;

    @Shadow(remap = false)
    protected float angle;

    @Shadow(remap = false)
    protected Color color;

    @Shadow(remap = false)
    private float alphaMult;

    @Shadow(remap = false)
    private int blendSrc;

    @Shadow(remap = false)
    private int blendDest;

    @Shadow(remap = false)
    protected float texX;

    @Shadow(remap = false)
    protected float texY;

    @Shadow(remap = false)
    protected float texWidth;

    @Shadow(remap = false)
    protected float texHeight;

    @Shadow(remap = false)
    public abstract void setAlphaMult(float alphaMult);

    @Shadow(remap = false)
    public abstract void setColor(Color color);

    @Shadow(remap = false)
    public abstract void setBlendFunc(int src, int dest);

    @Shadow(remap = false)
    public abstract void renderAtCenter(float x, float y);

    @Overwrite(remap = false)
    public void render(float x, float y) {
        if (texture == null) {
            return;
        }
        final int textureId;
        final boolean emitBindTexture;
        if (texture.getClass() != TextureObject.class) {
            ((AtlasUvState) this).ssoptimizer$ensureAtlasRemapped("render");
            texture.bind();
            textureId = 0;
            emitBindTexture = false;
        } else {
            textureId = ((AtlasUvState) this).ssoptimizer$resolveSpriteTextureId();
            emitBindTexture = true;
        }
        final float w = width;
        final float h = height;
        final boolean hasCenter = centerX != -1.0f && centerY != -1.0f;
        ssoptimizer$emit(textureId, emitBindTexture, texClamp,
                x + offsetX, y + offsetY, w, h,
                hasCenter ? centerX : w * 0.5f,
                hasCenter ? centerY : h * 0.5f,
                texX, texY, texWidth, texHeight);
    }

    @Overwrite(remap = false)
    public void renderNoBind(float x, float y) {
        if (texture == null) {
            return;
        }
        final AtlasUvState atlas = (AtlasUvState) this;
        final boolean remapped = atlas.ssoptimizer$ensureAtlasRemapped("renderNoBind");
        final boolean useAtlasUv = remapped && ssoptimizer$isAtlasTextureBound(atlas);
        final float u = useAtlasUv ? texX : atlas.ssoptimizer$originTexX();
        final float v = useAtlasUv ? texY : atlas.ssoptimizer$originTexY();
        final float tw = useAtlasUv ? texWidth : atlas.ssoptimizer$originTexWidth();
        final float th = useAtlasUv ? texHeight : atlas.ssoptimizer$originTexHeight();
        final float w = width;
        final float h = height;
        final boolean hasCenter = centerX != -1.0f && centerY != -1.0f;
        ssoptimizer$emit(0, false, texClamp,
                x + offsetX, y + offsetY, w, h,
                hasCenter ? centerX : w * 0.5f,
                hasCenter ? centerY : h * 0.5f,
                u, v, tw, th);
    }

    @Overwrite(remap = false)
    public void renderRegion(float x, float y, float regionX, float regionY,
                             float regionWidth, float regionHeight, boolean bindTexture) {
        if (texture == null) {
            return;
        }
        final AtlasUvState atlas = (AtlasUvState) this;
        final boolean allowAtlas = AtlasUvMapper.isRegionWithinUnitBounds(
                regionX, regionY, regionWidth, regionHeight);
        final int textureId;
        final boolean useAtlasUv;
        final boolean emitBindTexture;
        if (bindTexture && texture.getClass() != TextureObject.class) {
            atlas.ssoptimizer$ensureAtlasRemapped("renderRegion");
            texture.bind();
            textureId = 0;
            useAtlasUv = false;
            emitBindTexture = false;
        } else if (bindTexture) {
            if (allowAtlas) {
                textureId = atlas.ssoptimizer$resolveSpriteTextureId();
                useAtlasUv = atlas.ssoptimizer$isAtlasRemapped();
            } else {
                // 区域超出 [0, 1] 依赖 GL_REPEAT 平铺采样，不能在图集子区域上采样，切回原独立纹理与原始 UV。
                textureId = texture.getTextureId();
                useAtlasUv = false;
            }
            emitBindTexture = true;
        } else {
            final boolean remapped = atlas.ssoptimizer$ensureAtlasRemapped("renderRegion");
            useAtlasUv = allowAtlas && remapped && ssoptimizer$isAtlasTextureBound(atlas);
            textureId = 0;
            emitBindTexture = false;
        }
        final float baseTexW = useAtlasUv ? texWidth : atlas.ssoptimizer$originTexWidth();
        final float baseTexH = useAtlasUv ? texHeight : atlas.ssoptimizer$originTexHeight();
        final float insetU = useAtlasUv ? atlas.ssoptimizer$atlasInsetU() : 0.001f;
        final float insetV = useAtlasUv ? atlas.ssoptimizer$atlasInsetV() : 0.001f;

        float u0 = regionX * baseTexW + insetU;
        float v0 = regionY * baseTexH + insetV;
        float u1 = (regionX + regionWidth) * baseTexW - insetU;
        float v1 = (regionY + regionHeight) * baseTexH - insetV;
        if (useAtlasUv) {
            u0 += texX;
            u1 += texX;
            v0 += texY;
            v1 += texY;
        }
        final float w = width;
        final float h = height;
        final boolean hasCenter = centerX != -1.0f && centerY != -1.0f;
        final float pivotX = hasCenter ? centerX : w * 0.5f;
        final float pivotY = hasCenter ? centerY : h * 0.5f;
        final float subWidth = regionWidth * w;
        final float subHeight = regionHeight * h;

        ssoptimizer$emit(textureId, emitBindTexture, false,
                x + offsetX + (w - subWidth) * 0.5f,
                y + offsetY + (h - subHeight) * 0.5f,
                subWidth, subHeight,
                pivotX - regionX * w,
                pivotY - regionY * h,
                u0, v0, u1 - u0, v1 - v0);
    }

    @Unique
    private static boolean ssoptimizer$isAtlasTextureBound(final AtlasUvState atlas) {
        final int atlasTexId = atlas.ssoptimizer$atlasTextureId();
        if (atlasTexId <= 0) {
            return false;
        }
        final int boundTexId = BridgeSupport.currentRecordingTexture2dOrUnknown();
        // 绑定状态未知（如 glCallList / glPopAttrib 后）时保持图集 UV，仅在明确绑定非图集纹理时切回原始 UV。
        return boundTexId < 0 || boundTexId == atlasTexId;
    }

    @Unique
    private void ssoptimizer$emit(int textureId, boolean bindTexture, boolean clamp,
                                  float x, float y, float w, float h, float cx, float cy,
                                  float u, float v, float tw, float th) {
        final Color drawColor = color;
        final int rgba = (drawColor.getRed() << 24)
                | (drawColor.getGreen() << 16)
                | (drawColor.getBlue() << 8)
                | ((int) (drawColor.getAlpha() * alphaMult) & 0xFF);
        SpriteBatchBridge.streamSprite(textureId, bindTexture, clamp, rgba, blendSrc, blendDest,
                x, y, w, h, cx, cy, angle, u, v, tw, th);
    }

    @Override
    public int ssoptimizer$emitCenterWithAlpha(
            final RecordingContext batchCtx, final float alphaMultOverride,
            final int blendSrcOverride, final int blendDestOverride,
            final float xOff, final float yOff, final int lastTexId) {
        if (texture == null) {
            return lastTexId;
        }
        if (batchCtx == null || texture.getClass() != TextureObject.class) {
            setAlphaMult(alphaMultOverride);
            setBlendFunc(blendSrcOverride, blendDestOverride);
            renderAtCenter(xOff, yOff);
            return UNTRACKED_TEX_ID;
        }
        final Color drawColor = color;
        final int rgba = (drawColor.getRed() << 24)
                | (drawColor.getGreen() << 16)
                | (drawColor.getBlue() << 8)
                | ((int) (drawColor.getAlpha() * alphaMultOverride) & 0xFF);
        return ssoptimizer$appendCenterToBatch(batchCtx, rgba, blendSrcOverride, blendDestOverride,
                xOff, yOff, lastTexId);
    }

    @Override
    public int ssoptimizer$emitCenterWithGlow(
            final RecordingContext batchCtx, final int glowLevel,
            final int blendSrcOverride, final int blendDestOverride,
            final float xOff, final float yOff, final int lastTexId) {
        if (texture == null) {
            return lastTexId;
        }
        if (batchCtx == null || texture.getClass() != TextureObject.class) {
            setColor(DecalMath.glowColor(glowLevel));
            setBlendFunc(blendSrcOverride, blendDestOverride);
            renderAtCenter(xOff, yOff);
            return UNTRACKED_TEX_ID;
        }
        final int baseRgba = DecalMath.glowRgba(glowLevel);
        final int rgba = alphaMult == 1.0f
                ? baseRgba
                : (baseRgba & 0xFFFFFF00) | ((int) (glowLevel * alphaMult) & 0xFF);
        return ssoptimizer$appendCenterToBatch(batchCtx, rgba, blendSrcOverride, blendDestOverride,
                xOff, yOff, lastTexId);
    }

    @Unique
    private int ssoptimizer$appendCenterToBatch(
            final RecordingContext batchCtx, final int rgba,
            final int blendSrcOverride, final int blendDestOverride,
            final float xOff, final float yOff, final int lastTexId) {
        final int texId = ((AtlasUvState) this).ssoptimizer$resolveSpriteTextureId();
        int nextLastTexId = lastTexId;
        if (nextLastTexId != texId) {
            SpriteBatchBridge.recordBatchState(batchCtx, true, texId, blendSrcOverride, blendDestOverride);
            nextLastTexId = texId;
        }
        final int flags = VertexStream.SPRITE_FLAG_BIND_TEXTURE
                | (texClamp ? VertexStream.SPRITE_FLAG_CLAMP : 0);
        final float w = width;
        final float h = height;
        final boolean hasCenter = centerX != -1.0f && centerY != -1.0f;
        SpriteBatchBridge.appendBatchItem(batchCtx, flags, texId, rgba, blendSrcOverride, blendDestOverride,
                xOff - w * 0.5f + offsetX, yOff - h * 0.5f + offsetY, w, h,
                hasCenter ? centerX : w * 0.5f,
                hasCenter ? centerY : h * 0.5f,
                angle, texX, texY, texWidth, texHeight);
        return nextLastTexId;
    }

}
