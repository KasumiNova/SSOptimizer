package github.kasuminova.ssoptimizer.common.combat;

import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;

import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.RandomAccess;
import java.util.Spliterator;
import java.util.function.Consumer;

/**
 * 兼容 {@link HashSet} 字节码栈类型、底层由 fastutil {@link ObjectOpenHashSet} 承载的可复用集合。
 * 父类以容量 0 延迟初始化不分配 {@code HashMap$Node[]}，复用期间 {@code clear()} 与 {@code add/addAll} 零节点分配。
 */
public final class ReusableFastHashSet extends HashSet<Object> {
    private static final long serialVersionUID = 1L;

    private final ObjectOpenHashSet<Object> delegate;

    public ReusableFastHashSet(final int expected) {
        super(0);
        this.delegate = new ObjectOpenHashSet<>(expected);
    }

    @Override
    public boolean add(final Object o) {
        return delegate.add(o);
    }

    @Override
    public boolean addAll(final Collection<?> c) {
        if (c instanceof RandomAccess && c instanceof List<?> list) {
            boolean modified = false;
            for (int i = 0, n = list.size(); i < n; i++) {
                if (delegate.add(list.get(i))) {
                    modified = true;
                }
            }
            return modified;
        }
        return delegate.addAll(c);
    }

    @Override
    public boolean contains(final Object o) {
        return delegate.contains(o);
    }

    @Override
    public boolean remove(final Object o) {
        return delegate.remove(o);
    }

    @Override
    public int size() {
        return delegate.size();
    }

    @Override
    public boolean isEmpty() {
        return delegate.isEmpty();
    }

    @Override
    public Iterator<Object> iterator() {
        return delegate.iterator();
    }

    @Override
    public void clear() {
        delegate.clear();
    }

    public void clearAndTrim(final int maxRetainedCapacity) {
        delegate.clear();
        delegate.trim(maxRetainedCapacity);
    }

    @Override
    public Spliterator<Object> spliterator() {
        return delegate.spliterator();
    }

    @Override
    public void forEach(final Consumer<? super Object> action) {
        delegate.forEach(action);
    }

    @Override
    public Object[] toArray() {
        return delegate.toArray();
    }

    @Override
    public <T> T[] toArray(final T[] a) {
        return delegate.toArray(a);
    }

    @Override
    public Object clone() {
        return new HashSet<>(delegate);
    }
}
