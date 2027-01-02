package github.kasuminova.flare2d.bridge.opengl.state;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

final class GetBufferFillTest {

    @Test
    void fillIntsHandlesDirectHeapOffsetsEmptyAndBypass() {
        for (final boolean direct : new boolean[] {true, false}) {
            final IntBuffer small = allocInts(direct, 8);
            for (int i = 0; i < 8; i++) {
                small.put(i, -42);
            }
            small.position(2).limit(6);

            final AtomicReference<IntBuffer> passed = new AtomicReference<>();
            GetBufferFill.fillInts(small, 16, buf -> {
                passed.set(buf);
                assertEquals(16, buf.remaining());
                buf.put(0, 100).put(1, 200).put(2, 300).put(3, 400).put(4, 500);
            });
            assertNotSame(small, passed.get());
            assertEquals(2, small.position());
            assertEquals(6, small.limit());
            small.limit(small.capacity());
            assertEquals(-42, small.get(0));
            assertEquals(-42, small.get(1));
            assertEquals(100, small.get(2));
            assertEquals(200, small.get(3));
            assertEquals(300, small.get(4));
            assertEquals(400, small.get(5));
            assertEquals(-42, small.get(6));
            assertEquals(-42, small.get(7));

            small.position(3).limit(3);
            GetBufferFill.fillInts(small, 16, buf -> buf.put(0, 999));
            assertEquals(3, small.position());
            assertEquals(3, small.limit());
            small.limit(small.capacity());
            assertEquals(200, small.get(3));

            final IntBuffer large = allocInts(direct, 18);
            large.position(1).limit(17);
            final AtomicReference<IntBuffer> directPassed = new AtomicReference<>();
            GetBufferFill.fillInts(large, 16, buf -> {
                directPassed.set(buf);
                buf.put(buf.position(), 777);
            });
            assertSame(large, directPassed.get());
            assertEquals(1, large.position());
            assertEquals(17, large.limit());
            assertEquals(777, large.get(1));
        }
    }

    @Test
    void fillFloatsHandlesDirectHeapOffsetsEmptyAndBypass() {
        for (final boolean direct : new boolean[] {true, false}) {
            final FloatBuffer small = allocFloats(direct, 6);
            for (int i = 0; i < 6; i++) {
                small.put(i, -9.5f);
            }
            small.position(1).limit(4);

            GetBufferFill.fillFloats(small, 16, buf -> {
                assertEquals(16, buf.remaining());
                buf.put(0, 1.25f).put(1, 2.5f).put(2, 3.75f).put(3, 4.0f);
            });
            assertEquals(1, small.position());
            assertEquals(4, small.limit());
            small.limit(small.capacity());
            assertEquals(-9.5f, small.get(0));
            assertEquals(1.25f, small.get(1));
            assertEquals(2.5f, small.get(2));
            assertEquals(3.75f, small.get(3));
            assertEquals(-9.5f, small.get(4));
            assertEquals(-9.5f, small.get(5));

            small.position(2).limit(2);
            GetBufferFill.fillFloats(small, 16, buf -> buf.put(0, 88.0f));
            assertEquals(2, small.position());
            assertEquals(2, small.limit());
            small.limit(small.capacity());
            assertEquals(2.5f, small.get(2));

            final FloatBuffer large = allocFloats(direct, 16);
            final AtomicReference<FloatBuffer> passed = new AtomicReference<>();
            GetBufferFill.fillFloats(large, 16, passed::set);
            assertSame(large, passed.get());
        }
    }

    @Test
    void fillBooleansHandlesDirectHeapOffsetsEmptyAndBypass() {
        for (final boolean direct : new boolean[] {true, false}) {
            final ByteBuffer small = direct ? ByteBuffer.allocateDirect(6) : ByteBuffer.allocate(6);
            for (int i = 0; i < 6; i++) {
                small.put(i, (byte) 0x55);
            }
            small.position(2).limit(5);

            GetBufferFill.fillBooleans(small, 16, buf -> {
                assertEquals(16, buf.remaining());
                buf.put(0, (byte) 1).put(1, (byte) 0).put(2, (byte) 1).put(3, (byte) 1);
            });
            assertEquals(2, small.position());
            assertEquals(5, small.limit());
            small.limit(small.capacity());
            assertEquals((byte) 0x55, small.get(0));
            assertEquals((byte) 0x55, small.get(1));
            assertEquals((byte) 1, small.get(2));
            assertEquals((byte) 0, small.get(3));
            assertEquals((byte) 1, small.get(4));
            assertEquals((byte) 0x55, small.get(5));

            small.position(4).limit(4);
            GetBufferFill.fillBooleans(small, 16, buf -> buf.put(0, (byte) 9));
            assertEquals(4, small.position());
            assertEquals(4, small.limit());
            small.limit(small.capacity());
            assertEquals((byte) 1, small.get(4));

            final ByteBuffer large = direct ? ByteBuffer.allocateDirect(16) : ByteBuffer.allocate(16);
            final AtomicReference<ByteBuffer> passed = new AtomicReference<>();
            GetBufferFill.fillBooleans(large, 16, passed::set);
            assertSame(large, passed.get());
        }
    }

