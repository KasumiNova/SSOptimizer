package ssoptimizer.standalone.launch;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import github.kasuminova.ssoptimizer.util.digest.Digests;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import org.jspecify.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

final class JvmSettings {

    private static final System.Logger LOG = System.getLogger(JvmSettings.class.getName());

    private static final String DIRECTIVES       = "${compilerDirectives}";
    private static final String DIRECTIVE_OPTION = "-XX:CompilerDirectivesFile=";

    private static final String DIRECTIVES_FILE_NAME      = "compiler-directives.json";
    private static final String DIRECTIVES_SHA_FILE_NAME  = "compiler-directives.sha256";
    private static final String NAMED_DIRECTIVES_RESOURCE = "/ssoptimizer/compiler-directives-named.json";

    private static final Set<String> LEGACY_NORMALIZED_DIRECTIVES = Set.of(
            normalizeDirectiveText(
                    """
                            [
                              { "match": ["com/fs/starfarer/combat/*.*"], "c1": {"Exclude": false}, "c2": {"Exclude": true} },
                              { "match": ["com/fs/graphics/*.*", "com/fs/state/*.*", "com/fs/util/*.*"], "c1": {"Exclude": true}, "c2": {"Exclude": false, "Vectorize": true} }
                            ]
                            """),
            normalizeDirectiveText("""
                    [
                      {
                        "match": [
                          "com/fs/starfarer/combat/entities/Ship.advance",
                          "com/fs/starfarer/combat/entities/Ship.render",
                          "com/fs/starfarer/combat/entities/terrain/Planet.render3d",
                          "com/fs/starfarer/campaign/ai/TacticalModule.advance",
                          "org/dark/shaders/light/LightShader.*",
                          "org/dark/shaders/util/ShaderLib.renderForeground",
                          "org/dark/graphics/plugins/ShipDestructionEffects.advance"
                        ],
                        "c2": { "Inline": ["-*.*"] }
                      }
                    ]
                    """),
            normalizeDirectiveText(
                    """
                            [
                              {
                                "match": [
                                  "com/fs/starfarer/combat/entities/Ship.advance",
                                  "com/fs/starfarer/combat/entities/Ship.render",
                                  "com/fs/starfarer/combat/entities/terrain/Planet.render3d",
                                  "com/fs/starfarer/campaign/ai/TacticalModule.advance",
                                  "com/fs/starfarer/combat/ai/attack/AttackAIModule.evaluateAttackGroup",
                                  "com/fs/starfarer/combat/ai/attack/AttackAIModule.o00000(ILcom/fs/starfarer/combat/entities/Ship;)Lcom/fs/starfarer/combat/ai/attack/A;",
                                  "com/fs/starfarer/combat/ai/ThreatEvalAI.evaluateShipThreat",
                                  "com/fs/starfarer/combat/ai/D.new(Lcom/fs/starfarer/combat/entities/Ship;Lcom/fs/starfarer/combat/ai/D$Oo;)V",
                                  "com/fs/starfarer/combat/ai/FiringSolutionEval.computeIncomingWeaponDamage",
                                  "com/fs/starfarer/combat/ai/ooOO.o00000(FFFLcom/fs/starfarer/combat/ai/ooOO$o;)V",
                                  "com/fs/starfarer/combat/CollisionEngine.checkCollisions",
                                  "com/fs/starfarer/combat/E/oOOO.super(Ljava/util/List;F)V",
                                  "org/dark/shaders/light/LightShader.*",
                                  "org/dark/shaders/util/ShaderLib.renderForeground",
                                  "org/dark/graphics/plugins/ShipDestructionEffects.advance"
                                ],
                                "c2": { "Inline": ["-*.*"] }
                              }
                            ]
                            """));

    private static final Set<JsonElement> LEGACY_DIRECTIVE_TREES = LEGACY_NORMALIZED_DIRECTIVES.stream()
            .map(JsonParser::parseString)
            .collect(Collectors.toUnmodifiableSet());

    private JvmSettings() {
    }

    record Options(
            List<String> vm,
            List<String> game
    ) {
    }

