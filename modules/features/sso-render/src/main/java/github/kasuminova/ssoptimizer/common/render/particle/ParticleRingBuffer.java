package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.BaseParticle;
import com.fs.graphics.particle.GenericTextureParticle;
import com.fs.graphics.particle.NebulaParticle;
import com.fs.graphics.particle.NegativeParticle;
import com.fs.graphics.particle.SmokeParticle;
import com.fs.graphics.particle.SmoothParticle;
import com.fs.starfarer.combat.entities.ContrailParticle;
import com.fs.starfarer.renderers.fx.DetailedSmokeParticle;
import github.kasuminova.ssoptimizer.util.math.MathBits;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedList;
import java.util.concurrent.locks.ReentrantReadWriteLock;

public final class ParticleRingBuffer {

    private static final int DEFAULT_INITIAL_CAPACITY = 16;

    private final ReentrantReadWriteLock rwLock = new ReentrantReadWriteLock();

    private @Nullable BaseParticle[] elements;

    private int     head;
    private int     size;
    private int     unknownParticleCount;
    private boolean retired;
    private long    evictCount;
    private long    resetEpoch;
    private long    compactEpoch;

    public ParticleRingBuffer() {
        this(DEFAULT_INITIAL_CAPACITY);
    }

    public ParticleRingBuffer(int initialCapacity) {
        int cap = tableSizeFor(Math.max(1, initialCapacity));
        this.elements = new BaseParticle[cap];
    }

