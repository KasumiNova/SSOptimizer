package github.kasuminova.ssoptimizer.asm.combat;

import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.MutableStatWithTempMods;
import com.fs.starfarer.api.combat.StatBonus;
import github.kasuminova.ssoptimizer.common.combat.stat.CompactStatMapOwner;
import github.kasuminova.ssoptimizer.common.combat.stat.CompactStatModMap;
import github.kasuminova.ssoptimizer.common.combat.stat.SyncCompactStatModMap;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.util.CheckClassAdapter;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompactStatMapProcessorTest {

    public interface TransformedScenario {
        void execute();
    }

    @Test
    void transformsAllThreeStatClassesWithValidBytecodeAndPreservesMutationAnchors() throws IOException {
        final CompactStatMapProcessor processor = new CompactStatMapProcessor();

        final byte[] msOut = processor.process(readClassBytes(CompactStatMapProcessor.MUTABLE_STAT));
        final byte[] sbOut = processor.process(readClassBytes(CompactStatMapProcessor.STAT_BONUS));
        final byte[] tempOut = processor.process(readClassBytes(CompactStatMapProcessor.MUTABLE_STAT_WITH_TEMP_MODS));
        assertNotNull(msOut);
        assertNotNull(sbOut);
        assertNotNull(tempOut);

        verifyBytecode(msOut, "MutableStat");
        verifyBytecode(sbOut, "StatBonus");
        verifyBytecode(tempOut, "MutableStatWithTempMods");

        final ClassNode msNode = parse(msOut);
        assertTrue(msNode.interfaces.contains("github/kasuminova/ssoptimizer/common/combat/stat/CompactStatMapOwner"));
        assertFieldDesc(msNode, "flatMods", "Lgithub/kasuminova/ssoptimizer/common/combat/stat/CompactStatModMap;", false);
        assertFieldDesc(msNode, "percentMods", "Lgithub/kasuminova/ssoptimizer/common/combat/stat/CompactStatModMap;", false);
        assertFieldDesc(msNode, "multMods", "Lgithub/kasuminova/ssoptimizer/common/combat/stat/CompactStatModMap;", false);

        // 确认 MutableStatMutationMixin 依赖的 15 个 needsRecompute=true 锚点方法完整保留
        final Set<String> dirtyWriters = new HashSet<>();
        for (final MethodNode mn : msNode.methods) {
            for (final AbstractInsnNode insn : mn.instructions) {
                if (insn.getOpcode() == Opcodes.PUTFIELD
                        && insn.getPrevious() != null
                        && insn.getPrevious().getOpcode() == Opcodes.ICONST_1) {
                    final FieldInsnNode fi = (FieldInsnNode) insn;
                    if (CompactStatMapProcessor.MUTABLE_STAT.equals(fi.owner)
                            && "needsRecompute".equals(fi.name)
                            && "Z".equals(fi.desc)) {
                        dirtyWriters.add(mn.name + mn.desc);
                    }
                }
            }
        }
        final List<String> expectedAnchors = List.of(
                "readResolve()Ljava/lang/Object;",
                "applyMods(Lcom/fs/starfarer/api/combat/MutableStat;)V",
                "applyMods(Lcom/fs/starfarer/api/combat/StatBonus;)V",
                "modifyFlat(Ljava/lang/String;FLjava/lang/String;)V",
                "modifyPercent(Ljava/lang/String;FLjava/lang/String;)V",
                "modifyPercentAlways(Ljava/lang/String;FLjava/lang/String;)V",
                "modifyMult(Ljava/lang/String;FLjava/lang/String;)V",
                "modifyMultAlways(Ljava/lang/String;FLjava/lang/String;)V",
                "modifyFlatAlways(Ljava/lang/String;FLjava/lang/String;)V",
                "unmodify()V",
                "unmodify(Ljava/lang/String;)V",
                "unmodifyFlat(Ljava/lang/String;)V",
                "unmodifyPercent(Ljava/lang/String;)V",
                "unmodifyMult(Ljava/lang/String;)V",
                "setBaseValue(F)V"
        );
        for (final String anchor : expectedAnchors) {
            assertTrue(dirtyWriters.contains(anchor), "缺少 needsRecompute 锚点方法: " + anchor);
        }

        final ClassNode sbNode = parse(sbOut);
        assertTrue(sbNode.interfaces.contains("github/kasuminova/ssoptimizer/common/combat/stat/CompactStatMapOwner"));
        assertFieldDesc(sbNode, "flatBonuses", "Lgithub/kasuminova/ssoptimizer/common/combat/stat/SyncCompactStatModMap;", true);
        assertFieldDesc(sbNode, "percentBonuses", "Lgithub/kasuminova/ssoptimizer/common/combat/stat/SyncCompactStatModMap;", true);
        assertFieldDesc(sbNode, "multBonuses", "Lgithub/kasuminova/ssoptimizer/common/combat/stat/SyncCompactStatModMap;", true);
    }

    @Test
    void transformedStatClassesExecuteWithExactVanillaSemanticsAndZeroEmptyAllocations() throws Throwable {
        final CompactStatMapProcessor processor = new CompactStatMapProcessor();
        final byte[] msOut = processor.process(readClassBytes(CompactStatMapProcessor.MUTABLE_STAT));
        final byte[] sbOut = processor.process(readClassBytes(CompactStatMapProcessor.STAT_BONUS));
        final byte[] tempOut = processor.process(readClassBytes(CompactStatMapProcessor.MUTABLE_STAT_WITH_TEMP_MODS));
        final String runnerClassName = StatBehaviorScenario.class.getName();
        final byte[] runnerBytes = readClassBytes(runnerClassName.replace('.', '/'));

        final IsolatedStatClassLoader loader = new IsolatedStatClassLoader(getClass().getClassLoader());
        loader.define("com.fs.starfarer.api.combat.MutableStat", msOut);
        loader.define("com.fs.starfarer.api.combat.StatBonus", sbOut);
        loader.define("com.fs.starfarer.api.combat.MutableStatWithTempMods", tempOut);
        loader.define("com.fs.starfarer.api.combat.MutableStatWithTempMods$TemporaryStatMod",
                readClassBytes("com/fs/starfarer/api/combat/MutableStatWithTempMods$TemporaryStatMod"));
        final Class<?> runnerCls = loader.define(runnerClassName, runnerBytes);

        final TransformedScenario scenario = (TransformedScenario) MethodHandles.publicLookup()
                .findConstructor(runnerCls, MethodType.methodType(void.class))
                .invoke();
        scenario.execute();
    }

    public static final class StatBehaviorScenario implements TransformedScenario {
        public StatBehaviorScenario() {
        }

        @Override
        public void execute() {
            final MutableStat stat = new MutableStat(100.0F);
            final CompactStatMapOwner statOwner = (CompactStatMapOwner) stat;
            stat.modifyFlat("zero", 0.0F);
            stat.modifyPercent("zero", 0.0F);
            stat.modifyMult("one", 1.0F);
            assertNull(stat.getFlatStatMod("missing"));
            assertNull(stat.getPercentStatMod("missing"));
            assertNull(stat.getMultStatMod("missing"));
            assertTrue(stat.getFlatMods().isEmpty());
            assertTrue(stat.isUnmodified());
            assertNull(statOwner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_FLAT, false));
            assertNull(statOwner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_PERCENT, false));
            assertNull(statOwner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_MULT, false));

            stat.modifyFlat("f1", 20.0F, "flat");
            stat.modifyPercent("p1", 50.0F, "pct");
            stat.modifyMult("m1", 2.0F, "mult");
            assertEquals(340.0F, stat.getModifiedValue(), 1e-4F);
            assertEquals(20.0F, stat.getFlatMod(), 1e-4F);
            assertEquals(50.0F, stat.getPercentMod(), 1e-4F);
            assertEquals(2.0F, stat.getMult(), 1e-4F);
            assertEquals(2.0F, stat.computeMultMod(), 1e-4F);

            final MutableStat copy = stat.createCopy();
            assertEquals(340.0F, copy.getModifiedValue(), 1e-4F);
            assertEquals(CompactStatModMap.class, ((CompactStatMapOwner) copy).ssoptimizer$getMapSlot(0, false).getClass());

            final HashMap<String, MutableStat.StatMod> flatView = stat.getFlatMods();
            assertEquals(1, flatView.size());
            flatView.clear();
            assertEquals(300.0F, stat.getModifiedValue(), 1e-4F);

            stat.unmodify();
            assertTrue(stat.isUnmodified());
            assertEquals(100.0F, stat.getModifiedValue(), 1e-4F);
            assertNull(statOwner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_FLAT, false));

            final StatBonus bonusA = new StatBonus();
            final CompactStatMapOwner bonusOwner = (CompactStatMapOwner) bonusA;
            bonusA.modifyFlat("zero", 0.0F);
            bonusA.modifyMult("one", 1.0F);
            assertNull(bonusA.getFlatBonus("missing"));
            assertTrue(bonusA.getFlatBonuses().isEmpty());
            assertNull(bonusOwner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_FLAT, false));

            bonusA.modifyFlat("b1", 10.0F);
            bonusA.modifyPercent("b2", 25.0F);
            bonusA.modifyMult("b3", 1.5F);
            assertEquals(SyncCompactStatModMap.class,
                    bonusOwner.ssoptimizer$getMapSlot(CompactStatMapOwner.SLOT_FLAT, false).getClass());
            assertEquals(90.0F, bonusA.computeEffective(40.0F), 1e-4F);

            final StatBonus bonusB = bonusA.createCopy();
            assertEquals(90.0F, bonusB.computeEffective(40.0F), 1e-4F);
            assertEquals(bonusA, bonusB);

            final MutableStat fromBonus = new MutableStat(40.0F);
            fromBonus.applyMods(bonusA);
            assertEquals(90.0F, fromBonus.getModifiedValue(), 1e-4F);

            bonusA.getMultBonuses().clear();
            assertEquals(60.0F, bonusA.computeEffective(40.0F), 1e-4F);

            final MutableStatWithTempMods temp = new MutableStatWithTempMods(10.0F);
            assertFalse(temp.hasMod("none"));
            temp.removeTemporaryMod("none");
            temp.advance(5.0F);
            temp.addTemporaryModFlat(2.0F, "raid", "raid", -4.0F);
            assertTrue(temp.hasMod("raid"));
            assertEquals(6.0F, temp.getModifiedValue(), 1e-4F);
            temp.advance(3.0F);
            assertFalse(temp.hasMod("raid"));
            assertEquals(10.0F, temp.getModifiedValue(), 1e-4F);
        }
    }

    private static final class IsolatedStatClassLoader extends ClassLoader {
        private final java.util.Map<String, Class<?>> defined = new HashMap<>();

        IsolatedStatClassLoader(final ClassLoader parent) {
            super(parent);
        }

        Class<?> define(final String name, final byte[] bytes) {
            final Class<?> cls = defineClass(name, bytes, 0, bytes.length);
            defined.put(name, cls);
            return cls;
        }

        @Override
        protected Class<?> loadClass(final String name, final boolean resolve) throws ClassNotFoundException {
            final Class<?> local = defined.get(name);
            if (local != null) {
                if (resolve) {
                    resolveClass(local);
                }
                return local;
            }
            return super.loadClass(name, resolve);
        }
    }

    private static byte[] readClassBytes(final String internalName) throws IOException {
        try (InputStream in = CompactStatMapProcessorTest.class.getClassLoader()
                .getResourceAsStream(internalName + ".class")) {
            assertNotNull(in, "测试 classpath 缺少类: " + internalName);
            return in.readAllBytes();
        }
    }

    private static void verifyBytecode(final byte[] bytes, final String label) {
        final StringWriter sw = new StringWriter();
        CheckClassAdapter.verify(new ClassReader(bytes), CompactStatMapProcessorTest.class.getClassLoader(),
                false, new PrintWriter(sw));
        assertEquals("", sw.toString(), label + " 改写后字节码未通过 ASM 校验");
    }

    private static ClassNode parse(final byte[] bytes) {
        final ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        return cn;
    }

    private static void assertFieldDesc(final ClassNode cn, final String name, final String expectedDesc, final boolean expectVolatile) {
        for (final FieldNode fn : cn.fields) {
            if (name.equals(fn.name)) {
                assertEquals(expectedDesc, fn.desc, cn.name + "." + name + " 描述符不符");
                assertEquals(expectVolatile, (fn.access & Opcodes.ACC_VOLATILE) != 0,
                        cn.name + "." + name + " volatile 标志不符");
                return;
            }
        }
        throw new AssertionError("未找到字段 " + cn.name + "." + name);
    }
}
