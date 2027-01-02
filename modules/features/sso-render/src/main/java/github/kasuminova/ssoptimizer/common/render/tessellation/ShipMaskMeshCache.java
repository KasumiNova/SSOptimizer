package github.kasuminova.ssoptimizer.common.render.tessellation;

import com.fs.starfarer.combat.Bounds;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.command.CommandEncoder;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.pipeline.PrimitiveTopology;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.common.render.Standard2DPipelines;
import github.kasuminova.ssoptimizer.util.geometry.EarClippingTriangulator;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.util.glu.GLU;
import org.lwjgl.util.glu.GLUtessellatorCallbackAdapter;
import org.lwjgl.util.glu.tessellation.GLUtessellatorImpl;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

public final class ShipMaskMeshCache {

    @FunctionalInterface
    interface PolygonTriangulator {

        float @Nullable [] triangulate(float[] xy, int vertexCount);

    }

    private static final ShipMaskMeshCache INSTANCE = new ShipMaskMeshCache(new EarClippingTriangulator()::triangulate, true);

    private static final Logger LOGGER           = Logger.getLogger(ShipMaskMeshCache.class);
    private static final long   WARN_INTERVAL_NS = 10_000_000_000L;

    private static final int     SHARED_CONTOUR_CACHE_MAX = 512;
    private static final float[] EMPTY_TRIANGLES          = new float[0];
    private static final int     GL_TRIANGLES_MODE        = PrimitiveTopology.TRIANGLES.glMode();

    private final PolygonTriangulator triangulator;

    private final boolean shareByContour;

    private final WeakHashMap<Bounds, CachedMesh>    cache = new WeakHashMap<>();
    private final @Nullable Map<ContourKey, float[]> sharedContourCache;

    ShipMaskMeshCache(final PolygonTriangulator triangulator) {
        this(triangulator, false);
    }

    ShipMaskMeshCache(final PolygonTriangulator triangulator, final boolean shareByContour) {
        this.triangulator = triangulator;
        this.shareByContour = shareByContour;
        this.sharedContourCache = shareByContour
                ? new LinkedHashMap<>(64, 0.75f, true) {

                    @Override
                    protected boolean removeEldestEntry(final Map.Entry<ContourKey, float[]> eldest) {
                        return size() > SHARED_CONTOUR_CACHE_MAX;
                    }

                }
                : null;
    }

    public static void render(final Bounds bounds, final float r, final float g, final float b) {
        final CachedMesh mesh = INSTANCE.capture(bounds);
        final float[] triangles = mesh.resolve();
        if (triangles == null) {
            mesh.warnings.warn((mesh.contour.length >>> 1) - 1);
            return;
        }
        if (triangles.length != 0) {
            submitTriangles(triangles, r, g, b);
        }
    }

    /**
     * 线程安全地解析并缓存多边形蒙版三角形数组（x, y 交替存放）；解析失败返回 null。
     */
    public static float @Nullable [] resolveTriangles(final @Nullable Bounds bounds) {
        if (bounds == null) {
            return EMPTY_TRIANGLES;
        }
        final CachedMesh mesh = INSTANCE.capture(bounds);
        final float[] triangles = mesh.resolve();
        if (triangles == null) {
            mesh.warnings.warn((mesh.contour.length >>> 1) - 1);
        }
        return triangles;
    }

