package github.kasuminova.stride.bench;

import com.sun.management.ThreadMXBean;
import github.kasuminova.stride.IdlePolicy;
import github.kasuminova.stride.JobScheduler;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 同时量化墙钟延迟分位（P50 / P95 / P99）、CPU 膨胀比与稳态堆分配率的独立评测入口。
 */
public final class CpuEfficiencyHarness {

    private static final ThreadMXBean THREAD_MX = (ThreadMXBean) ManagementFactory.getThreadMXBean();

    private static int[] activeIters;

    private static final java.util.function.IntConsumer         BURN_INDEXED = idx -> WorkloadCalibration.sink ^= WorkloadCalibration
            .burnIters(activeIters[idx]);
    private static final github.kasuminova.stride.RangeConsumer BURN_RANGES  = (start, end) -> {
                                                                                 final int[] iters = activeIters;
                                                                                 long acc = 0L;
                                                                                 for (int i = start; i < end; i++) {
                                                                                     acc ^= WorkloadCalibration.burnIters(iters[i]);
                                                                                 }
                                                                                 WorkloadCalibration.sink ^= acc;
                                                                             };

    private CpuEfficiencyHarness() {
    }

    public static void main(final String[] args) {
        final int workers = args.length > 0 ? Integer.parseInt(args[0]) : 12;
        System.out.printf("=== Scheduler Efficiency Harness (workers=%d, availableProcessors=%d) ===%n",
                workers, Runtime.getRuntime().availableProcessors());
        System.out.printf("%-14s %-18s | %8s %8s %8s | %9s | %10s%n",
                "Scenario", "Scheduler", "P50(us)", "P95(us)", "P99(us)", "CPU Infl", "Alloc(B/op)");
        System.out.println("-".repeat(92));

        final int[] s1 = uniformIters(4, 5);
        final int[] s2 = toIters(WorkloadCalibration.S2_LPT_MICROS);
        final int[] s3 = uniformIters(512, 1);
        final int[] s4Ai = toIters(WorkloadCalibration.S4_AI_MICROS);
        final int[] s4Auto = toIters(WorkloadCalibration.S4_AUTOFIRE_MICROS);
        final int[] s4Fast = toIters(WorkloadCalibration.S4_FAST_TIME_MICROS);
        final int[] s5 = uniformIters(16, 4);

        final List<BenchTarget> targets = List.of(
                createStrideTarget(workers, IdlePolicy.ADAPTIVE, "Stride-Adaptive"),
                createStrideTarget(workers, IdlePolicy.PARKING, "Stride-Parking"),
                createForkJoinTarget(workers),
                createFixedPoolTarget(workers)
        );

        try {
            runScenario("S1_Micro4x5", targets, 2_000, 4_000, t -> t.runIndexed(s1), () -> runSerial(s1));
            runScenario("S2_LPT48", targets, 300, 800, t -> t.runIndexed(s2), () -> runSerial(s2));
            runScenario("S3_Fine512x1", targets, 500, 1_500, t -> t.runFine(s3), () -> runSerial(s3));
            runScenario("S4_Frame3Bar", targets, 100, 250, t -> {
                t.runIndexed(s4Ai);
                WorkloadCalibration.sink ^= WorkloadCalibration.burnMicros(1_500);
                t.runIndexed(s4Auto);
                WorkloadCalibration.sink ^= WorkloadCalibration.burnMicros(2_000);
                t.runIndexed(s4Fast);
                t.onFrameEnd();
            }, () -> {
                runSerial(s4Ai);
                WorkloadCalibration.sink ^= WorkloadCalibration.burnMicros(1_500);
                runSerial(s4Auto);
                WorkloadCalibration.sink ^= WorkloadCalibration.burnMicros(2_000);
                runSerial(s4Fast);
            });
            runScenario("S5_Burst4x16", targets, 500, 1_500, t -> {
                for (int b = 0; b < 4; b++) {
                    t.runIndexed(s5);
                    if (b < 3) {
                        WorkloadCalibration.sink ^= WorkloadCalibration.burnMicros(10);
                    }
                }
            }, () -> {
                for (int b = 0; b < 4; b++) {
                    runSerial(s5);
                    if (b < 3) {
                        WorkloadCalibration.sink ^= WorkloadCalibration.burnMicros(10);
                    }
                }
            });
        } finally {
            for (final BenchTarget t : targets) {
                t.close();
            }
        }
    }

