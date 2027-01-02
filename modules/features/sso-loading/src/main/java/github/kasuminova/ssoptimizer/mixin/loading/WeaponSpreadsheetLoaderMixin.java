package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.loading.WeaponSpreadsheetLoader;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.loading.spec.FastRemovalIdList;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecClassLabels;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecSpreadsheetPreloader;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;

@Mixin(value = WeaponSpreadsheetLoader.class, remap = false)
public abstract class WeaponSpreadsheetLoaderMixin {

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
                    value = "NEW",
                    target = "(Ljava/util/Collection;)Ljava/util/ArrayList;"
            ),
            require = 1,
            remap = false
    )
    private static ArrayList<String> ssoptimizer$newFastRemovalIdList(final Collection<String> ids) {
        return new FastRemovalIdList(ids);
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
    private static JSONObject ssoptimizer$traceWeaponRow(final JSONArray array, final int index) throws JSONException {
        final JSONObject row = array.getJSONObject(index);
        SpecClassLabels.traceCsvRow(row, index);
        return row;
    }

    @Redirect(
            method = "load()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/apache/log4j/Logger;info(Ljava/lang/Object;)V"
            ),
            require = 1,
            remap = false
    )
    private static void ssoptimizer$skipVerboseApplyLog(final Logger logger, final Object message) {
        if (SsoConfig.getBoolean(SsoConfigSchema.LOG_VERBOSE)
                || SsoConfig.getBoolean(SsoConfigSchema.LOG_LOADING_DETAIL)) {
            logger.info(message);
        }
    }

    @Redirect(
            method = "printDerivedWeaponStats()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lorg/apache/log4j/Logger;info(Ljava/lang/Object;)V"
            ),
            require = 1,
            remap = false
    )
    private static void ssoptimizer$skipVerboseDerivedStatsLog(final Logger logger, final Object message) {
        if (SsoConfig.getBoolean(SsoConfigSchema.LOG_VERBOSE)) {
            logger.info(message);
        }
    }

}
