package github.kasuminova.ssoptimizer.common.runtime;

import java.nio.file.Path;
import java.util.Objects;

/**
 * 可供玩家在游戏内选择的单个字体条目。
 *
 * @param id          持久化到配置文件的唯一标识（例如 {@code default}、{@code fonts:MiSans-Regular.ttf#0} 或 {@code system:...}）
 * @param displayName 面向界面展示的字体名称（优先本地化家族名与样式）
 * @param familyName  字体英文家族名，用于搜索匹配
 * @param styleName   字体样式名（例如 Regular / Medium / Bold）
 * @param fileName    源字体文件名
 * @param source      字体来源分类
 * @param supportsCjk 是否包含常用中文字符
 * @param path        磁盘字体文件路径，默认占位项为 {@code null}
 * @param faceIndex   字体集合（如 TTC）内的 face 索引，普通 TTF/OTF 为 0
 */
public record FontChoice(String id,
                         String displayName,
                         String familyName,
                         String styleName,
                         String fileName,
                         Source source,
                         boolean supportsCjk,
                         Path path,
                         int faceIndex) {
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
        fileName = fileName == null ? "" : fileName.trim();
        source = Objects.requireNonNull(source, "source");
        faceIndex = Math.max(0, faceIndex);
    }

    /**
     * 判断当前字体条目是否包含指定的小写查询关键词，匹配范围包括显示名、家族名、样式名与文件名。
     *
     * @param normalizedLowerQuery 已转小写且去除首尾空白的查询词，为 {@code null} 或空串时恒返回 {@code true}
     * @return 命中任意字段时返回 {@code true}
     */
    public boolean matchesQuery(final String normalizedLowerQuery) {
        if (normalizedLowerQuery == null || normalizedLowerQuery.isEmpty()) {
            return true;
        }
        return displayName.toLowerCase(java.util.Locale.ROOT).contains(normalizedLowerQuery)
                || familyName.toLowerCase(java.util.Locale.ROOT).contains(normalizedLowerQuery)
                || styleName.toLowerCase(java.util.Locale.ROOT).contains(normalizedLowerQuery)
                || fileName.toLowerCase(java.util.Locale.ROOT).contains(normalizedLowerQuery);
    }
}
