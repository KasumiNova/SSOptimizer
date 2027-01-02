package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.loading.LoadingUtils;
import com.fs.starfarer.loading.ShipHullSpecLoader;
import com.fs.starfarer.loading.ShipHullSpecStore;
import com.fs.starfarer.loading.specs.ShipHullSpec;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecJsonPreparser;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecLoadScheduler;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

@Mixin(value = ShipHullSpecLoader.class, remap = false)
public abstract class ShipHullSpecLoaderMixin {

    @Unique
    private static final Logger ssoptimizer$logger = Logger.getLogger(ShipHullSpecLoader.class);

    @Shadow(remap = false)
    public static boolean createDefaultHullVariants;

    @Shadow(remap = false)
    private static void loadHullSkin(final String path) throws IOException, JSONException {
        throw new UnsupportedOperationException("shadow");
    }

    @Inject(method = "loadHullData()V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$loadHullData(final CallbackInfo ci) throws IOException, JSONException {
        if (!SpecLoadScheduler.isEnabled()) {
            return;
        }
        final int windowSize = SpecJsonPreparser.defaultWindowSize();
        if (windowSize <= 1) {
            return;
        }
        final List<String> files = LoadingUtils.listFilesOfType("data/hulls", "ship");
        SpecJsonPreparser.load(files, windowSize, path -> {
            LoadingTraceContext.setCurrentItem("shipHull: " + path);
            ssoptimizer$logger.info("Loading ship hull [" + path + "]");
            ShipHullSpecLoader.loadHullSpec(path);
        });
        ci.cancel();
    }

    @Inject(method = "loadHullSkins()V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void ssoptimizer$loadHullSkins(final CallbackInfo ci) throws IOException, JSONException {
        if (!SpecLoadScheduler.isEnabled()) {
            return;
        }
        final int windowSize = SpecJsonPreparser.defaultWindowSize();
        if (windowSize <= 1) {
            return;
        }
        final List<String> files = new ArrayList<>(LoadingUtils.listFilesOfType("data/hulls/skins", "skin"));
        for (final String subdir : LoadingUtils.listFiles("data/hulls/skins")) {
            files.addAll(LoadingUtils.listFilesOfType(subdir, "skin"));
        }
        SpecJsonPreparser.load(files, windowSize, path -> {
            LoadingTraceContext.setCurrentItem("hullSkin: " + path);
            ssoptimizer$logger.info("Loading hull skin [" + path + "]");
            loadHullSkin(path);
        });
        createDefaultHullVariants = false;
        ci.cancel();
    }

    @Redirect(
            method = {"loadHullSpec(Ljava/lang/String;)V", "loadHullSkin(Ljava/lang/String;)V"},
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;readJSON(Ljava/lang/String;)Lorg/json/JSONObject;"
            ),
            require = 2,
            remap = false
    )
    private static JSONObject ssoptimizer$readJson(final String path) throws IOException, JSONException {
        return SpecJsonPreparser.readJson(path);
    }

    @Redirect(
            method = {
                    "loadHullSpec(Ljava/lang/String;)V",
                    "loadHullSkin(Ljava/lang/String;)V",
                    "addHullSpec(Lcom/fs/starfarer/loading/specs/ShipHullSpec;)V"
            },
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/ShipHullSpecStore;register(Ljava/lang/String;Lcom/fs/starfarer/loading/specs/ShipHullSpec;)V"
            ),
            require = 3,
            remap = false
    )
    private static void ssoptimizer$traceRegisterHull(final String id, final ShipHullSpec spec) {
        if (LoadingTraceContext.isTrackingActive()) {
            LoadingTraceContext.recordSpecRegistration("ShipHullSpec", id, ShipHullSpecStore.has(id));
        }
        ShipHullSpecStore.register(id, spec);
    }

}
