package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.DynamicParticleGroup;
import com.fs.profiler.Profiler;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.CombatViewport;
import com.fs.starfarer.renderers.damage.DebrisParticleSystem;
import github.kasuminova.ssoptimizer.common.render.particle.ParticlePackable;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParallelCoordinator;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleSystemAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 将 {@link DebrisParticleSystem} 中的常规碎片与加法发光碎片按同纹理拆分至独立
 * {@link DynamicParticleGroup}，消除同组内混合模式交错导致的碎批 flush，并接入并行推进与渲染打包。
 */
@Mixin(DebrisParticleSystem.class)
public abstract class DebrisParticleSystemMixin implements ParticleSystemAccess {

    @Shadow(remap = false)
    private DynamicParticleGroup[] groups;

    @Shadow(remap = false)
    private CombatViewport viewport;

    @Unique
    private transient volatile DynamicParticleGroup[] ssoptimizer$additiveGroups;

    @Unique
    private transient volatile DynamicParticleGroup[] ssoptimizer$allGroups;

    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void ssoptimizer$initAdditiveGroups(CallbackInfo ci) {
        ssoptimizer$ensureAdditiveGroups();
    }

    @Unique
    private DynamicParticleGroup[] ssoptimizer$ensureAdditiveGroups() {
        DynamicParticleGroup[] additive = this.ssoptimizer$additiveGroups;
        DynamicParticleGroup[] normal = this.groups;
        if (additive != null && additive.length == normal.length) {
            return additive;
        }
        return ssoptimizer$ensureAdditiveGroupsSlow(normal);
    }

    @Unique
    private synchronized DynamicParticleGroup[] ssoptimizer$ensureAdditiveGroupsSlow(DynamicParticleGroup[] normal) {
        DynamicParticleGroup[] additive = this.ssoptimizer$additiveGroups;
        if (additive == null || additive.length != normal.length) {
            additive = new DynamicParticleGroup[normal.length];
            for (int i = 0; i < normal.length; i++) {
                additive[i] = new DynamicParticleGroup();
            }
            this.ssoptimizer$additiveGroups = additive;
            this.ssoptimizer$allGroups = null;
        }
        return additive;
    }

    @Redirect(
            method = "spawnDebris(Lorg/lwjgl/util/vector/Vector2f;Lorg/lwjgl/util/vector/Vector2f;Lcom/fs/starfarer/renderers/damage/DebrisParticleSystem$DebrisSize;IFFFFFLjava/awt/Color;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/graphics/particle/DynamicParticleGroup;add(Lcom/fs/graphics/particle/BaseParticle;)V"
            ),
            remap = false
    )
    private void ssoptimizer$routeDebrisParticle(DynamicParticleGroup targetGroup, BaseParticle particle) {
        if (particle instanceof ParticlePackable packable && packable.ssoptimizer$isAdditiveBlend()) {
            DynamicParticleGroup[] normal = this.groups;
            DynamicParticleGroup[] additive = ssoptimizer$ensureAdditiveGroups();
            for (int i = 0; i < normal.length; i++) {
                if (normal[i] == targetGroup) {
                    additive[i].add(particle);
                    return;
                }
            }
        }
        targetGroup.add(particle);
    }

    @Overwrite(remap = false)
    public void advance(float amount) {
        Profiler.begin("DebrisParticleSystem.advance()");
        ssoptimizer$ensureViewportInitialized();
        DynamicParticleGroup[] normal = this.groups;
        for (int i = 0; i < normal.length; i++) {
            normal[i].advance(amount);
        }
        DynamicParticleGroup[] additive = this.ssoptimizer$additiveGroups;
        if (additive != null) {
            for (int i = 0; i < additive.length; i++) {
                additive[i].advance(amount);
            }
        }
        Profiler.end();
    }

    @Overwrite(remap = false)
    public void render(float dx, float dy) {
        ParticleParallelCoordinator.renderParticleGroups(ssoptimizer$particleGroups(), dx, dy);
    }

    @Override
    public void ssoptimizer$ensureViewportInitialized() {
        if (this.viewport == null) {
            this.viewport = CombatEngine.getInstance().getViewport();
        }
    }

    @Override
    public DynamicParticleGroup[] ssoptimizer$particleGroups() {
        DynamicParticleGroup[] normal = this.groups;
        DynamicParticleGroup[] additive = ssoptimizer$ensureAdditiveGroups();
        DynamicParticleGroup[] combined = this.ssoptimizer$allGroups;
        int total = normal.length + additive.length;
        if (combined == null || combined.length != total) {
            combined = new DynamicParticleGroup[total];
            System.arraycopy(normal, 0, combined, 0, normal.length);
            System.arraycopy(additive, 0, combined, normal.length, additive.length);
            this.ssoptimizer$allGroups = combined;
        }
        return combined;
    }
}
