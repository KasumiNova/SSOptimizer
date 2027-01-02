package github.kasuminova.ssoptimizer.common.render.decal;

import com.fs.graphics.TextureObject;
import com.fs.starfarer.renderers.damage.ShipDamageDecal;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import java.util.ArrayList;

public final class DecalRendererData {

    public final ArrayList<ShipDamageDecal> decalList = new ArrayList<>();

    public final Int2ObjectOpenHashMap<ShipDamageDecal> decalByCell = new Int2ObjectOpenHashMap<>();

    public TextureObject baseTexture;
    public TextureObject glowTexture;
    public boolean       additiveBlend;
    public float         pendingOffscreenDt;
    public boolean       renderedRecently;

}