    static Path configure(GameInstall game, Path work, @Nullable TargetBundle target) throws IOException {
        Path file = work.resolve("jvm.args");
        if (Files.notExists(file)) {
            StringBuilder text = new StringBuilder("""
                    # UTF-8，每行一个游戏 JVM 参数。空行及以 # 开头的行忽略；路径含空格也无需引号。
                    # 启动器 JVM 显式指定的 SSO 系统属性优先于本文件。
                    # 内存：-Xms 是初始堆，-Xmx 是堆上限，-Xss 是每个线程的栈。m 表示 MiB，k 表示 KiB。
                    """);
            text.append("-Xms512m\n-Xmx6144m\n-Xss4096k\n");
            text.append("""
                    # HotSpot 编译和垃圾回收：默认使用 ZGC，预先提交初始堆。切换收集器时请替换 -XX:+UseZGC。
                    -XX:+PrintCommandLineFlags
                    -XX:+TieredCompilation
                    -XX:+AlwaysPreTouch
                    -XX:+UseZGC
                    -XX:+UseCompactObjectHeaders
                    -XX:+ExplicitGCInvokesConcurrent
                    -XX:ReservedCodeCacheSize=512m
                    -XX:LiveNodeCountInliningCutoff=12000
                    # 使用工作目录下的 compiler-directives.json（对巨型方法限制 C2 编译或内联以防寄存器分配耗时激增）。
                    -XX:CompilerDirectivesFile=${compilerDirectives}
                    -Djdk.xml.maxElementDepth=10000
                    # 启动器默认关闭字节码校验（避免校验器提前解析未执行分支触发脚本沙盒误报）；使用 -Xverify:all 可覆盖开启全部字节码校验。
                    -Djava.util.Arrays.useLegacyMergeSort=true

                    # SSOptimizer 优化选项请在游戏内「设置 -> SSOptimizer」或工作目录 ssoptimizer.json 中调整。
                    """);
            text.append("\n# 分隔线之后每行一个传给游戏的参数；启动命令 -- 后的参数会追加到这些参数之后。\n--\n");
            String content = text.toString();
            if (File.separatorChar == '\\') {
                content = "\ufeff" + content.replace("\n", "\r\n");
            }
            write(file, content);
        }
        syncCompilerDirectives(work, target);
        return file;
    }

    static Options read(GameInstall game, Path work, @Nullable TargetBundle target) throws IOException {
        return read(game, work, target, LaunchPathArgs.resolveNativeCharset(), LaunchPathArgs.defaultTempDir());
    }

    static Options read(GameInstall game, Path work, @Nullable TargetBundle target, Charset nativeCharset, @Nullable Path fallbackTempDir)
            throws IOException {
        Path file = configure(game, work, target);
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (MalformedInputException e) {
            throw new IOException("无法按 UTF-8 读取 JVM 参数文件，请将其保存为 UTF-8 编码：" + file, e);
        }
        var vm = new ArrayList<String>();
        var tail = new ArrayList<String>();
        int line = 0;
        boolean gameArgs = false;
        for (String raw : lines) {
            line++;
            if (line == 1 && raw.startsWith("\ufeff")) {
                raw = raw.substring(1);
            }
            if (raw.isBlank() || raw.stripLeading().startsWith("#")) {
                continue;
            }
            if (gameArgs) {
                tail.add(raw);
                continue;
            }
            String arg = raw.stripLeading();
            if (arg.stripTrailing().equals("--")) {
                gameArgs = true;
                continue;
            }
            if (!arg.startsWith("-D")) {
                arg = arg.stripTrailing();
            }
            if (arg.equals(DIRECTIVE_OPTION + DIRECTIVES)) {
                Path directives = work.resolve(DIRECTIVES_FILE_NAME);
                LaunchPathArgs.resolveCompilerDirectivesOption(game.core(), directives, nativeCharset, fallbackTempDir)
                        .ifPresent(vm::add);
                continue;
            }
            if (arg.startsWith(DIRECTIVE_OPTION)) {
                LaunchPathArgs.resolveDirectivesArg(arg, game.core(), nativeCharset, fallbackTempDir)
                        .ifPresent(vm::add);
                continue;
            }
            vm.add(arg);
        }
        return new Options(List.copyOf(vm), List.copyOf(tail));
    }

    enum DirectiveSyncAction {
        WRITE_TEMPLATE_AND_SHA,
        RECORD_SHA_ONLY,
        KEEP_EXISTING
    }

