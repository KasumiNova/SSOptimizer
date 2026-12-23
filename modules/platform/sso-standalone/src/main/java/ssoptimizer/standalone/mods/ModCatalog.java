package ssoptimizer.standalone.mods;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class ModCatalog {
    public record Archive(String modId, Path path, boolean named, Path declaredPath, Path modRoot) {
        Archive(String modId, Path path, boolean named) { this(modId, path, named, path, path.getParent()); }
    }

    public record Selection(List<Archive> archives, List<String> plugins, List<String> enabledIds,
                            Map<String, String> enabledVersions) {
        public Selection(List<Archive> archives, List<String> plugins, List<String> enabledIds) {
            this(archives, plugins, enabledIds, Map.of());
        }
    }

    private record Mod(String id, String name, String version, String sortKey, Path dir, JsonObject info) {}

    private static final System.Logger LOG = System.getLogger(ModCatalog.class.getName());

    private ModCatalog() {}

    public static Selection selection(Path modsDir, List<String> enabledIds) throws IOException {
        Path root = modsDir.toAbsolutePath().normalize();
        Set<String> enabled = new LinkedHashSet<>(enabledIds);
        if (enabled.isEmpty() || !Files.isDirectory(root)) return new Selection(List.of(), List.of(), List.of());

        Map<String, Mod> selected = new LinkedHashMap<>();
        try (var entries = Files.list(root)) {
            for (Path dir : entries.filter(Files::isDirectory).toList()) {
                Path file = dir.resolve("mod_info.json");
                if (!Files.isRegularFile(file)) continue;
                JsonObject info = readJsonObject(file);
                if (info == null) continue;
                String id = stringOrNull(info.get("id"));
                if (id == null || id.isBlank() || !enabled.contains(id)) continue;
                String name = stringOrNull(info.get("name"));
                if (name == null) name = id;
                String version = extractVersion(info.get("version"));
                String sort = stringOrNull(info.get("sortString"));
                Mod mod = new Mod(id, name, version, (sort == null || sort.isEmpty()) ? name : sort, dir, info);
                Mod existing = selected.putIfAbsent(id, mod);
                if (existing != null) {
                    LOG.log(System.Logger.Level.WARNING, "重复的模组 id {0}，保留 {1}，跳过 {2}", id, existing.dir, dir);
                }
            }
        }

        var missing = new LinkedHashSet<>(enabled);
        missing.removeAll(selected.keySet());
        if (!missing.isEmpty()) {
            LOG.log(System.Logger.Level.WARNING, "本次启动跳过未安装的模组：{0}", missing);
            enabled.removeAll(missing);
        }

        var mods = new ArrayList<>(selected.values());
        mods.sort(Comparator.comparing(Mod::sortKey).thenComparing(Mod::name));
        var archives = new ArrayList<Archive>();
        var plugins = new ArrayList<String>();
        var seen = new LinkedHashSet<Path>();
        for (Mod mod : mods.reversed()) {
            String plugin = stringOrNull(mod.info.get("modPlugin"));
            if (plugin != null && !plugin.isBlank()) plugins.add(plugin);
            String namespace = stringOrNull(mod.info.get("ssoptimizerNamespace"));
            boolean named = "named".equals(namespace);
            JsonElement jarsEl = mod.info.get("jars");
            if (jarsEl == null || !jarsEl.isJsonArray()) continue;
            for (JsonElement item : jarsEl.getAsJsonArray()) {
                String jarEntry = stringOrNull(item);
                if (jarEntry == null || jarEntry.isBlank()) continue;
                Path declared = mod.dir.resolve(jarEntry).normalize();
                Path resolved = resolveJarPath(mod.dir, declared);
                if (resolved == null) {
                    LOG.log(System.Logger.Level.WARNING, "模组 {0} 声明的 jar 不存在，已跳过：{1}", mod.id, declared);
                    continue;
                }
                if (!resolved.equals(declared)) {
                    LOG.log(System.Logger.Level.WARNING, "模组 {0} 的 jar 路径大小写不匹配：声明 {1}，实际 {2}", mod.id, declared, resolved);
                }
                if (seen.add(resolved)) {
                    archives.add(new Archive(mod.id, resolved, named, declared, mod.dir));
                }
            }
        }
        var enabledVersions = new LinkedHashMap<String, String>();
        for (String id : enabled) {
            Mod mod = selected.get(id);
            if (mod != null) {
                enabledVersions.put(id, mod.version);
            }
        }
        return new Selection(List.copyOf(archives), List.copyOf(plugins), List.copyOf(enabled), Map.copyOf(enabledVersions));
    }

    public static List<String> enabledIds(Path modsDir) throws IOException {
        Path file = modsDir.resolve("enabled_mods.json");
        if (!Files.isRegularFile(file)) return List.of();
        JsonObject root = readJsonObject(file);
        if (root == null) return List.of();
        JsonElement list = root.get("enabledMods");
        if (list == null || !list.isJsonArray()) return List.of();
        var ids = new LinkedHashSet<String>();
        for (JsonElement item : list.getAsJsonArray()) {
            String id = stringOrNull(item);
            if (id != null && !id.isBlank()) ids.add(id);
        }
        return List.copyOf(ids);
    }

    private static JsonObject readJsonObject(Path path) {
        try {
            String text = stripTrailingCommas(Files.readString(path));
            try (JsonReader reader = new JsonReader(new StringReader(text))) {
                reader.setStrictness(Strictness.LENIENT);
                JsonElement element = JsonParser.parseReader(reader);
                return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
            }
        } catch (Exception e) {
            LOG.log(System.Logger.Level.WARNING, "无法解析 JSON 文件，已跳过：" + path, e);
            return null;
        }
    }

    // Gson 宽松模式会把数组尾逗号解析成 null，先清除紧邻右括号前的逗号并跳过字符串和注释。
    private static String stripTrailingCommas(String text) {
        char[] chars = text.toCharArray();
        char quote = 0;
        int last = -1;
        for (int i = 0; i < chars.length; i++) {
            char c = chars[i];
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) { quote = 0; last = i; }
                continue;
            }
            if (c == '\'' || c == '"') { quote = c; continue; }
            if (Character.isWhitespace(c)) continue;
            char next = i + 1 < chars.length ? chars[i + 1] : 0;
            if (c == '#' || (c == '/' && next == '/')) {
                while (i < chars.length && chars[i] != '\n' && chars[i] != '\r') chars[i++] = ' ';
                i--;
                continue;
            }
            if (c == '/' && next == '*') {
                int end = text.indexOf("*/", i + 2);
                int limit = end < 0 ? chars.length - 1 : end + 1;
                for (; i <= limit; i++) {
                    if (chars[i] != '\r' && chars[i] != '\n') chars[i] = ' ';
                }
                i--;
                continue;
            }
            if ((c == ']' || c == '}') && last >= 0 && chars[last] == ',') chars[last] = ' ';
            last = i;
        }
        return new String(chars);
    }

    static String extractVersion(JsonElement element) {
        if (element == null || element.isJsonNull()) {
            return "";
        }
        if (element.isJsonPrimitive()) {
            return element.getAsString().trim();
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            String major = primitiveString(obj.get("major"));
            String minor = primitiveString(obj.get("minor"));
            String patch = primitiveString(obj.get("patch"));
            var parts = new ArrayList<String>(3);
            if (!major.isEmpty()) parts.add(major);
            if (!minor.isEmpty()) parts.add(minor);
            if (!patch.isEmpty()) parts.add(patch);
            return String.join(".", parts);
        }
        return "";
    }

    private static String primitiveString(JsonElement element) {
        return element != null && element.isJsonPrimitive() ? element.getAsString().trim() : "";
    }

    private static String stringOrNull(JsonElement element) {
        return element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()
                ? element.getAsString() : null;
    }

    private static Path resolveJarPath(Path modDir, Path declared) throws IOException {
        if (Files.isRegularFile(declared)) return declared;
        if (!declared.startsWith(modDir)) return null;
        Path current = modDir;
        for (Path component : modDir.relativize(declared)) {
            String name = component.toString();
            Path exact = current.resolve(name);
            if (Files.exists(exact, LinkOption.NOFOLLOW_LINKS)) {
                current = exact;
                continue;
            }
            if (!Files.isDirectory(current)) return null;
            String folded = name.toLowerCase(Locale.ROOT);
            try (var entries = Files.list(current)) {
                var matches = entries.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).equals(folded))
                        .sorted().toList();
                if (matches.isEmpty()) return null;
                current = matches.getFirst();
            }
        }
        return Files.isRegularFile(current) ? current : null;
    }
}
