package github.kasuminova.ssoptimizer.tool.mapping;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import github.kasuminova.ssoptimizer.util.io.AtomicFileWriter;
import github.kasuminova.ssoptimizer.util.jvm.JvmMemberNames;
import net.fabricmc.mappingio.MappedElementKind;
import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.MappingWriter;
import net.fabricmc.mappingio.format.MappingFormat;
import net.fabricmc.mappingio.tree.MappingTree;
import net.fabricmc.mappingio.tree.MappingTreeView;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import net.fabricmc.mappingio.tree.VisitOrder;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.signature.SignatureReader;
import org.objectweb.asm.signature.SignatureVisitor;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeAnnotationNode;
import org.objectweb.asm.tree.TypeInsnNode;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 从全量 Tiny v2 映射（obf 到 named）按字节码引用与游戏继承图投影最小子集映射。
 */
public final class MappingSubsetProjector {

    private static final System.Logger LOGGER        = System.getLogger(MappingSubsetProjector.class.getName());
    private static final String        SRC_NAMESPACE = "obf";
    private static final String        DST_NAMESPACE = "named";

    private static final String MIXIN_DESC     = "Lorg/spongepowered/asm/mixin/Mixin;";
    private static final String SHADOW_DESC    = "Lorg/spongepowered/asm/mixin/Shadow;";
    private static final String OVERWRITE_DESC = "Lorg/spongepowered/asm/mixin/Overwrite;";
    private static final String ACCESSOR_DESC  = "Lorg/spongepowered/asm/mixin/gen/Accessor;";
    private static final String INVOKER_DESC   = "Lorg/spongepowered/asm/mixin/gen/Invoker;";

    private static final Pattern JVM_OBJECT_DESC_PATTERN   = Pattern.compile("L([A-Za-z0-9_/$]+);");
    private static final Pattern QUALIFIED_CLASS_PATTERN   = Pattern.compile("([A-Za-z0-9_$]+(?:[/.][A-Za-z0-9_$]+)+)");
    private static final Pattern SIMPLE_IDENTIFIER_PATTERN = Pattern.compile("(<init>|<clinit>|[A-Za-z_$][A-Za-z0-9_$]*)");

    public enum ProjectionMode {

        MINIMAL("minimal"),
        CLOSURE_MEMBERS("closure-members");

        private final String cliValue;

        ProjectionMode(final String cliValue) {
            this.cliValue = cliValue;
        }

        public String cliValue() {
            return cliValue;
        }

        public static ProjectionMode parse(final String value) {
            for (ProjectionMode mode : values()) {
                if (mode.cliValue.equalsIgnoreCase(value)) {
                    return mode;
                }
            }
            throw new IllegalArgumentException("未知的投影模式: " + value + "（仅支持 minimal 或 closure-members）");
        }

    }

    public record ProjectionStats(
            int classCount,
            int fieldCount,
            int methodCount,
            long gzipBytes,
            int seedClassCount,
            int closedClassCount
    ) {
    }

    public record MemberSignature(String name, @Nullable String desc) {
    }

    private record GameFieldInfo(int access, String name, String desc, @Nullable String signature) {
    }

    private record GameMethodInfo(int access, String name, String desc, @Nullable String signature, List<String> exceptions) {
    }

    private static final class GameClassInfo {

        final String       name;
        final int          access;
        final List<String> interfaces;

        final @Nullable String superName;

        final Set<String> outerClasses     = new LinkedHashSet<>();
        final Set<String> signatureClasses = new LinkedHashSet<>();

        final List<GameFieldInfo>  fields  = new ArrayList<>();
        final List<GameMethodInfo> methods = new ArrayList<>();

        GameClassInfo(final String name, final int access, final @Nullable String superName, final List<String> interfaces) {
            this.name = name;
            this.access = access;
            this.superName = superName;
            this.interfaces = interfaces;
        }

        boolean isInterface() {
            return (access & Opcodes.ACC_INTERFACE) != 0;
        }

    }

    private static final class FullMappingIndex {

        final MemoryMappingTree tree;

        final int namedIndex;

        final Map<String, MappingTree.ClassMapping> namedToClass = new LinkedHashMap<>();

        final Map<String, String> obfToNamed = new HashMap<>();

        FullMappingIndex(final MemoryMappingTree tree) throws IOException {
            this.tree = tree;
            if (!SRC_NAMESPACE.equals(tree.getSrcNamespace()) || !tree.getDstNamespaces().contains(DST_NAMESPACE)) {
                throw new IOException("Tiny 映射必须以 obf 为源命名空间并包含 named 目标命名空间");
            }
            this.namedIndex = tree.getNamespaceId(DST_NAMESPACE);
            for (MappingTree.ClassMapping cls : tree.getClasses()) {
                final String named = resolvedName(cls, namedIndex);
                namedToClass.put(named, cls);
                obfToNamed.put(cls.getSrcName(), named);
            }
        }

        @Nullable
        String toNamedDescriptor(final @Nullable String obfDesc) {
            if (obfDesc == null || obfDesc.isEmpty()) {
                return obfDesc;
            }
            final StringBuilder out = new StringBuilder(obfDesc.length());
            int i = 0;
            while (i < obfDesc.length()) {
                final char c = obfDesc.charAt(i);
                if (c == 'L') {
                    final int semi = obfDesc.indexOf(';', i + 1);
                    if (semi < 0) {
                        out.append(obfDesc, i, obfDesc.length());
                        break;
                    }
                    final String obfName = obfDesc.substring(i + 1, semi);
                    final String named = obfToNamed.getOrDefault(obfName, obfName);
                    out.append('L').append(named).append(';');
                    i = semi + 1;
                } else {
                    out.append(c);
                    i++;
                }
            }
            return out.toString();
        }

    }

    static final class ScanReferences {

        final Set<String> candidateClasses = new LinkedHashSet<>();
        final Set<String> fieldNames       = new LinkedHashSet<>();
        final Set<String> methodNames      = new LinkedHashSet<>();

        final Map<String, Set<MemberSignature>> exactMethods = new LinkedHashMap<>();

    }

    private MappingSubsetProjector() {
    }

    /**
     * 读取 Tiny v2 映射文件，自动识别普通文本与 GZIP 压缩格式。
     */
    public static MemoryMappingTree readTinyTree(final Path mappingPath) throws IOException {
        Objects.requireNonNull(mappingPath, "mappingPath");
        final MemoryMappingTree tree = new MemoryMappingTree();
        try (BufferedInputStream fileStream = new BufferedInputStream(Files.newInputStream(mappingPath))) {
            fileStream.mark(2);
            final int b1 = fileStream.read();
            final int b2 = fileStream.read();
            final boolean gzip = b1 == 0x1f && b2 == 0x8b;
            fileStream.reset();
            try (InputStream stream = gzip ? new GZIPInputStream(fileStream) : fileStream;
                 InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
                MappingReader.read(reader, tree);
            }
        }
        return tree;
    }

    /**
     * 将映射树以确定性顺序写出为 UTF-8 Tiny v2 并用 GZIP 压缩后原子写入目标路径。
     */
    public static long writeTinyGzip(final MemoryMappingTree tree, final Path outputPath) throws IOException {
        Objects.requireNonNull(tree, "tree");
        Objects.requireNonNull(outputPath, "outputPath");
        final byte[] gzipBytes = serializeTinyGzip(tree);
        AtomicFileWriter.write(outputPath, gzipBytes, false);
        return gzipBytes.length;
    }

    /**
     * 执行完整投影并将最小子集写出到 {@code outputPath}（Tiny v2 UTF-8 + GZIP）。
     */
    public static ProjectionStats projectToFile(final Path fullMappingPath,
                                                final Path outputPath,
                                                final List<Path> scanInputs,
                                                final List<Path> namedGameInputs,
                                                final ProjectionMode mode)
            throws IOException {
        return projectToFile(fullMappingPath, outputPath, scanInputs, namedGameInputs, List.of(), mode);
    }

