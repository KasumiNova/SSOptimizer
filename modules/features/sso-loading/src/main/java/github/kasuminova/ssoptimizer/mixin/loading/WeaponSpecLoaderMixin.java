package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.loading.LoadingUtils;
import com.fs.starfarer.loading.WeaponSpecLoader;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecJsonPreparser;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecLoadScheduler;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.IOException;

@Mixin(value = WeaponSpecLoader.class, remap = false)
public abstract class WeaponSpecLoaderMixin {
    @Unique
    private static final Logger ssoptimizer$logger = Logger.getLogger(WeaponSpecLoader.class);

    @Inject(method = "loadProjectiles()V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$loadProjectiles(final CallbackInfo ci) throws IOException, JSONException {
        if (!SpecLoadScheduler.isEnabled()) {
            return;
        }
        final int windowSize = SpecJsonPreparser.defaultWindowSize();
        if (windowSize <= 1) {
            return;
        }
        ssoptimizer$loadDirectory("data/weapons/proj", "proj", "Loading projectile [", windowSize,
                WeaponSpecLoader::loadProjectileSpec);
        ssoptimizer$loadDirectory("data/shipsystems/proj", "proj", "Loading ship system projectile [", windowSize,
                WeaponSpecLoader::loadProjectileSpec);
        ci.cancel();
    }

    @Inject(method = "loadWeapons()V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$loadWeapons(final CallbackInfo ci) throws IOException, JSONException {
        if (!SpecLoadScheduler.isEnabled()) {
            return;
        }
        final int windowSize = SpecJsonPreparser.defaultWindowSize();
        if (windowSize <= 1) {
            return;
        }
        ssoptimizer$loadDirectory("data/weapons", "wpn", "Loading weapon [", windowSize,
                WeaponSpecLoader::loadWeaponSpec);
        ssoptimizer$loadDirectory("data/shipsystems/wpn", "wpn", "Loading ship system-specific weapon [", windowSize,
                WeaponSpecLoader::loadWeaponSpec);
        ci.cancel();
    }

    @Redirect(method = {"loadProjectileSpec(Ljava/lang/String;)V", "loadWeaponSpec(Ljava/lang/String;)V"},
            at = @At(value = "INVOKE", target = "Lcom/fs/starfarer/loading/LoadingUtils;readJSON(Ljava/lang/String;)Lorg/json/JSONObject;"),
            require = 2, remap = false)
    private static JSONObject ssoptimizer$readJson(final String path) throws IOException, JSONException {
        return SpecJsonPreparser.readJson(path);
    }

    @Unique
    private static void ssoptimizer$loadDirectory(final String directory, final String extension, final String logPrefix,
                                                 final int windowSize, final SpecJsonPreparser.SpecLoader loader)
            throws IOException, JSONException {
        SpecJsonPreparser.load(LoadingUtils.listFilesOfType(directory, extension), windowSize, path -> {
            ssoptimizer$logger.info(logPrefix + path + "]");
            loader.load(path);
        });
    }
}
