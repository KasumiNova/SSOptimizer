package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.api.combat.AutofireAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.systems.Weapon;
import com.fs.starfarer.combat.systems.WeaponGroup;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.stride.JobScheduler;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按舰船聚合并行推进自动开火 AI 插件，同舰插件在单任务内按原顺序串行执行，
 * 按 LPT 降序经动态批次执行器派发，并通过直挂武器字段的槽位与武器组 epoch 标记消除并发哈希表开销。
 */
public final class AutofireBatchRunner {

    private static final String VANILLA_PACKAGE_PREFIX = "com.fs.starfarer.";

    private static final Logger LOGGER = Logger.getLogger(AutofireBatchRunner.class);

    enum Mode {
        ALL,
        VANILLA,
        OFF
    }

    private static volatile Mode mode = resolveModeFromConfig(SsoConfig.current());

    private static final ClassValue<Boolean> IS_VANILLA_PLUGIN = new ClassValue<>() {

        @Override
        protected Boolean computeValue(final Class<?> type) {
            return type.getName().startsWith(VANILLA_PACKAGE_PREFIX);
        }

    };

    /**
     * 并行阶段抛出异常的插件类自动降级为主线程串行执行。
     */
    private static final Set<Class<?>> SERIAL_FALLBACK_CLASSES = ConcurrentHashMap.newKeySet();
    private static volatile boolean    hasSerialFallback;

    /**
     * 仅主线程在 collectAndCompute 期间复用的舰船批次池与排序视图。
     */
    private static final ArrayList<ShipAutofireBatch> SHIP_BATCH_POOL = new ArrayList<>();
    private static final ArrayList<ShipAutofireBatch> DISPATCH_ORDER  = new ArrayList<>();

    private static long currentEpoch;

    static {
        SsoConfig.addChangeListener(cfg -> mode = resolveModeFromConfig(cfg));
        LOGGER.debug("[SSOptimizer] Autofire batch 模式: " + mode.name().toLowerCase(Locale.ROOT));
    }

    private AutofireBatchRunner() {
    }

    /**
     * 跨帧复用的单武器决策槽位；经并行屏障发布后，主线程单次消费作废。
     */
    public static final class DecisionSlot {

        private boolean fire;
        private boolean hasAim;

        private final Vector2f aim = new Vector2f();

        private @Nullable Ship targetShip;

        private long    decisionEpoch;
        private long    advancedEpoch;
        private boolean readyOnConsume;

        void markReady(final boolean fire,
                       final @Nullable Vector2f aim,
                       final @Nullable Ship targetShip,
                       final long epoch) {
            this.fire = fire;
            if (aim != null) {
                this.aim.set(aim);
                this.hasAim = true;
            } else {
                this.hasAim = false;
            }
            this.targetShip = targetShip;
            this.advancedEpoch = epoch;
            this.decisionEpoch = epoch;
        }

        void markAdvancedOnly(final long epoch) {
            this.targetShip = null;
            this.advancedEpoch = epoch;
            this.decisionEpoch = 0L;
        }

        boolean isPendingForEpoch(final long epoch) {
            return epoch != 0L && (decisionEpoch == epoch || advancedEpoch == epoch);
        }

        boolean consumeForEpoch(final long epoch) {
            if (epoch == 0L) {
                return false;
            }
            if (decisionEpoch == epoch) {
                decisionEpoch = 0L;
                advancedEpoch = 0L;
                readyOnConsume = true;
                return true;
            }
            if (advancedEpoch == epoch) {
                advancedEpoch = 0L;
                readyOnConsume = false;
                return true;
            }
            return false;
        }

        public boolean isReady() {
            return readyOnConsume;
        }

        public boolean fire() {
            return fire;
        }

        public @Nullable Vector2f aimOrNull() {
            return hasAim ? aim : null;
        }

        /**
         * 取出目标舰船引用并立即清零槽位持有，避免跨帧滞留已销毁敌舰。
         */
        public @Nullable Ship takeTargetShip() {
            final Ship target = targetShip;
            targetShip = null;
            return target;
        }

        @Nullable
        Ship peekTargetShipForTest() {
            return targetShip;
        }

        long decisionEpoch() {
            return decisionEpoch;
        }

