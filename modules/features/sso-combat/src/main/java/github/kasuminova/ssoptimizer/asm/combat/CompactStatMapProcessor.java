package github.kasuminova.ssoptimizer.asm.combat;

import github.kasuminova.ssoptimizer.bootstrap.AsmClassProcessor;
import org.apache.log4j.Logger;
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
 * （{@code CompactStatModMap} / {@code SyncCompactStatModMap}），消除空表提前分配并在重算路径直接聚合，
 * 同时为 {@code MutableStatWithTempMods} 取消构造期空 {@code tempMods} 预分配。
 * 由于需要修改原版私有字段描述符并统一改写所有内部方法与桥接接口，Mixin 无法表达，故使用 ASM 处理器。
 */
public final class CompactStatMapProcessor implements AsmClassProcessor {
    public static final String MUTABLE_STAT = "com/fs/starfarer/api/combat/MutableStat";
    public static final String STAT_BONUS = "com/fs/starfarer/api/combat/StatBonus";
    public static final String MUTABLE_STAT_WITH_TEMP_MODS = "com/fs/starfarer/api/combat/MutableStatWithTempMods";

    private static final Logger LOGGER = Logger.getLogger(CompactStatMapProcessor.class);

    private static final String STAT_MOD = "com/fs/starfarer/api/combat/MutableStat$StatMod";
    private static final String STAT_MOD_DESC = "L" + STAT_MOD + ";";
    private static final String STAT_MOD_TYPE = "com/fs/starfarer/api/combat/MutableStat$StatModType";
    private static final String STAT_MOD_TYPE_DESC = "L" + STAT_MOD_TYPE + ";";
    private static final String TEMP_STAT_MOD = "com/fs/starfarer/api/combat/MutableStatWithTempMods$TemporaryStatMod";

    private static final String OWNER_IFACE = "github/kasuminova/ssoptimizer/common/combat/stat/CompactStatMapOwner";
    private static final String OWNER_DESC = "L" + OWNER_IFACE + ";";
    private static final String MUTATION_BRIDGE_IFACE = "github/kasuminova/ssoptimizer/common/combat/StatMutationBridge";
    private static final String COMPACT_MAP = "github/kasuminova/ssoptimizer/common/combat/stat/CompactStatModMap";
    private static final String COMPACT_MAP_DESC = "L" + COMPACT_MAP + ";";
    private static final String SYNC_MAP = "github/kasuminova/ssoptimizer/common/combat/stat/SyncCompactStatModMap";
    private static final String SYNC_MAP_DESC = "L" + SYNC_MAP + ";";
    private static final String VIEW_MAP = "github/kasuminova/ssoptimizer/common/combat/stat/CompactStatModHashMapView";

    private static final String LINKED_HASH_MAP = "java/util/LinkedHashMap";
    private static final String LINKED_HASH_MAP_DESC = "L" + LINKED_HASH_MAP + ";";
    private static final String HASH_MAP_DESC = "Ljava/util/HashMap;";
    private static final String STRING_DESC = "Ljava/lang/String;";
    private static final String OBJECT_DESC = "Ljava/lang/Object;";

