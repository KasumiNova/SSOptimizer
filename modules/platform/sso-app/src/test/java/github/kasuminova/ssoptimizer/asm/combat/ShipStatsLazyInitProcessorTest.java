package github.kasuminova.ssoptimizer.asm.combat;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.util.DynamicStats;
import github.kasuminova.ssoptimizer.testing.ClassInstances;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.util.CheckClassAdapter;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShipStatsLazyInitProcessorTest {

    private static final String MUTABLE_STAT_INTERNAL = "com/fs/starfarer/api/combat/MutableStat";
    private static final String MUTABLE_STAT_DESC = "L" + MUTABLE_STAT_INTERNAL + ";";
    private static final String STAT_BONUS_INTERNAL = "com/fs/starfarer/api/combat/StatBonus";
    private static final String STAT_BONUS_DESC = "L" + STAT_BONUS_INTERNAL + ";";
    private static final String DYNAMIC_STATS_INTERNAL = "com/fs/starfarer/util/DynamicStats";
    private static final String DYNAMIC_STATS_DESC = "L" + DYNAMIC_STATS_INTERNAL + ";";

    private static final String PROBE_OWNER = Type.getInternalName(StaticValueSource.class);
    private static final String SETTINGS_API_INTERNAL = Type.getInternalName(SettingsSource.class);
    private static final String SETTINGS_API_DESC = "L" + SETTINGS_API_INTERNAL + ";";

    private static final List<String> EXPECTED_LAZY_FIELDS = List.of(
            "zeroStat",
            "oneStat",
            "literalStat",
            "staticCallStat",
            "settingsCallStat",
            "bonus",
            "dynamic",
            "aliasStat"
    );

    private static final List<String> EXPECTED_EAGER_FIELDS = List.of(
            "paramStat",
            "reassignedStat",
            "doublePutStat",
            "directReadStat",
            "mismatchedCtorStat"
    );

    @BeforeEach
    void resetProbes() {
        StaticValueSource.reset();
    }

    @Test
    void syntheticTargetTransformsLazyFieldsAndExecutesSafely() {
        final String targetName = "github/kasuminova/ssoptimizer/asm/combat/SyntheticShipStatsFixture";
        final byte[] original = buildSyntheticTarget(targetName, false);
        assertBytecodeValid(original);

        final byte[] woven = new ShipStatsLazyInitProcessor(targetName).process(original);
        assertNotNull(woven, "合成目标类必须命中可延迟字段并完成改写");
        assertBytecodeValid(woven);

        verifyTransformedStructure(woven, EXPECTED_LAZY_FIELDS, EXPECTED_EAGER_FIELDS);

        final SyntheticStatsFactory factory = loadSyntheticFactory(targetName, woven);
        final SyntheticStatsView first = factory.createPrimary(42.5F);

        assertEquals(0, StaticValueSource.staticCalls(), "构造期不得提前执行静态参数读取");
        assertEquals(0, StaticValueSource.settingsCalls(), "构造期不得提前执行设置项参数读取");
        assertEquals(allBitsMask(EXPECTED_LAZY_FIELDS.size()), first.rawLazyNullMask(),
                "构造完成后全部懒加载字段在内存中必须保持 null");
        assertEquals(0, first.rawEagerNullMask(), "非懒加载字段必须在构造期立即初始化");
        assertEquals(42.5F, first.getParamStat().getBaseValue(), 1e-6F);
        assertEquals(3.5F, first.readDirectValue(), 1e-6F);

        assertSame(first, first.invokeReadResolve(), "readResolve 必须返回当前实例");
        assertEquals(allBitsMask(EXPECTED_LAZY_FIELDS.size()), first.rawLazyNullMask(),
                "readResolve 不得补齐已改为懒加载的字段");
        assertEquals(0, StaticValueSource.staticCalls());

        final MutableStat zero = first.getZeroStat();
        assertNotNull(zero);
        assertEquals(0.0F, zero.getBaseValue(), 1e-6F);
        assertSame(zero, first.getZeroStat());

        final MutableStat one = first.getOneStat();
        assertEquals(1.0F, one.getBaseValue(), 1e-6F);
        assertSame(one, first.getOneStat());

        final MutableStat literal = first.getLiteralStat();
        assertEquals(0.35F, literal.getBaseValue(), 1e-6F);

        final MutableStat staticStat = first.getStaticCallStat();
        assertEquals(0.25F, staticStat.getBaseValue(), 1e-6F);
        assertEquals(1, StaticValueSource.staticCalls());
        assertSame(staticStat, first.getStaticCallStat());
        assertEquals(1, StaticValueSource.staticCalls(), "重复调用 getter 不得重复执行初始化表达式");

        final MutableStat settingsStat = first.getSettingsCallStat();
        assertEquals(50.0F, settingsStat.getBaseValue(), 1e-6F);
        assertEquals(1, StaticValueSource.settingsCalls());
        assertSame(settingsStat, first.getSettingsCallStat());
        assertEquals(1, StaticValueSource.settingsCalls());

        final StatBonus bonus = first.getBonus();
        assertNotNull(bonus);
        assertSame(bonus, first.getBonus());

        final DynamicStats dynamic = first.getDynamic();
        assertNotNull(dynamic);
        assertSame(dynamic, first.getDynamic());

        final MutableStat aliasSecondary = first.getAliasSecondary();
        assertNotNull(aliasSecondary);
        assertEquals(1.0F, aliasSecondary.getBaseValue(), 1e-6F);
        assertSame(aliasSecondary, first.getAliasPrimary(), "共享同一字段的别名 getter 必须返回同一实例");
        assertEquals(0, first.rawLazyNullMask());

        StaticValueSource.reset();
        final SyntheticStatsView second = factory.createSecondary(7, 19.0F);
        assertEquals(allBitsMask(EXPECTED_LAZY_FIELDS.size()), second.rawLazyNullMask(),
                "第二构造器同样不得提前分配懒加载字段");
        assertEquals(19.0F, second.getParamStat().getBaseValue(), 1e-6F);
        assertEquals(1.0F, second.getMismatchedCtorStat().getBaseValue(), 1e-6F);

        final Object replaced = second.invokeWriteReplace();
        assertSame(second, replaced, "生成的 writeReplace 必须返回 this");
        assertEquals(0, second.rawLazyNullMask(), "writeReplace 必须补齐全部懒加载字段");
        assertEquals(1, StaticValueSource.staticCalls());
        assertEquals(1, StaticValueSource.settingsCalls());
    }

    @Test
    void concurrentFirstAccessReturnsSingleInstance() throws Exception {
        final String targetName = "github/kasuminova/ssoptimizer/asm/combat/ConcurrentShipStatsFixture";
        final byte[] woven = new ShipStatsLazyInitProcessor(targetName)
                .process(buildSyntheticTarget(targetName, false));
        assertNotNull(woven);
        assertBytecodeValid(woven);

        final SyntheticStatsFactory factory = loadSyntheticFactory(targetName, woven);
        final int threads = 8;
        final ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            for (int round = 0; round < 16; round++) {
                StaticValueSource.reset();
                final SyntheticStatsView target = factory.createPrimary(10.0F);

                final CountDownLatch staticReady = new CountDownLatch(threads);
                final CountDownLatch staticStart = new CountDownLatch(1);
                final List<Future<MutableStat>> staticFutures = new ArrayList<>(threads);
                for (int i = 0; i < threads; i++) {
                    staticFutures.add(pool.submit(() -> {
                        staticReady.countDown();
                        staticStart.await();
                        return target.getStaticCallStat();
                    }));
                }
                staticReady.await();
                staticStart.countDown();

                MutableStat canonicalStatic = null;
                for (final Future<MutableStat> future : staticFutures) {
                    final MutableStat observed = future.get();
                    assertNotNull(observed);
                    if (canonicalStatic == null) {
                        canonicalStatic = observed;
                    } else {
                        assertSame(canonicalStatic, observed, "并发首次读取必须返回完全相同的单一实例");
                    }
                }
                assertEquals(1, StaticValueSource.staticCalls(), "并发首次初始化只允许构造一次");

                final CountDownLatch aliasReady = new CountDownLatch(threads);
                final CountDownLatch aliasStart = new CountDownLatch(1);
                final List<Future<MutableStat>> aliasFutures = new ArrayList<>(threads);
                for (int i = 0; i < threads; i++) {
                    final boolean usePrimaryAlias = (i & 1) == 0;
                    aliasFutures.add(pool.submit(() -> {
                        aliasReady.countDown();
                        aliasStart.await();
                        return usePrimaryAlias ? target.getAliasPrimary() : target.getAliasSecondary();
                    }));
                }
                aliasReady.await();
                aliasStart.countDown();

                MutableStat canonicalAlias = null;
                for (final Future<MutableStat> future : aliasFutures) {
                    final MutableStat observed = future.get();
                    assertNotNull(observed);
                    if (canonicalAlias == null) {
                        canonicalAlias = observed;
                    } else {
                        assertSame(canonicalAlias, observed, "并发首次调用别名双 getter 必须返回同一实例");
                    }
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void existingWriteReplacePopulatesBeforeReturn() {
        final String targetName = "github/kasuminova/ssoptimizer/asm/combat/CustomWriteReplaceFixture";
        final byte[] woven = new ShipStatsLazyInitProcessor(targetName)
                .process(buildSyntheticTarget(targetName, true));
        assertNotNull(woven);
        assertBytecodeValid(woven);

        final SyntheticStatsFactory factory = loadSyntheticFactory(targetName, woven);
        final SyntheticStatsView instance = factory.createPrimary(5.0F);
        assertEquals(allBitsMask(EXPECTED_LAZY_FIELDS.size()), instance.rawLazyNullMask());

        final Object marker = instance.invokeWriteReplace();
        assertEquals("CUSTOM_MARKER", marker, "已有 writeReplace 的返回值必须保持不变");
        assertEquals(0, instance.rawLazyNullMask(), "已有 writeReplace 返回前必须补齐全部懒加载字段");
    }

    @Test
    void ignoresNonTargetClass() {
        final byte[] other = buildSyntheticTarget("github/kasuminova/ssoptimizer/asm/combat/OtherClass", false);
        assertNull(new ShipStatsLazyInitProcessor().process(other));
    }

    @Test
    void realShipStatsTransformsCleanlyAndPassesVerification() throws IOException {
        final byte[] original = readClassBytesOrNull(ShipStatsLazyInitProcessor.DEFAULT_TARGET_CLASS);
        Assumptions.assumeTrue(original != null, "classpath 缺少真实 ShipStats.class，跳过真实字节码验证");

        final byte[] woven = new ShipStatsLazyInitProcessor().process(original);
        assertNotNull(woven, "真实 ShipStats.class 必须成功执行延迟初始化变换");
        assertBytecodeValid(woven);

        final ClassNode node = readClassNode(woven);
        final Map<String, FieldNode> fieldsByName = new HashMap<>();
        int volatileStatFields = 0;
        for (final FieldNode field : node.fields) {
            fieldsByName.put(field.name, field);
            if ((field.access & Opcodes.ACC_VOLATILE) != 0
                    && (MUTABLE_STAT_DESC.equals(field.desc)
                    || STAT_BONUS_DESC.equals(field.desc)
                    || DYNAMIC_STATS_DESC.equals(field.desc))) {
                volatileStatFields++;
            }
        }

        assertTrue(volatileStatFields >= 100,
                "真实 ShipStats 应识别大量可延迟初始化统计字段，实际识别: " + volatileStatFields);

        // 依赖 spec 或在非构造器中二次写入的字段必须保持立即初始化
        for (final String eager : List.of(
                "maxSpeed", "fluxCapacity", "suppliesPerMonth",
                "sensorProfile", "sensorStrength", "numFighterBays")) {
            final FieldNode field = fieldsByName.get(eager);
            if (field != null) {
                assertEquals(0, field.access & Opcodes.ACC_VOLATILE,
                        "依赖 spec 的字段不得被改为懒加载: " + eager);
            }
        }

        // 纯默认构造或纯静态设置读取字段必须改为懒加载
        for (final String lazy : List.of(
                "dynamic", "timeMult", "zeroFluxSpeedBoost",
                "minArmorFraction", "fluxDamageTakenMult", "hullRepairRatePercentPerSecond")) {
            final FieldNode field = fieldsByName.get(lazy);
            if (field != null) {
                assertTrue((field.access & Opcodes.ACC_VOLATILE) != 0,
                        "纯常量/静态构造字段必须被改为 volatile 懒加载: " + lazy);
            }
        }

        final MethodNode writeReplace = findMethod(node, "writeReplace", "()Ljava/lang/Object;");
        assertNotNull(writeReplace, "变换后的真实 ShipStats 必须具备 writeReplace 序列化补齐钩子");

        int populateCalls = 0;
        for (final AbstractInsnNode insn : writeReplace.instructions) {
            if ((insn.getOpcode() == Opcodes.INVOKEVIRTUAL || insn.getOpcode() == Opcodes.INVOKESPECIAL)
                    && insn instanceof MethodInsnNode mi
                    && node.name.equals(mi.owner)) {
                populateCalls++;
            }
        }
        assertEquals(volatileStatFields, populateCalls,
                "writeReplace 必须按每个懒加载字段各触发一次代表 getter");

        final Set<String> lazyNames = new HashSet<>();
        for (final FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_VOLATILE) != 0
                    && (MUTABLE_STAT_DESC.equals(field.desc)
                    || STAT_BONUS_DESC.equals(field.desc)
                    || DYNAMIC_STATS_DESC.equals(field.desc))) {
                lazyNames.add(field.name);
            }
        }
        final MethodNode readResolve = findMethod(node, "readResolve", "()Ljava/lang/Object;");
        assertNotNull(readResolve);
        for (final AbstractInsnNode insn : readResolve.instructions) {
            if (insn.getOpcode() == Opcodes.PUTFIELD && insn instanceof FieldInsnNode fi
                    && node.name.equals(fi.owner)) {
                assertFalse(lazyNames.contains(fi.name),
                        "真实 ShipStats.readResolve 中不得残留懒加载字段补全 PUTFIELD: " + fi.name);
            }
        }
    }

    private static void verifyTransformedStructure(final byte[] woven,
                                                   final List<String> expectedLazy,
                                                   final List<String> expectedEager) {
        final ClassNode node = readClassNode(woven);
        final Map<String, FieldNode> fields = new HashMap<>();
        for (final FieldNode f : node.fields) {
            fields.put(f.name, f);
        }

        final Set<String> lazySet = new HashSet<>(expectedLazy);
        for (final String name : expectedLazy) {
            final FieldNode f = fields.get(name);
            assertNotNull(f);
            assertTrue((f.access & Opcodes.ACC_VOLATILE) != 0, "懒加载字段必须带 ACC_VOLATILE: " + name);
        }
        for (final String name : expectedEager) {
            final FieldNode f = fields.get(name);
            assertNotNull(f);
            assertEquals(0, f.access & Opcodes.ACC_VOLATILE, "非懒加载字段不得带 ACC_VOLATILE: " + name);
        }

        for (final MethodNode method : node.methods) {
            if ("<init>".equals(method.name)) {
                for (final AbstractInsnNode insn : method.instructions) {
                    if (insn.getOpcode() == Opcodes.PUTFIELD && insn instanceof FieldInsnNode fi) {
                        assertFalse(lazySet.contains(fi.name),
                                "构造器中不得残留懒加载字段的 PUTFIELD: " + fi.name);
                    }
                }
            } else if ("readResolve".equals(method.name)) {
                boolean hasParamPut = false;
                for (final AbstractInsnNode insn : method.instructions) {
                    if (insn.getOpcode() == Opcodes.PUTFIELD && insn instanceof FieldInsnNode fi) {
                        assertFalse(lazySet.contains(fi.name),
                                "readResolve 中不得残留懒加载字段的补全 PUTFIELD: " + fi.name);
                        if ("paramStat".equals(fi.name)) {
                            hasParamPut = true;
                        }
                    }
                }
                assertTrue(hasParamPut, "readResolve 中非懒字段的补全逻辑必须保留");
            }
        }

        assertNotNull(findMethod(node, "writeReplace", "()Ljava/lang/Object;"),
                "必须存在 writeReplace 方法");
    }

    private static byte[] buildSyntheticTarget(final String internalName, final boolean includeExistingWriteReplace) {
        final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, internalName, null, "java/lang/Object",
                new String[]{Type.getInternalName(SyntheticStatsView.class)});

        cw.visitField(Opcodes.ACC_PRIVATE, "zeroStat", MUTABLE_STAT_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "oneStat", MUTABLE_STAT_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "literalStat", MUTABLE_STAT_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "staticCallStat", MUTABLE_STAT_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "settingsCallStat", MUTABLE_STAT_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "bonus", STAT_BONUS_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "dynamic", DYNAMIC_STATS_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "aliasStat", MUTABLE_STAT_DESC, null, null).visitEnd();

        cw.visitField(Opcodes.ACC_PRIVATE, "paramStat", MUTABLE_STAT_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "reassignedStat", MUTABLE_STAT_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "doublePutStat", MUTABLE_STAT_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "directReadStat", MUTABLE_STAT_DESC, null, null).visitEnd();
        cw.visitField(Opcodes.ACC_PRIVATE, "mismatchedCtorStat", MUTABLE_STAT_DESC, null, null).visitEnd();

        // 构造器 1: (F)V
        emitSyntheticCtor(cw, internalName, "(F)V", 1, false);
        // 构造器 2: (IF)V
        emitSyntheticCtor(cw, internalName, "(IF)V", 2, true);

        // initExtra: 非构造器写入 reassignedStat，迫使其退出懒加载候选
        final MethodVisitor initExtra = cw.visitMethod(Opcodes.ACC_PRIVATE, "initExtra", "()V", null, null);
        initExtra.visitCode();
        emitNewMutableStatConst(initExtra, internalName, "reassignedStat", Opcodes.FCONST_1);
        initExtra.visitInsn(Opcodes.RETURN);
        initExtra.visitMaxs(0, 0);
        initExtra.visitEnd();

        // readDirectValue: 非简单 getter 直接读取 directReadStat
        final MethodVisitor readDirect = cw.visitMethod(Opcodes.ACC_PUBLIC, "readDirectValue", "()F", null, null);
        readDirect.visitCode();
        readDirect.visitVarInsn(Opcodes.ALOAD, 0);
        readDirect.visitFieldInsn(Opcodes.GETFIELD, internalName, "directReadStat", MUTABLE_STAT_DESC);
        readDirect.visitMethodInsn(Opcodes.INVOKEVIRTUAL, MUTABLE_STAT_INTERNAL, "getBaseValue", "()F", false);
        readDirect.visitInsn(Opcodes.FRETURN);
        readDirect.visitMaxs(0, 0);
        readDirect.visitEnd();

        // readResolve: 混合包含懒字段空补全段与非懒字段空补全段
        final MethodVisitor readResolve = cw.visitMethod(
                Opcodes.ACC_PROTECTED, "readResolve", "()Ljava/lang/Object;", null, null);
        readResolve.visitCode();
        emitNullGuardMutableStatConst(readResolve, internalName, "zeroStat", Opcodes.FCONST_0);
        emitNullGuardNoArg(readResolve, internalName, "dynamic", DYNAMIC_STATS_INTERNAL, DYNAMIC_STATS_DESC);
        emitNullGuardStaticCall(readResolve, internalName, "staticCallStat");
        emitNullGuardMutableStatLdc(readResolve, internalName, "paramStat", 9.0F);
        readResolve.visitVarInsn(Opcodes.ALOAD, 0);
        readResolve.visitInsn(Opcodes.ARETURN);
        readResolve.visitMaxs(0, 0);
        readResolve.visitEnd();

        final MethodVisitor invokeReadResolve = cw.visitMethod(
                Opcodes.ACC_PUBLIC, "invokeReadResolve", "()Ljava/lang/Object;", null, null);
        invokeReadResolve.visitCode();
        invokeReadResolve.visitVarInsn(Opcodes.ALOAD, 0);
        invokeReadResolve.visitMethodInsn(Opcodes.INVOKEVIRTUAL, internalName, "readResolve", "()Ljava/lang/Object;", false);
        invokeReadResolve.visitInsn(Opcodes.ARETURN);
        invokeReadResolve.visitMaxs(0, 0);
        invokeReadResolve.visitEnd();

        if (includeExistingWriteReplace) {
            final MethodVisitor wr = cw.visitMethod(
                    Opcodes.ACC_PROTECTED, "writeReplace", "()Ljava/lang/Object;", null, null);
            wr.visitCode();
            wr.visitLdcInsn("CUSTOM_MARKER");
            wr.visitInsn(Opcodes.ARETURN);
            wr.visitMaxs(0, 0);
            wr.visitEnd();
        }

        emitSimpleGetter(cw, internalName, "getZeroStat", "zeroStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getOneStat", "oneStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getLiteralStat", "literalStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getStaticCallStat", "staticCallStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getSettingsCallStat", "settingsCallStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getBonus", "bonus", STAT_BONUS_DESC);
        emitSimpleGetter(cw, internalName, "getDynamic", "dynamic", DYNAMIC_STATS_DESC);
        emitSimpleGetter(cw, internalName, "getAliasPrimary", "aliasStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getAliasSecondary", "aliasStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getParamStat", "paramStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getReassignedStat", "reassignedStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getDoublePutStat", "doublePutStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getDirectReadStat", "directReadStat", MUTABLE_STAT_DESC);
        emitSimpleGetter(cw, internalName, "getMismatchedCtorStat", "mismatchedCtorStat", MUTABLE_STAT_DESC);

        // 占位实现，在变换校验后由测试探针覆盖，避免在分析阶段引入对懒字段的直接 GETFIELD
        emitStubIntMethod(cw, "rawLazyNullMask");
        emitStubIntMethod(cw, "rawEagerNullMask");
        emitStubObjectMethod(cw, "invokeWriteReplace");

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static void emitSyntheticCtor(final ClassWriter cw,
                                          final String owner,
                                          final String desc,
                                          final int paramSlot,
                                          final boolean secondCtor) {
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", desc, null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);

        emitNewMutableStatConst(mv, owner, "zeroStat", Opcodes.FCONST_0);
        emitNewMutableStatConst(mv, owner, "oneStat", Opcodes.FCONST_1);
        emitNewMutableStatLdc(mv, owner, "literalStat", 0.35F);
        emitNewMutableStatStaticCall(mv, owner, "staticCallStat");
        emitNewMutableStatSettingsCall(mv, owner, "settingsCallStat");
        emitNewNoArg(mv, owner, "bonus", STAT_BONUS_INTERNAL, STAT_BONUS_DESC);
        emitNewNoArg(mv, owner, "dynamic", DYNAMIC_STATS_INTERNAL, DYNAMIC_STATS_DESC);
        emitNewMutableStatConst(mv, owner, "aliasStat", Opcodes.FCONST_1);

        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitTypeInsn(Opcodes.NEW, MUTABLE_STAT_INTERNAL);
        mv.visitInsn(Opcodes.DUP);
        mv.visitVarInsn(Opcodes.FLOAD, paramSlot);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, MUTABLE_STAT_INTERNAL, "<init>", "(F)V", false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, "paramStat", MUTABLE_STAT_DESC);

        emitNewMutableStatConst(mv, owner, "reassignedStat", Opcodes.FCONST_0);
        emitNewMutableStatConst(mv, owner, "doublePutStat", Opcodes.FCONST_0);
        if (secondCtor) {
            emitNewMutableStatConst(mv, owner, "doublePutStat", Opcodes.FCONST_1);
        }
        emitNewMutableStatLdc(mv, owner, "directReadStat", 3.5F);
        emitNewMutableStatConst(mv, owner, "mismatchedCtorStat", secondCtor ? Opcodes.FCONST_1 : Opcodes.FCONST_0);

        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitNewMutableStatConst(final MethodVisitor mv,
                                                final String owner,
                                                final String fieldName,
                                                final int floatConstOpcode) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitTypeInsn(Opcodes.NEW, MUTABLE_STAT_INTERNAL);
        mv.visitInsn(Opcodes.DUP);
        mv.visitInsn(floatConstOpcode);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, MUTABLE_STAT_INTERNAL, "<init>", "(F)V", false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, fieldName, MUTABLE_STAT_DESC);
    }

    private static void emitNewMutableStatLdc(final MethodVisitor mv,
                                              final String owner,
                                              final String fieldName,
                                              final float value) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitTypeInsn(Opcodes.NEW, MUTABLE_STAT_INTERNAL);
        mv.visitInsn(Opcodes.DUP);
        mv.visitLdcInsn(value);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, MUTABLE_STAT_INTERNAL, "<init>", "(F)V", false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, fieldName, MUTABLE_STAT_DESC);
    }

    private static void emitNewMutableStatStaticCall(final MethodVisitor mv,
                                                     final String owner,
                                                     final String fieldName) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitTypeInsn(Opcodes.NEW, MUTABLE_STAT_INTERNAL);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, PROBE_OWNER, "nextStaticFloat", "()F", false);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, MUTABLE_STAT_INTERNAL, "<init>", "(F)V", false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, fieldName, MUTABLE_STAT_DESC);
    }

    private static void emitNewMutableStatSettingsCall(final MethodVisitor mv,
                                                       final String owner,
                                                       final String fieldName) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitTypeInsn(Opcodes.NEW, MUTABLE_STAT_INTERNAL);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, PROBE_OWNER, "settings", "()" + SETTINGS_API_DESC, false);
        mv.visitLdcInsn("zeroFluxEngineBoost");
        mv.visitMethodInsn(Opcodes.INVOKEINTERFACE, SETTINGS_API_INTERNAL, "getFloat", "(Ljava/lang/String;)F", true);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, MUTABLE_STAT_INTERNAL, "<init>", "(F)V", false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, fieldName, MUTABLE_STAT_DESC);
    }

    private static void emitNewNoArg(final MethodVisitor mv,
                                     final String owner,
                                     final String fieldName,
                                     final String typeInternal,
                                     final String fieldDesc) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitTypeInsn(Opcodes.NEW, typeInternal);
        mv.visitInsn(Opcodes.DUP);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, typeInternal, "<init>", "()V", false);
        mv.visitFieldInsn(Opcodes.PUTFIELD, owner, fieldName, fieldDesc);
    }

    private static void emitNullGuardMutableStatConst(final MethodVisitor mv,
                                                      final String owner,
                                                      final String fieldName,
                                                      final int floatConstOpcode) {
        final Label skip = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, fieldName, MUTABLE_STAT_DESC);
        mv.visitJumpInsn(Opcodes.IFNONNULL, skip);
        emitNewMutableStatConst(mv, owner, fieldName, floatConstOpcode);
        mv.visitLabel(skip);
    }

    private static void emitNullGuardMutableStatLdc(final MethodVisitor mv,
                                                    final String owner,
                                                    final String fieldName,
                                                    final float value) {
        final Label skip = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, fieldName, MUTABLE_STAT_DESC);
        mv.visitJumpInsn(Opcodes.IFNONNULL, skip);
        emitNewMutableStatLdc(mv, owner, fieldName, value);
        mv.visitLabel(skip);
    }

    private static void emitNullGuardStaticCall(final MethodVisitor mv,
                                                final String owner,
                                                final String fieldName) {
        final Label skip = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, fieldName, MUTABLE_STAT_DESC);
        mv.visitJumpInsn(Opcodes.IFNONNULL, skip);
        emitNewMutableStatStaticCall(mv, owner, fieldName);
        mv.visitLabel(skip);
    }

    private static void emitNullGuardNoArg(final MethodVisitor mv,
                                           final String owner,
                                           final String fieldName,
                                           final String typeInternal,
                                           final String fieldDesc) {
        final Label skip = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, fieldName, fieldDesc);
        mv.visitJumpInsn(Opcodes.IFNONNULL, skip);
        emitNewNoArg(mv, owner, fieldName, typeInternal, fieldDesc);
        mv.visitLabel(skip);
    }

    private static void emitSimpleGetter(final ClassWriter cw,
                                         final String owner,
                                         final String methodName,
                                         final String fieldName,
                                         final String fieldDesc) {
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, methodName, "()" + fieldDesc, null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitFieldInsn(Opcodes.GETFIELD, owner, fieldName, fieldDesc);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStubIntMethod(final ClassWriter cw, final String name) {
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, name, "()I", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitInsn(Opcodes.IRETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static void emitStubObjectMethod(final ClassWriter cw, final String name) {
        final MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, name, "()Ljava/lang/Object;", null, null);
        mv.visitCode();
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    private static SyntheticStatsFactory loadSyntheticFactory(final String targetName, final byte[] wovenTargetBytes) {
        final byte[] instrumented = attachRuntimeInspectionProbes(wovenTargetBytes);
        assertBytecodeValid(instrumented);

        final ByteArrayLoader loader = new ByteArrayLoader(ShipStatsLazyInitProcessorTest.class.getClassLoader());
        loader.define(targetName.replace('/', '.'), instrumented);

        final String factoryInternal = targetName + "$Factory";
        final byte[] factoryBytes = ClassInstances.publishInstanceOnInit(
                buildFactoryBytes(factoryInternal, targetName));
        final Class<?> factoryClass = loader.define(factoryInternal.replace('/', '.'), factoryBytes);
        return ClassInstances.instantiate(SyntheticStatsFactory.class, factoryClass);
    }

    // 仅在变换校验通过后的副本上附加只读字段空值掩码与 writeReplace 转发方法，以便零反射读取内存状态
    private static byte[] attachRuntimeInspectionProbes(final byte[] wovenBytes) {
        final ClassNode node = readClassNode(wovenBytes);
        final Map<String, String> fieldDescs = new HashMap<>();
        for (final FieldNode f : node.fields) {
            fieldDescs.put(f.name, f.desc);
        }

        replaceNullMaskMethod(node, "rawLazyNullMask", EXPECTED_LAZY_FIELDS, fieldDescs);
        replaceNullMaskMethod(node, "rawEagerNullMask", EXPECTED_EAGER_FIELDS, fieldDescs);

        final MethodNode invokeWr = findMethod(node, "invokeWriteReplace", "()Ljava/lang/Object;");
        assertNotNull(invokeWr);
        invokeWr.instructions.clear();
        invokeWr.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
        invokeWr.instructions.add(new MethodInsnNode(
                Opcodes.INVOKEVIRTUAL, node.name, "writeReplace", "()Ljava/lang/Object;", false));
        invokeWr.instructions.add(new InsnNode(Opcodes.ARETURN));
        invokeWr.maxStack = 0;
        invokeWr.maxLocals = 0;

        final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        node.accept(cw);
        return cw.toByteArray();
    }

    private static void replaceNullMaskMethod(final ClassNode node,
                                              final String methodName,
                                              final List<String> fields,
                                              final Map<String, String> fieldDescs) {
        final MethodNode method = findMethod(node, methodName, "()I");
        assertNotNull(method);
        method.instructions.clear();
        method.instructions.add(new InsnNode(Opcodes.ICONST_0));
        method.instructions.add(new VarInsnNode(Opcodes.ISTORE, 1));
        for (int i = 0; i < fields.size(); i++) {
            final String name = fields.get(i);
            final LabelNode nonNull = new LabelNode();
            method.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
            method.instructions.add(new FieldInsnNode(Opcodes.GETFIELD, node.name, name, fieldDescs.get(name)));
            method.instructions.add(new JumpInsnNode(Opcodes.IFNONNULL, nonNull));
            method.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
            method.instructions.add(new IntInsnNode(Opcodes.SIPUSH, 1 << i));
            method.instructions.add(new InsnNode(Opcodes.IOR));
            method.instructions.add(new VarInsnNode(Opcodes.ISTORE, 1));
            method.instructions.add(nonNull);
        }
        method.instructions.add(new VarInsnNode(Opcodes.ILOAD, 1));
        method.instructions.add(new InsnNode(Opcodes.IRETURN));
        method.maxStack = 0;
        method.maxLocals = 0;
    }

    private static byte[] buildFactoryBytes(final String factoryInternal, final String targetInternal) {
        final String viewDesc = Type.getDescriptor(SyntheticStatsView.class);
        final ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_FINAL, factoryInternal, null, "java/lang/Object",
                new String[]{Type.getInternalName(SyntheticStatsFactory.class)});

        final MethodVisitor ctor = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        ctor.visitCode();
        ctor.visitVarInsn(Opcodes.ALOAD, 0);
        ctor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        ctor.visitInsn(Opcodes.RETURN);
        ctor.visitMaxs(0, 0);
        ctor.visitEnd();

        final MethodVisitor primary = cw.visitMethod(Opcodes.ACC_PUBLIC, "createPrimary", "(F)" + viewDesc, null, null);
        primary.visitCode();
        primary.visitTypeInsn(Opcodes.NEW, targetInternal);
        primary.visitInsn(Opcodes.DUP);
        primary.visitVarInsn(Opcodes.FLOAD, 1);
        primary.visitMethodInsn(Opcodes.INVOKESPECIAL, targetInternal, "<init>", "(F)V", false);
        primary.visitInsn(Opcodes.ARETURN);
        primary.visitMaxs(0, 0);
        primary.visitEnd();

        final MethodVisitor secondary = cw.visitMethod(
                Opcodes.ACC_PUBLIC, "createSecondary", "(IF)" + viewDesc, null, null);
        secondary.visitCode();
        secondary.visitTypeInsn(Opcodes.NEW, targetInternal);
        secondary.visitInsn(Opcodes.DUP);
        secondary.visitVarInsn(Opcodes.ILOAD, 1);
        secondary.visitVarInsn(Opcodes.FLOAD, 2);
        secondary.visitMethodInsn(Opcodes.INVOKESPECIAL, targetInternal, "<init>", "(IF)V", false);
        secondary.visitInsn(Opcodes.ARETURN);
        secondary.visitMaxs(0, 0);
        secondary.visitEnd();

        cw.visitEnd();
        return cw.toByteArray();
    }

    private static int allBitsMask(final int count) {
        return (1 << count) - 1;
    }

    private static void assertBytecodeValid(final byte[] bytes) {
        final StringWriter log = new StringWriter();
        CheckClassAdapter.verify(new ClassReader(bytes), false, new PrintWriter(log));
        assertEquals("", log.toString(), "变换后的字节码未通过 ASM CheckClassAdapter 校验:\n" + log);
    }

    private static ClassNode readClassNode(final byte[] bytes) {
        final ClassNode node = new ClassNode(Opcodes.ASM9);
        new ClassReader(bytes).accept(node, 0);
        return node;
    }

    private static MethodNode findMethod(final ClassNode node, final String name, final String desc) {
        for (final MethodNode m : node.methods) {
            if (name.equals(m.name) && desc.equals(m.desc)) {
                return m;
            }
        }
        return null;
    }

    private static byte[] readClassBytesOrNull(final String slashClassName) throws IOException {
        try (InputStream in = ShipStatsLazyInitProcessorTest.class.getClassLoader()
                .getResourceAsStream(slashClassName + ".class")) {
            return in == null ? null : in.readAllBytes();
        }
    }

    public interface SettingsSource {
        float getFloat(String key);
    }

    public static final class StaticValueSource {
        private static final AtomicInteger STATIC_CALLS = new AtomicInteger();
        private static final AtomicInteger SETTINGS_CALLS = new AtomicInteger();
        private static final SettingsSource SETTINGS = key -> {
            SETTINGS_CALLS.incrementAndGet();
            return "zeroFluxEngineBoost".equals(key) ? 50.0F : 0.0F;
        };

        private StaticValueSource() {
        }

        public static void reset() {
            STATIC_CALLS.set(0);
            SETTINGS_CALLS.set(0);
        }

        public static float nextStaticFloat() {
            STATIC_CALLS.incrementAndGet();
            return 0.25F;
        }

        public static SettingsSource settings() {
            return SETTINGS;
        }

        public static int staticCalls() {
            return STATIC_CALLS.get();
        }

        public static int settingsCalls() {
            return SETTINGS_CALLS.get();
        }
    }

    public interface SyntheticStatsView {
        MutableStat getZeroStat();

        MutableStat getOneStat();

        MutableStat getLiteralStat();

        MutableStat getStaticCallStat();

        MutableStat getSettingsCallStat();

        StatBonus getBonus();

        DynamicStats getDynamic();

        MutableStat getAliasPrimary();

        MutableStat getAliasSecondary();

        MutableStat getParamStat();

        MutableStat getReassignedStat();

        MutableStat getDoublePutStat();

        MutableStat getDirectReadStat();

        MutableStat getMismatchedCtorStat();

        float readDirectValue();

        Object invokeReadResolve();

        Object invokeWriteReplace();

        int rawLazyNullMask();

        int rawEagerNullMask();
    }

    public interface SyntheticStatsFactory {
        SyntheticStatsView createPrimary(float param);

        SyntheticStatsView createSecondary(int dummy, float param);
    }

    private static final class ByteArrayLoader extends ClassLoader {
        ByteArrayLoader(final ClassLoader parent) {
            super(parent);
        }

        Class<?> define(final String name, final byte[] bytes) {
            return defineClass(name, bytes, 0, bytes.length);
        }
    }
}