    /**
     * 执行完整投影并将最小子集写出到 {@code outputPath}（Tiny v2 UTF-8 + GZIP），额外纳入编译器指令模板引用的类与方法。
     */
    public static ProjectionStats projectToFile(final Path fullMappingPath,
                                                final Path outputPath,
                                                final List<Path> scanInputs,
                                                final List<Path> namedGameInputs,
                                                final List<Path> compilerDirectivesInputs,
                                                final ProjectionMode mode)
            throws IOException {
        Objects.requireNonNull(fullMappingPath, "fullMappingPath");
        Objects.requireNonNull(outputPath, "outputPath");
        Objects.requireNonNull(scanInputs, "scanInputs");
        Objects.requireNonNull(namedGameInputs, "namedGameInputs");
        Objects.requireNonNull(compilerDirectivesInputs, "compilerDirectivesInputs");
        Objects.requireNonNull(mode, "mode");

        final MemoryMappingTree fullTree = readTinyTree(fullMappingPath);
        final ProjectionOutput projected = project(fullTree, scanInputs, namedGameInputs, compilerDirectivesInputs, mode);
        final long gzipBytes = writeTinyGzip(projected.subsetTree(), outputPath);
        return new ProjectionStats(
                projected.classCount(),
                projected.fieldCount(),
                projected.methodCount(),
                gzipBytes,
                projected.seedClassCount(),
                projected.closedClassCount());
    }

    public record ProjectionOutput(
            MemoryMappingTree subsetTree,
            int classCount,
            int fieldCount,
            int methodCount,
            int seedClassCount,
            int closedClassCount
    ) {
    }

    /**
     * 在内存中执行子集投影，返回裁剪后的 {@link MemoryMappingTree} 与统计信息。
     */
    public static ProjectionOutput project(final MemoryMappingTree fullTree,
                                           final List<Path> scanInputs,
                                           final List<Path> namedGameInputs,
                                           final ProjectionMode mode)
            throws IOException {
        return project(fullTree, scanInputs, namedGameInputs, List.of(), mode);
    }

    /**
     * 在内存中执行子集投影，返回裁剪后的 {@link MemoryMappingTree} 与统计信息，额外纳入编译器指令模板引用的类与方法。
     */
    public static ProjectionOutput project(final MemoryMappingTree fullTree,
                                           final List<Path> scanInputs,
                                           final List<Path> namedGameInputs,
                                           final List<Path> compilerDirectivesInputs,
                                           final ProjectionMode mode)
            throws IOException {
        Objects.requireNonNull(fullTree, "fullTree");
        Objects.requireNonNull(scanInputs, "scanInputs");
        Objects.requireNonNull(namedGameInputs, "namedGameInputs");
        Objects.requireNonNull(compilerDirectivesInputs, "compilerDirectivesInputs");
        Objects.requireNonNull(mode, "mode");

        final FullMappingIndex fullIndex = new FullMappingIndex(fullTree);
        final Map<String, GameClassInfo> gameGraph = loadGameGraph(namedGameInputs, fullIndex.namedToClass.keySet());
        final ScanReferences scanRefs = scanAllInputs(scanInputs, fullIndex.namedToClass.keySet(), gameGraph);
        scanCompilerDirectivesInputs(compilerDirectivesInputs, scanRefs);

        final Set<String> seedClasses = new LinkedHashSet<>();
        for (String candidate : scanRefs.candidateClasses) {
            if (isKnownGameOrMappedClass(candidate, fullIndex, gameGraph)) {
                seedClasses.add(candidate);
            }
        }

        // 先对直接引用类做向上继承与外围类扩展，得到核心继承链集合。
        final Set<String> seedHierarchyClasses = expandUpward(seedClasses, fullIndex, gameGraph);
        final Set<String> closedClasses = new LinkedHashSet<>(seedHierarchyClasses);

        // 将直接引用类的全部方法与字段描述符中出现的映射类纳入类集合，确保 javac 解析成员签名不缺类。
        for (String seed : seedClasses) {
            collectAllDeclaredMemberTypes(seed, fullIndex, gameGraph, closedClasses);
        }

        final Map<String, Set<MemberSignature>> retainedFields = new LinkedHashMap<>();
        final Map<String, Set<MemberSignature>> retainedMethods = new LinkedHashMap<>();

        boolean changed = true;
        while (changed) {
            changed = false;

            // 1. 对当前类集合向上补全父类、接口、外部类与类泛型签名类型。
            final Set<String> upward = expandUpward(closedClasses, fullIndex, gameGraph);
            if (closedClasses.addAll(upward)) {
                changed = true;
            }

            // 2. 确定每个闭包类需要保留的字段与方法，并把保留成员描述符引用的映射类纳入不动点。
            final List<String> snapshotClasses = new ArrayList<>(closedClasses);
            for (String className : snapshotClasses) {
                final MappingTree.ClassMapping cls = fullIndex.namedToClass.get(className);
                if (cls == null) {
                    continue;
                }
                final GameClassInfo gameInfo = gameGraph.get(className);
                final Set<MemberSignature> classFields = retainedFields.computeIfAbsent(className, ignored -> new LinkedHashSet<>());
                final Set<MemberSignature> classMethods = retainedMethods.computeIfAbsent(className, ignored -> new LinkedHashSet<>());

                final Set<MemberSignature> retainedFieldSrcSigs = new HashSet<>();
                for (MappingTree.FieldMapping f : cls.getFields()) {
                    final String fn = resolvedName(f, fullIndex.namedIndex);
                    final String fd = fullIndex.toNamedDescriptor(f.getSrcDesc());
                    if (classFields.contains(new MemberSignature(fn, fd))) {
                        retainedFieldSrcSigs.add(new MemberSignature(f.getSrcName(), fd));
                    }
                }
                for (MappingTree.FieldMapping field : cls.getFields()) {
                    final String fieldName = resolvedName(field, fullIndex.namedIndex);
                    final String fieldDesc = fullIndex.toNamedDescriptor(field.getSrcDesc());
                    final MemberSignature sig = new MemberSignature(fieldName, fieldDesc);
                    if (classFields.contains(sig)) {
                        continue;
                    }
                    final boolean keep = mode == ProjectionMode.CLOSURE_MEMBERS
                            || scanRefs.fieldNames.contains(fieldName)
                            || retainedFieldSrcSigs.contains(sig)
                            || JvmMemberNames.isInvalid(field.getSrcName(), false);
                    if (keep) {
                        classFields.add(sig);
                        retainedFieldSrcSigs.add(new MemberSignature(field.getSrcName(), fieldDesc));
                        changed = true;
                        changed |= addMappedClassesFromDescriptor(fieldDesc, fullIndex, closedClasses);
                        if (gameInfo != null) {
                            for (GameFieldInfo gf : gameInfo.fields) {
                                if (gf.name().equals(fieldName) && (fieldDesc == null || gf.desc().equals(fieldDesc))) {
                                    changed |= addMappedClassesFromSignature(gf.signature(), fullIndex, closedClasses);
                                }
                            }
                        }
                    }
                }

                final Set<MemberSignature> exactClassMethods = scanRefs.exactMethods.getOrDefault(className, Set.of());
                final Set<MemberSignature> retainedMethodSrcSigs = new HashSet<>();
                for (MappingTree.MethodMapping m : cls.getMethods()) {
                    final String mn = resolvedName(m, fullIndex.namedIndex);
                    final String md = fullIndex.toNamedDescriptor(m.getSrcDesc());
                    if (classMethods.contains(new MemberSignature(mn, md))) {
                        retainedMethodSrcSigs.add(new MemberSignature(m.getSrcName(), md));
                    }
                }
                for (MappingTree.MethodMapping method : cls.getMethods()) {
                    final String methodName = resolvedName(method, fullIndex.namedIndex);
                    final String methodDesc = fullIndex.toNamedDescriptor(method.getSrcDesc());
                    final MemberSignature sig = new MemberSignature(methodName, methodDesc);
                    if (classMethods.contains(sig)) {
                        continue;
                    }
                    final boolean keep = mode == ProjectionMode.CLOSURE_MEMBERS
                            || scanRefs.methodNames.contains(methodName)
                            || exactClassMethods.contains(sig)
                            || retainedMethodSrcSigs.contains(sig)
                            || JvmMemberNames.isInvalid(method.getSrcName(), true)
                            || (seedHierarchyClasses.contains(className) && isInterfaceOrAbstractMethod(gameInfo, methodName, methodDesc));
                    if (keep) {
                        classMethods.add(sig);
                        retainedMethodSrcSigs.add(new MemberSignature(method.getSrcName(), methodDesc));
                        changed = true;
                        changed |= addMappedClassesFromDescriptor(methodDesc, fullIndex, closedClasses);
                        changed |= addMethodExtrasToClosure(gameInfo, methodName, methodDesc, fullIndex, closedClasses);
                    }
                }
            }

            // 3. 沿继承链双向传播同名覆写方法，保证 TinyRemapper 与 javac 的覆写链一致。
            changed |= propagateOverrideMethods(closedClasses, fullIndex, gameGraph, retainedMethods);
        }

        // 按最终确定的类与成员构建有序子集映射树。
        final MemoryMappingTree subsetTree = buildSubsetTree(fullIndex, closedClasses, retainedFields, retainedMethods);
        int classCount = 0;
        int fieldCount = 0;
        int methodCount = 0;
        for (MappingTree.ClassMapping cls : subsetTree.getClasses()) {
            classCount++;
            fieldCount += cls.getFields().size();
            methodCount += cls.getMethods().size();
        }
        return new ProjectionOutput(subsetTree, classCount, fieldCount, methodCount, seedClasses.size(), closedClasses.size());
    }

