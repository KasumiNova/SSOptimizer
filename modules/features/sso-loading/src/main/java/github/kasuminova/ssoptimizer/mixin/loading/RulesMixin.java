package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.api.util.Pair;
import com.fs.starfarer.campaign.rules.Rule;
import com.fs.starfarer.loading.LoadingUtils;
import github.kasuminova.ssoptimizer.common.loading.spec.RulesParallelLoader;
import github.kasuminova.ssoptimizer.common.loading.spec.SpecLoadScheduler;
import org.apache.log4j.Logger;
import org.json.JSONArray;
import org.json.JSONException;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@Mixin(targets = "com.fs.starfarer.campaign.rules.Rules", remap = false)
public abstract class RulesMixin {

    @Shadow(remap = false)
    private static Logger log;

    // 0.98a-RC8 使用 rulesByTrigger (Map<String, List<Rule>>)，0.98.5a-RC10 使用 ô00000 (Map<String, LinkedHashSet<Rule>>)。
    @Shadow(remap = false, aliases = {"rulesByTrigger", "ô00000"})
    private static Map<String, Collection<Rule>> ssoptimizer$rulesByTrigger;

    @Unique
    private static final ThreadLocal<List<Pair<Rule, String>>> ssoptimizer$pendingPerFileRules = new ThreadLocal<>();

    @Redirect(
            method = "o00000(Ljava/lang/String;Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(value = "INVOKE", target = "Ljava/util/List;clear()V"),
            require = 0,
            remap = false
    )
    @SuppressWarnings("unchecked")
    private static void ssoptimizer$capturePerFileRuleList(final List<?> perFileList) {
        perFileList.clear();
        ssoptimizer$pendingPerFileRules.set((List<Pair<Rule, String>>) perFileList);
    }

    @Redirect(
            method = "o00000(Ljava/lang/String;Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;readCSV(Ljava/util/List;Ljava/lang/String;ZZ)Lorg/json/JSONArray;"
            ),
            require = 0,
            remap = false
    )
    private static JSONArray ssoptimizer$loadRulesFileParallel(final List<String> mergeKeys,
                                                               final String path,
                                                               final boolean merge,
                                                               final boolean replaceSmartQuotes)
            throws IOException, JSONException {
        final List<Pair<Rule, String>> perFile = ssoptimizer$pendingPerFileRules.get();
        ssoptimizer$pendingPerFileRules.remove();
        final JSONArray rows = LoadingUtils.readCSV(mergeKeys, path, merge, replaceSmartQuotes);
        if (!SpecLoadScheduler.isEnabled()) {
            return rows;
        }
        RulesParallelLoader.loadRulesIntoSets(rows, ssoptimizer$rulesByTrigger, perFile, log);
        return new JSONArray();
    }

    @Redirect(
            method = "loadRules(Lcom/fs/starfarer/loading/ResourceLoaderState;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/loading/LoadingUtils;readCSV(Ljava/util/List;Ljava/lang/String;ZZ)Lorg/json/JSONArray;"
            ),
            require = 0,
            remap = false
    )
    private static JSONArray ssoptimizer$loadRulesLegacyParallel(final List<String> mergeKeys,
                                                                 final String path,
                                                                 final boolean merge,
                                                                 final boolean replaceSmartQuotes)
            throws IOException, JSONException {
        final JSONArray rows = LoadingUtils.readCSV(mergeKeys, path, merge, replaceSmartQuotes);
        if (!SpecLoadScheduler.isEnabled()) {
            return rows;
        }
        RulesParallelLoader.loadRulesIntoLists(rows, ssoptimizer$rulesByTrigger, log);
        return new JSONArray();
    }

}
