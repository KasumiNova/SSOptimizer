package ssoptimizer.standalone.host;

import org.junit.jupiter.api.Test;
import org.lwjgl.LWJGLException;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class OpenClFallbackTransformerTest {
    private static final ClassDesc CL_CLASS = ClassDesc.of("org.lwjgl.opencl.CL");
    private static final ClassDesc UNSUPPORTED_EXCEPTION = ClassDesc.of("java.lang.UnsupportedOperationException");
    private static final MethodTypeDesc EXCEPTION_CTOR = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String);
    private static final MethodTypeDesc BOOLEAN_NO_ARG = MethodTypeDesc.of(ConstantDescs.CD_boolean);

    @Test
    void rewritesSimulatedOpenClStubToReturnFalseAndThrowLwjglException() throws Throwable {
        byte[] stubBytes = generateOpenClStub();
        byte[] patchedBytes = OpenClFallbackPatcher.patch(stubBytes);

        SingleClassLoader loader = new SingleClassLoader(
                OpenClFallbackTransformerTest.class.getClassLoader(),
                "org.lwjgl.opencl.CL",
                patchedBytes
        );
        Class<?> clClass = Class.forName("org.lwjgl.opencl.CL", true, loader);

        MethodHandle isCreated = MethodHandles.publicLookup()
                .findStatic(clClass, "isCreated", MethodType.methodType(boolean.class));
        assertFalse((boolean) isCreated.invokeExact());

        MethodHandle create = MethodHandles.publicLookup()
                .findStatic(clClass, "create", MethodType.methodType(void.class));
        LWJGLException failure = assertThrows(LWJGLException.class, create::invokeExact);
        assertEquals(OpenClFallbackPatcher.UNSUPPORTED_MESSAGE, failure.getMessage());

        MethodHandle destroy = MethodHandles.publicLookup()
                .findStatic(clClass, "destroy", MethodType.methodType(void.class));
        assertThrows(UnsupportedOperationException.class, destroy::invokeExact);
    }

    private static byte[] generateOpenClStub() {
        return ClassFile.of().build(CL_CLASS, cb -> cb
                .withFlags(ClassFile.ACC_PUBLIC)
                .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC, code -> code
                        .aload(0)
                        .invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                        .return_())
                .withMethodBody("isCreated", BOOLEAN_NO_ARG, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                        .new_(UNSUPPORTED_EXCEPTION)
                        .dup()
                        .ldc("stub: isCreated")
                        .invokespecial(UNSUPPORTED_EXCEPTION, ConstantDescs.INIT_NAME, EXCEPTION_CTOR)
                        .athrow())
                .withMethodBody("create", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                        .new_(UNSUPPORTED_EXCEPTION)
                        .dup()
                        .ldc("stub: create")
                        .invokespecial(UNSUPPORTED_EXCEPTION, ConstantDescs.INIT_NAME, EXCEPTION_CTOR)
                        .athrow())
                .withMethodBody("destroy", ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                        .new_(UNSUPPORTED_EXCEPTION)
                        .dup()
                        .ldc("stub: destroy")
                        .invokespecial(UNSUPPORTED_EXCEPTION, ConstantDescs.INIT_NAME, EXCEPTION_CTOR)
                        .athrow()));
    }

    private static final class SingleClassLoader extends ClassLoader {
        private final String targetName;
        private final byte[] targetBytes;

        SingleClassLoader(ClassLoader parent, String targetName, byte[] targetBytes) {
            super(parent);
            this.targetName = targetName;
            this.targetBytes = targetBytes;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (targetName.equals(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    loaded = defineClass(name, targetBytes, 0, targetBytes.length);
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
            return super.loadClass(name, resolve);
        }
    }
}
