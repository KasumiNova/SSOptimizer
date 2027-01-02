package github.kasuminova.ssoptimizer.common.util;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MethodOverrideClassifierTest {

    private static final String BASE = "com/fs/starfarer/api/combat/BaseHullMod";
    private static final String NAME = "advanceInCombat";
    private static final String DESC = "(Lcom/fs/starfarer/api/combat/ShipAPI;F)V";

    @Test
    void inheritedEmptyBaseMethodIsInactive() {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("mod/PlainHullMod", buildClass("mod/PlainHullMod", BASE, false, false));
        classes.put("mod/DeepPlainHullMod", buildClass("mod/DeepPlainHullMod", "mod/PlainHullMod", false, false));

        assertFalse(MethodOverrideClassifier.hasNonEmptyOverride(
                "mod/PlainHullMod", BASE, NAME, DESC, classes::get));
        assertFalse(MethodOverrideClassifier.hasNonEmptyOverride(
                "mod/DeepPlainHullMod", BASE, NAME, DESC, classes::get));
    }

    @Test
    void explicitEmptyReturnOverrideIsInactive() {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("mod/ActiveParent", buildClass("mod/ActiveParent", BASE, true, true));
        classes.put("mod/EmptyOverride", buildClass("mod/EmptyOverride", "mod/ActiveParent", true, false));

        assertTrue(MethodOverrideClassifier.hasNonEmptyOverride(
                "mod/ActiveParent", BASE, NAME, DESC, classes::get));
        assertFalse(MethodOverrideClassifier.hasNonEmptyOverride(
                "mod/EmptyOverride", BASE, NAME, DESC, classes::get));
    }

    @Test
    void nonEmptyOverrideAnywhereInHierarchyIsActive() {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("mod/ActiveParent", buildClass("mod/ActiveParent", BASE, true, true));
        classes.put("mod/ChildWithoutOverride", buildClass("mod/ChildWithoutOverride", "mod/ActiveParent", false, false));

        assertTrue(MethodOverrideClassifier.hasNonEmptyOverride(
                "mod/ChildWithoutOverride", BASE, NAME, DESC, classes::get));
    }

    @Test
    void missingBytecodeOrDirectInterfaceImplFallsBackConservativelyToActive() {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("mod/DirectInterfaceImpl", buildClass("mod/DirectInterfaceImpl", "java/lang/Object", false, false));

        assertTrue(MethodOverrideClassifier.hasNonEmptyOverride(
                "mod/DynamicJaninoScript", BASE, NAME, DESC, classes::get));
        assertTrue(MethodOverrideClassifier.hasNonEmptyOverride(
                "mod/DirectInterfaceImpl", BASE, NAME, DESC, classes::get));
    }

    private static byte[] buildClass(final String internalName,
                                     final String superInternalName,
                                     final boolean declareMethod,
                                     final boolean nonEmptyBody) {
        final ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, superInternalName, null);
        if (declareMethod) {
            final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, NAME, DESC, null, null);
            mv.visitCode();
            if (nonEmptyBody) {
                mv.visitVarInsn(Opcodes.ALOAD, 1);
                mv.visitInsn(Opcodes.POP);
            }
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(1, 3);
            mv.visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

}
