package github.kasuminova.ssoptimizer.tool.mapping;

import net.fabricmc.mappingio.tree.MappingTree;
import net.fabricmc.mappingio.tree.MemoryMappingTree;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MappingSubsetProjectorTest {

    @TempDir
    Path tempDir;

    @Test
    void projectsHierarchyOuterDescriptorAndOverrideChainAndRoundTripsGzip() throws IOException {
        final String fullTiny = """
                tiny\t2\t0\tobf\tnamed
                c\ta/I\tcom/fs/game/Tickable
                \tm\t()V\ta\ttick
                c\ta/B\tcom/fs/game/BaseEntity
                \tf\tI\tf1\thealth
                \tf\tI\tf2\tunusedBaseField
                \tm\t()V\ta\ttick
                \tm\t()V\tb\tunusedBaseMethod
                c\ta/O\tcom/fs/game/OuterHost
                \tm\t()V\ta\tunusedOuterMethod
                c\ta/O$In\tcom/fs/game/OuterHost$InnerEntity
                \tf\tLa/P;\tp1\tpayload
                \tf\tI\ti.bad\tillegalObfField
                \tm\t()V\ta\ttick
                \tm\t(La/Arg;)La/Ret;\tc\tcompute
                \tm\t()V\td\tunusedInnerMethod
                c\ta/P\tcom/fs/game/Payload
                \tm\t()I\tx\tunusedPayloadMethod
                c\ta/Arg\tcom/fs/game/ArgType
                c\ta/Ret\tcom/fs/game/RetType
                c\ta/Log\tcom/fs/game/LoggerTarget
                c\ta/Sh\tcom/fs/game/Shield
                \tm\t()F\tg\tgetFluxPerPointOfDamage
                c\ta/Unrel\tcom/fs/game/Unrelated
                \tm\t()V\tu\tneverUsed
                """;
        final Path fullTinyPath = tempDir.resolve("full.tiny");
        Files.writeString(fullTinyPath, fullTiny, StandardCharsets.UTF_8);

        final Path gameJar = tempDir.resolve("named-game.jar");
        writeJar(gameJar, Map.of(
                "com/fs/game/Tickable.class", buildInterface("com/fs/game/Tickable", "tick", "()V"),
                "com/fs/game/BaseEntity.class", buildClass("com/fs/game/BaseEntity", "java/lang/Object",
                        new String[] {"com/fs/game/Tickable"}, null,
                        List.of(new FieldDef("health", "I"), new FieldDef("unusedBaseField", "I")),
                        List.of(new MethodDef(Opcodes.ACC_PUBLIC, "tick", "()V"),
                                new MethodDef(Opcodes.ACC_PUBLIC, "unusedBaseMethod", "()V"))),
                "com/fs/game/OuterHost.class", buildClass("com/fs/game/OuterHost", "java/lang/Object",
                        null, null, List.of(), List.of(new MethodDef(Opcodes.ACC_PUBLIC, "unusedOuterMethod", "()V"))),
                "com/fs/game/OuterHost$InnerEntity.class", buildClass("com/fs/game/OuterHost$InnerEntity",
                        "com/fs/game/BaseEntity", null, "com/fs/game/OuterHost",
                        List.of(new FieldDef("payload", "Lcom/fs/game/Payload;"),
                                new FieldDef("illegalObfField", "I")),
                        List.of(new MethodDef(Opcodes.ACC_PUBLIC, "tick", "()V"),
                                new MethodDef(Opcodes.ACC_PUBLIC, "compute", "(Lcom/fs/game/ArgType;)Lcom/fs/game/RetType;"),
                                new MethodDef(Opcodes.ACC_PUBLIC, "unusedInnerMethod", "()V"))),
                "com/fs/game/Payload.class", buildClass("com/fs/game/Payload", "java/lang/Object",
                        null, null, List.of(), List.of(new MethodDef(Opcodes.ACC_PUBLIC, "unusedPayloadMethod", "()V"))),
                "com/fs/game/ArgType.class", buildClass("com/fs/game/ArgType", "java/lang/Object",
                        null, null, List.of(), List.of()),
                "com/fs/game/RetType.class", buildClass("com/fs/game/RetType", "java/lang/Object",
                        null, null, List.of(), List.of()),
                "com/fs/game/LoggerTarget.class", buildClass("com/fs/game/LoggerTarget", "java/lang/Object",
                        null, null, List.of(), List.of()),
                "com/fs/game/Shield.class", buildClass("com/fs/game/Shield", "java/lang/Object",
                        null, null, List.of(), List.of(new MethodDef(Opcodes.ACC_PUBLIC, "getFluxPerPointOfDamage", "()F"))),
                "com/fs/game/Unrelated.class", buildClass("com/fs/game/Unrelated", "java/lang/Object",
                        null, null, List.of(), List.of(new MethodDef(Opcodes.ACC_PUBLIC, "neverUsed", "()V")))),
                1_000_000L);

        final Path scanDir = tempDir.resolve("scan-classes");
        Files.createDirectories(scanDir);
        Files.write(scanDir.resolve("SampleCaller.class"), buildSampleCallerClass());
        Files.write(scanDir.resolve("SampleMixin.class"), buildSampleMixinClass());

        final Path outputGz = tempDir.resolve("subset.tiny.gz");
        final MappingSubsetProjector.ProjectionStats stats = MappingSubsetProjector.projectToFile(
                fullTinyPath,
                outputGz,
                List.of(scanDir),
                List.of(gameJar),
                MappingSubsetProjector.ProjectionMode.MINIMAL);

        assertTrue(Files.isRegularFile(outputGz));
        assertTrue(stats.gzipBytes() > 0);
        assertEquals(stats.gzipBytes(), Files.size(outputGz));

        final MemoryMappingTree roundTripped = MappingSubsetProjector.readTinyTree(outputGz);
        final int namedIdx = roundTripped.getNamespaceId("named");
        final Set<String> mappedNamedClasses = roundTripped.getClasses().stream()
                .map(c -> c.getName(namedIdx))
                .collect(Collectors.toSet());

        // 直接引用类、继承链（父类与接口）、外部类、直接引用类成员描述符类、日志字符串与锚点字符串类全部保留。
        assertTrue(mappedNamedClasses.contains("com/fs/game/OuterHost$InnerEntity"));
        assertTrue(mappedNamedClasses.contains("com/fs/game/OuterHost"));
        assertTrue(mappedNamedClasses.contains("com/fs/game/BaseEntity"));
        assertTrue(mappedNamedClasses.contains("com/fs/game/Tickable"));
        assertTrue(mappedNamedClasses.contains("com/fs/game/Payload"));
        assertTrue(mappedNamedClasses.contains("com/fs/game/ArgType"));
        assertTrue(mappedNamedClasses.contains("com/fs/game/RetType"));
        assertTrue(mappedNamedClasses.contains("com/fs/game/LoggerTarget"));
        assertTrue(mappedNamedClasses.contains("com/fs/game/Shield"));
        assertFalse(mappedNamedClasses.contains("com/fs/game/Unrelated"));

        // 覆写链：tick 在 Tickable、BaseEntity、OuterHost$InnerEntity 三处全部保留；未引用成员在 minimal 模式裁剪。
        final MappingTree.ClassMapping tickable = findNamedClass(roundTripped, "com/fs/game/Tickable");
        assertNotNull(tickable.getMethod("a", "()V"));

        final MappingTree.ClassMapping baseEntity = findNamedClass(roundTripped, "com/fs/game/BaseEntity");
        assertNotNull(baseEntity.getMethod("a", "()V"));
        assertNull(baseEntity.getMethod("b", "()V"));
        assertNotNull(baseEntity.getField("f1", "I"));
        assertNull(baseEntity.getField("f2", "I"));

        final MappingTree.ClassMapping innerEntity = findNamedClass(roundTripped, "com/fs/game/OuterHost$InnerEntity");
        assertNotNull(innerEntity.getMethod("a", "()V"));
        assertNull(innerEntity.getMethod("d", "()V"));
        // 带非法 obf 名的成员自动保留。
        assertNotNull(innerEntity.getField("i.bad", "I"));

        final MappingTree.ClassMapping shield = findNamedClass(roundTripped, "com/fs/game/Shield");
        assertNotNull(shield.getMethod("g", "()F"));

        // closure-members 模式保留闭包类的全部成员。
        final Path closureGz = tempDir.resolve("subset-closure.tiny.gz");
        MappingSubsetProjector.projectToFile(
                fullTinyPath,
                closureGz,
                List.of(scanDir),
                List.of(gameJar),
                MappingSubsetProjector.ProjectionMode.CLOSURE_MEMBERS);
        final MemoryMappingTree closureTree = MappingSubsetProjector.readTinyTree(closureGz);
        final MappingTree.ClassMapping baseClosure = findNamedClass(closureTree, "com/fs/game/BaseEntity");
        assertNotNull(baseClosure.getMethod("b", "()V"));
        assertNotNull(baseClosure.getField("f2", "I"));
    }

    @Test
    void extractsMethodNameWhenParameterDescriptorContainsSemicolonWithoutOwnerPrefix() {
        final MappingSubsetProjector.ScanReferences refs = new MappingSubsetProjector.ScanReferences();
        MappingSubsetProjector.extractFromString(
                "getTextWidth(Ljava/lang/String;)F",
                true,
                refs,
                Set.of(),
                Map.of());
        assertTrue(refs.methodNames.contains("getTextWidth"), "带对象参数描述符的无 owner 方法选择器必须正确提取方法名");

        MappingSubsetProjector.extractFromString(
                "label:Ljava/lang/String;",
                true,
                refs,
                Set.of(),
                Map.of());
        assertTrue(refs.fieldNames.contains("label"), "带对象类型描述符的无 owner 字段选择器必须正确提取字段名");
    }

    @Test
    void verifyReobfDetectsEquivalentAndDifferentJars() throws IOException {
        final byte[] classA = new byte[] {1, 2, 3, 4, 5};
        final byte[] classB = new byte[] {10, 20, 30};
        final byte[] classBModified = new byte[] {10, 99, 30};

        final Path fullJar = tempDir.resolve("full.jar");
        final Path sameSubsetJar = tempDir.resolve("subset-same.jar");
        final Path diffSubsetJar = tempDir.resolve("subset-diff.jar");

        writeJar(fullJar, Map.of("pkg/A.class", classA, "pkg/B.class", classB), 1_700_000_000_000L);
        // 时间戳不同但类字节完全一致时必须判定等价。
        writeJar(sameSubsetJar, Map.of("pkg/B.class", classB, "pkg/A.class", classA), 1_800_000_000_000L);
        writeJar(diffSubsetJar, Map.of("pkg/B.class", classBModified, "pkg/C.class", classA), 1_800_000_000_000L);

        final ReobfJarVerifier.VerificationResult ok = ReobfJarVerifier.verify(fullJar, sameSubsetJar);
        assertTrue(ok.isEquivalent());
        assertEquals(2, ok.totalClassesCompared());

        final ReobfJarVerifier.VerificationResult diff = ReobfJarVerifier.verify(fullJar, diffSubsetJar);
        assertFalse(diff.isEquivalent());
        assertEquals(List.of("pkg/A.class"), diff.onlyInFull());
        assertEquals(List.of("pkg/C.class"), diff.onlyInSubset());
        assertEquals(1, diff.differentClasses().size());
        assertEquals("pkg/B.class", diff.differentClasses().getFirst().entryName());
        assertEquals(1, diff.differentClasses().getFirst().firstDiffOffset());

        final ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        final ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        final int okCode = MappingSubsetMain.run(
                new String[] {"verify-reobf", "--full-jar", fullJar.toString(), "--subset-jar", sameSubsetJar.toString()},
                new PrintStream(outBuf),
                new PrintStream(errBuf));
        assertEquals(0, okCode);

        final int failCode = MappingSubsetMain.run(
                new String[] {"verify-reobf", "--full-jar", fullJar.toString(), "--subset-jar", diffSubsetJar.toString()},
                new PrintStream(outBuf),
                new PrintStream(errBuf));
        assertNotEquals(0, failCode);
        assertTrue(errBuf.toString(StandardCharsets.UTF_8).contains("pkg/B.class"));
    }

    @Test
    void retainsChainedMemberRenamesToPreventReverseCollision() throws IOException {
        final String fullTiny = """
                tiny\t2\t0\tobf\tnamed
                c\ta/Btn\tcom/fs/ui/ButtonLogic
                \tm\t()Z\tcontainsMouse\tisMouseOver
                \tm\t()Z\tisMouseOver\tisMouseInside
                """;
        final Path fullPath = tempDir.resolve("chain-full.tiny");
        Files.writeString(fullPath, fullTiny, StandardCharsets.UTF_8);

        final Path namedJar = tempDir.resolve("chain-named.jar");
        writeJar(namedJar, Map.of(
                "com/fs/ui/ButtonLogic.class", buildClass(
                        "com/fs/ui/ButtonLogic",
                        "java/lang/Object",
                        new String[0],
                        null,
                        List.of(),
                        List.of(
                                new MethodDef(Opcodes.ACC_PUBLIC, "isMouseOver", "()Z"),
                                new MethodDef(Opcodes.ACC_PUBLIC, "isMouseInside", "()Z")))),
                1700000000000L);

        final ClassWriter caller = new ClassWriter(0);
        caller.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "github/kasuminova/ssoptimizer/test/BtnCaller",
                null, "java/lang/Object", null);
        final MethodVisitor mv = caller.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "check", "(Lcom/fs/ui/ButtonLogic;)Z", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "com/fs/ui/ButtonLogic", "isMouseInside", "()Z", false);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(1, 1);
        mv.visitEnd();
        caller.visitEnd();

        final Path scanJar = tempDir.resolve("chain-scan.jar");
        writeJar(scanJar, Map.of("github/kasuminova/ssoptimizer/test/BtnCaller.class", caller.toByteArray()), 1700000000000L);

        final Path outPath = tempDir.resolve("chain-subset.tiny.gz");
        MappingSubsetProjector.projectToFile(fullPath, outPath, List.of(scanJar), List.of(namedJar),
                MappingSubsetProjector.ProjectionMode.MINIMAL);

        final MemoryMappingTree subset = MappingSubsetProjector.readTinyTree(outPath);
        final MappingTree.ClassMapping btn = subset.getClass("a/Btn");
        assertNotNull(btn);
        assertNotNull(btn.getMethod("isMouseOver", "()Z"), "直接引用的 isMouseInside 必须保留");
        assertNotNull(btn.getMethod("containsMouse", "()Z"), "串联改名 containsMouse -> isMouseOver 必须一并保留，防止反向重混淆冲突");
    }

    @Test
    void projectsCompilerDirectivesSeedsWithoutPullingUnrelatedMethods() throws IOException {
        final String fullTiny = """
                tiny\t2\t0\tobf\tnamed
                c\ta/Ai\tcom/fs/game/OnlyInDirectives
                \tm\t(La/Arg;)La/Ret;\tvoid.new\tcomputeTarget
                \tm\t()V\tx\tunrelatedMethod
                c\ta/Arg\tcom/fs/game/DirectiveArg
                c\ta/Ret\tcom/fs/game/DirectiveRet
                c\ta/Unused\tcom/fs/game/UnusedClass
                """;
        final Path fullPath = tempDir.resolve("directives-full.tiny");
        Files.writeString(fullPath, fullTiny, StandardCharsets.UTF_8);

        final Path emptyScanDir = Files.createDirectory(tempDir.resolve("empty-scan"));
        final Path directivesJson = tempDir.resolve("directives.json");
        Files.writeString(directivesJson, """
                [
                  {
                    "match": [
                      "com/fs/game/OnlyInDirectives.computeTarget(Lcom/fs/game/DirectiveArg;)Lcom/fs/game/DirectiveRet;"
                    ],
                    "c2": { "Exclude": true }
                  }
                ]
                """, StandardCharsets.UTF_8);

        final Path outPath = tempDir.resolve("directives-subset.tiny.gz");
        MappingSubsetProjector.projectToFile(
                fullPath,
                outPath,
                List.of(emptyScanDir),
                List.of(),
                List.of(directivesJson),
                MappingSubsetProjector.ProjectionMode.MINIMAL);

        final MemoryMappingTree subset = MappingSubsetProjector.readTinyTree(outPath);
        final MappingTree.ClassMapping owner = findNamedClass(subset, "com/fs/game/OnlyInDirectives");
        assertNotNull(owner.getMethod("void.new", "(La/Arg;)La/Ret;"));
        assertNull(owner.getMethod("x", "()V"));
        assertNotNull(findNamedClass(subset, "com/fs/game/DirectiveArg"));
        assertNotNull(findNamedClass(subset, "com/fs/game/DirectiveRet"));
        assertNull(subset.getClass("a/Unused"));
    }

    private static MappingTree.ClassMapping findNamedClass(final MemoryMappingTree tree, final String named) {
        final int namedIdx = tree.getNamespaceId("named");
        for (MappingTree.ClassMapping cls : tree.getClasses()) {
            if (named.equals(cls.getName(namedIdx))) {
                return cls;
            }
        }
        throw new AssertionError("未在子集映射中找到类: " + named);
    }

    private record FieldDef(
            String name,
            String desc
    ) {
    }

    private record MethodDef(
            int access,
            String name,
            String desc
    ) {
    }

    private static byte[] buildInterface(final String name, final String methodName, final String methodDesc) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                name, null, "java/lang/Object", null);
        cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, methodName, methodDesc, null, null).visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] buildClass(final String name,
                                     final String superName,
                                     final String @Nullable [] interfaces,
                                     final @Nullable String outerName,
                                     final List<FieldDef> fields,
                                     final List<MethodDef> methods) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, superName, interfaces);
        if (outerName != null) {
            cw.visitInnerClass(name, outerName, name.substring(name.lastIndexOf('$') + 1), Opcodes.ACC_PUBLIC);
        }
        for (FieldDef field : fields) {
            cw.visitField(Opcodes.ACC_PUBLIC, field.name(), field.desc(), null, null).visitEnd();
        }
        for (MethodDef method : methods) {
            final MethodVisitor mv = cw.visitMethod(method.access(), method.name(), method.desc(), null, null);
            if ((method.access() & Opcodes.ACC_ABSTRACT) == 0) {
                mv.visitCode();
                if (method.desc().endsWith("V")) {
                    mv.visitInsn(Opcodes.RETURN);
                } else if (method.desc().endsWith("F")) {
                    mv.visitInsn(Opcodes.FCONST_0);
                    mv.visitInsn(Opcodes.FRETURN);
                } else if (method.desc().endsWith("I")) {
                    mv.visitInsn(Opcodes.ICONST_0);
                    mv.visitInsn(Opcodes.IRETURN);
                } else {
                    mv.visitInsn(Opcodes.ACONST_NULL);
                    mv.visitInsn(Opcodes.ARETURN);
                }
                mv.visitMaxs(1, 3);
            }
            mv.visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] buildSampleCallerClass() {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "github/kasuminova/ssoptimizer/test/SampleCaller",
                null, "java/lang/Object", null);
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "run", "(Lcom/fs/game/OuterHost$InnerEntity;)V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "com/fs/game/OuterHost$InnerEntity", "tick", "()V", false);
        mv.visitLdcInsn("com.fs.game.LoggerTarget");
        mv.visitInsn(Opcodes.POP);
        mv.visitLdcInsn("M182:com/fs/game/Shield.getFluxPerPointOfDamage()F");
        mv.visitInsn(Opcodes.POP);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(2, 1);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] buildSampleMixinClass() {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                "github/kasuminova/ssoptimizer/test/SampleMixin", null, "java/lang/Object", null);
        final AnnotationVisitor mixinAnn = cw.visitAnnotation("Lorg/spongepowered/asm/mixin/Mixin;", false);
        final AnnotationVisitor values = mixinAnn.visitArray("value");
        values.visit(null, Type.getObjectType("com/fs/game/BaseEntity"));
        values.visitEnd();
        mixinAnn.visitEnd();

        final MethodVisitor accessor = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT,
                "getHealth", "()I", null, null);
        accessor.visitAnnotation("Lorg/spongepowered/asm/mixin/gen/Accessor;", false).visitEnd();
        accessor.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static void writeJar(final Path target, final Map<String, byte[]> entries, final long timestamp) throws IOException {
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(target))) {
            for (Map.Entry<String, byte[]> item : entries.entrySet()) {
                final ZipEntry entry = new ZipEntry(item.getKey());
                entry.setTime(timestamp);
                zip.putNextEntry(entry);
                zip.write(item.getValue());
                zip.closeEntry();
            }
        }
    }

}