    private static boolean propagateOverrideMethods(final Set<String> closedClasses,
                                                    final FullMappingIndex fullIndex,
                                                    final Map<String, GameClassInfo> gameGraph,
                                                    final Map<String, Set<MemberSignature>> retainedMethods) {
        // 先收集当前所有已保留方法的名称集合，以及按 (owner -> ancestors) 的向上/向下关系。
        final Map<String, Set<String>> ancestorsCache = new HashMap<>();
        for (String cls : closedClasses) {
            ancestorsCache.put(cls, collectAncestors(cls, gameGraph));
        }

        // 记录哪些 (ancestorClass, methodName, methodDesc) 被子类已保留，或被祖先已保留。
        final Map<String, Set<MemberSignature>> requiredByFamily = new HashMap<>();
        for (Map.Entry<String, Set<MemberSignature>> entry : retainedMethods.entrySet()) {
            final String owner = entry.getKey();
            final Set<MemberSignature> methods = entry.getValue();
            if (methods.isEmpty()) {
                continue;
            }
            final Set<String> ancestors = ancestorsCache.getOrDefault(owner, Set.of());
            for (String ancestor : ancestors) {
                if (closedClasses.contains(ancestor)) {
                    requiredByFamily.computeIfAbsent(ancestor, ignored -> new HashSet<>()).addAll(methods);
                }
            }
        }
        for (String cls : closedClasses) {
            final Set<String> ancestors = ancestorsCache.getOrDefault(cls, Set.of());
            for (String ancestor : ancestors) {
                final Set<MemberSignature> ancestorRetained = retainedMethods.get(ancestor);
                if (ancestorRetained != null && !ancestorRetained.isEmpty()) {
                    requiredByFamily.computeIfAbsent(cls, ignored -> new HashSet<>()).addAll(ancestorRetained);
                }
            }
        }

        boolean changed = false;
        for (Map.Entry<String, Set<MemberSignature>> entry : requiredByFamily.entrySet()) {
            final String className = entry.getKey();
            final MappingTree.ClassMapping cls = fullIndex.namedToClass.get(className);
            if (cls == null) {
                continue;
            }
            final Set<MemberSignature> needed = entry.getValue();
            final Set<String> neededNames = new HashSet<>();
            for (MemberSignature sig : needed) {
                neededNames.add(sig.name());
            }
            final Set<MemberSignature> classMethods = retainedMethods.computeIfAbsent(className, ignored -> new LinkedHashSet<>());
            final GameClassInfo gameInfo = gameGraph.get(className);

            for (MappingTree.MethodMapping method : cls.getMethods()) {
                final String methodName = resolvedName(method, fullIndex.namedIndex);
                final String methodDesc = fullIndex.toNamedDescriptor(method.getSrcDesc());
                final MemberSignature sig = new MemberSignature(methodName, methodDesc);
                if (classMethods.contains(sig)) {
                    continue;
                }
                // 优先精确匹配 (name, desc)；若存在协变返回类型，再检查同名同参数列表。
                if (needed.contains(sig) || (neededNames.contains(methodName) && matchesSameParameterTypes(sig, needed))) {
                    classMethods.add(sig);
                    changed = true;
                    changed |= addMappedClassesFromDescriptor(methodDesc, fullIndex, closedClasses);
                    changed |= addMethodExtrasToClosure(gameInfo, methodName, methodDesc, fullIndex, closedClasses);
                }
            }
        }
        return changed;
    }

