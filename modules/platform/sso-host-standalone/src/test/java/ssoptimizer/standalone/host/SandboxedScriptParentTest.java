package ssoptimizer.standalone.host;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SandboxedScriptParentTest {
    private static final ClassDesc CALLABLE = ClassDesc.of("java.util.concurrent.Callable");
    private static final ClassDesc FILE_CLASS = ClassDesc.of("java.io.File");
    private static final ClassDesc METHOD_CLASS = ClassDesc.of("java.lang.reflect.Method");
    private static final MethodTypeDesc CALL_DESC = MethodTypeDesc.of(ConstantDescs.CD_Object);
    private static final MethodTypeDesc FILE_CTOR_DESC = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String);
    private static final MethodType NO_ARG_CTOR = MethodType.methodType(void.class);

    @TempDir
    Path tempDir;

    @Test
    void enforcesParentSandboxForModJarClassesWhileAllowingSafeClasses() throws Throwable {
        Path modJar = buildTestModJar(tempDir.resolve("sample-mod.jar"));
        SandboxFilterClassLoader sandboxParent = new SandboxFilterClassLoader(SandboxedScriptParentTest.class.getClassLoader());
        try (PreparedSources.SandboxedScriptParent loader = PreparedSources.createSandboxedForTests(
                sandboxParent,
                List.of(modJar),
                (name, bytes) -> bytes,
                null
        )) {
            URL[] publicUrls = loader.getURLs();
            assertEquals(1, publicUrls.length);
            assertEquals("file", publicUrls[0].getProtocol());

            Class<?> safeClass = Class.forName("sample.SafeMod", true, loader);
            assertSame(loader, safeClass.getClassLoader());
            Callable<?> safeInstance = newCallableInstance(safeClass);
            assertEquals("ok", safeInstance.call());

            // 类本身加载时仅做懒解析，不误杀含未执行受限引用的模组类；调用触发解析时立即经父沙盒抛出 SecurityException。
            Class<?> fileUserClass = Class.forName("sample.FileAccessMod", true, loader);
            assertSame(loader, fileUserClass.getClassLoader());
            Callable<?> fileInstance = newCallableInstance(fileUserClass);
            SecurityException fileError = assertThrows(SecurityException.class, fileInstance::call);
            assertTrue(fileError.getMessage().contains("File access and reflection are not allowed"));

            Class<?> reflectUserClass = Class.forName("sample.ReflectAccessMod", true, loader);
            assertSame(loader, reflectUserClass.getClassLoader());
            Callable<?> reflectInstance = newCallableInstance(reflectUserClass);
            SecurityException reflectError = assertThrows(SecurityException.class, reflectInstance::call);
            assertTrue(reflectError.getMessage().contains("java.lang.reflect.Method"));
        }
    }

    @Test
    void appliesNormalizerAndTransformerBeforeDefiningSandboxedModClass() throws Throwable {
        Path modJar = buildTestModJar(tempDir.resolve("normalized-mod.jar"));
        SandboxFilterClassLoader sandboxParent = new SandboxFilterClassLoader(SandboxedScriptParentTest.class.getClassLoader());
        try (PreparedSources.SandboxedScriptParent loader = PreparedSources.createSandboxedForTests(
                sandboxParent,
                List.of(modJar),
                (internalName, bytes) -> "sample/SafeMod".equals(internalName)
                        ? generateCallableClass("sample.SafeMod", "normalized")
                        : bytes,
                (definingLoader, name, manifest, original) -> "sample.SafeMod".equals(name)
                        ? generateCallableClass("sample.SafeMod", "transformed")
                        : original
        )) {
            Class<?> safeClass = Class.forName("sample.SafeMod", true, loader);
            Callable<?> instance = newCallableInstance(safeClass);
            assertEquals("transformed", instance.call());
        }
    }

    @Test
    void rejectsSealingViolationAcrossModJars() throws Throwable {
        Path sealedJar = buildSealedJar(tempDir.resolve("sealed-a.jar"), "sealed.First", true);
        Path conflictingJar = buildSealedJar(tempDir.resolve("sealed-b.jar"), "sealed.Second", false);
        SandboxFilterClassLoader sandboxParent = new SandboxFilterClassLoader(SandboxedScriptParentTest.class.getClassLoader());
        try (PreparedSources.SandboxedScriptParent loader = PreparedSources.createSandboxedForTests(
                sandboxParent,
                List.of(sealedJar, conflictingJar),
                (name, bytes) -> bytes,
                null
        )) {
            Class<?> first = Class.forName("sealed.First", true, loader);
            assertSame(loader, first.getClassLoader());
            SecurityException sealingError = assertThrows(
                    SecurityException.class,
                    () -> Class.forName("sealed.Second", true, loader)
            );
            assertTrue(sealingError.getMessage().contains("sealing violation"));
        }
    }

    private static Callable<?> newCallableInstance(Class<?> type) throws Throwable {
        return (Callable<?>) MethodHandles.publicLookup().findConstructor(type, NO_ARG_CTOR).invoke();
    }

    private static Path buildTestModJar(Path jarPath) throws IOException {
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath))) {
            writeEntry(jos, "sample/SafeMod.class", generateCallableClass("sample.SafeMod", "ok"));
            writeEntry(jos, "sample/FileAccessMod.class", generateFileAccessCallable("sample.FileAccessMod"));
            writeEntry(jos, "sample/ReflectAccessMod.class", generateReflectAccessCallable("sample.ReflectAccessMod"));
        }
        return jarPath;
    }

    private static Path buildSealedJar(Path jarPath, String binaryName, boolean sealed) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (sealed) {
            manifest.getMainAttributes().put(Attributes.Name.SEALED, "true");
        }
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jarPath), manifest)) {
            writeEntry(jos, binaryName.replace('.', '/') + ".class", generateCallableClass(binaryName, binaryName));
        }
        return jarPath;
    }

    private static void writeEntry(JarOutputStream jos, String name, byte[] bytes) throws IOException {
        jos.putNextEntry(new JarEntry(name));
        jos.write(bytes);
        jos.closeEntry();
    }

    private static byte[] generateCallableClass(String binaryName, String returnValue) {
        return ClassFile.of().build(ClassDesc.of(binaryName), cb -> cb
                .withFlags(ClassFile.ACC_PUBLIC)
                .withInterfaceSymbols(CALLABLE)
                .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> code
                        .aload(0)
                        .invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                        .return_())
                .withMethodBody("call", CALL_DESC, ClassFile.ACC_PUBLIC, code -> code
                        .ldc(returnValue)
                        .areturn()));
    }

    private static byte[] generateFileAccessCallable(String binaryName) {
        return ClassFile.of().build(ClassDesc.of(binaryName), cb -> cb
                .withFlags(ClassFile.ACC_PUBLIC)
                .withInterfaceSymbols(CALLABLE)
                .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> code
                        .aload(0)
                        .invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                        .return_())
                .withMethodBody("call", CALL_DESC, ClassFile.ACC_PUBLIC, code -> code
                        .new_(FILE_CLASS)
                        .dup()
                        .ldc("blocked.txt")
                        .invokespecial(FILE_CLASS, ConstantDescs.INIT_NAME, FILE_CTOR_DESC)
                        .areturn()));
    }

    private static byte[] generateReflectAccessCallable(String binaryName) {
        return ClassFile.of().build(ClassDesc.of(binaryName), cb -> cb
                .withFlags(ClassFile.ACC_PUBLIC)
                .withInterfaceSymbols(CALLABLE)
                .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> code
                        .aload(0)
                        .invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                        .return_())
                .withMethodBody("call", CALL_DESC, ClassFile.ACC_PUBLIC, code -> code
                        .ldc(METHOD_CLASS)
                        .areturn()));
    }

    /** 模拟原版 ScriptClassLoader 对 java.io.* 与 java.lang.reflect.* 的拦截策略。 */
    private static final class SandboxFilterClassLoader extends ClassLoader {
        SandboxFilterClassLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("java.io.") && !name.equals("java.io.Serializable") && !name.equals("java.io.InputStream")) {
                throw new SecurityException("File access and reflection are not allowed to scripts.");
            }
            if (name.startsWith("java.lang.reflect.")) {
                throw new SecurityException("File access and reflection are not allowed to scripts. (" + name + ")");
            }
            return super.loadClass(name, resolve);
        }
    }
}
