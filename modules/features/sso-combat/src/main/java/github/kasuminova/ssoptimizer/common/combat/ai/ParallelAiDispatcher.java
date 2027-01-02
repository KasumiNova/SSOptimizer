package github.kasuminova.ssoptimizer.common.combat.ai;

import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.combat.ai.AI;
import com.fs.starfarer.combat.ai.BasicShipAI;
import com.fs.starfarer.combat.ai.FighterAI;
import com.fs.starfarer.combat.ai.FighterWing;
import com.fs.starfarer.combat.ai.missile.HeatseekerAI;
import com.fs.starfarer.combat.ai.missile.MissileAI;
import com.fs.starfarer.combat.ai.missile.RocketAI;
import com.fs.starfarer.combat.ai.system.drones.DroneAI;
import com.fs.starfarer.combat.entities.Missile;
import com.fs.starfarer.combat.entities.Ship;
import github.kasuminova.ssoptimizer.common.concurrent.SharedFrameWorkers;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.mixin.combat.accessor.BasicShipAIAccessor;
import github.kasuminova.ssoptimizer.mixin.combat.accessor.DroneAIAccessor;
import github.kasuminova.ssoptimizer.mixin.combat.accessor.FighterAIAccessor;
import github.kasuminova.stride.JobScheduler;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.locks.ReentrantLock;

public final class ParallelAiDispatcher {

    private static final String VANILLA_PACKAGE_PREFIX = "com.fs.starfarer.";

    private static final byte CAT_VANILLA_SHIP    = 1;
    private static final byte CAT_VANILLA_DRONE   = 2;
    private static final byte CAT_FIGHTER         = 3;
    private static final byte CAT_GUIDED_MISSILE  = 4;
    private static final byte CAT_SHIP_WRAPPER    = 5;
    private static final byte CAT_MISSILE_WRAPPER = 6;
    private static final byte CAT_MOD_AI          = 7;
    private static final byte CAT_SERIAL_VANILLA  = 8;

    private static final ClassValue<Byte> AI_CATEGORY_CACHE = new ClassValue<>() {

        @Override
        protected Byte computeValue(final Class<?> type) {
            return classifyClass(type);
        }

    };

    private static final boolean ENABLED = SsoConfig.getBoolean(SsoConfigSchema.COMBAT_AI_PARALLEL);

    private static final @Nullable JobScheduler EXECUTOR = ENABLED ? SharedFrameWorkers.get() : null;

    /**
     * 并行 AI 阶段执行模组系统脚本时的互斥锁。
     */
    public static final ReentrantLock MOD_SCRIPT_LOCK = ModAiParallelBridge.modScriptLock();

    /**
     * 并行访问窗口中调用模组 {@code ShipAIPlugin} 委托方法时的互斥锁。
     * 同时持有两把锁时必须先获取 {@link #MOD_SCRIPT_LOCK} 再获取本锁。
     */
    public static final ReentrantLock MOD_SHIP_AI_LOCK = ModAiParallelBridge.modShipAiLock();

    private static final AiTaskBatchPlanner PLANNER = new AiTaskBatchPlanner();
    private static volatile boolean         parallelPhaseActive;

    private ParallelAiDispatcher() {
    }

    public static void dispatch(final AI ai, final float amount) {
        final JobScheduler executor = EXECUTOR;
        if (executor == null || parallelPhaseActive || executor.isWorkerThread()) {
            ai.advance(amount);
            return;
        }
        enqueueAi(ai, amount);
    }

    public static void awaitAll() {
        final JobScheduler executor = EXECUTOR;
        if (executor == null) {
            return;
        }
        try {
            final int batchCount = PLANNER.prepareDispatchTasks();
            if (batchCount > 0) {
                parallelPhaseActive = true;
                AiPhaseCacheEpoch.beginReadOnlyWindow();
                try {
                    executor.executeBatch("combat.ai", PLANNER.dispatchBuffer(), batchCount);
                } finally {
                    AiPhaseCacheEpoch.endReadOnlyWindow();
                    parallelPhaseActive = false;
                }
            }
            // 所有白名单并行任务结束后再在主线程顺序执行模组 AI，避免与工作线程争抢 MOD_SCRIPT_LOCK。
            PLANNER.runDeferredSerial();
        } finally {
            PLANNER.resetAll();
            AiThreadLocals.nextFrame();
        }
    }

    /**
     * 当前是否处于并行 AI、共享帧内并行批次或工作线程访问窗口中。
     */
    public static boolean isParallelAccessActive() {
        return parallelPhaseActive || SharedFrameWorkers.isBatchActive() || SharedFrameWorkers.isWorkerThread();
    }

    static boolean isEnabled() {
        return EXECUTOR != null;
    }

    /**
     * 返回共享执行器，AI 并行关闭时为 {@code null}。
     * 直接调用其执行方法不会推进 {@link AiThreadLocals} 的帧号。
     */
    static @Nullable JobScheduler executor() {
        return EXECUTOR;
    }

    /**
     * 即使 AI 并行关闭，也能识别共享池中其他功能使用的工作线程。
     */
    public static boolean isWorkerThread() {
        return SharedFrameWorkers.isWorkerThread();
    }

