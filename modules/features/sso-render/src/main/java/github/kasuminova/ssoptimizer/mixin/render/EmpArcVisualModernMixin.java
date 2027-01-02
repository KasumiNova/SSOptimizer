package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.systems.EmpArcVisual;
import com.fs.starfarer.combat.systems.EmpSystem;
import com.fs.starfarer.loading.specs.WeaponSlot;
import com.fs.starfarer.prototype.Utils;
import com.fs.starfarer.renderers.damage.Flicker;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.EmpArcModernEncoder;
import github.kasuminova.ssoptimizer.common.render.entity.EmpArcModernEntity;
import github.kasuminova.ssoptimizer.common.render.entity.ModernEntityKind;
import github.kasuminova.ssoptimizer.common.render.entity.ModernRenderOutcome;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * 为原版 {@link EmpArcVisual} 接入无副作用现代并行渲染接口，不修改原版 {@code render} 方法。
 */
@Mixin(targets = GameClassNames.EMP_ARC_VISUAL_DOTTED, remap = false)
public abstract class EmpArcVisualModernMixin implements EmpArcModernEntity {

    @Shadow
    private EmpSystem.EmpArcGraphic graphic;

    @Shadow
    private CombatEntityAPI fromAnchor;
    @Shadow
    private CombatEntityAPI toAnchor;
    @Shadow
    private WeaponSlot      fromSlot;
    @Shadow
    private WeaponSlot      toSlot;
    @Shadow
    private Vector2f        from;
    @Shadow
    private Vector2f        origFrom;
    @Shadow
    private Vector2f        to;
    @Shadow
    private Vector2f        fromOffset;
    @Shadow
    private Vector2f        toOffset;

    @Shadow
    private Flicker flicker1;
    @Shadow
    private float   coreWidthOverride;
    @Shadow
    private float   startLength;
    @Shadow
    private boolean updateFromOffsetEveryFrame;

    @Unique
    private float ssoptimizer$fromX;
    @Unique
    private float ssoptimizer$fromY;
    @Unique
    private float ssoptimizer$toX;
    @Unique
    private float ssoptimizer$toY;
    @Unique
    private float ssoptimizer$alphaMult;

    @Override
    public ModernEntityKind ssoptimizer$modernEntityKind() {
        return ModernEntityKind.PARALLEL_LIGHT;
    }

    @Override
    public boolean ssoptimizer$canRenderModernParallel(final CombatEngineLayers layer, final CombatViewport viewport) {
        return ((Object) this).getClass() == EmpArcVisual.class && this.graphic != null;
    }

    @Override
    public String ssoptimizer$parallelFallbackReason(final CombatEngineLayers layer, final CombatViewport viewport) {
        if (((Object) this).getClass() != EmpArcVisual.class) {
            return "empArcVisual:subclass:" + ((Object) this).getClass().getSimpleName();
        }
        return "empArcVisual:nullGraphic";
    }

    @Override
    public boolean ssoptimizer$prepareMainThreadVisibility(final CombatEngineLayers layer, final CombatViewport viewport) {
        if (this.graphic == null) {
            return false;
        }
        if (!viewport.isNearViewport(this.from, this.startLength)
                && !viewport.isNearViewport(this.to, this.startLength)) {
            return false;
        }
        if (this.updateFromOffsetEveryFrame && this.fromOffset != null && this.fromSlot != null) {
            this.fromOffset = Vector2f.sub(this.origFrom, this.fromAnchor.getLocation(), new Vector2f());
            this.fromOffset = Utils.rotate(this.fromOffset, -this.fromAnchor.getFacing());
            this.fromSlot.getNode().setLocation(this.fromOffset);
        }
        this.graphic.setCoreWidthOverride(this.coreWidthOverride);

        final Vector2f resolvedFrom = this.fromOffset != null
                ? this.fromSlot.computePosition(this.fromAnchor)
                : this.from;
        final Vector2f resolvedTo = this.toOffset != null
                ? this.toSlot.computePosition(this.toAnchor)
                : this.to;
        this.ssoptimizer$fromX = resolvedFrom.x;
        this.ssoptimizer$fromY = resolvedFrom.y;
        this.ssoptimizer$toX = resolvedTo.x;
        this.ssoptimizer$toY = resolvedTo.y;
        final float alpha = this.flicker1.getAlpha() * viewport.getAlphaMult();
        this.ssoptimizer$alphaMult = Math.min(1.0f, alpha * 1.5f);

        EmpArcModernEncoder.prepareMainThread(this.graphic);
        return true;
    }

    @Override
    public boolean ssoptimizer$areTexturesReady(final long readyTexGen) {
        return EmpArcModernEncoder.areTexturesReady(this.graphic, readyTexGen);
    }

    @Override
    public String ssoptimizer$textureFallbackReason(final long readyTexGen) {
        final String reason = EmpArcModernEncoder.textureFallbackReason(this.graphic, readyTexGen);
        return reason != null ? reason : "empArcVisual:texUnready";
    }

    @Override
    public ModernRenderOutcome ssoptimizer$encodeModern(final CombatEngineLayers layer,
                                                        final CombatViewport viewport,
                                                        final long readyTexGen,
                                                        final CommandEncoder encoder) {
        return EmpArcModernEncoder.encodeSingle(
                this.graphic,
                this.ssoptimizer$fromX,
                this.ssoptimizer$fromY,
                this.ssoptimizer$toX,
                this.ssoptimizer$toY,
                this.ssoptimizer$alphaMult,
                readyTexGen,
                encoder);
    }

    @Override
    public EmpSystem.EmpArcGraphic ssoptimizer$empArcGraphic() {
        return this.graphic;
    }

    @Override
    public float ssoptimizer$empArcFromX() {
        return this.ssoptimizer$fromX;
    }

    @Override
    public float ssoptimizer$empArcFromY() {
        return this.ssoptimizer$fromY;
    }

    @Override
    public float ssoptimizer$empArcToX() {
        return this.ssoptimizer$toX;
    }

    @Override
    public float ssoptimizer$empArcToY() {
        return this.ssoptimizer$toY;
    }

    @Override
    public float ssoptimizer$empArcAlphaMult() {
        return this.ssoptimizer$alphaMult;
    }

    @Override
    public int ssoptimizer$empArcEstimatedWeight() {
        return EmpArcModernEncoder.estimateWeight(this.graphic);
    }

}
