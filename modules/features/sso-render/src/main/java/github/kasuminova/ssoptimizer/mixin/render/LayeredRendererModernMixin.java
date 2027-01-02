package github.kasuminova.ssoptimizer.mixin.render;

import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.combat.CombatViewport;
import github.kasuminova.ssoptimizer.common.render.entity.ModernEntityRenderDispatcher;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Mixin(targets = GameClassNames.LAYERED_RENDERER_DOTTED, remap = false)
public abstract class LayeredRendererModernMixin<T extends Enum<T>, V> {

    @Shadow
    private Map<T, ?> layers;

    @Shadow
    private Class<T> layerEnumClass;

    @Inject(method = "renderExcluding(Ljava/lang/Object;[Ljava/lang/Enum;)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$renderExcludingModern(final V viewport, final T @Nullable [] excluded, final CallbackInfo ci) {
        if (!ModernEntityRenderDispatcher.canInterceptCombatLayers(this.layerEnumClass, viewport)) {
            return;
        }
        final CombatEngineLayers[] excludedLayers = (excluded instanceof CombatEngineLayers[] arr) ? arr : null;
        ModernEntityRenderDispatcher.renderExcluding(this, this.layers, (CombatViewport) viewport, excludedLayers);
        ci.cancel();
    }

    @Inject(method = "renderOnly(Ljava/lang/Object;Ljava/lang/Enum;)V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$renderOnlyModern(final V viewport, final @Nullable T layer, final CallbackInfo ci) {
        if (!ModernEntityRenderDispatcher.canInterceptCombatLayers(this.layerEnumClass, viewport)) {
            return;
        }
        if (layer instanceof CombatEngineLayers combatLayer) {
            ModernEntityRenderDispatcher.renderOnly(this, this.layers, (CombatViewport) viewport, combatLayer);
            ci.cancel();
        }
    }

    @Inject(
            method = "renderRange(Ljava/lang/Object;Ljava/lang/Enum;Ljava/lang/Enum;)V",
            at = @At("HEAD"),
            cancellable = true,
            require = 0
    )
    private void ssoptimizer$renderRangeModern(final V viewport,
                                               final @Nullable T fromLayer,
                                               final @Nullable T toLayer,
                                               final CallbackInfo ci) {
        if (!ModernEntityRenderDispatcher.canInterceptCombatLayers(this.layerEnumClass, viewport)) {
            return;
        }
        final CombatEngineLayers from = (fromLayer instanceof CombatEngineLayers l) ? l : null;
        final CombatEngineLayers to = (toLayer instanceof CombatEngineLayers l) ? l : null;
        ModernEntityRenderDispatcher.renderRange(this, this.layers, (CombatViewport) viewport, from, to);
        ci.cancel();
    }

}
