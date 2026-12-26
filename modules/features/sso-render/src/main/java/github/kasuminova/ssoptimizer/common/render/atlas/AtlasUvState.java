package github.kasuminova.ssoptimizer.common.render.atlas;

import com.fs.graphics.TextureObject;

public interface AtlasUvState {
    boolean ssoptimizer$isAtlasRemapped();

    float ssoptimizer$atlasInsetU();

    float ssoptimizer$atlasInsetV();

    boolean ssoptimizer$ensureAtlasRemapped(String renderMethod);

    int ssoptimizer$resolveSpriteTextureId();

    TextureObject ssoptimizer$rawTexture();

    float ssoptimizer$rawTexX();

    float ssoptimizer$rawTexY();

    float ssoptimizer$rawTexWidth();

    float ssoptimizer$rawTexHeight();
}
