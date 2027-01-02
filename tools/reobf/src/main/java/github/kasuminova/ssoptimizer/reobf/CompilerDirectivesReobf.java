package github.kasuminova.ssoptimizer.reobf;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import github.kasuminova.ssoptimizer.util.jvm.JvmMemberNames;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 将 named 命名空间的 HotSpot CompilerDirectives JSON 投影为目标游戏版本对应的 obf 签名。
 */
public final class CompilerDirectivesReobf {

    // HotSpot MethodMatcher::parse_method_pattern 对类名与方法名模式各限定最多 255 个 UTF-8 字节。
    static final int HOTSPOT_PATTERN_MAX_UTF8_BYTES = 255;

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    public record MethodMatch(String owner, String name, String descriptor) {
    }

    private CompilerDirectivesReobf() {
    }

    public static void main(String[] args) throws IOException {
        Options options = Options.parse(args);
        reobfuscateFile(options.mapping(), options.input(), options.output());
    }

    public static void reobfuscateFile(Path mappingFile, Path inputFile, Path outputFile) throws IOException {
        Objects.requireNonNull(mappingFile, "mappingFile");
        Objects.requireNonNull(inputFile, "inputFile");
        Objects.requireNonNull(outputFile, "outputFile");
        ReobfMappings mappings = ReobfMappings.read(mappingFile);
        String namedJson = Files.readString(inputFile, StandardCharsets.UTF_8);
        String obfJson = reobfuscateJson(namedJson, mappings);
        AtomicFileWriter.write(outputFile, obfJson, false);
    }

    public static String reobfuscateJson(String namedJson, ReobfMappings mappings) {
        Objects.requireNonNull(namedJson, "namedJson");
        Objects.requireNonNull(mappings, "mappings");
        String source = namedJson.startsWith("\ufeff") ? namedJson.substring(1) : namedJson;
        JsonElement root;
        try {
            root = JsonParser.parseString(source);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("无法解析编译器指令 JSON：" + e.getMessage(), e);
        }
        if (!root.isJsonArray()) {
            throw new IllegalArgumentException("编译器指令顶层必须是 JSON 数组");
        }
        JsonArray blocks = root.getAsJsonArray();
        JsonArray outputBlocks = new JsonArray(blocks.size());
        for (int blockIndex = 0; blockIndex < blocks.size(); blockIndex++) {
            JsonElement blockElement = blocks.get(blockIndex);
            if (!blockElement.isJsonObject()) {
                throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项必须是 JSON 对象");
            }
            JsonObject sourceBlock = blockElement.getAsJsonObject();
            if (!sourceBlock.has("match")) {
                throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项缺少 match 字段");
            }
            JsonObject targetBlock = new JsonObject();
            for (Map.Entry<String, JsonElement> entry : sourceBlock.entrySet()) {
                if ("match".equals(entry.getKey())) {
                    targetBlock.add("match", remapMatchElement(entry.getValue(), mappings, blockIndex));
                } else {
                    targetBlock.add(entry.getKey(), entry.getValue().deepCopy());
                }
            }
            outputBlocks.add(targetBlock);
        }
        return GSON.toJson(outputBlocks) + "\n";
    }

    static String reobfuscateMatch(String entry, ReobfMappings mappings) {
        MethodMatch match = parseMethodMatch(entry);
        String obfOwner = compactClassPattern(mappings.className(match.owner()));
        String obfDescriptor = mappings.descriptor(match.descriptor());
        String mappedMethod = mappings.methodName(match.owner(), match.name(), match.descriptor());
        String sanitizedMethod = compactMethodPattern(JvmMemberNames.sanitize(mappedMethod, true));
        // Windows 版 HotSpot MethodMatcher::parse_method_pattern 拒绝任何非 ASCII 字节，
        // 且签名段不支持通配符；若描述符含非 ASCII 类名，只能省略签名段以保证整份指令文件可加载。
        final String result;
        if (isPureAscii(obfDescriptor)) {
            result = obfOwner + "." + sanitizedMethod + obfDescriptor;
        } else {
            if ("*".equals(obfOwner) && "*".equals(sanitizedMethod)) {
                throw new IllegalStateException("无法为包含非 ASCII 字符的条目生成安全匹配模式：" + entry);
            }
            System.err.println("[CompilerDirectivesReobf] 描述符含非 ASCII 字符，已省略签名段以兼容 Windows HotSpot："
                    + entry + " -> " + obfOwner + "." + sanitizedMethod);
            result = obfOwner + "." + sanitizedMethod;
        }
        if (!isPureAscii(result)) {
            throw new IllegalStateException("生成的 HotSpot 匹配模式仍包含非 ASCII 字符：" + result);
        }
        return result;
    }

