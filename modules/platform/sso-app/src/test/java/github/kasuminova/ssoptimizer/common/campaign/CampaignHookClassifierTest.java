package github.kasuminova.ssoptimizer.common.campaign;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CampaignHookClassifierTest {
    private static final String BASE = CampaignHookClassifier.BASE_HULL_MOD_INTERNAL;
    private static final String NAME = CampaignHookClassifier.HULL_MOD_ADVANCE_NAME;
    private static final String DESC = CampaignHookClassifier.HULL_MOD_ADVANCE_DESC;

    @Test
    void inheritedEmptyBaseMethodIsInactive() {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("mod/PlainHullMod", buildClass("mod/PlainHullMod", BASE, false, false));
        classes.put("mod/DeepPlainHullMod", buildClass("mod/DeepPlainHullMod", "mod/PlainHullMod", false, false));

        assertFalse(CampaignHookClassifier.hasNonEmptyOverride(
                "mod/PlainHullMod", BASE, NAME, DESC, classes::get));
        assertFalse(CampaignHookClassifier.hasNonEmptyOverride(
                "mod/DeepPlainHullMod", BASE, NAME, DESC, classes::get));
    }

    @Test
    void explicitEmptyReturnOverrideIsInactive() {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("mod/ActiveParent", buildClass("mod/ActiveParent", BASE, true, true));
        classes.put("mod/EmptyOverride", buildClass("mod/EmptyOverride", "mod/ActiveParent", true, false));

        assertTrue(CampaignHookClassifier.hasNonEmptyOverride(
                "mod/ActiveParent", BASE, NAME, DESC, classes::get));
        assertFalse(CampaignHookClassifier.hasNonEmptyOverride(
                "mod/EmptyOverride", BASE, NAME, DESC, classes::get));
    }

    @Test
    void nonEmptyOverrideAnywhereInHierarchyIsActive() {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("mod/ActiveParent", buildClass("mod/ActiveParent", BASE, true, true));
        classes.put("mod/ChildWithoutOverride", buildClass("mod/ChildWithoutOverride", "mod/ActiveParent", false, false));

        assertTrue(CampaignHookClassifier.hasNonEmptyOverride(
                "mod/ChildWithoutOverride", BASE, NAME, DESC, classes::get));
    }

    @Test
    void missingBytecodeOrDirectInterfaceImplFallsBackConservativelyToActive() {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("mod/DirectInterfaceImpl", buildClass("mod/DirectInterfaceImpl", "java/lang/Object", false, false));

        assertTrue(CampaignHookClassifier.hasNonEmptyOverride(
                "mod/DynamicJaninoScript", BASE, NAME, DESC, classes::get));
        assertTrue(CampaignHookClassifier.hasNonEmptyOverride(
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
