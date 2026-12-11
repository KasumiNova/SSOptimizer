package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.api.combat.AutofireAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.combat.WeaponGroupAPI;
import com.fs.starfarer.combat.CombatEngine;
import com.fs.starfarer.combat.entities.Ship;
import com.fs.starfarer.combat.systems.Weapon;
import com.fs.starfarer.combat.systems.WeaponGroup;
import github.kasuminova.ssoptimizer.common.concurrent.FrameParallelExecutor;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigData;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import org.apache.log4j.Logger;
import org.lwjgl.util.vector.Vector2f;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按舰船聚合并行推进自动开火 AI 插件，同舰插件在单任务内按原顺序串行执行，
 * 按 LPT 降序派发给共享并行执行器，并以每帧 epoch 复用槽位消除临时对象分配。
 */
public final class AutofireBatchRunner {
    public static final String ENABLED_PROPERTY = "ssoptimizer.autofire.batch";
    public static final String MODE_PROPERTY = "ssoptimizer.autofire.batch.mode";

    private static final String VANILLA_PACKAGE_PREFIX = "com.fs.starfarer.";

    private static final Logger LOGGER = Logger.getLogger(AutofireBatchRunner.class);

    enum Mode {
        ALL,
        VANILLA,
        OFF
    }

    private static volatile Mode mode = resolveModeFromConfig(SsoConfig.current());

    /** 跨帧按武器复用的决策槽位；切换战斗引擎实例时清空防止旧武器滞留。 */
    private static final ConcurrentHashMap<Weapon, DecisionSlot> SLOTS = new ConcurrentHashMap<>();

    /** 并行阶段抛出异常的插件类自动降级为主线程串行执行。 */
    private static final Set<Class<?>> SERIAL_FALLBACK_CLASSES = ConcurrentHashMap.newKeySet();

    /** 仅主线程在 collectAndCompute 期间复用的舰船批次池与排序视图。 */
    private static final ArrayList<ShipAutofireBatch> SHIP_BATCH_POOL = new ArrayList<>();
    private static final ArrayList<ShipAutofireBatch> DISPATCH_ORDER = new ArrayList<>();

    private static WeakReference<CombatEngine> lastEngineRef = new WeakReference<>(null);
    private static long currentEpoch;

    static {
        SsoConfig.addChangeListener(cfg -> mode = resolveModeFromConfig(cfg));
        LOGGER.debug("[SSOptimizer] Autofire batch 模式: " + mode.name().toLowerCase(Locale.ROOT));
    }

    private AutofireBatchRunner() {
    }

    /** 跨帧复用的单武器决策槽位；工作线程经 awaitAll 屏障发布，主线程随后单次消费作废。 */
    public static final class DecisionSlot {
        private boolean fire;
        private boolean hasAim;
        private final Vector2f aim = new Vector2f();
        private Ship targetShip;
        private long decisionEpoch;
        private long advancedEpoch;
        private boolean readyOnConsume;

