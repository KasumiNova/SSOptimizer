package github.kasuminova.ssoptimizer.asm.combat;

import github.kasuminova.ssoptimizer.bootstrap.AsmClassProcessor;
import github.kasuminova.ssoptimizer.bootstrap.AsmCommonSuperClassResolver;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.HashMap;
import java.util.Map;

/**
 * 将 {@code MutableStat} 与 {@code StatBonus} 内部的 {@code LinkedHashMap} 字段替换为紧凑有序映射
 * （{@code CompactStatModMap} / {@code SyncCompactStatModMap}），并织入 {@code CompactStatMapOwner}
 * 桥方法与静态委托桩，同时取消 {@code MutableStatWithTempMods} 构造期空 {@code tempMods} 预分配。
 * 由于需要修改原版私有字段描述符并统一替换其内部方法实现，Mixin 无法表达，故使用 ASM 处理器。
 */
public final class CompactStatMapProcessor implements AsmClassProcessor {

    // sso-audit:ignore-field-alignment
    public static final String MUTABLE_STAT                = "com/fs/starfarer/api/combat/MutableStat";
    public static final String STAT_BONUS                  = "com/fs/starfarer/api/combat/StatBonus";
    public static final String MUTABLE_STAT_WITH_TEMP_MODS = "com/fs/starfarer/api/combat/MutableStatWithTempMods";

    private static final Logger LOGGER = Logger.getLogger(CompactStatMapProcessor.class);

    private static final String STAT_MOD_DESC   = "Lcom/fs/starfarer/api/combat/MutableStat$StatMod;";
    private static final String TEMP_STAT_MOD   = "com/fs/starfarer/api/combat/MutableStatWithTempMods$TemporaryStatMod";
    private static final String LINKED_HASH_MAP = "java/util/LinkedHashMap";

    private static final String OWNER_IFACE      = "github/kasuminova/ssoptimizer/common/combat/stat/CompactStatMapOwner";
    private static final String OWNER_DESC       = "L" + OWNER_IFACE + ";";
    private static final String COMPACT_MAP      = "github/kasuminova/ssoptimizer/common/combat/stat/CompactStatModMap";
    private static final String COMPACT_MAP_DESC = "L" + COMPACT_MAP + ";";
    private static final String SYNC_MAP         = "github/kasuminova/ssoptimizer/common/combat/stat/SyncCompactStatModMap";
    private static final String SYNC_MAP_DESC    = "L" + SYNC_MAP + ";";

    private static final String OPS = "github/kasuminova/ssoptimizer/common/combat/stat/CompactStatOps";

    private static final String LINKED_HASH_MAP_DESC = "Ljava/util/LinkedHashMap;";
    private static final String HASH_MAP_DESC        = "Ljava/util/HashMap;";
    private static final String STRING_DESC          = "Ljava/lang/String;";
    private static final String OBJECT_DESC          = "Ljava/lang/Object;";

    @Override
    public byte @Nullable [] process(final byte[] classfileBuffer) {
        final ClassReader reader = new ClassReader(classfileBuffer);
        final String className = reader.getClassName();
        if (!MUTABLE_STAT.equals(className)
                && !STAT_BONUS.equals(className)
                && !MUTABLE_STAT_WITH_TEMP_MODS.equals(className)) {
            return null;
        }

        final ClassNode classNode = new ClassNode();
        reader.accept(classNode, 0);

        final boolean modified;
        if (MUTABLE_STAT.equals(className)) {
            modified = transformMutableStat(classNode);
        } else if (STAT_BONUS.equals(className)) {
            modified = transformStatBonus(classNode);
        } else {
            modified = transformMutableStatWithTempMods(classNode);
        }
        if (!modified) {
            return null;
        }

        final ClassWriter writer = AsmCommonSuperClassResolver.newClassWriter(ClassWriter.COMPUTE_FRAMES);
        classNode.accept(writer);
        return writer.toByteArray();
    }

