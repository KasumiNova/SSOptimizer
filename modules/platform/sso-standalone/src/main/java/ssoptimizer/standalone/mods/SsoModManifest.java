package ssoptimizer.standalone.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import github.kasuminova.ssoptimizer.util.mod.ModVersion;
import org.jspecify.annotations.Nullable;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public record SsoModManifest(
        int schemaVersion,
        String id,
        String name,
        String version,
        String description,
        List<String> authors,
        int apiVersion,
        String ssoVersionRange,
        List<String> gameVersions,
        String targetNamespace,
        List<VersionRequirement> requiresGameMods,
        List<VersionRequirement> requiresSsoMods,
        List<String> conflicts,
        String entrypoint,
        List<String> mixins,
        List<String> modMixins,
        List<String> transformerExclusions,
        List<String> jars
) {

    public static final int SUPPORTED_SCHEMA_VERSION = 1;
    public static final String NAMESPACE_ANY = "any";
    public static final String NAMESPACE_OBF = "obf";
    public static final String NAMESPACE_NAMED = "named";
    private static final Set<String> VALID_NAMESPACES = Set.of(NAMESPACE_ANY, NAMESPACE_OBF, NAMESPACE_NAMED);

    public record VersionRequirement(String id, String versionRange) {
    }

    public sealed interface ParseResult permits Parsed, Invalid {}

    public record Parsed(SsoModManifest manifest) implements ParseResult {
    }

    public record Invalid(String reason) implements ParseResult {
    }

    public static ParseResult parse(final @Nullable String jsonText) {
        if (jsonText == null || jsonText.isBlank()) {
            return new Invalid("sso-mod.json 内容为空");
        }
        final JsonObject root;
        try (JsonReader reader = new JsonReader(new StringReader(jsonText))) {
            reader.setStrictness(Strictness.LENIENT);
            final JsonElement element = JsonParser.parseReader(reader);
            if (element == null || !element.isJsonObject()) {
                return new Invalid("sso-mod.json 根节点必须为 JSON 对象");
            }
            root = element.getAsJsonObject();
        } catch (final Exception e) {
            return new Invalid("sso-mod.json 解析失败: " + e.getMessage());
        }

        final Integer schemaVersion = optionalInt(root, "schemaVersion", SUPPORTED_SCHEMA_VERSION);
        if (schemaVersion == null || schemaVersion != SUPPORTED_SCHEMA_VERSION) {
            return new Invalid("不支持的 schemaVersion: " + root.get("schemaVersion"));
        }
        final String id = requiredNonBlankString(root, "id");
        if (id == null) {
            return new Invalid("缺少必填字段 id");
        }
        if (!isValidModId(id)) {
            return new Invalid("非法模组 id（仅允许字母、数字、点、横线和下划线）: " + id);
        }
        final String version = requiredNonBlankString(root, "version");
        if (version == null) {
            return new Invalid("缺少必填字段 version");
        }
        final String name = optionalString(root, "name", id);
        final String description = optionalString(root, "description", "");
        final List<String> authors = readStringList(root.get("authors"));

        final Integer apiVersion = optionalInt(root, "apiVersion", 1);
        if (apiVersion == null || apiVersion <= 0) {
            return new Invalid("非法 apiVersion: " + root.get("apiVersion"));
        }

        final String ssoVersionRange = optionalString(root, "ssoVersion", "");
        if (!ModVersion.isValidRange(ssoVersionRange)) {
            return new Invalid("非法 ssoVersion 版本范围: " + ssoVersionRange);
        }

        final List<String> gameVersions = readStringList(root.get("gameVersions"));
        final String targetNamespace = optionalString(root, "targetNamespace", NAMESPACE_ANY).toLowerCase(Locale.ROOT);
        if (!VALID_NAMESPACES.contains(targetNamespace)) {
            return new Invalid("非法 targetNamespace（仅支持 any/obf/named）: " + targetNamespace);
        }

        final List<VersionRequirement> requiresGameMods = new ArrayList<>();
        final String gameReqErr = parseRequirements(root.get("requiresGameMods"), "requiresGameMods", requiresGameMods);
        if (gameReqErr != null) {
            return new Invalid(gameReqErr);
        }

        final List<VersionRequirement> requiresSsoMods = new ArrayList<>();
        final String ssoReqErr = parseRequirements(root.get("requiresSsoMods"), "requiresSsoMods", requiresSsoMods);
        if (ssoReqErr != null) {
            return new Invalid(ssoReqErr);
        }

        final List<String> conflicts = readStringList(root.get("conflicts"));
        final String entrypoint = optionalString(root, "entrypoint", "");
        final List<String> mixins = readStringList(root.get("mixins"));
        final List<String> modMixins = readStringList(root.get("modMixins"));
        final List<String> transformerExclusions = readStringList(root.get("transformerExclusions"));
        final List<String> jars = readStringList(root.get("jars"));

        return new Parsed(new SsoModManifest(
                schemaVersion,
                id,
                name,
                version,
                description,
                List.copyOf(authors),
                apiVersion,
                ssoVersionRange,
                List.copyOf(gameVersions),
                targetNamespace,
                List.copyOf(requiresGameMods),
                List.copyOf(requiresSsoMods),
                List.copyOf(conflicts),
                entrypoint,
                List.copyOf(mixins),
                List.copyOf(modMixins),
                List.copyOf(transformerExclusions),
                List.copyOf(jars)
        ));
    }

    private static @Nullable String parseRequirements(final @Nullable JsonElement element, final String fieldName,
                                                      final List<VersionRequirement> target) {
        if (element == null || element.isJsonNull()) {
            return null;
        }
        if (!element.isJsonArray()) {
            return fieldName + " 必须为数组";
        }
        final JsonArray array = element.getAsJsonArray();
        for (final JsonElement item : array) {
            if (item == null || item.isJsonNull()) {
                continue;
            }
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                final String depId = item.getAsString().trim();
                if (!depId.isEmpty()) {
                    target.add(new VersionRequirement(depId, ""));
                }
            } else if (item.isJsonObject()) {
                final JsonObject obj = item.getAsJsonObject();
                final String depId = requiredNonBlankString(obj, "id");
                if (depId == null) {
                    return fieldName + " 条目缺少 id";
                }
                final String range = optionalString(obj, "version", "");
                if (!ModVersion.isValidRange(range)) {
                    return fieldName + " 条目 " + depId + " 的版本范围非法: " + range;
                }
                target.add(new VersionRequirement(depId, range));
            } else {
                return fieldName + " 条目格式非法";
            }
        }
        return null;
    }

    private static boolean isValidModId(final String id) {
        if (id.isEmpty() || id.length() > 96) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            final char c = id.charAt(i);
            final boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_' || c == '.';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static @Nullable String requiredNonBlankString(final JsonObject obj, final String key) {
        final JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return null;
        }
        final String trimmed = el.getAsString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String optionalString(final JsonObject obj, final String key, final String fallback) {
        final JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return fallback;
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            final String trimmed = el.getAsString().trim();
            return trimmed.isEmpty() ? fallback : trimmed;
        }
        return fallback;
    }

    private static @Nullable Integer optionalInt(final JsonObject obj, final String key, final int fallback) {
        final JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return fallback;
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            try {
                return el.getAsInt();
            } catch (final NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static List<String> readStringList(final @Nullable JsonElement element) {
        if (element == null || !element.isJsonArray()) {
            return List.of();
        }
        final Set<String> items = new LinkedHashSet<>();
        for (final JsonElement entry : element.getAsJsonArray()) {
            if (entry != null && entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString()) {
                final String trimmed = entry.getAsString().trim();
                if (!trimmed.isEmpty()) {
                    items.add(trimmed);
                }
            }
        }
        return List.copyOf(items);
    }

}
