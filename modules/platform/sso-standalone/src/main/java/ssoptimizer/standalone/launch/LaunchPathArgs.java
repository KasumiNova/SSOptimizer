package ssoptimizer.standalone.launch;

import github.kasuminova.ssoptimizer.util.digest.Digests;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

final class LaunchPathArgs {

    private static final System.Logger LOG = System.getLogger(LaunchPathArgs.class.getName());

    static final int SAFE_DIRECT_COMMAND_CHARS = 24_000;

    private static final String      DIRECTIVE_OPTION  = "-XX:CompilerDirectivesFile=";
    private static final Set<String> TWO_TOKEN_OPTIONS = Set.of("-cp", "-classpath", "--class-path");

    @FunctionalInterface
    interface ArgFileWriter { String write(String fileName, List<String> args, Charset charset) throws IOException; }

    private LaunchPathArgs() {
    }

    static boolean isPureAscii(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) >= 0x80) {
                return false;
            }
        }
        return true;
    }

    static Optional<String> tryAsciiRelative(Path baseDir, Path target) {
        Objects.requireNonNull(baseDir, "baseDir");
        Objects.requireNonNull(target, "target");
        Path base = baseDir.toAbsolutePath().normalize();
        Path dest = target.toAbsolutePath().normalize();
        if (!Objects.equals(base.getRoot(), dest.getRoot())) {
            return Optional.empty();
        }
        String rel = base.relativize(dest).toString();
        if (rel.isEmpty()) {
            return Optional.of(".");
        }
        return isPureAscii(rel) ? Optional.of(rel) : Optional.empty();
    }

    static String preferAsciiRelative(Path baseDir, Path target) {
        return tryAsciiRelative(baseDir, target)
                .orElseGet(() -> target.toAbsolutePath().normalize().toString());
    }

    static Charset resolveNativeCharset() {
        return resolveNativeCharset(System.getProperty("native.encoding"));
    }

    static Charset resolveNativeCharset(@Nullable String nativeEncodingProperty) {
        if (nativeEncodingProperty == null || nativeEncodingProperty.isBlank()) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(nativeEncodingProperty.strip());
        } catch (IllegalArgumentException e) {
            LOG.log(System.Logger.Level.WARNING, "无法识别 native.encoding={0}，回退使用 UTF-8：{1}",
                    nativeEncodingProperty, e.getMessage());
            return StandardCharsets.UTF_8;
        }
    }

    static boolean canEncodeLosslessly(String text, Charset charset) {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(charset, "charset");
        if (isPureAscii(text)) {
            return true;
        }
        if (StandardCharsets.UTF_8.equals(charset)) {
            return true;
        }
        try {
            return charset.newEncoder().canEncode(text);
        } catch (UnsupportedOperationException e) {
            return false;
        }
    }

    // Windows 非 UTF-8 代码页（如 GBK）下，多字节汉字的第二字节可能为 0x5C（反斜杠），
    // 会被 libjli/args.c 的引号转义逻辑破坏，因此非 UTF-8 下仅允许纯 ASCII 参数写入 @argfile。
    static boolean canPassSafelyInArgFile(String arg, Charset nativeCharset) {
        Objects.requireNonNull(arg, "arg");
        Objects.requireNonNull(nativeCharset, "nativeCharset");
        return isPureAscii(arg) || StandardCharsets.UTF_8.equals(nativeCharset);
    }

    static boolean allSafeForArgFile(List<String> jvmArgs, Charset nativeCharset) {
        for (String arg : jvmArgs) {
            if (!canPassSafelyInArgFile(arg, nativeCharset)) {
                return false;
            }
        }
        return true;
    }

    static int estimateCommandLength(List<String> tokens) {
        int total = 0;
        for (String token : tokens) {
            total += token.length() + 3;
        }
        return total;
    }

    static List<String> buildJavaCommandArgs(List<String> jvmArgs, String baseArgFileName,
                                             Charset nativeCharset, int maxDirectChars,
                                             ArgFileWriter argFileWriter)
            throws IOException {
        Objects.requireNonNull(jvmArgs, "jvmArgs");
        Objects.requireNonNull(baseArgFileName, "baseArgFileName");
        Objects.requireNonNull(nativeCharset, "nativeCharset");
        Objects.requireNonNull(argFileWriter, "argFileWriter");

        if (allSafeForArgFile(jvmArgs, nativeCharset)) {
            return List.of("@" + argFileWriter.write(baseArgFileName, jvmArgs, nativeCharset));
        }
        if (estimateCommandLength(jvmArgs) <= maxDirectChars) {
            return List.copyOf(jvmArgs);
        }

        var result = new ArrayList<String>();
        var safeChunk = new ArrayList<String>();
        int segmentIndex = 0;
        int i = 0;
        while (i < jvmArgs.size()) {
            String current = jvmArgs.get(i);
            boolean pair = TWO_TOKEN_OPTIONS.contains(current) && i + 1 < jvmArgs.size();
            boolean unitSafe = pair
                    ? canPassSafelyInArgFile(current, nativeCharset) && canPassSafelyInArgFile(jvmArgs.get(i + 1), nativeCharset)
                    : canPassSafelyInArgFile(current, nativeCharset);
            if (unitSafe) {
                safeChunk.add(current);
                if (pair) {
                    safeChunk.add(jvmArgs.get(i + 1));
                }
            } else {
                if (!safeChunk.isEmpty()) {
                    String segmentName = segmentFileName(baseArgFileName, segmentIndex++);
                    result.add("@" + argFileWriter.write(segmentName, List.copyOf(safeChunk), nativeCharset));
                    safeChunk.clear();
                }
                result.add(current);
                if (pair) {
                    result.add(jvmArgs.get(i + 1));
                }
            }
            i += pair ? 2 : 1;
        }
        if (!safeChunk.isEmpty()) {
            String segmentName = segmentIndex == 0 ? baseArgFileName : segmentFileName(baseArgFileName, segmentIndex);
            result.add("@" + argFileWriter.write(segmentName, List.copyOf(safeChunk), nativeCharset));
        }
        return List.copyOf(result);
    }

    private static String segmentFileName(String baseName, int index) {
        if (index == 0) {
            return baseName;
        }
        int dot = baseName.lastIndexOf('.');
        if (dot > 0) {
            return baseName.substring(0, dot) + "-" + index + baseName.substring(dot);
        }
        return baseName + "-" + index;
    }

    static Optional<String> resolveCompilerDirectivesOption(Path gameCore, Path directivesFile,
                                                            Charset nativeCharset, @Nullable Path fallbackTempDir)
            throws IOException {
        Objects.requireNonNull(gameCore, "gameCore");
        Objects.requireNonNull(directivesFile, "directivesFile");
        Objects.requireNonNull(nativeCharset, "nativeCharset");

        Optional<String> asciiRelative = tryAsciiRelative(gameCore, directivesFile);
        if (asciiRelative.isPresent()) {
            return Optional.of(DIRECTIVE_OPTION + asciiRelative.get());
        }

        Path normalized = directivesFile.toAbsolutePath().normalize();
        String absolute = normalized.toString();
        if (canEncodeLosslessly(absolute, nativeCharset)) {
            return Optional.of(DIRECTIVE_OPTION + absolute);
        }

        if (fallbackTempDir != null && Files.isRegularFile(normalized)) {
            Path tempDir = fallbackTempDir.toAbsolutePath().normalize();
            String hash = Digests.sha256Hex(absolute).substring(0, 12);
            Path mirror = tempDir.resolve("ssoptimizer-compiler-directives-" + hash + ".json");
            String mirrorText = mirror.toString();
            if (canEncodeLosslessly(mirrorText, nativeCharset)) {
                AtomicFileWriter.write(mirror, Files.readAllBytes(normalized), false);
                LOG.log(System.Logger.Level.INFO,
                        "编译器指令文件路径包含当前系统代码页（{0}）无法表示的字符，已同步镜像至：{1}",
                        nativeCharset.name(), mirror);
                return Optional.of(DIRECTIVE_OPTION + mirrorText);
            }
        }

        LOG.log(System.Logger.Level.WARNING,
                "编译器指令文件路径无法用当前系统代码页（{0}）表示且无法相对化为纯 ASCII，已跳过 -XX:CompilerDirectivesFile：{1}",
                nativeCharset.name(), normalized);
        return Optional.empty();
    }

    static Optional<String> resolveDirectivesArg(String rawArg, Path gameCore, Charset nativeCharset,
                                                 @Nullable Path fallbackTempDir)
            throws IOException {
        if (!rawArg.startsWith(DIRECTIVE_OPTION)) {
            return Optional.of(rawArg);
        }
        String rawPath = rawArg.substring(DIRECTIVE_OPTION.length());
        if (rawPath.isBlank()) {
            return Optional.of(rawArg);
        }
        Path candidate = Path.of(rawPath);
        if (!candidate.isAbsolute()) {
            candidate = gameCore.resolve(candidate);
        }
        return resolveCompilerDirectivesOption(gameCore, candidate, nativeCharset, fallbackTempDir);
    }

    static Optional<String> parseSavedGameDir(String content) {
        Objects.requireNonNull(content, "content");
        String[] lines = content.split("\r?\n");
        for (int i = 0; i < lines.length; i++) {
            String line = i == 0 && lines[i].startsWith("\ufeff") ? lines[i].substring(1) : lines[i];
            line = line.strip();
            if (line.isEmpty()) {
                continue;
            }
            if (line.length() >= 2 && line.startsWith("\"") && line.endsWith("\"")) {
                line = line.substring(1, line.length() - 1).strip();
            }
            if (!line.isEmpty()) {
                return Optional.of(line);
            }
        }
        return Optional.empty();
    }

    static Path resolveArgFileDestination(Path gameCore, Path cacheDir, String fileName,
                                          Charset nativeCharset, @Nullable Path fallbackTempDir) {
        Path primary = cacheDir.toAbsolutePath().normalize().resolve(fileName);
        String preferred = preferAsciiRelative(gameCore, primary);
        if (canEncodeLosslessly(preferred, nativeCharset)) {
            return primary;
        }
        if (fallbackTempDir != null) {
            Path tempDir = fallbackTempDir.toAbsolutePath().normalize();
            String hash = Digests.sha256Hex(primary.toString()).substring(0, 12);
            Path mirror = tempDir.resolve("ssoptimizer-" + hash + "-" + fileName);
            if (canEncodeLosslessly(mirror.toString(), nativeCharset)) {
                return mirror;
            }
        }
        return primary;
    }

    static @Nullable Path defaultTempDir() {
        String tmp = System.getProperty("java.io.tmpdir");
        return tmp == null || tmp.isBlank() ? null : Path.of(tmp);
    }

}