        long advancedEpoch() {
            return advancedEpoch;
        }

    }

    /**
     * 作废上一轮缓存的自动开火批次编号，防止串行 fast-time 切片误命中首轮残留决策。
     */
    public static void invalidateCurrentEpoch() {
        currentEpoch++;
    }

    /**
     * 由主线程在舰船 AI 屏障后调用，返回前等待本帧全部舰船自动开火任务完成。
     */
    public static void collectAndCompute(final CombatEngine engine, final float amount) {
        final Mode currentMode = mode;
        final JobScheduler executor = ParallelAiDispatcher.executor();
        if (currentMode == Mode.OFF || executor == null) {
            return;
        }
        final long epoch = ++currentEpoch;
        final Ship playerShip = engine.getPlayerShip();
        int activeBatches = 0;
        DISPATCH_ORDER.clear();

        try {
            final List<ShipAPI> ships = engine.getShips();
            for (int s = 0, sn = ships.size(); s < sn; s++) {
                final ShipAPI shipApi = ships.get(s);
                if (!(shipApi instanceof Ship ship) || ship.isHulk()) {
                    continue;
                }
                final float shipAmount = computeFirstPassAmount(amount,
                        ship.getStats().getTimeMult().getModifiedValue());
                if (shipAmount <= 0.0f) {
                    continue;
                }
                if (collectShipGroups(ship, shipAmount, playerShip, currentMode, epoch, activeBatches)) {
                    activeBatches++;
                }
            }
            runCollectedBatches(executor, epoch);
        } finally {
            for (int i = 0; i < activeBatches; i++) {
                SHIP_BATCH_POOL.get(i).clear();
            }
            DISPATCH_ORDER.clear();
        }
    }

    /**
     * 专供 fast-time 切片调用，仅对本切片活跃的舰船子集按各自缩放步长预计算自动开火决策。
     */
    public static void collectAndComputeSubset(final CombatEngine engine,
                                               final @Nullable Ship[] ships,
                                               final float[] amounts,
                                               final int count) {
        final Mode currentMode = mode;
        final JobScheduler executor = ParallelAiDispatcher.executor();
        if (currentMode == Mode.OFF || executor == null || count <= 0) {
            return;
        }
        final long epoch = ++currentEpoch;
        final Ship playerShip = engine.getPlayerShip();
        int activeBatches = 0;
        DISPATCH_ORDER.clear();

        try {
            for (int i = 0; i < count; i++) {
                final Ship ship = ships[i];
                final float shipAmount = amounts[i];
                if (ship == null || ship.isHulk() || !Float.isFinite(shipAmount) || shipAmount <= 0.0f) {
                    continue;
                }
                if (collectShipGroups(ship, shipAmount, playerShip, currentMode, epoch, activeBatches)) {
                    activeBatches++;
                }
            }
            runCollectedBatches(executor, epoch);
        } finally {
            for (int i = 0; i < activeBatches; i++) {
                SHIP_BATCH_POOL.get(i).clear();
            }
            DISPATCH_ORDER.clear();
        }
    }

    private static boolean collectShipGroups(final Ship ship,
                                             final float shipAmount,
                                             final @Nullable Ship playerShip,
                                             final Mode currentMode,
                                             final long epoch,
                                             final int batchSlotIndex) {
        final List<WeaponGroup> groups = ship.getGroups();
        final int groupCount = groups.size();
        if (groupCount == 0) {
            return false;
        }
        final boolean playerControlled = ship == playerShip && ship.getAI() == null;
        final WeaponGroup selectedGroup = playerControlled ? ship.getSelectedGroup() : null;
        final ShipAutofireBatch batch = borrowShipBatch(batchSlotIndex);
        batch.setAmount(shipAmount);

        for (int g = 0; g < groupCount; g++) {
            final WeaponGroup group = groups.get(g);
            if (group == null || !group.isAutofiring() || group == selectedGroup) {
                continue;
            }
            final List<AutofireAIPlugin> plugins = group.getAIPlugins();
            boolean groupHasEligible = false;
            for (int i = 0, n = plugins.size(); i < n; i++) {
                final AutofireAIPlugin plugin = plugins.get(i);
                if (plugin != null && isEligibleClass(currentMode, plugin.getClass(), SERIAL_FALLBACK_CLASSES)) {
                    batch.add(plugin);
                    groupHasEligible = true;
                }
            }
            if (groupHasEligible && group instanceof WeaponGroupBatchMarker marker) {
                marker.ssoptimizer$setBatchedEpoch(epoch);
            }
        }
        if (batch.size() > 0) {
            DISPATCH_ORDER.add(batch);
            return true;
        }
        return false;
    }