        void markReady(final boolean fire, final Vector2f aim, final Ship targetShip, final long epoch) {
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

        public Vector2f aimOrNull() {
            return hasAim ? aim : null;
        }

        /** 取出目标舰船引用并立即清零槽位持有，避免跨帧滞留已销毁敌舰。 */
        public Ship takeTargetShip() {
            final Ship target = targetShip;
            targetShip = null;
            return target;
        }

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
     * 由主线程在舰船 AI 屏障后调用，返回前等待本帧全部舰船自动开火任务完成。
     * AI 并行或批处理关闭时不收集决策。
     */
    public static void collectAndCompute(final CombatEngine engine, final float amount) {
        final Mode currentMode = mode;
        final FrameParallelExecutor executor = ParallelAiDispatcher.executor();
        if (currentMode == Mode.OFF || executor == null) {
            return;
        }
        if (lastEngineRef.get() != engine) {
            SLOTS.clear();
            lastEngineRef = new WeakReference<>(engine);
        }
        final long epoch = ++currentEpoch;

        final Ship playerShip = engine.getPlayerShip();
        int activeBatches = 0;
        boolean submitted = false;
        boolean awaited = false;
        DISPATCH_ORDER.clear();

        try {
            for (final ShipAPI shipApi : engine.getShips()) {
                if (!(shipApi instanceof Ship ship) || ship.isHulk()) {
                    continue;
                }
                final float shipAmount = computeFirstPassAmount(amount,
                        ship.getStats().getTimeMult().getModifiedValue());
                if (shipAmount <= 0.0f) {
                    continue;
                }
                final boolean playerControlled = ship == playerShip && ship.getAI() == null;
                final ShipAutofireBatch batch = borrowShipBatch(activeBatches);
                batch.setAmount(shipAmount);
                for (final WeaponGroupAPI groupApi : ship.getWeaponGroupsCopy()) {
                    if (!(groupApi instanceof WeaponGroup group) || !group.isAutofiring()) {
                        continue;
                    }
                    if (playerControlled && ship.getSelectedGroup() == group) {
                        continue;
                    }
                    final List<AutofireAIPlugin> plugins = group.getAIPlugins();
                    for (int i = 0, n = plugins.size(); i < n; i++) {
                        final AutofireAIPlugin plugin = plugins.get(i);
                        if (plugin != null && isEligibleClass(currentMode, plugin.getClass(), SERIAL_FALLBACK_CLASSES)) {
                            batch.add(plugin);
                        }
                    }
                }
                if (batch.size() > 0) {
                    DISPATCH_ORDER.add(batch);
                    activeBatches++;
                }
            }

            final int batchCount = DISPATCH_ORDER.size();
            if (batchCount == 0) {
                awaited = true;
                return;
            }
            sortByLoadDescending(DISPATCH_ORDER);
            submitted = true;
            for (int i = 0; i < batchCount; i++) {
                final ShipAutofireBatch task = DISPATCH_ORDER.get(i);
                executor.submit(() -> runShipBatch(task, epoch), null);
            }
            executor.awaitAll();
            awaited = true;
        } finally {
            if (awaited || !submitted) {
                for (int i = 0; i < activeBatches; i++) {
                    SHIP_BATCH_POOL.get(i).clear();
                }
            } else {
                // 提交后未安全汇合时丢弃本次池对象，避免与仍在运行的工作线程并发修改插件列表。
                SHIP_BATCH_POOL.clear();
            }
            DISPATCH_ORDER.clear();
        }
    }

    /** 战斗结束或需要释放旧引用时可由主线程主动清空槽位。 */
    public static void clearForCombatEnd() {
        SLOTS.clear();
        lastEngineRef = new WeakReference<>(null);
    }

    /** 仅供主线程只读探查该武器本帧是否存在待消费的预计算决策或已推进标记。 */
    public static boolean hasPendingSlot(final Weapon weapon) {
        if (weapon == null) {
            return false;
        }
        final DecisionSlot slot = SLOTS.get(weapon);
        return slot != null && slot.isPendingForEpoch(currentEpoch);
    }

    /**
     * 仅供主线程单次消费；消费后立即作废本帧 epoch 标记，
     * 保证同帧快进阶段（timeMult > 1 的后续切片）自然回退原版推进而不复用首轮决策。
     */
    public static DecisionSlot consumeSlot(final Weapon weapon) {
        if (weapon == null) {
            return null;
        }
        final DecisionSlot slot = SLOTS.get(weapon);
        return slot != null && slot.consumeForEpoch(currentEpoch) ? slot : null;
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

    static Mode resolveMode(final String enabledProp, final String modeProp) {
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
                LOGGER.warn("[SSOptimizer] 未知的 " + MODE_PROPERTY + " 取值 \"" + modeProp + "\"，使用默认 all");
                yield Mode.ALL;
            }
        };
    }

    static boolean isEligibleClass(final Mode mode,
                                   final Class<?> pluginClass,
                                   final Set<Class<?>> serialFallbackClasses) {
        if (mode == Mode.OFF || pluginClass == null) {
            return false;
        }
        if (serialFallbackClasses.contains(pluginClass)) {
            return false;
        }
        if (mode == Mode.VANILLA) {
            return pluginClass.getName().startsWith(VANILLA_PACKAGE_PREFIX);
        }
        return true;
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
            if (serialFallbackClasses.contains(pluginClass)) {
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
            } catch (Throwable t) {
                if (advanced && slot != null) {
                    slot.markAdvancedOnly(epoch);
                }
                if (serialFallbackClasses.add(pluginClass)) {
                    LOGGER.warn("[SSOptimizer] AutofireAIPlugin 并行推进异常，已按类降级为主线程串行执行: "
                            + pluginClass.getName(), t);
                }
            }
        }
    }

    private static DecisionSlot resolveWeaponSlot(final AutofireAIPlugin plugin) {
        final WeaponAPI weaponApi = plugin.getWeapon();
        if (weaponApi instanceof Weapon weapon) {
            return SLOTS.computeIfAbsent(weapon, ignored -> new DecisionSlot());
        }
        return null;
    }

    @FunctionalInterface
    interface SlotResolver {
        DecisionSlot resolve(AutofireAIPlugin plugin);
    }

    interface SizedBatch {
        int size();
    }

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
