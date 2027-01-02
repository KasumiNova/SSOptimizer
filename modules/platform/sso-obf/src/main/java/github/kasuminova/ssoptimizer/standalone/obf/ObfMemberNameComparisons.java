package github.kasuminova.ssoptimizer.standalone.obf;

import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;

final class ObfMemberNameComparisons {

    private static final System.Logger LOGGER = System.getLogger(ObfMemberNameComparisons.class.getName());

    private static final String HANDLE      = "java/lang/invoke/MethodHandle";
    private static final String HANDLE_DESC = "Ljava/lang/invoke/MethodHandle;";
    private static final String LOOKUP      = "java/lang/invoke/MethodHandles$Lookup";

    private static final String FIND_VIRTUAL_DESC = "(Ljava/lang/Class;Ljava/lang/String;Ljava/lang/invoke/MethodType;)Ljava/lang/invoke/MethodHandle;";
    private static final String COMPARISON_DESC   = "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Z)Z";

    private ObfMemberNameComparisons() {
    }

    static boolean isReflectiveGetName(String owner, String name, String desc) {
        return "getName".equals(name)
                && "()Ljava/lang/String;".equals(desc)
                && ("java/lang/reflect/Method".equals(owner)
                        || "java/lang/reflect/Field".equals(owner)
                        || "java/lang/reflect/Member".equals(owner));
    }

    static boolean isFindVirtual(String owner, String name, String desc) {
        return LOOKUP.equals(owner) && "findVirtual".equals(name) && FIND_VIRTUAL_DESC.equals(desc);
    }

    static boolean isHandleInvoke(String owner, String name, String desc) {
        return HANDLE.equals(owner)
                && ("invoke".equals(name) || "invokeExact".equals(name))
                && handleInvokeDescriptor(desc);
    }

    static boolean isEqualityCall(String owner, String name, String desc) {
        if ("java/lang/String".equals(owner) && "equals".equals(name) && "(Ljava/lang/Object;)Z".equals(desc)) {
            return true;
        }
        return "(Ljava/lang/Object;Ljava/lang/Object;)Z".equals(desc)
                && (("java/util/Objects".equals(owner) && "equals".equals(name))
                        || ("kotlin/jvm/internal/Intrinsics".equals(owner) && "areEqual".equals(name)));
    }

