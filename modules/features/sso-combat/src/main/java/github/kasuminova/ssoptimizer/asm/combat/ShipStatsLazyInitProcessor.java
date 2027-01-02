package github.kasuminova.ssoptimizer.asm.combat;

import github.kasuminova.ssoptimizer.bootstrap.AsmClassProcessor;
import github.kasuminova.ssoptimizer.bootstrap.AsmCommonSuperClassResolver;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 将 {@code ShipStats} 中无外部构造依赖的统计字段改写为按需双重检查锁初始化。
 * 该优化需要跨全部构造器、{@code readResolve} 与 getter 做字段级静态数据流分析，
 * 并批量改写同类字段及别名 getter 且保持对混淆字段名无关，Mixin 无法表达，故使用 ASM 实现。
 */
public final class ShipStatsLazyInitProcessor implements AsmClassProcessor {

    public static final String DEFAULT_TARGET_CLASS = GameClassNames.SHIP_STATS;

    private static final Logger LOGGER = Logger.getLogger(ShipStatsLazyInitProcessor.class);

    private static final String CTOR_NAME           = "<init>";
    private static final String READ_RESOLVE_NAME   = "readResolve";
    private static final String WRITE_REPLACE_NAME  = "writeReplace";
    private static final String SERIALIZE_HOOK_DESC = "()Ljava/lang/Object;";
    private static final String NO_ARG_CTOR_DESC    = "()V";
    private static final String FLOAT_CTOR_DESC     = "(F)V";
    private static final int    MAX_PURE_ARG_INSNS  = 3;

    private static final Set<String> SUPPORTED_FIELD_DESCS = Set.of(
            "Lcom/fs/starfarer/api/combat/MutableStat;",
            "Lcom/fs/starfarer/api/combat/StatBonus;",
            "Lcom/fs/starfarer/util/DynamicStats;"
    );

    private final String targetClass;

    public ShipStatsLazyInitProcessor() {
        this(DEFAULT_TARGET_CLASS);
    }

    public ShipStatsLazyInitProcessor(final String targetClass) {
        if (targetClass == null || targetClass.isEmpty()) {
            throw new IllegalArgumentException("targetClass 不能为空");
        }
        this.targetClass = targetClass;
    }

    @Override
    public byte @Nullable [] process(final byte[] classfileBuffer) {
        final ClassReader reader = new ClassReader(classfileBuffer);
        if (!targetClass.equals(reader.getClassName())) {
            return null;
        }

        final ClassNode classNode = new ClassNode(Opcodes.ASM9);
        reader.accept(classNode, ClassReader.SKIP_FRAMES);

        final AnalysisResult analysis = analyze(classNode);
        if (analysis.lazyFields.isEmpty()) {
            LOGGER.warn("[SSOptimizer] ShipStatsLazyInitProcessor 未在 " + targetClass
                    + " 中发现可延迟初始化字段，保持原版字节码");
            return null;
        }

        applyTransform(classNode, analysis);

        final ClassWriter writer = AsmCommonSuperClassResolver.newClassWriter(ClassWriter.COMPUTE_FRAMES);
        classNode.accept(writer);
        return writer.toByteArray();
    }