    @Test
    void fillDoublesHandlesDirectHeapOffsetsEmptyAndBypass() {
        for (final boolean direct : new boolean[] {true, false}) {
            final DoubleBuffer small = allocDoubles(direct, 5);
            for (int i = 0; i < 5; i++) {
                small.put(i, -123.75);
            }
            small.position(1).limit(3);

            GetBufferFill.fillDoubles(small, 16, buf -> {
                assertEquals(16, buf.remaining());
                buf.put(0, 11.5).put(1, 22.25).put(2, 33.125);
            });
            assertEquals(1, small.position());
            assertEquals(3, small.limit());
            small.limit(small.capacity());
            assertEquals(-123.75, small.get(0));
            assertEquals(11.5, small.get(1));
            assertEquals(22.25, small.get(2));
            assertEquals(-123.75, small.get(3));
            assertEquals(-123.75, small.get(4));

            small.position(1).limit(1);
            GetBufferFill.fillDoubles(small, 16, buf -> buf.put(0, 999.0));
            assertEquals(1, small.position());
            assertEquals(1, small.limit());
            small.limit(small.capacity());
            assertEquals(11.5, small.get(1));

            final DoubleBuffer large = allocDoubles(direct, 16);
            final AtomicReference<DoubleBuffer> passed = new AtomicReference<>();
            GetBufferFill.fillDoubles(large, 16, passed::set);
            assertSame(large, passed.get());
        }
    }

    @Test
    void fillLongsHandlesDirectHeapOffsetsEmptyAndBypass() {
        for (final boolean direct : new boolean[] {true, false}) {
            final LongBuffer small = allocLongs(direct, 5);
            for (int i = 0; i < 5; i++) {
                small.put(i, -9999999999L);
            }
            small.position(1).limit(4);

            GetBufferFill.fillLongs(small, 16, buf -> {
                assertEquals(16, buf.remaining());
                buf.put(0, 0x1000000000000001L)
                        .put(1, 0x2000000000000002L)
                        .put(2, 0x3000000000000003L)
                        .put(3, 0x4000000000000004L);
            });
            assertEquals(1, small.position());
            assertEquals(4, small.limit());
            small.limit(small.capacity());
            assertEquals(-9999999999L, small.get(0));
            assertEquals(0x1000000000000001L, small.get(1));
            assertEquals(0x2000000000000002L, small.get(2));
            assertEquals(0x3000000000000003L, small.get(3));
            assertEquals(-9999999999L, small.get(4));

            small.position(2).limit(2);
            GetBufferFill.fillLongs(small, 16, buf -> buf.put(0, 123456L));
            assertEquals(2, small.position());
            assertEquals(2, small.limit());
            small.limit(small.capacity());
            assertEquals(0x2000000000000002L, small.get(2));

            final LongBuffer large = allocLongs(direct, 16);
            final AtomicReference<LongBuffer> passed = new AtomicReference<>();
            GetBufferFill.fillLongs(large, 16, passed::set);
            assertSame(large, passed.get());
        }
    }

    @Test
    void stagingIsZeroedBetweenCallsAndAcrossViews() {
        final LongBuffer dirty = LongBuffer.allocate(4);
        GetBufferFill.fillLongs(dirty, 16, buf -> {
            for (int i = 0; i < 16; i++) {
                buf.put(i, -1L);
            }
        });

        final IntBuffer ints = IntBuffer.allocate(4);
        for (int i = 0; i < 4; i++) {
            ints.put(i, 12345);
        }
        GetBufferFill.fillInts(ints, 16, buf -> buf.put(0, 77));
        assertEquals(77, ints.get(0));
        assertEquals(0, ints.get(1));
        assertEquals(0, ints.get(2));
        assertEquals(0, ints.get(3));

        final ByteBuffer bools = ByteBuffer.allocate(4);
        for (int i = 0; i < 4; i++) {
            bools.put(i, (byte) 9);
        }
        GetBufferFill.fillBooleans(bools, 16, buf -> buf.put(0, (byte) 1));
        assertEquals((byte) 1, bools.get(0));
        assertEquals((byte) 0, bools.get(1));
        assertEquals((byte) 0, bools.get(2));
        assertEquals((byte) 0, bools.get(3));

        final DoubleBuffer doubles = DoubleBuffer.allocate(3);
        GetBufferFill.fillDoubles(doubles, 16, buf -> buf.put(0, 4.5));
        assertEquals(4.5, doubles.get(0));
        assertEquals(0.0, doubles.get(1));
        assertEquals(0.0, doubles.get(2));
    }

    @Test
    void rejectsUnsupportedStagingMinElements() {
        final IntBuffer small = IntBuffer.allocate(4);
        assertThrows(IllegalArgumentException.class,
                () -> GetBufferFill.fillInts(small, 17, buf -> {}));
    }

    private static IntBuffer allocInts(final boolean direct, final int capacity) {
        return direct
                ? ByteBuffer.allocateDirect(capacity * Integer.BYTES).order(ByteOrder.nativeOrder()).asIntBuffer()
                : IntBuffer.allocate(capacity);
    }

    private static FloatBuffer allocFloats(final boolean direct, final int capacity) {
        return direct
                ? ByteBuffer.allocateDirect(capacity * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
                : FloatBuffer.allocate(capacity);
    }

    private static DoubleBuffer allocDoubles(final boolean direct, final int capacity) {
        return direct
                ? ByteBuffer.allocateDirect(capacity * Double.BYTES).order(ByteOrder.nativeOrder()).asDoubleBuffer()
                : DoubleBuffer.allocate(capacity);
    }

    private static LongBuffer allocLongs(final boolean direct, final int capacity) {
        return direct
                ? ByteBuffer.allocateDirect(capacity * Long.BYTES).order(ByteOrder.nativeOrder()).asLongBuffer()
                : LongBuffer.allocate(capacity);
    }

}
