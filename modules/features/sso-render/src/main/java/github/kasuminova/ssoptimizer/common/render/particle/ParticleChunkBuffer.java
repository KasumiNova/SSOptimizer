package github.kasuminova.ssoptimizer.common.render.particle;

import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.particle.ParticleParameters.Kind;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

/**
 * 仅在当前任务所属工作线程内写入，屏障结束后由主线程按段顺序读取与归还。
 */
public final class ParticleChunkBuffer {

    private static final int INITIAL_SEGMENTS = 4;

    private @Nullable Kind kind;
    private boolean        aborted;
    private boolean        encoded;

    private @Nullable ParticleParameters[] segments;
    private @Nullable CommandSegment[]     encodedSegments;

    private int[] blendSrcs  = new int[INITIAL_SEGMENTS];
    private int[] blendDsts  = new int[INITIAL_SEGMENTS];
    private int[] lastColors = new int[INITIAL_SEGMENTS];
    private int   segmentCount;
    private int   currentSrc = -1;
    private int   currentDst = -1;

    public ParticleChunkBuffer() {
        this.segments = new ParticleParameters[INITIAL_SEGMENTS];
        this.encodedSegments = new CommandSegment[INITIAL_SEGMENTS];
    }

    void reset(Kind expectedKind) {
        releaseAll();
        this.kind = expectedKind;
        this.aborted = false;
        this.encoded = false;
        this.currentSrc = -1;
        this.currentDst = -1;
    }

    void abortAndRelease() {
        releaseAll();
        this.aborted = true;
    }

    void releaseAll() {
        for (int i = 0; i < segmentCount; i++) {
            ParticleParameters seg = segments[i];
            if (seg != null) {
                seg.release();
                segments[i] = null;
            }
            CommandSegment cmd = encodedSegments[i];
            if (cmd != null) {
                cmd.release();
                encodedSegments[i] = null;
            }
        }
        segmentCount = 0;
        encoded = false;
        currentSrc = -1;
        currentDst = -1;
    }

    boolean isAborted() {
        return aborted;
    }

    boolean isEncoded() {
        return encoded;
    }

    int segmentCount() {
        return segmentCount;
    }

    /**
     * 在工作线程将本块全部非空参数段直接展开编码为只读 {@link CommandSegment}，并立刻归还参数缓冲。
     */
    void encodeAllInWorker(final RenderPipeline pipeline, final @Nullable BlendMode fixedBlend) {
        for (int i = 0; i < segmentCount; i++) {
            final ParticleParameters seg = segments[i];
            segments[i] = null;
            if (seg == null) {
                continue;
            }
            try {
                if (seg.isEmpty()) {
                    continue;
                }
                lastColors[i] = seg.lastColorRgba();
                final BlendMode blend = fixedBlend != null
                        ? fixedBlend
                        : ParticleBatchGl.resolveBlendMode(blendSrcs[i], blendDsts[i]);
                encodedSegments[i] = ParticleBatchGl.encodePureDrawSegment(pipeline, blend, seg);
            } finally {
                seg.release();
            }
        }
        encoded = true;
    }

    @Nullable
    ParticleParameters takeSegment(int index) {
        ParticleParameters seg = segments[index];
        segments[index] = null;
        return seg;
    }

    @Nullable
    CommandSegment takeEncodedSegment(int index) {
        CommandSegment seg = encodedSegments[index];
        encodedSegments[index] = null;
        return seg;
    }

    int lastColor(int index) {
        return lastColors[index];
    }

    int blendSrc(int index) {
        return blendSrcs[index];
    }

    int blendDst(int index) {
        return blendDsts[index];
    }

    public void addSmooth(int color, float x, float y, float size) {
        writableFixedBlend().axis(color, x, y, size);
    }

    public void addNegative(int color, float x, float y, float size) {
        writableFixedBlend().axis(color, x, y, size);
    }

    public void addSmoke(int color, float x, float y, float angle, float offsetX, float offsetY, float size) {
        writableFixedBlend().smoke(color, x, y, angle, offsetX, offsetY, size);
    }

    public void addGeneric(int color, int blendSrc, int blendDst,
                           float x, float y, float angle, float offsetX, float offsetY,
                           float width, float height, float tw, float th, int renderCount) {
        if (renderCount <= 0) {
            return;
        }
        for (int first = 0; first < renderCount;) {
            ParticleParameters params = writableWithBlend(blendSrc, blendDst);
            int count = Math.min(renderCount - first, ParticleBatchHelper.MAX_PARTICLES - params.quadCount());
            params.generic(color, x, y, angle, offsetX, offsetY, width, height, tw, th, first, count);
            first += count;
        }
    }

    public void addNebula(int color, int blendSrc, int blendDst,
                          float x, float y, float angle, float offsetX, float offsetY,
                          float width, float height, float u0, float v0, float u1, float v1) {
        writableWithBlend(blendSrc, blendDst).nebula(
                color, x, y, angle, offsetX, offsetY, width, height, u0, v0, u1, v1);
    }

    private ParticleParameters writableFixedBlend() {
        if (segmentCount > 0) {
            ParticleParameters last = segments[segmentCount - 1];
            if (last != null && last.quadCount() < ParticleBatchHelper.MAX_PARTICLES) {
                return last;
            }
        }
        return appendSegment(-1, -1);
    }

    private ParticleParameters writableWithBlend(int blendSrc, int blendDst) {
        if (segmentCount > 0 && currentSrc == blendSrc && currentDst == blendDst) {
            ParticleParameters last = segments[segmentCount - 1];
            if (last != null && last.quadCount() < ParticleBatchHelper.MAX_PARTICLES) {
                return last;
            }
        }
        currentSrc = blendSrc;
        currentDst = blendDst;
        return appendSegment(blendSrc, blendDst);
    }

    private ParticleParameters appendSegment(int blendSrc, int blendDst) {
        if (segmentCount == segments.length) {
            int next = segments.length << 1;
            segments = Arrays.copyOf(segments, next);
            encodedSegments = Arrays.copyOf(encodedSegments, next);
            blendSrcs = Arrays.copyOf(blendSrcs, next);
            blendDsts = Arrays.copyOf(blendDsts, next);
            lastColors = Arrays.copyOf(lastColors, next);
        }
        final Kind currentKind = this.kind;
        if (currentKind == null) {
            throw new IllegalStateException("ParticleChunkBuffer used before reset");
        }
        ParticleParameters params = currentKind.acquire();
        segments[segmentCount] = params;
        blendSrcs[segmentCount] = blendSrc;
        blendDsts[segmentCount] = blendDst;
        segmentCount++;
        return params;
    }

}