    /**
     * 将局部轮廓三角形按世界原点与旋转角直接写入指定 {@link CommandEncoder}。
     */
    public static void encodeTrianglesTransformed(final CommandEncoder encoder,
                                                  final RenderPipeline pipeline,
                                                  final BlendMode blend,
                                                  final float @Nullable [] triangles,
                                                  final float originX,
                                                  final float originY,
                                                  final float angleDeg,
                                                  final int abgr) {
        if (triangles == null || triangles.length < 6) {
            return;
        }
        final int vertexCount = triangles.length >>> 1;
        final int maxVerticesPerDraw = Math.max(3,
                (Standard2DPipelines.maxDrawBytes() / Standard2DPipelines.POS_COLOR_VERTEX_BYTES / 3) * 3);
        final float cos;
        final float sin;
        if (angleDeg == 0.0f) {
            cos = 1.0f;
            sin = 0.0f;
        } else {
            final double rad = Math.toRadians(angleDeg);
            cos = (float) Math.cos(rad);
            sin = (float) Math.sin(rad);
        }
        int offsetVertex = 0;
        while (offsetVertex < vertexCount) {
            final int batchVertices = Math.min(vertexCount - offsetVertex, maxVerticesPerDraw);
            final int startFloat = offsetVertex * 2;
            encoder.drawArrays(pipeline, blend, 0, batchVertices, (dst, off) -> {
                for (int i = 0; i < batchVertices; i++) {
                    final int dstPos = off + i * Standard2DPipelines.POS_COLOR_VERTEX_BYTES;
                    final int srcPos = startFloat + i * 2;
                    final float lx = triangles[srcPos];
                    final float ly = triangles[srcPos + 1];
                    dst.putFloat(dstPos, originX + lx * cos - ly * sin);
                    dst.putFloat(dstPos + 4, originY + lx * sin + ly * cos);
                    dst.putInt(dstPos + 8, abgr);
                }
            });
            offsetVertex += batchVertices;
        }
    }

    public static void renderWithGlu(final Bounds bounds, final float r, final float g, final float b) {
        final float[] xy = extractVertices(bounds.origSegments);
        if (xy.length == 0) {
            return;
        }
        final float[] triangles = triangulateWithGlu(xy);
        if (triangles == null || triangles.length == 0) {
            return;
        }
        submitTriangles(triangles, r, g, b);
    }

    private static void submitTriangles(final float[] triangles, final float r, final float g, final float b) {
        final int vertexCount = triangles.length >>> 1;
        if (vertexCount < 3) {
            return;
        }
        final int abgr = Standard2DPipelines.packAbgr(
                clampByte(r), clampByte(g), clampByte(b), 255);
        final BlendMode blend = resolveMaskBlendMode();
        final RenderPipeline pipeline = Standard2DPipelines.solidWorldTriangles();
        final int maxVerticesPerDraw = Math.max(3,
                (Standard2DPipelines.maxDrawBytes() / Standard2DPipelines.POS_COLOR_VERTEX_BYTES / 3) * 3);

        final CommandEncoder encoder = Standard2DPipelines.encoderPool().acquire();
        boolean sealed = false;
        final CommandSegment segment;
        try {
            int offsetVertex = 0;
            while (offsetVertex < vertexCount) {
                final int batchVertices = Math.min(vertexCount - offsetVertex, maxVerticesPerDraw);
                final int startFloat = offsetVertex * 2;
                encoder.drawArrays(pipeline, blend, 0, batchVertices, (dst, off) -> {
                    for (int i = 0; i < batchVertices; i++) {
                        final int dstPos = off + i * Standard2DPipelines.POS_COLOR_VERTEX_BYTES;
                        final int srcPos = startFloat + i * 2;
                        dst.putFloat(dstPos, triangles[srcPos]);
                        dst.putFloat(dstPos + 4, triangles[srcPos + 1]);
                        dst.putInt(dstPos + 8, abgr);
                    }
                });
                offsetVertex += batchVertices;
            }
            segment = Standard2DPipelines.encoderPool().sealToPool(encoder);
            sealed = true;
        } finally {
            if (!sealed) {
                Standard2DPipelines.encoderPool().releaseUnused(encoder);
            }
        }
        Standard2DPipelines.submitSegment(segment);
    }

    private static BlendMode resolveMaskBlendMode() {
        final BlendMode blend = BridgeSupport.resolveRecordingBlendMode(false);
        if (blend != null) {
            return blend;
        }
        return BridgeSupport.isRecordingBlendEnabled() ? BlendMode.ALPHA : BlendMode.DISABLED;
    }

    private static int clampByte(final float c) {
        final int v = Math.round(c * 255.0f);
        if (v <= 0) {
            return 0;
        }
        return Math.min(255, v);
    }

