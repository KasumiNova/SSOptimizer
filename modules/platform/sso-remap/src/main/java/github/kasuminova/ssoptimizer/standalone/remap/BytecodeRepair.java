package github.kasuminova.ssoptimizer.standalone.remap;

import github.kasuminova.ssoptimizer.util.jvm.JvmMemberNames;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.JSRInlinerAdapter;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.ClassNode;

import java.util.HashSet;
import java.util.Set;

final class BytecodeRepair {

    private static final System.Logger LOG = System.getLogger(BytecodeRepair.class.getName());

    private static final MethodVisitor NOOP_METHOD_VISITOR  = new MethodVisitor(Opcodes.ASM9) {
                                                            };
    private static final ClassVisitor  FRAME_VERIFY_VISITOR = new ClassVisitor(Opcodes.ASM9) {

                                                                @Override
                                                                public MethodVisitor visitMethod(final int access, final String name,
                                                                                                 final String descriptor,
                                                                                                 final @Nullable String signature,
                                                                                                 final String @Nullable [] exceptions) {
                                                                    return NOOP_METHOD_VISITOR;
                                                                }

                                                            };
    private static final Set<String>   MOD_LOOKUP_OWNERS    = Set.of(
            "java/lang/Class",
            "java/lang/ClassLoader",
            "java/net/URLClassLoader",
            "java/security/SecureClassLoader",
            "java/lang/invoke/MethodHandles$Lookup",
            "java/lang/invoke/MethodHandle",
            "java/lang/reflect/Method",
            "java/lang/reflect/Field",
            "java/lang/reflect/Member",
            "java/lang/String",
            "java/util/Objects",
            "kotlin/jvm/internal/Intrinsics"
    );

    private BytecodeRepair() {
    }

    static String memberName(final String name, final boolean method) {
        return JvmMemberNames.sanitize(name, method);
    }

    static byte[] repairMalformedStackMapTable(final byte[] original, final ClassHierarchy hierarchy, final int release) {
        final ClassReader reader = new ClassReader(original);
        final int majorVersion = reader.readUnsignedShort(6);
        ClassWriter writer = createFrameRepairWriter(majorVersion, hierarchy, release);
        try {
            reader.accept(writer, ClassReader.SKIP_FRAMES);
        } catch (final IndexOutOfBoundsException ex) {
            LOG.log(System.Logger.Level.WARNING,
                    "重建 StackMapTable 时调试属性偏移越界，已改用 SKIP_DEBUG 重新解析: "
                            + reader.getClassName() + " (" + ex.getMessage() + ")");
            writer = createFrameRepairWriter(majorVersion, hierarchy, release);
            reader.accept(writer, ClassReader.SKIP_FRAMES | ClassReader.SKIP_DEBUG);
        }
        final byte[] repaired = writer.toByteArray();
        new ClassReader(repaired).accept(FRAME_VERIFY_VISITOR, ClassReader.EXPAND_FRAMES | ClassReader.SKIP_DEBUG);
        return repaired;
    }

    private static ClassWriter createFrameRepairWriter(final int majorVersion,
                                                       final ClassHierarchy hierarchy,
                                                       final int release) {
        if (majorVersion < Opcodes.V1_6) {
            return new ClassWriter(0);
        }
        return new ClassWriter(ClassWriter.COMPUTE_FRAMES) {

            @Override
            protected String getCommonSuperClass(final String left, final String right) {
                try {
                    return hierarchy.commonType(left, right, release);
                } catch (IllegalArgumentException missing) {
                    LOG.log(System.Logger.Level.WARNING,
                            "重建 StackMapTable 时缺少超类元数据，按 java/lang/Object 处理: " + left + " vs " + right,
                            missing);
                    return "java/lang/Object";
                }
            }

        };
    }

    static byte[] rewrite(final byte[] original, final ClassHierarchy hierarchy, final int release) {
        return rewrite(original, hierarchy, release, null);
    }

    static byte[] rewrite(final byte[] original, final ClassHierarchy hierarchy, final int release,
                          final @Nullable MappingProjection mapping) {
        return rewrite(original, hierarchy, release, mapping, false);
    }

