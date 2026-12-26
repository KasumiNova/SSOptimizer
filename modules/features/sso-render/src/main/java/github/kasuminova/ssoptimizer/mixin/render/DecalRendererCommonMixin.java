package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.SpriteBatch;
import com.fs.graphics.TextureManager;
import com.fs.graphics.TextureObject;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.entities.ship.ArmorGrid;
import com.fs.starfarer.renderers.damage.DamageDecal;
import com.fs.starfarer.renderers.damage.ShipDamageDecal;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.ssoptimizer.common.render.decal.DecalRendererState;
import github.kasuminova.ssoptimizer.common.render.decal.ShipDamageDecalState;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

@Mixin(targets = GameClassNames.DECAL_RENDERER_DOTTED)
public abstract class DecalRendererCommonMixin implements DecalRendererState {
    @Unique
    private static final float VIEWPORT_MARGIN = 300.0f;

    @Shadow(remap = false)
    private Ship ship;

    @Shadow(remap = false)
    private float decalScale;

    @Shadow(remap = false)
    private ArmorGrid armorGrid;

    @Shadow(remap = false)
    private HashMap<String, ShipDamageDecal> decalMap;

    @Shadow(remap = false)
    private List<SpriteBatch> spriteBatches;

    @Shadow(remap = false)
    private List<SpriteBatch> glowBatches;

    @Shadow(remap = false)
    private boolean initialized;

    @Shadow(remap = false)
    private float hpFraction;

    @Shadow(remap = false)
    private String makeCellKey(int x, int y) {
        throw new AssertionError();
    }

    @Shadow(remap = false)
    public abstract void dispose();

    @Unique
    private final ArrayList<ShipDamageDecal> ssoptimizer$decalList = new ArrayList<>();

    @Unique
    private final Int2ObjectOpenHashMap<ShipDamageDecal> ssoptimizer$decalByCell = new Int2ObjectOpenHashMap<>();

    @Unique
    private TextureObject ssoptimizer$baseTexture;

    @Unique
    private TextureObject ssoptimizer$glowTexture;

    @Unique
    private int ssoptimizer$baseBlendSrc = BlendFactor.SRC_ALPHA.glFactor();

    @Unique
    private int ssoptimizer$baseBlendDst = BlendFactor.ONE_MINUS_SRC_ALPHA.glFactor();

    @Unique
    private float ssoptimizer$pendingOffscreenDt;

    @Unique
    private boolean ssoptimizer$renderedRecently;

    @Overwrite(remap = false)
    private void initBatchesInternal() {
        if (this.initialized) {
            return;
        }
        this.initialized = true;
        this.dispose();
        this.ssoptimizer$baseTexture = TextureManager.getTexture(
                this.ship.getHullStyle().getDamageDecalSheet());
        this.ssoptimizer$glowTexture = TextureManager.getTexture(
                this.ship.getHullStyle().getDamageDecalGlowSheet());
        this.ssoptimizer$baseBlendSrc = BlendFactor.SRC_ALPHA.glFactor();
        this.ssoptimizer$baseBlendDst = BlendFactor.ONE_MINUS_SRC_ALPHA.glFactor();
    }

    @Overwrite(remap = false)
    public void clearAndReinit() {
        this.decalMap.clear();
        this.ssoptimizer$decalList.clear();
        this.ssoptimizer$decalByCell.clear();
        this.ssoptimizer$pendingOffscreenDt = 0.0f;
        this.initialized = false;
        this.initBatchesInternal();
    }

    @Overwrite(remap = false)
    public void setNormalBlend() {
        final int src = BlendFactor.SRC_ALPHA.glFactor();
        final int dst = BlendFactor.ONE_MINUS_SRC_ALPHA.glFactor();
        this.ssoptimizer$baseBlendSrc = src;
        this.ssoptimizer$baseBlendDst = dst;
        for (int i = 0, n = this.spriteBatches.size(); i < n; i++) {
            this.spriteBatches.get(i).setBlendFunc(src, dst);
        }
    }

