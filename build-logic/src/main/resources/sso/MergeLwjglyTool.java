import com.cleanroommc.lwjgly.LWJGLYTransformer;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class MergeLwjglyTool {
    private MergeLwjglyTool() {}

    public static void main(String[] args) throws IOException {
        Path output = null;
        List<Path> lwjgl3Jars = new ArrayList<>();
        List<Path> lwjglyJars = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String flag = args[i];
            if (i + 1 >= args.length) {
                throw new IllegalArgumentException("参数缺少取值：" + flag);
            }
            Path value = Path.of(args[++i]);
            switch (flag) {
                case "--output" -> output = value;
                case "--lwjgl3" -> lwjgl3Jars.add(value);
                case "--lwjgly" -> lwjglyJars.add(value);
                default -> throw new IllegalArgumentException("未知参数：" + flag);
            }
        }

        if (output == null) {
            throw new IllegalArgumentException("必须指定 --output");
        }
        if (lwjgl3Jars.isEmpty()) {
            throw new IllegalArgumentException("必须至少指定一个 --lwjgl3 JAR");
        }
        if (lwjglyJars.isEmpty()) {
            throw new IllegalArgumentException("必须至少指定一个 --lwjgly JAR");
        }

        Set<String> declaredTargets = LWJGLYTransformer.targets();
        if (declaredTargets.isEmpty()) {
            throw new IllegalStateException("LWJGLYTransformer 未加载到任何 adapter 索引，请确认 lwjgly JAR 位于工具类路径中");
        }

        lwjgl3Jars.sort(Comparator.comparing(p -> p.getFileName().toString()));
        lwjglyJars.sort(Comparator.comparing(p -> p.getFileName().toString()));

        Path parent = output.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tempFile = Files.createTempFile(parent, ".lwjgl3-lwjgly-merged-", ".jar.tmp");
        boolean moved = false;
        try {
            MergeStats stats = mergeAll(lwjgl3Jars, lwjglyJars, tempFile);
            if (stats.mergedClassCount == 0) {
                throw new IllegalStateException("预合并未命中任何 LWJGLY adapter 目标类（声明目标数=" + declaredTargets.size() + "）");
            }
            Files.move(tempFile, output, StandardCopyOption.REPLACE_EXISTING);
            moved = true;
            System.out.printf(
                    "已生成 LWJGL3+LWJGLY 预合并库：%s（合并重叠类 %d/%d，写入条目 %d）%n",
                    output.toAbsolutePath(), stats.mergedTargets.size(), declaredTargets.size(), stats.totalEntries
            );
        } finally {
            if (!moved) {
                Files.deleteIfExists(tempFile);
            }
        }
    }

    private static MergeStats mergeAll(List<Path> lwjgl3Jars, List<Path> lwjglyJars, Path dest) throws IOException {
        Set<String> written = new HashSet<>();
        Set<String> mergedTargets = new LinkedHashSet<>();
        int mergedClassCount = 0;
        int totalEntries = 0;

        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(dest))) {
            Manifest manifest = new Manifest();
            Attributes attrs = manifest.getMainAttributes();
            attrs.put(Attributes.Name.MANIFEST_VERSION, "1.0");
            attrs.putValue("Multi-Release", "true");
            attrs.putValue("SSOptimizer-LWJGLY-Premerged", "true");
            ByteArrayOutputStream manifestBytes = new ByteArrayOutputStream();
            manifest.write(manifestBytes);
            writeEntry(out, written, "META-INF/MANIFEST.MF", manifestBytes.toByteArray());
            totalEntries++;

            for (Path jarPath : lwjgl3Jars) {
                try (ZipFile zip = new ZipFile(jarPath.toFile())) {
                    TreeMap<String, ZipEntry> sorted = collectEntries(zip);
                    for (var item : sorted.entrySet()) {
                        String entryName = item.getKey();
                        if (shouldSkipEntry(entryName)) {
                            continue;
                        }
                        byte[] bytes = readEntry(zip, item.getValue());
                        if (entryName.endsWith(".class")) {
                            String internalName = extractLogicalInternalName(entryName);
                            if (internalName != null && LWJGLYTransformer.handles(internalName)) {
                                bytes = LWJGLYTransformer.transform(internalName, bytes);
                                mergedClassCount++;
                                mergedTargets.add(internalName);
                            }
                        }
                        if (written.contains(entryName)) {
                            throw new IllegalStateException("LWJGL3 输入 JAR 存在重复条目：" + entryName + "（来源：" + jarPath.getFileName() + "）");
                        }
                        writeEntry(out, written, entryName, bytes);
                        totalEntries++;
                    }
                }
            }

            for (Path jarPath : lwjglyJars) {
                try (ZipFile zip = new ZipFile(jarPath.toFile())) {
                    TreeMap<String, ZipEntry> sorted = collectEntries(zip);
                    for (var item : sorted.entrySet()) {
                        String entryName = item.getKey();
                        if (shouldSkipEntry(entryName) || written.contains(entryName)) {
                            continue;
                        }
                        byte[] bytes = readEntry(zip, item.getValue());
                        writeEntry(out, written, entryName, bytes);
                        totalEntries++;
                    }
                }
            }
        }

        return new MergeStats(mergedClassCount, mergedTargets, totalEntries);
    }

    private static TreeMap<String, ZipEntry> collectEntries(ZipFile zip) {
        TreeMap<String, ZipEntry> sorted = new TreeMap<>();
        var entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (!entry.isDirectory()) {
                sorted.put(entry.getName(), entry);
            }
        }
        return sorted;
    }

    private static byte[] readEntry(ZipFile zip, ZipEntry entry) throws IOException {
        try (var stream = zip.getInputStream(entry)) {
            return stream.readAllBytes();
        }
    }

    private static String extractLogicalInternalName(String entryName) {
        if (!entryName.endsWith(".class")) {
            return null;
        }
        String withoutExt = entryName.substring(0, entryName.length() - ".class".length());
        if (withoutExt.startsWith("META-INF/versions/")) {
            int versionSlash = withoutExt.indexOf('/', "META-INF/versions/".length());
            if (versionSlash < 0 || versionSlash + 1 >= withoutExt.length()) {
                return null;
            }
            return withoutExt.substring(versionSlash + 1);
        }
        return withoutExt;
    }

    private static boolean shouldSkipEntry(String name) {
        if (name.equalsIgnoreCase("META-INF/MANIFEST.MF") || name.equalsIgnoreCase("META-INF/INDEX.LIST")) {
            return true;
        }
        if (name.equals("module-info.class") || name.endsWith("/module-info.class")) {
            return true;
        }
        String upper = name.toUpperCase(Locale.ROOT);
        if (upper.startsWith("META-INF/")) {
            String rest = upper.substring("META-INF/".length());
            if (rest.indexOf('/') < 0 && (rest.startsWith("SIG-")
                    || rest.endsWith(".SF")
                    || rest.endsWith(".RSA")
                    || rest.endsWith(".DSA")
                    || rest.endsWith(".EC"))) {
                return true;
            }
        }
        return false;
    }

    private static void writeEntry(ZipOutputStream out, Set<String> written, String name, byte[] bytes) throws IOException {
        int slash = name.indexOf('/');
        while (slash >= 0) {
            String dir = name.substring(0, slash + 1);
            if (written.add(dir)) {
                ZipEntry dirEntry = new ZipEntry(dir);
                dirEntry.setTime(0L);
                out.putNextEntry(dirEntry);
                out.closeEntry();
            }
            slash = name.indexOf('/', slash + 1);
        }
        if (!written.add(name)) {
            return;
        }
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(0L);
        out.putNextEntry(entry);
        out.write(bytes);
        out.closeEntry();
    }

    private record MergeStats(int mergedClassCount, Set<String> mergedTargets, int totalEntries) {}
}