    @Override
    public byte[] process(final byte[] classfileBuffer) {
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

        final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
            @Override
            protected String getCommonSuperClass(final String type1, final String type2) {
                if (type1.equals(type2)) {
                    return type1;
                }
                if ((COMPACT_MAP.equals(type1) && SYNC_MAP.equals(type2))
                        || (SYNC_MAP.equals(type1) && COMPACT_MAP.equals(type2))) {
                    return COMPACT_MAP;
                }
                return "java/lang/Object";
            }
        };
        classNode.accept(writer);
        return writer.toByteArray();
    }

    private static boolean transformMutableStat(final ClassNode cn) {
        final Map<String, FieldNode> fields = indexFields(cn);
        if (!hasLinkedMapField(fields, "flatMods")
                || !hasLinkedMapField(fields, "percentMods")
                || !hasLinkedMapField(fields, "multMods")) {
            LOGGER.error("[SSOptimizer] MutableStat 字段结构不匹配，跳过紧凑映射改写");
            return false;
        }

        if (!cn.interfaces.contains(OWNER_IFACE)) {
            cn.interfaces.add(OWNER_IFACE);
        }
        rewriteFieldType(fields.get("flatMods"), COMPACT_MAP_DESC, false);
        rewriteFieldType(fields.get("percentMods"), COMPACT_MAP_DESC, false);
        rewriteFieldType(fields.get("multMods"), COMPACT_MAP_DESC, false);

        final Map<String, MethodNode> methods = indexMethods(cn);
        replaceMethod(methods, "readResolve", "()Ljava/lang/Object;", CompactStatMapProcessor::emitMutableStatReadResolve);
        replaceMethod(methods, "createCopy", "()L" + MUTABLE_STAT + ";", CompactStatMapProcessor::emitMutableStatCreateCopy);
        replaceMethod(methods, "applyMods", "(L" + MUTABLE_STAT + ";)V", CompactStatMapProcessor::emitMutableStatApplyMutableStat);
        replaceMethod(methods, "applyMods", "(L" + STAT_BONUS + ";)V", CompactStatMapProcessor::emitMutableStatApplyStatBonus);
        replaceMethod(methods, "isUnmodified", "()Z", mv -> emitIsUnmodified(mv, MUTABLE_STAT, "flatMods", "multMods", "percentMods", COMPACT_MAP_DESC));
        replaceMethod(methods, "getFlatMods", "()" + HASH_MAP_DESC, mv -> emitGetMapView(mv, 0));
        replaceMethod(methods, "getPercentMods", "()" + HASH_MAP_DESC, mv -> emitGetMapView(mv, 1));
        replaceMethod(methods, "getMultMods", "()" + HASH_MAP_DESC, mv -> emitGetMapView(mv, 2));
        replaceMethod(methods, "getFlatStatMod", "(" + STRING_DESC + ")" + STAT_MOD_DESC,
                mv -> emitGetStatMod(mv, MUTABLE_STAT, "flatMods", COMPACT_MAP_DESC));
        replaceMethod(methods, "getPercentStatMod", "(" + STRING_DESC + ")" + STAT_MOD_DESC,
                mv -> emitGetStatMod(mv, MUTABLE_STAT, "percentMods", COMPACT_MAP_DESC));
        replaceMethod(methods, "getMultStatMod", "(" + STRING_DESC + ")" + STAT_MOD_DESC,
                mv -> emitGetStatMod(mv, MUTABLE_STAT, "multMods", COMPACT_MAP_DESC));
        replaceMethod(methods, "modifyFlat", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitMutableStatModify(mv, "flatMods", "FLAT", 0.0F));
        replaceMethod(methods, "modifyPercent", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitMutableStatModify(mv, "percentMods", "PERCENT", 0.0F));
        replaceMethod(methods, "modifyMult", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitMutableStatModify(mv, "multMods", "MULT", 1.0F));
        replaceMethod(methods, "modifyFlatAlways", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitMutableStatModifyAlways(mv, "flatMods", "FLAT"));
        replaceMethod(methods, "modifyPercentAlways", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitMutableStatModifyAlways(mv, "percentMods", "PERCENT"));
        replaceMethod(methods, "modifyMultAlways", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitMutableStatModifyAlways(mv, "multMods", "MULT"));
        replaceMethod(methods, "unmodify", "()V", CompactStatMapProcessor::emitMutableStatUnmodifyAll);
        replaceMethod(methods, "unmodify", "(" + STRING_DESC + ")V",
                mv -> emitUnmodifyBySourceAll(mv, MUTABLE_STAT, "flatMods", "percentMods", "multMods", COMPACT_MAP_DESC));
        replaceMethod(methods, "unmodifyFlat", "(" + STRING_DESC + ")V",
                mv -> emitUnmodifySingle(mv, MUTABLE_STAT, "flatMods", COMPACT_MAP_DESC, 0.0F));
        replaceMethod(methods, "unmodifyPercent", "(" + STRING_DESC + ")V",
                mv -> emitUnmodifySingle(mv, MUTABLE_STAT, "percentMods", COMPACT_MAP_DESC, 0.0F));
        replaceMethod(methods, "unmodifyMult", "(" + STRING_DESC + ")V",
                mv -> emitUnmodifySingle(mv, MUTABLE_STAT, "multMods", COMPACT_MAP_DESC, 1.0F));
        replaceMethod(methods, "recompute", "()V", CompactStatMapProcessor::emitMutableStatRecompute);
        replaceMethod(methods, "computeMultMod", "()F", CompactStatMapProcessor::emitMutableStatComputeMultMod);

        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$getMapSlot", "(IZ)" + COMPACT_MAP_DESC,
                CompactStatMapProcessor::emitMutableStatGetMapSlot);
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$markDirtyFromMapView", "()V",
                CompactStatMapProcessor::emitMutableStatMarkDirty);
        return true;
    }

    private static boolean transformStatBonus(final ClassNode cn) {
        final Map<String, FieldNode> fields = indexFields(cn);
        if (!hasLinkedMapField(fields, "flatBonuses")
                || !hasLinkedMapField(fields, "percentBonuses")
                || !hasLinkedMapField(fields, "multBonuses")) {
            LOGGER.error("[SSOptimizer] StatBonus 字段结构不匹配，跳过紧凑映射改写");
            return false;
        }

        if (!cn.interfaces.contains(OWNER_IFACE)) {
            cn.interfaces.add(OWNER_IFACE);
        }
        rewriteFieldType(fields.get("flatBonuses"), SYNC_MAP_DESC, true);
        rewriteFieldType(fields.get("percentBonuses"), SYNC_MAP_DESC, true);
        rewriteFieldType(fields.get("multBonuses"), SYNC_MAP_DESC, true);

        final Map<String, MethodNode> methods = indexMethods(cn);
        replaceMethod(methods, "readResolve", "()Ljava/lang/Object;", CompactStatMapProcessor::emitStatBonusReadResolve);
        replaceMethod(methods, "equals", "(" + OBJECT_DESC + ")Z", CompactStatMapProcessor::emitStatBonusEquals);
        replaceMethod(methods, "createCopy", "()L" + STAT_BONUS + ";", CompactStatMapProcessor::emitStatBonusCreateCopy);
        replaceMethod(methods, "isUnmodified", "()Z",
                mv -> emitIsUnmodified(mv, STAT_BONUS, "flatBonuses", "multBonuses", "percentBonuses", SYNC_MAP_DESC));
        replaceMethod(methods, "getFlatBonuses", "()" + HASH_MAP_DESC, mv -> emitGetMapView(mv, 0));
        replaceMethod(methods, "getPercentBonuses", "()" + HASH_MAP_DESC, mv -> emitGetMapView(mv, 1));
        replaceMethod(methods, "getMultBonuses", "()" + HASH_MAP_DESC, mv -> emitGetMapView(mv, 2));
        replaceMethod(methods, "getFlatBonus", "(" + STRING_DESC + ")" + STAT_MOD_DESC,
                mv -> emitGetStatMod(mv, STAT_BONUS, "flatBonuses", SYNC_MAP_DESC));
        replaceMethod(methods, "getPercentBonus", "(" + STRING_DESC + ")" + STAT_MOD_DESC,
                mv -> emitGetStatMod(mv, STAT_BONUS, "percentBonuses", SYNC_MAP_DESC));
        replaceMethod(methods, "getMultBonus", "(" + STRING_DESC + ")" + STAT_MOD_DESC,
                mv -> emitGetStatMod(mv, STAT_BONUS, "multBonuses", SYNC_MAP_DESC));
        replaceMethod(methods, "modifyFlat", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitStatBonusModify(mv, "flatBonuses", 0, "FLAT", 0.0F));
        replaceMethod(methods, "modifyPercent", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitStatBonusModify(mv, "percentBonuses", 1, "PERCENT", 0.0F));
        replaceMethod(methods, "modifyMult", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitStatBonusModify(mv, "multBonuses", 2, "MULT", 1.0F));
        replaceMethod(methods, "modifyFlatAlways", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitStatBonusModifyAlways(mv, 0, "FLAT"));
        replaceMethod(methods, "modifyPercentAlways", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitStatBonusModifyAlways(mv, 1, "PERCENT"));
        replaceMethod(methods, "modifyMultAlways", "(" + STRING_DESC + "F" + STRING_DESC + ")V",
                mv -> emitStatBonusModifyAlways(mv, 2, "MULT"));
        replaceMethod(methods, "unmodify", "()V", CompactStatMapProcessor::emitStatBonusUnmodifyAll);
        replaceMethod(methods, "unmodify", "(" + STRING_DESC + ")V",
                mv -> emitUnmodifyBySourceAll(mv, STAT_BONUS, "flatBonuses", "percentBonuses", "multBonuses", SYNC_MAP_DESC));
        replaceMethod(methods, "unmodifyFlat", "(" + STRING_DESC + ")V",
                mv -> emitUnmodifySingle(mv, STAT_BONUS, "flatBonuses", SYNC_MAP_DESC, 0.0F));
        replaceMethod(methods, "unmodifyPercent", "(" + STRING_DESC + ")V",
                mv -> emitUnmodifySingle(mv, STAT_BONUS, "percentBonuses", SYNC_MAP_DESC, 0.0F));
        replaceMethod(methods, "unmodifyMult", "(" + STRING_DESC + ")V",
                mv -> emitUnmodifySingle(mv, STAT_BONUS, "multBonuses", SYNC_MAP_DESC, 1.0F));
        replaceMethod(methods, "recompute", "()V", CompactStatMapProcessor::emitStatBonusRecompute);
        replaceMethod(methods, "applyMods", "(L" + MUTABLE_STAT + ";)V", CompactStatMapProcessor::emitStatBonusApplyOwner);
        replaceMethod(methods, "applyMods", "(L" + STAT_BONUS + ";)V", CompactStatMapProcessor::emitStatBonusApplyOwner);

        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$getMapSlot", "(IZ)" + COMPACT_MAP_DESC,
                CompactStatMapProcessor::emitStatBonusGetMapSlot);
        addMethod(cn, Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNCHRONIZED, "ssoptimizer$createSyncSlot", "(I)" + SYNC_MAP_DESC,
                CompactStatMapProcessor::emitStatBonusCreateSyncSlot);
        addMethod(cn, Opcodes.ACC_PUBLIC, "ssoptimizer$markDirtyFromMapView", "()V",
                mv -> emitMarkDirty(mv, STAT_BONUS));
        return true;
    }

    private static boolean transformMutableStatWithTempMods(final ClassNode cn) {
        final Map<String, FieldNode> fields = indexFields(cn);
        if (!hasLinkedMapField(fields, "tempMods")) {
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

    private static void emitMutableStatCreateCopy(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitTypeInsn(Opcodes.NEW, MUTABLE_STAT);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, MUTABLE_STAT, "getBaseValue", "()F", false);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, MUTABLE_STAT, "<init>", "(F)V", false);
        mv.visitVarInsn(Opcodes.ASTORE, 1);
        final Label done = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, MUTABLE_STAT, "isUnmodified", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFNE, done);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, MUTABLE_STAT, "applyMods", "(L" + MUTABLE_STAT + ";)V", false);
        mv.visitLabel(done);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMutableStatApplyMutableStat(final MethodVisitor mv) {
        mv.visitCode();
        emitCopyNullableSlot(mv, "flatMods");
        emitCopyNullableSlot(mv, "percentMods");
        emitCopyNullableSlot(mv, "multMods");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitCopyNullableSlot(final MethodVisitor mv, final String fieldName) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, COMPACT_MAP, "copyIntoNullable",
                "(" + COMPACT_MAP_DESC + COMPACT_MAP_DESC + ")" + COMPACT_MAP_DESC, false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);
    }

    private static void emitMutableStatApplyStatBonus(final MethodVisitor mv) {
        mv.visitCode();
        emitCopyFromOwnerSlot(mv, "flatMods", 0);
        emitCopyFromOwnerSlot(mv, "percentMods", 1);
        emitCopyFromOwnerSlot(mv, "multMods", 2);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitCopyFromOwnerSlot(final MethodVisitor mv, final String fieldName, final int slot) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitTypeInsn(Opcodes.CHECKCAST, OWNER_IFACE);
        mv.visitIntInsn(Opcodes.BIPUSH, slot);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, OWNER_IFACE, "ssoptimizer$getMapSlot",
                "(IZ)" + COMPACT_MAP_DESC, true);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, COMPACT_MAP, "copyIntoNullable",
                "(" + COMPACT_MAP_DESC + COMPACT_MAP_DESC + ")" + COMPACT_MAP_DESC, false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);
    }

    private static void emitIsUnmodified(final MethodVisitor mv, final String owner,
                                         final String f1, final String f2, final String f3,
                                         final String fieldDesc) {
        mv.visitCode();
        final Label modified = new Label();
        emitJumpIfNonEmpty(mv, owner, f1, fieldDesc, modified);
        emitJumpIfNonEmpty(mv, owner, f2, fieldDesc, modified);
        emitJumpIfNonEmpty(mv, owner, f3, fieldDesc, modified);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitLabel(modified);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitJumpIfNonEmpty(final MethodVisitor mv, final String owner,
                                           final String fieldName, final String fieldDesc,
                                           final Label nonEmptyLabel) {
        final Label next = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, fieldName, fieldDesc);
        mv.visitInsn(Opcodes.DUP);
        mv.visitJumpInsn(Opcodes.IFNULL, next);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, "isEmpty", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFEQ, nonEmptyLabel);
        final Label after = new Label();
        mv.visitJumpInsn(Opcodes.GOTO, after);
        mv.visitLabel(next);
        mv.visitInsn(Opcodes.POP);
        mv.visitLabel(after);
    }

    private static void emitGetMapView(final MethodVisitor mv, final int slot) {
        mv.visitCode();
        mv.visitTypeInsn(Opcodes.NEW, VIEW_MAP);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitIntInsn(Opcodes.BIPUSH, slot);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, VIEW_MAP, "<init>", "(" + OWNER_DESC + "I)V", false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitGetStatMod(final MethodVisitor mv, final String owner,
                                       final String fieldName, final String fieldDesc) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, fieldName, fieldDesc);
        mv.visitVarInsn(Opcodes.ASTORE, 2);
        final Label nonNull = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitJumpInsn(Opcodes.IFNONNULL, nonNull);
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitLabel(nonNull);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, "get", "(" + OBJECT_DESC + ")" + STAT_MOD_DESC, false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMutableStatModify(final MethodVisitor mv, final String fieldName,
                                              final String modTypeName, final float neutral) {
        // params: 0=this, 1=source, 2=value, 3=desc; locals: 4=map, 5=existing/created
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);
        mv.visitVarInsn(Opcodes.ASTORE, 4);

        final Label hasMap = new Label();
        final Label afterLookup = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitJumpInsn(Opcodes.IFNONNULL, hasMap);
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitVarInsn(Opcodes.ASTORE, 5);
        mv.visitJumpInsn(Opcodes.GOTO, afterLookup);

        mv.visitLabel(hasMap);
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, "get", "(" + OBJECT_DESC + ")" + STAT_MOD_DESC, false);
        mv.visitVarInsn(Opcodes.ASTORE, 5);

        mv.visitLabel(afterLookup);
        final Label checkExisting = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitJumpInsn(Opcodes.IFNONNULL, checkExisting);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitInsn(neutral == 0.0F ? Opcodes.FCONST_0 : Opcodes.FCONST_1);
        mv.visitInsn(Opcodes.FCMPL);
        mv.visitJumpInsn(Opcodes.IFNE, checkExisting);
        mv.visitInsn(Opcodes.RETURN);

        mv.visitLabel(checkExisting);
        final Label createNew = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitJumpInsn(Opcodes.IFNULL, createNew);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_MOD, "value", "F");
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitInsn(Opcodes.FCMPL);
        mv.visitJumpInsn(Opcodes.IFNE, createNew);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_MOD, "desc", STRING_DESC);
        mv.visitInsn(Opcodes.RETURN);

        mv.visitLabel(createNew);
        mv.visitTypeInsn(Opcodes.NEW, STAT_MOD);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitFieldInsn(Opcodes.GETSTATIC, STAT_MOD_TYPE, modTypeName, STAT_MOD_TYPE_DESC);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, STAT_MOD, "<init>",
                "(" + STRING_DESC + STAT_MOD_TYPE_DESC + "F" + STRING_DESC + ")V", false);
        mv.visitVarInsn(Opcodes.ASTORE, 5);

        final Label mapReady = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitJumpInsn(Opcodes.IFNONNULL, mapReady);
        mv.visitTypeInsn(Opcodes.NEW, COMPACT_MAP);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, COMPACT_MAP, "<init>", "()V", false);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ASTORE, 4);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.SWAP);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);

        mv.visitLabel(mapReady);
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, "put",
                "(" + STRING_DESC + STAT_MOD_DESC + ")" + STAT_MOD_DESC, false);
        mv.visitInsn(Opcodes.POP);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMutableStatModifyAlways(final MethodVisitor mv, final String fieldName,
                                                    final String modTypeName) {
        mv.visitCode();
        mv.visitTypeInsn(Opcodes.NEW, STAT_MOD);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitFieldInsn(Opcodes.GETSTATIC, STAT_MOD_TYPE, modTypeName, STAT_MOD_TYPE_DESC);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, STAT_MOD, "<init>",
                "(" + STRING_DESC + STAT_MOD_TYPE_DESC + "F" + STRING_DESC + ")V", false);
        mv.visitVarInsn(Opcodes.ASTORE, 4);

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);
        mv.visitVarInsn(Opcodes.ASTORE, 5);
        final Label mapReady = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitJumpInsn(Opcodes.IFNONNULL, mapReady);
        mv.visitTypeInsn(Opcodes.NEW, COMPACT_MAP);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, COMPACT_MAP, "<init>", "()V", false);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ASTORE, 5);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.SWAP);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);

        mv.visitLabel(mapReady);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, "put",
                "(" + STRING_DESC + STAT_MOD_DESC + ")" + STAT_MOD_DESC, false);
        mv.visitInsn(Opcodes.POP);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMutableStatUnmodifyAll(final MethodVisitor mv) {
        mv.visitCode();
        final Label proceed = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitJumpInsn(Opcodes.IFNE, proceed);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, MUTABLE_STAT, "isUnmodified", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFEQ, proceed);
        mv.visitInsn(Opcodes.RETURN);

        mv.visitLabel(proceed);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "flatMods", COMPACT_MAP_DESC);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "percentMods", COMPACT_MAP_DESC);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "multMods", COMPACT_MAP_DESC);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitUnmodifyBySourceAll(final MethodVisitor mv, final String owner,
                                                final String flatField, final String pctField, final String multField,
                                                final String fieldDesc) {
        mv.visitCode();
        emitRemoveAndMarkDirty(mv, owner, flatField, fieldDesc, 0.0F);
        emitRemoveAndMarkDirty(mv, owner, pctField, fieldDesc, 0.0F);
        emitRemoveAndMarkDirty(mv, owner, multField, fieldDesc, 1.0F);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitUnmodifySingle(final MethodVisitor mv, final String owner,
                                           final String fieldName, final String fieldDesc,
                                           final float neutral) {
        mv.visitCode();
        emitRemoveAndMarkDirty(mv, owner, fieldName, fieldDesc, neutral);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitRemoveAndMarkDirty(final MethodVisitor mv, final String owner,
                                               final String fieldName, final String fieldDesc,
                                               final float neutral) {
        final Label skip = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, fieldName, fieldDesc);
        mv.visitVarInsn(Opcodes.ASTORE, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitJumpInsn(Opcodes.IFNULL, skip);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, "isEmpty", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFNE, skip);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, "remove", "(" + OBJECT_DESC + ")" + STAT_MOD_DESC, false);
        mv.visitVarInsn(Opcodes.ASTORE, 3);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitJumpInsn(Opcodes.IFNULL, skip);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_MOD, "value", "F");
        mv.visitInsn(neutral == 0.0F ? Opcodes.FCONST_0 : Opcodes.FCONST_1);
        mv.visitInsn(Opcodes.FCMPL);
        mv.visitJumpInsn(Opcodes.IFEQ, skip);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, "needsRecompute", "Z");
        mv.visitLabel(skip);
    }

    private static void emitMutableStatRecompute(final MethodVisitor mv) {
        mv.visitCode();
        emitAggregateToField(mv, MUTABLE_STAT, "percentMods", COMPACT_MAP_DESC, "percentMod", "sumValues", 0.0F);
        emitAggregateToField(mv, MUTABLE_STAT, "flatMods", COMPACT_MAP_DESC, "flatMod", "sumValues", 0.0F);
        emitAggregateToField(mv, MUTABLE_STAT, "multMods", COMPACT_MAP_DESC, "mult", "multiplyValues", 1.0F);

        // modified = (base + base * percentMod / 100.0f + flatMod) * mult
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, "base", "F");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, "base", "F");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, "percentMod", "F");
        mv.visitInsn(Opcodes.FMUL);
        mv.visitLdcInsn(100.0F);
        mv.visitInsn(Opcodes.FDIV);
        mv.visitInsn(Opcodes.FADD);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, "flatMod", "F");
        mv.visitInsn(Opcodes.FADD);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, "mult", "F");
        mv.visitInsn(Opcodes.FMUL);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "modified", "F");

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitAggregateToField(final MethodVisitor mv, final String owner,
                                             final String mapField, final String mapDesc,
                                             final String floatField, final String aggMethod,
                                             final float emptyValue) {
        final Label nonNull = new Label();
        final Label store = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, mapField, mapDesc);
        mv.visitInsn(Opcodes.DUP);
        mv.visitJumpInsn(Opcodes.IFNONNULL, nonNull);
        mv.visitInsn(Opcodes.POP);
        mv.visitInsn(emptyValue == 0.0F ? Opcodes.FCONST_0 : Opcodes.FCONST_1);
        mv.visitJumpInsn(Opcodes.GOTO, store);
        mv.visitLabel(nonNull);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, aggMethod, "()F", false);
        mv.visitLabel(store);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, floatField, "F");
    }

    private static void emitMutableStatComputeMultMod(final MethodVisitor mv) {
        mv.visitCode();
        final Label nonNull = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, "multMods", COMPACT_MAP_DESC);
        mv.visitInsn(Opcodes.DUP);
        mv.visitJumpInsn(Opcodes.IFNONNULL, nonNull);
        mv.visitInsn(Opcodes.POP);
        mv.visitInsn(Opcodes.FCONST_1);
        mv.visitInsn(Opcodes.FRETURN);
        mv.visitLabel(nonNull);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, "multiplyValues", "()F", false);
        mv.visitInsn(Opcodes.FRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMutableStatGetMapSlot(final MethodVisitor mv) {
        // params: 0=this, 1=slot, 2=create
        mv.visitCode();
        final Label l0 = new Label();
        final Label l1 = new Label();
        final Label l2 = new Label();
        final Label lDef = new Label();
        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitTableSwitchInsn(0, 2, lDef, l0, l1, l2);

        emitMutableStatSlotCase(mv, l0, "flatMods");
        emitMutableStatSlotCase(mv, l1, "percentMods");
        emitMutableStatSlotCase(mv, l2, "multMods");

        mv.visitLabel(lDef);
        mv.visitTypeInsn(Opcodes.NEW, "java/lang/IllegalArgumentException");
        mv.visitInsn(Opcodes.DUP);
        mv.visitLdcInsn("Invalid stat map slot");
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/IllegalArgumentException", "<init>", "(" + STRING_DESC + ")V", false);
        mv.visitInsn(Opcodes.ATHROW);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMutableStatSlotCase(final MethodVisitor mv, final Label label, final String fieldName) {
        mv.visitLabel(label);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);
        mv.visitVarInsn(Opcodes.ASTORE, 3);
        final Label ret = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitJumpInsn(Opcodes.IFNONNULL, ret);
        mv.visitVarInsn(Opcodes.ILOAD, 2);
        mv.visitJumpInsn(Opcodes.IFEQ, ret);
        mv.visitTypeInsn(Opcodes.NEW, COMPACT_MAP);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, COMPACT_MAP, "<init>", "()V", false);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ASTORE, 3);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.SWAP);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, fieldName, COMPACT_MAP_DESC);
        mv.visitLabel(ret);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitInsn(Opcodes.ARETURN);
    }

    private static void emitStatBonusReadResolve(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStatBonusCreateCopy(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitTypeInsn(Opcodes.NEW, STAT_BONUS);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, STAT_BONUS, "<init>", "()V", false);
        mv.visitVarInsn(Opcodes.ASTORE, 1);
        final Label done = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, STAT_BONUS, "isUnmodified", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFNE, done);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, STAT_BONUS, "applyMods", "(L" + STAT_BONUS + ";)V", false);
        mv.visitLabel(done);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitInsn(Opcodes.ARETURN);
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

        emitCompareFloatField(mv, "flatBonus", notEqual);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, "needsRecompute", "Z");
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, "needsRecompute", "Z");
        mv.visitJumpInsn(Opcodes.IF_ICMPNE, notEqual);
        emitCompareFloatField(mv, "percentMod", notEqual);
        emitCompareFloatField(mv, "mult", notEqual);

        emitCompareMapField(mv, "flatBonuses", notEqual);
        emitCompareMapField(mv, "multBonuses", notEqual);
        emitCompareMapField(mv, "percentBonuses", notEqual);

        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitInsn(Opcodes.IRETURN);

        mv.visitLabel(notEqual);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitCompareFloatField(final MethodVisitor mv, final String fieldName, final Label notEqual) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, "F");
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Float", "floatToIntBits", "(F)I", false);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, "F");
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/Float", "floatToIntBits", "(F)I", false);
        mv.visitJumpInsn(Opcodes.IF_ICMPNE, notEqual);
    }

    private static void emitCompareMapField(final MethodVisitor mv, final String fieldName, final Label notEqual) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, SYNC_MAP_DESC);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, SYNC_MAP_DESC);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, COMPACT_MAP, "statModsEqual",
                "(" + COMPACT_MAP_DESC + COMPACT_MAP_DESC + ")Z", false);
        mv.visitJumpInsn(Opcodes.IFEQ, notEqual);
    }

    private static void emitStatBonusModify(final MethodVisitor mv, final String fieldName,
                                            final int slot, final String modTypeName, final float neutral) {
        // params: 0=this, 1=source, 2=value, 3=desc; locals: 4=map, 5=existing/created
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, SYNC_MAP_DESC);
        mv.visitVarInsn(Opcodes.ASTORE, 4);

        final Label hasMap = new Label();
        final Label afterLookup = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitJumpInsn(Opcodes.IFNONNULL, hasMap);
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitVarInsn(Opcodes.ASTORE, 5);
        mv.visitJumpInsn(Opcodes.GOTO, afterLookup);

        mv.visitLabel(hasMap);
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SYNC_MAP, "get", "(" + OBJECT_DESC + ")" + STAT_MOD_DESC, false);
        mv.visitVarInsn(Opcodes.ASTORE, 5);

        mv.visitLabel(afterLookup);
        final Label checkExisting = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitJumpInsn(Opcodes.IFNONNULL, checkExisting);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitInsn(neutral == 0.0F ? Opcodes.FCONST_0 : Opcodes.FCONST_1);
        mv.visitInsn(Opcodes.FCMPL);
        mv.visitJumpInsn(Opcodes.IFNE, checkExisting);
        mv.visitInsn(Opcodes.RETURN);

        mv.visitLabel(checkExisting);
        final Label createNew = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitJumpInsn(Opcodes.IFNULL, createNew);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_MOD, "value", "F");
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitInsn(Opcodes.FCMPL);
        mv.visitJumpInsn(Opcodes.IFNE, createNew);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_MOD, "desc", STRING_DESC);
        mv.visitInsn(Opcodes.RETURN);

        mv.visitLabel(createNew);
        mv.visitTypeInsn(Opcodes.NEW, STAT_MOD);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitFieldInsn(Opcodes.GETSTATIC, STAT_MOD_TYPE, modTypeName, STAT_MOD_TYPE_DESC);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, STAT_MOD, "<init>",
                "(" + STRING_DESC + STAT_MOD_TYPE_DESC + "F" + STRING_DESC + ")V", false);
        mv.visitVarInsn(Opcodes.ASTORE, 5);

        final Label mapReady = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitJumpInsn(Opcodes.IFNONNULL, mapReady);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitIntInsn(Opcodes.BIPUSH, slot);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, STAT_BONUS, "ssoptimizer$createSyncSlot", "(I)" + SYNC_MAP_DESC, false);
        mv.visitVarInsn(Opcodes.ASTORE, 4);

        mv.visitLabel(mapReady);
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.ALOAD, 5);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SYNC_MAP, "put",
                "(" + STRING_DESC + STAT_MOD_DESC + ")" + STAT_MOD_DESC, false);
        mv.visitInsn(Opcodes.POP);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStatBonusModifyAlways(final MethodVisitor mv, final int slot, final String modTypeName) {
        mv.visitCode();
        mv.visitTypeInsn(Opcodes.NEW, STAT_MOD);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitFieldInsn(Opcodes.GETSTATIC, STAT_MOD_TYPE, modTypeName, STAT_MOD_TYPE_DESC);
        mv.visitVarInsn(Opcodes.FLOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, STAT_MOD, "<init>",
                "(" + STRING_DESC + STAT_MOD_TYPE_DESC + "F" + STRING_DESC + ")V", false);
        mv.visitVarInsn(Opcodes.ASTORE, 4);

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitIntInsn(Opcodes.BIPUSH, slot);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, STAT_BONUS, "ssoptimizer$getMapSlot",
                "(IZ)" + COMPACT_MAP_DESC, false);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.ALOAD, 4);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COMPACT_MAP, "put",
                "(" + STRING_DESC + STAT_MOD_DESC + ")" + STAT_MOD_DESC, false);
        mv.visitInsn(Opcodes.POP);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStatBonusUnmodifyAll(final MethodVisitor mv) {
        mv.visitCode();
        final Label proceed = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, "needsRecompute", "Z");
        mv.visitJumpInsn(Opcodes.IFNE, proceed);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, STAT_BONUS, "isUnmodified", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFEQ, proceed);
        mv.visitInsn(Opcodes.RETURN);

        mv.visitLabel(proceed);
        emitClearIfNonNull(mv, "flatBonuses");
        emitClearIfNonNull(mv, "percentBonuses");
        emitClearIfNonNull(mv, "multBonuses");
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitClearIfNonNull(final MethodVisitor mv, final String fieldName) {
        final Label skip = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, SYNC_MAP_DESC);
        mv.visitInsn(Opcodes.DUP);
        mv.visitJumpInsn(Opcodes.IFNULL, skip);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, SYNC_MAP, "clear", "()V", false);
        final Label after = new Label();
        mv.visitJumpInsn(Opcodes.GOTO, after);
        mv.visitLabel(skip);
        mv.visitInsn(Opcodes.POP);
        mv.visitLabel(after);
    }

    private static void emitStatBonusRecompute(final MethodVisitor mv) {
        mv.visitCode();
        emitAggregateToField(mv, STAT_BONUS, "percentBonuses", SYNC_MAP_DESC, "percentMod", "sumValues", 0.0F);
        emitAggregateToField(mv, STAT_BONUS, "flatBonuses", SYNC_MAP_DESC, "flatBonus", "sumValues", 0.0F);
        emitAggregateToField(mv, STAT_BONUS, "multBonuses", SYNC_MAP_DESC, "mult", "multiplyValues", 1.0F);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStatBonusApplyOwner(final MethodVisitor mv) {
        mv.visitCode();
        for (int slot = 0; slot < 3; slot++) {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitIntInsn(Opcodes.BIPUSH, slot);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitTypeInsn(Opcodes.CHECKCAST, OWNER_IFACE);
            mv.visitIntInsn(Opcodes.BIPUSH, slot);
            mv.visitInsn(Opcodes.ICONST_0);
            mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, OWNER_IFACE, "ssoptimizer$getMapSlot",
                    "(IZ)" + COMPACT_MAP_DESC, true);
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, SYNC_MAP, "copyIntoSync",
                    "(" + OWNER_DESC + "I" + COMPACT_MAP_DESC + ")" + SYNC_MAP_DESC, false);
            mv.visitInsn(Opcodes.POP);
        }
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStatBonusGetMapSlot(final MethodVisitor mv) {
        // params: 0=this, 1=slot, 2=create
        mv.visitCode();
        final Label l0 = new Label();
        final Label l1 = new Label();
        final Label l2 = new Label();
        final Label lDef = new Label();
        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitTableSwitchInsn(0, 2, lDef, l0, l1, l2);

        emitStatBonusSlotCase(mv, l0, "flatBonuses", 0);
        emitStatBonusSlotCase(mv, l1, "percentBonuses", 1);
        emitStatBonusSlotCase(mv, l2, "multBonuses", 2);

        mv.visitLabel(lDef);
        mv.visitTypeInsn(Opcodes.NEW, "java/lang/IllegalArgumentException");
        mv.visitInsn(Opcodes.DUP);
        mv.visitLdcInsn("Invalid stat bonus slot");
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/IllegalArgumentException", "<init>", "(" + STRING_DESC + ")V", false);
        mv.visitInsn(Opcodes.ATHROW);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStatBonusSlotCase(final MethodVisitor mv, final Label label,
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
        mv.visitIntInsn(Opcodes.BIPUSH, slot);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, STAT_BONUS, "ssoptimizer$createSyncSlot", "(I)" + SYNC_MAP_DESC, false);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitLabel(ret);
        mv.visitVarInsn(Opcodes.ALOAD, 3);
        mv.visitInsn(Opcodes.ARETURN);
    }

    private static void emitStatBonusCreateSyncSlot(final MethodVisitor mv) {
        // synchronized private SyncCompactStatModMap ssoptimizer$createSyncSlot(int slot)
        mv.visitCode();
        final Label l0 = new Label();
        final Label l1 = new Label();
        final Label l2 = new Label();
        final Label lDef = new Label();
        mv.visitVarInsn(Opcodes.ILOAD, 1);
        mv.visitTableSwitchInsn(0, 2, lDef, l0, l1, l2);

        emitCreateSyncCase(mv, l0, "flatBonuses");
        emitCreateSyncCase(mv, l1, "percentBonuses");
        emitCreateSyncCase(mv, l2, "multBonuses");

        mv.visitLabel(lDef);
        mv.visitTypeInsn(Opcodes.NEW, "java/lang/IllegalArgumentException");
        mv.visitInsn(Opcodes.DUP);
        mv.visitLdcInsn("Invalid stat bonus slot");
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/IllegalArgumentException", "<init>", "(" + STRING_DESC + ")V", false);
        mv.visitInsn(Opcodes.ATHROW);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitCreateSyncCase(final MethodVisitor mv, final Label label, final String fieldName) {
        mv.visitLabel(label);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, STAT_BONUS, fieldName, SYNC_MAP_DESC);
        mv.visitVarInsn(Opcodes.ASTORE, 2);
        final Label ret = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitJumpInsn(Opcodes.IFNONNULL, ret);
        mv.visitTypeInsn(Opcodes.NEW, SYNC_MAP);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, SYNC_MAP, "<init>", "()V", false);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.ASTORE, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.SWAP);
        mv.visitFieldInsn(Opcodes.PUTFIELD, STAT_BONUS, fieldName, SYNC_MAP_DESC);
        mv.visitLabel(ret);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitInsn(Opcodes.ARETURN);
    }

    private static void emitMutableStatMarkDirty(final MethodVisitor mv) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, MUTABLE_STAT, "needsRecompute", "Z");
        final Label done = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitTypeInsn(Opcodes.INSTANCEOF, MUTATION_BRIDGE_IFACE);
        mv.visitJumpInsn(Opcodes.IFEQ, done);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitTypeInsn(Opcodes.CHECKCAST, MUTATION_BRIDGE_IFACE);
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, MUTATION_BRIDGE_IFACE,
                "ssoptimizer$markMutatedFromExternal", "()V", true);
        mv.visitLabel(done);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitMarkDirty(final MethodVisitor mv, final String owner) {
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, "needsRecompute", "Z");
        mv.visitInsn(Opcodes.RETURN);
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
        mv.visitVarInsn(Opcodes.ASTORE, 2);
        final Label nonNull = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitJumpInsn(Opcodes.IFNONNULL, nonNull);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitLabel(nonNull);
        mv.visitVarInsn(Opcodes.ALOAD, 2);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, LINKED_HASH_MAP, "containsKey", "(" + OBJECT_DESC + ")Z", false);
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

    private static boolean hasLinkedMapField(final Map<String, FieldNode> fields, final String name) {
        final FieldNode fn = fields.get(name);
        return fn != null && LINKED_HASH_MAP_DESC.equals(fn.desc);
    }

    private static void rewriteFieldType(final FieldNode fn, final String newDesc, final boolean makeVolatile) {
        fn.desc = newDesc;
        fn.signature = null;
        if (makeVolatile) {
            fn.access |= Opcodes.ACC_VOLATILE;
        }
    }

    @FunctionalInterface
    private interface MethodBodyEmitter {
        void emit(MethodVisitor mv);
    }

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
