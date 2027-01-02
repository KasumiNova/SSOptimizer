package github.kasuminova.ssoptimizer.tool.mapping;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 逐条目比对全量映射与子集映射产出的 reobf JAR 中所有 {@code .class} 字节内容（忽略 ZIP 时间戳与条目顺序）。
 */
public final class ReobfJarVerifier {

    public record ClassDiff(String entryName, int fullLength, int subsetLength, int firstDiffOffset) {
    }

    public record VerificationResult(
            int totalClassesCompared,
            List<String> onlyInFull,
            List<String> onlyInSubset,
            List<ClassDiff> differentClasses
    ) {

        public boolean isEquivalent() {
            return onlyInFull.isEmpty() && onlyInSubset.isEmpty() && differentClasses.isEmpty();
        }

    }

    private ReobfJarVerifier() {
    }

    public static VerificationResult verify(final Path fullJar, final Path subsetJar) throws IOException {
        Objects.requireNonNull(fullJar, "fullJar");
        Objects.requireNonNull(subsetJar, "subsetJar");
        if (!Files.isRegularFile(fullJar)) {
            throw new IOException("full-jar 不存在或不是常规文件: " + fullJar);
        }
        if (!Files.isRegularFile(subsetJar)) {
            throw new IOException("subset-jar 不存在或不是常规文件: " + subsetJar);
        }

        final Map<String, byte[]> fullClasses = readClassEntries(fullJar);
        final Map<String, byte[]> subsetClasses = readClassEntries(subsetJar);

        final List<String> onlyInFull = new ArrayList<>();
        final List<String> onlyInSubset = new ArrayList<>();
        final List<ClassDiff> differentClasses = new ArrayList<>();

        for (Map.Entry<String, byte[]> entry : fullClasses.entrySet()) {
            final String name = entry.getKey();
            final byte[] fullBytes = entry.getValue();
            final byte[] subsetBytes = subsetClasses.get(name);
            if (subsetBytes == null) {
                onlyInFull.add(name);
                continue;
            }
            final int mismatch = Arrays.mismatch(fullBytes, subsetBytes);
            if (mismatch >= 0) {
                differentClasses.add(new ClassDiff(name, fullBytes.length, subsetBytes.length, mismatch));
            }
        }
        for (String name : subsetClasses.keySet()) {
            if (!fullClasses.containsKey(name)) {
                onlyInSubset.add(name);
            }
        }

        return new VerificationResult(
                fullClasses.size(),
                List.copyOf(onlyInFull),
                List.copyOf(onlyInSubset),
                List.copyOf(differentClasses));
    }

    private static Map<String, byte[]> readClassEntries(final Path jarPath) throws IOException {
        final Map<String, byte[]> classes = new TreeMap<>();
        try (ZipFile zip = new ZipFile(jarPath.toFile())) {
            final var entries = zip.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class")) {
                    continue;
                }
                try (InputStream stream = zip.getInputStream(entry)) {
                    final byte[] bytes = stream.readAllBytes();
                    if (classes.putIfAbsent(entry.getName(), bytes) != null) {
                        throw new IOException("JAR 包含重复的类条目: " + entry.getName() + " (" + jarPath + ")");
                    }
                }
            }
        }
        return classes;
    }

}