    private static Path syncCompilerDirectives(Path work, @Nullable TargetBundle target) throws IOException {
        Path directives = work.resolve(DIRECTIVES_FILE_NAME);
        Path shaFile = work.resolve("cache").resolve(DIRECTIVES_SHA_FILE_NAME);
        String template = loadDirectivesTemplate(target);
        String templateNormalized = normalizeDirectiveText(template);
        String templateSha = Digests.sha256Hex(templateNormalized);
        String existing = null;
        if (Files.exists(directives)) {
            try {
                existing = Files.readString(directives, StandardCharsets.UTF_8);
            } catch (MalformedInputException e) {
                throw new IOException("无法按 UTF-8 读取编译器指令文件，请将其保存为 UTF-8 编码：" + directives, e);
            }
        }
        String recordedSha = readRecordedSha(shaFile);
        switch (decideDirectiveSync(existing, recordedSha, templateNormalized)) {
            case WRITE_TEMPLATE_AND_SHA -> {
                write(directives, template);
                write(shaFile, templateSha + "\n");
            }
            case RECORD_SHA_ONLY -> write(shaFile, templateSha + "\n");
            case KEEP_EXISTING -> {
            }
        }
        return directives;
    }

    static DirectiveSyncAction decideDirectiveSync(@Nullable String existingText, @Nullable String recordedSha, String templateText) {
        if (existingText == null) {
            return DirectiveSyncAction.WRITE_TEMPLATE_AND_SHA;
        }
        String templateNormalized = normalizeDirectiveText(templateText);
        String existingNormalized = normalizeDirectiveText(existingText);
        String existingSha = Digests.sha256Hex(existingNormalized);
        if (existingNormalized.equals(templateNormalized)) {
            return recordedSha != null && recordedSha.equalsIgnoreCase(existingSha)
                    ? DirectiveSyncAction.KEEP_EXISTING
                    : DirectiveSyncAction.RECORD_SHA_ONLY;
        }
        boolean managed = isLegacyDefaultDirectivesNormalized(existingNormalized)
                || (recordedSha != null && recordedSha.equalsIgnoreCase(existingSha));
        return managed ? DirectiveSyncAction.WRITE_TEMPLATE_AND_SHA : DirectiveSyncAction.KEEP_EXISTING;
    }

    private static String loadDirectivesTemplate(@Nullable TargetBundle target) throws IOException {
        Path source = target != null ? target.compilerDirectives() : null;
        if (source != null) {
            if (!Files.isRegularFile(source)) {
                throw new IOException("缺少版本对应的编译器指令文件：" + source);
            }
            return Files.readString(source, StandardCharsets.UTF_8);
        }
        try (InputStream stream = JvmSettings.class.getResourceAsStream(NAMED_DIRECTIVES_RESOURCE)) {
            if (stream == null) {
                throw new IOException("缺少内置编译器指令模板资源：" + NAMED_DIRECTIVES_RESOURCE);
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static @Nullable String readRecordedSha(Path shaFile) throws IOException {
        if (!Files.isRegularFile(shaFile)) {
            return null;
        }
        String text = Files.readString(shaFile, StandardCharsets.UTF_8).strip();
        return text.isEmpty() ? null : text;
    }

    static boolean isLegacyDefaultDirectives(String text) {
        return isLegacyDefaultDirectivesNormalized(normalizeDirectiveText(text));
    }

    private static boolean isLegacyDefaultDirectivesNormalized(String normalized) {
        if (LEGACY_NORMALIZED_DIRECTIVES.contains(normalized)) {
            return true;
        }
        try {
            return LEGACY_DIRECTIVE_TREES.contains(JsonParser.parseString(normalized));
        } catch (JsonParseException e) {
            LOG.log(System.Logger.Level.DEBUG, "历史编译器指令 JSON 解析失败，按非默认模板处理: {0}", e.getMessage());
            return false;
        }
    }

    private static String normalizeDirectiveText(String text) {
        if (text.startsWith("\ufeff")) {
            text = text.substring(1);
        }
        return text.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    private static void write(Path file, String text) throws IOException {
        AtomicFileWriter.write(file, text, false);
    }

    static boolean gameOption(String name) {
        return name.startsWith("ssoptimizer.") && !name.startsWith("ssoptimizer.standalone.") && !name.startsWith("ssoptimizer.native.path");
    }

}