    static String compactClassPattern(String obfOwner) {
        if (!isPureAscii(obfOwner)) {
            return toAsciiWildcardPattern(obfOwner, true);
        }
        if (obfOwner.length() <= HOTSPOT_PATTERN_MAX_UTF8_BYTES) {
            return obfOwner;
        }
        int maxContentBytes = HOTSPOT_PATTERN_MAX_UTF8_BYTES - 1;
        int lastSlash = obfOwner.lastIndexOf('/');
        if (lastSlash >= 0 && lastSlash + 1 >= maxContentBytes) {
            return "*" + obfOwner.substring(obfOwner.length() - maxContentBytes);
        }
        return obfOwner.substring(0, maxContentBytes) + "*";
    }

    static String compactMethodPattern(String methodName) {
        if (!isPureAscii(methodName)) {
            return toAsciiWildcardPattern(methodName, false);
        }
        if (methodName.length() <= HOTSPOT_PATTERN_MAX_UTF8_BYTES) {
            return methodName;
        }
        return methodName.substring(0, HOTSPOT_PATTERN_MAX_UTF8_BYTES - 1) + "*";
    }

    /**
     * 将含非 ASCII 字符的类名或方法名转为 Windows HotSpot 可解析的纯 ASCII 通配符模式。
     * HotSpot 仅支持首尾通配符（Prefix/Suffix/Substring/Any），不允许中间出现 '*'，且上限为 255 字节。
     */
    private static String toAsciiWildcardPattern(String raw, boolean className) {
        int bestStart = -1;
        int bestEnd = -1;
        int lastSlash = className ? raw.lastIndexOf('/') : -1;
        int preferredSuffixStart = -1;
        int preferredSuffixEnd = -1;

        int i = 0;
        while (i < raw.length()) {
            if (!isSafeAsciiPatternChar(raw.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            while (i < raw.length() && isSafeAsciiPatternChar(raw.charAt(i))) {
                i++;
            }
            int end = i;
            if (className && lastSlash >= 0 && start <= lastSlash && end == raw.length() && end > lastSlash + 1) {
                preferredSuffixStart = start;
                preferredSuffixEnd = end;
            }
            int len = end - start;
            int bestLen = bestEnd - bestStart;
            if (len > bestLen || (len == bestLen && end == raw.length())) {
                bestStart = start;
                bestEnd = end;
            }
        }
        if (preferredSuffixStart >= 0) {
            bestStart = preferredSuffixStart;
            bestEnd = preferredSuffixEnd;
        }
        if (bestStart < 0 || bestStart == bestEnd) {
            return "*";
        }

        boolean leadingStar = bestStart > 0;
        boolean trailingStar = bestEnd < raw.length();
        String segment = raw.substring(bestStart, bestEnd);
        int maxSegmentLen = HOTSPOT_PATTERN_MAX_UTF8_BYTES - (leadingStar ? 1 : 0) - (trailingStar ? 1 : 0);
        if (segment.length() > maxSegmentLen) {
            if (leadingStar && !trailingStar) {
                segment = segment.substring(segment.length() - maxSegmentLen);
            } else {
                trailingStar = true;
                maxSegmentLen = HOTSPOT_PATTERN_MAX_UTF8_BYTES - (leadingStar ? 1 : 0) - 1;
                segment = segment.substring(0, maxSegmentLen);
            }
        }
        return (leadingStar ? "*" : "") + segment + (trailingStar ? "*" : "");
    }

    private static boolean isPureAscii(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 0x7F) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeAsciiPatternChar(char c) {
        return c >= 0x21 && c <= 0x7E && c != '*';
    }

    static MethodMatch parseMethodMatch(String entry) {
        if (entry == null || entry.isEmpty()) {
            throw new IllegalArgumentException("方法匹配条目不能为空");
        }
        int paren = entry.indexOf('(');
        if (paren <= 0) {
            throw new IllegalArgumentException("方法匹配条目缺少方法描述符：" + entry);
        }
        int dot = entry.lastIndexOf('.', paren - 1);
        if (dot <= 0 || dot + 1 >= paren) {
            throw new IllegalArgumentException("方法匹配条目格式无效（需要 owner.name(desc)）：" + entry);
        }
        String owner = entry.substring(0, dot);
        String name = entry.substring(dot + 1, paren);
        String descriptor = entry.substring(paren);
        validateInternalClassName(owner, entry);
        validateMethodName(name, entry);
        validateMethodDescriptor(descriptor, entry);
        return new MethodMatch(owner, name, descriptor);
    }

    private static JsonElement remapMatchElement(JsonElement matchElement, ReobfMappings mappings, int blockIndex) {
        if (matchElement.isJsonPrimitive() && matchElement.getAsJsonPrimitive().isString()) {
            return new JsonPrimitive(reobfuscateMatch(matchElement.getAsString(), mappings));
        }
        if (!matchElement.isJsonArray()) {
            throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项的 match 必须是字符串或字符串数组");
        }
        JsonArray sourceMatches = matchElement.getAsJsonArray();
        if (sourceMatches.isEmpty()) {
            throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项的 match 数组不能为空");
        }
        JsonArray remapped = new JsonArray(sourceMatches.size());
        for (int i = 0; i < sourceMatches.size(); i++) {
            JsonElement item = sourceMatches.get(i);
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项的 match[" + i + "] 必须是字符串");
            }
            remapped.add(reobfuscateMatch(item.getAsString(), mappings));
        }
        return remapped;
    }

    private static void validateInternalClassName(String name, String rawEntry) {
        if (name.isEmpty() || name.startsWith("/") || name.endsWith("/") || name.contains("//")) {
            throw new IllegalArgumentException("方法匹配条目包含无效内部类名 (" + name + ")：" + rawEntry);
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isWhitespace(c) || c == '.' || c == ';' || c == '[' || c == '(' || c == ')' || c == '*') {
                throw new IllegalArgumentException("方法匹配条目包含非法类名字符 (" + name + ")：" + rawEntry);
            }
        }
    }

