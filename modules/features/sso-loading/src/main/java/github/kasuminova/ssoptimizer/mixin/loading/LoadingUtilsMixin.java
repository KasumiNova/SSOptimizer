package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.spec.FastCsvLoader;
import github.kasuminova.ssoptimizer.common.loading.spec.LoadingTextResourceReader;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.SsoJsonAccess;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

@Mixin(targets = GameClassNames.LOADING_UTILS_DOTTED)
public abstract class LoadingUtilsMixin {
    @Shadow(remap = false)
    private static Logger logger;

    @Overwrite(remap = false)
    public static String readText(InputStream inputStream) throws IOException {
        return LoadingTextResourceReader.read(inputStream);
    }

    @Overwrite(remap = false)
    public static JSONObject parseJSONStrippingComments(String sourceName, String text) throws JSONException {
        try {
            return SsoJsonAccess.parseObjectStrippingComments(text);
        } catch (final JSONException e) {
            throw new JSONException(sourceName + "\n" + e.getMessage());
        }
    }

    @Overwrite(remap = false)
    public static JSONArray readCSV(List<String> mergeKeys, String path, boolean merge, boolean replaceSmartQuotes)
            throws IOException, JSONException {
        return FastCsvLoader.readCsv(mergeKeys, path, merge, replaceSmartQuotes, logger);
    }
}