    private static void runScenario(final String name,
                                    final List<BenchTarget> targets,
                                    final int warmupIters,
                                    final int measureIters,
                                    final java.util.function.Consumer<BenchTarget> op,
                                    final Runnable serialBaseline) {
        // 先标定纯串行 CPU 时间作为膨胀比基准分母
        for (int i = 0; i < Math.min(200, warmupIters); i++) {
            serialBaseline.run();
        }
        final int serialReps = Math.min(300, measureIters);
        final long selfId = Thread.currentThread().threadId();
        final long serialCpu0 = THREAD_MX.getThreadCpuTime(selfId);
        for (int i = 0; i < serialReps; i++) {
            serialBaseline.run();
        }
        final double serialCpuPerOp = (double) (THREAD_MX.getThreadCpuTime(selfId) - serialCpu0) / serialReps;

        for (final BenchTarget target : targets) {
            for (int i = 0; i < warmupIters; i++) {
                op.accept(target);
            }
            final long[] poolThreadIds = findThreadsByPrefix(target.threadPrefix());
            final long[] samplesNs = new long[measureIters];

            final long cpuStart = totalCpuTime(selfId, poolThreadIds);
            final long allocStart = totalAllocatedBytes(selfId, poolThreadIds);
            for (int i = 0; i < measureIters; i++) {
                final long t0 = System.nanoTime();
                op.accept(target);
                samplesNs[i] = System.nanoTime() - t0;
            }
            final long cpuDelta = totalCpuTime(selfId, poolThreadIds) - cpuStart;
            final long allocDelta = totalAllocatedBytes(selfId, poolThreadIds) - allocStart;

            Arrays.sort(samplesNs);
            final double p50 = samplesNs[(int) (measureIters * 0.50)] / 1_000.0;
            final double p95 = samplesNs[(int) (measureIters * 0.95)] / 1_000.0;
            final double p99 = samplesNs[(int) (measureIters * 0.99)] / 1_000.0;
            final double cpuInflation = ((double) cpuDelta / measureIters) / Math.max(1.0, serialCpuPerOp);
            final double allocPerOp = (double) allocDelta / measureIters;

            System.out.printf("%-14s %-18s | %8.2f %8.2f %8.2f | %8.2fx | %10.1f%n",
                    name, target.name(), p50, p95, p99, cpuInflation, allocPerOp);
        }
        System.out.println("-".repeat(92));
    }