    private static void validateMethodName(String name, String rawEntry) {
        if (name.isEmpty()) {
            throw new IllegalArgumentException("方法匹配条目缺少方法名：" + rawEntry);
        }
        if ("<init>".equals(name) || "<clinit>".equals(name)) {
            return;
        }
        if (JvmMemberNames.isInvalid(name, true)) {
            throw new IllegalArgumentException("方法匹配条目包含非法 JVM 方法名 (" + name + ")：" + rawEntry);
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isWhitespace(c) || c == '*' || c == '(' || c == ')') {
                throw new IllegalArgumentException("方法匹配条目包含不支持的方法名字符 (" + name + ")：" + rawEntry);
            }
        }
    }

    private static void validateMethodDescriptor(String descriptor, String rawEntry) {
        if (descriptor.length() < 3 || descriptor.charAt(0) != '(') {
            throw new IllegalArgumentException("方法匹配条目包含无效方法描述符：" + rawEntry);
        }
        int index = 1;
        while (index < descriptor.length() && descriptor.charAt(index) != ')') {
            index = consumeFieldType(descriptor, index, rawEntry);
        }
        if (index >= descriptor.length() || descriptor.charAt(index) != ')') {
            throw new IllegalArgumentException("方法描述符缺少右括号：" + rawEntry);
        }
        index++;
        if (index >= descriptor.length()) {
            throw new IllegalArgumentException("方法描述符缺少返回类型：" + rawEntry);
        }
        if (descriptor.charAt(index) == 'V') {
            index++;
        } else {
            index = consumeFieldType(descriptor, index, rawEntry);
        }
        if (index != descriptor.length()) {
            throw new IllegalArgumentException("方法描述符末尾存在多余内容：" + rawEntry);
        }
    }

    private static int consumeFieldType(String descriptor, int start, String rawEntry) {
        int index = start;
        while (index < descriptor.length() && descriptor.charAt(index) == '[') {
            index++;
        }
        if (index >= descriptor.length()) {
            throw new IllegalArgumentException("方法描述符中数组类型不完整：" + rawEntry);
        }
        char c = descriptor.charAt(index);
        return switch (c) {
            case 'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z' -> index + 1;
            case 'L' -> {
                int semi = descriptor.indexOf(';', index + 1);
                if (semi < 0) {
                    throw new IllegalArgumentException("方法描述符中对象类型缺少分号：" + rawEntry);
                }
                validateInternalClassName(descriptor.substring(index + 1, semi), rawEntry);
                yield semi + 1;
            }
            default -> throw new IllegalArgumentException("方法描述符包含非法类型字符 '" + c + "'：" + rawEntry);
        };
    }

    private record Options(Path mapping, Path input, Path output) {

        private static final Set<String> SUPPORTED = Set.of("--mapping", "--input", "--output");

        static Options parse(String[] args) throws IOException {
            if (args.length == 0 || args.length % 2 != 0) {
                throw new IOException("用法：--mapping <tiny.gz> --input <compiler-directives-named.json> --output <obf-compiler-directives.json>");
            }
            var values = new LinkedHashMap<String, Path>();
            for (int i = 0; i < args.length; i += 2) {
                String option = args[i];
                if (!SUPPORTED.contains(option)) {
                    throw new IOException("未知选项：" + option);
                }
                if (values.putIfAbsent(option, Path.of(args[i + 1])) != null) {
                    throw new IOException("选项仅允许指定一次：" + option);
                }
            }
            Path mapping = require(values, "--mapping");
            Path input = require(values, "--input").toAbsolutePath().normalize();
            Path output = require(values, "--output").toAbsolutePath().normalize();
            if (input.equals(output) || (Files.exists(output) && Files.isSameFile(input, output))) {
                throw new IOException("输入与输出路径不能指向同一文件：" + input);
            }
            return new Options(mapping, input, output);
        }

        private static Path require(Map<String, Path> values, String option) throws IOException {
            Path path = values.get(option);
            if (path == null) {
                throw new IOException("缺少必需选项：" + option);
            }
            return path;
        }

    }

}
