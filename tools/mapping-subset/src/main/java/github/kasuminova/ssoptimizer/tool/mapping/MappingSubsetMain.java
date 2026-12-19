package github.kasuminova.ssoptimizer.tool.mapping;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 映射子集投影与 reobf 字节码等价性验证命令行入口。
 */
public final class MappingSubsetMain {
    private MappingSubsetMain() {
    }

    public static void main(final String[] args) {
        final int code = run(args, System.out, System.err);
        if (code != 0) {
            System.exit(code);
        }
    }

    static int run(final String[] args, final PrintStream out, final PrintStream err) {
        if (args == null || args.length == 0) {
            printUsage(err);
            return 2;
        }
        try {
            return switch (args[0]) {
                case "project" -> runProject(args, out);
                case "verify-reobf" -> runVerifyReobf(args, out, err);
                case "migrate" -> runMigrate(args, out);
                default -> {
                    err.println("未知子命令: " + args[0]);
                    printUsage(err);
                    yield 2;
                }
            };
        } catch (final IllegalArgumentException | IOException e) {
            err.println("执行失败: " + e.getMessage());
            return 1;
        }
    }

    private static int runProject(final String[] args, final PrintStream out) throws IOException {
        Path full = null;
        Path output = null;
        final List<Path> scans = new ArrayList<>();
        final List<Path> namedGames = new ArrayList<>();
        MappingSubsetProjector.ProjectionMode mode = MappingSubsetProjector.ProjectionMode.MINIMAL;

        for (int i = 1; i < args.length; i += 2) {
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("参数缺少取值: " + args[i]);
            }
            final String option = args[i];
            final String value = args[i + 1];
            switch (option) {
                case "--full" -> {
                    if (full != null) {
                        throw new IllegalArgumentException("--full 仅允许指定一次");
                    }
                    full = Path.of(value);
                }
                case "--output" -> {
                    if (output != null) {
                        throw new IllegalArgumentException("--output 仅允许指定一次");
                    }
                    output = Path.of(value);
                }
                case "--scan" -> scans.add(Path.of(value));
                case "--named-game" -> namedGames.add(Path.of(value));
                case "--mode" -> mode = MappingSubsetProjector.ProjectionMode.parse(value);
                default -> throw new IllegalArgumentException("未知的 project 参数: " + option);
            }
        }

        if (full == null) {
            throw new IllegalArgumentException("缺少必需参数: --full");
        }
        if (output == null) {
            throw new IllegalArgumentException("缺少必需参数: --output");
        }
        if (scans.isEmpty()) {
            throw new IllegalArgumentException("至少需要指定一个 --scan 路径");
        }

