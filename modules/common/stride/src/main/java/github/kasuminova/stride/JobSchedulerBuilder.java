package github.kasuminova.stride;

import java.util.Objects;

/**
 * {@link JobScheduler} 构造器。
 */
public final class JobSchedulerBuilder {

    public static final int MAX_WORKERS = 64;

    static final long DEFAULT_WORKER_SPIN_NANOS = 12_000L;
    static final long DEFAULT_CALLER_SPIN_NANOS = 25_000L;

    private String  name        = "Stride";
    private int     workerCount = Math.min(MAX_WORKERS, Math.max(1, Runtime.getRuntime().availableProcessors() - 1));
    private boolean daemon      = true;

    private IdlePolicy      idlePolicy      = IdlePolicy.ADAPTIVE;
    private FailurePolicy   failurePolicy   = FailurePolicy.FAIL_FAST;
    private FailureObserver failureObserver = FailureObserver.NONE;

    private long workerSpinNanos = DEFAULT_WORKER_SPIN_NANOS;
    private long callerSpinNanos = DEFAULT_CALLER_SPIN_NANOS;

    JobSchedulerBuilder() {
    }

    public JobSchedulerBuilder name(final String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        this.name = name;
        return this;
    }

    public JobSchedulerBuilder workerCount(final int workerCount) {
        if (workerCount < 1 || workerCount > MAX_WORKERS) {
            throw new IllegalArgumentException("workerCount must be in [1, " + MAX_WORKERS + "], got " + workerCount);
        }
        this.workerCount = workerCount;
        return this;
    }

    public JobSchedulerBuilder daemon(final boolean daemon) {
        this.daemon = daemon;
        return this;
    }

    public JobSchedulerBuilder idlePolicy(final IdlePolicy idlePolicy) {
        this.idlePolicy = Objects.requireNonNull(idlePolicy, "idlePolicy");
        return this;
    }

    public JobSchedulerBuilder failurePolicy(final FailurePolicy failurePolicy) {
        this.failurePolicy = Objects.requireNonNull(failurePolicy, "failurePolicy");
        return this;
    }

    public JobSchedulerBuilder failureObserver(final FailureObserver failureObserver) {
        this.failureObserver = Objects.requireNonNull(failureObserver, "failureObserver");
        return this;
    }

    public JobSchedulerBuilder workerSpinNanos(final long workerSpinNanos) {
        if (workerSpinNanos < 0L) {
            throw new IllegalArgumentException("workerSpinNanos must be >= 0, got " + workerSpinNanos);
        }
        this.workerSpinNanos = workerSpinNanos;
        return this;
    }

    public JobSchedulerBuilder callerSpinNanos(final long callerSpinNanos) {
        if (callerSpinNanos < 0L) {
            throw new IllegalArgumentException("callerSpinNanos must be >= 0, got " + callerSpinNanos);
        }
        this.callerSpinNanos = callerSpinNanos;
        return this;
    }

    public JobScheduler build() {
        return new StrideSchedulerImpl(
                name,
                workerCount,
                daemon,
                idlePolicy,
                failurePolicy,
                failureObserver,
                workerSpinNanos,
                callerSpinNanos
        );
    }

}