    @Overwrite(remap = false)
    public void setAdditiveBlend() {
        final int src = BlendFactor.SRC_ALPHA.glFactor();
        final int dst = BlendFactor.ONE.glFactor();
        this.ssoptimizer$baseBlendSrc = src;
        this.ssoptimizer$baseBlendDst = dst;
        for (int i = 0, n = this.spriteBatches.size(); i < n; i++) {
            this.spriteBatches.get(i).setBlendFunc(src, dst);
        }
    }

    @Overwrite(remap = false)
    private ShipDamageDecal createDecal(final int x, final int y, final boolean unused) {
        if (!this.initialized || this.armorGrid.getGridWidth() * this.armorGrid.getGridHeight() <= 0) {
            return null;
        }
        final float cellSize = this.armorGrid.getGridSize();
        final float leftX = -cellSize * this.armorGrid.getLeftOf();
        final float bottomY = -cellSize * this.armorGrid.getBelow();

        ShipDamageDecal.DecalType type = ShipDamageDecal.DecalType.CRACKS;
        if (DamageDecal.random.nextFloat() > 0.75f) {
            type = ShipDamageDecal.DecalType.HOLES;
        }
        if (DamageDecal.random.nextFloat() > 0.75f) {
            type = ShipDamageDecal.DecalType.BURNS;
        }

        final SpriteBatch.BatchQuad quad1 = new SpriteBatch.BatchQuad(null);
        final SpriteBatch.BatchQuad quad2 = new SpriteBatch.BatchQuad(null);
        final float cx = leftX + x * cellSize + cellSize * 0.5f;
        final float cy = bottomY + y * cellSize + cellSize * 0.5f;
        final ShipDamageDecal decal = new ShipDamageDecal(
                quad1, quad2, type, this.decalScale, cx, cy, x, y, cellSize);

        final int packedKey = ssoptimizer$packCellKey(x, y);
        final ShipDamageDecal previous = this.ssoptimizer$decalByCell.put(packedKey, decal);
        if (previous != null) {
            final int prevIdx = this.ssoptimizer$decalList.indexOf(previous);
            if (prevIdx >= 0) {
                this.ssoptimizer$decalList.set(prevIdx, decal);
            } else {
                this.ssoptimizer$decalList.add(decal);
            }
        } else {
            this.ssoptimizer$decalList.add(decal);
        }
        this.decalMap.put(this.makeCellKey(x, y), decal);
        return decal;
    }

    @Overwrite(remap = false)
    public ShipDamageDecal getDecal(final int x, final int y, final boolean createIfMissing) {
        final int packedKey = ssoptimizer$packCellKey(x, y);
        ShipDamageDecal decal = this.ssoptimizer$decalByCell.get(packedKey);
        if (decal == null && createIfMissing) {
            decal = this.createDecal(x, y, true);
        }
        return decal;
    }

    @Overwrite(remap = false)
    public void armorCellDamaged(
            final int x, final int y, final Vector2f loc, final float damage,
            final boolean isBeam, final float unused1, final float unused2, final float unused3) {
        if (x <= 1 || y <= 1
                || x >= this.armorGrid.getGridWidth() - 2
                || y >= this.armorGrid.getGridHeight() - 2) {
            return;
        }
        final float armorFrac = this.armorGrid.getArmorFraction(x, y);
        if (armorFrac >= 0.9f) {
            return;
        }
        // 受击前先结算累积的屏幕外时间，避免旧延迟扣减刚产生的新辉光。
        if (this.ssoptimizer$pendingOffscreenDt > 0.0f) {
            ssoptimizer$flushOffscreenCatchUp();
        }
        final int packedKey = ssoptimizer$packCellKey(x, y);
        ShipDamageDecal decal = this.ssoptimizer$decalByCell.get(packedKey);
        if (decal == null) {
            decal = this.createDecal(x, y, isBeam);
        }
        if (decal != null) {
            final float add = 255.0f * damage / this.armorGrid.getMaxArmorInCell();
            decal.addBrightness(add);
            decal.setOpacity(armorFrac);
        }
    }

