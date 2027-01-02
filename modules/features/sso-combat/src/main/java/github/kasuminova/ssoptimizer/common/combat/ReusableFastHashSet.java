package github.kasuminova.ssoptimizer.common.combat;

import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;

import java.io.IOException;
import java.io.NotSerializableException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.RandomAccess;
import java.util.Spliterator;
import java.util.function.Consumer;

/**
 * 继承 {@link HashSet} 以满足目标字节码栈类型要求，实际数据由 fastutil {@link ObjectOpenHashSet} 存储。
 * 父类构造传入容量 0，避免为其未使用的 {@code HashMap} 分配内部数组。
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

    public void clearAndTrim(final int maxRetainedElements) {
        delegate.clear();
        delegate.trim(maxRetainedElements);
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

    private void writeObject(final ObjectOutputStream out) throws IOException {
        throw new NotSerializableException(ReusableFastHashSet.class.getName());
    }

    private void readObject(final ObjectInputStream in) throws IOException {
        throw new NotSerializableException(ReusableFastHashSet.class.getName());
    }

}
