package github.kasuminova.ssoptimizer.standalone.obf;

import github.kasuminova.ssoptimizer.util.jvm.ClassHierarchyResolver;
import github.kasuminova.ssoptimizer.util.jvm.JvmMemberNames;
import github.kasuminova.ssoptimizer.util.jvm.StackMapTableValidator;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.RecordComponentVisitor;
import org.objectweb.asm.TypePath;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;

import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 为 JDK 25 规范化原始类字节码，并为 obf 运行期反射调用补充名称翻译。
 */
public final class ObfClasses {

    private static final System.Logger LOG = System.getLogger(ObfClasses.class.getName());

    private static final MethodVisitor NOOP_METHOD_VISITOR  = new MethodVisitor(Opcodes.ASM9) {
                                                            };
    private static final ClassVisitor  FRAME_VERIFY_VISITOR = new ClassVisitor(Opcodes.ASM9) {

                                                                @Override
                                                                public MethodVisitor visitMethod(int access, String name, String descriptor,
                                                                                                 @Nullable String signature,
                                                                                                 String @Nullable [] exceptions) {
                                                                    return NOOP_METHOD_VISITOR;
                                                                }

                                                            };

    static final String ORIGINAL_FIELD = "Lgithub/kasuminova/ssoptimizer/standalone/obf/OriginalField;";

    private ObfClasses() {
    }

    /**
     * 返回 JVM 可表达的字段或方法名。合法名原样返回，两个初始化方法名只在方法位置保留。
     */
    public static String memberName(String name, boolean method) {
        return JvmMemberNames.sanitize(name, method);
    }

    static boolean invalid(String name, boolean method) {
        return JvmMemberNames.isInvalid(name, method);
    }

    /**
     * 规范化类内成员、对外成员引用、调试名及运行期反射调用。无改动时返回原数组引用。
     */
    public static byte[] normalize(byte[] input) {
        return normalize(input, null, true, true);
    }

    /**
     * 规范化类内成员、对外成员引用、调试名及运行期反射调用，并使用调用方提供的原始类字节查询器辅助损坏帧表重建。
     */
    public static byte[] normalizeWithHierarchy(String expected, byte[] input,
                                                @Nullable Function<String, byte @Nullable []> classBytesLookup) {
        try {
            return normalize(input, expected, true, true, classBytesLookup);
        } catch (SecurityException | UncheckedIOException | IllegalArgumentException failure) {
            throw failure;
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("无法解析类 " + expected, malformed);
        }
    }

    /**
     * 仅规范化类内非法成员、对外成员引用和调试名，不改写反射调用；用于已签名归档条目的合规检查。
     */
    public static byte[] normalizeMembersOnly(String expected, byte[] input) {
        try {
            return normalize(input, expected, true, false);
        } catch (SecurityException | UncheckedIOException | IllegalArgumentException failure) {
            throw failure;
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("无法解析类 " + expected, malformed);
        }
    }

    /**
     * 仅改写运行期反射调用与成员名比对，不改写非法成员声明；用于动态编译类。
     */
    public static byte[] rewriteReflection(String expected, byte[] input) {
        try {
            return normalize(input, expected, false, true);
        } catch (SecurityException | UncheckedIOException | IllegalArgumentException failure) {
            throw failure;
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("无法解析类 " + expected, malformed);
        }
    }

    /**
     * 按需读取游戏声明并绑定运行期反射查询表，可在同一定义域内跨线程复用。
     */
    public static EntryNormalizer entriesFor(List<Path> originalGameJars) {
        var members = new GameMembers(originalGameJars);
        ObfReflectionNames.bind(members);
        return (name, bytes) -> {
            try {
                return normalize(bytes, name, true, true);
            } catch (SecurityException | UncheckedIOException | IllegalArgumentException failure) {
                throw failure;
            } catch (RuntimeException malformed) {
                throw new IllegalArgumentException("无法解析类 " + name, malformed);
            }
        };
    }

    @FunctionalInterface
    public interface EntryNormalizer {

        /**
         * 按请求的 JVM 内部类名规范化字节码。无改动时返回原数组，损坏时抛出格式异常。
         */
        byte[] apply(String internalName, byte[] bytes);

    }