    @Overwrite(remap = false)
    public void advance(final float dt) {
        final float maxHp = this.ship.getMaxHitpoints();
        float frac = maxHp > 0.0f ? this.ship.getHitpoints() / maxHp : 0.0f;
        if (frac < 0.0f) {
            frac = 0.0f;
        } else if (frac > 1.0f) {
            frac = 1.0f;
        }
        this.hpFraction = frac;

        final int count = this.ssoptimizer$decalList.size();
        if (count == 0) {
            return;
        }
        if (!ssoptimizer$isNearViewport()) {
            this.ssoptimizer$pendingOffscreenDt += dt;
            return;
        }

        final boolean isLiveFighter = this.ship.isFighter() && !this.ship.isHulk();
        if (this.ssoptimizer$pendingOffscreenDt > 0.0f) {
            final float catchUp = this.ssoptimizer$pendingOffscreenDt;
            this.ssoptimizer$pendingOffscreenDt = 0.0f;
            for (int i = 0; i < count; i++) {
                ((ShipDamageDecalState) this.ssoptimizer$decalList.get(i))
                        .ssoptimizer$catchUpOffscreen(catchUp, frac, isLiveFighter);
            }
        }
        for (int i = 0; i < count; i++) {
            ((ShipDamageDecalState) this.ssoptimizer$decalList.get(i))
                    .ssoptimizer$advance(dt, frac, isLiveFighter);
        }
    }

    @Override
    public List<ShipDamageDecal> ssoptimizer$getDecals() {
        return this.ssoptimizer$decalList;
    }

    @Override
    public TextureObject ssoptimizer$getBaseTexture() {
        if (this.ssoptimizer$baseTexture == null && this.ship != null) {
            this.ssoptimizer$baseTexture = TextureManager.getTexture(
                    this.ship.getHullStyle().getDamageDecalSheet());
        }
        return this.ssoptimizer$baseTexture;
    }

    @Override
    public TextureObject ssoptimizer$getGlowTexture() {
        if (this.ssoptimizer$glowTexture == null && this.ship != null) {
            this.ssoptimizer$glowTexture = TextureManager.getTexture(
                    this.ship.getHullStyle().getDamageDecalGlowSheet());
        }
        return this.ssoptimizer$glowTexture;
    }

    @Override
    public int ssoptimizer$getBaseBlendSrc() {
        return this.ssoptimizer$baseBlendSrc;
    }

    @Override
    public int ssoptimizer$getBaseBlendDst() {
        return this.ssoptimizer$baseBlendDst;
    }

    @Override
    public void ssoptimizer$prepareForRender() {
        this.ssoptimizer$renderedRecently = true;
        if (this.ssoptimizer$pendingOffscreenDt > 0.0f) {
            ssoptimizer$flushOffscreenCatchUp();
        }
    }

    @Unique
    private void ssoptimizer$flushOffscreenCatchUp() {
        final float catchUp = this.ssoptimizer$pendingOffscreenDt;
        this.ssoptimizer$pendingOffscreenDt = 0.0f;
        final int count = this.ssoptimizer$decalList.size();
        if (count == 0) {
            return;
        }
        final boolean isLiveFighter = this.ship.isFighter() && !this.ship.isHulk();
        final float frac = this.hpFraction;
        for (int i = 0; i < count; i++) {
            ((ShipDamageDecalState) this.ssoptimizer$decalList.get(i))
                    .ssoptimizer$catchUpOffscreen(catchUp, frac, isLiveFighter);
        }
    }

    @Unique
    private boolean ssoptimizer$isNearViewport() {
        if (this.ssoptimizer$renderedRecently) {
            this.ssoptimizer$renderedRecently = false;
            return true;
        }
        if (!CombatEngine.hasInstance()) {
            return true;
        }
        final CombatEngine engine = CombatEngine.getInstance();
        if (engine == null) {
            return true;
        }
        final CombatViewport viewport = engine.getViewport();
        if (viewport == null) {
            return true;
        }
        final Vector2f loc = this.ship.getLocation();
        if (loc == null) {
            return true;
        }
        return viewport.isNearViewport(loc, this.ship.getCollisionRadius() + VIEWPORT_MARGIN);
    }

    @Unique
    private static int ssoptimizer$packCellKey(final int x, final int y) {
        return (y << 16) | (x & 0xFFFF);
    }
}