        final MappingSubsetProjector.ProjectionStats stats =
                MappingSubsetProjector.projectToFile(full, output, scans, namedGames, mode);
        out.printf("Mapping subset projected (%s): classes=%d, fields=%d, methods=%d, gzipBytes=%d, seeds=%d, closure=%d -> %s%n",
                mode.cliValue(),
                stats.classCount(),
                stats.fieldCount(),
                stats.methodCount(),
                stats.gzipBytes(),
                stats.seedClassCount(),
                stats.closedClassCount(),
                output.toAbsolutePath().normalize());
        return 0;
    }

    private static int runVerifyReobf(final String[] args, final PrintStream out, final PrintStream err) throws IOException {
        Path fullJar = null;
        Path subsetJar = null;

        for (int i = 1; i < args.length; i += 2) {
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("参数缺少取值: " + args[i]);
            }
            final String option = args[i];
            final String value = args[i + 1];
            switch (option) {
                case "--full-jar" -> {
                    if (fullJar != null) {
                        throw new IllegalArgumentException("--full-jar 仅允许指定一次");
                    }
                    fullJar = Path.of(value);
                }
                case "--subset-jar" -> {
                    if (subsetJar != null) {
                        throw new IllegalArgumentException("--subset-jar 仅允许指定一次");
                    }
                    subsetJar = Path.of(value);
                }
                default -> throw new IllegalArgumentException("未知的 verify-reobf 参数: " + option);
            }
        }

        if (fullJar == null) {
            throw new IllegalArgumentException("缺少必需参数: --full-jar");
        }
        if (subsetJar == null) {
            throw new IllegalArgumentException("缺少必需参数: --subset-jar");
        }

        final ReobfJarVerifier.VerificationResult result = ReobfJarVerifier.verify(fullJar, subsetJar);
        if (result.isEquivalent()) {
            out.printf("reobf JAR 字节码等价性验证通过: 共比对 %d 个 .class 条目，零差异。%n",
                    result.totalClassesCompared());
            return 0;
        }

        err.printf("reobf JAR 字节码存在差异 (full=%s, subset=%s):%n", fullJar, subsetJar);
        for (String name : result.onlyInFull()) {
            err.println("  [仅 full-jar 存在] " + name);
        }
        for (String name : result.onlyInSubset()) {
            err.println("  [仅 subset-jar 存在] " + name);
        }
        for (ReobfJarVerifier.ClassDiff diff : result.differentClasses()) {
            err.printf("  [字节不一致] %s (full=%d bytes, subset=%d bytes, firstDiffOffset=%d)%n",
                    diff.entryName(), diff.fullLength(), diff.subsetLength(), diff.firstDiffOffset());
        }
        return 1;
    }

    private static int runMigrate(final String[] args, final PrintStream out) throws IOException {
        Path oldMapping = null;
        Path matches = null;
        Path output = null;
        Path report = null;
        final List<Path> newGames = new ArrayList<>();
        final List<Path> overlays = new ArrayList<>();

        for (int i = 1; i < args.length; i += 2) {
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("参数缺少取值: " + args[i]);
            }
            final String option = args[i];
            final String value = args[i + 1];
            switch (option) {
                case "--old-mapping" -> {
                    if (oldMapping != null) {
                        throw new IllegalArgumentException("--old-mapping 仅允许指定一次");
                    }
                    oldMapping = Path.of(value);
                }
                case "--matches" -> {
                    if (matches != null) {
                        throw new IllegalArgumentException("--matches 仅允许指定一次");
                    }
                    matches = Path.of(value);
                }
                case "--new-game" -> newGames.add(Path.of(value));
                case "--overlay" -> overlays.add(Path.of(value));
                case "--output" -> {
                    if (output != null) {
                        throw new IllegalArgumentException("--output 仅允许指定一次");
                    }
                    output = Path.of(value);
                }
                case "--report" -> {
                    if (report != null) {
                        throw new IllegalArgumentException("--report 仅允许指定一次");
                    }
                    report = Path.of(value);
                }
                default -> throw new IllegalArgumentException("未知的 migrate 参数: " + option);
            }
        }

        if (oldMapping == null) {
            throw new IllegalArgumentException("缺少必需参数: --old-mapping");
        }
        if (matches == null) {
            throw new IllegalArgumentException("缺少必需参数: --matches");
        }
        if (output == null) {
            throw new IllegalArgumentException("缺少必需参数: --output");
        }
        if (newGames.isEmpty()) {
            throw new IllegalArgumentException("至少需要指定一个 --new-game 路径");
        }

        final MappingMigrator.MigrationStats stats = MappingMigrator.migrateToFile(
                oldMapping, matches, newGames, overlays, output, report);
        out.printf(
                "Mapping migrated: classes=%d/%d (missed=%d), fields=%d/%d (missed=%d), methods=%d/%d (missed=%d) -> %s%n",
                stats.migratedClasses(), stats.inputClasses(), stats.missedClasses().size(),
                stats.migratedFields(), stats.inputFields(), stats.missedFields().size(),
                stats.migratedMethods(), stats.inputMethods(), stats.missedMethods().size(),
                output.toAbsolutePath().normalize());
        return 0;
    }

    private static void printUsage(final PrintStream err) {
        err.println("用法:");
        err.println("  project --full <mappings.tiny[.gz]> --output <subset.tiny.gz> --scan <dir-or-jar> [--scan ...] [--named-game <jar-or-dir> ...] [--mode minimal|closure-members]");
        err.println("  verify-reobf --full-jar <jarA> --subset-jar <jarB>");
        err.println("  migrate --old-mapping <old.tiny[.gz]> --matches <a-to-b.matches> --new-game <jar> [--new-game ...] [--overlay <patch.tiny> ...] --output <new.tiny[.gz]> [--report <report.txt>]");
    }
}
