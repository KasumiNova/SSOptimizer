package github.kasuminova.sectorbench.config;

import com.fs.starfarer.api.Global;
import org.apache.log4j.Logger;
import org.json.JSONException;
import org.json.JSONObject;
import org.jspecify.annotations.Nullable;

import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.LongConsumer;

public final class BenchmarkConfigLoader {

    public static final String  CONFIG_PATH = "data/config/sectorbench_settings.json";
    private static final String MOD_ID      = "sectorbench";

    private BenchmarkConfigLoader() {
    }

    public static BenchmarkConfig loadFromGame() {
        Logger log = Global.getLogger(BenchmarkConfigLoader.class);
        try {
            JSONObject json = Global.getSettings().loadJSON(CONFIG_PATH, MOD_ID);
            return fromJson(json, log::warn);
        } catch (Exception e) {
            log.warn("读取 " + CONFIG_PATH + " 失败，使用默认基准配置", e);
            return BenchmarkConfig.defaults();
        }
    }

    public static BenchmarkConfig parseText(@Nullable String rawJsonWithComments) throws JSONException {
        return parseText(rawJsonWithComments, msg -> {});
    }

    public static BenchmarkConfig parseText(@Nullable String rawJsonWithComments,
                                            @Nullable Consumer<String> warningSink)
            throws JSONException {
        if (rawJsonWithComments == null || rawJsonWithComments.isBlank()) {
            return BenchmarkConfig.defaults();
        }
        String cleaned = stripHashCommentsAndTrailingCommas(rawJsonWithComments);
        return fromJson(new JSONObject(cleaned), warningSink);
    }

    public static BenchmarkConfig fromJson(@Nullable JSONObject json, @Nullable Consumer<String> warningSink) {
        if (json == null) {
            return BenchmarkConfig.defaults();
        }
        Consumer<String> warn = warningSink != null ? warningSink : msg -> {};
        BenchmarkConfig.Builder builder = BenchmarkConfig.builder();
        readInt(json, "standardBattleSize", warn, builder::standardBattleSize);
        readInt(json, "standardWarmupSeconds", warn, builder::standardWarmupSeconds);
        readInt(json, "standardSampleSeconds", warn, builder::standardSampleSeconds);
        readInt(json, "stepInitialDp", warn, builder::stepInitialDp);
        readInt(json, "stepIncrementDp", warn, builder::stepIncrementDp);
        readInt(json, "stepMaxDp", warn, builder::stepMaxDp);
        readInt(json, "stepIntervalSeconds", warn, builder::stepIntervalSeconds);
        readInt(json, "stepTotalSeconds", warn, builder::stepTotalSeconds);
        readInt(json, "stepWarmupSeconds", warn, builder::stepWarmupSeconds);
        readInt(json, "capitalDpWeight", warn, builder::capitalDpWeight);
        readInt(json, "cruiserDpWeight", warn, builder::cruiserDpWeight);
        readInt(json, "destroyerDpWeight", warn, builder::destroyerDpWeight);
        readInt(json, "frigateDpWeight", warn, builder::frigateDpWeight);
        readFloat(json, "cameraViewportWidth", warn, builder::cameraViewportWidth);
        readFloat(json, "cameraScale", warn, builder::cameraScale);
        readFloat(json, "mapWidth", warn, builder::mapWidth);
        readFloat(json, "mapHeight", warn, builder::mapHeight);
        readBoolean(json, "includeRestrictedInModded", warn, builder::includeRestrictedInModded);
        readInt(json, "maxModdedFleetPoints", warn, builder::maxModdedFleetPoints);
        readLong(json, "rosterSeed", warn, builder::rosterSeed);
        readFloat(json, "wreckRetentionRatio", warn, builder::wreckRetentionRatio);
        readBoolean(json, "exportReportToCommon", warn, builder::exportReportToCommon);
        readString(json, "reportFilePrefix", warn, builder::reportFilePrefix);
        return builder.build();
    }

    private static void readInt(JSONObject json, String key, Consumer<String> warn, IntConsumer setter) {
        if (!json.has(key)) {
            return;
        }
        try {
            setter.accept(json.getInt(key));
        } catch (JSONException e) {
            warn.accept("配置项 " + key + " 类型无效，将保持默认值: " + e.getMessage());
        }
    }

    private static void readLong(JSONObject json, String key, Consumer<String> warn, LongConsumer setter) {
        if (!json.has(key)) {
            return;
        }
        try {
            setter.accept(json.getLong(key));
        } catch (JSONException e) {
            warn.accept("配置项 " + key + " 类型无效，将保持默认值: " + e.getMessage());
        }
    }

    private static void readFloat(JSONObject json, String key, Consumer<String> warn, Consumer<Float> setter) {
        if (!json.has(key)) {
            return;
        }
        try {
            setter.accept((float) json.getDouble(key));
        } catch (JSONException e) {
            warn.accept("配置项 " + key + " 类型无效，将保持默认值: " + e.getMessage());
        }
    }

    private static void readBoolean(JSONObject json, String key, Consumer<String> warn, Consumer<Boolean> setter) {
        if (!json.has(key)) {
            return;
        }
        try {
            setter.accept(json.getBoolean(key));
        } catch (JSONException e) {
            warn.accept("配置项 " + key + " 类型无效，将保持默认值: " + e.getMessage());
        }
    }

    private static void readString(JSONObject json, String key, Consumer<String> warn, Consumer<String> setter) {
        if (!json.has(key)) {
            return;
        }
        try {
            setter.accept(json.getString(key));
        } catch (JSONException e) {
            warn.accept("配置项 " + key + " 类型无效，将保持默认值: " + e.getMessage());
        }
    }

    static String stripHashCommentsAndTrailingCommas(String input) {
        StringBuilder withoutComments = new StringBuilder(input.length());
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (inString) {
                withoutComments.append(c);
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
                withoutComments.append(c);
            } else if (c == '#') {
                while (i < input.length() && input.charAt(i) != '\n') {
                    i++;
                }
                if (i < input.length()) {
                    withoutComments.append('\n');
                }
            } else {
                withoutComments.append(c);
            }
        }

        String text = withoutComments.toString();
        StringBuilder result = new StringBuilder(text.length());
        inString = false;
        escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                result.append(c);
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
                result.append(c);
            } else if (c == ',') {
                int next = i + 1;
                while (next < text.length() && Character.isWhitespace(text.charAt(next))) {
                    next++;
                }
                if (next < text.length() && (text.charAt(next) == '}' || text.charAt(next) == ']')) {
                    continue;
                }
                result.append(c);
            } else {
                result.append(c);
            }
        }
        return result.toString();
    }

}
