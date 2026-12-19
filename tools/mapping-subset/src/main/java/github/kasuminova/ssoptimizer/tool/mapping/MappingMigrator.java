package github.kasuminova.ssoptimizer.tool.mapping;

import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import net.fabricmc.mappingio.MappedElementKind;
import net.fabricmc.mappingio.MappingWriter;
import net.fabricmc.mappingio.format.MappingFormat;
import net.fabricmc.mappingio.tree.MappingTree;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import net.fabricmc.mappingio.tree.VisitOrder;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class MappingMigrator {
    private static final String SRC_NAMESPACE = "obf";
    private static final String DST_NAMESPACE = "named";

    public record MemberKey(String name, String desc) {
    }

    public record MigrationStats(
            int inputClasses,
            int inputFields,
            int inputMethods,
            int migratedClasses,
            int migratedFields,
            int migratedMethods,
            int identityFallbackClasses,
            int identityFallbackFields,
            int identityFallbackMethods,
            int overlayClasses,
            int overlayFields,
            int overlayMethods,
            List<String> missedClasses,
            List<String> missedFields,
            List<String> missedMethods) {
    }

    private record MissedMember(
            String oldObfClass,
            String oldNamedClass,
            String newObfClass,
            String oldMemberName,
            String oldMemberDesc,
            String oldMemberNamed,
            String translatedNewDesc) {
        String formatLine() {
            return oldObfClass + " (" + oldNamedClass + " -> " + newObfClass + ")\t"
                    + oldMemberName + "\t" + oldMemberDesc + "\t" + oldMemberNamed;
        }
    }

    private static final class MatchesData {
        final Map<String, String> classMap = new HashMap<>();
        final Map<String, Map<MemberKey, MemberKey>> fieldMap = new HashMap<>();
        final Map<String, Map<MemberKey, MemberKey>> methodMap = new HashMap<>();
    }

    private static final class GameClassMembers {
        final Set<MemberKey> fields = new HashSet<>();
        final Set<MemberKey> methods = new HashSet<>();
    }

    private static final class MigratedClassEntry {
        final String newObfName;
        String namedName;
        final Map<MemberKey, String> fields = new LinkedHashMap<>();
        final Map<MemberKey, String> methods = new LinkedHashMap<>();

        MigratedClassEntry(final String newObfName, final String namedName) {
            this.newObfName = newObfName;
            this.namedName = namedName;
        }
    }

    private MappingMigrator() {
    }

    public static MigrationStats migrateToFile(final Path oldMappingPath,
                                               final Path matchesPath,
                                               final List<Path> newGameJars,
                                               final List<Path> overlayPaths,
                                               final Path outputPath,
                                               final Path reportPath) throws IOException {
        Objects.requireNonNull(oldMappingPath, "oldMappingPath");
        Objects.requireNonNull(matchesPath, "matchesPath");
        Objects.requireNonNull(newGameJars, "newGameJars");
        Objects.requireNonNull(overlayPaths, "overlayPaths");
        Objects.requireNonNull(outputPath, "outputPath");
        if (newGameJars.isEmpty()) {
            throw new IllegalArgumentException("至少需要指定一个 --new-game 路径");
        }

        final MemoryMappingTree oldTree = MappingSubsetProjector.readTinyTree(oldMappingPath);
        final MatchesData matches = readMatches(matchesPath);
        final Map<String, GameClassMembers> newGameIndex = indexGameJars(newGameJars);
        final List<MemoryMappingTree> overlays = new ArrayList<>(overlayPaths.size());
        for (Path overlayPath : overlayPaths) {
            overlays.add(MappingSubsetProjector.readTinyTree(overlayPath));
        }

        final MigrationResult result = migrate(oldTree, matches, newGameIndex, overlays);
        writeOutput(result.tree(), outputPath);
        if (reportPath != null) {
            writeReport(result.stats(), reportPath);
        }
        return result.stats();
    }

    record MigrationResult(MemoryMappingTree tree, MigrationStats stats) {
    }

    static MigrationResult migrate(final MemoryMappingTree oldTree,
                                   final MatchesData matches,
                                   final Map<String, GameClassMembers> newGameIndex,
                                   final List<MemoryMappingTree> overlays) throws IOException {
        validateNamespaces(oldTree, "旧版映射");
        final int oldNamedNs = oldTree.getNamespaceId(DST_NAMESPACE);

        final Map<String, String> overlayNamedToNewObf = new HashMap<>();
        for (MemoryMappingTree overlay : overlays) {
            validateNamespaces(overlay, "overlay 映射");
            final int ns = overlay.getNamespaceId(DST_NAMESPACE);
            for (MappingTree.ClassMapping cls : overlay.getClasses()) {
                final String newObf = cls.getSrcName();
                final String named = resolvedName(cls, ns);
                if (!newGameIndex.containsKey(newObf)) {
                    throw new IOException("overlay 中的类不存在于目标游戏 JAR 中: " + newObf + " (" + named + ")");
                }
                final String prev = overlayNamedToNewObf.putIfAbsent(named, newObf);
                if (prev != null && !prev.equals(newObf)) {
                    throw new IOException("多个 overlay 对同一 named 类指定了不同目标: "
                            + named + " <- [" + prev + ", " + newObf + "]");
                }
            }
        }

        final Map<String, String> oldToNewClass = new HashMap<>(matches.classMap);
        final Set<String> claimedNewClasses = new HashSet<>(matches.classMap.values());
        claimedNewClasses.addAll(overlayNamedToNewObf.values());

        int identityFallbackClasses = 0;
        for (MappingTree.ClassMapping cls : oldTree.getClasses()) {
            final String oldObf = cls.getSrcName();
            if (oldToNewClass.containsKey(oldObf)) {
                continue;
            }
            final String dstName = explicitDstName(cls, oldNamedNs);
            final String named = dstName != null ? dstName : oldObf;
            final String fromOverlay = overlayNamedToNewObf.get(named);
            if (fromOverlay != null) {
                oldToNewClass.put(oldObf, fromOverlay);
            } else if (oldObf.equals(named) && newGameIndex.containsKey(oldObf) && claimedNewClasses.add(oldObf)) {
                oldToNewClass.put(oldObf, oldObf);
                identityFallbackClasses++;
            }
        }

        final Map<String, MigratedClassEntry> migrated = new LinkedHashMap<>();
        final List<String> missedClasses = new ArrayList<>();
        final List<MissedMember> missedFields = new ArrayList<>();
        final List<MissedMember> missedMethods = new ArrayList<>();

        int inputClasses = 0;
        int inputFields = 0;
        int inputMethods = 0;
        int identityFallbackFields = 0;
        int identityFallbackMethods = 0;

        for (MappingTree.ClassMapping oldCls : oldTree.getClasses()) {
            inputClasses++;
            final String oldObf = oldCls.getSrcName();
            final String oldExplicitNamed = explicitDstName(oldCls, oldNamedNs);
            final String oldDisplayNamed = oldExplicitNamed != null ? oldExplicitNamed : oldObf;
            final String newObf = oldToNewClass.get(oldObf);
            final GameClassMembers targetMembers = newObf == null ? null : newGameIndex.get(newObf);

            if (targetMembers == null) {
                missedClasses.add(oldObf + "\t" + oldDisplayNamed);
                inputFields += oldCls.getFields().size();
                inputMethods += oldCls.getMethods().size();
                continue;
            }

            final String targetNamed = oldExplicitNamed != null ? oldExplicitNamed : newObf;
            if (migrated.containsKey(newObf)) {
                throw new IOException("多个旧类映射到同一个目标类: " + newObf
                        + " (" + migrated.get(newObf).namedName + " vs " + targetNamed + ")");
            }
            final MigratedClassEntry entry = new MigratedClassEntry(newObf, targetNamed);
            migrated.put(newObf, entry);

            final Map<MemberKey, MemberKey> matchedFields = matches.fieldMap.getOrDefault(oldObf, Map.of());
            final Map<MemberKey, MemberKey> matchedMethods = matches.methodMap.getOrDefault(oldObf, Map.of());

            // 先迁移 Matcher 精确命中的成员，再为未命中的未混淆成员做同名回查，防止同名回查覆盖 Matcher 结果。
            final List<MappingTree.FieldMapping> fallbackCandidateFields = new ArrayList<>();
            for (MappingTree.FieldMapping oldField : oldCls.getFields()) {
                inputFields++;
                final String oldFieldName = oldField.getSrcName();
                final String oldFieldDesc = oldField.getSrcDesc();
                final String explicitFieldNamed = explicitDstName(oldField, oldNamedNs);
                final MemberKey mapped = matchedFields.get(new MemberKey(oldFieldName, oldFieldDesc));
                if (mapped != null && targetMembers.fields.contains(mapped)) {
                    final String resolvedFieldNamed = explicitFieldNamed != null ? explicitFieldNamed : mapped.name();
                    final String prev = entry.fields.putIfAbsent(mapped, resolvedFieldNamed);
                    if (prev != null && !prev.equals(resolvedFieldNamed)) {
                        throw new IOException("多个旧字段映射到同一个目标字段: " + newObf + "." + mapped.name() + " " + mapped.desc());
                    }
                } else {
                    fallbackCandidateFields.add(oldField);
                }
            }
            for (MappingTree.FieldMapping oldField : fallbackCandidateFields) {
                final String oldFieldName = oldField.getSrcName();
                final String oldFieldDesc = oldField.getSrcDesc();
                final String explicitFieldNamed = explicitDstName(oldField, oldNamedNs);
                final String oldFieldNamed = explicitFieldNamed != null ? explicitFieldNamed : oldFieldName;
                final String translatedDesc = remapDescriptor(oldFieldDesc, oldToNewClass);
                if (oldFieldName.equals(oldFieldNamed)) {
                    final MemberKey identityKey = new MemberKey(oldFieldName, translatedDesc);
                    if (targetMembers.fields.contains(identityKey) && !entry.fields.containsKey(identityKey)) {
                        entry.fields.put(identityKey, oldFieldNamed);
                        identityFallbackFields++;
                        continue;
                    }
                }
                missedFields.add(new MissedMember(
                        oldObf, oldDisplayNamed, newObf, oldFieldName, oldFieldDesc, oldFieldNamed, translatedDesc));
            }

            final List<MappingTree.MethodMapping> fallbackCandidateMethods = new ArrayList<>();
            for (MappingTree.MethodMapping oldMethod : oldCls.getMethods()) {
                inputMethods++;
                final String oldMethodName = oldMethod.getSrcName();
                final String oldMethodDesc = oldMethod.getSrcDesc();
                final String explicitMethodNamed = explicitDstName(oldMethod, oldNamedNs);
                final MemberKey mapped = matchedMethods.get(new MemberKey(oldMethodName, oldMethodDesc));
                if (mapped != null && targetMembers.methods.contains(mapped)) {
                    final String resolvedMethodNamed = explicitMethodNamed != null ? explicitMethodNamed : mapped.name();
                    final String prev = entry.methods.putIfAbsent(mapped, resolvedMethodNamed);
                    if (prev != null && !prev.equals(resolvedMethodNamed)) {
                        throw new IOException("多个旧方法映射到同一个目标方法: " + newObf + "." + mapped.name() + mapped.desc());
                    }
                } else {
                    fallbackCandidateMethods.add(oldMethod);
                }
            }
            for (MappingTree.MethodMapping oldMethod : fallbackCandidateMethods) {
                final String oldMethodName = oldMethod.getSrcName();
                final String oldMethodDesc = oldMethod.getSrcDesc();
                final String explicitMethodNamed = explicitDstName(oldMethod, oldNamedNs);
                final String oldMethodNamed = explicitMethodNamed != null ? explicitMethodNamed : oldMethodName;
                final String translatedDesc = remapDescriptor(oldMethodDesc, oldToNewClass);
                if (oldMethodName.equals(oldMethodNamed)) {
                    final MemberKey identityKey = new MemberKey(oldMethodName, translatedDesc);
                    if (targetMembers.methods.contains(identityKey) && !entry.methods.containsKey(identityKey)) {
                        entry.methods.put(identityKey, oldMethodNamed);
                        identityFallbackMethods++;
                        continue;
                    }
                }
                missedMethods.add(new MissedMember(
                        oldObf, oldDisplayNamed, newObf, oldMethodName, oldMethodDesc, oldMethodNamed, translatedDesc));
            }
        }

        final Set<String> touchedOverlayClasses = new HashSet<>();
        int overlayFields = 0;
        int overlayMethods = 0;
        final Set<String> resolvedOverlayFields = new HashSet<>();
        final Set<String> resolvedOverlayMethods = new HashSet<>();
        for (MemoryMappingTree overlay : overlays) {
            final int ns = overlay.getNamespaceId(DST_NAMESPACE);
            for (MappingTree.ClassMapping cls : overlay.getClasses()) {
                final String newObf = cls.getSrcName();
                final String named = resolvedName(cls, ns);
                final GameClassMembers targetMembers = newGameIndex.get(newObf);
                if (targetMembers == null) {
                    throw new IOException("overlay 中的类不存在于目标游戏 JAR 中: " + newObf);
                }
                final MigratedClassEntry entry = migrated.computeIfAbsent(newObf, ignored -> new MigratedClassEntry(newObf, named));
                entry.namedName = named;
                touchedOverlayClasses.add(newObf);

                for (MappingTree.FieldMapping field : cls.getFields()) {
                    final MemberKey key = new MemberKey(field.getSrcName(), field.getSrcDesc());
                    if (!targetMembers.fields.contains(key)) {
                        throw new IOException("overlay 中的字段不存在于目标游戏 JAR 中: "
                                + newObf + "." + key.name() + " " + key.desc());
                    }
                    final String fieldNamed = resolvedName(field, ns);
                    entry.fields.put(key, fieldNamed);
                    resolvedOverlayFields.add(overlayMemberKey(newObf, fieldNamed, key.desc()));
                    overlayFields++;
                }

                for (MappingTree.MethodMapping method : cls.getMethods()) {
                    final MemberKey key = new MemberKey(method.getSrcName(), method.getSrcDesc());
                    if (!targetMembers.methods.contains(key)) {
                        throw new IOException("overlay 中的方法不存在于目标游戏 JAR 中: "
                                + newObf + "." + key.name() + key.desc());
                    }
                    final String methodNamed = resolvedName(method, ns);
                    entry.methods.put(key, methodNamed);
                    resolvedOverlayMethods.add(overlayMemberKey(newObf, methodNamed, key.desc()));
                    overlayMethods++;
                }
            }
        }

        missedFields.removeIf(m -> resolvedOverlayFields.contains(
                overlayMemberKey(m.newObfClass(), m.oldMemberNamed(), m.translatedNewDesc())));
        missedMethods.removeIf(m -> resolvedOverlayMethods.contains(
                overlayMemberKey(m.newObfClass(), m.oldMemberNamed(), m.translatedNewDesc())));

        // 若目标游戏新增了内部类且其外围类在映射中被改名或换包，让内部类跟随外围类的新路径，避免包内访问与 nest 错位。
        final Map<String, String> existingClassMap = new HashMap<>(migrated.size() * 2);
        for (MigratedClassEntry entry : migrated.values()) {
            existingClassMap.put(entry.newObfName, entry.namedName);
        }
        final List<String> unmappedInners = new ArrayList<>();
        for (String clsName : newGameIndex.keySet()) {
            if (!migrated.containsKey(clsName) && clsName.indexOf('$') > 0) {
                unmappedInners.add(clsName);
            }
        }
        unmappedInners.sort(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder()));
        for (String innerObf : unmappedInners) {
            final String derivedNamed = deriveInnerClassNamed(innerObf, existingClassMap);
            if (derivedNamed != null && !derivedNamed.equals(innerObf)) {
                migrated.put(innerObf, new MigratedClassEntry(innerObf, derivedNamed));
                existingClassMap.put(innerObf, derivedNamed);
            }
        }

        final Map<String, String> namedToNewObf = new HashMap<>();
        for (MigratedClassEntry entry : migrated.values()) {
            final String prev = namedToNewObf.putIfAbsent(entry.namedName, entry.newObfName);
            if (prev != null && !prev.equals(entry.newObfName)) {
                throw new IOException("迁移后出现重复的 named 类名: " + entry.namedName
                        + " <- [" + prev + ", " + entry.newObfName + "]");
            }
        }

        final Map<String, String> newObfToNamed = new HashMap<>(migrated.size() * 2);
        for (MigratedClassEntry entry : migrated.values()) {
            newObfToNamed.put(entry.newObfName, entry.namedName);
        }

        final MemoryMappingTree outTree = new MemoryMappingTree();
        outTree.visitNamespaces(SRC_NAMESPACE, List.of(DST_NAMESPACE));

        final List<MigratedClassEntry> sortedClasses = new ArrayList<>(migrated.values());
        sortedClasses.sort(Comparator.comparing(e -> e.newObfName));

        int migratedFields = 0;
        int migratedMethods = 0;
        for (MigratedClassEntry entry : sortedClasses) {
            outTree.visitClass(entry.newObfName);
            outTree.visitDstName(MappedElementKind.CLASS, 0, entry.namedName);

            final Set<MemberKey> seenNamedFields = new HashSet<>();
            final List<Map.Entry<MemberKey, String>> sortedFields = new ArrayList<>(entry.fields.entrySet());
            sortedFields.sort(Comparator.comparing((Map.Entry<MemberKey, String> e) -> e.getKey().name())
                    .thenComparing(e -> e.getKey().desc()));
            for (Map.Entry<MemberKey, String> field : sortedFields) {
                final MemberKey namedSig = new MemberKey(field.getValue(), remapDescriptor(field.getKey().desc(), newObfToNamed));
                if (!seenNamedFields.add(namedSig)) {
                    throw new IOException("迁移后字段 named 签名冲突: " + entry.namedName + "."
                            + namedSig.name() + " " + namedSig.desc());
                }
                outTree.visitField(field.getKey().name(), field.getKey().desc());
                outTree.visitDstName(MappedElementKind.FIELD, 0, field.getValue());
                migratedFields++;
            }

            final Set<MemberKey> seenNamedMethods = new HashSet<>();
            final List<Map.Entry<MemberKey, String>> sortedMethods = new ArrayList<>(entry.methods.entrySet());
            sortedMethods.sort(Comparator.comparing((Map.Entry<MemberKey, String> e) -> e.getKey().name())
                    .thenComparing(e -> e.getKey().desc()));
            for (Map.Entry<MemberKey, String> method : sortedMethods) {
                final MemberKey namedSig = new MemberKey(method.getValue(), remapDescriptor(method.getKey().desc(), newObfToNamed));
                if (!seenNamedMethods.add(namedSig)) {
                    throw new IOException("迁移后方法 named 签名冲突: " + entry.namedName + "."
                            + namedSig.name() + namedSig.desc());
                }
                outTree.visitMethod(method.getKey().name(), method.getKey().desc());
                outTree.visitDstName(MappedElementKind.METHOD, 0, method.getValue());
                migratedMethods++;
            }
        }
        outTree.visitEnd();

        final MigrationStats stats = new MigrationStats(
                inputClasses,
                inputFields,
                inputMethods,
                sortedClasses.size(),
                migratedFields,
                migratedMethods,
                identityFallbackClasses,
                identityFallbackFields,
                identityFallbackMethods,
                touchedOverlayClasses.size(),
                overlayFields,
                overlayMethods,
                List.copyOf(missedClasses),
                missedFields.stream().map(MissedMember::formatLine).toList(),
                missedMethods.stream().map(MissedMember::formatLine).toList());
        return new MigrationResult(outTree, stats);
    }

    static MatchesData readMatches(final Path matchesPath) throws IOException {
        final MatchesData data = new MatchesData();
        String currentClassA = null;
        try (BufferedReader reader = Files.newBufferedReader(matchesPath, StandardCharsets.UTF_8)) {
            String line;
            int lineNo = 0;
            while ((line = reader.readLine()) != null) {
                lineNo++;
                if (line.isEmpty()) {
                    continue;
                }
                if (line.startsWith("c\t")) {
                    final String[] parts = line.split("\t", -1);
                    if (parts.length < 3 || parts[1].isEmpty() || parts[2].isEmpty()) {
                        throw new IOException("第 " + lineNo + " 行类匹配格式无效: " + line);
                    }
                    final String clsA = stripClassId(parts[1]);
                    final String clsB = stripClassId(parts[2]);
                    data.classMap.put(clsA, clsB);
                    currentClassA = clsA;
                } else if (line.startsWith("cu\t")) {
                    currentClassA = null;
                } else if (line.startsWith("\tf\t") && currentClassA != null) {
                    final String[] parts = line.split("\t", -1);
                    if (parts.length < 4) {
                        throw new IOException("第 " + lineNo + " 行字段匹配格式无效: " + line);
                    }
                    final MemberKey keyA = parseFieldId(parts[2], lineNo);
                    final MemberKey keyB = parseFieldId(parts[3], lineNo);
                    data.fieldMap.computeIfAbsent(currentClassA, ignored -> new HashMap<>()).put(keyA, keyB);
                } else if (line.startsWith("\tm\t") && currentClassA != null) {
                    final String[] parts = line.split("\t", -1);
                    if (parts.length < 4) {
                        throw new IOException("第 " + lineNo + " 行方法匹配格式无效: " + line);
                    }
                    final MemberKey keyA = parseMethodId(parts[2], lineNo);
                    final MemberKey keyB = parseMethodId(parts[3], lineNo);
                    data.methodMap.computeIfAbsent(currentClassA, ignored -> new HashMap<>()).put(keyA, keyB);
                }
            }
        }
        return data;
    }

    private static Map<String, GameClassMembers> indexGameJars(final List<Path> gameJars) throws IOException {
        final Map<String, GameClassMembers> index = new HashMap<>();
        for (Path jarPath : gameJars) {
            if (!Files.isRegularFile(jarPath)) {
                throw new IOException("目标游戏 JAR 不存在: " + jarPath);
            }
            try (ZipFile zip = new ZipFile(jarPath.toFile())) {
                final Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    final ZipEntry entry = entries.nextElement();
                    final String name = entry.getName();
                    if (entry.isDirectory() || !name.endsWith(".class") || name.startsWith("META-INF/")) {
                        continue;
                    }
                    try (InputStream in = zip.getInputStream(entry)) {
                        parseClassMembers(in.readAllBytes(), index);
                    }
                }
            }
        }
        return index;
    }

    static void parseClassMembers(final byte[] classBytes, final Map<String, GameClassMembers> index) {
        final ClassReader reader = new ClassReader(classBytes);
        final GameClassMembers[] holder = new GameClassMembers[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visit(final int version, final int access, final String name, final String signature,
                              final String superName, final String[] interfaces) {
                holder[0] = index.computeIfAbsent(name, ignored -> new GameClassMembers());
            }

            @Override
            public FieldVisitor visitField(final int access, final String name, final String descriptor,
                                           final String signature, final Object value) {
                if (holder[0] != null) {
                    holder[0].fields.add(new MemberKey(name, descriptor));
                }
                return null;
            }

            @Override
            public MethodVisitor visitMethod(final int access, final String name, final String descriptor,
                                             final String signature, final String[] exceptions) {
                if (holder[0] != null) {
                    holder[0].methods.add(new MemberKey(name, descriptor));
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }

    static String remapDescriptor(final String descriptor, final Map<String, String> classMap) {
        if (descriptor == null || descriptor.isEmpty()) {
            return descriptor;
        }
        final StringBuilder out = new StringBuilder(descriptor.length());
        int i = 0;
        while (i < descriptor.length()) {
            final char c = descriptor.charAt(i);
            if (c == 'L') {
                final int semi = descriptor.indexOf(';', i + 1);
                if (semi < 0) {
                    out.append(descriptor, i, descriptor.length());
                    break;
                }
                final String internalName = descriptor.substring(i + 1, semi);
                out.append('L').append(classMap.getOrDefault(internalName, internalName)).append(';');
                i = semi + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static void writeOutput(final MemoryMappingTree tree, final Path outputPath) throws IOException {
        if (outputPath.getFileName().toString().endsWith(".gz")) {
            MappingSubsetProjector.writeTinyGzip(tree, outputPath);
            return;
        }
        final StringWriter writer = new StringWriter(65536);
        try (MappingWriter tinyWriter = MappingWriter.create(writer, MappingFormat.TINY_2_FILE)) {
            tree.accept(tinyWriter, VisitOrder.createByName());
        }
        AtomicFileWriter.write(outputPath, writer.toString(), false);
    }

    private static void writeReport(final MigrationStats stats, final Path reportPath) throws IOException {
        final StringBuilder sb = new StringBuilder(4096);
        sb.append("Classes: ").append(stats.migratedClasses()).append('/').append(stats.inputClasses())
                .append(" (missed=").append(stats.missedClasses().size())
                .append(", identityFallback=").append(stats.identityFallbackClasses())
                .append(", overlay=").append(stats.overlayClasses()).append(")\n");
        sb.append("Fields:  ").append(stats.migratedFields()).append('/').append(stats.inputFields())
                .append(" (missed=").append(stats.missedFields().size())
                .append(", identityFallback=").append(stats.identityFallbackFields())
                .append(", overlay=").append(stats.overlayFields()).append(")\n");
        sb.append("Methods: ").append(stats.migratedMethods()).append('/').append(stats.inputMethods())
                .append(" (missed=").append(stats.missedMethods().size())
                .append(", identityFallback=").append(stats.identityFallbackMethods())
                .append(", overlay=").append(stats.overlayMethods()).append(")\n");
        sb.append("\n=== Missed Classes (").append(stats.missedClasses().size()).append(") ===\n");
        for (String line : stats.missedClasses()) {
            sb.append(line).append('\n');
        }
        sb.append("\n=== Missed Fields (").append(stats.missedFields().size()).append(") ===\n");
        for (String line : stats.missedFields()) {
            sb.append(line).append('\n');
        }
        sb.append("\n=== Missed Methods (").append(stats.missedMethods().size()).append(") ===\n");
        for (String line : stats.missedMethods()) {
            sb.append(line).append('\n');
        }
        AtomicFileWriter.write(reportPath, sb.toString(), false);
    }

    private static String deriveInnerClassNamed(final String innerObf, final Map<String, String> classMap) {
        int dollar = innerObf.lastIndexOf('$');
        while (dollar > 0) {
            final String outerObf = innerObf.substring(0, dollar);
            final String outerNamed = classMap.get(outerObf);
            if (outerNamed != null) {
                return outerNamed + innerObf.substring(dollar);
            }
            dollar = outerObf.lastIndexOf('$');
        }
        return null;
    }

    private static String overlayMemberKey(final String newObfClass, final String namedMember, final String newDesc) {
        return newObfClass + "#" + namedMember + "#" + newDesc;
    }

    private static void validateNamespaces(final MemoryMappingTree tree, final String label) throws IOException {
        if (!SRC_NAMESPACE.equals(tree.getSrcNamespace()) || !tree.getDstNamespaces().contains(DST_NAMESPACE)) {
            throw new IOException(label + "必须以 obf 为源命名空间并包含 named 目标命名空间");
        }
    }

    private static String stripClassId(final String id) {
        if (id.startsWith("L") && id.endsWith(";") && id.length() > 2) {
            return id.substring(1, id.length() - 1);
        }
        return id;
    }

    private static MemberKey parseFieldId(final String id, final int lineNo) throws IOException {
        final int sep = id.indexOf(";;");
        if (sep <= 0 || sep + 2 >= id.length()) {
            throw new IOException("第 " + lineNo + " 行字段 ID 缺少 ;; 分隔符: " + id);
        }
        return new MemberKey(id.substring(0, sep), id.substring(sep + 2));
    }

    private static MemberKey parseMethodId(final String id, final int lineNo) throws IOException {
        final int paren = id.indexOf('(');
        if (paren <= 0) {
            throw new IOException("第 " + lineNo + " 行方法 ID 缺少描述符括号: " + id);
        }
        return new MemberKey(id.substring(0, paren), id.substring(paren));
    }

    private static String explicitDstName(final MappingTree.ElementMapping element, final int dstNs) {
        final String dst = element.getDstName(dstNs);
        return dst != null && !dst.isEmpty() ? dst : null;
    }

    private static String resolvedName(final MappingTree.ElementMapping element, final int dstNs) {
        final String dst = explicitDstName(element, dstNs);
        return dst != null ? dst : element.getSrcName();
    }
}
