package github.kasuminova.ssoptimizer.common.render.engine;

import com.fs.graphics.particle.BaseParticle;

import java.util.Arrays;
import java.util.LinkedList;

/**
 * 紧凑环形粒子容器：用 2 的幂数组承载 {@link BaseParticle}，
 * 达到上限时 O(1) 覆盖最旧元素，推进时单遍原地双指针紧缩并释放过期槽位引用。
 */
public final class ParticleRingBuffer {

    private static final int DEFAULT_INITIAL_CAPACITY = 16;

    private BaseParticle[] elements;
    private int head;
    private int size;

    public ParticleRingBuffer() {
        this(DEFAULT_INITIAL_CAPACITY);
    }

    public ParticleRingBuffer(int initialCapacity) {
        int cap = tableSizeFor(Math.max(1, initialCapacity));
        this.elements = new BaseParticle[cap];
    }

    public int size() {
        return size;
    }

    public boolean isEmpty() {
        return size == 0;
    }

    public BaseParticle get(int logicalIndex) {
        if (logicalIndex < 0 || logicalIndex >= size) {
            throw new IndexOutOfBoundsException("index " + logicalIndex + " out of [0, " + size + ")");
        }
        return elements[(head + logicalIndex) & (elements.length - 1)];
    }

    public void add(BaseParticle particle, int limit) {
        if (limit <= 0) {
            clear();
            return;
        }
        int mask = elements.length - 1;
        if (size >= limit && size > 0) {
            elements[head] = null;
            head = (head + 1) & mask;
            size--;
        }
        if (size == elements.length) {
            grow();
            mask = elements.length - 1;
        }
        elements[(head + size) & mask] = particle;
        size++;
    }

    /**
     * 单遍原地推进并紧缩：保留未过期粒子的相对顺序，释放过期槽位引用。
     */
    public void advance(float amount) {
        int count = size;
        if (count == 0) {
            return;
        }
        BaseParticle[] arr = elements;
        int mask = arr.length - 1;
        int h = head;
        int write = 0;
        for (int read = 0; read < count; read++) {
            int readIdx = (h + read) & mask;
            BaseParticle particle = arr[readIdx];
            particle.advance(amount);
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
        size = write;
        if (write == 0) {
            head = 0;
        }
    }

    /** 按逻辑顺序将全部元素迁出至目标 {@link LinkedList} 并清空当前缓冲。 */
    public void drainTo(LinkedList<BaseParticle> target) {
        int count = size;
        if (count == 0) {
            return;
        }
        BaseParticle[] arr = elements;
        int mask = arr.length - 1;
        int h = head;
        for (int i = 0; i < count; i++) {
            int idx = (h + i) & mask;
            target.add(arr[idx]);
            arr[idx] = null;
        }
        size = 0;
        head = 0;
    }

    /** 从 {@link LinkedList} 一次性载入全部粒子并清空源列表。 */
    public void loadFrom(LinkedList<BaseParticle> source) {
        clear();
        if (source == null || source.isEmpty()) {
            return;
        }
        int incoming = source.size();
        if (incoming > elements.length) {
            elements = new BaseParticle[tableSizeFor(incoming)];
        }
        int i = 0;
        for (BaseParticle particle : source) {
            elements[i++] = particle;
        }
        head = 0;
        size = i;
        source.clear();
    }

    public void clear() {
        if (size > 0) {
            BaseParticle[] arr = elements;
            int mask = arr.length - 1;
            int h = head;
            for (int i = 0; i < size; i++) {
                arr[(h + i) & mask] = null;
            }
            size = 0;
        }
        head = 0;
    }

    /**
     * 判断世界空间粒子是否落在带保守边距的视口包围盒内；坐标含 NaN 时保守保留可见。
     */
    public static boolean isParticleVisible(
            float px, float py, float dx, float dy,
            float viewMinX, float viewMinY, float viewMaxX, float viewMaxY, float margin
    ) {
        float x = px + dx;
        float y = py + dy;
        if (!(x == x && y == y)) {
            return true;
        }
        return x >= (viewMinX - margin)
                && x <= (viewMaxX + margin)
                && y >= (viewMinY - margin)
                && y <= (viewMaxY + margin);
    }

    int capacity() {
        return elements.length;
    }

    int headIndex() {
        return head;
    }

    int nonNullSlotCount() {
        int count = 0;
        for (BaseParticle element : elements) {
            if (element != null) {
                count++;
            }
        }
        return count;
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
        Arrays.fill(elements, null);
        elements = grown;
        head = 0;
    }

    private static int tableSizeFor(int cap) {
        int n = Integer.highestOneBit(cap - 1) << 1;
        if (n <= 0) {
            return (cap <= 1) ? 1 : (1 << 30);
        }
        return n;
    }
}