    CachedMesh capture(final Bounds bounds) {
        final List<Bounds.BoundsSegment> segments = bounds.origSegments;
        final long fingerprint = computeFingerprint(segments);
        synchronized (cache) {
            CachedMesh mesh = cache.get(bounds);
            if (mesh == null || mesh.fingerprint != fingerprint) {
                final WarningWindow warnings = mesh == null ? new WarningWindow() : mesh.warnings;
                mesh = new CachedMesh(fingerprint, extractVertices(segments), warnings, triangulator, this);
                cache.put(bounds, mesh);
            }
            return mesh;
        }
    }

    private float @Nullable [] lookupSharedTriangles(final long fingerprint, final float[] contour) {
        final Map<ContourKey, float[]> shared = sharedContourCache;
        if (!shareByContour || shared == null) {
            return null;
        }
        synchronized (shared) {
            return shared.get(new ContourKey(fingerprint, contour));
        }
    }

    private void storeSharedTriangles(final long fingerprint, final float[] contour, final float @Nullable [] triangles) {
        final Map<ContourKey, float[]> shared = sharedContourCache;
        if (!shareByContour || shared == null || triangles == null) {
            return;
        }
        synchronized (shared) {
            shared.put(new ContourKey(fingerprint, contour), triangles);
        }
    }

    private static float[] extractVertices(final List<Bounds.BoundsSegment> segments) {
        if (segments.isEmpty()) {
            return EMPTY_TRIANGLES;
        }
        final float[] xy = new float[(segments.size() + 1) * 2];
        final Bounds.BoundsSegment first = segments.get(0);
        xy[0] = first.p1.x;
        xy[1] = first.p1.y;
        for (int i = 0; i < segments.size(); i++) {
            final Bounds.BoundsSegment seg = segments.get(i);
            xy[(i + 1) * 2] = seg.p2.x;
            xy[(i + 1) * 2 + 1] = seg.p2.y;
        }
        return xy;
    }

    static long computeFingerprint(final List<Bounds.BoundsSegment> segments) {
        long hash = segments.size();
        for (final Bounds.BoundsSegment seg : segments) {
            hash = hash * 31 + Float.floatToRawIntBits(seg.p1.x);
            hash = hash * 31 + Float.floatToRawIntBits(seg.p1.y);
            hash = hash * 31 + Float.floatToRawIntBits(seg.p2.x);
            hash = hash * 31 + Float.floatToRawIntBits(seg.p2.y);
        }
        return hash;
    }

    static float @Nullable [] triangulateWithGlu(final float @Nullable [] xy) {
        if (xy == null || xy.length < 6) {
            return EMPTY_TRIANGLES;
        }
        final GluTriangleCapture capture = new GluTriangleCapture(Math.max(18, xy.length * 3));
        final GLUtessellatorImpl tess = (GLUtessellatorImpl) GLU.gluNewTess();
        try {
            tess.gluTessCallback(GLU.GLU_TESS_BEGIN, capture);
            tess.gluTessCallback(GLU.GLU_TESS_VERTEX, capture);
            tess.gluTessCallback(GLU.GLU_TESS_END, capture);
            tess.gluTessCallback(GLU.GLU_TESS_COMBINE, capture);
            // 注册 GLU_TESS_EDGE_FLAG 强制 GLU 仅输出独立三角形。
            tess.gluTessCallback(GLU.GLU_TESS_EDGE_FLAG, capture);
            tess.gluTessProperty(GLU.GLU_TESS_WINDING_RULE, GLU.GLU_TESS_WINDING_ODD);
            tess.gluTessBeginPolygon(null);
            tess.gluTessBeginContour();
            for (int i = 0; i < xy.length; i += 2) {
                final double[] data = {xy[i], xy[i + 1], 0.0};
                tess.gluTessVertex(data, 0, data);
            }
            tess.gluTessEndContour();
            tess.gluTessEndPolygon();
            return capture.finish();
        } catch (Throwable t) {
            LOGGER.warn("SSOptimizer: GLU CPU 三角化捕获异常，跳过该轮廓蒙版", t);
            return null;
        } finally {
            tess.gluDeleteTess();
        }
    }

