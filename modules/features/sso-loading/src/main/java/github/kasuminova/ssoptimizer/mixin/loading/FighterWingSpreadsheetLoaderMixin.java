package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.loading.FighterWingSpreadsheetLoader;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecSpreadsheetPreloader;
import org.json.JSONArray;
import org.json.JSONException;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.io.IOException;

@Mixin(value = FighterWingSpreadsheetLoader.class, remap = false)
public abstract class FighterWingSpreadsheetLoaderMixin {

    @Redirect(method = "load()V",
            at = @At(value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;readCSVMerged(Ljava/lang/String;Ljava/lang/String;)Lorg/json/JSONArray;"),
            require = 1, remap = false)
    private static JSONArray ssoptimizer$readCsvMerged(final String keyColumn, final String path)
            throws IOException, JSONException {
        return SpecSpreadsheetPreloader.readCsvMerged(keyColumn, path);
    }
}