    private AnalysisResult analyze(final ClassNode classNode) {
        final String owner = classNode.name;
        final Map<String, FieldNode> candidates = new LinkedHashMap<>();
        for (final FieldNode field : classNode.fields) {
            if ((field.access & Opcodes.ACC_PRIVATE) != 0
                    && (field.access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) == 0
                    && SUPPORTED_FIELD_DESCS.contains(field.desc)) {
                candidates.put(field.name, field);
            }
        }
        if (candidates.isEmpty()) {
            return AnalysisResult.empty();
        }

        final List<MethodNode> nonDelegatingCtors = new ArrayList<>();
        final List<MethodNode> delegatingCtors = new ArrayList<>();
        MethodNode readResolve = null;

        for (final MethodNode method : classNode.methods) {
            if (CTOR_NAME.equals(method.name)) {
                if (isDelegatingCtor(method, owner)) {
                    delegatingCtors.add(method);
                } else {
                    nonDelegatingCtors.add(method);
                }
            } else if (READ_RESOLVE_NAME.equals(method.name)
                    && SERIALIZE_HOOK_DESC.equals(method.desc)
                    && (method.access & Opcodes.ACC_STATIC) == 0) {
                readResolve = method;
            }
        }
        if (nonDelegatingCtors.isEmpty()) {
            return AnalysisResult.empty();
        }

        final Set<String> excluded = new HashSet<>();
        final Map<String, InitTemplate> templates = new HashMap<>();
        final Map<MethodNode, Map<String, InsnRange>> ctorInitRanges = new IdentityHashMap<>();

        for (final MethodNode ctor : nonDelegatingCtors) {
            final Set<LabelNode> referencedLabels = collectReferencedLabels(ctor);
            final Map<String, InitMatch> ctorMatches = new HashMap<>();
            final Map<String, Integer> putCounts = new HashMap<>();

            for (AbstractInsnNode insn = ctor.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (!(insn instanceof FieldInsnNode fi) || !owner.equals(fi.owner) || !candidates.containsKey(fi.name)) {
                    continue;
                }
                if (insn.getOpcode() == Opcodes.GETFIELD) {
                    excluded.add(fi.name);
                    continue;
                }
                if (insn.getOpcode() != Opcodes.PUTFIELD) {
                    continue;
                }
                final int count = putCounts.merge(fi.name, 1, Integer::sum);
                if (count > 1) {
                    excluded.add(fi.name);
                    continue;
                }
                if (excluded.contains(fi.name)) {
                    continue;
                }
                final FieldNode field = candidates.get(fi.name);
                if (field == null) {
                    continue;
                }
                final InitMatch match = matchInitSequence(fi, field.desc, referencedLabels);
                if (match == null) {
                    excluded.add(fi.name);
                } else {
                    ctorMatches.put(fi.name, match);
                }
            }

            final Map<String, InsnRange> rangeMap = new HashMap<>();
            for (final String fieldName : candidates.keySet()) {
                if (excluded.contains(fieldName)) {
                    continue;
                }
                final InitMatch match = ctorMatches.get(fieldName);
                if (match == null) {
                    excluded.add(fieldName);
                    continue;
                }
                final InitTemplate existing = templates.get(fieldName);
                if (existing == null) {
                    templates.put(fieldName, match.template);
                } else if (!existing.isEquivalentTo(match.template)) {
                    excluded.add(fieldName);
                    continue;
                }
                rangeMap.put(fieldName, match.range);
            }
            ctorInitRanges.put(ctor, rangeMap);
        }

        for (final MethodNode ctor : delegatingCtors) {
            for (AbstractInsnNode insn = ctor.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if ((insn.getOpcode() == Opcodes.PUTFIELD || insn.getOpcode() == Opcodes.GETFIELD)
                        && insn instanceof FieldInsnNode fi
                        && owner.equals(fi.owner)
                        && candidates.containsKey(fi.name)) {
                    excluded.add(fi.name);
                }
            }
        }

        final Map<String, List<MethodNode>> gettersByField = new HashMap<>();
        for (final MethodNode method : classNode.methods) {
            if (CTOR_NAME.equals(method.name) || method == readResolve) {
                continue;
            }
            final String simpleGetterField = matchSimpleGetterField(method, owner, candidates);
            if (simpleGetterField != null) {
                gettersByField.computeIfAbsent(simpleGetterField, k -> new ArrayList<>()).add(method);
                continue;
            }
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if ((insn.getOpcode() == Opcodes.GETFIELD || insn.getOpcode() == Opcodes.PUTFIELD)
                        && insn instanceof FieldInsnNode fi
                        && owner.equals(fi.owner)
                        && candidates.containsKey(fi.name)) {
                    excluded.add(fi.name);
                }
            }
        }

        final Map<String, List<InsnRange>> readResolveGuards = new HashMap<>();
        if (readResolve != null) {
            analyzeReadResolve(readResolve, owner, candidates, templates, excluded, readResolveGuards);
        }

