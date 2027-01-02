package github.kasuminova.ssoptimizer.standalone.obf;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.objectweb.asm.Opcodes.AALOAD;
import static org.objectweb.asm.Opcodes.AASTORE;
import static org.objectweb.asm.Opcodes.ACC_FINAL;
import static org.objectweb.asm.Opcodes.ACC_PRIVATE;
import static org.objectweb.asm.Opcodes.ACC_PUBLIC;
import static org.objectweb.asm.Opcodes.ACC_STATIC;
import static org.objectweb.asm.Opcodes.ALOAD;
import static org.objectweb.asm.Opcodes.ANEWARRAY;
import static org.objectweb.asm.Opcodes.ARETURN;
import static org.objectweb.asm.Opcodes.ARRAYLENGTH;
import static org.objectweb.asm.Opcodes.ASTORE;
import static org.objectweb.asm.Opcodes.ATHROW;
import static org.objectweb.asm.Opcodes.BIPUSH;
import static org.objectweb.asm.Opcodes.CHECKCAST;
import static org.objectweb.asm.Opcodes.DUP;
import static org.objectweb.asm.Opcodes.GETSTATIC;
import static org.objectweb.asm.Opcodes.GOTO;
import static org.objectweb.asm.Opcodes.ICONST_0;
import static org.objectweb.asm.Opcodes.ICONST_1;
import static org.objectweb.asm.Opcodes.IFEQ;
import static org.objectweb.asm.Opcodes.IFGE;
import static org.objectweb.asm.Opcodes.IF_ICMPGE;
import static org.objectweb.asm.Opcodes.ILOAD;
import static org.objectweb.asm.Opcodes.INVOKEINTERFACE;
import static org.objectweb.asm.Opcodes.INVOKESPECIAL;
import static org.objectweb.asm.Opcodes.INVOKESTATIC;
import static org.objectweb.asm.Opcodes.INVOKEVIRTUAL;
import static org.objectweb.asm.Opcodes.IRETURN;
import static org.objectweb.asm.Opcodes.ISTORE;
import static org.objectweb.asm.Opcodes.NEW;
import static org.objectweb.asm.Opcodes.POP;
import static org.objectweb.asm.Opcodes.PUTFIELD;
import static org.objectweb.asm.Opcodes.PUTSTATIC;
import static org.objectweb.asm.Opcodes.RETURN;
import static org.objectweb.asm.Opcodes.V17;
import static org.objectweb.asm.Opcodes.V1_7;
import static org.objectweb.asm.Opcodes.V1_8;

class ObfClassesTest {

    private static final String TARGET         = "sample/GameTarget";
    private static final String PUBLIC_FIELD   = "Object.super";
    private static final String PRIVATE_FIELD  = "if.super$interface";
    private static final String PRIVATE_METHOD = "new.super";

    public interface DynamicCallerApi {

        Object newTarget();

        String setDynamic(Object target, boolean beam, String value) throws Throwable;

        int readPublicField(Object target, String name) throws Throwable;

        String publicFieldMissingMessage(Object target, String name);

        Field indirectDeclaredField(Object target, String name) throws Throwable;

        Method indirectDeclaredMethod(Object target, String name) throws Throwable;

    }

    public interface MemberComparatorApi {

        boolean hasFieldViaEquals(Class<?> target, String expected);

        boolean hasFieldViaObjectsEquals(Class<?> target, String expected);

        boolean hasFieldViaRightEquals(Class<?> target, String expected);

        boolean hasMethodViaCachedHandle(Class<?> target, String expected) throws Throwable;

        boolean hasMemberViaInterfaceGetName(Class<?> target, String expected);

        boolean hasFieldViaStaticHelpers(Class<?> target, String expected);

    }

    @AfterEach
    void clearBinding() {
        ObfReflectionNames.bind(null);
    }

    @Test
    void rewritesDynamicLookupAndIndirectHandlesAndPreservesIdempotency() throws Throwable {
        byte[] targetRaw = targetClassBytes();
        var members = new GameMembers();
        members.index(new ClassReader(targetRaw));

        byte[] targetNormalized = ObfClasses.normalize(targetRaw, TARGET, members);
        String physicalPrivateField = ObfClasses.memberName(PRIVATE_FIELD, false);
        ClassNode targetNode = parse(targetNormalized);
        var privateField = targetNode.fields.stream()
                .filter(f -> physicalPrivateField.equals(f.name))
                .findFirst()
                .orElseThrow();
        assertEquals(PRIVATE_FIELD, privateField.invisibleAnnotations.getFirst().values.get(1));

        byte[] callerRaw = dynamicCallerBytes();
        byte[] callerNormalized = ObfClasses.normalize(callerRaw, "sample/DynamicCaller", members);
        assertNotSame(callerRaw, callerNormalized);
        assertSame(callerNormalized, ObfClasses.normalize(callerNormalized, "sample/DynamicCaller", members));
        assertSame(callerRaw, ObfClasses.normalizeMembersOnly("sample/DynamicCaller", callerRaw));

        byte[] reflectionOnly = ObfClasses.rewriteReflection("sample/DynamicCaller", callerRaw);
        assertNotSame(callerRaw, reflectionOnly);
        assertSame(reflectionOnly, ObfClasses.rewriteReflection("sample/DynamicCaller", reflectionOnly));
        assertSame(targetRaw, ObfClasses.rewriteReflection(TARGET, targetRaw));

        var loader = new MemoryLoader(Map.of(
                TARGET.replace('/', '.'), targetNormalized,
                "sample.DynamicCaller", callerNormalized));
        DynamicCallerApi caller = instantiate(loader, "sample.DynamicCaller", DynamicCallerApi.class);
        Object target = caller.newTarget();

        assertEquals("updated", caller.setDynamic(target, false, "updated"));
        assertEquals("beam-value", caller.setDynamic(target, true, "beam-value"));
        assertEquals(42, caller.readPublicField(target, PUBLIC_FIELD));
        assertEquals(PRIVATE_FIELD, caller.publicFieldMissingMessage(target, PRIVATE_FIELD));
        assertEquals("absent.field", caller.publicFieldMissingMessage(target, "absent.field"));

        Field foundField = caller.indirectDeclaredField(target, PRIVATE_FIELD);
        assertEquals(physicalPrivateField, foundField.getName());

        Method foundMethod = caller.indirectDeclaredMethod(target, PRIVATE_METHOD);
        assertEquals(ObfClasses.memberName(PRIVATE_METHOD, true), foundMethod.getName());
    }

