package github.kasuminova.stride.bench;

import github.kasuminova.stride.IdlePolicy;
import github.kasuminova.stride.JobScheduler;
import github.kasuminova.stride.RangeConsumer;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class BaselineSchedulerBenchmark {

    @Param({"12"})
    public int workers;

    private final AtomicBoolean renderStop = new AtomicBoolean();

    private @Nullable JobScheduler    strideScheduler;
    private @Nullable ForkJoinPool    forkJoinPool;
    private @Nullable ExecutorService fixedPool;
    private @Nullable Thread          renderSimThread;

    private int[] s1Iters      = new int[0];
    private int[] s2Iters      = new int[0];
    private int[] s3Iters      = new int[0];
    private int[] s4AiIters    = new int[0];
    private int[] s4AutoIters  = new int[0];
    private int[] s4FastIters  = new int[0];
    private int[] s5BurstIters = new int[0];

    @Setup(Level.Trial)
    public void setup() {
        strideScheduler = JobScheduler.builder()
                .name("StrideJmh")
                .workerCount(workers)
                .idlePolicy(IdlePolicy.ADAPTIVE)
                .build();
        forkJoinPool = new ForkJoinPool(workers);
        fixedPool = Executors.newFixedThreadPool(workers, r -> {
            final Thread t = new Thread(r, "FixedBench-Worker");
            t.setDaemon(true);
            return t;
        });

        s1Iters = uniformIters(4, 5);
        s2Iters = toIters(WorkloadCalibration.S2_LPT_MICROS);
        s3Iters = uniformIters(512, 1);
        s4AiIters = toIters(WorkloadCalibration.S4_AI_MICROS);
        s4AutoIters = toIters(WorkloadCalibration.S4_AUTOFIRE_MICROS);
        s4FastIters = toIters(WorkloadCalibration.S4_FAST_TIME_MICROS);
        s5BurstIters = uniformIters(16, 4);

        renderStop.set(false);
        renderSimThread = new Thread(() -> {
            long acc = 0L;
            while (!renderStop.get()) {
                acc ^= WorkloadCalibration.burnMicros(100);
                Thread.onSpinWait();
            }
            WorkloadCalibration.sink = acc;
        }, "Bench-RenderSim");
        renderSimThread.setDaemon(true);
        renderSimThread.start();
    }

    @TearDown(Level.Trial)
    public void tearDown() throws InterruptedException {
        renderStop.set(true);
        if (renderSimThread != null) {
            renderSimThread.join(1_000L);
        }
        if (strideScheduler != null) {
            strideScheduler.close();
        }
        if (forkJoinPool != null) {
            forkJoinPool.shutdownNow();
        }
        if (fixedPool != null) {
            fixedPool.shutdownNow();
        }
    }

    // ---------------- S1: Micro 4 x 5us ----------------

    @Benchmark
    public void s1_micro_stride(final Blackhole bh) {
        runStrideIndexed(s1Iters, bh);
    }

    @Benchmark
    public void s1_micro_forkJoin(final Blackhole bh) {
        runForkJoin(s1Iters, 1, bh);
    }

    @Benchmark
    public void s1_micro_fixedPool(final Blackhole bh) {
        runFixedPool(s1Iters, bh);
    }

    @Benchmark
    public void s1_micro_intStream(final Blackhole bh) {
        runIntStream(s1Iters, bh);
    }

    // ---------------- S2: Heterogeneous LPT 48 tasks ----------------

    @Benchmark
    public void s2_lpt_stride(final Blackhole bh) {
        runStrideIndexed(s2Iters, bh);
    }

    @Benchmark
    public void s2_lpt_forkJoin(final Blackhole bh) {
        runForkJoin(s2Iters, 1, bh);
    }

    @Benchmark
    public void s2_lpt_fixedPool(final Blackhole bh) {
        runFixedPool(s2Iters, bh);
    }

    @Benchmark
    public void s2_lpt_intStream(final Blackhole bh) {
        runIntStream(s2Iters, bh);
    }

    // ---------------- S3: Fine-grained homogeneous 512 x 1us ----------------

    @Benchmark
    public void s3_fine_strideRanges(final Blackhole bh) {
        runStrideRanges(s3Iters, 4, bh);
    }

    @Benchmark
    public void s3_fine_forkJoin(final Blackhole bh) {
        runForkJoin(s3Iters, 8, bh);
    }

    @Benchmark
    public void s3_fine_fixedPool(final Blackhole bh) {
        runFixedPoolChunked(s3Iters, bh);
    }

    @Benchmark
    public void s3_fine_intStream(final Blackhole bh) {
        runIntStream(s3Iters, bh);
    }

    // ---------------- S4: Multi-barrier frame (3 barriers + 1.5ms + 2.0ms gaps) ----------------

    @Benchmark
    public void s4_frame_stride(final Blackhole bh) {
        runStrideIndexed(s4AiIters, bh);
        bh.consume(WorkloadCalibration.burnMicros(1_500));
        runStrideIndexed(s4AutoIters, bh);
        bh.consume(WorkloadCalibration.burnMicros(2_000));
        runStrideIndexed(s4FastIters, bh);
        Objects.requireNonNull(strideScheduler, "strideScheduler").quiesce();
    }

    @Benchmark
    public void s4_frame_forkJoin(final Blackhole bh) {
        runForkJoin(s4AiIters, 1, bh);
        bh.consume(WorkloadCalibration.burnMicros(1_500));
        runForkJoin(s4AutoIters, 1, bh);
        bh.consume(WorkloadCalibration.burnMicros(2_000));
        runForkJoin(s4FastIters, 1, bh);
    }

    @Benchmark
    public void s4_frame_fixedPool(final Blackhole bh) {
        runFixedPool(s4AiIters, bh);
        bh.consume(WorkloadCalibration.burnMicros(1_500));
        runFixedPool(s4AutoIters, bh);
        bh.consume(WorkloadCalibration.burnMicros(2_000));
        runFixedPool(s4FastIters, bh);
    }

    // ---------------- S5: Back-to-back burst (4 barriers, 10us gap) ----------------

    @Benchmark
    public void s5_burst_stride(final Blackhole bh) {
        for (int b = 0; b < 4; b++) {
            runStrideIndexed(s5BurstIters, bh);
            if (b < 3) {
                bh.consume(WorkloadCalibration.burnMicros(10));
            }
        }
    }

    @Benchmark
    public void s5_burst_forkJoin(final Blackhole bh) {
        for (int b = 0; b < 4; b++) {
            runForkJoin(s5BurstIters, 1, bh);
            if (b < 3) {
                bh.consume(WorkloadCalibration.burnMicros(10));
            }
        }
    }

    @Benchmark
    public void s5_burst_fixedPool(final Blackhole bh) {
        for (int b = 0; b < 4; b++) {
            runFixedPool(s5BurstIters, bh);
            if (b < 3) {
                bh.consume(WorkloadCalibration.burnMicros(10));
            }
        }
    }

    private int[] activeIters = new int[0];

    private @Nullable Blackhole activeBh;

    private final IntConsumer indexedConsumer = idx -> Objects.requireNonNull(activeBh, "activeBh")
            .consume(WorkloadCalibration.burnIters(activeIters[idx]));

    private final RangeConsumer rangeConsumer = (start, end) -> {
        final int[] iters = activeIters;
        long acc = 0L;
        for (int i = start; i < end; i++) {
            acc ^= WorkloadCalibration.burnIters(iters[i]);
        }
        Objects.requireNonNull(activeBh, "activeBh").consume(acc);
    };

    // ---------------- Runner helpers ----------------

    private void runStrideIndexed(final int[] iters, final Blackhole bh) {
        activeIters = iters;
        activeBh = bh;
        Objects.requireNonNull(strideScheduler, "strideScheduler").executeIndexed(iters.length, indexedConsumer);
    }

    private void runStrideRanges(final int[] iters, final int minGrain, final Blackhole bh) {
        activeIters = iters;
        activeBh = bh;
        Objects.requireNonNull(strideScheduler, "strideScheduler").executeRanges(iters.length, minGrain, rangeConsumer);
    }

    private void runForkJoin(final int[] iters, final int grain, final Blackhole bh) {
        Objects.requireNonNull(forkJoinPool, "forkJoinPool").invoke(new RangeAction(iters, 0, iters.length, grain, bh));
    }

    private void runFixedPool(final int[] iters, final Blackhole bh) {
        final ExecutorService pool = Objects.requireNonNull(fixedPool, "fixedPool");
        final int n = iters.length;
        final CountDownLatch latch = new CountDownLatch(n);
        for (int i = 0; i < n; i++) {
            final int work = iters[i];
            pool.execute(() -> {
                try {
                    bh.consume(WorkloadCalibration.burnIters(work));
                } finally {
                    latch.countDown();
                }
            });
        }
        awaitQuietly(latch);
    }

    private void runFixedPoolChunked(final int[] iters, final Blackhole bh) {
        final ExecutorService pool = Objects.requireNonNull(fixedPool, "fixedPool");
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
                    bh.consume(acc);
                } finally {
                    latch.countDown();
                }
            });
        }
        long acc = 0L;
        for (int i = 0, end = Math.min(n, chunkSize); i < end; i++) {
            acc ^= WorkloadCalibration.burnIters(iters[i]);
        }
        bh.consume(acc);
        awaitQuietly(latch);
    }

    private void runIntStream(final int[] iters, final Blackhole bh) {
        Objects.requireNonNull(forkJoinPool, "forkJoinPool").submit(() -> IntStream.range(0, iters.length).parallel()
                .forEach(idx -> bh.consume(WorkloadCalibration.burnIters(iters[idx])))).join();
    }

    private static void awaitQuietly(final CountDownLatch latch) {
        try {
            latch.await();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static int[] uniformIters(final int count, final int micros) {
        final int[] arr = new int[count];
        final int it = WorkloadCalibration.itersForMicros(micros);
        for (int i = 0; i < count; i++) {
            arr[i] = it;
        }
        return arr;
    }

    private static int[] toIters(final int[] micros) {
        final int[] arr = new int[micros.length];
        for (int i = 0; i < micros.length; i++) {
            arr[i] = WorkloadCalibration.itersForMicros(micros[i]);
        }
        return arr;
    }

    private static final class RangeAction extends RecursiveAction {

        private final int[]     iters;
        private final int       start;
        private final int       end;
        private final int       grain;
        private final Blackhole bh;

        RangeAction(final int[] iters, final int start, final int end, final int grain, final Blackhole bh) {
            this.iters = iters;
            this.start = start;
            this.end = end;
            this.grain = grain;
            this.bh = bh;
        }

        @Override
        protected void compute() {
            if (end - start <= grain) {
                long acc = 0L;
                for (int i = start; i < end; i++) {
                    acc ^= WorkloadCalibration.burnIters(iters[i]);
                }
                bh.consume(acc);
                return;
            }
            final int mid = (start + end) >>> 1;
            final RangeAction left = new RangeAction(iters, start, mid, grain, bh);
            final RangeAction right = new RangeAction(iters, mid, end, grain, bh);
            left.fork();
            right.compute();
            left.join();
        }

    }

}
