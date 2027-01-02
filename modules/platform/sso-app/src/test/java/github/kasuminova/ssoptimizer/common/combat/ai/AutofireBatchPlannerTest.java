package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.api.combat.AutofireAIPlugin;
import com.fs.starfarer.api.combat.MissileAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutofireBatchPlannerTest {

    private record LoadBatch(
            String id,
            int size
    ) implements AutofireBatchRunner.SizedBatch {
    }

    @Test
    void eligibilityFiltersFallbackClassesAndVanillaModeWithoutModHardcoding() {
        final Set<Class<?>> fallbacks = ConcurrentHashMap.newKeySet();
        final Class<?> customClass = LoadBatch.class;

        assertTrue(AutofireBatchRunner.isEligibleClass(AutofireBatchRunner.Mode.ALL, customClass, fallbacks));
        assertFalse(AutofireBatchRunner.isEligibleClass(AutofireBatchRunner.Mode.VANILLA, customClass, fallbacks));
        assertFalse(AutofireBatchRunner.isEligibleClass(AutofireBatchRunner.Mode.OFF, customClass, fallbacks));

        fallbacks.add(customClass);
        assertFalse(AutofireBatchRunner.isEligibleClass(AutofireBatchRunner.Mode.ALL, customClass, fallbacks));
    }

    @Test
    void sortByLoadDescendingPlacesHeaviestShipsFirst() {
        final List<LoadBatch> batches = new ArrayList<>(List.of(
                new LoadBatch("frigate", 2),
                new LoadBatch("capital", 18),
                new LoadBatch("destroyer", 6),
                new LoadBatch("cruiser", 12),
                new LoadBatch("fighter", 1)));

        AutofireBatchRunner.sortByLoadDescending(batches);

        assertEquals(List.of("capital", "cruiser", "destroyer", "frigate", "fighter"),
                batches.stream().map(LoadBatch::id).toList());
    }

    @Test
    void computeFirstPassAmountClampsFastTimeAndSkipsNonPositiveOrNonFinite() {
        assertEquals(0.016f, AutofireBatchRunner.computeFirstPassAmount(0.016f, 1.0f), 1e-6f);
        assertEquals(0.016f, AutofireBatchRunner.computeFirstPassAmount(0.016f, 3.0f), 1e-6f,
                "timeMult > 1 时首轮步长必须封顶为 1.0 倍帧步长");
        assertEquals(0.008f, AutofireBatchRunner.computeFirstPassAmount(0.016f, 0.5f), 1e-6f,
                "timeMult < 1 时首轮步长必须按时间倍率缩放");
        assertEquals(0.0f, AutofireBatchRunner.computeFirstPassAmount(0.016f, 0.0f));
        assertEquals(0.0f, AutofireBatchRunner.computeFirstPassAmount(0.016f, -1.0f));
        assertEquals(0.0f, AutofireBatchRunner.computeFirstPassAmount(0.0f, 1.0f));
        assertEquals(0.0f, AutofireBatchRunner.computeFirstPassAmount(0.016f, Float.NaN));
        assertEquals(0.0f, AutofireBatchRunner.computeFirstPassAmount(Float.POSITIVE_INFINITY, 1.0f));
    }

    @Test
    void decisionSlotConsumesOnceInvalidatingFastTimeFollowUpAndClearsTargetReference() {
        final AutofireBatchRunner.DecisionSlot slot = new AutofireBatchRunner.DecisionSlot();
        final Vector2f externalAim = new Vector2f(10.0f, 20.0f);

        slot.markReady(true, externalAim, null, 7L);
        externalAim.set(999.0f, -999.0f);

        assertTrue(slot.isPendingForEpoch(7L));
        assertFalse(slot.isPendingForEpoch(8L));
        assertTrue(slot.consumeForEpoch(7L));
        assertTrue(slot.isReady());
        assertTrue(slot.fire());
        assertNotNull(slot.aimOrNull());
        assertEquals(10.0f, slot.aimOrNull().x);
        assertEquals(20.0f, slot.aimOrNull().y);
        assertNull(slot.takeTargetShip());
        assertNull(slot.peekTargetShipForTest());

        // 同帧快进切片再次消费必须返回未命中，避免复用首轮过期决策。
        assertFalse(slot.isPendingForEpoch(7L));
        assertFalse(slot.consumeForEpoch(7L));
        assertEquals(0L, slot.decisionEpoch());
        assertEquals(0L, slot.advancedEpoch());

        final Vector2f firstAimRef = slot.aimOrNull();
        slot.markReady(false, new Vector2f(3.0f, 4.0f), null, 8L);
        assertTrue(slot.consumeForEpoch(8L));
        assertSame(firstAimRef, slot.aimOrNull(), "跨帧复写必须复用槽位内嵌 Vector2f");
        assertFalse(slot.fire());
        assertEquals(3.0f, slot.aimOrNull().x);
        assertEquals(4.0f, slot.aimOrNull().y);

        slot.markReady(false, null, null, 9L);
        assertTrue(slot.consumeForEpoch(9L));
        assertNull(slot.aimOrNull(), "aim 为 null 时应返回 null");
    }

    @Test
    void failingPluginOnAdvanceDemotesClassWithoutUpdatingEpochOrBreakingSiblings() {
        final Set<Class<?>> fallbacks = ConcurrentHashMap.newKeySet();
        final Map<AutofireAIPlugin, AutofireBatchRunner.DecisionSlot> slots = new HashMap<>();

        final FailingAdvancePlugin bad1 = new FailingAdvancePlugin();
        final FailingAdvancePlugin bad2 = new FailingAdvancePlugin();
        final HealthyStubPlugin good = new HealthyStubPlugin();

        final AutofireBatchRunner.ShipAutofireBatch batch = new AutofireBatchRunner.ShipAutofireBatch();
        batch.setAmount(0.012f);
        batch.add(bad1);
        batch.add(good);
        batch.add(bad2);

        AutofireBatchRunner.executeBatch(batch, 42L, fallbacks,
                plugin -> slots.computeIfAbsent(plugin, k -> new AutofireBatchRunner.DecisionSlot()));

        assertTrue(fallbacks.contains(FailingAdvancePlugin.class), "advance 异常的类必须自动降级");
        assertFalse(fallbacks.contains(HealthyStubPlugin.class), "同船健康插件不得被牵连降级");
        assertEquals(1, bad1.advanceCalls);
        assertEquals(0, bad2.advanceCalls, "同类后续插件在同批次中立即跳过");
        assertEquals(1, good.advanceCalls);
        assertEquals(0.012f, good.lastAmount, 1e-6f, "工作线程必须传入每船缩放后的步长");
        final AutofireBatchRunner.DecisionSlot bad1Slot = slots.get(bad1);
        assertNotNull(bad1Slot);
        assertFalse(bad1Slot.isPendingForEpoch(42L), "advance 失败不得写入任何本帧标记");
        assertNull(slots.get(bad2), "被跳过插件不分配或更新槽位");
        final AutofireBatchRunner.DecisionSlot goodSlot = slots.get(good);
        assertNotNull(goodSlot);
        assertTrue(goodSlot.isPendingForEpoch(42L));
        assertTrue(goodSlot.consumeForEpoch(42L));
        assertTrue(goodSlot.isReady());
    }

    @Test
    void failingGetterAfterAdvanceMarksAdvancedOnlyToPreventDoubleAdvance() {
        final Set<Class<?>> fallbacks = ConcurrentHashMap.newKeySet();
        final Map<AutofireAIPlugin, AutofireBatchRunner.DecisionSlot> slots = new HashMap<>();

        final FailingGetterAfterAdvancePlugin badGetter = new FailingGetterAfterAdvancePlugin();
        final AutofireBatchRunner.ShipAutofireBatch batch = new AutofireBatchRunner.ShipAutofireBatch();
        batch.setAmount(0.016f);
        batch.add(badGetter);

        AutofireBatchRunner.executeBatch(batch, 55L, fallbacks,
                plugin -> slots.computeIfAbsent(plugin, k -> new AutofireBatchRunner.DecisionSlot()));

        assertTrue(fallbacks.contains(FailingGetterAfterAdvancePlugin.class), "getter 异常的类必须自动降级");
        assertEquals(1, badGetter.advanceCalls, "advance 已在工作线程成功完成一次");

        final AutofireBatchRunner.DecisionSlot slot = slots.get(badGetter);
        assertNotNull(slot);
        assertTrue(slot.isPendingForEpoch(55L), "advance 已成功时必须保留本帧已推进标记");
        assertEquals(0L, slot.decisionEpoch(), "getter 失败不得标记为完整决策就绪");
        assertEquals(55L, slot.advancedEpoch());

        assertTrue(slot.consumeForEpoch(55L));
        assertFalse(slot.isReady(), "消费时应明确指示 ADVANCED_ONLY，由主线程仅补读 getter 而不重复 advance");
        assertFalse(slot.consumeForEpoch(55L), "消费后立即作废，防止同帧快进切片误判");
    }

    private abstract static class StubPlugin implements AutofireAIPlugin {

        int   advanceCalls;
        float lastAmount;

        @Override
        public boolean shouldFire() {
            return true;
        }

        @Override
        public void forceOff() {
        }

        @Override
        public Vector2f getTarget() {
            return new Vector2f(1.0f, 2.0f);
        }

        @Override
        public @Nullable ShipAPI getTargetShip() {
            return null;
        }

        @Override
        public @Nullable WeaponAPI getWeapon() {
            return null;
        }

        @Override
        public @Nullable MissileAPI getTargetMissile() {
            return null;
        }

    }

    private static final class FailingAdvancePlugin extends StubPlugin {

        @Override
        public void advance(final float amount) {
            advanceCalls++;
            lastAmount = amount;
            throw new IllegalStateException("simulated thread-unsafe advance");
        }

    }

    private static final class FailingGetterAfterAdvancePlugin extends StubPlugin {

        @Override
        public void advance(final float amount) {
            advanceCalls++;
            lastAmount = amount;
        }

        @Override
        public Vector2f getTarget() {
            throw new IllegalStateException("simulated thread-unsafe getter");
        }

    }

    private static final class HealthyStubPlugin extends StubPlugin {

        @Override
        public void advance(final float amount) {
            advanceCalls++;
            lastAmount = amount;
        }

    }

}