    private static boolean transformMutableStat(final ClassNode cn) {
        final Map<String, FieldNode> fields = indexFields(cn);
        final FieldNode flatMods = getLinkedMapField(fields, "flatMods");
        final FieldNode percentMods = getLinkedMapField(fields, "percentMods");
        final FieldNode multMods = getLinkedMapField(fields, "multMods");
        if (flatMods == null || percentMods == null || multMods == null) {
            LOGGER.error("[SSOptimizer] MutableStat 字段结构不匹配，跳过紧凑映射改写");
            return false;
        }

        ensureOwnerInterface(cn);
        rewriteFieldType(flatMods, COMPACT_MAP_DESC, false);
        rewriteFieldType(percentMods, COMPACT_MAP_DESC, false);
        rewriteFieldType(multMods, COMPACT_MAP_DESC, false);

        final Map<String, MethodNode> methods = indexMethods(cn);
        replaceMethod(methods, "readResolve", "()" + OBJECT_DESC, CompactStatMapProcessor::emitMutableStatReadResolve);
        replaceMethod(methods, "createCopy", "()L" + MUTABLE_STAT + ";",
                mv -> emitUnaryReturn(mv, "createMutableStatCopy", "(L" + MUTABLE_STAT + ";)L" + MUTABLE_STAT + ";", Opcodes.ARETURN));
        replaceCommonStatMethods(methods, MUTABLE_STAT, "getFlatMods", "getPercentMods", "getMultMods",
                "getFlatStatMod", "getPercentStatMod", "getMultStatMod");
        replaceMethod(methods, "computeMultMod", "()F",
                mv -> emitUnaryReturn(mv, "computeMultMod", "(" + OWNER_DESC + ")F", Opcodes.FRETURN));
        replaceMethod(methods, "recompute", "()V",
                mv -> emitFusedRecompute(mv, MUTABLE_STAT, COMPACT_MAP_DESC,
                        "flatMods", "percentMods", "multMods"));

        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$getMapSlot", "(IZ)" + COMPACT_MAP_DESC,
                mv -> emitMutableStatGetMapSlot(mv, "flatMods", "percentMods", "multMods"));
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$markDirtyFromMapView", "()V",
                CompactStatMapProcessor::emitMutableStatMarkDirty);
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$needsRecompute", "()Z",
                mv -> emitNeedsRecomputeGetter(mv, MUTABLE_STAT));
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$clearMapSlots", "()V",
                CompactStatMapProcessor::emitMutableStatClearSlots);
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$applyRecomputed", "(FFF)V",
                CompactStatMapProcessor::emitMutableStatApplyRecomputed);
        return true;
    }

    private static boolean transformStatBonus(final ClassNode cn) {
        final Map<String, FieldNode> fields = indexFields(cn);
        final FieldNode flatBonuses = getLinkedMapField(fields, "flatBonuses");
        final FieldNode percentBonuses = getLinkedMapField(fields, "percentBonuses");
        final FieldNode multBonuses = getLinkedMapField(fields, "multBonuses");
        if (flatBonuses == null || percentBonuses == null || multBonuses == null) {
            LOGGER.error("[SSOptimizer] StatBonus 字段结构不匹配，跳过紧凑映射改写");
            return false;
        }

        ensureOwnerInterface(cn);
        rewriteFieldType(flatBonuses, SYNC_MAP_DESC, true);
        rewriteFieldType(percentBonuses, SYNC_MAP_DESC, true);
        rewriteFieldType(multBonuses, SYNC_MAP_DESC, true);

        final Map<String, MethodNode> methods = indexMethods(cn);
        replaceMethod(methods, "readResolve", "()" + OBJECT_DESC, CompactStatMapProcessor::emitReturnThis);
        replaceMethod(methods, "equals", "(" + OBJECT_DESC + ")Z", CompactStatMapProcessor::emitStatBonusEquals);
        replaceMethod(methods, "createCopy", "()L" + STAT_BONUS + ";",
                mv -> emitUnaryReturn(mv, "createStatBonusCopy", "(L" + STAT_BONUS + ";)L" + STAT_BONUS + ";", Opcodes.ARETURN));
        replaceCommonStatMethods(methods, STAT_BONUS, "getFlatBonuses", "getPercentBonuses", "getMultBonuses",
                "getFlatBonus", "getPercentBonus", "getMultBonus");
        replaceMethod(methods, "recompute", "()V",
                mv -> emitFusedRecompute(mv, STAT_BONUS, SYNC_MAP_DESC,
                        "flatBonuses", "percentBonuses", "multBonuses"));

        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$getMapSlot", "(IZ)" + COMPACT_MAP_DESC,
                CompactStatMapProcessor::emitStatBonusGetMapSlot);
        addMethod(cn, Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNCHRONIZED, "ssoptimizer$createSyncSlot", "(I)" + SYNC_MAP_DESC,
                CompactStatMapProcessor::emitStatBonusCreateSyncSlot);
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$markDirtyFromMapView", "()V",
                mv -> emitMarkDirtyVoid(mv, STAT_BONUS));
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$needsRecompute", "()Z",
                mv -> emitNeedsRecomputeGetter(mv, STAT_BONUS));
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$clearMapSlots", "()V",
                mv -> emitUnaryVoid(mv, "clearExistingSlots", "(" + OWNER_DESC + ")V"));
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$applyRecomputed", "(FFF)V",
                CompactStatMapProcessor::emitStatBonusApplyRecomputed);
        return true;
    }

    private static void replaceCommonStatMethods(final Map<String, MethodNode> methods,
                                                 final String owner,
                                                 final String flatMapGetter,
                                                 final String pctMapGetter,
                                                 final String multMapGetter,
                                                 final String flatModGetter,
                                                 final String pctModGetter,
                                                 final String multModGetter) {
        // 必须在改写方法体内保留 PUTFIELD needsRecompute，供后执行的 MutableStatMutationMixin 精确拦截。
        replaceMethod(methods, "applyMods", "(L" + MUTABLE_STAT + ";)V", mv -> emitApplyMods(mv, owner));
        replaceMethod(methods, "applyMods", "(L" + STAT_BONUS + ";)V", mv -> emitApplyMods(mv, owner));
        replaceMethod(methods, "isUnmodified", "()Z",
                mv -> emitUnaryReturn(mv, "isUnmodified", "(" + OWNER_DESC + ")Z", Opcodes.IRETURN));
        replaceMethod(methods, flatMapGetter, "()" + HASH_MAP_DESC, mv -> emitGetMapView(mv, 0));
        replaceMethod(methods, pctMapGetter, "()" + HASH_MAP_DESC, mv -> emitGetMapView(mv, 1));
        replaceMethod(methods, multMapGetter, "()" + HASH_MAP_DESC, mv -> emitGetMapView(mv, 2));
        replaceMethod(methods, flatModGetter, "(" + STRING_DESC + ")" + STAT_MOD_DESC, mv -> emitGetStatMod(mv, 0));
        replaceMethod(methods, pctModGetter, "(" + STRING_DESC + ")" + STAT_MOD_DESC, mv -> emitGetStatMod(mv, 1));
        replaceMethod(methods, multModGetter, "(" + STRING_DESC + ")" + STAT_MOD_DESC, mv -> emitGetStatMod(mv, 2));
        replaceMethod(methods, "modifyFlat", "(" + STRING_DESC + "F" + STRING_DESC + ")V", mv -> emitModify(mv, owner, 0));
        replaceMethod(methods, "modifyPercent", "(" + STRING_DESC + "F" + STRING_DESC + ")V", mv -> emitModify(mv, owner, 1));
        replaceMethod(methods, "modifyMult", "(" + STRING_DESC + "F" + STRING_DESC + ")V", mv -> emitModify(mv, owner, 2));
        replaceMethod(methods, "modifyFlatAlways", "(" + STRING_DESC + "F" + STRING_DESC + ")V", mv -> emitModifyAlways(mv, owner, 0));
        replaceMethod(methods, "modifyPercentAlways", "(" + STRING_DESC + "F" + STRING_DESC + ")V", mv -> emitModifyAlways(mv, owner, 1));
        replaceMethod(methods, "modifyMultAlways", "(" + STRING_DESC + "F" + STRING_DESC + ")V", mv -> emitModifyAlways(mv, owner, 2));
        replaceMethod(methods, "unmodify", "()V", mv -> emitUnmodifyAll(mv, owner));
        replaceMethod(methods, "unmodify", "(" + STRING_DESC + ")V", mv -> emitUnmodifyBySource(mv, owner));
        replaceMethod(methods, "unmodifyFlat", "(" + STRING_DESC + ")V", mv -> emitUnmodifySlot(mv, owner, 0));
        replaceMethod(methods, "unmodifyPercent", "(" + STRING_DESC + ")V", mv -> emitUnmodifySlot(mv, owner, 1));
        replaceMethod(methods, "unmodifyMult", "(" + STRING_DESC + ")V", mv -> emitUnmodifySlot(mv, owner, 2));
    }

    private static boolean transformMutableStatWithTempMods(final ClassNode cn) {
        final Map<String, FieldNode> fields = indexFields(cn);
        if (getLinkedMapField(fields, "tempMods") == null) {
            LOGGER.error("[SSOptimizer] MutableStatWithTempMods 缺少 tempMods 字段，跳过懒分配改写");
            return false;
        }
        final Map<String, MethodNode> methods = indexMethods(cn);
        replaceMethod(methods, "<init>", "(F)V", CompactStatMapProcessor::emitTempModsCtor);
        replaceMethod(methods, "hasMod", "(" + STRING_DESC + ")Z", CompactStatMapProcessor::emitTempModsHasMod);
        replaceMethod(methods, "removeTemporaryMod", "(" + STRING_DESC + ")V",
                CompactStatMapProcessor::emitTempModsRemoveTemporaryMod);
        return true;
    }

    private static void emitMutableStatReadResolve(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.FCONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "mult", "F");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitReturnThis(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitUnaryReturn(final MethodVisitor mv, final String opsMethod,
                                        final String desc, final int returnOpcode) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, opsMethod, desc, false);
        mv.visitInsn(returnOpcode);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitUnaryVoid(final MethodVisitor mv, final String opsMethod, final String desc) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, opsMethod, desc, false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    /**
     * 直接读取三个紧凑映射字段后调用融合重算入口，省去三次 getMapSlot 槽位分派。
     */
    private static void emitFusedRecompute(final MethodVisitor mv, final String owner, final String mapDesc,
                                           final String flatField, final String pctField, final String multField) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, pctField, mapDesc);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, flatField, mapDesc);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, multField, mapDesc);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "recompute",
                "(" + OWNER_DESC + COMPACT_MAP_DESC + COMPACT_MAP_DESC + COMPACT_MAP_DESC + ")V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitApplyMods(final MethodVisitor mv, final String owner) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "applyMods", "(" + OWNER_DESC + OBJECT_DESC + ")V", false);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitGetMapView(final MethodVisitor mv, final int slot) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0 + slot);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "getMapView", "(" + OWNER_DESC + "I)" + HASH_MAP_DESC, false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitGetStatMod(final MethodVisitor mv, final int slot) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0 + slot);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "getStatMod",
                "(" + OWNER_DESC + "I" + STRING_DESC + ")" + STAT_MOD_DESC, false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitModify(final MethodVisitor mv, final String owner, final int slot) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0 + slot);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "modify",
                "(" + OWNER_DESC + "I" + STRING_DESC + "F" + STRING_DESC + ")Z", false);
        emitMarkDirtyIfTrue(mv, owner);
    }

    private static void emitModifyAlways(final MethodVisitor mv, final String owner, final int slot) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0 + slot);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "modifyAlways",
                "(" + OWNER_DESC + "I" + STRING_DESC + "F" + STRING_DESC + ")V", false);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitUnmodifyAll(final MethodVisitor mv, final String owner) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "unmodifyAll", "(" + OWNER_DESC + ")Z", false);
        emitMarkDirtyIfTrue(mv, owner);
    }

    private static void emitUnmodifyBySource(final MethodVisitor mv, final String owner) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "unmodifyBySource",
                "(" + OWNER_DESC + STRING_DESC + ")Z", false);
        emitMarkDirtyIfTrue(mv, owner);
    }

    private static void emitUnmodifySlot(final MethodVisitor mv, final String owner, final int slot) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0 + slot);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "unmodifySlot",
                "(" + OWNER_DESC + "I" + STRING_DESC + ")Z", false);
        emitMarkDirtyIfTrue(mv, owner);
    }

    private static void emitMarkDirtyIfTrue(final MethodVisitor mv, final String owner) {
        final Label done = new Label();
        mv.visitJumpInsn(Opcodes.IFEQ, done);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, "needsRecompute", "Z");
        mv.visitLabel(done);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMarkDirtyVoid(final MethodVisitor mv, final String owner) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMutableStatMarkDirty(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "notifyExternalMutation", "(" + OBJECT_DESC + ")V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitNeedsRecomputeGetter(final MethodVisitor mv, final String owner) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMutableStatClearSlots(final MethodVisitor mv) {
        mv.visitCode();
        for (final String field : new String[] {"flatMods", "percentMods", "multMods"}) {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitInsn(Opcodes.ACONST_NULL);
            mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, field, COMPACT_MAP_DESC);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMutableStatApplyRecomputed(final MethodVisitor mv) {
        // params: 0=this, 1=flat, 2=percent, 3=mult
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.FLOAD, 1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "flatMod", "F");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "percentMod", "F");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.FLOAD, 3);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "mult", "F");

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, "base", "F");
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitInsn(Opcodes.FMUL);
        mv.visitLdcInsn(100.0F);
        mv.visitInsn(Opcodes.FDIV);
        mv.visitInsn(Opcodes.FADD);
        mv.visitVarInsn(Opcodes.FLOAD, 1);
        mv.visitInsn(Opcodes.FADD);
        mv.visitVarInsn(Opcodes.FLOAD, 3);
        mv.visitInsn(Opcodes.FMUL);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "modified", "F");

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStatBonusApplyRecomputed(final MethodVisitor mv) {
        // params: 0=this, 1=flat, 2=percent, 3=mult
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.FLOAD, 1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, "flatBonus", "F");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, "percentMod", "F");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.FLOAD, 3);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, "mult", "F");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStatBonusEquals(final MethodVisitor mv) {
        mv.visitCode();
        final Label notSame = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitJumpInsn(Opcodes.IF_ACMPNE, notSame);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitInsn(Opcodes.IRETURN);

        mv.visitLabel(notSame);
        final Label notEqual = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitJumpInsn(Opcodes.IFNULL, notEqual);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
        mv.visitJumpInsn(Opcodes.IF_ACMPNE, notEqual);

        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitTypeInsn(Opcodes.CHECKCAST, STAT_BONUS);
        mv.visitVarInsn(Opcodes.ASTORE, 2);

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        emitFieldPair(mv, "flatBonus", "F");
        emitFieldPair(mv, "needsRecompute", "Z");
        emitFieldPair(mv, "percentMod", "F");
        emitFieldPair(mv, "mult", "F");
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "statBonusEquals",
                "(" + OWNER_DESC + OWNER_DESC + "FFZZFFFF)Z", false);
        mv.visitInsn(Opcodes.IRETURN);

        mv.visitLabel(notEqual);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitFieldPair(final MethodVisitor mv, final String fieldName, final String desc) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, desc);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, desc);
    }

    private static void emitMutableStatGetMapSlot(final MethodVisitor mv,
                                                  final String f0, final String f1, final String f2) {
        mv.visitCode();
        final Label l0 = new Label();
        final Label l1 = new Label();
        final Label l2 = new Label();
        final Label lDef = new Label();
        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitTableSwitchInsn(0, 2, lDef, l0, l1, l2);

        emitDirectSlotCase(mv, l0, MUTABLE_STAT, f0, COMPACT_MAP, COMPACT_MAP_DESC, 2, 3);
        emitDirectSlotCase(mv, l1, MUTABLE_STAT, f1, COMPACT_MAP, COMPACT_MAP_DESC, 2, 3);
        emitDirectSlotCase(mv, l2, MUTABLE_STAT, f2, COMPACT_MAP, COMPACT_MAP_DESC, 2, 3);

        emitThrowInvalidSlot(mv, lDef, "Invalid stat map slot");
    }

    private static void emitStatBonusGetMapSlot(final MethodVisitor mv) {
        mv.visitCode();
        final Label l0 = new Label();
        final Label l1 = new Label();
        final Label l2 = new Label();
        final Label lDef = new Label();
        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitTableSwitchInsn(0, 2, lDef, l0, l1, l2);

        emitSyncSlotLookupCase(mv, l0, "flatBonuses", 0);
        emitSyncSlotLookupCase(mv, l1, "percentBonuses", 1);
        emitSyncSlotLookupCase(mv, l2, "multBonuses", 2);

        emitThrowInvalidSlot(mv, lDef, "Invalid stat bonus slot");
    }

    private static void emitStatBonusCreateSyncSlot(final MethodVisitor mv) {
        mv.visitCode();
        final Label l0 = new Label();
        final Label l1 = new Label();
        final Label l2 = new Label();
        final Label lDef = new Label();
        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitTableSwitchInsn(0, 2, lDef, l0, l1, l2);

        emitDirectSlotCase(mv, l0, STAT_BONUS, "flatBonuses", SYNC_MAP, SYNC_MAP_DESC, -1, 2);
        emitDirectSlotCase(mv, l1, STAT_BONUS, "percentBonuses", SYNC_MAP, SYNC_MAP_DESC, -1, 2);
        emitDirectSlotCase(mv, l2, STAT_BONUS, "multBonuses", SYNC_MAP, SYNC_MAP_DESC, -1, 2);

        emitThrowInvalidSlot(mv, lDef, "Invalid stat bonus slot");
    }

    private static void emitDirectSlotCase(final MethodVisitor mv, final Label label,
                                           final String owner, final String fieldName,
                                           final String mapType, final String mapDesc,
                                           final int createParamVar, final int localVar) {
        mv.visitLabel(label);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, fieldName, mapDesc);
        mv.visitVarInsn(Opcodes.ASTORE, localVar);
        final Label ret = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, localVar);
        mv.visitJumpInsn(Opcodes.IFNONNULL, ret);
        if (createParamVar >= 0) {
            mv.visitVarInsn(Opcodes.ILOAD, createParamVar);
            mv.visitJumpInsn(Opcodes.IFEQ, ret);
        }
        mv.visitTypeInsn(Opcodes.NEW, mapType);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, mapType, "<init>", "()V", false);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ASTORE, localVar);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.SWAP);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, fieldName, mapDesc);
        mv.visitLabel(ret);
        mv.visitVarInsn(Opcodes.ALOAD, localVar);
        mv.visitInsn(Opcodes.ARETURN);
    }

    private static void emitSyncSlotLookupCase(final MethodVisitor mv, final Label label,
                                               final String fieldName, final int slot) {
        mv.visitLabel(label);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, SYNC_MAP_DESC);
        mv.visitVarInsn(Opcodes.ASTORE, 3);
        final Label ret = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitJumpInsn(Opcodes.IFNONNULL, ret);
        mv.visitVarInsn(Opcodes.ILOAD, 2);
        mv.visitJumpInsn(Opcodes.IFEQ, ret);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0 + slot);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, STAT_BONUS, "ssoptimizer$createSyncSlot", "(I)" + SYNC_MAP_DESC, false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitLabel(ret);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitInsn(Opcodes.ARETURN);
    }

    private static void emitThrowInvalidSlot(final MethodVisitor mv, final Label label, final String message) {
        mv.visitLabel(label);
        mv.visitTypeInsn(Opcodes.NEW, "java/lang/IllegalArgumentException");
        mv.visitInsn(Opcodes.DUP);
        mv.visitLdcInsn(message);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/IllegalArgumentException", "<init>", "(" + STRING_DESC + ")V", false);
        mv.visitInsn(Opcodes.ATHROW);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitTempModsCtor(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.FLOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, MUTABLE_STAT, "<init>", "(F)V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitTempModsHasMod(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT_WITH_TEMP_MODS, "tempMods", LINKED_HASH_MAP_DESC);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, OPS, "tempModsHasMod",
                "(" + LINKED_HASH_MAP_DESC + STRING_DESC + ")Z", false);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitTempModsRemoveTemporaryMod(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT_WITH_TEMP_MODS, "tempMods", LINKED_HASH_MAP_DESC);
        mv.visitVarInsn(Opcodes.ASTORE, 2);
        final Label nonNull = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitJumpInsn(Opcodes.IFNONNULL, nonNull);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitLabel(nonNull);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, LINKED_HASH_MAP, "remove", "(" + OBJECT_DESC + ")" + OBJECT_DESC, false);
        mv.visitTypeInsn(Opcodes.CHECKCAST, TEMP_STAT_MOD);
        mv.visitVarInsn(Opcodes.ASTORE, 3);
        final Label found = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitJumpInsn(Opcodes.IFNONNULL, found);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitLabel(found);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitFieldInsn(Opcodes.GETFIELD, TEMP_STAT_MOD, "source", STRING_DESC);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, MUTABLE_STAT_WITH_TEMP_MODS, "unmodify", "(" + STRING_DESC + ")V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void ensureOwnerInterface(final ClassNode cn) {
        if (!cn.interfaces.contains(OWNER_IFACE)) {
            cn.interfaces.add(OWNER_IFACE);
        }
    }

    private static Map<String, FieldNode> indexFields(final ClassNode cn) {
        final Map<String, FieldNode> map = new HashMap<>();
        for (final FieldNode fn : cn.fields) {
            map.put(fn.name, fn);
        }
        return map;
    }

    private static Map<String, MethodNode> indexMethods(final ClassNode cn) {
        final Map<String, MethodNode> map = new HashMap<>();
        for (final MethodNode mn : cn.methods) {
            map.put(mn.name + mn.desc, mn);
        }
        return map;
    }

    private static @Nullable FieldNode getLinkedMapField(final Map<String, FieldNode> fields, final String name) {
        final FieldNode fn = fields.get(name);
        return fn != null && LINKED_HASH_MAP_DESC.equals(fn.desc) ? fn : null;
    }

    private static void rewriteFieldType(final FieldNode fn, final String newDesc, final boolean makeVolatile) {
        fn.desc = newDesc;
        fn.signature = null;
        if (makeVolatile) {
            fn.access |= Opcodes.ACC_VOLATILE;
        }
    }

    @FunctionalInterface
    private interface MethodBodyEmitter { void emit(MethodVisitor mv); }

    private static void replaceMethod(final Map<String, MethodNode> methods, final String name,
                                      final String desc, final MethodBodyEmitter emitter) {
        final MethodNode mn = methods.get(name + desc);
        if (mn == null) {
            throw new IllegalStateException("目标方法缺失: " + name + desc);
        }
        mn.instructions.clear();
        if (mn.tryCatchBlocks != null) {
            mn.tryCatchBlocks.clear();
        }
        if (mn.localVariables != null) {
            mn.localVariables.clear();
        }
        emitter.emit(mn);
    }

    private static void addMethod(final ClassNode cn, final int access, final String name,
                                  final String desc, final MethodBodyEmitter emitter) {
        cn.methods.removeIf(m -> m.name.equals(name) && m.desc.equals(desc));
        final MethodNode mn = new MethodNode(access, name, desc, null, null);
        emitter.emit(mn);
        cn.methods.add(mn);
    }

}