    private static void runCollectedBatches(final JobScheduler executor, final long epoch) {
        final int batchCount = DISPATCH_ORDER.size();
        if (batchCount == 0) {
            return;
        }
        if (batchCount > 1) {
            sortByLoadDescending(DISPATCH_ORDER);
        }
        AiPhaseCacheEpoch.beginReadOnlyWindow();
        try {
            executor.executeIndexed("combat.autofire", batchCount, idx -> runShipBatch(DISPATCH_ORDER.get(idx), epoch));
        } finally {
            AiPhaseCacheEpoch.endReadOnlyWindow();
        }
    }

    /**
     * 战斗结束时递增 epoch，使历史槽位标记自然失效。
     */
    public static void clearForCombatEnd() {
        currentEpoch++;
    }

    public static long currentEpoch() {
        return currentEpoch;
    }

    /**
     * 仅供主线程只读探查该武器本帧是否存在待消费的预计算决策或已推进标记。
     */
    public static boolean hasPendingSlot(final Weapon weapon) {
        if (!(weapon instanceof AutofireSlotHolder holder)) {
            return false;
        }
        final DecisionSlot slot = holder.ssoptimizer$getAutofireSlot();
        return slot != null && slot.isPendingForEpoch(currentEpoch);
    }

    /**
     * 仅供主线程单次消费；消费后立即作废本帧 epoch 标记，
     * 保证同帧快进阶段不会复用上一轮决策。
     */
    public static @Nullable DecisionSlot consumeSlot(final Weapon weapon) {
        if (!(weapon instanceof AutofireSlotHolder holder)) {
            return null;
        }
        final DecisionSlot slot = holder.ssoptimizer$getAutofireSlot();
        return slot != null && slot.consumeForEpoch(currentEpoch) ? slot : null;
    }

    public static @Nullable DecisionSlot consumeSlotForEpoch(final Weapon weapon, final long epoch) {
        if (!(weapon instanceof AutofireSlotHolder holder)) {
            return null;
        }
        final DecisionSlot slot = holder.ssoptimizer$getAutofireSlot();
        return slot != null && slot.consumeForEpoch(epoch) ? slot : null;
    }

    static float computeFirstPassAmount(final float frameAmount, final float rawTimeMult) {
        if (!Float.isFinite(frameAmount) || !Float.isFinite(rawTimeMult)) {
            return 0.0f;
        }
        final float clampedMult = Math.min(1.0f, rawTimeMult);
        if (clampedMult <= 0.0f) {
            return 0.0f;
        }
        final float scaled = frameAmount * clampedMult;
        return Float.isFinite(scaled) && scaled > 0.0f ? scaled : 0.0f;
    }

    private static Mode resolveModeFromConfig(final SsoConfigData config) {
        if (!config.getBoolean(SsoConfigSchema.COMBAT_AUTOFIRE_BATCH)) {
            return Mode.OFF;
        }
        return resolveMode("true", config.getString(SsoConfigSchema.COMBAT_AUTOFIRE_MODE));
    }