    static byte[] rewrite(final byte[] original, final ClassHierarchy hierarchy, final int release,
                          final @Nullable MappingProjection mapping, final boolean preserveFrames) {
        final ClassReader reader = new ClassReader(original);
        final int majorVersion = reader.readUnsignedShort(6);
        // 模组类大多不含非法标识符、旧版 JSR 或需要改写的反射调用，直接原样返回避免重建 ClassNode。
        if (preserveFrames && !modNeedsRewrite(reader, majorVersion, mapping != null)) {
            return original;
        }

        final int parsingOptions = preserveFrames ? ClassReader.EXPAND_FRAMES : ClassReader.SKIP_FRAMES;
        final ClassNode node = readRemappedClassNode(reader, parsingOptions);

        final int inputVersion = node.version & 0xffff;
        if (mapping != null && preserveFrames) {
            ClassNameLiterals.rewrite(node, mapping);
            MemberNameComparisons.rewrite(node);
            ReflectionLookups.rewrite(node);
        } else if (mapping != null) {
            ClassNameCalls.rewrite(node, mapping);
        }

        final Set<String> fields = new HashSet<>();
        node.fields.forEach(field -> {
            if (!fields.add(field.name + ":" + field.desc)) {
                throw new IllegalArgumentException("Sanitized field collision: " + node.name + "." + field.name + field.desc);
            }
        });
        final Set<String> methods = new HashSet<>();
        node.methods.forEach(method -> {
            if (!methods.add(method.name + method.desc)) {
                throw new IllegalArgumentException("Sanitized method collision: " + node.name + "." + method.name + method.desc);
            }
        });

        for (var inner : node.innerClasses) {
            if (inner.innerName == null) {
                continue;
            }
            final int dollar = inner.name.lastIndexOf('$');
            final int slash = inner.name.lastIndexOf('/');
            if (dollar > slash) {
                inner.outerName = inner.name.substring(0, dollar);
                inner.innerName = inner.name.substring(dollar + 1);
            } else {
                inner.innerName = inner.name.substring(slash + 1);
            }
        }

        final boolean keepFrames = preserveFrames && !(inputVersion <= Opcodes.V1_6 && (node.version & 0xffff) > inputVersion);
        final ClassWriter writer = new ClassWriter(keepFrames ? ClassWriter.COMPUTE_MAXS : ClassWriter.COMPUTE_FRAMES) {

            @Override
            protected String getCommonSuperClass(final String left, final String right) {
                return hierarchy.commonType(left, right, release);
            }

        };
        if (inputVersion <= Opcodes.V1_5) {
            node.accept(new ClassVisitor(Opcodes.ASM9, writer) {

                @Override
                public MethodVisitor visitMethod(final int access, final String name, final String descriptor,
                                                 final @Nullable String signature, final String @Nullable [] exceptions) {
                    return new JSRInlinerAdapter(super.visitMethod(access, name, descriptor, signature, exceptions),
                            access, name, descriptor, signature, exceptions);
                }

            });
        } else {
            node.accept(writer);
        }
        return writer.toByteArray();
    }

    private static ClassNode readRemappedClassNode(final ClassReader reader, final int parsingOptions) {
        try {
            return acceptRemappedClassNode(reader, parsingOptions);
        } catch (final IndexOutOfBoundsException ex) {
            if ((parsingOptions & ClassReader.SKIP_DEBUG) != 0) {
                throw ex;
            }
            LOG.log(System.Logger.Level.WARNING,
                    "重写类字节码时调试属性偏移越界，已改用 SKIP_DEBUG 重新解析: "
                            + reader.getClassName() + " (" + ex.getMessage() + ")");
            return acceptRemappedClassNode(reader, parsingOptions | ClassReader.SKIP_DEBUG);
        }
    }

    private static ClassNode acceptRemappedClassNode(final ClassReader reader, final int parsingOptions) {
        final ClassNode node = new ClassNode();
        reader.accept(new ClassRemapper(node, new Remapper(Opcodes.ASM9) {

            @Override
            public String mapMethodName(final String owner, final String name, final String descriptor) {
                return memberName(name, true);
            }

            @Override
            public String mapFieldName(final String owner, final String name, final String descriptor) {
                return memberName(name, false);
            }

        }), parsingOptions);
        return node;
    }

    private static boolean modNeedsRewrite(final ClassReader reader, final int majorVersion, final boolean hasMapping) {
        if (majorVersion <= Opcodes.V1_5) {
            return true;
        }
        final char[] buffer = new char[reader.getMaxStringLength()];
        final int itemCount = reader.getItemCount();
        for (int i = 1; i < itemCount; i++) {
            final int offset = reader.getItem(i);
            if (offset == 0) {
                continue;
            }
            final int tag = reader.readByte(offset - 1);
            if (tag == 12) {
                final String name = reader.readUTF8(offset, buffer);
                final String desc = reader.readUTF8(offset + 2, buffer);
                if (JvmMemberNames.isInvalid(name, desc.startsWith("("))) {
                    return true;
                }
            } else if (hasMapping && tag == 7) {
                final String owner = reader.readUTF8(offset, buffer);
                if (MOD_LOOKUP_OWNERS.contains(owner)) {
                    return true;
                }
            }
        }
        final boolean[] needsFix = {false};
        reader.accept(new ClassVisitor(Opcodes.ASM9) {

            @Override
            public void visitInnerClass(final String name, final @Nullable String outerName, final @Nullable String innerName, final int access) {
                if (innerName == null || needsFix[0]) {
                    return;
                }
                final int dollar = name.lastIndexOf('$');
                final int slash = name.lastIndexOf('/');
                if (dollar > slash) {
                    if (!name.substring(0, dollar).equals(outerName) || !name.substring(dollar + 1).equals(innerName)) {
                        needsFix[0] = true;
                    }
                } else if (!name.substring(slash + 1).equals(innerName)) {
                    needsFix[0] = true;
                }
            }

            @Override
            public @Nullable FieldVisitor visitField(final int access, final String name, final String descriptor,
                                                     final @Nullable String signature, final @Nullable Object value) {
                if (JvmMemberNames.isInvalid(name, false)) {
                    needsFix[0] = true;
                }
                return null;
            }

            @Override
            public @Nullable MethodVisitor visitMethod(final int access, final String name, final String descriptor,
                                                       final @Nullable String signature, final String @Nullable [] exceptions) {
                if (JvmMemberNames.isInvalid(name, true)) {
                    needsFix[0] = true;
                }
                return null;
            }

        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return needsFix[0];
    }

}