    static boolean rewrite(ClassNode owner) {
        if (ObfReflectionNames.INTERNAL_NAME.equals(owner.name)) {
            return false;
        }
        int methodCount = owner.methods.size();
        if (methodCount == 0) {
            return false;
        }
        Set<String> handleFieldCandidates = staticFinalFieldNames(owner, HANDLE_DESC);
        boolean[] hasEquality = new boolean[methodCount];
        boolean[] hasDirectName = new boolean[methodCount];
        boolean[] hasHandleInvoke = new boolean[methodCount];
        boolean[] isHelperCandidate = new boolean[methodCount];
        @SuppressWarnings("unchecked")
        @Nullable Set<String>[] readHandleFields = new Set[methodCount];
        @SuppressWarnings("unchecked")
        @Nullable Set<String>[] calledOwnWrappers = new Set[methodCount];

        MethodNode clinit = null;
        boolean clinitHasFindVirtual = false;
        boolean anyEquality = false;
        boolean anyDirectName = false;
        boolean anyHandleInvokeCandidate = false;

        for (int i = 0; i < methodCount; i++) {
            MethodNode method = owner.methods.get(i);
            boolean isClinit = "<clinit>".equals(method.name);
            if (isClinit) {
                clinit = method;
            }
            boolean maybeHelper = (method.access & Opcodes.ACC_STATIC) != 0 && nameDescriptor(method.desc);
            boolean hasAreturn = false;
            boolean methodHandleCall = false;
            Set<String> reads = null;
            Set<String> ownWrappers = null;

            for (AbstractInsnNode instruction : method.instructions) {
                int opcode = instruction.getOpcode();
                if (opcode == Opcodes.ARETURN) {
                    hasAreturn = true;
                    continue;
                }
                if (instruction instanceof FieldInsnNode field) {
                    if (opcode == Opcodes.GETSTATIC
                            && !handleFieldCandidates.isEmpty()
                            && owner.name.equals(field.owner)
                            && handleFieldCandidates.contains(field.name)) {
                        if (reads == null) {
                            reads = new HashSet<>(2);
                        }
                        reads.add(field.name);
                    }
                    continue;
                }
                if (!(instruction instanceof MethodInsnNode call)) {
                    continue;
                }

                if (isEqualityCall(call) && !extended(call)) {
                    hasEquality[i] = true;
                    anyEquality = true;
                } else if (isReflectiveGetName(call)) {
                    hasDirectName[i] = true;
                    anyDirectName = true;
                } else if (isHandleInvokeCall(call)) {
                    methodHandleCall = true;
                } else if (isClinit && isFindVirtualCall(call)) {
                    clinitHasFindVirtual = true;
                } else if (opcode == Opcodes.INVOKESTATIC
                        && owner.name.equals(call.owner)
                        && nameDescriptor(call.desc)) {
                    if (ownWrappers == null) {
                        ownWrappers = new HashSet<>(2);
                    }
                    ownWrappers.add(call.name + call.desc);
                }
            }

            if (methodHandleCall && reads != null) {
                hasHandleInvoke[i] = true;
                readHandleFields[i] = reads;
                anyHandleInvokeCandidate = true;
            }
            calledOwnWrappers[i] = ownWrappers;
            if (maybeHelper && hasAreturn) {
                isHelperCandidate[i] = true;
            }
        }

        boolean mayHaveHandleSource = !handleFieldCandidates.isEmpty() && clinitHasFindVirtual && anyHandleInvokeCandidate;
        if (!anyEquality || (!anyDirectName && !mayHaveHandleSource)) {
            return false;
        }

        Map<MethodNode, Flow> flows = new IdentityHashMap<>();
        Set<String> handles = Set.of();
        if (mayHaveHandleSource && clinit != null) {
            Flow clinitFlow = analyze(owner.name, clinit);
            if (clinitFlow != null) {
                flows.put(clinit, clinitFlow);
                handles = handles(owner, clinit, clinitFlow);
            }
        }
        if (!anyDirectName && handles.isEmpty()) {
            return false;
        }

        boolean[] usesConfirmedHandle = new boolean[methodCount];
        if (!handles.isEmpty()) {
            for (int i = 0; i < methodCount; i++) {
                if (hasHandleInvoke[i] && intersects(readHandleFields[i], handles)) {
                    usesConfirmedHandle[i] = true;
                }
            }
        }

        Set<String> helpers = resolveHelpers(
                owner, flows, handles, isHelperCandidate, hasDirectName, usesConfirmedHandle, calledOwnWrappers);

        boolean changed = false;
        for (int i = 0; i < methodCount; i++) {
            if (!hasEquality[i]) {
                continue;
            }
            if (!hasDirectName[i]
                    && !usesConfirmedHandle[i]
                    && (helpers.isEmpty() || !intersects(calledOwnWrappers[i], helpers))) {
                continue;
            }
            MethodNode method = owner.methods.get(i);
            Flow flow = flows.get(method);
            if (flow == null) {
                flow = analyze(owner.name, method);
                if (flow == null) {
                    continue;
                }
                flows.put(method, flow);
            }
            changed |= rewriteMethod(owner.name, method, flow, handles, helpers);
        }
        return changed;
    }

    private static Set<String> resolveHelpers(ClassNode owner, Map<MethodNode, Flow> flows, Set<String> handles,
                                              boolean[] isHelperCandidate, boolean[] hasDirectName,
                                              boolean[] usesConfirmedHandle, @Nullable Set<String>[] calledOwnWrappers) {
        int methodCount = owner.methods.size();
        Set<String> helpers = new HashSet<>();
        Set<String> frontier = null;
        // 第一轮只分析直接读取反射名称或已确认 MethodHandle 的静态方法，后续轮次只扩展调用了新增 helper 的方法。
        for (int i = 0; i < methodCount; i++) {
            if (!isHelperCandidate[i] || (!hasDirectName[i] && !usesConfirmedHandle[i])) {
                continue;
            }
            MethodNode method = owner.methods.get(i);
            Flow flow = getOrAnalyze(owner.name, method, flows);
            if (flow != null && isValidHelper(owner.name, method, flow, handles, helpers)) {
                String key = method.name + method.desc;
                if (helpers.add(key)) {
                    if (frontier == null) {
                        frontier = new HashSet<>(4);
                    }
                    frontier.add(key);
                }
            }
        }
        while (frontier != null && !frontier.isEmpty()) {
            Set<String> nextFrontier = null;
            for (int i = 0; i < methodCount; i++) {
                if (!isHelperCandidate[i] || !intersects(calledOwnWrappers[i], frontier)) {
                    continue;
                }
                MethodNode method = owner.methods.get(i);
                String key = method.name + method.desc;
                if (helpers.contains(key)) {
                    continue;
                }
                Flow flow = getOrAnalyze(owner.name, method, flows);
                if (flow != null && isValidHelper(owner.name, method, flow, handles, helpers)) {
                    if (helpers.add(key)) {
                        if (nextFrontier == null) {
                            nextFrontier = new HashSet<>(4);
                        }
                        nextFrontier.add(key);
                    }
                }
            }
            frontier = nextFrontier;
        }
        return helpers.isEmpty() ? Set.of() : helpers;
    }