    static byte[] normalize(byte[] input, @Nullable String expected, @Nullable GameMembers members) {
        if (members != null) {
            ObfReflectionNames.bind(members);
        }
        return normalize(input, expected, true, true);
    }

    static byte[] normalize(byte[] input, @Nullable String expected, boolean normalizeMembers, boolean rewriteReflection) {
        return normalize(input, expected, normalizeMembers, rewriteReflection, ObfClasses::lookupClassBytes);
    }

    static byte[] normalize(byte[] input, @Nullable String expected, boolean normalizeMembers, boolean rewriteReflection,
                            @Nullable Function<String, byte @Nullable []> classBytesLookup) {
        var reader = new ClassReader(input);
        String className = reader.getClassName();
        if (expected != null && !expected.equals(className)) {
            throw new IllegalArgumentException("类名与条目不匹配 " + className);
        }
        byte[] sourceBytes = input;
        if (normalizeMembers && rewriteReflection) {
            byte[] repaired = repairMalformedStackMapTableIfNeeded(className, input, classBytesLookup);
            if (repaired != input) {
                sourceBytes = repaired;
                reader = new ClassReader(sourceBytes);
            }
        }
        boolean checkReflection = rewriteReflection && !ObfReflectionNames.INTERNAL_NAME.equals(className);
        PoolScan scan = scanConstantPool(reader, normalizeMembers, checkReflection);
        boolean mayRewriteReflection = scan.mayRewriteMemberArguments || scan.mayRewriteNameComparisons;
        if (!normalizeMembers && !mayRewriteReflection) {
            return sourceBytes;
        }
        if (normalizeMembers && !scan.hasInvalidNameAndType && !mayRewriteReflection) {
            if (!needsMemberNormalization(reader, className)) {
                return sourceBytes;
            }
        }
        ReadNodeResult readResult = readClassNode(reader, className, normalizeMembers);
        var node = readResult.node();
        boolean changed = false;
        if (normalizeMembers) {
            changed = readResult.namesChanged() || scan.hasInvalidNameAndType;
            for (var method : node.methods) {
                if (method.localVariables != null) {
                    for (var local : method.localVariables) {
                        if (invalid(local.name, false)) {
                            local.name = "local" + local.index;
                            changed = true;
                        }
                    }
                }
                if (method.parameters != null) {
                    for (var param : method.parameters) {
                        if (param.name != null && invalid(param.name, false)) {
                            param.name = null;
                            changed = true;
                        }
                    }
                }
            }
        }
        if (scan.mayRewriteNameComparisons) {
            // 先完成成员名比对重写，再包装 Lookup.findVirtual，避免影响 getNameHandle 的调用点识别。
            changed |= ObfMemberNameComparisons.rewrite(node);
        }
        if (scan.mayRewriteMemberArguments) {
            for (var method : node.methods) {
                changed |= MemberArguments.rewrite(node.name, method);
            }
        }
        if (!changed) {
            return sourceBytes;
        }
        var writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static byte[] repairMalformedStackMapTableIfNeeded(String className, byte[] original,
                                                               @Nullable Function<String, byte @Nullable []> classBytesLookup) {
        String reason = StackMapTableValidator.findMalformedReason(original);
        if (reason == null) {
            return original;
        }
        Function<String, byte @Nullable []> lookup = classBytesLookup != null ? classBytesLookup : ObfClasses::lookupClassBytes;
        try {
            ClassReader reader = new ClassReader(original);
            int majorVersion = reader.readUnsignedShort(6);
            ClassWriter writer = createFrameRepairWriter(majorVersion, lookup);
            try {
                reader.accept(writer, ClassReader.SKIP_FRAMES);
            } catch (IndexOutOfBoundsException ex) {
                LOG.log(System.Logger.Level.WARNING,
                        "重建 StackMapTable 时调试属性偏移越界，已改用 SKIP_DEBUG 重新解析: "
                                + className + " (" + ex.getMessage() + ")");
                writer = createFrameRepairWriter(majorVersion, lookup);
                reader.accept(writer, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
            }
            byte[] repaired = writer.toByteArray();
            new ClassReader(repaired).accept(FRAME_VERIFY_VISITOR, ClassReader.EXPAND_FRAMES | ClassReader.SKIP_DEBUG);
            LOG.log(System.Logger.Level.WARNING,
                    "检测到损坏的 StackMapTable，已自动重建帧表: " + className + " (" + reason + ")");
            return repaired;
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING,
                    "尝试重建损坏的 StackMapTable 失败，保留原始字节交由后续流程处理: " + className + " (" + reason + ")",
                    failure);
            return original;
        }
    }

    private static byte @Nullable [] lookupClassBytes(String internalName) {
        String resourcePath = internalName + ".class";
        byte[] fromContext = ClassHierarchyResolver.readClassBytesFromLoader(
                Thread.currentThread().getContextClassLoader(), resourcePath);
        if (fromContext != null) {
            return fromContext;
        }
        return ClassHierarchyResolver.readClassBytesFromLoader(ObfClasses.class.getClassLoader(), resourcePath);
    }

    private record PoolScan(
            boolean hasInvalidNameAndType,
            boolean mayRewriteMemberArguments,
            boolean mayRewriteNameComparisons
    ) {
    }

    private static PoolScan scanConstantPool(ClassReader reader, boolean checkMembers, boolean checkReflection) {
        char[] buffer = new char[reader.getMaxStringLength()];
        boolean hasInvalidNameAndType = false;
        boolean hasMemberArgumentTarget = false;
        boolean hasReflectiveGetName = false;
        boolean hasFindVirtual = false;
        boolean hasHandleInvoke = false;
        boolean hasEqualityCall = false;

        int itemCount = reader.getItemCount();
        for (int i = 1; i < itemCount; i++) {
            int offset = reader.getItem(i);
            if (offset == 0) {
                continue;
            }
            int tag = reader.readByte(offset - 1);
            if (tag == 12) {
                if (!checkMembers || hasInvalidNameAndType) {
                    continue;
                }
                String descriptor = reader.readUTF8(offset + 2, buffer);
                if (invalid(reader.readUTF8(offset, buffer), descriptor.startsWith("("))) {
                    hasInvalidNameAndType = true;
                }
            } else if ((tag == 10 || tag == 11) && checkReflection) {
                int classOffset = reader.getItem(reader.readUnsignedShort(offset));
                int natOffset = reader.getItem(reader.readUnsignedShort(offset + 2));
                if (classOffset == 0 || natOffset == 0) {
                    continue;
                }
                if (reader.readByte(classOffset - 1) != 7 || reader.readByte(natOffset - 1) != 12) {
                    continue;
                }
                String owner = reader.readUTF8(classOffset, buffer);
                switch (owner) {
                    case "java/lang/Class", "java/lang/invoke/MethodHandles$Lookup", "com/thoughtworks/xstream/XStream" -> {
                        if (tag != 10) {
                            break;
                        }
                        String name = reader.readUTF8(natOffset, buffer);
                        String desc = reader.readUTF8(natOffset + 2, buffer);
                        if (!hasMemberArgumentTarget && MemberArguments.isTarget(owner, name, desc)) {
                            hasMemberArgumentTarget = true;
                        }
                        if (!hasFindVirtual && ObfMemberNameComparisons.isFindVirtual(owner, name, desc)) {
                            hasFindVirtual = true;
                        }
                    }
                    case "java/lang/reflect/Method", "java/lang/reflect/Field", "java/lang/reflect/Member" -> {
                        if (hasReflectiveGetName) {
                            break;
                        }
                        String name = reader.readUTF8(natOffset, buffer);
                        String desc = reader.readUTF8(natOffset + 2, buffer);
                        if (ObfMemberNameComparisons.isReflectiveGetName(owner, name, desc)) {
                            hasReflectiveGetName = true;
                        }
                    }
                    case "java/lang/invoke/MethodHandle" -> {
                        if (tag != 10 || hasHandleInvoke) {
                            break;
                        }
                        String name = reader.readUTF8(natOffset, buffer);
                        String desc = reader.readUTF8(natOffset + 2, buffer);
                        if (ObfMemberNameComparisons.isHandleInvoke(owner, name, desc)) {
                            hasHandleInvoke = true;
                        }
                    }
                    case "java/lang/String", "java/util/Objects", "kotlin/jvm/internal/Intrinsics" -> {
                        if (tag != 10 || hasEqualityCall) {
                            break;
                        }
                        String name = reader.readUTF8(natOffset, buffer);
                        String desc = reader.readUTF8(natOffset + 2, buffer);
                        if (ObfMemberNameComparisons.isEqualityCall(owner, name, desc)) {
                            hasEqualityCall = true;
                        }
                    }
                    default -> {
                    }
                }
            }
        }
        boolean mayRewriteNameComparisons = checkReflection
                && hasEqualityCall
                && (hasReflectiveGetName || (hasFindVirtual && hasHandleInvoke));
        return new PoolScan(hasInvalidNameAndType, hasMemberArgumentTarget, mayRewriteNameComparisons);
    }

    private record ReadNodeResult(
            ClassNode node,
            boolean namesChanged
    ) {
    }

    private static ReadNodeResult readClassNode(ClassReader reader, String className, boolean normalizeMembers) {
        try {
            return acceptClassNode(reader, normalizeMembers, 0);
        } catch (IndexOutOfBoundsException ex) {
            LOG.log(System.Logger.Level.WARNING,
                    "类文件调试属性偏移越界，已改用 SKIP_DEBUG 重新解析: " + className + " (" + ex.getMessage() + ")");
            return acceptClassNode(reader, normalizeMembers, ClassReader.SKIP_DEBUG);
        }
    }

    private static ReadNodeResult acceptClassNode(ClassReader reader, boolean normalizeMembers, int parsingOptions) {
        var node = new ClassNode();
        if (!normalizeMembers) {
            reader.accept(node, parsingOptions);
            return new ReadNodeResult(node, false);
        }
        var names = new Names();
        reader.accept(new ClassRemapper(node, names) {

            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                var field = super.visitField(access, name, descriptor, signature, value);
                if (invalid(name, false)) {
                    var marker = field.visitAnnotation(ORIGINAL_FIELD, false);
                    marker.visit("value", name);
                    marker.visitEnd();
                }
                return field;
            }

        }, parsingOptions);
        return new ReadNodeResult(node, names.changed);
    }