    private static final class GluTriangleCapture extends GLUtessellatorCallbackAdapter {

        private float[] coords;
        private int     length;
        private int     currentType = -1;
        private boolean invalidPrimitive;

        private GluTriangleCapture(final int initialCapacity) {
            this.coords = new float[initialCapacity];
        }

        @Override
        public void begin(final int type) {
            this.currentType = type;
            if (type != GL_TRIANGLES_MODE) {
                this.invalidPrimitive = true;
            }
        }

        @Override
        public void edgeFlag(final boolean boundaryEdge) {
        }

        @Override
        public void vertex(final Object vertexData) {
            if (invalidPrimitive || currentType != GL_TRIANGLES_MODE) {
                return;
            }
            final double[] vertex = (double[]) vertexData;
            if (length + 2 > coords.length) {
                coords = Arrays.copyOf(coords, coords.length * 2);
            }
            coords[length++] = (float) vertex[0];
            coords[length++] = (float) vertex[1];
        }

        @Override
        public void end() {
            this.currentType = -1;
        }

        @Override
        public void combine(final double[] coords, final Object[] data, final float[] weight, final Object[] outData) {
            for (int i = 0; i < outData.length; i++) {
                outData[i] = new double[] {coords[0], coords[1], coords[2]};
            }
        }

        private float @Nullable [] finish() {
            if (invalidPrimitive || (length % 6) != 0) {
                return null;
            }
            if (length == 0) {
                return EMPTY_TRIANGLES;
            }
            return length == coords.length ? coords : Arrays.copyOf(coords, length);
        }

    }

    private static final class ContourKey {

        private final long    fingerprint;
        private final float[] contour;

        private ContourKey(final long fingerprint, final float[] contour) {
            this.fingerprint = fingerprint;
            this.contour = contour;
        }

        @Override
        public int hashCode() {
            return Long.hashCode(fingerprint) * 31 + contour.length;
        }

        @Override
        public boolean equals(final @Nullable Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof ContourKey other)) {
                return false;
            }
            return this.fingerprint == other.fingerprint && Arrays.equals(this.contour, other.contour);
        }

    }

    static final class CachedMesh {

        private final long    fingerprint;
        private final float[] contour;

        private final WarningWindow       warnings;
        private final PolygonTriangulator triangulator;
        private final ShipMaskMeshCache   owner;

        private volatile float @Nullable [] triangles;

        private boolean resolved;

        private CachedMesh(final long fingerprint, final float[] contour, final WarningWindow warnings,
                           final PolygonTriangulator triangulator, final ShipMaskMeshCache owner) {
            this.fingerprint = fingerprint;
            this.contour = contour;
            this.warnings = warnings;
            this.triangulator = triangulator;
            this.owner = owner;
        }

        synchronized float @Nullable [] resolve() {
            if (!resolved) {
                float[] result = owner.lookupSharedTriangles(fingerprint, contour);
                if (result == null) {
                    result = triangulator.triangulate(contour, contour.length >>> 1);
                    if (result == null) {
                        result = triangulateWithGlu(contour);
                        if (result != null) {
                            LOGGER.debug("SSOptimizer: 船体蒙版耳切未命中，已通过 GLU 一次性剖分并缓存；轮廓段数 "
                                    + Math.max(0, (contour.length >>> 1) - 1));
                        }
                    }
                    if (result != null) {
                        owner.storeSharedTriangles(fingerprint, contour, result);
                    }
                }
                triangles = result;
                resolved = true;
            }
            return triangles;
        }

    }

    private static final class WarningWindow {

        private long lastWarn = Long.MIN_VALUE;

        synchronized void warn(final int segmentCount) {
            final long now = System.nanoTime();
            if (lastWarn == Long.MIN_VALUE || now - lastWarn >= WARN_INTERVAL_NS) {
                lastWarn = now;
                LOGGER.warn("SSOptimizer: 船体蒙版耳切与 GLU 缓存三角化均失败，跳过该轮廓绘制；轮廓段数 " + segmentCount);
            }
        }

    }

}