    private static @Nullable Flow getOrAnalyze(String ownerName, MethodNode method, Map<MethodNode, Flow> flows) {
        Flow existing = flows.get(method);
        if (existing != null) {
            return existing;
        }
        Flow computed = analyze(ownerName, method);
        if (computed != null) {
            flows.put(method, computed);
        }
        return computed;
    }

    private static boolean isValidHelper(String ownerName, MethodNode method, Flow flow,
                                         Set<String> handles, Set<String> helpers) {
        boolean found = false;
        boolean valid = true;
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction.getOpcode() != Opcodes.ARETURN) {
                continue;
            }
            SourceValue value = flow.top(instruction, 0);
            if (value == null) {
                continue;
            }
            for (AbstractInsnNode source : value.insns) {
                if (source.getOpcode() == Opcodes.ACONST_NULL) {
                    continue;
                }
                if (!(source instanceof MethodInsnNode call) || !nameCall(ownerName, call, handles, helpers, flow)) {
                    valid = false;
                    break;
                }
                SourceValue argument = flow.top(call, 0);
                if (!parameter(argument, 0)) {
                    valid = false;
                    break;
                }
                found = true;
            }
            if (value.insns.isEmpty()) {
                valid = false;
            }
        }
        return valid && found;
    }

    private static @Nullable Flow analyze(String ownerName, MethodNode method) {
        try {
            return new Flow(ownerName, method);
        } catch (AnalyzerException unsupported) {
            LOGGER.log(System.Logger.Level.WARNING, "跳过成员名比较分析：" + ownerName + "." + method.name + method.desc, unsupported);
            return null;
        }
    }

    private static boolean intersects(@Nullable Set<String> a, @Nullable Set<String> b) {
        if (a == null || a.isEmpty() || b == null || b.isEmpty()) {
            return false;
        }
        for (String item : a) {
            if (b.contains(item)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isReflectiveGetName(MethodInsnNode call) {
        int opcode = call.getOpcode();
        return (opcode == Opcodes.INVOKEVIRTUAL || opcode == Opcodes.INVOKEINTERFACE)
                && isReflectiveGetName(call.owner, call.name, call.desc);
    }

    private static boolean isHandleInvokeCall(MethodInsnNode call) {
        return call.getOpcode() == Opcodes.INVOKEVIRTUAL && isHandleInvoke(call.owner, call.name, call.desc);
    }

    private static boolean isFindVirtualCall(MethodInsnNode call) {
        return call.getOpcode() == Opcodes.INVOKEVIRTUAL && isFindVirtual(call.owner, call.name, call.desc);
    }

    private static boolean isEqualityCall(MethodInsnNode call) {
        if (call.getOpcode() == Opcodes.INVOKEVIRTUAL) {
            return "java/lang/String".equals(call.owner)
                    && "equals".equals(call.name)
                    && "(Ljava/lang/Object;)Z".equals(call.desc);
        }
        if (call.getOpcode() == Opcodes.INVOKESTATIC && "(Ljava/lang/Object;Ljava/lang/Object;)Z".equals(call.desc)) {
            return ("java/util/Objects".equals(call.owner) && "equals".equals(call.name))
                    || ("kotlin/jvm/internal/Intrinsics".equals(call.owner) && "areEqual".equals(call.name));
        }
        return false;
    }

    private static boolean rewriteMethod(String owner, MethodNode method, Flow flow, Set<String> handles, Set<String> helpers) {
        int scratch = -1;
        boolean changed = false;
        Map<MethodInsnNode, Integer> captured = new IdentityHashMap<>();
        for (AbstractInsnNode instruction : method.instructions.toArray()) {
            if (!(instruction instanceof MethodInsnNode equals) || !isEqualityCall(equals) || extended(equals)) {
                continue;
            }
            MethodInsnNode producer = producer(owner, flow.top(equals, 1), handles, helpers, flow);
            boolean nameIsLeft = producer != null;
            if (producer == null) {
                producer = producer(owner, flow.top(equals, 0), handles, helpers, flow);
            }
            if (producer == null || !linear(method, producer, equals)) {
                continue;
            }
            if (scratch < 0) {
                scratch = method.maxLocals;
                method.maxLocals += 3;
                method.maxStack += 4;
            }
            Integer member = captured.get(producer);
            if (member == null) {
                member = method.maxLocals++;
                captured.put(producer, member);
                InsnList capture = new InsnList();
                capture.add(new InsnNode(Opcodes.DUP));
                capture.add(new VarInsnNode(Opcodes.ASTORE, member));
                method.instructions.insertBefore(producer, capture);
            }
            int left = scratch;
            int right = scratch + 1;
            InsnList save = new InsnList();
            save.add(new VarInsnNode(Opcodes.ASTORE, right));
            save.add(new InsnNode(Opcodes.DUP));
            save.add(new VarInsnNode(Opcodes.ASTORE, left));
            save.add(new VarInsnNode(Opcodes.ALOAD, right));
            method.instructions.insertBefore(equals, save);
            int result = scratch + 2;
            InsnList extension = new InsnList();
            extension.add(new VarInsnNode(Opcodes.ISTORE, result));
            extension.add(new VarInsnNode(Opcodes.ALOAD, member));
            extension.add(new VarInsnNode(Opcodes.ALOAD, nameIsLeft ? right : left));
            extension.add(new VarInsnNode(Opcodes.ALOAD, nameIsLeft ? left : right));
            extension.add(new VarInsnNode(Opcodes.ILOAD, result));
            extension.add(new MethodInsnNode(Opcodes.INVOKESTATIC, ObfReflectionNames.INTERNAL_NAME, "comparison", COMPARISON_DESC, false));
            method.instructions.insert(equals, extension);
            changed = true;
        }
        return changed;
    }

    private static boolean extended(MethodInsnNode equals) {
        AbstractInsnNode cursor = equals.getNext();
        for (int opcode : new int[] {Opcodes.ISTORE, Opcodes.ALOAD, Opcodes.ALOAD, Opcodes.ALOAD, Opcodes.ILOAD}) {
            if (cursor == null || cursor.getOpcode() != opcode) {
                return false;
            }
            cursor = cursor.getNext();
        }
        return cursor instanceof MethodInsnNode call
                && ObfReflectionNames.INTERNAL_NAME.equals(call.owner)
                && "comparison".equals(call.name)
                && COMPARISON_DESC.equals(call.desc);
    }

    private static boolean linear(MethodNode method, AbstractInsnNode from, AbstractInsnNode to) {
        Set<LabelNode> targets = new HashSet<>();
        for (AbstractInsnNode instruction : method.instructions) {
            if (instruction instanceof JumpInsnNode jump) {
                targets.add(jump.label);
            }
            if (instruction instanceof TableSwitchInsnNode table) {
                targets.add(table.dflt);
                targets.addAll(table.labels);
            }
            if (instruction instanceof LookupSwitchInsnNode table) {
                targets.add(table.dflt);
                targets.addAll(table.labels);
            }
        }
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            targets.add(block.handler);
        }
        for (AbstractInsnNode instruction = from.getNext(); instruction != null; instruction = instruction.getNext()) {
            if (instruction == to) {
                return true;
            }
            if (targets.contains(instruction) || instruction instanceof FrameNode || instruction instanceof JumpInsnNode
                    || instruction instanceof TableSwitchInsnNode || instruction instanceof LookupSwitchInsnNode
                    || instruction.getOpcode() == Opcodes.RET || instruction.getOpcode() == Opcodes.ATHROW
                    || (instruction.getOpcode() >= Opcodes.IRETURN && instruction.getOpcode() <= Opcodes.RETURN)) {
                return false;
            }
        }
        return false;
    }

    private static @Nullable MethodInsnNode producer(String owner, @Nullable SourceValue value, Set<String> handles, Set<String> helpers,
                                                     Flow flow) {
        if (value == null || value.insns.size() != 1) {
            return null;
        }
        AbstractInsnNode source = value.insns.iterator().next();
        return source instanceof MethodInsnNode call && nameCall(owner, call, handles, helpers, flow) ? call : null;
    }

    private static boolean nameCall(String owner, MethodInsnNode call, Set<String> handles, Set<String> helpers, Flow flow) {
        if (call.getOpcode() == Opcodes.INVOKESTATIC && call.owner.equals(owner)) {
            return helpers.contains(call.name + call.desc);
        }
        if (isReflectiveGetName(call)) {
            return true;
        }
        if (!isHandleInvokeCall(call)) {
            return false;
        }
        SourceValue handle = flow.top(call, 1);
        if (handle == null || handle.insns.size() != 1) {
            return false;
        }
        AbstractInsnNode source = handle.insns.iterator().next();
        return source instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                && field.owner.equals(owner) && handles.contains(field.name);
    }

    private static Set<String> handles(ClassNode owner, MethodNode clinit, Flow clinitFlow) {
        Set<String> memberClassFields = staticFinalFields(owner, clinit, clinitFlow, "Ljava/lang/Class;",
                ObfMemberNameComparisons::isMemberClassSource);
        return staticFinalFields(owner, clinit, clinitFlow, HANDLE_DESC,
                (source, flow) -> source instanceof MethodInsnNode call && getNameHandle(owner.name, call, flow, memberClassFields));
    }

    private static Set<String> staticFinalFieldNames(ClassNode owner, String descriptor) {
        Set<String> candidates = null;
        for (FieldNode field : owner.fields) {
            if (field.desc.equals(descriptor)
                    && (field.access & (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) == (Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) {
                if (candidates == null) {
                    candidates = new HashSet<>(4);
                }
                candidates.add(field.name);
            }
        }
        return candidates == null ? Set.of() : candidates;
    }

    private static Set<String> staticFinalFields(ClassNode owner, MethodNode clinit, Flow clinitFlow,
                                                 String descriptor, BiPredicate<AbstractInsnNode, Flow> sourceMatcher) {
        Set<String> candidates = staticFinalFieldNames(owner, descriptor);
        if (candidates.isEmpty()) {
            return Set.of();
        }
        Set<String> valid = new HashSet<>();
        Set<String> invalid = new HashSet<>();
        for (MethodNode method : owner.methods) {
            boolean isClinit = method == clinit;
            Flow flow = isClinit ? clinitFlow : null;
            for (AbstractInsnNode instruction : method.instructions) {
                if (!(instruction instanceof FieldInsnNode field) || field.getOpcode() != Opcodes.PUTSTATIC
                        || !field.owner.equals(owner.name) || !candidates.contains(field.name)) {
                    continue;
                }
                SourceValue value = flow == null ? null : flow.top(field, 0);
                boolean found = false;
                boolean good = isClinit && value != null && !value.insns.isEmpty();
                if (flow != null && value != null) {
                    for (AbstractInsnNode source : value.insns) {
                        if (source.getOpcode() == Opcodes.ACONST_NULL) {
                            continue;
                        }
                        if (sourceMatcher.test(source, flow)) {
                            found = true;
                        } else {
                            good = false;
                        }
                    }
                }
                if (good && found) {
                    valid.add(field.name);
                } else {
                    invalid.add(field.name);
                }
            }
        }
        valid.removeAll(invalid);
        return valid;
    }

    private static boolean getNameHandle(String owner, MethodInsnNode call, Flow flow, Set<String> memberClassFields) {
        if (!isFindVirtual(call.owner, call.name, call.desc)) {
            return false;
        }
        if (!literal(flow.top(call, 1), "getName")) {
            return false;
        }
        SourceValue type = flow.top(call, 2);
        if (type == null || type.insns.size() != 1) {
            return false;
        }
        AbstractInsnNode source = type.insns.iterator().next();
        boolean member = isMemberClassSource(source, flow)
                || (source instanceof FieldInsnNode field && field.getOpcode() == Opcodes.GETSTATIC
                        && field.owner.equals(owner) && memberClassFields.contains(field.name));
        SourceValue signature = flow.top(call, 0);
        if (!member || signature == null || signature.insns.size() != 1) {
            return false;
        }
        return signature.insns.iterator().next() instanceof MethodInsnNode factory
                && factory.owner.equals("java/lang/invoke/MethodType") && factory.name.equals("methodType")
                && factory.desc.equals("(Ljava/lang/Class;)Ljava/lang/invoke/MethodType;")
                && literal(flow.top(factory, 0), Type.getType(String.class));
    }

    private static boolean isMemberClassSource(AbstractInsnNode source, Flow flow) {
        if (source instanceof LdcInsnNode ldc && ldc.cst instanceof Type t && memberClass(t.getClassName())) {
            return true;
        }
        if (source instanceof MethodInsnNode lookup && lookup.owner.equals("java/lang/Class") && lookup.name.equals("forName")) {
            int args = Type.getArgumentTypes(lookup.desc).length;
            SourceValue name = flow.top(lookup, args - 1);
            return name != null && name.insns.size() == 1 && name.insns.iterator().next() instanceof LdcInsnNode ldc
                    && ldc.cst instanceof String text && memberClass(text);
        }
        return false;
    }

    private static boolean handleInvokeDescriptor(String descriptor) {
        int returnStart = singleObjectArgReturnStart(descriptor);
        if (returnStart < 0) {
            return false;
        }
        int len = descriptor.length() - returnStart;
        return (len == "Ljava/lang/String;".length() && descriptor.regionMatches(returnStart, "Ljava/lang/String;", 0, len))
                || (len == "Ljava/lang/Object;".length() && descriptor.regionMatches(returnStart, "Ljava/lang/Object;", 0, len));
    }

    private static boolean nameDescriptor(String descriptor) {
        int returnStart = singleObjectArgReturnStart(descriptor);
        if (returnStart < 0) {
            return false;
        }
        int len = descriptor.length() - returnStart;
        return len == "Ljava/lang/String;".length() && descriptor.regionMatches(returnStart, "Ljava/lang/String;", 0, len);
    }

    private static int singleObjectArgReturnStart(String descriptor) {
        if (!descriptor.startsWith("(L")) {
            return -1;
        }
        int semi = descriptor.indexOf(';', 2);
        if (semi <= 2 || semi + 1 >= descriptor.length() || descriptor.charAt(semi + 1) != ')') {
            return -1;
        }
        return semi + 2;
    }

    private static boolean memberClass(String name) {
        return name.equals("java.lang.reflect.Method") || name.equals("java.lang.reflect.Field") || name.equals("java.lang.reflect.Member");
    }

    private static boolean literal(@Nullable SourceValue value, Object expected) {
        return value != null && value.insns.size() == 1 && value.insns.iterator().next() instanceof LdcInsnNode ldc && expected.equals(ldc.cst);
    }

    private static boolean parameter(@Nullable SourceValue value, int index) {
        return value != null && value.insns.size() == 1 && value.insns.iterator().next() instanceof VarInsnNode var
                && var.getOpcode() == Opcodes.ALOAD && var.var == index;
    }

    private static final class Flow {

        private final Map<AbstractInsnNode, @Nullable Frame<SourceValue>> frames = new IdentityHashMap<>();

        Flow(String owner, MethodNode method) throws AnalyzerException {
            Frame<SourceValue>[] analyzed = new Analyzer<>(new Sources()).analyze(owner, method);
            for (int i = 0; i < analyzed.length; i++) {
                frames.put(method.instructions.get(i), analyzed[i]);
            }
        }

        @Nullable
        SourceValue top(AbstractInsnNode instruction, int depth) {
            Frame<SourceValue> frame = frames.get(instruction);
            return frame == null || frame.getStackSize() <= depth ? null : frame.getStack(frame.getStackSize() - 1 - depth);
        }

    }

    private static final class Sources extends SourceInterpreter {

        Sources() {
            super(Opcodes.ASM9);
        }

        @Override
        public SourceValue newParameterValue(boolean instance, int local, Type type) {
            return new SourceValue(type.getSize(), new VarInsnNode(Opcodes.ALOAD, local));
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode instruction, SourceValue value) {
            return value;
        }

        @Override
        public SourceValue unaryOperation(AbstractInsnNode instruction, SourceValue value) {
            return instruction.getOpcode() == Opcodes.CHECKCAST ? value : super.unaryOperation(instruction, value);
        }

    }

}
