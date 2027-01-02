package github.kasuminova.ssoptimizer.common.render.contrail;

import org.jspecify.annotations.Nullable;

import java.util.AbstractList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.RandomAccess;

public final class ContrailSegmentStore extends AbstractList<Object> implements RandomAccess {

    private static final int INITIAL_CAPACITY = 8;

    private @Nullable Object[] elements;

    private int size;

    public ContrailSegmentStore() {
        this(INITIAL_CAPACITY);
    }

    public ContrailSegmentStore(int initialCapacity) {
        if (initialCapacity < 1) {
            throw new IllegalArgumentException("initial capacity must be >= 1: " + initialCapacity);
        }
        this.elements = new Object[initialCapacity];
    }

    @Override
    public Object get(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException("index " + index + " out of [0, " + size + ")");
        }
        Object item = elements[index];
        if (item == null) {
            throw new IllegalStateException("ContrailSegmentStore slot " + index + " is null");
        }
        return item;
    }

    @Override
    public int size() {
        return size;
    }

    @Nullable
    Object[] rawElements() {
        return elements;
    }

    @Override
    public boolean add(Object element) {
        if (size == elements.length) {
            grow();
        }
        elements[size++] = element;
        return true;
    }

    @Override
    public Object remove(int index) {
        if (index < 0 || index >= size) {
            throw new IndexOutOfBoundsException("index " + index + " out of [0, " + size + ")");
        }
        Object removed = elements[index];
        int moved = size - index - 1;
        if (moved > 0) {
            System.arraycopy(elements, index + 1, elements, index, moved);
        }
        elements[--size] = null;
        if (removed == null) {
            throw new IllegalStateException("ContrailSegmentStore slot " + index + " is null");
        }
        return removed;
    }

    /**
     * 一次性移除头部 {@code count} 个过期段，避免循环单步移除导致的多次数组搬移。
     */
    public void removeHead(int count) {
        if (count <= 0) {
            return;
        }
        if (count > size) {
            throw new IndexOutOfBoundsException("removeHead count " + count + " > size " + size);
        }
        int remaining = size - count;
        if (remaining > 0) {
            System.arraycopy(elements, count, elements, 0, remaining);
        }
        Arrays.fill(elements, remaining, size, null);
        size = remaining;
    }

    private void grow() {
        int newCapacity = elements.length + (elements.length >> 1);
        @Nullable Object[] grown = new Object[newCapacity];
        System.arraycopy(elements, 0, grown, 0, size);
        elements = grown;
    }

    @Override
    public Iterator<Object> iterator() {
        return super.iterator();
    }

}
