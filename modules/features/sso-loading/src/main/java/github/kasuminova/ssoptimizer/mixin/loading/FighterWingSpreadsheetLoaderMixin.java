package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.loading.FighterWingSpecStore;
import com.fs.starfarer.loading.FighterWingSpreadsheetLoader;
import com.fs.starfarer.loading.specs.FighterWingSpec;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecClassLabels;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecSpreadsheetPreloader;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.io.IOException;

@Mixin(value = FighterWingSpreadsheetLoader.class, remap = false)
public abstract class FighterWingSpreadsheetLoaderMixin {

    @Redirect(
            method = "load()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;readCSVMerged(Ljava/lang/String;Ljava/lang/String;)Lorg/json/JSONArray;"
            ),
            require = 1,
            remap = false
    )
    private static JSONArray ssoptimizer$readCsvMerged(final String keyColumn, final String path)
            throws IOException, JSONException {
        return SpecSpreadsheetPreloader.readCsvMerged(keyColumn, path);
    }

    @Redirect(
            method = "load()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/json/JSONArray;getJSONObject(I)Lorg/json/JSONObject;"
            ),
            require = 1,
            remap = false
    )
    private static JSONObject ssoptimizer$traceWingRow(final JSONArray array, final int index) throws JSONException {
        final JSONObject row = array.getJSONObject(index);
        SpecClassLabels.traceCsvRow(row, index);
        return row;
    }

    @Redirect(
            method = "load()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/FighterWingSpecStore;registerFighterWingSpec(Ljava/lang/String;Lcom/fs/starfarer/loading/specs/FighterWingSpec;)V"
            ),
            require = 1,
            remap = false
    )
    private static void ssoptimizer$traceRegisterWing(final String id, final FighterWingSpec spec) {
        if (LoadingTraceContext.isTrackingActive()) {
            LoadingTraceContext.recordSpecRegistration(
                    "FighterWingSpec",
                    id,
                    FighterWingSpecStore.containsFighterWingSpec(id)
            );
        }
        FighterWingSpecStore.registerFighterWingSpec(id, spec);
    }

}
