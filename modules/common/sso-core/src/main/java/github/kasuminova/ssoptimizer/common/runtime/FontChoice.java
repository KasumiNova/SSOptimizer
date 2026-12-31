package github.kasuminova.ssoptimizer.common.runtime;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * 可供玩家在游戏内选择的单个字体条目（含静态 TTC face 与 Variable Font 命名实例）。
 */
public record FontChoice(String id,
                         String displayName,
                         String familyName,
                         String styleName,
                         String postScriptName,
                         String fileName,
                         Source source,
                         boolean supportsCjk,
                         Path path,
                         int faceIndex,
                         int namedInstanceIndex,
                         int weightClass,
                         boolean variableFont,
                         int minWeight,
                         int maxWeight) {
    public static final String DEFAULT_ID = "default";

    public enum Source {
        DEFAULT,
        FONT_DIR,
        SYSTEM
    }

    public FontChoice {
        id = Objects.requireNonNull(id, "id").trim();
        displayName = Objects.requireNonNull(displayName, "displayName").trim();
        familyName = familyName == null ? "" : familyName.trim();
        styleName = styleName == null ? "" : styleName.trim();
        postScriptName = postScriptName == null ? "" : postScriptName.trim();
        fileName = fileName == null ? "" : fileName.trim();
        source = Objects.requireNonNull(source, "source");
        faceIndex = Math.max(0, faceIndex);
        namedInstanceIndex = Math.max(0, namedInstanceIndex);
        weightClass = weightClass > 0 ? Math.max(100, Math.min(1000, weightClass)) : 400;
        minWeight = Math.max(0, minWeight);
        maxWeight = Math.max(minWeight, maxWeight);
    }

    public boolean matchesQuery(final String normalizedLowerQuery) {
        if (normalizedLowerQuery == null || normalizedLowerQuery.isEmpty()) {
            return true;
        }
        return displayName.toLowerCase(Locale.ROOT).contains(normalizedLowerQuery)
                || familyName.toLowerCase(Locale.ROOT).contains(normalizedLowerQuery)
                || styleName.toLowerCase(Locale.ROOT).contains(normalizedLowerQuery)
                || postScriptName.toLowerCase(Locale.ROOT).contains(normalizedLowerQuery)
                || fileName.toLowerCase(Locale.ROOT).contains(normalizedLowerQuery)
                || Integer.toString(weightClass).contains(normalizedLowerQuery);
    }
}
