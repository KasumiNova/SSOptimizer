package github.kasuminova.ssoptimizer.bootstrap;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

class AsmCommonSuperClassResolverTest {

    @Test
    void resolvesHierarchyWithoutLoadingClasses() {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("test/IfaceRoot", stubInterface("test/IfaceRoot"));
        classes.put("test/IfaceSub", stubInterface("test/IfaceSub", "test/IfaceRoot"));
        classes.put("test/IfaceOther", stubInterface("test/IfaceOther"));
        classes.put("test/Base", stubClass("test/Base", "java/lang/Object", "test/IfaceSub"));
        classes.put("test/ChildA", stubClass("test/ChildA", "test/Base"));
        classes.put("test/ChildB", stubClass("test/ChildB", "test/Base"));
        classes.put("test/Unrelated", stubClass("test/Unrelated", "java/lang/Object", "test/IfaceRoot"));

        final ClassLoader noLoadClassLoader = new ClassLoader(null) {

            @Override
            public Class<?> loadClass(final String name) {
                return fail("解析公共父类不应触发 loadClass: " + name);
            }

            @Override
            protected Class<?> loadClass(final String name, final boolean resolve) {
                return fail("解析公共父类不应触发 loadClass: " + name);
            }

            @Override
            protected Class<?> findClass(final String name) {
                return fail("解析公共父类不应触发 findClass: " + name);
            }

            @Override
            public @Nullable InputStream getResourceAsStream(final String name) {
                if (name.endsWith(".class")) {
                    final String internal = name.substring(0, name.length() - 6);
                    final byte[] bytes = classes.get(internal);
                    if (bytes != null) {
                        return new ByteArrayInputStream(bytes);
                    }
                }
                return null;
            }

        };

        assertEquals("test/Base", AsmCommonSuperClassResolver.resolve("test/ChildA", "test/ChildB", noLoadClassLoader));
        assertEquals("test/Base", AsmCommonSuperClassResolver.resolve("test/ChildA", "test/Base", noLoadClassLoader));
        assertEquals("test/IfaceRoot", AsmCommonSuperClassResolver.resolve("test/IfaceRoot", "test/ChildA", noLoadClassLoader));
        assertEquals("test/IfaceRoot", AsmCommonSuperClassResolver.resolve("test/ChildA", "test/IfaceRoot", noLoadClassLoader));
        assertEquals("test/IfaceRoot", AsmCommonSuperClassResolver.resolve("test/IfaceSub", "test/IfaceRoot", noLoadClassLoader));
        assertEquals("java/lang/Object", AsmCommonSuperClassResolver.resolve("test/IfaceSub", "test/IfaceOther", noLoadClassLoader));
        assertEquals("java/lang/Object", AsmCommonSuperClassResolver.resolve("test/ChildA", "test/Unrelated", noLoadClassLoader));
        assertEquals("[Ltest/Base;", AsmCommonSuperClassResolver.resolve("[Ltest/ChildA;", "[Ltest/ChildB;", noLoadClassLoader));
        assertEquals("java/lang/Object", AsmCommonSuperClassResolver.resolve("[I", "[Ltest/ChildA;", noLoadClassLoader));
        assertEquals("java/lang/Object", AsmCommonSuperClassResolver.resolve("test/ChildA", "test/Missing", noLoadClassLoader));
        assertEquals("java/lang/Number", AsmCommonSuperClassResolver.resolve("java/lang/Integer", "java/lang/Double", noLoadClassLoader));
    }

    private static byte[] stubClass(final String name, final String superName, final String... interfaces) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, superName, interfaces);
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] stubInterface(final String name, final String... interfaces) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                name, null, "java/lang/Object", interfaces);
        cw.visitEnd();
        return cw.toByteArray();
    }

}