    private static ClassWriter createFrameRepairWriter(int majorVersion, Function<String, byte @Nullable []> lookup) {
        if (majorVersion < Opcodes.V1_6) {
            return new ClassWriter(0);
        }
        Map<String, ClassHierarchyResolver.@Nullable ClassHeader> cache = new HashMap<>();
        return new ClassWriter(ClassWriter.COMPUTE_FRAMES) {

            @Override
            protected String getCommonSuperClass(String left, String right) {
                return ClassHierarchyResolver.resolveCommonSuperClass(left, right, lookup, cache);
            }

        };
    }

    private static boolean needsMemberNormalization(ClassReader reader, String className) {
        var probe = new MemberProbe();
        // SKIP_FRAMES 仍会完整解析字段、方法体、参数名、LocalVariableTable 与全部注解，同时避免分配 ClassNode 树。
        try {
            reader.accept(probe, ClassReader.SKIP_FRAMES);
            return probe.needsChange;
        } catch (IndexOutOfBoundsException ex) {
            LOG.log(System.Logger.Level.WARNING,
                    "探测类成员规范化需求时调试属性偏移越界，已改用 SKIP_DEBUG 重新扫描: "
                            + className + " (" + ex.getMessage() + ")");
            var retry = new MemberProbe();
            reader.accept(retry, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
            return retry.needsChange;
        }
    }

    private static final class MemberProbe extends ClassVisitor {

        boolean needsChange;

        private final AnnotationVisitor annotationProbe = new AnnotationVisitor(Opcodes.ASM9) {

            @Override
            public void visit(@Nullable String name, Object value) {
                if (name != null && invalid(name, true)) {
                    needsChange = true;
                }
            }

            @Override
            public void visitEnum(@Nullable String name, String descriptor, String value) {
                if (name != null && invalid(name, true)) {
                    needsChange = true;
                }
            }

            @Override
            public @Nullable AnnotationVisitor visitAnnotation(@Nullable String name, String descriptor) {
                if (name != null && invalid(name, true)) {
                    needsChange = true;
                }
                return needsChange ? null : this;
            }

            @Override
            public @Nullable AnnotationVisitor visitArray(@Nullable String name) {
                if (name != null && invalid(name, true)) {
                    needsChange = true;
                }
                return needsChange ? null : this;
            }

        };

        private final RecordComponentVisitor recordProbe = new RecordComponentVisitor(Opcodes.ASM9) {

            @Override
            public @Nullable AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

            @Override
            public @Nullable AnnotationVisitor visitTypeAnnotation(int typeRef, @Nullable TypePath typePath, String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

        };

        private final FieldVisitor fieldProbe = new FieldVisitor(Opcodes.ASM9) {

            @Override
            public @Nullable AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

            @Override
            public @Nullable AnnotationVisitor visitTypeAnnotation(int typeRef, @Nullable TypePath typePath, String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

        };

        private final MethodVisitor methodProbe = new MethodVisitor(Opcodes.ASM9) {

            @Override
            public void visitParameter(@Nullable String name, int access) {
                if (name != null && invalid(name, false)) {
                    needsChange = true;
                }
            }

            @Override
            public void visitLocalVariable(String name, String descriptor, @Nullable String signature, Label start, Label end, int index) {
                if (invalid(name, false)) {
                    needsChange = true;
                }
            }

            @Override
            public @Nullable AnnotationVisitor visitAnnotationDefault() {
                return needsChange ? null : annotationProbe;
            }

            @Override
            public @Nullable AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

            @Override
            public @Nullable AnnotationVisitor visitTypeAnnotation(int typeRef, @Nullable TypePath typePath, String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

            @Override
            public @Nullable AnnotationVisitor visitParameterAnnotation(int parameter, String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

            @Override
            public @Nullable AnnotationVisitor visitInsnAnnotation(int typeRef, @Nullable TypePath typePath, String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

            @Override
            public @Nullable AnnotationVisitor visitTryCatchAnnotation(int typeRef, @Nullable TypePath typePath, String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

            @Override
            public @Nullable AnnotationVisitor visitLocalVariableAnnotation(int typeRef, @Nullable TypePath typePath, Label[] start, Label[] end,
                                                                            int[] index, String descriptor, boolean visible) {
                return needsChange ? null : annotationProbe;
            }

        };

        MemberProbe() {
            super(Opcodes.ASM9);
        }

        @Override
        public void visitOuterClass(String owner, @Nullable String name, @Nullable String descriptor) {
            if (name != null && invalid(name, true)) {
                needsChange = true;
            }
        }

        @Override
        public @Nullable AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return needsChange ? null : annotationProbe;
        }

        @Override
        public @Nullable AnnotationVisitor visitTypeAnnotation(int typeRef, @Nullable TypePath typePath, String descriptor, boolean visible) {
            return needsChange ? null : annotationProbe;
        }

        @Override
        public @Nullable RecordComponentVisitor visitRecordComponent(String name, String descriptor, @Nullable String signature) {
            if (invalid(name, false)) {
                needsChange = true;
                return null;
            }
            return needsChange ? null : recordProbe;
        }

        @Override
        public @Nullable FieldVisitor visitField(int access, String name, String descriptor, @Nullable String signature, @Nullable Object value) {
            if (invalid(name, false)) {
                needsChange = true;
                return null;
            }
            return needsChange ? null : fieldProbe;
        }

        @Override
        public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor, @Nullable String signature,
                                                   String @Nullable [] exceptions) {
            if (invalid(name, true)) {
                needsChange = true;
                return null;
            }
            return needsChange ? null : methodProbe;
        }

    }

    private static final class Names extends Remapper {

        boolean changed;

        Names() {
            super(Opcodes.ASM9);
        }

        private String apply(String name, boolean method) {
            String fixed = memberName(name, method);
            changed |= !fixed.equals(name);
            return fixed;
        }

        @Override
        public String mapMethodName(String owner, String name, String desc) {
            return apply(name, true);
        }

        @Override
        public String mapFieldName(String owner, String name, String desc) {
            return apply(name, false);
        }

        @Override
        public String mapInvokeDynamicMethodName(String name, String desc, Handle bootstrap, Object... arguments) {
            return apply(name, true);
        }

        @Override
        public String mapRecordComponentName(String owner, String name, String desc) {
            return apply(name, false);
        }

        @Override
        public @Nullable String mapAnnotationAttributeName(String descriptor, @Nullable String name) {
            return name == null ? null : apply(name, true);
        }

    }

}
