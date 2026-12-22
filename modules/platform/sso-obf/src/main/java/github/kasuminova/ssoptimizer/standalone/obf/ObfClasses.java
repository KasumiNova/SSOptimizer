package github.kasuminova.ssoptimizer.standalone.obf;

import github.kasuminova.ssoptimizer.util.digest.Digests;
import java.util.Set;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import org.objectweb.asm.tree.*;

/** 为 JDK 25 规范化原始类字节码，并为 obf 运行期反射调用补充名称翻译。 */
public final class ObfClasses {
    static final String ORIGINAL_FIELD = "Lgithub/kasuminova/ssoptimizer/standalone/obf/OriginalField;";
    private static final Set<String> REFLECTION_OWNERS = Set.of(
            "java/lang/Class",
            "java/lang/invoke/MethodHandles$Lookup",
            "java/lang/invoke/MethodHandle",
            "java/lang/reflect/Method",
            "java/lang/reflect/Field",
            "java/lang/reflect/Member",
            "com/thoughtworks/xstream/XStream"
    );

    private ObfClasses() {}

    /** 返回 JVM 可表达的字段或方法名。合法名原样返回，两个初始化方法名只在方法位置保留。 */
    public static String memberName(String name, boolean method) {
        if (!invalid(name, method)) return name;
        return "$sso$" + Digests.sha256Hex(name);
    }

    static boolean invalid(String name, boolean method) {
        if (method && (name.equals("<init>") || name.equals("<clinit>"))) return false;
        if (name.isEmpty()) return true;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '.' || c == ';' || c == '[' || c == '/' || method && (c == '<' || c == '>')) return true;
        }
        return false;
    }

    /** 规范化类内成员、对外成员引用、调试名及运行期反射调用。无改动时返回原数组引用。 */
    public static byte[] normalize(byte[] input) {
        return normalize(input, null, true, true);
    }

    /** 仅规范化类内非法成员、对外成员引用和调试名，不改写反射调用；用于已签名归档条目的合规检查。 */
    public static byte[] normalizeMembersOnly(String expected, byte[] input) {
        try {
            return normalize(input, expected, true, false);
        } catch (SecurityException | java.io.UncheckedIOException | IllegalArgumentException failure) {
            throw failure;
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("无法解析类 " + expected, malformed);
        }
    }

    /** 仅改写运行期反射调用与成员名比对，不改写非法成员声明；用于动态编译类。 */
    public static byte[] rewriteReflection(String expected, byte[] input) {
        try {
            return normalize(input, expected, false, true);
        } catch (SecurityException | java.io.UncheckedIOException | IllegalArgumentException failure) {
            throw failure;
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("无法解析类 " + expected, malformed);
        }
    }

    /** 按需读取游戏声明并绑定运行期反射查询表，可在同一定义域内跨线程复用。 */
    public static EntryNormalizer entriesFor(java.util.List<java.nio.file.Path> originalGameJars) {
        var members = new GameMembers(originalGameJars);
        ObfReflectionNames.bind(members);
        return (name, bytes) -> {
            try {
                return normalize(bytes, name, true, true);
            } catch (SecurityException | java.io.UncheckedIOException | IllegalArgumentException failure) {
                throw failure;
            } catch (RuntimeException malformed) {
                throw new IllegalArgumentException("无法解析类 " + name, malformed);
            }
        };
    }

    @FunctionalInterface
    public interface EntryNormalizer {
        /** 按请求的 JVM 内部类名规范化字节码。无改动时返回原数组，损坏时抛出格式异常。 */
        byte[] apply(String internalName, byte[] bytes);
    }

    public static java.util.function.UnaryOperator<byte[]> forGameJars(java.util.List<java.nio.file.Path> originalGameJars) throws java.io.IOException {
        var entries = entriesFor(originalGameJars);
        return bytes -> entries.apply(null, bytes);
    }

    static byte[] normalize(byte[] input, String expected, GameMembers members) {
        if (members != null) {
            ObfReflectionNames.bind(members);
        }
        return normalize(input, expected, true, true);
    }

    static byte[] normalize(byte[] input, String expected, boolean normalizeMembers, boolean rewriteReflection) {
        var reader = new ClassReader(input);
        if (expected != null && !expected.equals(reader.getClassName())) {
            throw new IllegalArgumentException("类名与条目不匹配 " + reader.getClassName());
        }
        boolean mayRewriteReflection = rewriteReflection && referencesReflection(reader);
        if (!normalizeMembers && !mayRewriteReflection) {
            return input;
        }
        var node = new ClassNode();
        boolean changed = false;
        if (normalizeMembers) {
            var names = new Names();
            reader.accept(new ClassRemapper(node, names) {
                @Override public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                    var field = super.visitField(access, name, descriptor, signature, value);
                    if (invalid(name, false)) {
                        var marker = field.visitAnnotation(ORIGINAL_FIELD, false);
                        marker.visit("value", name);
                        marker.visitEnd();
                    }
                    return field;
                }
            }, 0);
            changed = names.changed || staleConstants(reader);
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
        } else {
            reader.accept(node, 0);
        }
        if (mayRewriteReflection) {
            // 先完成成员名比对重写，再包装 Lookup.findVirtual，避免影响 getNameHandle 的调用点识别。
            changed |= ObfMemberNameComparisons.rewrite(node);
            for (var method : node.methods) {
                changed |= MemberArguments.rewrite(node.name, method);
            }
        }
        if (!changed) return input;
        var writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean referencesReflection(ClassReader reader) {
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int offset = reader.getItem(i);
            if (offset == 0 || reader.readByte(offset - 1) != 7) continue;
            if (REFLECTION_OWNERS.contains(reader.readUTF8(offset, buffer))) return true;
        }
        return false;
    }

    private static boolean staleConstants(ClassReader reader) {
        char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); i++) {
            int offset = reader.getItem(i);
            if (offset == 0 || reader.readByte(offset - 1) != 12) continue;
            String descriptor = reader.readUTF8(offset + 2, buffer);
            if (invalid(reader.readUTF8(offset, buffer), descriptor.startsWith("("))) return true;
        }
        return false;
    }

    private static final class Names extends Remapper {
        boolean changed;
        Names() { super(Opcodes.ASM9); }
        private String apply(String name, boolean method) {
            String fixed = memberName(name, method);
            changed |= !fixed.equals(name);
            return fixed;
        }
        @Override public String mapMethodName(String owner, String name, String desc) { return apply(name, true); }
        @Override public String mapFieldName(String owner, String name, String desc) { return apply(name, false); }
        @Override public String mapInvokeDynamicMethodName(String name, String desc, Handle bootstrap, Object... arguments) { return apply(name, true); }
        @Override public String mapRecordComponentName(String owner, String name, String desc) { return apply(name, false); }
        @Override public String mapAnnotationAttributeName(String descriptor, String name) { return name == null ? null : apply(name, true); }
    }
}
