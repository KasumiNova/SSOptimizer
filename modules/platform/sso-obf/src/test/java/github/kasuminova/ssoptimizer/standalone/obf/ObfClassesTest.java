package github.kasuminova.ssoptimizer.standalone.obf;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import static org.objectweb.asm.Opcodes.*;
import static org.junit.jupiter.api.Assertions.*;

class ObfClassesTest {
    private static final String TARGET = "sample/GameTarget";
    private static final String PUBLIC_FIELD = "Object.super";
    private static final String PRIVATE_FIELD = "if.super$interface";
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
                "sample.DynamicCaller", callerNormalized
        ));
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
                "sample.MemberComparator", comparatorNormalized
        ));
        Class<?> targetClass = loader.loadClass(TARGET.replace('/', '.'));
        MemberComparatorApi comparator = instantiate(loader, "sample.MemberComparator", MemberComparatorApi.class);

        assertTrue(comparator.hasFieldViaEquals(targetClass, PRIVATE_FIELD));
        assertFalse(comparator.hasFieldViaEquals(targetClass, "missing.field"));
        assertTrue(comparator.hasFieldViaObjectsEquals(targetClass, PUBLIC_FIELD));
        assertTrue(comparator.hasFieldViaRightEquals(targetClass, PRIVATE_FIELD));
        assertFalse(comparator.hasFieldViaRightEquals(targetClass, "missing.field"));
        assertTrue(comparator.hasMethodViaCachedHandle(targetClass, PRIVATE_METHOD));
        assertFalse(comparator.hasMethodViaCachedHandle(targetClass, "missing.method"));
    }

    @Test
    void removesInvalidOrphanPoolReferencesAndRepairsLocalNames() {
        var writer = new ClassWriter(0);
        writer.visit(V17, ACC_PUBLIC, "sample/Debug", null, "java/lang/Object", null);
        writer.newMethod(TARGET, PUBLIC_FIELD, "()V", false);
        var method = writer.visitMethod(ACC_PUBLIC | ACC_STATIC, "run", "(I)V", null, null);
        Label begin = new Label(), end = new Label();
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
                new String[]{Type.getInternalName(DynamicCallerApi.class)});

        emitDefaultCtor(cw);

        var newTarget = cw.visitMethod(ACC_PUBLIC, "newTarget", "()Ljava/lang/Object;", null, null);
        newTarget.visitCode();
        newTarget.visitTypeInsn(NEW, TARGET);
        newTarget.visitInsn(DUP);
        newTarget.visitMethodInsn(INVOKESPECIAL, TARGET, "<init>", "()V", false);
        newTarget.visitInsn(ARETURN);
        newTarget.visitMaxs(0, 0);
        newTarget.visitEnd();

        var setDynamic = cw.visitMethod(ACC_PUBLIC, "setDynamic", "(Ljava/lang/Object;ZLjava/lang/String;)Ljava/lang/String;", null, new String[]{"java/lang/Throwable"});
        setDynamic.visitCode();
        setDynamic.visitVarInsn(ALOAD, 1);
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        setDynamic.visitVarInsn(ASTORE, 4);
        Label nonBeam = new Label(), fieldReady = new Label();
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
        setDynamic.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "privateLookupIn", "(Ljava/lang/Class;Ljava/lang/invoke/MethodHandles$Lookup;)Ljava/lang/invoke/MethodHandles$Lookup;", false);
        setDynamic.visitVarInsn(ASTORE, 6);
        Label tryStart = new Label(), tryEnd = new Label(), catchStart = new Label(), haveSetter = new Label();
        setDynamic.visitTryCatchBlock(tryStart, tryEnd, catchStart, "java/lang/NoSuchFieldException");
        setDynamic.visitLabel(tryStart);
        setDynamic.visitVarInsn(ALOAD, 6);
        setDynamic.visitVarInsn(ALOAD, 4);
        setDynamic.visitVarInsn(ALOAD, 5);
        setDynamic.visitIntInsn(BIPUSH, '.');
        setDynamic.visitIntInsn(BIPUSH, '_');
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/String", "replace", "(CC)Ljava/lang/String;", false);
        setDynamic.visitLdcInsn(Type.getType(String.class));
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findSetter", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;", false);
        setDynamic.visitVarInsn(ASTORE, 7);
        setDynamic.visitLabel(tryEnd);
        setDynamic.visitJumpInsn(GOTO, haveSetter);
        setDynamic.visitLabel(catchStart);
        setDynamic.visitInsn(POP);
        setDynamic.visitVarInsn(ALOAD, 6);
        setDynamic.visitVarInsn(ALOAD, 4);
        setDynamic.visitVarInsn(ALOAD, 5);
        setDynamic.visitLdcInsn(Type.getType(String.class));
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findSetter", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;", false);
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
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findGetter", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/invoke/MethodHandle;", false);
        setDynamic.visitVarInsn(ALOAD, 1);
        setDynamic.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invoke", "(Ljava/lang/Object;)Ljava/lang/String;", false);
        setDynamic.visitInsn(ARETURN);
        setDynamic.visitMaxs(0, 0);
        setDynamic.visitEnd();

        var readPublic = cw.visitMethod(ACC_PUBLIC, "readPublicField", "(Ljava/lang/Object;Ljava/lang/String;)I", null, new String[]{"java/lang/Throwable"});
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

        var missingMsg = cw.visitMethod(ACC_PUBLIC, "publicFieldMissingMessage", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", null, null);
        missingMsg.visitCode();
        Label mTryStart = new Label(), mTryEnd = new Label(), mCatch = new Label();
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

        var indirectField = cw.visitMethod(ACC_PUBLIC, "indirectDeclaredField", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/reflect/Field;", null, new String[]{"java/lang/Throwable"});
        indirectField.visitCode();
        indirectField.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodHandles", "lookup", "()Ljava/lang/invoke/MethodHandles$Lookup;", false);
        indirectField.visitLdcInsn(Type.getType(Class.class));
        indirectField.visitLdcInsn("getDeclaredField");
        indirectField.visitLdcInsn(Type.getType(Field.class));
        indirectField.visitLdcInsn(Type.getType(String.class));
        indirectField.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodType", "methodType", "(Ljava/lang/Class;Ljava/lang/Class;)Ljava/lang/invoke/MethodType;", false);
        indirectField.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findVirtual", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;", false);
        indirectField.visitVarInsn(ALOAD, 1);
        indirectField.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        indirectField.visitVarInsn(ALOAD, 2);
        indirectField.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invoke", "(Ljava/lang/Class;Ljava/lang/String;)Ljava/lang/reflect/Field;", false);
        indirectField.visitInsn(ARETURN);
        indirectField.visitMaxs(0, 0);
        indirectField.visitEnd();

        var indirectMethod = cw.visitMethod(ACC_PUBLIC, "indirectDeclaredMethod", "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/reflect/Method;", null, new String[]{"java/lang/Throwable"});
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
        indirectMethod.visitMethodInsn(INVOKESTATIC, "java/lang/invoke/MethodType", "methodType", "(Ljava/lang/Class;Ljava/lang/Class;[Ljava/lang/Class;)Ljava/lang/invoke/MethodType;", false);
        indirectMethod.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findVirtual", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;", false);
        indirectMethod.visitVarInsn(ALOAD, 1);
        indirectMethod.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        indirectMethod.visitVarInsn(ALOAD, 2);
        indirectMethod.visitInsn(ICONST_0);
        indirectMethod.visitTypeInsn(ANEWARRAY, "java/lang/Class");
        indirectMethod.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invoke", "(Ljava/lang/Class;Ljava/lang/String;[Ljava/lang/Class;)Ljava/lang/reflect/Method;", false);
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
                new String[]{Type.getInternalName(MemberComparatorApi.class)});
        cw.visitField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, "methodClass", "Ljava/lang/Class;", null, null).visitEnd();
        cw.visitField(ACC_PRIVATE | ACC_STATIC | ACC_FINAL, "methodNameHandle", "Ljava/lang/invoke/MethodHandle;", null, null).visitEnd();

        emitDefaultCtor(cw);

        var clinit = cw.visitMethod(ACC_STATIC, "<clinit>", "()V", null, null);
        clinit.visitCode();
        Label tryStart = new Label(), tryEnd = new Label(), catchStart = new Label(), done = new Label();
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
        clinit.visitMethodInsn(INVOKEVIRTUAL, "java/lang/invoke/MethodHandles$Lookup", "findVirtual", "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;", false);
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

        var m = cw.visitMethod(ACC_PUBLIC, "hasMethodViaCachedHandle", "(Ljava/lang/Class;Ljava/lang/String;)Z", null, new String[]{"java/lang/Throwable"});
        m.visitCode();
        m.visitVarInsn(ALOAD, 1);
        m.visitMethodInsn(INVOKEVIRTUAL, "java/lang/Class", "getDeclaredMethods", "()[Ljava/lang/reflect/Method;", false);
        m.visitVarInsn(ASTORE, 3);
        m.visitInsn(ICONST_0);
        m.visitVarInsn(ISTORE, 4);
        Label loop = new Label(), exit = new Label(), next = new Label();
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
        Label loop = new Label(), exit = new Label(), next = new Label();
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

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = classes.get(name);
            if (bytes == null) throw new ClassNotFoundException(name);
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
