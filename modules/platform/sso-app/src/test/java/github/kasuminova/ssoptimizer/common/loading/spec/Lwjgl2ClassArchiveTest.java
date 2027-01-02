package github.kasuminova.ssoptimizer.common.loading.spec;

import org.codehaus.janino.ClassLoaderIClassLoader;
import org.codehaus.janino.IClass;
import org.codehaus.janino.JavaSourceClassLoader;
import org.codehaus.janino.JavaSourceIClassLoader;
import org.codehaus.janino.util.resource.MapResourceFinder;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.util.vector.Vector2f;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Lwjgl2ClassArchiveTest {

    private static final int GL_ONE_MINUS_CONSTANT_ALPHA = 0x8004;

    @TempDir
    Path tempDir;

    public static final class VectorInteropBridge {

        private VectorInteropBridge() {
        }

        public static Vector2f identity(final Vector2f input) {
            return input;
        }

    }

    @Test
    void compilesMissingLwjgl2ConstantAndAvoidsLwjgl3OverloadAmbiguity() throws Exception {
        final Path lwjgl2Jar = tempDir.resolve("lwjgl.jar");
        writeJar(lwjgl2Jar, Map.of(
                "org/lwjgl/opengl/GL11.class", buildSyntheticLwjgl2Gl11(GL_ONE_MINUS_CONSTANT_ALPHA)
        ));

        final Lwjgl2ClassArchive archive = new Lwjgl2ClassArchive(List.of(lwjgl2Jar));
        final String source = """
                package testscript;
                import org.lwjgl.opengl.GL11;
                public class ConstantAndOverloadScript {
                    public static int blendConstant() {
                        return GL11.GL_ONE_MINUS_CONSTANT_ALPHA;
                    }
                    public static void invokeSingleBufferOverload() {
                        GL11.glGetFloat(0, null);
                    }
                }
                """;

        final byte[] bytecode = compileBytecode(archive, "testscript.ConstantAndOverloadScript", source);
        final ClassNode classNode = parseClass(bytecode);

        final MethodNode blendMethod = findMethod(classNode, "blendConstant");
        assertNotNull(blendMethod);
        boolean foundInlinedConstant = false;
        boolean foundFieldRead = false;
        for (AbstractInsnNode insn : blendMethod.instructions) {
            if (insn instanceof LdcInsnNode ldc && Integer.valueOf(GL_ONE_MINUS_CONSTANT_ALPHA).equals(ldc.cst)) {
                foundInlinedConstant = true;
            }
            if (insn instanceof FieldInsnNode) {
                foundFieldRead = true;
            }
        }
        assertTrue(foundInlinedConstant, "LWJGL 2 常量必须在编译期直接内联为数值");
        assertFalse(foundFieldRead, "编译后的字节码不得再读取 GL11 常量字段");

        final MethodNode overloadMethod = findMethod(classNode, "invokeSingleBufferOverload");
        assertNotNull(overloadMethod);
        boolean invokedFloatBufferOverload = false;
        for (AbstractInsnNode insn : overloadMethod.instructions) {
            if (insn instanceof MethodInsnNode call
                    && call.owner.equals("org/lwjgl/opengl/GL11")
                    && call.name.equals("glGetFloat")
                    && call.desc.equals("(ILjava/nio/FloatBuffer;)V")) {
                invokedFloatBufferOverload = true;
            }
        }
        assertTrue(invokedFloatBufferOverload, "必须按 LWJGL 2 的唯一 FloatBuffer 重载完成消歧");
    }

    @Test
    void sharesIClassIdentityBetweenClassFileAndReflectionReferences() throws Exception {
        final Path lwjglUtilJar = tempDir.resolve("lwjgl_util.jar");
        writeJar(lwjglUtilJar, Map.of(
                "org/lwjgl/util/vector/Vector2f.class", buildSyntheticVector2f()
        ));

        final Lwjgl2ClassArchive archive = new Lwjgl2ClassArchive(List.of(lwjglUtilJar));
        final ArchiveBackedIClassLoader iClassLoader = new ArchiveBackedIClassLoader(
                Lwjgl2ClassArchiveTest.class.getClassLoader(),
                archive
        );

        final IClass directVector = iClassLoader.loadIClass("Lorg/lwjgl/util/vector/Vector2f;");
        final IClass bridgeClass = iClassLoader.loadIClass(
                "Lgithub/kasuminova/ssoptimizer/common/loading/spec/Lwjgl2ClassArchiveTest$VectorInteropBridge;");
        assertNotNull(directVector);
        assertNotNull(bridgeClass);
        final IClass.IMethod identity = bridgeClass.findIMethod("identity", new IClass[] {directVector});
        assertNotNull(identity, "ReflectionIClass 与 ClassFileIClass 必须解析到同一个 Vector2f IClass");
        assertSame(directVector, identity.getReturnType());

        final String source = """
                package testscript;
                import github.kasuminova.ssoptimizer.common.loading.spec.Lwjgl2ClassArchiveTest;
                import org.lwjgl.util.vector.Vector2f;
                public class VectorInteropScript {
                    public static float roundTrip(float x, float y) {
                        Vector2f v = new Vector2f(x, y);
                        Vector2f out = Lwjgl2ClassArchiveTest.VectorInteropBridge.identity(v);
                        return out.x + out.y;
                    }
                }
                """;
        final byte[] bytecode = compileBytecode(archive, "testscript.VectorInteropScript", source);
        final ClassNode classNode = parseClass(bytecode);
        final MethodNode roundTrip = findMethod(classNode, "roundTrip");
        assertNotNull(roundTrip);
        boolean foundBridgeCall = false;
        for (AbstractInsnNode insn : roundTrip.instructions) {
            if (insn instanceof MethodInsnNode call
                    && call.name.equals("identity")
                    && call.desc.equals("(Lorg/lwjgl/util/vector/Vector2f;)Lorg/lwjgl/util/vector/Vector2f;")) {
                foundBridgeCall = true;
            }
        }
        assertTrue(foundBridgeCall);
    }

    @Test
    void firstJarTakesPrecedenceAndMissingClassesFallThroughToRuntime() throws Exception {
        final Path firstJar = tempDir.resolve("lwjgl.jar");
        final Path secondJar = tempDir.resolve("lwjgl_util.jar");
        writeJar(firstJar, Map.of("org/lwjgl/opengl/GL11.class", buildSyntheticLwjgl2Gl11(0x8004)));
        writeJar(secondJar, Map.of("org/lwjgl/opengl/GL11.class", buildSyntheticLwjgl2Gl11(0x9999)));

        final Lwjgl2ClassArchive archive = new Lwjgl2ClassArchive(List.of(firstJar, secondJar));
        final ArchiveBackedIClassLoader iClassLoader = new ArchiveBackedIClassLoader(
                Lwjgl2ClassArchiveTest.class.getClassLoader(),
                archive
        );

        final IClass gl11 = iClassLoader.loadIClass("Lorg/lwjgl/opengl/GL11;");
        assertNotNull(gl11);
        assertEquals(0x8004, gl11.getDeclaredIField("GL_ONE_MINUS_CONSTANT_ALPHA").getConstantValue());

        assertNull(archive.findIClass(iClassLoader, "Lorg/lwjgl/opengl/GL46;"));
        assertNotNull(iClassLoader.loadIClass("Lorg/lwjgl/opengl/GL46;"));
    }

    @Test
    void unwrapsAllPrimitiveAndStringConstantTypesFromClassFile() throws Exception {
        final Path lwjgl2Jar = tempDir.resolve("lwjgl.jar");
        writeJar(lwjgl2Jar, Map.of(
                "org/lwjgl/opengl/ConstantTypesFixture.class", buildSyntheticConstantTypesFixture()
        ));

        final Lwjgl2ClassArchive archive = new Lwjgl2ClassArchive(List.of(lwjgl2Jar));
        final ArchiveBackedIClassLoader iClassLoader = new ArchiveBackedIClassLoader(
                Lwjgl2ClassArchiveTest.class.getClassLoader(),
                archive
        );

        final IClass fixture = iClassLoader.loadIClass("Lorg/lwjgl/opengl/ConstantTypesFixture;");
        assertNotNull(fixture);
        assertEquals(Boolean.TRUE, fixture.getDeclaredIField("FLAG").getConstantValue());
        assertEquals((byte) 7, fixture.getDeclaredIField("BYTE_VAL").getConstantValue());
        assertEquals((short) 300, fixture.getDeclaredIField("SHORT_VAL").getConstantValue());
        assertEquals('Z', fixture.getDeclaredIField("CHAR_VAL").getConstantValue());
        assertEquals(1.5f, fixture.getDeclaredIField("FLOAT_VAL").getConstantValue());
        assertEquals(99L, fixture.getDeclaredIField("LONG_VAL").getConstantValue());
        assertEquals(2.5d, fixture.getDeclaredIField("DOUBLE_VAL").getConstantValue());
        assertEquals("lwjgl2", fixture.getDeclaredIField("STR_VAL").getConstantValue());

        final String source = """
                package testscript;
                import org.lwjgl.opengl.ConstantTypesFixture;
                public class AllConstantsScript {
                    public static String summary() {
                        boolean f = ConstantTypesFixture.FLAG;
                        byte b = ConstantTypesFixture.BYTE_VAL;
                        short s = ConstantTypesFixture.SHORT_VAL;
                        char c = ConstantTypesFixture.CHAR_VAL;
                        float fl = ConstantTypesFixture.FLOAT_VAL;
                        long l = ConstantTypesFixture.LONG_VAL;
                        double d = ConstantTypesFixture.DOUBLE_VAL;
                        return ConstantTypesFixture.STR_VAL + f + b + s + c + fl + l + d;
                    }
                }
                """;
        final byte[] bytecode = compileBytecode(archive, "testscript.AllConstantsScript", source);
        assertNotNull(findMethod(parseClass(bytecode), "summary"));
    }

    private static byte[] compileBytecode(final Lwjgl2ClassArchive archive,
                                          final String className,
                                          final String source)
            throws ClassNotFoundException {
        final MapResourceFinder finder = new MapResourceFinder(Map.of(
                className.replace('.', '/') + ".java",
                source.getBytes(StandardCharsets.UTF_8)
        ));
        final ClassLoader parent = Lwjgl2ClassArchiveTest.class.getClassLoader();
        final ArchiveBackedIClassLoader iClassLoader = new ArchiveBackedIClassLoader(parent, archive);
        final ExposingJavaSourceClassLoader loader = new ExposingJavaSourceClassLoader(parent, finder, iClassLoader);
        final Map<String, byte[]> generated = loader.compile(className);
        final byte[] bytecode = generated.get(className);
        assertNotNull(bytecode);
        return bytecode;
    }

    private static ClassNode parseClass(final byte[] bytecode) {
        final ClassNode node = new ClassNode();
        new ClassReader(bytecode).accept(node, 0);
        return node;
    }

    private static @Nullable MethodNode findMethod(final ClassNode classNode, final String name) {
        for (final MethodNode method : classNode.methods) {
            if (name.equals(method.name)) {
                return method;
            }
        }
        return null;
    }

    private static void writeJar(final Path path, final Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (final Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
    }

    private static byte[] buildSyntheticLwjgl2Gl11(final int blendConstantValue) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_5, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
                "org/lwjgl/opengl/GL11", null, "java/lang/Object", null);
        cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL,
                "GL_ONE_MINUS_CONSTANT_ALPHA", "I", null, blendConstantValue).visitEnd();
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                "glGetFloat", "(ILjava/nio/FloatBuffer;)V", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 2);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] buildSyntheticVector2f() {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_5, Opcodes.ACC_PUBLIC,
                "org/lwjgl/util/vector/Vector2f", null, "java/lang/Object", null);
        cw.visitField(Opcodes.ACC_PUBLIC, "x", "F", null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PUBLIC, "y", "F", null, null).visitEnd();
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "(FF)V", null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(1, 3);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] buildSyntheticConstantTypesFixture() {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_5, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL,
                "org/lwjgl/opengl/ConstantTypesFixture", null, "java/lang/Object", null);
        final int mods = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL;
        cw.visitField(mods, "FLAG", "Z", null, 1).visitEnd();
        cw.visitField(mods, "BYTE_VAL", "B", null, 7).visitEnd();
        cw.visitField(mods, "SHORT_VAL", "S", null, 300).visitEnd();
        cw.visitField(mods, "CHAR_VAL", "C", null, (int) 'Z').visitEnd();
        cw.visitField(mods, "FLOAT_VAL", "F", null, 1.5f).visitEnd();
        cw.visitField(mods, "LONG_VAL", "J", null, 99L).visitEnd();
        cw.visitField(mods, "DOUBLE_VAL", "D", null, 2.5d).visitEnd();
        cw.visitField(mods, "STR_VAL", "Ljava/lang/String;", null, "lwjgl2").visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static final class ExposingJavaSourceClassLoader extends JavaSourceClassLoader {

        private ExposingJavaSourceClassLoader(final ClassLoader parent,
                                              final MapResourceFinder finder,
                                              final ClassLoaderIClassLoader iClassLoader) {
            super(parent, new JavaSourceIClassLoader(finder, "UTF-8", iClassLoader));
        }

        private Map<String, byte[]> compile(final String className) throws ClassNotFoundException {
            return super.generateBytecodes(className);
        }

    }

    private static final class ArchiveBackedIClassLoader extends ClassLoaderIClassLoader {

        private final Lwjgl2ClassArchive archive;

        private ArchiveBackedIClassLoader(final ClassLoader parent, final Lwjgl2ClassArchive archive) {
            super(parent);
            this.archive = archive;
        }

        @Override
        protected IClass findIClass(final String type) throws ClassNotFoundException {
            if (archive != null) {
                final IClass resolved = archive.findIClass(this, type);
                if (resolved != null) {
                    this.defineIClass(resolved);
                    return resolved;
                }
            }
            return super.findIClass(type);
        }

    }

}
