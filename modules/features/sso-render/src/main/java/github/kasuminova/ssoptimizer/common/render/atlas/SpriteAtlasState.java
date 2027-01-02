package github.kasuminova.ssoptimizer.common.render.atlas;

import com.fs.graphics.TextureObject;
import org.jspecify.annotations.Nullable;

public final class SpriteAtlasState {

    public final Object owner;

    public boolean atlasRemapped;
    public float   atlasInsetU;
    public float   atlasInsetV;

    public boolean atlasOriginCached;
    public float   atlasOriginTexX;
    public float   atlasOriginTexY;
    public float   atlasOriginTexWidth;
    public float   atlasOriginTexHeight;
    public float   atlasLastTexX;
    public float   atlasLastTexY;
    public float   atlasLastTexWidth;
    public float   atlasLastTexHeight;

    public float atlasOriginU;
    public float atlasOriginV;
    public float atlasScaleU;
    public float atlasScaleV;

    public @Nullable String diagCheckedPath;
    public boolean          diagAtlased;

    public int atlasTextureId;

    public @Nullable TextureObject checkedTexture;

    public SpriteAtlasState(final Object owner) {
        this.owner = owner;
    }

    public SpriteAtlasState copyFor(final Object newOwner) {
        final SpriteAtlasState copy = new SpriteAtlasState(newOwner);
        copy.atlasRemapped = this.atlasRemapped;
        copy.atlasInsetU = this.atlasInsetU;
        copy.atlasInsetV = this.atlasInsetV;
        copy.atlasOriginCached = this.atlasOriginCached;
        copy.atlasOriginTexX = this.atlasOriginTexX;
        copy.atlasOriginTexY = this.atlasOriginTexY;
        copy.atlasOriginTexWidth = this.atlasOriginTexWidth;
        copy.atlasOriginTexHeight = this.atlasOriginTexHeight;
        copy.atlasLastTexX = this.atlasLastTexX;
        copy.atlasLastTexY = this.atlasLastTexY;
        copy.atlasLastTexWidth = this.atlasLastTexWidth;
        copy.atlasLastTexHeight = this.atlasLastTexHeight;
        copy.atlasOriginU = this.atlasOriginU;
        copy.atlasOriginV = this.atlasOriginV;
        copy.atlasScaleU = this.atlasScaleU;
        copy.atlasScaleV = this.atlasScaleV;
        copy.diagCheckedPath = this.diagCheckedPath;
        copy.diagAtlased = this.diagAtlased;
        copy.atlasTextureId = this.atlasTextureId;
        copy.checkedTexture = this.checkedTexture;
        return copy;
    }

}
