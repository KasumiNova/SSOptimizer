package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.util.ResourceLoader;
import com.fs.util.container.Pair;
import github.kasuminova.ssoptimizer.common.loading.resource.ResourceSourceFormatter;
import github.kasuminova.ssoptimizer.common.loading.spec.FastCsvLoader;
import github.kasuminova.ssoptimizer.common.loading.spec.LoadingTextResourceReader;
import github.kasuminova.ssoptimizer.common.logging.LoadingTraceContext;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.SsoJsonAccess;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

@Mixin(targets = GameClassNames.LOADING_UTILS_DOTTED)
public abstract class LoadingUtilsMixin {

    @Shadow(remap = false)
    private static Logger logger;

    @Overwrite(remap = false)
    public static @Nullable String readText(final @Nullable InputStream inputStream) throws IOException {
        return LoadingTextResourceReader.read(inputStream);
    }

    @Overwrite(remap = false)
    public static JSONObject parseJSONStrippingComments(final String sourceName, final String text) throws JSONException {
        try {
            return SsoJsonAccess.parseObjectStrippingComments(text);
        } catch (final JSONException e) {
            if (LoadingTraceContext.isTrackingActive() && sourceName != null && !sourceName.isEmpty()) {
                LoadingTraceContext.recordResourceAccess("JSON", sourceName, List.of(), false, "JSON 语法解析失败");
            }
            throw new JSONException(sourceName + "\n" + e.getMessage());
        }
    }

    @Overwrite(remap = false)
    public static JSONArray readCSV(final List<String> mergeKeys,
                                    final String path,
                                    final boolean merge,
                                    final boolean replaceSmartQuotes)
            throws IOException, JSONException {
        return FastCsvLoader.readCsv(mergeKeys, path, merge, replaceSmartQuotes, logger);
    }

    @Redirect(
            method = "readJSONMerged(Ljava/lang/String;Ljava/util/Set;)Lorg/json/JSONObject;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/util/ResourceLoader;openResourceStreams(Ljava/lang/String;)Ljava/util/List;"
            ),
            require = 1,
            remap = false
    )
    private static List<Pair<ResourceLoader.ResourceSpec, InputStream>> ssoptimizer$traceReadJsonMergedStreams(
            final ResourceLoader loader,
            final String path)
            throws IOException {
        final List<Pair<ResourceLoader.ResourceSpec, InputStream>> streams = loader.openResourceStreams(path);
        if (LoadingTraceContext.isTrackingActive()) {
            final ResourceLoader.ResourceSpec overrideSpec = ResourceSourceFormatter.findFullOverrideSpec(streams, path);
            if (overrideSpec != null) {
                LoadingTraceContext.recordResourceAccess(
                        "JSON",
                        path,
                        List.of(ResourceSourceFormatter.formatSpec(overrideSpec)),
                        true,
                        null
                );
            } else {
                LoadingTraceContext.recordResourceAccess(
                        "JSON",
                        path,
                        ResourceSourceFormatter.formatStreams(streams),
                        false,
                        null
                );
            }
        }
        return streams;
    }

}
