package github.kasuminova.ssfwlib.pipeline;

import github.kasuminova.ssoptimizer.api.symbol.RuntimeSymbolTranslator;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class CallUtilsClassProcessorTest {

    public interface SampleContract {
        default String contractTag() {
            return "iface-ok";
        }

        static String ifaceStaticOnly() {
            return "iface-static";
        }
    }

    public static class SampleBase implements SampleContract {
        private int secretNumber = 7;
        private final String immutableLabel = "init";
        private static String sharedBanner = "banner-a";
        private static final String STATIC_CONST = "const-a";

        private String computeSecret(final int delta, final float scale) {
            return (secretNumber + delta) + ":" + scale;
        }
    }

    public static final class SampleDerived extends SampleBase {
        private String localTag;

        private SampleDerived(final String tag) {
            this.localTag = tag;
        }

        private static String joinVarargs(final String prefix, final String... parts) {
            return prefix + ":" + String.join(",", parts);
        }
    }

    @Test
    void rewritesAllNineteenNativeMethodsAndExecutesThroughSymbolTranslation() throws Throwable {
        final String obfDerived = "com/example/obf/DerivedObf";
        final String obfBase = "com/example/obf/BaseObf";
        final String namedDerived = SampleDerived.class.getName().replace('.', '/');
        final String namedBase = SampleBase.class.getName().replace('.', '/');

        final Map<String, String> classMap = Map.of(
                obfDerived, namedDerived,
                obfBase, namedBase
        );

        final RuntimeSymbolTranslator translator = new RuntimeSymbolTranslator() {
            @Override
            public String namespace() {
                return "named";
            }

            @Override
            public String translateInternalClassName(final String internalName) {
                return classMap.getOrDefault(internalName, internalName);
            }

            @Override
            public String translateDescriptor(final String descriptor) {
                String out = descriptor;
                for (final var entry : classMap.entrySet()) {
                    out = out.replace("L" + entry.getKey() + ";", "L" + entry.getValue() + ";");
                }
                return out;
            }

            @Override
            public String translateMemberName(final Class<?> owner,
                                              final String rawName,
                                              final String descriptor,
                                              final boolean method) {
                if (owner == SampleBase.class) {
                    if (!method && "obf.secret".equals(rawName)) return "secretNumber";
                    if (!method && "obf.final".equals(rawName)) return "immutableLabel";
                    if (!method && "obf.static".equals(rawName)) return "sharedBanner";
                    if (!method && "obf.const".equals(rawName)) return "STATIC_CONST";
                    if (method && "this.new".equals(rawName)) return "computeSecret";
                }
                if (owner == SampleDerived.class && method && "obf.varargs".equals(rawName)) {
                    return "joinVarargs";
                }
                return rawName;
            }
        };

        CallUtilsBridgeState.enable(translator);
        final CallUtilsClassProcessor processor = new CallUtilsClassProcessor();
        final byte[] rawCallUtils = synthesizeCallUtilsClass(false);
        final byte[] transformed = processor.apply(rawCallUtils);
        assertNotNull(transformed);
        assertNull(processor.apply(transformed));

        final Class<?> callUtils = defineTestClass("fw.lib.calllib.CallUtils", transformed);
        final MethodHandles.Lookup lookup = MethodHandles.publicLookup();

        final Object instance = lookup.findStatic(callUtils, "newInstance",
                        MethodType.methodType(Object.class, String.class, String.class, Object[].class))
                .invoke(obfDerived, "(Ljava/lang/String;)V", new Object[]{"alpha"});
        assertTrue(instance instanceof SampleDerived);

        final boolean isInstance = (boolean) lookup.findStatic(callUtils, "isInstanceOf",
                        MethodType.methodType(boolean.class, Object.class, String.class))
                .invoke(instance, obfBase);
        assertTrue(isInstance);

        final boolean isAssignable = (boolean) lookup.findStatic(callUtils, "isInstanceOf",
                        MethodType.methodType(boolean.class, Class.class, String.class))
                .invoke(SampleDerived.class, obfBase);
        assertTrue(isAssignable);

        assertEquals(7, lookup.findStatic(callUtils, "getField",
                        MethodType.methodType(Object.class, Object.class, String.class, String.class))
                .invoke(instance, "obf.secret", "I"));

        lookup.findStatic(callUtils, "setField",
                        MethodType.methodType(void.class, Object.class, String.class, String.class, Object.class))
                .invoke(instance, "obf.secret", "I", (byte) 10);
        assertEquals(10, lookup.findStatic(callUtils, "getField",
                        MethodType.methodType(Object.class, Object.class, String.class, String.class))
                .invoke(instance, "obf.secret", "I"));

        lookup.findStatic(callUtils, "setField",
                        MethodType.methodType(void.class, Object.class, String.class, String.class, Object.class))
                .invoke(instance, "obf.final", "Ljava/lang/String;", "updated-final");
        assertEquals("updated-final", lookup.findStatic(callUtils, "getField",
                        MethodType.methodType(Object.class, Object.class, String.class, String.class))
                .invoke(instance, "obf.final", "Ljava/lang/String;"));

        assertEquals("banner-a", lookup.findStatic(callUtils, "getStaticField",
                        MethodType.methodType(Object.class, String.class, String.class, String.class))
                .invoke(obfBase, "obf.static", "Ljava/lang/String;"));

        final var setStaticFieldHandle = lookup.findStatic(callUtils, "setStaticField",
                MethodType.methodType(void.class, String.class, String.class, String.class, Object.class));
        assertThrows(UnsupportedOperationException.class,
                () -> setStaticFieldHandle.invoke(obfBase, "obf.const", "Ljava/lang/String;", "const-b"));

        assertEquals("13:2.0", lookup.findStatic(callUtils, "callMethod",
                        MethodType.methodType(Object.class, Object.class, String.class, String.class, Object[].class))
                .invoke(instance, "this.new", "(IF)Ljava/lang/String;", new Object[]{3, 2}));

        assertEquals("iface-ok", lookup.findStatic(callUtils, "callMethod",
                        MethodType.methodType(Object.class, Object.class, String.class, String.class, Object[].class))
                .invoke(instance, "contractTag", "()Ljava/lang/String;", new Object[0]));

        assertFalse((boolean) lookup.findStatic(callUtils, "hasStaticMethod2",
                        MethodType.methodType(boolean.class, Class.class, String.class, String.class))
                .invoke(SampleDerived.class, "ifaceStaticOnly", "()Ljava/lang/String;"));

        assertEquals("p:x,y", lookup.findStatic(callUtils, "callStaticMethod",
                        MethodType.methodType(Object.class, String.class, String.class, String.class, Object[].class))
                .invoke(obfDerived, "obf.varargs", "(Ljava/lang/String;[Ljava/lang/String;)Ljava/lang/String;",
                        new Object[]{"p", new String[]{"x", "y"}}));

        assertTrue((boolean) lookup.findStatic(callUtils, "hasField",
                        MethodType.methodType(boolean.class, Object.class, String.class, String.class))
                .invoke(instance, "obf.secret", "I"));
        assertFalse((boolean) lookup.findStatic(callUtils, "hasField",
                        MethodType.methodType(boolean.class, Object.class, String.class, String.class))
                .invoke(instance, "missingField", "I"));
        assertFalse((boolean) lookup.findStatic(callUtils, "hasMethod",
                        MethodType.methodType(boolean.class, Object.class, String.class, String.class))
                .invoke(instance, "broken", "INVALID"));

        final var callMethodHandle = lookup.findStatic(callUtils, "callMethod",
                MethodType.methodType(Object.class, Object.class, String.class, String.class, Object[].class));
        assertThrows(NoSuchMethodException.class,
                () -> callMethodHandle.invoke(instance, "missingMethod", "()V", new Object[0]));
        assertThrows(ClassNotFoundException.class,
                () -> callMethodHandle.invoke(instance, "missingMethod", "(Lcom/missing/NoSuchType;)V", new Object[0]));
        assertNull(FwCallBridge.convertValue(null, String.class));
    }

    @Test
    void preservesUnknownNativeMethodsWhileRewritingKnownOnes() {
        final byte[] raw = synthesizeCallUtilsClass(true);
        final byte[] transformed = new CallUtilsClassProcessor().apply(raw);
        assertNotNull(transformed);

        final ClassNode node = new ClassNode();
        new ClassReader(transformed).accept(node, 0);

        int forwardedCount = 0;
        boolean unknownRemainsNative = false;
        for (final MethodNode method : node.methods) {
            if ("futureNativeApi".equals(method.name)) {
                unknownRemainsNative = (method.access & Opcodes.ACC_NATIVE) != 0;
                continue;
            }
            assertEquals(0, method.access & Opcodes.ACC_NATIVE, "已接管方法不应保留 ACC_NATIVE: " + method.name);
            boolean callsBridge = false;
            for (var insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode call
                        && call.getOpcode() == Opcodes.INVOKESTATIC
                        && "github/kasuminova/ssfwlib/pipeline/FwCallBridge".equals(call.owner)) {
                    callsBridge = true;
                    break;
                }
            }
            assertTrue(callsBridge, "已接管方法应转发至 FwCallBridge: " + method.name);
            forwardedCount++;
        }
        assertEquals(19, forwardedCount);
        assertTrue(unknownRemainsNative);
    }

    private static byte[] synthesizeCallUtilsClass(final boolean includeUnknownNative) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "fw/lib/calllib/CallUtils", null, "java/lang/Object", null);
        final int flags = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE;
        final int varargsFlags = flags | Opcodes.ACC_VARARGS;
        cw.visitMethod(varargsFlags, "callMethod", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;", null, null).visitEnd();
        cw.visitMethod(varargsFlags, "callStaticMethod", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;", null, null).visitEnd();
        cw.visitMethod(varargsFlags, "callStaticMethod2", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;", null, null).visitEnd();
        cw.visitMethod(flags, "setField", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;)V", null, null).visitEnd();
        cw.visitMethod(flags, "getField", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;", null, null).visitEnd();
        cw.visitMethod(flags, "setStaticField", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;)V", null, null).visitEnd();
        cw.visitMethod(flags, "getStaticField", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;", null, null).visitEnd();
        cw.visitMethod(flags, "setStaticField2", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;Ljava/lang/Object;)V", null, null).visitEnd();
        cw.visitMethod(flags, "getStaticField2", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;", null, null).visitEnd();
        cw.visitMethod(flags, "isInstanceOf", "(Ljava/lang/Object;Ljava/lang/String;)Z", null, null).visitEnd();
        cw.visitMethod(flags, "isInstanceOf", "(Ljava/lang/Class;Ljava/lang/String;)Z", null, null).visitEnd();
        cw.visitMethod(varargsFlags, "newInstance", "(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;", null, null).visitEnd();
        cw.visitMethod(varargsFlags, "newInstance2", "(Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;", null, null).visitEnd();
        cw.visitMethod(flags, "hasMethod", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Z", null, null).visitEnd();
        cw.visitMethod(flags, "hasStaticMethod", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Z", null, null).visitEnd();
        cw.visitMethod(flags, "hasStaticMethod2", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Z", null, null).visitEnd();
        cw.visitMethod(flags, "hasField", "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Z", null, null).visitEnd();
        cw.visitMethod(flags, "hasStaticField", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)Z", null, null).visitEnd();
        cw.visitMethod(flags, "hasStaticField2", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/String;)Z", null, null).visitEnd();
        if (includeUnknownNative) {
            cw.visitMethod(flags, "futureNativeApi", "()V", null, null).visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static Class<?> defineTestClass(final String name, final byte[] bytes) {
        return new ClassLoader(CallUtilsClassProcessorTest.class.getClassLoader()) {
            Class<?> define() {
                return defineClass(name, bytes, 0, bytes.length);
            }
        }.define();
    }
}
