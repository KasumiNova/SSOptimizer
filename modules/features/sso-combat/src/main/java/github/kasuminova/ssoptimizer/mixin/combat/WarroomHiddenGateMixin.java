package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.warroom.FogOfWar;
import com.fs.starfarer.combat.warroom.Warroom;
import com.fs.starfarer.combat.warroom.WarroomMapRenderer;
import org.lwjgl.util.vector.Vector2f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Warroom.class, remap = false)
public abstract class WarroomHiddenGateMixin {

    @Shadow
    private CombatEngine engine;

    @Shadow
    private Fader videoFeedFader;

    @Shadow
    private Warroom.WarroomMapEntity videoFeedSource;

    @Shadow
    private WarroomMapRenderer mapDisplay;

    @Unique
    private boolean ssoptimizer$mapDisplayDeferred;

    @Redirect(
            method = "advanceImpl(F)V",
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/combat/warroom/WarroomMapRenderer;advance(F)V"),
            remap = false
    )
    private void ssoptimizer$gateMapDisplayAdvance(final WarroomMapRenderer display, final float dt) {
        if (ssoptimizer$isFullyHidden()) {
            this.ssoptimizer$mapDisplayDeferred = true;
            if (this.engine != null) {
                final FogOfWar fog = this.engine.getPlayerPOVFog();
                if (fog != null) {
                    fog.advance(dt);
                }
            }
            return;
        }
        this.ssoptimizer$mapDisplayDeferred = false;
        display.advance(dt);
    }

    @Inject(method = "addExplosion(Lorg/lwjgl/util/vector/Vector2f;F)V", at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$skipHiddenExplosionPing(final Vector2f loc, final float size, final CallbackInfo ci) {
        if (ssoptimizer$isFullyHidden()) {
            ci.cancel();
        }
    }

    @Inject(method = "show()V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$syncMapDisplayBeforeShow(final CallbackInfo ci) {
        if (this.ssoptimizer$mapDisplayDeferred && this.mapDisplay != null) {
            this.ssoptimizer$mapDisplayDeferred = false;
            this.mapDisplay.advance(0.0f);
        }
    }

    @Inject(
            method = "showVideoFeed(Lcom/fs/starfarer/combat/warroom/Warroom$WarroomMapEntity;)V",
            at = @At("RETURN"),
            remap = false
    )
    private void ssoptimizer$syncMapDisplayOnVideoFeed(final Warroom.WarroomMapEntity source, final CallbackInfo ci) {
        if (this.ssoptimizer$mapDisplayDeferred && this.mapDisplay != null) {
            this.ssoptimizer$mapDisplayDeferred = false;
            this.mapDisplay.advance(0.0f);
        }
    }

    @Unique
    private boolean ssoptimizer$isFullyHidden() {
        final Fader fader = ((Warroom) (Object) this).getFader();
        return fader != null
                && fader.isFadedOut()
                && this.videoFeedSource == null
                && (this.videoFeedFader == null || this.videoFeedFader.isFadedOut());
    }

}