    private static void enqueueAi(final AI ai, final float amount) {
        final byte category = AI_CATEGORY_CACHE.get(ai.getClass());
        switch (category) {
            case CAT_VANILLA_SHIP -> PLANNER.addShipTask(ai, amount, estimateBasicShipWeight(ai));
            case CAT_VANILLA_DRONE -> PLANNER.addShipTask(ai, amount, estimateDroneWeight(ai));
            case CAT_FIGHTER -> {
                final FighterWing wing = ai instanceof FighterAIAccessor accessor ? accessor.ssoptimizer$getWing() : null;
                PLANNER.addFighterTask(wing, ai, amount);
            }
            case CAT_GUIDED_MISSILE -> PLANNER.addMissileTask(ai, amount);
            case CAT_SHIP_WRAPPER -> enqueueWrappedShipAi((Ship.ShipAIWrapper) ai, amount);
            case CAT_MISSILE_WRAPPER -> enqueueWrappedMissileAi(ai, amount);
            case CAT_MOD_AI -> PLANNER.addDeferredSerial(ai, amount);
            default -> ai.advance(amount);
        }
    }

    private static void enqueueWrappedShipAi(final Ship.ShipAIWrapper wrapper, final float amount) {
        final Object inner = wrapper.getAI();
        if (inner == null) {
            wrapper.advance(amount);
            return;
        }
        final byte innerCategory = AI_CATEGORY_CACHE.get(inner.getClass());
        switch (innerCategory) {
            case CAT_VANILLA_SHIP -> PLANNER.addShipTask(wrapper, amount, estimateBasicShipWeight(inner));
            case CAT_VANILLA_DRONE -> PLANNER.addShipTask(wrapper, amount, estimateDroneWeight(inner));
            case CAT_FIGHTER -> {
                final FighterWing wing = inner instanceof FighterAIAccessor accessor
                        ? accessor.ssoptimizer$getWing()
                        : null;
                PLANNER.addFighterTask(wing, wrapper, amount);
            }
            case CAT_MOD_AI -> enqueueModWrappedShipAi(wrapper, inner.getClass(), amount);
            default -> wrapper.advance(amount);
        }
    }

    private static void enqueueModWrappedShipAi(final Ship.ShipAIWrapper wrapper,
                                                final Class<?> innerClass,
                                                final float amount) {
        final ModAiParallelClassifier.State state = ModAiParallelBridge.classify(innerClass);
        if (state == ModAiParallelClassifier.State.WRAPPER_PARALLEL) {
            final Ship ownerShip = wrapper instanceof ShipAiWrapperOwnerAccess access
                    ? access.ssoptimizer$getOwnerShip()
                    : null;
            if (ownerShip != null) {
                if (ownerShip.isFighter()) {
                    PLANNER.addFighterTask(ownerShip.getWing(), wrapper, amount);
                } else {
                    PLANNER.addShipTask(wrapper, amount, estimateShipComplexity(ownerShip));
                }
                return;
            }
        }
        PLANNER.addDeferredSerial(wrapper, amount,
                state == ModAiParallelClassifier.State.PROBING ? innerClass : null);
    }

    private static void enqueueWrappedMissileAi(final AI wrapper, final float amount) {
        final Object inner;
        if (wrapper instanceof Missile.GuidedMissileAIWrapper guided) {
            inner = guided.getAI();
        } else if (wrapper instanceof Missile.MissileAIWrapper plain) {
            inner = plain.getAI();
        } else {
            wrapper.advance(amount);
            return;
        }
        if (inner == null) {
            wrapper.advance(amount);
            return;
        }
        final byte innerCategory = AI_CATEGORY_CACHE.get(inner.getClass());
        if (innerCategory == CAT_GUIDED_MISSILE) {
            PLANNER.addMissileTask(wrapper, amount);
        } else if (innerCategory == CAT_MOD_AI) {
            PLANNER.addDeferredSerial(wrapper, amount);
        } else {
            wrapper.advance(amount);
        }
    }

    private static int estimateBasicShipWeight(final Object ai) {
        if (ai instanceof BasicShipAIAccessor accessor) {
            return estimateShipComplexity(accessor.ssoptimizer$getShip());
        }
        return 16;
    }

    private static int estimateDroneWeight(final Object ai) {
        if (ai instanceof DroneAIAccessor accessor) {
            return estimateShipComplexity(accessor.ssoptimizer$getShip());
        }
        return 6;
    }

    static int estimateShipComplexity(final @Nullable Ship ship) {
        if (ship == null) {
            return 8;
        }
        final ShipAPI.HullSize hullSize = ship.getHullSize();
        final int sizeScore = hullSize != null ? (hullSize.ordinal() + 1) * 16 : 16;
        final int groupScore = ship.getGroups() != null ? ship.getGroups().size() * 4 : 0;
        return sizeScore + groupScore;
    }

    static byte classifyClass(final Class<?> type) {
        if (type == BasicShipAI.class) {
            return CAT_VANILLA_SHIP;
        }
        if (type == FighterAI.class) {
            return CAT_FIGHTER;
        }
        if (type == DroneAI.class) {
            return CAT_VANILLA_DRONE;
        }
        // 仅纳入纯制导、无跨实体写入且不直接引爆或生成实体的导弹 AI；
        // SeekerFlareAI 会修改其他导弹目标，ProximityFuseAI/MirvAI 会直接引爆或生成子实体，均留在主线程。
        if (type == MissileAI.class || type == HeatseekerAI.class || type == RocketAI.class) {
            return CAT_GUIDED_MISSILE;
        }
        if (type == Ship.ShipAIWrapper.class) {
            return CAT_SHIP_WRAPPER;
        }
        if (type == Missile.MissileAIWrapper.class || type == Missile.GuidedMissileAIWrapper.class) {
            return CAT_MISSILE_WRAPPER;
        }
        if (!type.getName().startsWith(VANILLA_PACKAGE_PREFIX)) {
            return CAT_MOD_AI;
        }
        return CAT_SERIAL_VANILLA;
    }

}
