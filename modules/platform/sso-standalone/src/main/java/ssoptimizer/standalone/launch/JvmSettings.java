package ssoptimizer.standalone.launch;

import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

final class JvmSettings {
    private static final String DIRECTIVES = "${compilerDirectives}";
    private static final String DIRECTIVE_OPTION = "-XX:CompilerDirectivesFile=";
    private static final String DEFAULT_DIRECTIVES = """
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
            """;
    private static final Set<String> LEGACY_NORMALIZED_DIRECTIVES = Set.of(
            normalizeDirectiveText("""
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
                    """)
    );

    private JvmSettings() {}

    record Options(List<String> vm, List<String> game) {}

    static Path configure(GameInstall game, Path work) throws IOException {
        Path file = work.resolve("jvm.args");
        if (Files.exists(file)) return file;
        StringBuilder text = new StringBuilder("""
                # UTF-8，每行一个游戏 JVM 参数。空行及以 # 开头的行忽略；路径含空格也无需引号。
                # 启动器 JVM 显式指定的 SSO 系统属性优先于本文件。
                # 内存：-Xms 是初始堆，-Xmx 是堆上限，-Xss 是每个线程的栈。m 表示 MiB，k 表示 KiB。
                """);
        text.append("-Xms512m\n-Xmx6144m\n-Xss4096k\n");
        text.append("""
                # HotSpot 编译和垃圾回收：默认使用 ZGC，预先提交初始堆。切换收集器时请替换 -XX:+UseZGC。
                -XX:+UnlockDiagnosticVMOptions
                -XX:+PrintCommandLineFlags
                -XX:+TieredCompilation
                -XX:+AlwaysPreTouch
                -XX:+UseZGC
                -XX:+UseCompactObjectHeaders
                -XX:+ExplicitGCInvokesConcurrent
                -XX:ReservedCodeCacheSize=512m
                -XX:LiveNodeCountInliningCutoff=12000
                # 使用工作目录下的 compiler-directives.json（对巨型方法限制 C2 内联以防寄存器分配耗时激增）。
                -XX:CompilerDirectivesFile=${compilerDirectives}
                -Djdk.xml.maxElementDepth=10000
                # 与原版 Starsector 一致默认关闭字节码校验，避免校验器提前解析未执行分支触发脚本沙盒误报；使用 -Xverify:all 可开启全部字节码校验。
                -XX:-BytecodeVerificationLocal
                -XX:-BytecodeVerificationRemote
                -Djava.util.Arrays.useLegacyMergeSort=true
                --enable-preview

                # SSOptimizer 优化选项请在游戏内「设置 -> SSOptimizer」或工作目录 ssoptimizer.json 中调整。
                """);
        text.append("\n# 分隔线之后每行一个传给游戏的参数；启动命令 -- 后的参数会追加到这些参数之后。\n--\n");
        String content = text.toString();
        if (java.io.File.separatorChar == '\\') content = "\ufeff" + content.replace("\n", "\r\n");
        write(file, content);
        return file;
    }

    static Options read(GameInstall game, Path work) throws IOException {
        return read(game, work, LaunchPathArgs.resolveNativeCharset(), LaunchPathArgs.defaultTempDir());
    }

    static Options read(GameInstall game, Path work, Charset nativeCharset, Path fallbackTempDir) throws IOException {
        Path file = configure(game, work);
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
            if (line == 1 && raw.startsWith("\ufeff")) raw = raw.substring(1);
            if (raw.isBlank() || raw.stripLeading().startsWith("#")) continue;
            if (gameArgs) { tail.add(raw); continue; }
            String arg = raw.stripLeading();
            if (arg.stripTrailing().equals("--")) { gameArgs = true; continue; }
            if (!arg.startsWith("-D")) arg = arg.stripTrailing();
            if (arg.equals(DIRECTIVE_OPTION + DIRECTIVES)) {
                Path directives = compilerDirectives(work);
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

    private static Path compilerDirectives(Path work) throws IOException {
        Path directives = work.resolve("compiler-directives.json");
        if (Files.notExists(directives)) {
            write(directives, DEFAULT_DIRECTIVES);
            return directives;
        }
        String existing = Files.readString(directives, StandardCharsets.UTF_8);
        if (isLegacyDefaultDirectives(existing)) {
            write(directives, DEFAULT_DIRECTIVES);
        }
        return directives;
    }

    static boolean isLegacyDefaultDirectives(String text) {
        return LEGACY_NORMALIZED_DIRECTIVES.contains(normalizeDirectiveText(text));
    }

    private static String normalizeDirectiveText(String text) {
        if (text.startsWith("\ufeff")) text = text.substring(1);
        return text.replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    private static void write(Path file, String text) throws IOException {
        AtomicFileWriter.write(file, text, false);
    }

    static boolean gameOption(String name) {
        return name.startsWith("ssoptimizer.") && !name.startsWith("ssoptimizer.standalone.") && !name.startsWith("ssoptimizer.native.path");
    }

}
