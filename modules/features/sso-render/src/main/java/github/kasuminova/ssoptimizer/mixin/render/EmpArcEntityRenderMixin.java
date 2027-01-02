package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.combat.systems.EmpArcEntity;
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
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 保护原版 {@link EmpArcEntity} 的并发空目标风险，并接入无副作用现代并行渲染接口。
 */
@Mixin(targets = GameClassNames.EMP_ARC_ENTITY_DOTTED, remap = false)
public abstract class EmpArcEntityRenderMixin implements EmpArcModernEntity {

    @Shadow
    private EmpSystem.EmpArcGraphic graphic;
    @Shadow
    private EmpSystem.EmpArcTarget  target;

    @Shadow
    private CombatEntityAPI pointAnchor;
    @Shadow
    private WeaponSlot      slot;
    @Shadow
    private Vector2f        offset;
    @Shadow
    private Vector2f        origPoint;

    @Shadow
    private Flicker flicker1;
    @Shadow
    private float   maxRange;
    @Shadow
    private float   coreWidthOverride;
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

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$guardNullTarget(final CombatEngineLayers layer,
                                             final CombatViewport viewport,
                                             final CallbackInfo ci) {
        if (this.target == null) {
            ci.cancel();
        }
    }

    @Override
    public ModernEntityKind ssoptimizer$modernEntityKind() {
        return ModernEntityKind.PARALLEL_LIGHT;
    }

    @Override
    public boolean ssoptimizer$canRenderModernParallel(final CombatEngineLayers layer, final CombatViewport viewport) {
        return ((Object) this).getClass() == EmpArcEntity.class;
    }

    @Override
    public String ssoptimizer$parallelFallbackReason(final CombatEngineLayers layer, final CombatViewport viewport) {
        return "empArcEntity:subclass:" + ((Object) this).getClass().getSimpleName();
    }

    @Override
    public boolean ssoptimizer$prepareMainThreadVisibility(final CombatEngineLayers layer, final CombatViewport viewport) {
        if (this.target == null || this.graphic == null) {
            return false;
        }
        final float pad = this.maxRange + 500.0f;
        if (this.pointAnchor != null) {
            if (!viewport.isNearViewport(this.pointAnchor.getLocation(), pad)) {
                return false;
            }
        } else if (!viewport.isNearViewport(this.offset, pad)) {
            return false;
        }
        if (this.updateFromOffsetEveryFrame) {
            if (this.pointAnchor != null) {
                this.offset = Vector2f.sub(this.origPoint, this.pointAnchor.getLocation(), new Vector2f());
                this.offset = Utils.rotate(this.offset, -this.pointAnchor.getFacing());
            } else {
                this.offset = this.origPoint;
            }
        }
        this.graphic.setCoreWidthOverride(this.coreWidthOverride);

        if (this.pointAnchor != null) {
            final Vector2f anchorLoc = this.pointAnchor.getLocation();
            final Vector2f fromRel = this.slot.computeRelativePosition(this.pointAnchor);
            final Vector2f toRel = this.target.computeOffset(this.pointAnchor);
            if (fromRel == null || toRel == null) {
                return false;
            }
            this.ssoptimizer$fromX = anchorLoc.x + fromRel.x;
            this.ssoptimizer$fromY = anchorLoc.y + fromRel.y;
            this.ssoptimizer$toX = anchorLoc.x + toRel.x;
            this.ssoptimizer$toY = anchorLoc.y + toRel.y;
        } else {
            final Vector2f targetLoc = this.target.getLocation();
            if (this.offset == null || targetLoc == null) {
                return false;
            }
            this.ssoptimizer$fromX = this.offset.x;
            this.ssoptimizer$fromY = this.offset.y;
            this.ssoptimizer$toX = targetLoc.x;
            this.ssoptimizer$toY = targetLoc.y;
        }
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
        return reason != null ? reason : "empArcEntity:texUnready";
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