    static Mode resolveMode(final @Nullable String enabledProp, final @Nullable String modeProp) {
        if (!Boolean.parseBoolean(enabledProp)) {
            return Mode.OFF;
        }
        if (modeProp == null) {
            return Mode.ALL;
        }
        final String normalized = modeProp.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "all" -> Mode.ALL;
            case "vanilla" -> Mode.VANILLA;
            case "off" -> Mode.OFF;
            default -> {
                LOGGER.warn("[SSOptimizer] 未知的 " + SsoConfigSchema.COMBAT_AUTOFIRE_MODE.key()
                        + " 取值 \"" + modeProp + "\"，使用默认 all");
                yield Mode.ALL;
            }
        };
    }

    static boolean isEligibleClass(final Mode mode,
                                   final @Nullable Class<?> pluginClass,
                                   final Set<Class<?>> serialFallbackClasses) {
        if (mode == Mode.OFF || pluginClass == null) {
            return false;
        }
        if (isSerialFallback(pluginClass, serialFallbackClasses)) {
            return false;
        }
        if (mode == Mode.VANILLA) {
            return IS_VANILLA_PLUGIN.get(pluginClass);
        }
        return true;
    }

    private static boolean isSerialFallback(final Class<?> pluginClass, final Set<Class<?>> serialFallbackClasses) {
        if (serialFallbackClasses == SERIAL_FALLBACK_CLASSES && !hasSerialFallback) {
            return false;
        }
        return !serialFallbackClasses.isEmpty() && serialFallbackClasses.contains(pluginClass);
    }

    static <T extends SizedBatch> void sortByLoadDescending(final List<T> batches) {
        batches.sort((a, b) -> Integer.compare(b.size(), a.size()));
    }

    private static ShipAutofireBatch borrowShipBatch(final int index) {
        if (index < SHIP_BATCH_POOL.size()) {
            final ShipAutofireBatch reused = SHIP_BATCH_POOL.get(index);
            reused.clear();
            return reused;
        }
        final ShipAutofireBatch created = new ShipAutofireBatch();
        SHIP_BATCH_POOL.add(created);
        return created;
    }

    private static void runShipBatch(final ShipAutofireBatch batch, final long epoch) {
        executeBatch(batch, epoch, SERIAL_FALLBACK_CLASSES, AutofireBatchRunner::resolveWeaponSlot);
    }

    static void executeBatch(final ShipAutofireBatch batch,
                             final long epoch,
                             final Set<Class<?>> serialFallbackClasses,
                             final SlotResolver slotResolver) {
        final float shipAmount = batch.amount();
        for (int i = 0, n = batch.size(); i < n; i++) {
            final AutofireAIPlugin plugin = batch.get(i);
            final Class<?> pluginClass = plugin.getClass();
            if (isSerialFallback(pluginClass, serialFallbackClasses)) {
                continue;
            }
            DecisionSlot slot = null;
            boolean advanced = false;
            try {
                slot = slotResolver.resolve(plugin);
                plugin.advance(shipAmount);
                advanced = true;
                if (slot != null) {
                    final boolean fire = plugin.shouldFire();
                    final Vector2f aim = plugin.getTarget();
                    final ShipAPI targetApi = plugin.getTargetShip();
                    slot.markReady(fire, aim, targetApi instanceof Ship targetShip ? targetShip : null, epoch);
                }
            } catch (final Throwable t) {
                if (advanced && slot != null) {
                    slot.markAdvancedOnly(epoch);
                }
                if (serialFallbackClasses.add(pluginClass)) {
                    if (serialFallbackClasses == SERIAL_FALLBACK_CLASSES) {
                        hasSerialFallback = true;
                    }
                    LOGGER.warn("[SSOptimizer] AutofireAIPlugin 并行推进异常，已按类降级为主线程串行执行: "
                            + pluginClass.getName(), t);
                }
            }
        }
    }

    private static @Nullable DecisionSlot resolveWeaponSlot(final AutofireAIPlugin plugin) {
        final WeaponAPI weaponApi = plugin.getWeapon();
        if (weaponApi instanceof AutofireSlotHolder holder) {
            return holder.ssoptimizer$getOrCreateAutofireSlot();
        }
        return null;
    }

    @FunctionalInterface
    interface SlotResolver {

        @Nullable
        DecisionSlot resolve(AutofireAIPlugin plugin);

    }

    interface SizedBatch { int size(); }

    static final class ShipAutofireBatch implements SizedBatch {

        private final ArrayList<AutofireAIPlugin> plugins = new ArrayList<>(8);

        private float amount;

        void setAmount(final float amount) {
            this.amount = amount;
        }

        float amount() {
            return amount;
        }

        void add(final AutofireAIPlugin plugin) {
            plugins.add(plugin);
        }

        AutofireAIPlugin get(final int index) {
            return plugins.get(index);
        }

        @Override
        public int size() {
            return plugins.size();
        }

        void clear() {
            plugins.clear();
            amount = 0.0f;
        }

    }

}
