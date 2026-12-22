package github.kasuminova.ssoptimizer.common.render.decal;

import com.fs.graphics.TextureObject;
import com.fs.starfarer.renderers.damage.ShipDamageDecal;

import java.util.List;

public interface DecalRendererState {
    List<ShipDamageDecal> ssoptimizer$getDecals();

    TextureObject ssoptimizer$getBaseTexture();

    TextureObject ssoptimizer$getGlowTexture();

    int ssoptimizer$getBaseBlendSrc();

    int ssoptimizer$getBaseBlendDst();

    void ssoptimizer$prepareForRender();
}
