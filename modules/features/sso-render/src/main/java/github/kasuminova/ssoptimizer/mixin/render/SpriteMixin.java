package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.TextureObject;
import github.kasuminova.ssoptimizer.bridge.opengl.GL11;
import github.kasuminova.ssoptimizer.common.render.atlas.AtlasUvState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.awt.Color;

@Mixin(targets = GameClassNames.SPRITE_DOTTED)
public abstract class SpriteMixin {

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
        ((AtlasUvState) this).ssoptimizer$ensureAtlasRemapped("renderNoBind");
        final float w = width;
        final float h = height;
        final boolean hasCenter = centerX != -1.0f && centerY != -1.0f;
        ssoptimizer$emit(0, false, texClamp,
                x + offsetX, y + offsetY, w, h,
                hasCenter ? centerX : w * 0.5f,
                hasCenter ? centerY : h * 0.5f,
                texX, texY, texWidth, texHeight);
    }

    @Overwrite(remap = false)
    public void renderRegion(float x, float y, float regionX, float regionY,
                             float regionWidth, float regionHeight, boolean bindTexture) {
        if (texture == null) {
            return;
        }
        final AtlasUvState atlas = (AtlasUvState) this;
        final int textureId;
        final boolean remapped;
        final boolean emitBindTexture;
        if (bindTexture && texture.getClass() != TextureObject.class) {
            remapped = atlas.ssoptimizer$ensureAtlasRemapped("renderRegion");
            texture.bind();
            textureId = 0;
            emitBindTexture = false;
        } else if (bindTexture) {
            textureId = atlas.ssoptimizer$resolveSpriteTextureId();
            remapped = atlas.ssoptimizer$isAtlasRemapped();
            emitBindTexture = true;
        } else {
            remapped = atlas.ssoptimizer$ensureAtlasRemapped("renderRegion");
            textureId = 0;
            emitBindTexture = false;
        }
        final float insetU = remapped ? atlas.ssoptimizer$atlasInsetU() : 0.001f;
        final float insetV = remapped ? atlas.ssoptimizer$atlasInsetV() : 0.001f;

        float u0 = regionX * texWidth + insetU;
        float v0 = regionY * texHeight + insetV;
        float u1 = (regionX + regionWidth) * texWidth - insetU;
        float v1 = (regionY + regionHeight) * texHeight - insetV;
        if (remapped) {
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
    private void ssoptimizer$emit(int textureId, boolean bindTexture, boolean clamp,
                                  float x, float y, float w, float h, float cx, float cy,
                                  float u, float v, float tw, float th) {
        final Color drawColor = color;
        final int rgba = (drawColor.getRed() << 24)
                | (drawColor.getGreen() << 16)
                | (drawColor.getBlue() << 8)
                | ((int) (drawColor.getAlpha() * alphaMult) & 0xFF);
        GL11.streamSprite(textureId, bindTexture, clamp, rgba, blendSrc, blendDest,
                x, y, w, h, cx, cy, angle, u, v, tw, th);
    }
}