    @Test
    void rewritesMemberNameComparisonsForDirectAndCachedHandleLookups() throws Throwable {
        byte[] targetRaw = targetClassBytes();
        var members = new GameMembers();
        members.index(new ClassReader(targetRaw));
        byte[] targetNormalized = ObfClasses.normalize(targetRaw, TARGET, members);

        byte[] comparatorRaw = memberComparatorBytes();
        byte[] comparatorNormalized = ObfClasses.normalize(comparatorRaw, "sample/MemberComparator", members);
        assertNotSame(comparatorRaw, comparatorNormalized);
        assertSame(comparatorNormalized, ObfClasses.normalize(comparatorNormalized, "sample/MemberComparator", members));

        var loader = new MemoryLoader(Map.of(
                TARGET.replace('/', '.'), targetNormalized,
                "sample.MemberComparator", comparatorNormalized));
        Class<?> targetClass = loader.loadClass(TARGET.replace('/', '.'));
        MemberComparatorApi comparator = instantiate(loader, "sample.MemberComparator", MemberComparatorApi.class);

        assertTrue(comparator.hasFieldViaEquals(targetClass, PRIVATE_FIELD));
        assertFalse(comparator.hasFieldViaEquals(targetClass, "missing.field"));
        assertTrue(comparator.hasFieldViaObjectsEquals(targetClass, PUBLIC_FIELD));
        assertTrue(comparator.hasFieldViaRightEquals(targetClass, PRIVATE_FIELD));
        assertFalse(comparator.hasFieldViaRightEquals(targetClass, "missing.field"));
        assertTrue(comparator.hasMethodViaCachedHandle(targetClass, PRIVATE_METHOD));
        assertFalse(comparator.hasMethodViaCachedHandle(targetClass, "missing.method"));
        assertTrue(comparator.hasMemberViaInterfaceGetName(targetClass, PRIVATE_FIELD));
        assertFalse(comparator.hasMemberViaInterfaceGetName(targetClass, "missing.field"));
        assertTrue(comparator.hasFieldViaStaticHelpers(targetClass, PRIVATE_FIELD));
        assertFalse(comparator.hasFieldViaStaticHelpers(targetClass, "missing.field"));
    }

    @Test
    void skipsNormalizationForPlainClassUsingClassAndCustomGetNameWithEquals() {
        byte[] plain = plainNonReflectiveClassBytes();
        assertSame(plain, ObfClasses.normalize(plain, "sample/PlainCaller", true, true));
        assertSame(plain, ObfClasses.rewriteReflection("sample/PlainCaller", plain));
        assertFalse(ObfMemberNameComparisons.rewrite(parse(plain)));
    }

    @Test
    void skipsAnalyzerForLargeNonReflectiveMethodEvenAlongsideReflectiveMethod() {
        byte[] largeOnly = largeNonReflectiveClassBytes("sample/LargePlain", false);
        assertSame(largeOnly, ObfClasses.normalize(largeOnly, "sample/LargePlain", true, true));

        byte[] mixed = largeNonReflectiveClassBytes("sample/LargeMixed", true);
        byte[] rewritten = ObfClasses.normalize(mixed, "sample/LargeMixed", true, true);
        assertNotSame(mixed, rewritten);
        assertSame(rewritten, ObfClasses.normalize(rewritten, "sample/LargeMixed", true, true));

        ClassNode node = parse(rewritten);
        MethodNode reflective = node.methods.stream()
                .filter(m -> "hasReflectiveField".equals(m.name))
                .findFirst()
                .orElseThrow();
        MethodNode large = node.methods.stream()
                .filter(m -> "largeNonReflective".equals(m.name))
                .findFirst()
                .orElseThrow();
        assertTrue(callsComparisonHelper(reflective));
        assertFalse(callsComparisonHelper(large));
    }

    @Test
    void doesNotRewriteEqualsForCachedMethodHandleNotTargetingMemberGetName() {
        byte[] raw = nonGetNameCachedHandleClassBytes();
        byte[] rewritten = ObfClasses.normalize(raw, "sample/NonGetNameHandle", true, true);
        assertNotSame(raw, rewritten);
        assertSame(rewritten, ObfClasses.normalize(rewritten, "sample/NonGetNameHandle", true, true));

        ClassNode node = parse(rewritten);
        MethodNode check = node.methods.stream()
                .filter(m -> "check".equals(m.name))
                .findFirst()
                .orElseThrow();
        assertFalse(callsComparisonHelper(check));
    }

    @Test
    void repairsInvalidParameterAndAnnotationAttributeNames() {
        var cw = new ClassWriter(0);
        cw.visit(V17, ACC_PUBLIC, "sample/InvalidMeta", null, "java/lang/Object", null);
        var ann = cw.visitAnnotation("Lsample/CustomAnn;", false);
        ann.visit("bad.attr", "v");
        ann.visitEnd();
        var method = cw.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "(I)V", null, null);
        method.visitParameter("bad.param", 0);
        method.visitCode();
        method.visitInsn(RETURN);
        method.visitMaxs(0, 1);
        method.visitEnd();
        cw.visitEnd();