    private static long[] findThreadsByPrefix(final String prefix) {
        final List<Long> ids = new ArrayList<>();
        for (final Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.getName().startsWith(prefix)) {
                ids.add(t.threadId());
            }
        }
        final long[] arr = new long[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            arr[i] = ids.get(i);
        }
        return arr;
    }

    private static long totalCpuTime(final long callerId, final long[] workerIds) {
        long sum = Math.max(0L, THREAD_MX.getThreadCpuTime(callerId));
        for (final long id : workerIds) {
            final long t = THREAD_MX.getThreadCpuTime(id);
            if (t > 0L) {
                sum += t;
            }
        }
        return sum;
    }

    private static long totalAllocatedBytes(final long callerId, final long[] workerIds) {
        long sum = Math.max(0L, THREAD_MX.getThreadAllocatedBytes(callerId));
        for (final long id : workerIds) {
            final long b = THREAD_MX.getThreadAllocatedBytes(id);
            if (b > 0L) {
                sum += b;
            }
        }
        return sum;
    }

    private static void runSerial(final int[] iters) {
        long acc = 0L;
        for (int i = 0; i < iters.length; i++) {
            acc ^= WorkloadCalibration.burnIters(iters[i]);
        }
        WorkloadCalibration.sink = acc;
    }

    private static int[] uniformIters(final int count, final int micros) {
        final int[] arr = new int[count];
        Arrays.fill(arr, WorkloadCalibration.itersForMicros(micros));
        return arr;
    }

    private static int[] toIters(final int[] micros) {
        final int[] arr = new int[micros.length];
        for (int i = 0; i < micros.length; i++) {
            arr[i] = WorkloadCalibration.itersForMicros(micros[i]);
        }
        return arr;
    }

    interface BenchTarget extends AutoCloseable {

        String name();

        String threadPrefix();

        void runIndexed(int[] iters);

        void runFine(int[] iters);

        default void onFrameEnd() {
        }

        @Override
        void close();

    }

    private static BenchTarget createStrideTarget(final int workers,
                                                  final IdlePolicy policy,
                                                  final String label) {
        final String poolName = "Eff-" + label;
        final JobScheduler scheduler = JobScheduler.builder()
                .name(poolName)
                .workerCount(workers)
                .idlePolicy(policy)
                .build();
        return new BenchTarget() {

            @Override
            public String name() {
                return label;
            }

            @Override
            public String threadPrefix() {
                return poolName + "-Worker-";
            }

            @Override
            public void runIndexed(final int[] iters) {
                activeIters = iters;
                scheduler.executeIndexed(iters.length, BURN_INDEXED);
            }

            @Override
            public void runFine(final int[] iters) {
                activeIters = iters;
                scheduler.executeRanges(iters.length, 4, BURN_RANGES);
            }

            @Override
            public void onFrameEnd() {
                scheduler.quiesce();
            }

            @Override
            public void close() {
                scheduler.close();
            }

        };
    }

    private static BenchTarget createForkJoinTarget(final int workers) {
        final AtomicInteger idGen = new AtomicInteger();
        final ForkJoinPool pool = new ForkJoinPool(workers, p -> {
            final ForkJoinWorkerThread t = ForkJoinPool.defaultForkJoinWorkerThreadFactory.newThread(p);
            t.setName("EffFJP-Worker-" + idGen.getAndIncrement());
            return t;
        }, null, false);
        return new BenchTarget() {

            @Override
            public String name() {
                return "ForkJoinPool";
            }

            @Override
            public String threadPrefix() {
                return "EffFJP-Worker-";
            }

            @Override
            public void runIndexed(final int[] iters) {
                pool.invoke(new FjpRange(iters, 0, iters.length, 1));
            }

            @Override
            public void runFine(final int[] iters) {
                pool.invoke(new FjpRange(iters, 0, iters.length, 8));
            }

            @Override
            public void close() {
                pool.shutdownNow();
            }

        };
    }

    private static BenchTarget createFixedPoolTarget(final int workers) {
        final AtomicInteger idGen = new AtomicInteger();
        final ExecutorService pool = Executors.newFixedThreadPool(workers, r -> {
            final Thread t = new Thread(r, "EffFixed-Worker-" + idGen.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
        return new BenchTarget() {

            @Override
            public String name() {
                return "FixedThreadPool";
            }

            @Override
            public String threadPrefix() {
                return "EffFixed-Worker-";
            }

            @Override
            public void runIndexed(final int[] iters) {
                final CountDownLatch latch = new CountDownLatch(iters.length);
                for (int i = 0; i < iters.length; i++) {
                    final int work = iters[i];
                    pool.execute(() -> {
                        try {
                            WorkloadCalibration.sink ^= WorkloadCalibration.burnIters(work);
                        } finally {
                            latch.countDown();
                        }
                    });
                }
                awaitQuietly(latch);
            }

            @Override
            public void runFine(final int[] iters) {
                final int n = iters.length;
                final int chunks = Math.min(workers + 1, n);
                final int chunkSize = (n + chunks - 1) / chunks;
                final CountDownLatch latch = new CountDownLatch(chunks - 1);
                for (int c = 1; c < chunks; c++) {
                    final int start = c * chunkSize;
                    final int end = Math.min(n, start + chunkSize);
                    pool.execute(() -> {
                        try {
                            long acc = 0L;
                            for (int i = start; i < end; i++) {
                                acc ^= WorkloadCalibration.burnIters(iters[i]);
                            }
                            WorkloadCalibration.sink ^= acc;
                        } finally {
                            latch.countDown();
                        }
                    });
                }
                long acc = 0L;
                for (int i = 0, end = Math.min(n, chunkSize); i < end; i++) {
                    acc ^= WorkloadCalibration.burnIters(iters[i]);
                }
                WorkloadCalibration.sink ^= acc;
                awaitQuietly(latch);
            }

            @Override
            public void close() {
                pool.shutdownNow();
            }

        };
    }

    private static void awaitQuietly(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static final class FjpRange extends RecursiveAction {

        private final int[] iters;
        private final int   start;
        private final int   end;
        private final int   grain;

        FjpRange(final int[] iters, final int start, final int end, final int grain) {
            this.iters = iters;
            this.start = start;
            this.end = end;
            this.grain = grain;
        }

        @Override
        protected void compute() {
            if (end - start <= grain) {
                long acc = 0L;
                for (int i = start; i < end; i++) {
                    acc ^= WorkloadCalibration.burnIters(iters[i]);
                }
                WorkloadCalibration.sink ^= acc;
                return;
            }
            final int mid = (start + end) >>> 1;
            final FjpRange left = new FjpRange(iters, start, mid, grain);
            final FjpRange right = new FjpRange(iters, mid, end, grain);
            left.fork();
            right.compute();
            left.join();
        }

    }

}
