package github.kasuminova.ssoptimizer.common.render.atlas;

import com.fs.graphics.TextureObject;
import org.jspecify.annotations.Nullable;

public interface AtlasUvState {

    boolean ssoptimizer$isAtlasRemapped();

    int ssoptimizer$atlasTextureId();

    float ssoptimizer$atlasInsetU();

    float ssoptimizer$atlasInsetV();

    boolean ssoptimizer$ensureAtlasRemapped(String renderMethod);

    int ssoptimizer$resolveSpriteTextureId();

    /**
     * 纯只读查询精灵对应的显存纹理句柄（命中图集返回图集句柄，否则检查驻留句柄）。
     * 纹理为空返回 0；尚未校验图集映射、属于自定义纹理子类或纹理未驻留时返回 -1（需回退主线程预热）。
     */
    int ssoptimizer$peekSpriteTextureId(long expectedContextGen);

    @Nullable
    TextureObject ssoptimizer$rawTexture();

    float ssoptimizer$rawTexX();

    float ssoptimizer$rawTexY();

    float ssoptimizer$rawTexWidth();

    float ssoptimizer$rawTexHeight();

    float ssoptimizer$originTexX();

    float ssoptimizer$originTexY();

    float ssoptimizer$originTexWidth();

    float ssoptimizer$originTexHeight();

    void ssoptimizer$adoptClonedAtlasState(SpriteAtlasState state);

}
