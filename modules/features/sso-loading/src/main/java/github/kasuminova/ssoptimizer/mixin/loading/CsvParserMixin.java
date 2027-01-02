package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.spec.FastCsvParser;
import org.json.JSONArray;
import org.json.JSONException;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

@Mixin(targets = "com.fs.starfarer.loading.CSVParser", remap = false)
public abstract class CsvParserMixin {

    @Overwrite(remap = false)
    public static JSONArray parseCsv(final String text) throws JSONException {
        return FastCsvParser.parseCsv(text);
    }

}
