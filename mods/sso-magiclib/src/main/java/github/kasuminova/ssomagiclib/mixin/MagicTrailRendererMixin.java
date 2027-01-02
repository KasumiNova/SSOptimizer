package github.kasuminova.ssomagiclib.mixin;

import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.ViewportAPI;
import github.kasuminova.ssomagiclib.pipeline.TrailFrameData;
import github.kasuminova.ssomagiclib.pipeline.TrailPluginAccess;
import github.kasuminova.ssomagiclib.render.MagicLibRuntimeBridge;
import org.jspecify.annotations.Nullable;
import org.magiclib.plugins.MagicTrailPlugin;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "org.magiclib.plugins.MagicTrailRenderer", remap = false)
public abstract class MagicTrailRendererMixin {

    @Shadow
    private @Nullable MagicTrailPlugin parentPlugin;

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void ssoOnRender(CombatEngineLayers layer, @Nullable ViewportAPI viewport, CallbackInfo ci) {
        MagicTrailPlugin plugin = parentPlugin;
        if (plugin == null || viewport == null) {
            return;
        }
        TrailPluginAccess pluginAccess = (TrailPluginAccess) (Object) plugin;
        if (!pluginAccess.ssoHasLayerEntries(layer)) {
            ci.cancel();
            return;
        }
        if (!MagicLibRuntimeBridge.ensureRendererReady()) {
            return;
        }

        float llx = viewport.getLLX();
        float lly = viewport.getLLY();
        float vw = viewport.getVisibleWidth();
        float vh = viewport.getVisibleHeight();
        boolean everythingNear = viewport.isEverythingNearViewport();

        TrailFrameData frame = MagicLibRuntimeBridge.acquireFrame(llx, lly, vw, vh, everythingNear);
        try {
            pluginAccess.ssoCollectLayer(layer, frame, llx, lly, llx + vw, lly + vh, everythingNear);
        } catch (RuntimeException | Error failure) {
            MagicLibRuntimeBridge.releaseFrame(frame);
            throw failure;
        }
        MagicLibRuntimeBridge.planExpandAndSubmit(frame);
        ci.cancel();
    }

}