        final List<LazyFieldPlan> lazyFields = new ArrayList<>();
        for (final Map.Entry<String, FieldNode> entry : candidates.entrySet()) {
            final String fieldName = entry.getKey();
            if (excluded.contains(fieldName)) {
                continue;
            }
            final InitTemplate template = templates.get(fieldName);
            final List<MethodNode> getters = gettersByField.get(fieldName);
            if (template == null || getters == null || getters.isEmpty()) {
                continue;
            }
            lazyFields.add(new LazyFieldPlan(entry.getValue(), template, getters));
        }

        return new AnalysisResult(lazyFields, ctorInitRanges, readResolve, readResolveGuards);
    }

    private static void analyzeReadResolve(final MethodNode readResolve,
                                           final String owner,
                                           final Map<String, FieldNode> candidates,
                                           final Map<String, InitTemplate> templates,
                                           final Set<String> excluded,
                                           final Map<String, List<InsnRange>> readResolveGuards) {
        final Set<LabelNode> referencedLabels = collectReferencedLabels(readResolve);
        final Set<AbstractInsnNode> accountedFieldInsns = Collections.newSetFromMap(new IdentityHashMap<>());

        for (AbstractInsnNode insn = readResolve.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() != Opcodes.PUTFIELD || !(insn instanceof FieldInsnNode putfield)) {
                continue;
            }
            if (!owner.equals(putfield.owner) || !candidates.containsKey(putfield.name)) {
                continue;
            }
            if (excluded.contains(putfield.name)) {
                continue;
            }
            final InitTemplate expectedTemplate = templates.get(putfield.name);
            if (expectedTemplate == null) {
                excluded.add(putfield.name);
                continue;
            }
            final ReadResolveGuardMatch guard = matchReadResolveGuard(
                    putfield, owner, expectedTemplate, referencedLabels);
            if (guard == null) {
                excluded.add(putfield.name);
            } else {
                accountedFieldInsns.add(guard.getfield);
                accountedFieldInsns.add(putfield);
                readResolveGuards.computeIfAbsent(putfield.name, k -> new ArrayList<>()).add(guard.range);
            }
        }

        for (AbstractInsnNode insn = readResolve.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if ((insn.getOpcode() == Opcodes.GETFIELD || insn.getOpcode() == Opcodes.PUTFIELD)
                    && insn instanceof FieldInsnNode fi
                    && owner.equals(fi.owner)
                    && candidates.containsKey(fi.name)
                    && !accountedFieldInsns.contains(fi)) {
                excluded.add(fi.name);
            }
        }
    }

    private static @Nullable ReadResolveGuardMatch matchReadResolveGuard(final FieldInsnNode putfield,
                                                                         final String owner,
                                                                         final InitTemplate expectedTemplate,
                                                                         final Set<LabelNode> referencedLabels) {
        final InitMatch initMatch = matchInitSequence(putfield, putfield.desc, referencedLabels);
        if (initMatch == null || !expectedTemplate.isEquivalentTo(initMatch.template)) {
            return null;
        }

        final AbstractInsnNode ifNonNull = prevRealInsnNoRefLabel(initMatch.range.start, referencedLabels);
        if (ifNonNull == null || ifNonNull.getOpcode() != Opcodes.IFNONNULL
                || !(ifNonNull instanceof JumpInsnNode jump)) {
            return null;
        }
        if (!labelImmediatelyFollows(putfield, jump.label)) {
            return null;
        }

        final AbstractInsnNode getfieldNode = prevRealInsnNoRefLabel(ifNonNull, referencedLabels);
        if (getfieldNode == null || getfieldNode.getOpcode() != Opcodes.GETFIELD
                || !(getfieldNode instanceof FieldInsnNode getfield)) {
            return null;
        }
        if (!owner.equals(getfield.owner)
                || !putfield.name.equals(getfield.name)
                || !putfield.desc.equals(getfield.desc)) {
            return null;
        }

        final AbstractInsnNode guardAload0 = prevRealInsnNoRefLabel(getfieldNode, referencedLabels);
        if (guardAload0 == null || !isAload0(guardAload0)) {
            return null;
        }

        return new ReadResolveGuardMatch(getfield, new InsnRange(guardAload0, putfield));
    }

    private static boolean labelImmediatelyFollows(final AbstractInsnNode insn, final LabelNode target) {
        for (AbstractInsnNode cursor = insn.getNext(); cursor != null; cursor = cursor.getNext()) {
            if (cursor == target) {
                return true;
            }
            if (!(cursor instanceof LabelNode)
                    && !(cursor instanceof LineNumberNode)
                    && !(cursor instanceof FrameNode)) {
                return false;
            }
        }
        return false;
    }

    private static void applyTransform(final ClassNode classNode, final AnalysisResult analysis) {
        final String owner = classNode.name;
        final Set<String> lazyNames = new HashSet<>();

        for (final LazyFieldPlan plan : analysis.lazyFields) {
            plan.field.access |= Opcodes.ACC_VOLATILE;
            lazyNames.add(plan.field.name);
        }

        for (final Map.Entry<MethodNode, Map<String, InsnRange>> entry : analysis.ctorInitRanges.entrySet()) {
            final MethodNode ctor = entry.getKey();
            for (final Map.Entry<String, InsnRange> rangeEntry : entry.getValue().entrySet()) {
                if (lazyNames.contains(rangeEntry.getKey())) {
                    removeRangePreservingLabels(ctor.instructions, rangeEntry.getValue());
                }
            }
        }

        if (analysis.readResolve != null) {
            for (final LazyFieldPlan plan : analysis.lazyFields) {
                final List<InsnRange> guards = analysis.readResolveGuards.get(plan.field.name);
                if (guards == null) {
                    continue;
                }
                for (final InsnRange range : guards) {
                    removeRangePreservingLabels(analysis.readResolve.instructions, range);
                }
            }
        }

        for (final LazyFieldPlan plan : analysis.lazyFields) {
            for (final MethodNode getter : plan.getters) {
                rewriteGetterToDcl(getter, owner, plan);
            }
        }

        ensureWriteReplace(classNode, owner, analysis.lazyFields);
    }

    private static void removeRangePreservingLabels(final InsnList insns, final InsnRange range) {
        AbstractInsnNode cursor = range.start;
        while (cursor != null) {
            final AbstractInsnNode next = cursor.getNext();
            final boolean isEnd = cursor == range.end;
            if (!(cursor instanceof LabelNode)) {
                insns.remove(cursor);
            }
            if (isEnd) {
                break;
            }
            cursor = next;
        }
    }

    private static void rewriteGetterToDcl(final MethodNode getter,
                                           final String owner,
                                           final LazyFieldPlan plan) {
        final FieldNode field = plan.field;
        final InitTemplate template = plan.template;

        final InsnList il = new InsnList();
        final LabelNode slowPath = new LabelNode();
        final LabelNode tryStart = new LabelNode();
        final LabelNode unlock = new LabelNode();
        final LabelNode tryEnd = new LabelNode();
        final LabelNode catchStart = new LabelNode();
        final LabelNode catchEnd = new LabelNode();

        // 无锁快路径
        il.add(new VarInsnNode(Opcodes.ALOAD, 0));
        il.add(new FieldInsnNode(Opcodes.GETFIELD, owner, field.name, field.desc));
        il.add(new VarInsnNode(Opcodes.ASTORE, 1));
        il.add(new VarInsnNode(Opcodes.ALOAD, 1));
        il.add(new JumpInsnNode(Opcodes.IFNULL, slowPath));
        il.add(new VarInsnNode(Opcodes.ALOAD, 1));
        il.add(new InsnNode(Opcodes.ARETURN));

        // 同步冷路径
        il.add(slowPath);
        il.add(new VarInsnNode(Opcodes.ALOAD, 0));
        il.add(new InsnNode(Opcodes.DUP));
        il.add(new VarInsnNode(Opcodes.ASTORE, 2));
        il.add(new InsnNode(Opcodes.MONITORENTER));

        il.add(tryStart);
        il.add(new VarInsnNode(Opcodes.ALOAD, 0));
        il.add(new FieldInsnNode(Opcodes.GETFIELD, owner, field.name, field.desc));
        il.add(new VarInsnNode(Opcodes.ASTORE, 1));
        il.add(new VarInsnNode(Opcodes.ALOAD, 1));
        il.add(new JumpInsnNode(Opcodes.IFNONNULL, unlock));

        il.add(new TypeInsnNode(Opcodes.NEW, template.internalType));
        il.add(new InsnNode(Opcodes.DUP));
        for (final AbstractInsnNode arg : template.argInsns) {
            il.add(arg.clone(Collections.emptyMap()));
        }
        il.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, template.internalType, CTOR_NAME, template.ctorDesc, false));
        il.add(new VarInsnNode(Opcodes.ASTORE, 1));
        il.add(new VarInsnNode(Opcodes.ALOAD, 0));
        il.add(new VarInsnNode(Opcodes.ALOAD, 1));
        il.add(new FieldInsnNode(Opcodes.PUTFIELD, owner, field.name, field.desc));

        il.add(unlock);
        il.add(new VarInsnNode(Opcodes.ALOAD, 2));
        il.add(new InsnNode(Opcodes.MONITOREXIT));
        il.add(tryEnd);
        il.add(new VarInsnNode(Opcodes.ALOAD, 1));
        il.add(new InsnNode(Opcodes.ARETURN));

        il.add(catchStart);
        il.add(new VarInsnNode(Opcodes.ASTORE, 3));
        il.add(new VarInsnNode(Opcodes.ALOAD, 2));
        il.add(new InsnNode(Opcodes.MONITOREXIT));
        il.add(catchEnd);
        il.add(new VarInsnNode(Opcodes.ALOAD, 3));
        il.add(new InsnNode(Opcodes.ATHROW));

        getter.instructions.clear();
        getter.instructions.add(il);
        getter.tryCatchBlocks = new ArrayList<>();
        getter.tryCatchBlocks.add(new TryCatchBlockNode(tryStart, tryEnd, catchStart, null));
        getter.tryCatchBlocks.add(new TryCatchBlockNode(catchStart, catchEnd, catchStart, null));
        if (getter.localVariables != null) {
            getter.localVariables.clear();
        }
        getter.maxStack = 0;
        getter.maxLocals = 0;
    }

    private static void ensureWriteReplace(final ClassNode classNode,
                                           final String owner,
                                           final List<LazyFieldPlan> lazyFields) {
        MethodNode existing = null;
        for (final MethodNode method : classNode.methods) {
            if (WRITE_REPLACE_NAME.equals(method.name)
                    && SERIALIZE_HOOK_DESC.equals(method.desc)
                    && (method.access & Opcodes.ACC_STATIC) == 0) {
                existing = method;
                break;
            }
        }

        if (existing == null) {
            final MethodNode writeReplace = new MethodNode(
                    Opcodes.ACC_PROTECTED, WRITE_REPLACE_NAME, SERIALIZE_HOOK_DESC, null, null);
            appendPopulateCalls(writeReplace.instructions, owner, lazyFields);
            writeReplace.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
            writeReplace.instructions.add(new InsnNode(Opcodes.ARETURN));
            classNode.methods.add(writeReplace);
            return;
        }

        final List<AbstractInsnNode> returns = new ArrayList<>();
        for (AbstractInsnNode insn = existing.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() == Opcodes.ARETURN) {
                returns.add(insn);
            }
        }
        for (final AbstractInsnNode ret : returns) {
            final InsnList populate = new InsnList();
            appendPopulateCalls(populate, owner, lazyFields);
            existing.instructions.insertBefore(ret, populate);
        }
    }

    private static void appendPopulateCalls(final InsnList target,
                                            final String owner,
                                            final List<LazyFieldPlan> lazyFields) {
        for (final LazyFieldPlan plan : lazyFields) {
            final MethodNode rep = plan.getters.get(0);
            final int invokeOpcode = (rep.access & Opcodes.ACC_PRIVATE) != 0
                    ? Opcodes.INVOKESPECIAL
                    : Opcodes.INVOKEVIRTUAL;
            target.add(new VarInsnNode(Opcodes.ALOAD, 0));
            target.add(new MethodInsnNode(invokeOpcode, owner, rep.name, rep.desc, false));
            target.add(new InsnNode(Opcodes.POP));
        }
    }

    private static boolean isDelegatingCtor(final MethodNode ctor, final String owner) {
        for (AbstractInsnNode insn = ctor.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn.getOpcode() == Opcodes.INVOKESPECIAL
                    && insn instanceof MethodInsnNode mi
                    && owner.equals(mi.owner)
                    && CTOR_NAME.equals(mi.name)) {
                return true;
            }
        }
        return false;
    }

    private static @Nullable String matchSimpleGetterField(final MethodNode method,
                                                           final String owner,
                                                           final Map<String, FieldNode> candidates) {
        if ((method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_SYNCHRONIZED)) != 0) {
            return null;
        }
        if (method.tryCatchBlocks != null && !method.tryCatchBlocks.isEmpty()) {
            return null;
        }
        final List<AbstractInsnNode> real = new ArrayList<>(4);
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (isMetadataInsn(insn)) {
                continue;
            }
            real.add(insn);
            if (real.size() > 3) {
                return null;
            }
        }
        if (real.size() != 3) {
            return null;
        }
        if (!isAload0(real.get(0)) || real.get(2).getOpcode() != Opcodes.ARETURN) {
            return null;
        }
        if (real.get(1).getOpcode() != Opcodes.GETFIELD || !(real.get(1) instanceof FieldInsnNode fi)) {
            return null;
        }
        if (!owner.equals(fi.owner) || !candidates.containsKey(fi.name)) {
            return null;
        }
        if (!("()" + fi.desc).equals(method.desc)) {
            return null;
        }
        return fi.name;
    }

    private static @Nullable InitMatch matchInitSequence(final FieldInsnNode putfield,
                                                         final String fieldDesc,
                                                         final Set<LabelNode> referencedLabels) {
        if (!fieldDesc.equals(putfield.desc)) {
            return null;
        }
        final String internalType = Type.getType(fieldDesc).getInternalName();

        final AbstractInsnNode invokeNode = prevRealInsnNoRefLabel(putfield, referencedLabels);
        if (invokeNode == null || invokeNode.getOpcode() != Opcodes.INVOKESPECIAL
                || !(invokeNode instanceof MethodInsnNode invokeSpecial)) {
            return null;
        }
        if (!internalType.equals(invokeSpecial.owner) || !CTOR_NAME.equals(invokeSpecial.name)) {
            return null;
        }

        final String ctorDesc = invokeSpecial.desc;
        if (NO_ARG_CTOR_DESC.equals(ctorDesc)) {
            final AbstractInsnNode dup = prevRealInsnNoRefLabel(invokeNode, referencedLabels);
            if (dup == null || dup.getOpcode() != Opcodes.DUP) {
                return null;
            }
            final AbstractInsnNode aload0 = matchNewAndAload0(dup, internalType, referencedLabels);
            if (aload0 == null) {
                return null;
            }
            return new InitMatch(
                    new InitTemplate(internalType, ctorDesc, List.of()),
                    new InsnRange(aload0, putfield));
        }

        if (!FLOAT_CTOR_DESC.equals(ctorDesc)) {
            return null;
        }

        final List<AbstractInsnNode> reversedArgs = new ArrayList<>(MAX_PURE_ARG_INSNS);
        AbstractInsnNode cursor = invokeNode;
        AbstractInsnNode dupNode = null;
        for (int i = 0; i <= MAX_PURE_ARG_INSNS; i++) {
            cursor = prevRealInsnNoRefLabel(cursor, referencedLabels);
            if (cursor == null) {
                return null;
            }
            if (cursor.getOpcode() == Opcodes.DUP) {
                dupNode = cursor;
                break;
            }
            if (reversedArgs.size() == MAX_PURE_ARG_INSNS) {
                return null;
            }
            reversedArgs.add(cursor);
        }
        if (dupNode == null || reversedArgs.isEmpty()) {
            return null;
        }

        final AbstractInsnNode aload0 = matchNewAndAload0(dupNode, internalType, referencedLabels);
        if (aload0 == null) {
            return null;
        }

        Collections.reverse(reversedArgs);
        if (!isValidPureFloatArgs(reversedArgs)) {
            return null;
        }
        return new InitMatch(
                new InitTemplate(internalType, ctorDesc, List.copyOf(reversedArgs)),
                new InsnRange(aload0, putfield));
    }

    private static @Nullable AbstractInsnNode matchNewAndAload0(final AbstractInsnNode dupNode,
                                                                final String internalType,
                                                                final Set<LabelNode> referencedLabels) {
        final AbstractInsnNode newNode = prevRealInsnNoRefLabel(dupNode, referencedLabels);
        if (newNode == null || newNode.getOpcode() != Opcodes.NEW
                || !(newNode instanceof TypeInsnNode typeInsn)
                || !internalType.equals(typeInsn.desc)) {
            return null;
        }
        final AbstractInsnNode aload0 = prevRealInsnNoRefLabel(newNode, referencedLabels);
        return aload0 != null && isAload0(aload0) ? aload0 : null;
    }

    private static boolean isValidPureFloatArgs(final List<AbstractInsnNode> args) {
        if (args.isEmpty() || args.size() > MAX_PURE_ARG_INSNS) {
            return false;
        }
        final Deque<Type> stack = new ArrayDeque<>(4);
        for (final AbstractInsnNode insn : args) {
            final int op = insn.getOpcode();
            if (op == Opcodes.FCONST_0 || op == Opcodes.FCONST_1 || op == Opcodes.FCONST_2) {
                stack.push(Type.FLOAT_TYPE);
            } else if ((op >= Opcodes.ICONST_M1 && op <= Opcodes.ICONST_5)
                    || op == Opcodes.BIPUSH || op == Opcodes.SIPUSH) {
                stack.push(Type.INT_TYPE);
            } else if (insn instanceof LdcInsnNode ldc) {
                if (ldc.cst instanceof Float) {
                    stack.push(Type.FLOAT_TYPE);
                } else if (ldc.cst instanceof Integer) {
                    stack.push(Type.INT_TYPE);
                } else if (ldc.cst instanceof String) {
                    stack.push(Type.getType(String.class));
                } else {
                    return false;
                }
            } else if (op == Opcodes.GETSTATIC && insn instanceof FieldInsnNode fi) {
                final Type fieldType = Type.getType(fi.desc);
                if (fieldType.getSize() != 1) {
                    return false;
                }
                stack.push(fieldType);
            } else if ((op == Opcodes.INVOKESTATIC
                    || op == Opcodes.INVOKEVIRTUAL
                    || op == Opcodes.INVOKEINTERFACE)
                    && insn instanceof MethodInsnNode mi) {
                final Type[] argTypes = Type.getArgumentTypes(mi.desc);
                for (int i = argTypes.length - 1; i >= 0; i--) {
                    if (stack.isEmpty() || !isTypeCompatible(stack.pop(), argTypes[i])) {
                        return false;
                    }
                }
                if (op != Opcodes.INVOKESTATIC) {
                    if (stack.isEmpty()) {
                        return false;
                    }
                    final Type receiver = stack.pop();
                    if (receiver.getSort() != Type.OBJECT) {
                        return false;
                    }
                }
                final Type retType = Type.getReturnType(mi.desc);
                if (retType.getSort() == Type.VOID || retType.getSize() != 1) {
                    return false;
                }
                stack.push(retType);
            } else {
                return false;
            }
        }
        return stack.size() == 1 && Type.FLOAT_TYPE.equals(stack.peek());
    }

    private static boolean isTypeCompatible(final Type actual, final Type expected) {
        if (actual.equals(expected)) {
            return true;
        }
        return actual.getSort() == Type.OBJECT && expected.getSort() == Type.OBJECT;
    }

    private static @Nullable AbstractInsnNode prevRealInsnNoRefLabel(final AbstractInsnNode start,
                                                                     final Set<LabelNode> referencedLabels) {
        for (AbstractInsnNode cursor = start.getPrevious(); cursor != null; cursor = cursor.getPrevious()) {
            if (cursor instanceof LabelNode label) {
                if (referencedLabels.contains(label)) {
                    return null;
                }
                continue;
            }
            if (cursor instanceof LineNumberNode || cursor instanceof FrameNode) {
                continue;
            }
            return cursor;
        }
        return null;
    }

    private static Set<LabelNode> collectReferencedLabels(final MethodNode method) {
        final Set<LabelNode> refs = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof JumpInsnNode jump) {
                refs.add(jump.label);
            } else if (insn instanceof TableSwitchInsnNode ts) {
                refs.add(ts.dflt);
                refs.addAll(ts.labels);
            } else if (insn instanceof LookupSwitchInsnNode ls) {
                refs.add(ls.dflt);
                refs.addAll(ls.labels);
            }
        }
        if (method.tryCatchBlocks != null) {
            for (final TryCatchBlockNode tcb : method.tryCatchBlocks) {
                refs.add(tcb.start);
                refs.add(tcb.end);
                refs.add(tcb.handler);
            }
        }
        return refs;
    }

    private static boolean isMetadataInsn(final AbstractInsnNode insn) {
        return insn instanceof LabelNode || insn instanceof LineNumberNode || insn instanceof FrameNode;
    }

    private static boolean isAload0(final @Nullable AbstractInsnNode insn) {
        return insn != null
                && insn.getOpcode() == Opcodes.ALOAD
                && insn instanceof VarInsnNode varInsn
                && varInsn.var == 0;
    }

    private static boolean insnEquals(final AbstractInsnNode a, final AbstractInsnNode b) {
        if (a.getOpcode() != b.getOpcode() || a.getType() != b.getType()) {
            return false;
        }
        if (a instanceof InsnNode) {
            return true;
        }
        if (a instanceof IntInsnNode ia && b instanceof IntInsnNode ib) {
            return ia.operand == ib.operand;
        }
        if (a instanceof LdcInsnNode la && b instanceof LdcInsnNode lb) {
            return Objects.equals(la.cst, lb.cst);
        }
        if (a instanceof FieldInsnNode fa && b instanceof FieldInsnNode fb) {
            return fa.owner.equals(fb.owner) && fa.name.equals(fb.name) && fa.desc.equals(fb.desc);
        }
        if (a instanceof MethodInsnNode ma && b instanceof MethodInsnNode mb) {
            return ma.owner.equals(mb.owner)
                    && ma.name.equals(mb.name)
                    && ma.desc.equals(mb.desc)
                    && ma.itf == mb.itf;
        }
        return false;
    }

    private record InsnRange(AbstractInsnNode start, AbstractInsnNode end) {
    }

    private record InitTemplate(String internalType, String ctorDesc, List<AbstractInsnNode> argInsns) {

        boolean isEquivalentTo(final InitTemplate other) {
            if (!internalType.equals(other.internalType)
                    || !ctorDesc.equals(other.ctorDesc)
                    || argInsns.size() != other.argInsns.size()) {
                return false;
            }
            for (int i = 0; i < argInsns.size(); i++) {
                if (!insnEquals(argInsns.get(i), other.argInsns.get(i))) {
                    return false;
                }
            }
            return true;
        }

    }

    private record InitMatch(InitTemplate template, InsnRange range) {
    }

    private record ReadResolveGuardMatch(FieldInsnNode getfield, InsnRange range) {
    }

    private record LazyFieldPlan(FieldNode field, InitTemplate template, List<MethodNode> getters) {
    }

    private record AnalysisResult(
            List<LazyFieldPlan> lazyFields,
            Map<MethodNode, Map<String, InsnRange>> ctorInitRanges,
            @Nullable MethodNode readResolve,
            Map<String, List<InsnRange>> readResolveGuards
    ) {

        static AnalysisResult empty() {
            return new AnalysisResult(List.of(), Map.of(), null, Map.of());
        }

    }

}