        byte[] raw = cw.toByteArray();
        byte[] fixed = ObfClasses.normalize(raw, "sample/InvalidMeta", true, true);
        assertNotSame(raw, fixed);
        ClassNode parsed = parse(fixed);
        assertEquals(ObfClasses.memberName("bad.attr", true), parsed.invisibleAnnotations.getFirst().values.getFirst());
        assertNull(parsed.methods.getFirst().parameters.getFirst().name);
        assertSame(fixed, ObfClasses.normalize(fixed, "sample/InvalidMeta", true, true));
    }

    @Test
    void removesInvalidOrphanPoolReferencesAndRepairsLocalNames() {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "sample/Debug", null, "java/lang/Object", null);
        writer.newMethod(TARGET, PUBLIC_FIELD, "()V", false);
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "(I)V", null, null);
        Label begin = new Label();
        Label end = new Label();
        method.visitCode();
        method.visitLabel(begin);
        method.visitInsn(RETURN);
        method.visitLabel(end);
        method.visitLocalVariable("", "I", null, begin, end, 0);
        method.visitMaxs(0, 1);
        method.visitEnd();
        writer.visitEnd();
        byte[] fixed = ObfClasses.normalize(writer.toByteArray());
        assertEquals("local0", parse(fixed).methods.getFirst().localVariables.getFirst().name);
        assertSame(fixed, ObfClasses.normalize(fixed));
    }

    private static <T> T instantiate(MemoryLoader loader, String className, Class<T> api) throws Throwable {
        Class<?> loaded = loader.loadClass(className);
        Object instance = java.lang.invoke.MethodHandles.publicLookup()
                .findConstructor(loaded, java.lang.invoke.MethodType.methodType(void.class))
                .asType(java.lang.invoke.MethodType.methodType(Object.class))
                .invoke();
        return api.cast(instance);
    }

    private static byte[] targetClassBytes() {
        var cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(V17, ACC_PUBLIC, TARGET, null, "java/lang/Object", null);
        cw.visitField(ACC_PUBLIC, PUBLIC_FIELD, "I", null, null).visitEnd();
        cw.visitField(ACC_PRIVATE, PRIVATE_FIELD, "Ljava/lang/String;", null, null).visitEnd();
        cw.visitField(ACC_PRIVATE, "beamEffect", "Ljava/lang/String;", null, null).visitEnd();

        var init = cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(ALOAD, 0);
        init.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitVarInsn(ALOAD, 0);
        init.visitIntInsn(BIPUSH, 42);
        init.visitFieldInsn(PUTFIELD, TARGET, PUBLIC_FIELD, "I");
        init.visitInsn(RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();

        var m = cw.visitMethod(ACC_PRIVATE, PRIVATE_METHOD, "()Ljava/lang/String;", null, null);
        m.visitCode();
        m.visitLdcInsn("ok");
        m.visitInsn(ARETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] dynamicCallerBytes() {
        var cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(V17, ACC_PUBLIC, "sample/DynamicCaller", null, "java/lang/Object",
                new String[] {Type.getInternalName(DynamicCallerApi.class)});

        emitDefaultCtor(cw);

        var newTarget = cw.visitMethod(ACC_PUBLIC, "newTarget", "()Ljava/lang/Object;", null, null);
        newTarget.visitCode();
        newTarget.visitTypeInsn(NEW, TARGET);
        newTarget.visitInsn(DUP);
        newTarget.visitMethodInsn(INVOKESPECIAL, TARGET, "<init>", "()V", false);
        newTarget.visitInsn(ARETURN);
        newTarget.visitMaxs(0, 0);
        newTarget.visitEnd();

        var setDynamic = cw.visitMethod(ACC_PUBLIC, "setDynamic", "(Ljava/lang/Object;ZLjava/lang/String;)Ljava/lang/String;", null,
                new String[] {"java/lang/Throwable"});
        setDynamic.visitCode();
        setDynamic.visitVarInsn(ALOAD, 1);
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        setDynamic.visitVarInsn(ASTORE, 4);
        Label nonBeam = new Label();
        Label fieldReady = new Label();
        setDynamic.visitVarInsn(ILOAD, 2);
        setDynamic.visitJumpInsn(IFEQ, nonBeam);
        setDynamic.visitLdcInsn("beamEffect");
        setDynamic.visitJumpInsn(GOTO, fieldReady);
        setDynamic.visitLabel(nonBeam);
        setDynamic.visitLdcInsn(PRIVATE_FIELD);
        setDynamic.visitLabel(fieldReady);
        setDynamic.visitVarInsn(ASTORE, 5);
        setDynamic.visitVarInsn(ALOAD, 4);
        setDynamic.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
        setDynamic.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "privateLookupIn",
                "(Ljava/lang/Class;Ljava/lang/invoke/MethodHandles$Lookup;)Ljava/lang/invoke/MethodHandles$Lookup;", false);
        setDynamic.visitVarInsn(ASTORE, 6);
        Label tryStart = new Label();
        Label tryEnd = new Label();
        Label catchStart = new Label();
        Label haveSetter = new Label();
        setDynamic.visitTryCatchBlock(tryStart, tryEnd, catchStart, "java/lang/NoSuchFieldException");
        setDynamic.visitLabel(tryStart);
        setDynamic.visitVarInsn(ALOAD, 6);
        setDynamic.visitVarInsn(ALOAD, 4);
        setDynamic.visitVarInsn(ALOAD, 5);
        setDynamic.visitIntInsn(BIPUSH, '.');
        setDynamic.visitIntInsn(BIPUSH, '_');
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "replace", "(CC)Ljava/lang/String;", false);
        setDynamic.visitLdcInsn(Type.getType(String.class));
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findSetter",
                "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;", false);
        setDynamic.visitVarInsn(ASTORE, 7);
        setDynamic.visitLabel(tryEnd);
        setDynamic.visitJumpInsn(GOTO, haveSetter);
        setDynamic.visitLabel(catchStart);
        setDynamic.visitInsn(POP);
        setDynamic.visitVarInsn(ALOAD, 6);
        setDynamic.visitVarInsn(ALOAD, 4);
        setDynamic.visitVarInsn(ALOAD, 5);
        setDynamic.visitLdcInsn(Type.getType(String.class));
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findSetter",
                "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;", false);
        setDynamic.visitVarInsn(ASTORE, 7);
        setDynamic.visitLabel(haveSetter);
        setDynamic.visitVarInsn(ALOAD, 7);
        setDynamic.visitVarInsn(ALOAD, 1);
        setDynamic.visitVarInsn(ALOAD, 3);
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invoke", "(Ljava/lang/Object;Ljava/lang/String;)V", false);
        setDynamic.visitVarInsn(ALOAD, 6);
        setDynamic.visitVarInsn(ALOAD, 4);
        setDynamic.visitVarInsn(ALOAD, 5);
        setDynamic.visitLdcInsn(Type.getType(String.class));
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findGetter",
                "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;", false);
        setDynamic.visitVarInsn(ALOAD, 1);
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invoke", "(Ljava/lang/Object;)Ljava/lang/String;", false);
        setDynamic.visitInsn(ARETURN);
        setDynamic.visitMaxs(0, 0);
        setDynamic.visitEnd();

        var readPublic = cw.visitMethod(ACC_PUBLIC, "readPublicField", "(Ljava/lang/Object;Ljava/lang/String;)I", null,
                new String[] {"java/lang/Throwable"});
        readPublic.visitCode();
        readPublic.visitVarInsn(ALOAD, 1);
        readPublic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        readPublic.visitVarInsn(ALOAD, 2);
        readPublic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getField", "(Ljava/lang/String;)Ljava/lang/reflect/Field;", false);
        readPublic.visitVarInsn(ALOAD, 1);
        readPublic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/reflect/Field", "getInt", "(Ljava/lang/Object;)I", false);
        readPublic.visitInsn(IRETURN);
        readPublic.visitMaxs(0, 0);
        readPublic.visitEnd();

        var missingMsg = cw.visitMethod(ACC_PUBLIC, "publicFieldMissingMessage", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", null,
                null);
        missingMsg.visitCode();
        Label mTryStart = new Label();
        Label mTryEnd = new Label();
        Label mCatch = new Label();
        missingMsg.visitTryCatchBlock(mTryStart, mTryEnd, mCatch, "java/lang/NoSuchFieldException");
        missingMsg.visitLabel(mTryStart);
        missingMsg.visitVarInsn(ALOAD, 1);
        missingMsg.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        missingMsg.visitVarInsn(ALOAD, 2);
        missingMsg.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getField", "(Ljava/lang/String;)Ljava/lang/reflect/Field;", false);
        missingMsg.visitInsn(POP);
        missingMsg.visitLdcInsn("FOUND");
        missingMsg.visitLabel(mTryEnd);
        missingMsg.visitInsn(ARETURN);
        missingMsg.visitLabel(mCatch);
        missingMsg.visitMethodInsn(INVOKEVIRTUAL, "java/lang/NoSuchFieldException", "getMessage", "()Ljava/lang/String;", false);
        missingMsg.visitInsn(ARETURN);
        missingMsg.visitMaxs(0, 0);
        missingMsg.visitEnd();

        var indirectField = cw.visitMethod(ACC_PUBLIC, "indirectDeclaredField", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/reflect/Field;",
                null, new String[] {"java/lang/Throwable"});
        indirectField.visitCode();
        indirectField.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
        indirectField.visitLdcInsn(Type.getType(Class.class));
        indirectField.visitLdcInsn("getDeclaredField");
        indirectField.visitLdcInsn(Type.getType(Field.class));
        indirectField.visitLdcInsn(Type.getType(String.class));
        indirectField.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodType", "methodType",
                "(Ljava/lang/Class;Ljava/lang/Class;)Ljava/lang/invoke/MethodType;", false);
        indirectField.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findVirtual",
                "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;", false);
        indirectField.visitVarInsn(ALOAD, 1);
        indirectField.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        indirectField.visitVarInsn(ALOAD, 2);
        indirectField.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invoke",
                "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;", false);
        indirectField.visitInsn(ARETURN);
        indirectField.visitMaxs(0, 0);
        indirectField.visitEnd();

        var indirectMethod = cw.visitMethod(ACC_PUBLIC, "indirectDeclaredMethod", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/reflect/Method;",
                null, new String[] {"java/lang/Throwable"});
        indirectMethod.visitCode();
        indirectMethod.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
        indirectMethod.visitLdcInsn(Type.getType(Class.class));
        indirectMethod.visitLdcInsn("getDeclaredMethod");
        indirectMethod.visitLdcInsn(Type.getType(Method.class));
        indirectMethod.visitLdcInsn(Type.getType(String.class));
        indirectMethod.visitInsn(ICONST_1);
        indirectMethod.visitTypeInsn(ANEWARRAY, "java/lang/Class");
        indirectMethod.visitInsn(DUP);
        indirectMethod.visitInsn(ICONST_0);
        indirectMethod.visitLdcInsn(Type.getType(Class[].class));
        indirectMethod.visitInsn(AASTORE);
        indirectMethod.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodType", "methodType",
                "(Ljava/lang/Class;Ljava/lang/Class;[Ljava/lang/Class;)Ljava/lang/invoke/MethodType;", false);
        indirectMethod.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findVirtual",
                "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;", false);
        indirectMethod.visitVarInsn(ALOAD, 1);
        indirectMethod.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        indirectMethod.visitVarInsn(ALOAD, 2);
        indirectMethod.visitInsn(ICONST_0);
        indirectMethod.visitTypeInsn(ANEWARRAY, "java/lang/Class");
        indirectMethod.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invoke",
                "(Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;", false);
        indirectMethod.visitInsn(ARETURN);
        indirectMethod.visitMaxs(0, 0);
        indirectMethod.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] memberComparatorBytes() {
        String owner = "sample/MemberComparator";
        var cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(V17, ACC_PUBLIC, owner, null, "java/lang/Object",
                new String[] {Type.getInternalName(MemberComparatorApi.class)});
        cw.visitField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, "methodClass", "Ljava/lang/Class;", null, null).visitEnd();
        cw.visitField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, "methodNameHandle", "Ljava/lang/invoke/MethodHandle;", null, null).visitEnd();

        emitDefaultCtor(cw);

        var clinit = cw.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        Label tryStart = new Label();
        Label tryEnd = new Label();
        Label catchStart = new Label();
        Label done = new Label();
        clinit.visitTryCatchBlock(tryStart, tryEnd, catchStart, "java/lang/Throwable");
        clinit.visitLabel(tryStart);
        clinit.visitLdcInsn("java.lang.reflect.Method");
        clinit.visitMethodInsn(INVOKESTATIC, "java/lang/Class", "forName", "(Ljava/lang/String;)Ljava/lang/Class;", false);
        clinit.visitFieldInsn(PUTSTATIC, owner, "methodClass", "Ljava/lang/Class;");
        clinit.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
        clinit.visitFieldInsn(GETSTATIC, owner, "methodClass", "Ljava/lang/Class;");
        clinit.visitLdcInsn("getName");
        clinit.visitLdcInsn(Type.getType(String.class));
        clinit.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodType", "methodType", "(Ljava/lang/Class;)Ljava/lang/invoke/MethodType;", false);
        clinit.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findVirtual",
                "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;", false);
        clinit.visitFieldInsn(PUTSTATIC, owner, "methodNameHandle", "Ljava/lang/invoke/MethodHandle;");
        clinit.visitLabel(tryEnd);
        clinit.visitJumpInsn(GOTO, done);
        clinit.visitLabel(catchStart);
        clinit.visitVarInsn(ASTORE, 0);
        clinit.visitTypeInsn(NEW, "java/lang/ExceptionInInitializerError");
        clinit.visitInsn(DUP);
        clinit.visitVarInsn(ALOAD, 0);
        clinit.visitMethodInsn(INVOKESPECIAL, "java/lang/ExceptionInInitializerError", "<init>", "(Ljava/lang/Throwable;)V", false);
        clinit.visitInsn(ATHROW);
        clinit.visitLabel(done);
        clinit.visitInsn(RETURN);
        clinit.visitMaxs(0, 0);
        clinit.visitEnd();

        emitFieldLoop(cw, "hasFieldViaEquals", false, true);
        emitFieldLoop(cw, "hasFieldViaObjectsEquals", true, true);
        emitFieldLoop(cw, "hasFieldViaRightEquals", false, false);
        emitMemberInterfaceLoop(cw);
        emitStaticHelperPairAndLoop(cw, owner);

        var m = cw.visitMethod(ACC_PUBLIC, "hasMethodViaCachedHandle", "(Ljava/lang/Class;Ljava/lang/String;)Z", null,
                new String[] {"java/lang/Throwable"});
        m.visitCode();
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getDeclaredMethods", "()[Ljava/lang/reflect/Method;", false);
        m.visitVarInsn(ASTORE, 3);
        m.visitInsn(ICONST_0);
        m.visitVarInsn(ISTORE, 4);
        Label loop = new Label();
        Label exit = new Label();
        Label next = new Label();
        m.visitLabel(loop);
        m.visitVarInsn(ILOAD, 4);
        m.visitVarInsn(ALOAD, 3);
        m.visitInsn(ARRAYLENGTH);
        m.visitJumpInsn(IF_ICMPGE, exit);
        m.visitFieldInsn(GETSTATIC, owner, "methodNameHandle", "Ljava/lang/invoke/MethodHandle;");
        m.visitVarInsn(ALOAD, 3);
        m.visitVarInsn(ILOAD, 4);
        m.visitInsn(AALOAD);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invoke", "(Ljava/lang/Object;)Ljava/lang/Object;", false);
        m.visitVarInsn(ALOAD, 2);
        m.visitMethodInsn(INVOKESTATIC, "java/util/Objects", "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false);
        m.visitJumpInsn(IFEQ, next);
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);
        m.visitLabel(next);
        m.visitIincInsn(4, 1);
        m.visitJumpInsn(GOTO, loop);
        m.visitLabel(exit);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static void emitDefaultCtor(ClassWriter cw) {
        var init = cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        init.visitCode();
        init.visitVarInsn(ALOAD, 0);
        init.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        init.visitInsn(RETURN);
        init.visitMaxs(0, 0);
        init.visitEnd();
    }

    private static void emitFieldLoop(ClassWriter cw, String methodName, boolean useObjectsEquals, boolean nameOnLeft) {
        var m = cw.visitMethod(ACC_PUBLIC, methodName, "(Ljava/lang/Class;Ljava/lang/String;)Z", null, null);
        m.visitCode();
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getDeclaredFields", "()[Ljava/lang/reflect/Field;", false);
        m.visitVarInsn(ASTORE, 3);
        m.visitInsn(ICONST_0);
        m.visitVarInsn(ISTORE, 4);
        Label loop = new Label();
        Label exit = new Label();
        Label next = new Label();
        m.visitLabel(loop);
        m.visitVarInsn(ILOAD, 4);
        m.visitVarInsn(ALOAD, 3);
        m.visitInsn(ARRAYLENGTH);
        m.visitJumpInsn(IF_ICMPGE, exit);
        if (nameOnLeft) {
            m.visitVarInsn(ALOAD, 3);
            m.visitVarInsn(ILOAD, 4);
            m.visitInsn(AALOAD);
            m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/reflect/Field", "getName", "()Ljava/lang/String;", false);
            m.visitVarInsn(ALOAD, 2);
        } else {
            m.visitVarInsn(ALOAD, 2);
            m.visitVarInsn(ALOAD, 3);
            m.visitVarInsn(ILOAD, 4);
            m.visitInsn(AALOAD);
            m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/reflect/Field", "getName", "()Ljava/lang/String;", false);
        }
        if (useObjectsEquals) {
            m.visitMethodInsn(INVOKESTATIC, "java/util/Objects", "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false);
        } else {
            m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
        }
        m.visitJumpInsn(IFEQ, next);
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);
        m.visitLabel(next);
        m.visitIincInsn(4, 1);
        m.visitJumpInsn(GOTO, loop);
        m.visitLabel(exit);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void emitMemberInterfaceLoop(ClassWriter cw) {
        var m = cw.visitMethod(ACC_PUBLIC, "hasMemberViaInterfaceGetName", "(Ljava/lang/Class;Ljava/lang/String;)Z", null, null);
        m.visitCode();
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getDeclaredFields", "()[Ljava/lang/reflect/Field;", false);
        m.visitVarInsn(ASTORE, 3);
        m.visitInsn(ICONST_0);
        m.visitVarInsn(ISTORE, 4);
        Label loop = new Label();
        Label exit = new Label();
        Label next = new Label();
        m.visitLabel(loop);
        m.visitVarInsn(ILOAD, 4);
        m.visitVarInsn(ALOAD, 3);
        m.visitInsn(ARRAYLENGTH);
        m.visitJumpInsn(IF_ICMPGE, exit);
        m.visitVarInsn(ALOAD, 3);
        m.visitVarInsn(ILOAD, 4);
        m.visitInsn(AALOAD);
        m.visitMethodInsn(INVOKEINTERFACE, "java/lang/reflect/Member", "getName", "()Ljava/lang/String;", true);
        m.visitVarInsn(ALOAD, 2);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
        m.visitJumpInsn(IFEQ, next);
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);
        m.visitLabel(next);
        m.visitIincInsn(4, 1);
        m.visitJumpInsn(GOTO, loop);
        m.visitLabel(exit);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static void emitStaticHelperPairAndLoop(ClassWriter cw, String owner) {
        var outer = cw.visitMethod(ACC_PRIVATE | ACC_STATIC, "outerFieldName", "(Ljava/lang/Object;)Ljava/lang/String;", null, null);
        outer.visitCode();
        outer.visitVarInsn(ALOAD, 0);
        outer.visitMethodInsn(INVOKESTATIC, owner, "innerFieldName", "(Ljava/lang/Object;)Ljava/lang/String;", false);
        outer.visitInsn(ARETURN);
        outer.visitMaxs(0, 0);
        outer.visitEnd();

        var inner = cw.visitMethod(ACC_PRIVATE | ACC_STATIC, "innerFieldName", "(Ljava/lang/Object;)Ljava/lang/String;", null, null);
        inner.visitCode();
        inner.visitVarInsn(ALOAD, 0);
        inner.visitTypeInsn(CHECKCAST, "java/lang/reflect/Field");
        inner.visitMethodInsn(INVOKEVIRTUAL, "java/lang/reflect/Field", "getName", "()Ljava/lang/String;", false);
        inner.visitInsn(ARETURN);
        inner.visitMaxs(0, 0);
        inner.visitEnd();

        var m = cw.visitMethod(ACC_PUBLIC, "hasFieldViaStaticHelpers", "(Ljava/lang/Class;Ljava/lang/String;)Z", null, null);
        m.visitCode();
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getDeclaredFields", "()[Ljava/lang/reflect/Field;", false);
        m.visitVarInsn(ASTORE, 3);
        m.visitInsn(ICONST_0);
        m.visitVarInsn(ISTORE, 4);
        Label loop = new Label();
        Label exit = new Label();
        Label next = new Label();
        m.visitLabel(loop);
        m.visitVarInsn(ILOAD, 4);
        m.visitVarInsn(ALOAD, 3);
        m.visitInsn(ARRAYLENGTH);
        m.visitJumpInsn(IF_ICMPGE, exit);
        m.visitVarInsn(ALOAD, 3);
        m.visitVarInsn(ILOAD, 4);
        m.visitInsn(AALOAD);
        m.visitMethodInsn(INVOKESTATIC, owner, "outerFieldName", "(Ljava/lang/Object;)Ljava/lang/String;", false);
        m.visitVarInsn(ALOAD, 2);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
        m.visitJumpInsn(IFEQ, next);
        m.visitInsn(ICONST_1);
        m.visitInsn(IRETURN);
        m.visitLabel(next);
        m.visitIincInsn(4, 1);
        m.visitJumpInsn(GOTO, loop);
        m.visitLabel(exit);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();
    }

    private static byte[] plainNonReflectiveClassBytes() {
        var cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(V17, ACC_PUBLIC, "sample/PlainCaller", null, "java/lang/Object", null);
        emitDefaultCtor(cw);

        var m = cw.visitMethod(ACC_PUBLIC, "matches", "(Ljava/lang/Object;Lsample/NamedEntity;Ljava/lang/String;)Z", null, null);
        m.visitCode();
        Label mismatch = new Label();
        m.visitLdcInsn(Type.getType(String.class));
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "isInstance", "(Ljava/lang/Object;)Z", false);
        m.visitJumpInsn(IFEQ, mismatch);
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;", false);
        m.visitVarInsn(ALOAD, 3);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
        m.visitJumpInsn(IFEQ, mismatch);
        m.visitVarInsn(ALOAD, 2);
        m.visitMethodInsn(INVOKEVIRTUAL, "sample/NamedEntity", "getName", "()Ljava/lang/String;", false);
        m.visitVarInsn(ALOAD, 3);
        m.visitMethodInsn(INVOKESTATIC, "java/util/Objects", "equals", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false);
        m.visitInsn(IRETURN);
        m.visitLabel(mismatch);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitMaxs(0, 0);
        m.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] largeNonReflectiveClassBytes(String internalName, boolean includeReflectiveMethod) {
        var cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(V17, ACC_PUBLIC, internalName, null, "java/lang/Object", null);
        emitDefaultCtor(cw);

        if (includeReflectiveMethod) {
            var rf = cw.visitMethod(ACC_PUBLIC, "hasReflectiveField", "(Ljava/lang/reflect/Field;Ljava/lang/String;)Z", null, null);
            rf.visitCode();
            rf.visitVarInsn(ALOAD, 1);
            rf.visitMethodInsn(INVOKEVIRTUAL, "java/lang/reflect/Field", "getName", "()Ljava/lang/String;", false);
            rf.visitVarInsn(ALOAD, 2);
            rf.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
            rf.visitInsn(IRETURN);
            rf.visitMaxs(0, 0);
            rf.visitEnd();
        }

        var big = cw.visitMethod(ACC_PUBLIC, "largeNonReflective", "(Lsample/NamedEntity;Ljava/lang/String;)I", null, null);
        big.visitCode();
        big.visitInsn(ICONST_0);
        big.visitVarInsn(ISTORE, 3);
        // 串联大量 try-catch 与分支并在块内调用非反射 getName 和 String.equals，触发流分析时会显著拉高开销。
        for (int i = 0; i < 120; i++) {
            Label tryStart = new Label();
            Label tryEnd = new Label();
            Label catchStart = new Label();
            Label next = new Label();
            big.visitTryCatchBlock(tryStart, tryEnd, catchStart, "java/lang/RuntimeException");
            big.visitLabel(tryStart);
            big.visitVarInsn(ALOAD, 1);
            big.visitMethodInsn(INVOKEVIRTUAL, "sample/NamedEntity", "getName", "()Ljava/lang/String;", false);
            big.visitVarInsn(ALOAD, 2);
            big.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
            big.visitJumpInsn(IFEQ, tryEnd);
            big.visitIincInsn(3, 1);
            big.visitLabel(tryEnd);
            big.visitJumpInsn(GOTO, next);
            big.visitLabel(catchStart);
            big.visitInsn(POP);
            big.visitIincInsn(3, -1);
            big.visitLabel(next);
        }
        big.visitVarInsn(ILOAD, 3);
        big.visitInsn(IRETURN);
        big.visitMaxs(0, 0);
        big.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static byte[] nonGetNameCachedHandleClassBytes() {
        String owner = "sample/NonGetNameHandle";
        var cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES | ClassWriter.COMPUTE_MAXS);
        cw.visit(V17, ACC_PUBLIC, owner, null, "java/lang/Object", null);
        cw.visitField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, "lowerHandle", "Ljava/lang/invoke/MethodHandle;", null, null).visitEnd();
        emitDefaultCtor(cw);

        var clinit = cw.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        Label tryStart = new Label();
        Label tryEnd = new Label();
        Label catchStart = new Label();
        Label done = new Label();
        clinit.visitTryCatchBlock(tryStart, tryEnd, catchStart, "java/lang/Throwable");
        clinit.visitLabel(tryStart);
        clinit.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
        clinit.visitLdcInsn(Type.getType(String.class));
        clinit.visitLdcInsn("toLowerCase");
        clinit.visitLdcInsn(Type.getType(String.class));
        clinit.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodType", "methodType", "(Ljava/lang/Class;)Ljava/lang/invoke/MethodType;", false);
        clinit.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findVirtual",
                "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;", false);
        clinit.visitFieldInsn(PUTSTATIC, owner, "lowerHandle", "Ljava/lang/invoke/MethodHandle;");
        clinit.visitLabel(tryEnd);
        clinit.visitJumpInsn(GOTO, done);
        clinit.visitLabel(catchStart);
        clinit.visitVarInsn(ASTORE, 0);
        clinit.visitTypeInsn(NEW, "java/lang/ExceptionInInitializerError");
        clinit.visitInsn(DUP);
        clinit.visitVarInsn(ALOAD, 0);
        clinit.visitMethodInsn(INVOKESPECIAL, "java/lang/ExceptionInInitializerError", "<init>", "(Ljava/lang/Throwable;)V", false);
        clinit.visitInsn(ATHROW);
        clinit.visitLabel(done);
        clinit.visitInsn(RETURN);
        clinit.visitMaxs(0, 0);
        clinit.visitEnd();

        var check = cw.visitMethod(ACC_PUBLIC, "check", "(Ljava/lang/String;Ljava/lang/String;)Z", null, new String[] {"java/lang/Throwable"});
        check.visitCode();
        check.visitFieldInsn(GETSTATIC, owner, "lowerHandle", "Ljava/lang/invoke/MethodHandle;");
        check.visitVarInsn(ALOAD, 1);
        check.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invoke", "(Ljava/lang/String;)Ljava/lang/String;", false);
        check.visitVarInsn(ALOAD, 2);
        check.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "equals", "(Ljava/lang/Object;)Z", false);
        check.visitInsn(IRETURN);
        check.visitMaxs(0, 0);
        check.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    @Test
    void repairsMalformedStackMapTableOnNormalizeAndSkipsSignedOnlyMode() {
        var cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(V1_7, ACC_PUBLIC, "example/BrokenFrame", null, "java/lang/Object", null);
        var ctor = cw.visitMethod(ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(ALOAD, 0);
        ctor.visitMethodInsn(INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(RETURN);
        ctor.visitMaxs(1, 1);
        ctor.visitEnd();

        var m = cw.visitMethod(ACC_PUBLIC | ACC_STATIC, "loop", "(I)I", null, null);
        var start = new Label();
        var done = new Label();
        m.visitCode();
        m.visitInsn(ICONST_0);
        m.visitVarInsn(ISTORE, 1);
        m.visitLabel(start);
        m.visitVarInsn(ILOAD, 1);
        m.visitVarInsn(ILOAD, 0);
        m.visitJumpInsn(IF_ICMPGE, done);
        m.visitIincInsn(1, 1);
        m.visitJumpInsn(GOTO, start);
        m.visitLabel(done);
        m.visitVarInsn(ILOAD, 1);
        m.visitInsn(IRETURN);
        m.visitMaxs(2, 2);
        m.visitEnd();
        cw.visitEnd();

        byte[] corrupted = corruptLastStackMapTableByte(cw.toByteArray(), (byte) 0xC8);
        assertThrows(IllegalArgumentException.class, () -> parse(corrupted));

        byte[] repaired = ObfClasses.normalize(corrupted);
        assertNotSame(corrupted, repaired);
        assertDoesNotThrow(() -> parse(repaired));

        var loader = new MemoryLoader(Map.of("example.BrokenFrame", repaired));
        assertDoesNotThrow(() -> loader.loadAndResolve("example.BrokenFrame"));

        byte[] signedPass = ObfClasses.normalizeMembersOnly("example/BrokenFrame", corrupted);
        assertSame(corrupted, signedPass);
    }

    @Test
    void stripsMalformedStackMapTableFromJava5Class() {
        var cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(V1_7, ACC_PUBLIC, "example/LegacyFrame", null, "java/lang/Object", null);
        var m = cw.visitMethod(ACC_PUBLIC | ACC_STATIC, "id", "(I)I", null, null);
        var positive = new Label();
        m.visitCode();
        m.visitVarInsn(ILOAD, 0);
        m.visitJumpInsn(IFGE, positive);
        m.visitInsn(ICONST_0);
        m.visitInsn(IRETURN);
        m.visitLabel(positive);
        m.visitVarInsn(ILOAD, 0);
        m.visitInsn(IRETURN);
        m.visitMaxs(1, 1);
        m.visitEnd();
        cw.visitEnd();

        byte[] corrupted = corruptLastStackMapTableByte(cw.toByteArray(), (byte) 0xC8);
        // 改写 major_version 为 Java 5 (49)
        corrupted[6] = 0;
        corrupted[7] = 49;

        byte[] repaired = ObfClasses.normalize(corrupted);
        assertNotSame(corrupted, repaired);
        assertEquals(-1, indexOfAscii(repaired, "StackMapTable"));
        assertDoesNotThrow(() -> parse(repaired));
        var loader = new MemoryLoader(Map.of("example.LegacyFrame", repaired));
        assertDoesNotThrow(() -> loader.loadAndResolve("example.LegacyFrame"));
    }

    @Test
    void handlesMalformedLocalVariableTableOnNormalize() {
        var cleanCw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cleanCw.visit(V1_8, ACC_PUBLIC, "example/BrokenLvtClean", null, "java/lang/Object", null);
        var cleanMethod = cleanCw.visitMethod(ACC_PUBLIC | ACC_STATIC, "id", "(I)I", null, null);
        var start = new Label();
        var end = new Label();
        cleanMethod.visitCode();
        cleanMethod.visitLabel(start);
        cleanMethod.visitVarInsn(ILOAD, 0);
        cleanMethod.visitInsn(IRETURN);
        cleanMethod.visitLabel(end);
        cleanMethod.visitLocalVariable("v", "I", null, start, end, 0);
        cleanMethod.visitMaxs(0, 0);
        cleanMethod.visitEnd();
        cleanCw.visitEnd();

        byte[] cleanCorrupted = corruptLocalVariableTableStartPc(cleanCw.toByteArray(), 65459);
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> parse(cleanCorrupted));
        // 无需成员名改写时，探针阶段改用 SKIP_DEBUG 后原样返回不抛异常。
        assertSame(cleanCorrupted, ObfClasses.normalize(cleanCorrupted));

        var invalidCw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        invalidCw.visit(V1_8, ACC_PUBLIC, "example/BrokenLvtInvalid", null, "java/lang/Object", null);
        var badMethod = invalidCw.visitMethod(ACC_PUBLIC | ACC_STATIC, "bad.name", "(I)I", null, null);
        var bStart = new Label();
        var bEnd = new Label();
        badMethod.visitCode();
        badMethod.visitLabel(bStart);
        badMethod.visitVarInsn(ILOAD, 0);
        badMethod.visitInsn(IRETURN);
        badMethod.visitLabel(bEnd);
        badMethod.visitLocalVariable("v", "I", null, bStart, bEnd, 0);
        badMethod.visitMaxs(0, 0);
        badMethod.visitEnd();
        invalidCw.visitEnd();

        byte[] invalidCorrupted = corruptLocalVariableTableStartPc(invalidCw.toByteArray(), 65459);
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> parse(invalidCorrupted));
        byte[] normalized = ObfClasses.normalize(invalidCorrupted);
        assertNotSame(invalidCorrupted, normalized);
        ClassNode parsed = parse(normalized);
        assertEquals(ObfClasses.memberName("bad.name", true), parsed.methods.getFirst().name);
        var loader = new MemoryLoader(Map.of("example.BrokenLvtInvalid", normalized));
        assertDoesNotThrow(() -> loader.loadAndResolve("example.BrokenLvtInvalid"));
    }

    private static byte[] corruptLocalVariableTableStartPc(byte[] bytes, int badStartPc) {
        byte[] copy = bytes.clone();
        int cpCount = ((copy[8] & 0xFF) << 8) | (copy[9] & 0xFF);
        String[] utf8 = new String[cpCount];
        int pos = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = copy[pos++] & 0xFF;
            switch (tag) {
                case 1 -> {
                    int len = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
                    pos += 2;
                    utf8[i] = new String(copy, pos, len, java.nio.charset.StandardCharsets.UTF_8);
                    pos += len;
                }
                case 7, 8, 16, 19, 20 -> pos += 2;
                case 15 -> pos += 3;
                case 3, 4, 9, 10, 11, 12, 17, 18 -> pos += 4;
                case 5, 6 -> {
                    pos += 8;
                    i++;
                }
                default -> throw new AssertionError("Unknown constant pool tag: " + tag);
            }
        }
        pos += 6;
        int interfacesCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
        pos += 2 + interfacesCount * 2;
        int fieldsCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
        pos += 2;
        for (int i = 0; i < fieldsCount; i++) {
            pos += 6;
            int attrCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
            pos += 2;
            for (int a = 0; a < attrCount; a++) {
                int len = ((copy[pos + 2] & 0xFF) << 24) | ((copy[pos + 3] & 0xFF) << 16)
                        | ((copy[pos + 4] & 0xFF) << 8) | (copy[pos + 5] & 0xFF);
                pos += 6 + len;
            }
        }
        int methodsCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
        pos += 2;
        for (int i = 0; i < methodsCount; i++) {
            pos += 6;
            int attrCount = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
            pos += 2;
            for (int a = 0; a < attrCount; a++) {
                int nameIdx = ((copy[pos] & 0xFF) << 8) | (copy[pos + 1] & 0xFF);
                int attrLen = ((copy[pos + 2] & 0xFF) << 24) | ((copy[pos + 3] & 0xFF) << 16)
                        | ((copy[pos + 4] & 0xFF) << 8) | (copy[pos + 5] & 0xFF);
                pos += 6;
                if ("Code".equals(utf8[nameIdx])) {
                    int cpos = pos + 4;
                    int codeLen = ((copy[cpos] & 0xFF) << 24) | ((copy[cpos + 1] & 0xFF) << 16)
                            | ((copy[cpos + 2] & 0xFF) << 8) | (copy[cpos + 3] & 0xFF);
                    cpos += 4 + codeLen;
                    int exLen = ((copy[cpos] & 0xFF) << 8) | (copy[cpos + 1] & 0xFF);
                    cpos += 2 + exLen * 8;
                    int subAttrs = ((copy[cpos] & 0xFF) << 8) | (copy[cpos + 1] & 0xFF);
                    cpos += 2;
                    for (int s = 0; s < subAttrs; s++) {
                        int subName = ((copy[cpos] & 0xFF) << 8) | (copy[cpos + 1] & 0xFF);
                        int subLen = ((copy[cpos + 2] & 0xFF) << 24) | ((copy[cpos + 3] & 0xFF) << 16)
                                | ((copy[cpos + 4] & 0xFF) << 8) | (copy[cpos + 5] & 0xFF);
                        cpos += 6;
                        if ("LocalVariableTable".equals(utf8[subName])) {
                            copy[cpos + 2] = (byte) ((badStartPc >>> 8) & 0xFF);
                            copy[cpos + 3] = (byte) (badStartPc & 0xFF);
                            return copy;
                        }
                        cpos += subLen;
                    }
                }
                pos += attrLen;
            }
        }
        throw new AssertionError("未定位到 LocalVariableTable 属性");
    }

    private static byte[] corruptLastStackMapTableByte(byte[] bytes, byte invalidFrameType) {
        byte[] copy = bytes.clone();
        int smtUtf8 = indexOfAscii(copy, "StackMapTable");
        assertTrue(smtUtf8 > 0);
        // 类末最后 2 字节是 class attributes_count(0)，此前紧邻 StackMapTable 属性载荷；
        // 从后向前查找合法的 StackMapTable 属性头（u4 length + u2 num_entries + payload == 尾部位置）。
        int end = copy.length - 2;
        for (int lenPos = end - 7; lenPos > smtUtf8; lenPos--) {
            int attrLen = ((copy[lenPos] & 0xFF) << 24)
                    | ((copy[lenPos + 1] & 0xFF) << 16)
                    | ((copy[lenPos + 2] & 0xFF) << 8)
                    | (copy[lenPos + 3] & 0xFF);
            if (lenPos + 4 + attrLen == end && attrLen >= 3) {
                copy[lenPos + 6] = invalidFrameType;
                return copy;
            }
        }
        throw new AssertionError("未定位到 StackMapTable 属性载荷");
    }

    private static int indexOfAscii(byte[] data, String ascii) {
        byte[] needle = ascii.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        outer : for (int i = 0; i <= data.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static boolean callsComparisonHelper(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call
                    && ObfReflectionNames.INTERNAL_NAME.equals(call.owner)
                    && "comparison".equals(call.name)) {
                return true;
            }
        }
        return false;
    }

    private static ClassNode parse(byte[] bytes) {
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        return node;
    }

    private static final class MemoryLoader extends ClassLoader {

        private final Map<String, byte[]> classes;

        MemoryLoader(Map<String, byte[]> classes) {
            super(ObfClassesTest.class.getClassLoader());
            this.classes = classes;
        }

        Class<?> loadAndResolve(String name) throws ClassNotFoundException {
            Class<?> loaded = loadClass(name);
            resolveClass(loaded);
            return loaded;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = classes.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }

    }

}
