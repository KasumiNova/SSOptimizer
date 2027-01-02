package github.kasuminova.ssoptimizer.common.loading.spec;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Spliterator;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * 继承 {@link ArrayList} 以兼容原版字节码局部类型，底层委托 {@link LinkedHashSet}
 * 实现 O(1) 删除并保留原始遍历顺序。
 */
public final class FastRemovalIdList extends ArrayList<String> {

    private static final long serialVersionUID = 1L;

    private final LinkedHashSet<String> backing;

    public FastRemovalIdList(final Collection<String> source) {
        super(0);
        Objects.requireNonNull(source, "source");
        final int capacity = Math.max(16, (int) (source.size() / 0.75f) + 1);
        this.backing = new LinkedHashSet<>(capacity);
        this.backing.addAll(source);
    }

    @Override
    public boolean remove(final Object o) {
        return backing.remove(o);
    }

    @Override
    public boolean contains(final Object o) {
        return backing.contains(o);
    }

    @Override
    public int size() {
        return backing.size();
    }

    @Override
    public boolean isEmpty() {
        return backing.isEmpty();
    }

    @Override
    public Iterator<String> iterator() {
        return backing.iterator();
    }

    @Override
    public boolean add(final String element) {
        return backing.add(element);
    }

    @Override
    public void clear() {
        backing.clear();
    }

    @Override
    public void forEach(final Consumer<? super String> action) {
        backing.forEach(action);
    }

    @Override
    public Object[] toArray() {
        return backing.toArray();
    }

    @Override
    public <T> T[] toArray(final T[] a) {
        return backing.toArray(a);
    }

    @Override
    public Spliterator<String> spliterator() {
        return backing.spliterator();
    }

    @Override
    public boolean containsAll(final Collection<?> c) {
        return backing.containsAll(c);
    }

    @Override
    public boolean removeAll(final Collection<?> c) {
        return backing.removeAll(c);
    }

    @Override
    public boolean retainAll(final Collection<?> c) {
        return backing.retainAll(c);
    }

    @Override
    public boolean removeIf(final Predicate<? super String> filter) {
        return backing.removeIf(filter);
    }

}