    public int size() {
        rwLock.readLock().lock();
        try {
            return size;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public int sizeIfActive() {
        rwLock.readLock().lock();
        try {
            return retired ? -1 : size;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public boolean isEmpty() {
        rwLock.readLock().lock();
        try {
            return size == 0;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public BaseParticle get(int logicalIndex) {
        rwLock.readLock().lock();
        try {
            return getUnlocked(logicalIndex);
        } finally {
            rwLock.readLock().unlock();
        }
    }

    public void add(@Nullable BaseParticle particle, int limit) {
        tryAdd(particle, limit);
    }

    public boolean tryAdd(@Nullable BaseParticle particle, int limit) {
        if (particle == null) {
            DynamicParticleGroupRenderHelper.logNullParticleIgnored("ParticleRingBuffer.add", 1);
            return true;
        }
        rwLock.writeLock().lock();
        try {
            if (retired) {
                return false;
            }
            if (limit <= 0) {
                clearUnlocked();
                return true;
            }
            int mask = elements.length - 1;
            if (size >= limit && size > 0) {
                BaseParticle evicted = elements[head];
                elements[head] = null;
                if (unknownParticleCount > 0 && !isKnownPureParticle(evicted)) {
                    unknownParticleCount--;
                }
                head = (head + 1) & mask;
                size--;
                evictCount++;
            }
            if (size == elements.length) {
                grow();
                mask = elements.length - 1;
            }
            elements[(head + size) & mask] = particle;
            if (particle instanceof ParticlePackable packable) {
                packable.ssoptimizer$syncPostAdvanceState();
            }
            if (!isKnownPureParticle(particle)) {
                unknownParticleCount++;
            }
            size++;
            return true;
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public void advance(float amount) {
        tryAdvance(amount);
    }

    public boolean tryAdvance(float amount) {
        BaseParticle[] customSnapshot = null;
        long snapEvictCount = 0L;
        long snapResetEpoch = 0L;
        long snapCompactEpoch = 0L;

        rwLock.writeLock().lock();
        try {
            if (retired) {
                return false;
            }
            int count = size;
            if (count == 0) {
                return true;
            }
            if (unknownParticleCount == 0) {
                advanceKnownPureInPlaceUnlocked(amount);
                return true;
            }
            // 含自定义粒子时释放写锁后再调用 advance，避免自定义逻辑重入 add 或引发 AB-BA 死锁。
            customSnapshot = snapshotUnlocked();
            snapEvictCount = evictCount;
            snapResetEpoch = resetEpoch;
            snapCompactEpoch = compactEpoch;
        } finally {
            rwLock.writeLock().unlock();
        }

        for (int i = 0; i < customSnapshot.length; i++) {
            BaseParticle particle = customSnapshot[i];
            particle.advance(amount);
            if (particle instanceof ParticlePackable packable) {
                packable.ssoptimizer$syncPostAdvanceState();
            }
        }

        rwLock.writeLock().lock();
        try {
            if (retired || resetEpoch != snapResetEpoch) {
                return true;
            }
            if (compactEpoch != snapCompactEpoch) {
                compactExpiredUnlocked();
                return true;
            }
            long evicted = evictCount - snapEvictCount;
            int remainingFromSnap = evicted >= customSnapshot.length
                    ? 0
                    : customSnapshot.length - (int) evicted;
            compactPrefixUnlocked(remainingFromSnap);
            return true;
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private void advanceKnownPureInPlaceUnlocked(float amount) {
        int count = size;
        @Nullable BaseParticle[] arr = elements;
        int h = head;
        int write;
        if (h + count <= arr.length) {
            int end = h + count;
            int w = h;
            for (int r = h; r < end; r++) {
                BaseParticle particle = arr[r];
                if (particle == null) {
                    continue;
                }
                particle.advance(amount);
                if (particle instanceof ParticlePackable packable) {
                    packable.ssoptimizer$syncPostAdvanceState();
                }
                if (!particle.isExpired()) {
                    if (w != r) {
                        arr[w] = particle;
                    }
                    w++;
                }
            }
            Arrays.fill(arr, w, end, null);
            write = w - h;
        } else {
            int mask = arr.length - 1;
            write = 0;
            for (int read = 0; read < count; read++) {
                BaseParticle particle = arr[(h + read) & mask];
                if (particle == null) {
                    continue;
                }
                particle.advance(amount);
                if (particle instanceof ParticlePackable packable) {
                    packable.ssoptimizer$syncPostAdvanceState();
                }
                if (!particle.isExpired()) {
                    if (write != read) {
                        arr[(h + write) & mask] = particle;
                    }
                    write++;
                }
            }
            for (int i = write; i < count; i++) {
                arr[(h + i) & mask] = null;
            }
        }
        size = write;
        if (write == 0) {
            head = 0;
            unknownParticleCount = 0;
        }
        compactEpoch++;
    }

    /**
     * 仅推进逻辑区间 {@code [logicalStart, logicalEnd)} 内的粒子，不修改底层数组结构；
     * 调用方必须已在整个并行区间期间持有 {@link #beginParallelRead()}。
     */
    void advanceRange(int logicalStart, int logicalEnd, float amount) {
        int len = logicalEnd - logicalStart;
        if (len <= 0) {
            return;
        }
        @Nullable BaseParticle[] arr = elements;
        int cap = arr.length;
        int physStart = (head + logicalStart) & (cap - 1);
        int firstLen = Math.min(len, cap - physStart);
        int firstEnd = physStart + firstLen;
        for (int i = physStart; i < firstEnd; i++) {
            BaseParticle particle = arr[i];
            if (particle == null) {
                continue;
            }
            particle.advance(amount);
            if (particle instanceof ParticlePackable packable) {
                packable.ssoptimizer$syncPostAdvanceState();
            }
        }
        int secondLen = len - firstLen;
        for (int i = 0; i < secondLen; i++) {
            BaseParticle particle = arr[i];
            if (particle == null) {
                continue;
            }
            particle.advance(amount);
            if (particle instanceof ParticlePackable packable) {
                packable.ssoptimizer$syncPostAdvanceState();
            }
        }
    }

    void compactExpired() {
        rwLock.writeLock().lock();
        try {
            if (retired) {
                return;
            }
            compactExpiredUnlocked();
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private void compactExpiredUnlocked() {
        int count = size;
        if (count == 0) {
            return;
        }
        @Nullable BaseParticle[] arr = elements;
        int h = head;
        int write;
        if (h + count <= arr.length) {
            int end = h + count;
            int w = h;
            if (unknownParticleCount == 0) {
                for (int r = h; r < end; r++) {
                    BaseParticle particle = arr[r];
                    if (particle != null && !particle.isExpired()) {
                        if (w != r) {
                            arr[w] = particle;
                        }
                        w++;
                    }
                }
            } else {
                for (int r = h; r < end; r++) {
                    BaseParticle particle = arr[r];
                    if (particle == null) {
                        continue;
                    }
                    if (!particle.isExpired()) {
                        if (w != r) {
                            arr[w] = particle;
                        }
                        w++;
                    } else if (!isKnownPureParticle(particle)) {
                        unknownParticleCount--;
                    }
                }
            }
            Arrays.fill(arr, w, end, null);
            write = w - h;
        } else {
            int mask = arr.length - 1;
            write = 0;
            if (unknownParticleCount == 0) {
                for (int read = 0; read < count; read++) {
                    BaseParticle particle = arr[(h + read) & mask];
                    if (particle != null && !particle.isExpired()) {
                        if (write != read) {
                            arr[(h + write) & mask] = particle;
                        }
                        write++;
                    }
                }
            } else {
                for (int read = 0; read < count; read++) {
                    BaseParticle particle = arr[(h + read) & mask];
                    if (particle == null) {
                        continue;
                    }
                    if (!particle.isExpired()) {
                        if (write != read) {
                            arr[(h + write) & mask] = particle;
                        }
                        write++;
                    } else if (!isKnownPureParticle(particle)) {
                        unknownParticleCount--;
                    }
                }
            }
            for (int i = write; i < count; i++) {
                arr[(h + i) & mask] = null;
            }
        }
        size = write;
        if (write == 0) {
            head = 0;
            unknownParticleCount = 0;
        }
        compactEpoch++;
    }

    private void compactPrefixUnlocked(int prefixLen) {
        int count = size;
        if (count == 0 || prefixLen <= 0) {
            return;
        }
        int checkCount = Math.min(prefixLen, count);
        @Nullable BaseParticle[] arr = elements;
        int h = head;
        int write;
        if (h + count <= arr.length) {
            int checkEnd = h + checkCount;
            int totalEnd = h + count;
            int w = h;
            for (int r = h; r < checkEnd; r++) {
                BaseParticle particle = arr[r];
                if (particle == null) {
                    continue;
                }
                if (!particle.isExpired()) {
                    if (w != r) {
                        arr[w] = particle;
                    }
                    w++;
                } else if (!isKnownPureParticle(particle)) {
                    unknownParticleCount--;
                }
            }
            int tailCount = totalEnd - checkEnd;
            if (tailCount > 0) {
                if (w != checkEnd) {
                    System.arraycopy(arr, checkEnd, arr, w, tailCount);
                }
                w += tailCount;
            }
            Arrays.fill(arr, w, totalEnd, null);
            write = w - h;
        } else {
            int mask = arr.length - 1;
            write = 0;
            for (int read = 0; read < checkCount; read++) {
                BaseParticle particle = arr[(h + read) & mask];
                if (particle == null) {
                    continue;
                }
                if (!particle.isExpired()) {
                    if (write != read) {
                        arr[(h + write) & mask] = particle;
                    }
                    write++;
                } else if (!isKnownPureParticle(particle)) {
                    unknownParticleCount--;
                }
            }
            for (int read = checkCount; read < count; read++) {
                if (write != read) {
                    arr[(h + write) & mask] = arr[(h + read) & mask];
                }
                write++;
            }
            for (int i = write; i < count; i++) {
                arr[(h + i) & mask] = null;
            }
        }
        size = write;
        if (write == 0) {
            head = 0;
            unknownParticleCount = 0;
        }
        compactEpoch++;
    }

    public void drainTo(LinkedList<BaseParticle> target) {
        rwLock.writeLock().lock();
        try {
            drainUnlocked(target);
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public void drainAndRetire(Collection<BaseParticle> target) {
        rwLock.writeLock().lock();
        try {
            drainUnlocked(target);
            retired = true;
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private void drainUnlocked(Collection<BaseParticle> target) {
        int count = size;
        if (count == 0) {
            return;
        }
        @Nullable BaseParticle[] arr = elements;
        int firstEnd = Math.min(arr.length, head + count);
        for (int i = head; i < firstEnd; i++) {
            BaseParticle particle = arr[i];
            if (particle != null) {
                target.add(particle);
            }
            arr[i] = null;
        }
        int secondEnd = count - (firstEnd - head);
        for (int i = 0; i < secondEnd; i++) {
            BaseParticle particle = arr[i];
            if (particle != null) {
                target.add(particle);
            }
            arr[i] = null;
        }
        size = 0;
        head = 0;
        unknownParticleCount = 0;
        resetEpoch++;
    }

    public void loadFrom(@Nullable LinkedList<BaseParticle> source) {
        rwLock.writeLock().lock();
        try {
            clearUnlocked();
            if (source == null || source.isEmpty()) {
                return;
            }
            int incoming = source.size();
            if (incoming > elements.length) {
                elements = new BaseParticle[tableSizeFor(incoming)];
            }
            int i = 0;
            int unknown = 0;
            int skippedNulls = 0;
            for (BaseParticle particle : source) {
                if (particle == null) {
                    skippedNulls++;
                    continue;
                }
                elements[i++] = particle;
                if (!isKnownPureParticle(particle)) {
                    unknown++;
                }
            }
            head = 0;
            size = i;
            unknownParticleCount = unknown;
            resetEpoch++;
            source.clear();
            if (skippedNulls > 0) {
                DynamicParticleGroupRenderHelper.logNullParticleIgnored("ParticleRingBuffer.loadFrom", skippedNulls);
            }
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    public void clear() {
        rwLock.writeLock().lock();
        try {
            clearUnlocked();
        } finally {
            rwLock.writeLock().unlock();
        }
    }

    private void clearUnlocked() {
        if (size > 0) {
            @Nullable BaseParticle[] arr = elements;
            int firstEnd = Math.min(arr.length, head + size);
            Arrays.fill(arr, head, firstEnd, null);
            int secondEnd = size - (firstEnd - head);
            if (secondEnd > 0) {
                Arrays.fill(arr, 0, secondEnd, null);
            }
            size = 0;
        }
        head = 0;
        unknownParticleCount = 0;
        resetEpoch++;
    }

    public static boolean isParticleVisible(float px, float py, float dx, float dy,
                                            float viewMinX, float viewMinY, float viewMaxX, float viewMaxY, float margin) {
        float x = px + dx;
        float y = py + dy;
        if (Float.isNaN(x) || Float.isNaN(y)) {
            return true;
        }
        return x >= (viewMinX - margin)
                && x <= (viewMaxX + margin)
                && y >= (viewMinY - margin)
                && y <= (viewMaxY + margin);
    }

    static boolean isKnownPureParticle(@Nullable BaseParticle particle) {
        if (particle == null) {
            return false;
        }
        Class<?> type = particle.getClass();
        return type == GenericTextureParticle.class
                || type == SmoothParticle.class
                || type == SmokeParticle.class
                || type == ContrailParticle.class
                || type == DetailedSmokeParticle.class
                || type == NegativeParticle.class
                || type == NebulaParticle.class;
    }

    boolean isAllKnownPureParticles() {
        rwLock.readLock().lock();
        try {
            return unknownParticleCount == 0;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    int probeParallelAdvanceSize() {
        rwLock.readLock().lock();
        try {
            if (retired || unknownParticleCount != 0) {
                return -1;
            }
            return size;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    void beginParallelRead() {
        rwLock.readLock().lock();
    }

    void endParallelRead() {
        rwLock.readLock().unlock();
    }

    boolean isRetiredUnlocked() {
        return retired;
    }

    int sizeUnlocked() {
        return size;
    }

    boolean isAllKnownPureParticlesUnlocked() {
        return unknownParticleCount == 0;
    }

    BaseParticle getUnlocked(int logicalIndex) {
        if (logicalIndex < 0 || logicalIndex >= size) {
            throw new IndexOutOfBoundsException("index " + logicalIndex + " out of [0, " + size + ")");
        }
        BaseParticle particle = elements[(head + logicalIndex) & (elements.length - 1)];
        if (particle == null) {
            throw new IllegalStateException("ParticleRingBuffer active slot " + logicalIndex + " is null");
        }
        return particle;
    }

    BaseParticle[] snapshotUnlocked() {
        int count = size;
        BaseParticle[] snapshot = new BaseParticle[count];
        if (count == 0) {
            return snapshot;
        }
        @Nullable BaseParticle[] arr = elements;
        int firstLen = Math.min(count, arr.length - head);
        System.arraycopy(arr, head, snapshot, 0, firstLen);
        int secondLen = count - firstLen;
        if (secondLen > 0) {
            System.arraycopy(arr, 0, snapshot, firstLen, secondLen);
        }
        return snapshot;
    }

    @Nullable
    BaseParticle[] rawElements() {
        return elements;
    }

    int rawHead() {
        return head;
    }

    int capacity() {
        rwLock.readLock().lock();
        try {
            return elements.length;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    int headIndex() {
        rwLock.readLock().lock();
        try {
            return head;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    int nonNullSlotCount() {
        rwLock.readLock().lock();
        try {
            int count = 0;
            for (BaseParticle element : elements) {
                if (element != null) {
                    count++;
                }
            }
            return count;
        } finally {
            rwLock.readLock().unlock();
        }
    }

    private void grow() {
        int oldCap = elements.length;
        int newCap = oldCap << 1;
        if (newCap < 0) {
            throw new OutOfMemoryError("ParticleRingBuffer capacity overflow");
        }
        BaseParticle[] grown = new BaseParticle[newCap];
        int tailLen = oldCap - head;
        if (size <= tailLen) {
            System.arraycopy(elements, head, grown, 0, size);
        } else {
            System.arraycopy(elements, head, grown, 0, tailLen);
            System.arraycopy(elements, 0, grown, tailLen, size - tailLen);
        }
        elements = grown;
        head = 0;
    }

    private static int tableSizeFor(int cap) {
        return MathBits.nextPowerOfTwo(Math.min(cap, MathBits.MAX_POWER_OF_TWO));
    }

}