    private static boolean matchesSameParameterTypes(final MemberSignature candidate, final Set<MemberSignature> needed) {
        final String candidateParams = parameterDescriptorPrefix(candidate.desc());
        if (candidateParams == null) {
            return false;
        }
        for (MemberSignature sig : needed) {
            if (sig.name().equals(candidate.name()) && candidateParams.equals(parameterDescriptorPrefix(sig.desc()))) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable String parameterDescriptorPrefix(final @Nullable String methodDesc) {
        if (methodDesc == null || !methodDesc.startsWith("(")) {
            return null;
        }
        final int end = methodDesc.indexOf(')');
        return end < 0 ? null : methodDesc.substring(0, end + 1);
    }

    private static Set<String> collectAncestors(final String start, final Map<String, GameClassInfo> gameGraph) {
        final Set<String> visited = new LinkedHashSet<>();
        final ArrayDeque<String> queue = new ArrayDeque<>();
        queue.add(start);
        while (!queue.isEmpty()) {
            final String current = queue.poll();
            final GameClassInfo info = gameGraph.get(current);
            if (info == null) {
                continue;
            }
            if (info.superName != null && !info.superName.equals("java/lang/Object") && visited.add(info.superName)) {
                queue.add(info.superName);
            }
            for (String iface : info.interfaces) {
                if (visited.add(iface)) {
                    queue.add(iface);
                }
            }
        }
        return visited;
    }

    private static boolean isInterfaceOrAbstractMethod(final @Nullable GameClassInfo info,
                                                       final String name,
                                                       final @Nullable String desc) {
        if (info == null) {
            return false;
        }
        if (info.isInterface()) {
            return true;
        }
        for (GameMethodInfo method : info.methods) {
            if (method.name().equals(name) && (desc == null || method.desc().equals(desc))) {
                if ((method.access() & Opcodes.ACC_ABSTRACT) != 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean addMethodExtrasToClosure(final @Nullable GameClassInfo gameInfo,
                                                    final String methodName,
                                                    final @Nullable String methodDesc,
                                                    final FullMappingIndex fullIndex,
                                                    final Set<String> closedClasses) {
        if (gameInfo == null) {
            return false;
        }
        boolean changed = false;
        for (GameMethodInfo gm : gameInfo.methods) {
            if (gm.name().equals(methodName) && (methodDesc == null || gm.desc().equals(methodDesc))) {
                changed |= addMappedClassesFromSignature(gm.signature(), fullIndex, closedClasses);
                for (String ex : gm.exceptions()) {
                    if (fullIndex.namedToClass.containsKey(ex)) {
                        changed |= closedClasses.add(ex);
                    }
                }
            }
        }
        return changed;
    }

    private static void collectAllDeclaredMemberTypes(final String className,
                                                      final FullMappingIndex fullIndex,
                                                      final Map<String, GameClassInfo> gameGraph,
                                                      final Set<String> target) {
        final GameClassInfo gameInfo = gameGraph.get(className);
        if (gameInfo != null) {
            for (GameFieldInfo field : gameInfo.fields) {
                addMappedClassesFromDescriptor(field.desc(), fullIndex, target);
                addMappedClassesFromSignature(field.signature(), fullIndex, target);
            }
            for (GameMethodInfo method : gameInfo.methods) {
                addMappedClassesFromDescriptor(method.desc(), fullIndex, target);
                addMappedClassesFromSignature(method.signature(), fullIndex, target);
                for (String ex : method.exceptions()) {
                    if (fullIndex.namedToClass.containsKey(ex)) {
                        target.add(ex);
                    }
                }
            }
        }
        final MappingTree.ClassMapping cls = fullIndex.namedToClass.get(className);
        if (cls != null) {
            for (MappingTree.FieldMapping field : cls.getFields()) {
                addMappedClassesFromDescriptor(fullIndex.toNamedDescriptor(field.getSrcDesc()), fullIndex, target);
            }
            for (MappingTree.MethodMapping method : cls.getMethods()) {
                addMappedClassesFromDescriptor(fullIndex.toNamedDescriptor(method.getSrcDesc()), fullIndex, target);
            }
        }
    }

    private static Set<String> expandUpward(final Set<String> initial,
                                            final FullMappingIndex fullIndex,
                                            final Map<String, GameClassInfo> gameGraph) {
        final Set<String> result = new LinkedHashSet<>(initial);
        final ArrayDeque<String> queue = new ArrayDeque<>(initial);
        while (!queue.isEmpty()) {
            final String current = queue.poll();

            // 沿 $ 链向外寻找直接外围类，即使该类未出现在 --named-game 中也不丢失外部类映射。
            int dollar = current.lastIndexOf('$');
            while (dollar > 0) {
                final String outer = current.substring(0, dollar);
                if (isKnownGameOrMappedClass(outer, fullIndex, gameGraph) && result.add(outer)) {
                    queue.add(outer);
                }
                dollar = outer.lastIndexOf('$');
            }

            final GameClassInfo info = gameGraph.get(current);
            if (info == null) {
                continue;
            }
            if (info.superName != null && isKnownGameOrMappedClass(info.superName, fullIndex, gameGraph)
                    && result.add(info.superName)) {
                queue.add(info.superName);
            }
            for (String iface : info.interfaces) {
                if (isKnownGameOrMappedClass(iface, fullIndex, gameGraph) && result.add(iface)) {
                    queue.add(iface);
                }
            }
            for (String outer : info.outerClasses) {
                if (isKnownGameOrMappedClass(outer, fullIndex, gameGraph) && result.add(outer)) {
                    queue.add(outer);
                }
            }
            for (String sigClass : info.signatureClasses) {
                if (isKnownGameOrMappedClass(sigClass, fullIndex, gameGraph) && result.add(sigClass)) {
                    queue.add(sigClass);
                }
            }
        }
        return result;
    }

    private static boolean isKnownGameOrMappedClass(final @Nullable String internalName,
                                                    final FullMappingIndex fullIndex,
                                                    final Map<String, GameClassInfo> gameGraph) {
        return internalName != null
                && !internalName.isEmpty()
                && (fullIndex.namedToClass.containsKey(internalName) || gameGraph.containsKey(internalName));
    }

    private static boolean addMappedClassesFromDescriptor(final @Nullable String desc,
                                                          final FullMappingIndex fullIndex,
                                                          final Set<String> target) {
        if (desc == null || desc.isEmpty()) {
            return false;
        }
        boolean changed = false;
        int i = 0;
        while (i < desc.length()) {
            if (desc.charAt(i) == 'L') {
                final int semi = desc.indexOf(';', i + 1);
                if (semi < 0) {
                    break;
                }
                final String internalName = desc.substring(i + 1, semi);
                if (fullIndex.namedToClass.containsKey(internalName)) {
                    changed |= target.add(internalName);
                }
                i = semi + 1;
            } else {
                i++;
            }
        }
        return changed;
    }

    private static boolean addMappedClassesFromSignature(final @Nullable String signature,
                                                         final FullMappingIndex fullIndex,
                                                         final Set<String> target) {
        if (signature == null || signature.isEmpty()) {
            return false;
        }
        final Set<String> extracted = new LinkedHashSet<>();
        extractClassesFromSignature(signature, extracted);
        boolean changed = false;
        for (String cls : extracted) {
            if (fullIndex.namedToClass.containsKey(cls)) {
                changed |= target.add(cls);
            }
        }
        return changed;
    }

    private static MemoryMappingTree buildSubsetTree(final FullMappingIndex fullIndex,
                                                     final Set<String> closedClasses,
                                                     final Map<String, Set<MemberSignature>> retainedFields,
                                                     final Map<String, Set<MemberSignature>> retainedMethods) {
        final MemoryMappingTree subset = new MemoryMappingTree();
        final List<String> dstNamespaces = fullIndex.tree.getDstNamespaces();
        subset.visitNamespaces(fullIndex.tree.getSrcNamespace(), dstNamespaces);

        final List<MappingTree.ClassMapping> orderedClasses = new ArrayList<>();
        for (MappingTree.ClassMapping cls : fullIndex.tree.getClasses()) {
            final String named = resolvedName(cls, fullIndex.namedIndex);
            if (closedClasses.contains(named)) {
                orderedClasses.add(cls);
            }
        }
        orderedClasses.sort(Comparator.comparing(MappingTreeView.ElementMappingView::getSrcName));

        for (MappingTree.ClassMapping cls : orderedClasses) {
            final String named = resolvedName(cls, fullIndex.namedIndex);
            subset.visitClass(cls.getSrcName());
            for (int ns = 0; ns < dstNamespaces.size(); ns++) {
                final String dstName = cls.getDstName(ns);
                if (dstName != null) {
                    subset.visitDstName(MappedElementKind.CLASS, ns, dstName);
                }
            }

            final Set<MemberSignature> keepFields = retainedFields.getOrDefault(named, Set.of());
            final List<MappingTree.FieldMapping> orderedFields = new ArrayList<>(cls.getFields());
            orderedFields.sort(Comparator.comparing(MappingTree.FieldMapping::getSrcName)
                    .thenComparing(f -> Objects.toString(f.getSrcDesc(), "")));
            for (MappingTree.FieldMapping field : orderedFields) {
                final String fieldName = resolvedName(field, fullIndex.namedIndex);
                final String fieldDesc = fullIndex.toNamedDescriptor(field.getSrcDesc());
                if (!keepFields.contains(new MemberSignature(fieldName, fieldDesc))) {
                    continue;
                }
                subset.visitField(field.getSrcName(), field.getSrcDesc());
                for (int ns = 0; ns < dstNamespaces.size(); ns++) {
                    final String dstName = field.getDstName(ns);
                    if (dstName != null) {
                        subset.visitDstName(MappedElementKind.FIELD, ns, dstName);
                    }
                }
            }

            final Set<MemberSignature> keepMethods = retainedMethods.getOrDefault(named, Set.of());
            final List<MappingTree.MethodMapping> orderedMethods = new ArrayList<>(cls.getMethods());
            orderedMethods.sort(Comparator.comparing(MappingTree.MethodMapping::getSrcName)
                    .thenComparing(m -> Objects.toString(m.getSrcDesc(), "")));
            for (MappingTree.MethodMapping method : orderedMethods) {
                final String methodName = resolvedName(method, fullIndex.namedIndex);
                final String methodDesc = fullIndex.toNamedDescriptor(method.getSrcDesc());
                if (!keepMethods.contains(new MemberSignature(methodName, methodDesc))) {
                    continue;
                }
                subset.visitMethod(method.getSrcName(), method.getSrcDesc());
                for (int ns = 0; ns < dstNamespaces.size(); ns++) {
                    final String dstName = method.getDstName(ns);
                    if (dstName != null) {
                        subset.visitDstName(MappedElementKind.METHOD, ns, dstName);
                    }
                }
            }
        }
        subset.visitEnd();
        return subset;
    }

    private static byte[] serializeTinyGzip(final MemoryMappingTree tree) throws IOException {
        final StringWriter tinyWriter = new StringWriter(32768);
        try (MappingWriter writer = MappingWriter.create(tinyWriter, MappingFormat.TINY_2_FILE)) {
            tree.accept(writer, VisitOrder.createByName());
        }
        final ByteArrayOutputStream gzipBuffer = new ByteArrayOutputStream(16384);
        try (GZIPOutputStream gzip = new GZIPOutputStream(gzipBuffer);
             OutputStreamWriter utf8 = new OutputStreamWriter(gzip, StandardCharsets.UTF_8)) {
            utf8.write(tinyWriter.toString());
        }
        return gzipBuffer.toByteArray();
    }

    private static Map<String, GameClassInfo> loadGameGraph(final List<Path> namedGameInputs,
                                                            final Set<String> mappedClasses)
            throws IOException {
        final Map<String, GameClassInfo> graph = new LinkedHashMap<>();
        for (Path input : namedGameInputs) {
            if (!Files.exists(input)) {
                throw new IOException("named 游戏输入不存在: " + input);
            }
            forEachClassBytes(input, bytes -> {
                final GameClassInfo info = parseGameClassInfo(bytes);
                graph.putIfAbsent(info.name, info);
            });
        }
        // 补充按 $ 推断的直接外围类，确保内部类在无 InnerClasses 属性时也能关联到外围类。
        for (GameClassInfo info : graph.values()) {
            int dollar = info.name.lastIndexOf('$');
            while (dollar > 0) {
                final String outer = info.name.substring(0, dollar);
                if (graph.containsKey(outer) || mappedClasses.contains(outer)) {
                    info.outerClasses.add(outer);
                }
                dollar = outer.lastIndexOf('$');
            }
        }
        return graph;
    }

    private static GameClassInfo parseGameClassInfo(final byte[] classBytes) {
        final @Nullable GameClassInfo[] holder = new GameClassInfo[1];
        new ClassReader(classBytes).accept(new ClassVisitor(Opcodes.ASM9) {

            @Override
            public void visit(final int version, final int access, final String name, final @Nullable String signature,
                              final @Nullable String superName, final String @Nullable [] interfaces) {
                final List<String> ifaceList = interfaces == null ? List.of() : List.of(interfaces);
                final GameClassInfo info = new GameClassInfo(name, access, superName, ifaceList);
                if (signature != null) {
                    extractClassesFromSignature(signature, info.signatureClasses);
                }
                holder[0] = info;
            }

            @Override
            public void visitOuterClass(final @Nullable String owner, final @Nullable String name, final @Nullable String descriptor) {
                final GameClassInfo info = holder[0];
                if (info != null && owner != null) {
                    info.outerClasses.add(owner);
                }
            }

            @Override
            public void visitNestHost(final @Nullable String nestHost) {
                final GameClassInfo info = holder[0];
                if (info != null && nestHost != null) {
                    info.outerClasses.add(nestHost);
                }
            }

            @Override
            public void visitInnerClass(final String name, final @Nullable String outerName, final @Nullable String innerName, final int access) {
                final GameClassInfo info = holder[0];
                if (info != null && info.name.equals(name) && outerName != null) {
                    info.outerClasses.add(outerName);
                }
            }

            @Override
            public @Nullable FieldVisitor visitField(final int access, final String name, final String descriptor,
                                                     final @Nullable String signature, final @Nullable Object value) {
                final GameClassInfo info = holder[0];
                if (info != null) {
                    info.fields.add(new GameFieldInfo(access, name, descriptor, signature));
                }
                return null;
            }

            @Override
            public @Nullable MethodVisitor visitMethod(final int access, final String name, final String descriptor,
                                                       final @Nullable String signature, final String @Nullable [] exceptions) {
                final GameClassInfo info = holder[0];
                if (info != null) {
                    final List<String> exList = exceptions == null ? List.of() : List.of(exceptions);
                    info.methods.add(new GameMethodInfo(access, name, descriptor, signature, exList));
                }
                return null;
            }

        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return Objects.requireNonNull(holder[0], "ClassReader 未触发 visit 回调");
    }

    private static ScanReferences scanAllInputs(final List<Path> scanInputs,
                                                final Set<String> mappedClasses,
                                                final Map<String, GameClassInfo> gameGraph)
            throws IOException {
        final ScanReferences refs = new ScanReferences();
        for (Path input : scanInputs) {
            if (!Files.exists(input)) {
                throw new IOException("扫描输入不存在: " + input);
            }
            forEachClassBytes(input, bytes -> scanClassBytes(bytes, refs, mappedClasses, gameGraph));
        }
        return refs;
    }

    private static void scanCompilerDirectivesInputs(final List<Path> compilerDirectivesInputs,
                                                     final ScanReferences refs)
            throws IOException {
        for (Path directivesFile : compilerDirectivesInputs) {
            if (!Files.isRegularFile(directivesFile)) {
                throw new IOException("编译器指令文件不存在: " + directivesFile);
            }
            String content = Files.readString(directivesFile, StandardCharsets.UTF_8);
            if (content.startsWith("\ufeff")) {
                content = content.substring(1);
            }
            final JsonElement root;
            try {
                root = JsonParser.parseString(content);
            } catch (final JsonParseException e) {
                throw new IllegalArgumentException("无法解析编译器指令 JSON (" + directivesFile + "): " + e.getMessage(), e);
            }
            if (!root.isJsonArray()) {
                throw new IllegalArgumentException("编译器指令顶层必须是 JSON 数组: " + directivesFile);
            }
            final JsonArray blocks = root.getAsJsonArray();
            for (int blockIndex = 0; blockIndex < blocks.size(); blockIndex++) {
                final JsonElement element = blocks.get(blockIndex);
                if (!element.isJsonObject()) {
                    throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项必须是 JSON 对象: " + directivesFile);
                }
                final JsonObject block = element.getAsJsonObject();
                if (!block.has("match")) {
                    throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项缺少 match 字段: " + directivesFile);
                }
                final JsonElement match = block.get("match");
                if (match.isJsonPrimitive() && match.getAsJsonPrimitive().isString()) {
                    addCompilerDirectiveMatch(match.getAsString(), refs, directivesFile);
                } else if (match.isJsonArray()) {
                    final JsonArray arr = match.getAsJsonArray();
                    if (arr.isEmpty()) {
                        throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项的 match 不能为空数组: " + directivesFile);
                    }
                    for (int i = 0; i < arr.size(); i++) {
                        final JsonElement item = arr.get(i);
                        if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) {
                            throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项的 match[" + i + "] 必须是字符串: " + directivesFile);
                        }
                        addCompilerDirectiveMatch(item.getAsString(), refs, directivesFile);
                    }
                } else {
                    throw new IllegalArgumentException("编译器指令第 " + blockIndex + " 项的 match 必须是字符串或字符串数组: " + directivesFile);
                }
            }
        }
    }

    private static void addCompilerDirectiveMatch(final String entry,
                                                  final ScanReferences refs,
                                                  final Path sourceFile) {
        final int paren = entry.indexOf('(');
        if (paren <= 0) {
            throw new IllegalArgumentException("编译器指令条目缺少方法描述符 (" + sourceFile + "): " + entry);
        }
        final int dot = entry.lastIndexOf('.', paren - 1);
        if (dot <= 0 || dot + 1 >= paren) {
            throw new IllegalArgumentException("编译器指令条目格式无效 (" + sourceFile + "): " + entry);
        }
        final String owner = entry.substring(0, dot);
        final String methodName = entry.substring(dot + 1, paren);
        final String descriptor = entry.substring(paren);
        if (owner.isEmpty() || methodName.isEmpty() || descriptor.indexOf(')') < 0) {
            throw new IllegalArgumentException("编译器指令条目格式不完整 (" + sourceFile + "): " + entry);
        }
        refs.candidateClasses.add(owner);
        extractClassesFromDescriptor(descriptor, refs.candidateClasses);
        refs.exactMethods
                .computeIfAbsent(owner, ignored -> new LinkedHashSet<>())
                .add(new MemberSignature(methodName, descriptor));
    }

    private static void scanClassBytes(final byte[] bytes,
                                       final ScanReferences refs,
                                       final Set<String> mappedClasses,
                                       final Map<String, GameClassInfo> gameGraph) {
        final ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES);

        addInternalName(node.superName, refs.candidateClasses);
        if (node.interfaces != null) {
            for (String iface : node.interfaces) {
                addInternalName(iface, refs.candidateClasses);
            }
        }
        addInternalName(node.outerClass, refs.candidateClasses);
        addInternalName(node.nestHostClass, refs.candidateClasses);
        if (node.nestMembers != null) {
            for (String member : node.nestMembers) {
                addInternalName(member, refs.candidateClasses);
            }
        }
        if (node.permittedSubclasses != null) {
            for (String permitted : node.permittedSubclasses) {
                addInternalName(permitted, refs.candidateClasses);
            }
        }
        if (node.innerClasses != null) {
            for (InnerClassNode inner : node.innerClasses) {
                addInternalName(inner.name, refs.candidateClasses);
                addInternalName(inner.outerName, refs.candidateClasses);
            }
        }
        extractClassesFromSignature(node.signature, refs.candidateClasses);

        final boolean isMixinClass = hasAnnotation(node.visibleAnnotations, node.invisibleAnnotations, MIXIN_DESC);
        final boolean extendsOrImplementsGame = isKnownClass(node.superName, mappedClasses, gameGraph)
                || (node.interfaces != null && node.interfaces.stream().anyMatch(i -> isKnownClass(i, mappedClasses, gameGraph)));

        scanAnnotations(node.visibleAnnotations, refs, mappedClasses, gameGraph);
        scanAnnotations(node.invisibleAnnotations, refs, mappedClasses, gameGraph);
        scanTypeAnnotations(node.visibleTypeAnnotations, refs, mappedClasses, gameGraph);
        scanTypeAnnotations(node.invisibleTypeAnnotations, refs, mappedClasses, gameGraph);

        if (node.fields != null) {
            for (FieldNode field : node.fields) {
                extractClassesFromDescriptor(field.desc, refs.candidateClasses);
                extractClassesFromSignature(field.signature, refs.candidateClasses);
                if (field.value instanceof String str) {
                    extractFromString(str, false, refs, mappedClasses, gameGraph);
                }
                final boolean isShadow = hasAnnotation(field.visibleAnnotations, field.invisibleAnnotations, SHADOW_DESC);
                if (isShadow || (extendsOrImplementsGame && !field.name.startsWith("$"))) {
                    refs.fieldNames.add(field.name);
                }
                scanAnnotations(field.visibleAnnotations, refs, mappedClasses, gameGraph);
                scanAnnotations(field.invisibleAnnotations, refs, mappedClasses, gameGraph);
                scanTypeAnnotations(field.visibleTypeAnnotations, refs, mappedClasses, gameGraph);
                scanTypeAnnotations(field.invisibleTypeAnnotations, refs, mappedClasses, gameGraph);
            }
        }

        if (node.methods != null) {
            for (MethodNode method : node.methods) {
                extractClassesFromDescriptor(method.desc, refs.candidateClasses);
                extractClassesFromSignature(method.signature, refs.candidateClasses);
                if (method.exceptions != null) {
                    for (String ex : method.exceptions) {
                        addInternalName(ex, refs.candidateClasses);
                    }
                }

                final boolean isShadow = hasAnnotation(method.visibleAnnotations, method.invisibleAnnotations, SHADOW_DESC);
                final boolean isOverwrite = hasAnnotation(method.visibleAnnotations, method.invisibleAnnotations, OVERWRITE_DESC);
                if ((isShadow || isOverwrite || extendsOrImplementsGame || isMixinClass)
                        && !"<init>".equals(method.name) && !"<clinit>".equals(method.name)) {
                    refs.methodNames.add(method.name);
                }

                // 推导未显式填写目标名的 @Accessor 与 @Invoker 成员名。
                final AnnotationNode accessor = findAnnotation(method.visibleAnnotations, method.invisibleAnnotations, ACCESSOR_DESC);
                if (accessor != null) {
                    final String explicit = stringAnnotationValue(accessor, "value");
                    if (explicit != null && !explicit.isEmpty()) {
                        refs.fieldNames.add(explicit);
                    } else {
                        final String inferred = inferAccessorFieldName(method.name);
                        if (inferred != null) {
                            refs.fieldNames.add(inferred);
                        }
                    }
                }
                final AnnotationNode invoker = findAnnotation(method.visibleAnnotations, method.invisibleAnnotations, INVOKER_DESC);
                if (invoker != null) {
                    final String explicit = stringAnnotationValue(invoker, "value");
                    if (explicit != null && !explicit.isEmpty()) {
                        refs.methodNames.add(explicit);
                    } else {
                        final String inferred = inferInvokerMethodName(method.name);
                        if (inferred != null) {
                            refs.methodNames.add(inferred);
                        }
                    }
                }

                scanAnnotations(method.visibleAnnotations, refs, mappedClasses, gameGraph);
                scanAnnotations(method.invisibleAnnotations, refs, mappedClasses, gameGraph);
                scanTypeAnnotations(method.visibleTypeAnnotations, refs, mappedClasses, gameGraph);
                scanTypeAnnotations(method.invisibleTypeAnnotations, refs, mappedClasses, gameGraph);
                scanParameterAnnotations(method.visibleParameterAnnotations, refs, mappedClasses, gameGraph);
                scanParameterAnnotations(method.invisibleParameterAnnotations, refs, mappedClasses, gameGraph);

                if (method.tryCatchBlocks != null) {
                    for (TryCatchBlockNode tcb : method.tryCatchBlocks) {
                        addInternalName(tcb.type, refs.candidateClasses);
                    }
                }
                if (method.localVariables != null) {
                    for (LocalVariableNode lv : method.localVariables) {
                        extractClassesFromDescriptor(lv.desc, refs.candidateClasses);
                        extractClassesFromSignature(lv.signature, refs.candidateClasses);
                    }
                }

                if (method.instructions != null) {
                    for (AbstractInsnNode insn : method.instructions) {
                        scanInstruction(insn, refs, mappedClasses, gameGraph);
                    }
                }
            }
        }
    }

    private static void scanInstruction(final AbstractInsnNode insn,
                                        final ScanReferences refs,
                                        final Set<String> mappedClasses,
                                        final Map<String, GameClassInfo> gameGraph) {
        if (insn instanceof FieldInsnNode fieldInsn) {
            addInternalName(fieldInsn.owner, refs.candidateClasses);
            extractClassesFromDescriptor(fieldInsn.desc, refs.candidateClasses);
            refs.fieldNames.add(fieldInsn.name);
        } else if (insn instanceof MethodInsnNode methodInsn) {
            addInternalName(methodInsn.owner, refs.candidateClasses);
            extractClassesFromDescriptor(methodInsn.desc, refs.candidateClasses);
            refs.methodNames.add(methodInsn.name);
        } else if (insn instanceof TypeInsnNode typeInsn) {
            addTypeInsnDescriptor(typeInsn.desc, refs.candidateClasses);
        } else if (insn instanceof MultiANewArrayInsnNode multi) {
            extractClassesFromDescriptor(multi.desc, refs.candidateClasses);
        } else if (insn instanceof InvokeDynamicInsnNode indy) {
            refs.methodNames.add(indy.name);
            extractClassesFromDescriptor(indy.desc, refs.candidateClasses);
            scanHandle(indy.bsm, refs);
            if (indy.bsmArgs != null) {
                for (Object arg : indy.bsmArgs) {
                    scanConstantValue(arg, refs, mappedClasses, gameGraph);
                }
            }
        } else if (insn instanceof LdcInsnNode ldc) {
            scanConstantValue(ldc.cst, refs, mappedClasses, gameGraph);
        }
    }

    private static void scanConstantValue(final @Nullable Object value,
                                          final ScanReferences refs,
                                          final Set<String> mappedClasses,
                                          final Map<String, GameClassInfo> gameGraph) {
        if (value instanceof Type type) {
            addAsmType(type, refs.candidateClasses);
        } else if (value instanceof Handle handle) {
            scanHandle(handle, refs);
        } else if (value instanceof ConstantDynamic condy) {
            extractClassesFromDescriptor(condy.getDescriptor(), refs.candidateClasses);
            scanHandle(condy.getBootstrapMethod(), refs);
            for (int i = 0; i < condy.getBootstrapMethodArgumentCount(); i++) {
                scanConstantValue(condy.getBootstrapMethodArgument(i), refs, mappedClasses, gameGraph);
            }
        } else if (value instanceof String str) {
            extractFromString(str, false, refs, mappedClasses, gameGraph);
        }
    }

    private static void scanHandle(final @Nullable Handle handle, final ScanReferences refs) {
        if (handle == null) {
            return;
        }
        addInternalName(handle.getOwner(), refs.candidateClasses);
        extractClassesFromDescriptor(handle.getDesc(), refs.candidateClasses);
        if (handle.getTag() <= Opcodes.H_PUTSTATIC) {
            refs.fieldNames.add(handle.getName());
        } else {
            refs.methodNames.add(handle.getName());
        }
    }

    private static void scanAnnotations(final @Nullable List<AnnotationNode> annotations,
                                        final ScanReferences refs,
                                        final Set<String> mappedClasses,
                                        final Map<String, GameClassInfo> gameGraph) {
        if (annotations == null) {
            return;
        }
        for (AnnotationNode annotation : annotations) {
            scanAnnotationNode(annotation, refs, mappedClasses, gameGraph);
        }
    }

    private static void scanTypeAnnotations(final @Nullable List<TypeAnnotationNode> annotations,
                                            final ScanReferences refs,
                                            final Set<String> mappedClasses,
                                            final Map<String, GameClassInfo> gameGraph) {
        if (annotations == null) {
            return;
        }
        for (TypeAnnotationNode annotation : annotations) {
            scanAnnotationNode(annotation, refs, mappedClasses, gameGraph);
        }
    }

    private static void scanParameterAnnotations(final @Nullable List<AnnotationNode> @Nullable [] paramAnnotations,
                                                 final ScanReferences refs,
                                                 final Set<String> mappedClasses,
                                                 final Map<String, GameClassInfo> gameGraph) {
        if (paramAnnotations == null) {
            return;
        }
        for (List<AnnotationNode> list : paramAnnotations) {
            scanAnnotations(list, refs, mappedClasses, gameGraph);
        }
    }

    private static void scanAnnotationNode(final @Nullable AnnotationNode annotation,
                                           final ScanReferences refs,
                                           final Set<String> mappedClasses,
                                           final Map<String, GameClassInfo> gameGraph) {
        if (annotation == null) {
            return;
        }
        extractClassesFromDescriptor(annotation.desc, refs.candidateClasses);
        final boolean mixinAnnotation = annotation.desc != null
                && (annotation.desc.startsWith("Lorg/spongepowered/asm/mixin/")
                        || annotation.desc.startsWith("Lcom/llamalad7/mixinextras/"));
        if (annotation.values == null) {
            return;
        }
        for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
            final Object value = annotation.values.get(i + 1);
            scanAnnotationValue(value, mixinAnnotation, refs, mappedClasses, gameGraph);
        }
    }

    private static void scanAnnotationValue(final @Nullable Object value,
                                            final boolean inMixinAnnotation,
                                            final ScanReferences refs,
                                            final Set<String> mappedClasses,
                                            final Map<String, GameClassInfo> gameGraph) {
        if (value instanceof Type type) {
            addAsmType(type, refs.candidateClasses);
        } else if (value instanceof String str) {
            extractFromString(str, inMixinAnnotation, refs, mappedClasses, gameGraph);
        } else if (value instanceof AnnotationNode nested) {
            scanAnnotationNode(nested, refs, mappedClasses, gameGraph);
        } else if (value instanceof List<?> list) {
            for (Object item : list) {
                scanAnnotationValue(item, inMixinAnnotation, refs, mappedClasses, gameGraph);
            }
        }
    }

    /**
     * 从字节码字符串常量与 Mixin 注解字符串中提取游戏类名与成员名。
     */
    static void extractFromString(final @Nullable String raw,
                                  final boolean inMixinAnnotation,
                                  final ScanReferences refs,
                                  final Set<String> mappedClasses,
                                  final Map<String, GameClassInfo> gameGraph) {
        if (raw == null || raw.isEmpty()) {
            return;
        }

        // 1. 整串直接按内部名或点分类名匹配（覆盖 Logger 点分类名与 ASM 目标类名）。
        final String slashWhole = raw.replace('.', '/');
        if (isKnownClass(slashWhole, mappedClasses, gameGraph)) {
            refs.candidateClasses.add(slashWhole);
        }

        // 2. 提取所有 JVM 描述符中的 L<internalName>; 类名。
        final Matcher descMatcher = JVM_OBJECT_DESC_PATTERN.matcher(raw);
        while (descMatcher.find()) {
            final String candidate = descMatcher.group(1);
            if (isKnownClass(candidate, mappedClasses, gameGraph)) {
                refs.candidateClasses.add(candidate);
            }
        }

        // 3. 提取嵌入的点分或斜杠路径片段（覆盖 "M182:com/fs/.../Shield.getFluxPerPointOfDamage()F" 等）。
        final Matcher qualifiedMatcher = QUALIFIED_CLASS_PATTERN.matcher(raw);
        while (qualifiedMatcher.find()) {
            final String token = qualifiedMatcher.group(1);
            final String asSlash = token.replace('.', '/');
            if (isKnownClass(asSlash, mappedClasses, gameGraph)) {
                refs.candidateClasses.add(asSlash);
            } else {
                // 若尾部紧跟 ".memberName"，拆出前缀作为类名、尾部作为成员名。
                final int lastDot = token.lastIndexOf('.');
                if (lastDot > 0 && lastDot + 1 < token.length()) {
                    final String ownerPart = token.substring(0, lastDot).replace('.', '/');
                    final String memberPart = token.substring(lastDot + 1);
                    if (isKnownClass(ownerPart, mappedClasses, gameGraph)) {
                        refs.candidateClasses.add(ownerPart);
                        addMemberNameBoth(memberPart, refs);
                    }
                }
            }
        }

        // 4. 解析 Mixin 选择器语法（owner;name(desc)、owner;field:desc、name(desc)、field:desc、纯标识符）。
        extractMemberFromSelector(raw, inMixinAnnotation, refs, mappedClasses, gameGraph);
    }

    private static void extractMemberFromSelector(final String raw,
                                                  final boolean inMixinAnnotation,
                                                  final ScanReferences refs,
                                                  final Set<String> mappedClasses,
                                                  final Map<String, GameClassInfo> gameGraph) {
        String s = raw.trim();
        if (s.isEmpty()) {
            return;
        }
        // 去掉 Mixin 选择器尾部量词 (*, +, {m,n})。
        if (s.endsWith("*") || s.endsWith("+")) {
            s = s.substring(0, s.length() - 1);
        } else if (s.endsWith("}")) {
            final int brace = s.lastIndexOf('{');
            if (brace > 0) {
                s = s.substring(0, brace);
            }
        }

        final int paren = s.indexOf('(');
        final int colon = s.indexOf(':');
        final int memberDelim = paren > 0 && colon > 0 ? Math.min(paren, colon) : Math.max(paren, colon);
        final int semi = s.indexOf(';');
        if (semi > 0 && (memberDelim < 0 || semi < memberDelim) && semi + 1 < s.length()) {
            final String ownerCandidate = (s.startsWith("L") ? s.substring(1, semi) : s.substring(0, semi)).replace('.', '/');
            if (isKnownClass(ownerCandidate, mappedClasses, gameGraph)) {
                refs.candidateClasses.add(ownerCandidate);
            }
            final String tail = s.substring(semi + 1);
            extractTailMember(tail, refs);
            return;
        }

        if (paren > 0) {
            final String beforeParen = s.substring(0, paren);
            final int sep = Math.max(beforeParen.lastIndexOf('.'), beforeParen.lastIndexOf('/'));
            final String methodName = sep >= 0 ? beforeParen.substring(sep + 1) : beforeParen;
            if (isSimpleIdentifier(methodName)) {
                refs.methodNames.add(methodName);
            }
            return;
        }

        if (colon > 0 && colon + 1 < s.length()) {
            final String fieldCandidate = s.substring(0, colon);
            final int sep = Math.max(fieldCandidate.lastIndexOf('.'), fieldCandidate.lastIndexOf('/'));
            final String fieldName = sep >= 0 ? fieldCandidate.substring(sep + 1) : fieldCandidate;
            if (isSimpleIdentifier(fieldName)) {
                refs.fieldNames.add(fieldName);
            }
            return;
        }

        if (isSimpleIdentifier(s)) {
            if (inMixinAnnotation) {
                addMemberNameBoth(s, refs);
            } else if (s.length() <= 64) {
                // 运行期 ASM 字符串常量（例如 "applyDamageInner"、"end"）直接作为候选成员名。
                addMemberNameBoth(s, refs);
            }
        }
    }

    private static void extractTailMember(final String tail, final ScanReferences refs) {
        final int paren = tail.indexOf('(');
        if (paren > 0) {
            final String name = tail.substring(0, paren);
            if (isSimpleIdentifier(name)) {
                refs.methodNames.add(name);
            }
            return;
        }
        final int colon = tail.indexOf(':');
        if (colon > 0) {
            final String name = tail.substring(0, colon);
            if (isSimpleIdentifier(name)) {
                refs.fieldNames.add(name);
            }
            return;
        }
        if (isSimpleIdentifier(tail)) {
            addMemberNameBoth(tail, refs);
        }
    }

    private static void addMemberNameBoth(final String name, final ScanReferences refs) {
        if (isSimpleIdentifier(name)) {
            refs.fieldNames.add(name);
            refs.methodNames.add(name);
        }
    }

    private static boolean isSimpleIdentifier(final @Nullable String text) {
        return text != null && !text.isEmpty() && SIMPLE_IDENTIFIER_PATTERN.matcher(text).matches();
    }

    private static @Nullable String inferAccessorFieldName(final @Nullable String methodName) {
        if (methodName == null) {
            return null;
        }
        if ((methodName.startsWith("get") || methodName.startsWith("set")) && methodName.length() > 3) {
            return decapitalize(methodName.substring(3));
        }
        if (methodName.startsWith("is") && methodName.length() > 2) {
            return decapitalize(methodName.substring(2));
        }
        return null;
    }

    private static @Nullable String inferInvokerMethodName(final @Nullable String methodName) {
        if (methodName == null) {
            return null;
        }
        if (methodName.startsWith("invoke") && methodName.length() > 6) {
            return decapitalize(methodName.substring(6));
        }
        if (methodName.startsWith("call") && methodName.length() > 4) {
            return decapitalize(methodName.substring(4));
        }
        return null;
    }

    private static String decapitalize(final String name) {
        if (name.isEmpty()) {
            return name;
        }
        if (name.length() > 1 && Character.isUpperCase(name.charAt(0)) && Character.isUpperCase(name.charAt(1))) {
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    private static boolean isKnownClass(final @Nullable String internalName,
                                        final Set<String> mappedClasses,
                                        final Map<String, GameClassInfo> gameGraph) {
        return internalName != null
                && !internalName.isEmpty()
                && (mappedClasses.contains(internalName) || gameGraph.containsKey(internalName));
    }

    private static void addInternalName(final @Nullable String internalName, final Set<String> out) {
        if (internalName == null || internalName.isEmpty()) {
            return;
        }
        if (internalName.charAt(0) == '[') {
            extractClassesFromDescriptor(internalName, out);
        } else {
            out.add(internalName);
        }
    }

    private static void addTypeInsnDescriptor(final @Nullable String desc, final Set<String> out) {
        if (desc == null || desc.isEmpty()) {
            return;
        }
        if (desc.charAt(0) == '[' || (desc.charAt(0) == 'L' && desc.endsWith(";"))) {
            extractClassesFromDescriptor(desc, out);
        } else {
            out.add(desc);
        }
    }

    private static void addAsmType(final @Nullable Type type, final Set<String> out) {
        if (type == null) {
            return;
        }
        switch (type.getSort()) {
            case Type.OBJECT -> out.add(type.getInternalName());
            case Type.ARRAY -> addAsmType(type.getElementType(), out);
            case Type.METHOD -> {
                for (Type arg : type.getArgumentTypes()) {
                    addAsmType(arg, out);
                }
                addAsmType(type.getReturnType(), out);
            }
            default -> {
            }
        }
    }

    private static void extractClassesFromDescriptor(final @Nullable String desc, final Set<String> out) {
        if (desc == null || desc.isEmpty()) {
            return;
        }
        int i = 0;
        while (i < desc.length()) {
            if (desc.charAt(i) == 'L') {
                final int semi = desc.indexOf(';', i + 1);
                if (semi < 0) {
                    break;
                }
                out.add(desc.substring(i + 1, semi));
                i = semi + 1;
            } else {
                i++;
            }
        }
    }

    private static void extractClassesFromSignature(final @Nullable String signature, final Set<String> out) {
        if (signature == null || signature.isEmpty()) {
            return;
        }
        try {
            new SignatureReader(signature).accept(new SignatureVisitor(Opcodes.ASM9) {

                private @Nullable String currentOuter;

                @Override
                public void visitClassType(final String name) {
                    currentOuter = name;
                    out.add(name);
                }

                @Override
                public void visitInnerClassType(final String name) {
                    if (currentOuter != null) {
                        currentOuter = currentOuter + "$" + name;
                        out.add(currentOuter);
                    }
                }

            });
        } catch (final RuntimeException malformedSignature) {
            LOGGER.log(System.Logger.Level.WARNING, "解析泛型签名失败，改用描述符正则提取: " + signature, malformedSignature);
            final Matcher matcher = JVM_OBJECT_DESC_PATTERN.matcher(signature);
            while (matcher.find()) {
                out.add(matcher.group(1));
            }
        }
    }

    private static boolean hasAnnotation(final @Nullable List<AnnotationNode> visible,
                                         final @Nullable List<AnnotationNode> invisible,
                                         final String desc) {
        return findAnnotation(visible, invisible, desc) != null;
    }

    private static @Nullable AnnotationNode findAnnotation(final @Nullable List<AnnotationNode> visible,
                                                           final @Nullable List<AnnotationNode> invisible,
                                                           final String desc) {
        if (visible != null) {
            for (AnnotationNode annotation : visible) {
                if (desc.equals(annotation.desc)) {
                    return annotation;
                }
            }
        }
        if (invisible != null) {
            for (AnnotationNode annotation : invisible) {
                if (desc.equals(annotation.desc)) {
                    return annotation;
                }
            }
        }
        return null;
    }

    private static @Nullable String stringAnnotationValue(final @Nullable AnnotationNode annotation, final String key) {
        if (annotation == null || annotation.values == null) {
            return null;
        }
        for (int i = 0; i + 1 < annotation.values.size(); i += 2) {
            if (key.equals(annotation.values.get(i)) && annotation.values.get(i + 1) instanceof String str) {
                return str;
            }
        }
        return null;
    }

    private static String resolvedName(final MappingTreeView.ElementMappingView element, final int namedIndex) {
        final String dst = element.getDstName(namedIndex);
        return dst != null ? dst : element.getSrcName();
    }

    @FunctionalInterface
    private interface ClassBytesConsumer { void accept(byte[] bytes) throws IOException; }

    private static void forEachClassBytes(final Path input, final ClassBytesConsumer consumer) throws IOException {
        if (Files.isDirectory(input)) {
            final List<Path> classFiles;
            try (Stream<Path> stream = Files.walk(input)) {
                classFiles = stream
                        .filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".class"))
                        .sorted()
                        .toList();
            }
            for (Path classFile : classFiles) {
                consumer.accept(Files.readAllBytes(classFile));
            }
            return;
        }

        final String lower = input.getFileName().toString().toLowerCase(Locale.ROOT);
        if (lower.endsWith(".class")) {
            consumer.accept(Files.readAllBytes(input));
            return;
        }

        try (ZipFile zip = new ZipFile(input.toFile())) {
            final var entries = zip.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().endsWith(".class")) {
                    continue;
                }
                try (InputStream stream = zip.getInputStream(entry)) {
                    consumer.accept(stream.readAllBytes());
                }
            }
        }
    }

}
