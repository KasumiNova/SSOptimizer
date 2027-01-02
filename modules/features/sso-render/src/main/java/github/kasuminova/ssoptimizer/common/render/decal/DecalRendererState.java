package github.kasuminova.ssoptimizer.common.render.decal;

import com.fs.graphics.TextureObject;
import com.fs.starfarer.renderers.damage.ShipDamageDecal;
import github.kasuminova.flare2d.state.BlendMode;
import org.jspecify.annotations.Nullable;

import java.util.List;

public interface DecalRendererState {

    List<ShipDamageDecal> ssoptimizer$getDecals();

    @Nullable
    TextureObject ssoptimizer$getBaseTexture();

    @Nullable
    TextureObject ssoptimizer$getGlowTexture();

    BlendMode ssoptimizer$getBaseBlendMode();

    void ssoptimizer$prepareForRender();

}
