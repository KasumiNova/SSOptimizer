package github.kasuminova.flare2d.bench;

import org.lwjgl.opengl.ARBTimerQuery;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GLCapabilities;

import java.util.Arrays;

/**
 * 延迟读取的 4 槽 {@code GL_TIME_ELAPSED} 硬件 GPU 计时环，避免逐帧同步停顿流水线。
 */
public final class GpuTimerRing implements AutoCloseable {

    private static final int RING_SIZE = 4;

    private final boolean   supported;
    private final boolean   useCoreGl33;
    private final int[]     queryIds;
    private final boolean[] inFlight;

    private int     cursor;
    private long[]  samples;
    private int     sampleCount;
    private boolean queryActive;
    private boolean closed;

    public GpuTimerRing(final GLCapabilities caps, final int expectedSamples) {
        this.useCoreGl33 = caps.OpenGL33;
        this.supported = this.useCoreGl33 || caps.GL_ARB_timer_query;
        this.queryIds = new int[RING_SIZE];
        this.inFlight = new boolean[RING_SIZE];
        this.samples = new long[Math.max(16, expectedSamples)];
        if (supported) {
            for (int i = 0; i < RING_SIZE; i++) {
                queryIds[i] = GL15.glGenQueries();
            }
        }
    }

    public boolean isSupported() {
        return supported;
    }

    public void reset(final int expectedSamples) {
        drain();
        sampleCount = 0;
        if (samples.length < expectedSamples) {
            samples = new long[expectedSamples];
        }
    }

    public void beginFrame() {
        if (!supported) {
            return;
        }
        if (inFlight[cursor]) {
            collectSlot(cursor);
        }
        GL15.glBeginQuery(GL33.GL_TIME_ELAPSED, queryIds[cursor]);
        queryActive = true;
    }

    public void endFrame() {
        if (!supported || !queryActive) {
            return;
        }
        GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
        queryActive = false;
        inFlight[cursor] = true;
        cursor = (cursor + 1) % RING_SIZE;
    }

    public long[] finishAndCollect() {
        drain();
        return Arrays.copyOf(samples, sampleCount);
    }

    private void drain() {
        if (!supported) {
            return;
        }
        if (queryActive) {
            GL15.glEndQuery(GL33.GL_TIME_ELAPSED);
            queryActive = false;
            inFlight[cursor] = true;
            cursor = (cursor + 1) % RING_SIZE;
        }
        for (int i = 0; i < RING_SIZE; i++) {
            final int slot = (cursor + i) % RING_SIZE;
            if (inFlight[slot]) {
                collectSlot(slot);
            }
        }
    }

    private void collectSlot(final int slot) {
        final long elapsedNs = useCoreGl33
                ? GL33.glGetQueryObjectui64(queryIds[slot], GL15.GL_QUERY_RESULT)
                : ARBTimerQuery.glGetQueryObjectui64(queryIds[slot], GL15.GL_QUERY_RESULT);
        inFlight[slot] = false;
        if (sampleCount == samples.length) {
            samples = Arrays.copyOf(samples, samples.length * 2);
        }
        samples[sampleCount++] = elapsedNs;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        if (supported) {
            drain();
            for (final int id : queryIds) {
                if (id != 0) {
                    GL15.glDeleteQueries(id);
                }
            }
        }
    }

}
