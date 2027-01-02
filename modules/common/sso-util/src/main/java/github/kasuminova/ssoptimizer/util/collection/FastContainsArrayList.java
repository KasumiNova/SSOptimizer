package github.kasuminova.ssoptimizer.util.collection;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.ObjectInputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * 带引用计数索引的 {@link ArrayList}，提供 O(1) 无锁并发读安全的 {@link #contains(Object)} 成员判定，
 * 并保持与标准 {@link ArrayList} 一致的 {@code equals}/{@code hashCode}、重复元素及 {@code null} 语义。
 * 写操作需由调用方按单线程或外部同步方式访问；{@link #subList(int, int)} 返回只读视图，禁止通过子列表修改底层列表。
 */
public final class FastContainsArrayList<E extends @Nullable Object> extends ArrayList<E> {

    private static final long serialVersionUID = 1L;

    private transient volatile ConcurrentHashMap<Object, AtomicInteger> counts;

    private transient volatile int nullCount;
    private transient volatile int trackedSize;

    public FastContainsArrayList() {
        super();
        this.counts = new ConcurrentHashMap<>();
    }

    public FastContainsArrayList(final int initialCapacity) {
        super(initialCapacity);
        this.counts = new ConcurrentHashMap<>(Math.max(initialCapacity, 4));
    }

    public FastContainsArrayList(final Collection<? extends E> c) {
        super(c);
        this.counts = new ConcurrentHashMap<>(Math.max(size(), 4));
        rebuildCounts();
    }

    @Override
    public boolean contains(final @Nullable Object o) {
        if (trackedSize == 0) {
            return false;
        }
        if (o == null) {
            return nullCount > 0;
        }
        final AtomicInteger count = counts.get(o);
        return count != null && count.get() > 0;
    }

    @Override
    public boolean add(final E e) {
        super.add(e);
        increment(e);
        return true;
    }

    @Override
    public void add(final int index, final E element) {
        super.add(index, element);
        increment(element);
    }

    @Override
    public boolean addAll(final Collection<? extends E> c) {
        final int before = size();
        final boolean changed = super.addAll(c);
        if (changed) {
            for (int i = before, end = size(); i < end; i++) {
                increment(get(i));
            }
        }
        return changed;
    }

    @Override
    public boolean addAll(final int index, final Collection<? extends E> c) {
        final int before = size();
        final boolean changed = super.addAll(index, c);
        if (changed) {
            final int added = size() - before;
            for (int i = index, end = index + added; i < end; i++) {
                increment(get(i));
            }
        }
        return changed;
    }

    @Override
    public E set(final int index, final E element) {
        final E prev = super.set(index, element);
        decrement(prev);
        increment(element);
        return prev;
    }

    @Override
    public E remove(final int index) {
        final E removed = super.remove(index);
        decrement(removed);
        return removed;
    }

    @Override
    public boolean remove(final @Nullable Object o) {
        if (isEmpty() || !contains(o)) {
            return false;
        }
        final boolean removed = super.remove(o);
        if (removed) {
            decrement(o);
        }
        return removed;
    }

    @Override
    public void clear() {
        super.clear();
        trackedSize = 0;
        nullCount = 0;
        counts = new ConcurrentHashMap<>();
    }

    @Override
    protected void removeRange(final int fromIndex, final int toIndex) {
        final int currentSize = size();
        if (fromIndex >= 0 && toIndex <= currentSize && fromIndex < toIndex) {
            for (int i = fromIndex; i < toIndex; i++) {
                decrement(get(i));
            }
        }
        super.removeRange(fromIndex, toIndex);
    }

    @Override
    public boolean removeAll(final Collection<?> c) {
        final int prevModCount = modCount;
        try {
            return super.removeAll(c);
        } finally {
            if (modCount != prevModCount) {
                rebuildCounts();
            }
        }
    }

    @Override
    public boolean retainAll(final Collection<?> c) {
        final int prevModCount = modCount;
        try {
            return super.retainAll(c);
        } finally {
            if (modCount != prevModCount) {
                rebuildCounts();
            }
        }
    }

    @Override
    public boolean removeIf(final Predicate<? super E> filter) {
        final int prevModCount = modCount;
        try {
            return super.removeIf(filter);
        } finally {
            if (modCount != prevModCount) {
                rebuildCounts();
            }
        }
    }

    @Override
    public void replaceAll(final UnaryOperator<E> operator) {
        if (isEmpty()) {
            super.replaceAll(operator);
            return;
        }
        try {
            super.replaceAll(operator);
        } finally {
            rebuildCounts();
        }
    }

    @Override
    public List<E> subList(final int fromIndex, final int toIndex) {
        return Collections.unmodifiableList(super.subList(fromIndex, toIndex));
    }

    @Override
    public Object clone() {
        return new FastContainsArrayList<>(this);
    }

    private void increment(final @Nullable Object item) {
        if (item == null) {
            nullCount++;
            trackedSize++;
            return;
        }
        final ConcurrentHashMap<Object, AtomicInteger> map = counts;
        final AtomicInteger existing = map.get(item);
        if (existing != null) {
            existing.incrementAndGet();
        } else {
            map.put(item, new AtomicInteger(1));
        }
        trackedSize++;
    }

    private void decrement(final @Nullable Object item) {
        if (item == null) {
            if (nullCount > 0) {
                nullCount--;
            }
            if (trackedSize > 0) {
                trackedSize--;
            }
            return;
        }
        final ConcurrentHashMap<Object, AtomicInteger> map = counts;
        final AtomicInteger existing = map.get(item);
        if (existing != null && existing.decrementAndGet() <= 0) {
            map.remove(item, existing);
        }
        if (trackedSize > 0) {
            trackedSize--;
        }
    }

    private void rebuildCounts() {
        final int n = size();
        final ConcurrentHashMap<Object, AtomicInteger> rebuilt = new ConcurrentHashMap<>(Math.max(n, 4));
        int newNullCount = 0;
        for (int i = 0; i < n; i++) {
            final E item = get(i);
            if (item == null) {
                newNullCount++;
            } else {
                final AtomicInteger existing = rebuilt.get(item);
                if (existing != null) {
                    existing.incrementAndGet();
                } else {
                    rebuilt.put(item, new AtomicInteger(1));
                }
            }
        }
        this.counts = rebuilt;
        this.nullCount = newNullCount;
        this.trackedSize = n;
    }

    private void readObject(final ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        this.counts = new ConcurrentHashMap<>(Math.max(size(), 4));
        rebuildCounts();
    }

}
