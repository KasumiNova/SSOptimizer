package github.kasuminova.ssoptimizer.common.render.tessellation;

import com.fs.starfarer.combat.Bounds;
import github.kasuminova.flare2d.bridge.opengl.state.GlDispatch;
import github.kasuminova.ssoptimizer.common.render.tessellation.ShipMaskDraw;
import github.kasuminova.ssoptimizer.util.geometry.EarClippingTriangulator;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.GL11;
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
        float[] triangulate(float[] xy, int vertexCount);
    }

    private static final ShipMaskMeshCache INSTANCE =
            new ShipMaskMeshCache(new EarClippingTriangulator()::triangulate, true);
    private static final Logger LOGGER = Logger.getLogger(ShipMaskMeshCache.class);
    private static final long WARN_INTERVAL_NS = 10_000_000_000L;
    private static final int SHARED_CONTOUR_CACHE_MAX = 512;
    private static final float[] EMPTY_TRIANGLES = new float[0];
    private static final GluMaskCallback GLU_CALLBACK = new GluMaskCallback();

    private final PolygonTriangulator triangulator;
    private final boolean shareByContour;
    private final WeakHashMap<Bounds, CachedMesh> cache = new WeakHashMap<>();
    private final Map<ContourKey, float[]> sharedContourCache;

    ShipMaskMeshCache(PolygonTriangulator triangulator) {
        this(triangulator, false);
    }

    ShipMaskMeshCache(PolygonTriangulator triangulator, boolean shareByContour) {
        this.triangulator = triangulator;
        this.shareByContour = shareByContour;
        this.sharedContourCache = shareByContour
                ? new LinkedHashMap<>(64, 0.75f, true) {
                    @Override
                    protected boolean removeEldestEntry(Map.Entry<ContourKey, float[]> eldest) {
                        return size() > SHARED_CONTOUR_CACHE_MAX;
                    }
                }
                : null;
    }

    public static void render(Bounds bounds, float r, float g, float b) {
        CachedMesh mesh = INSTANCE.capture(bounds);
        if (!GlDispatch.canSubmitOwnedDraw()) {
            draw(mesh, r, g, b, null);
            return;
        }
        float[] triangles = mesh.triangles;
        if (triangles == null) {
            ShipMaskDraw.submit(target -> draw(mesh, r, g, b, target));
        } else if (triangles.length != 0) {
            ShipMaskDraw.submitTriangles(triangles, r, g, b);
        }
    }

    CachedMesh capture(Bounds bounds) {
        List<Bounds.BoundsSegment> segments = bounds.origSegments;
        long fingerprint = computeFingerprint(segments);
        synchronized (cache) {
            CachedMesh mesh = cache.get(bounds);
            if (mesh == null || mesh.fingerprint != fingerprint) {
                WarningWindow warnings = mesh == null ? new WarningWindow() : mesh.warnings;
                mesh = new CachedMesh(fingerprint, extractVertices(segments), warnings, triangulator, this);
                cache.put(bounds, mesh);
            }
            return mesh;
        }
    }

    private float[] lookupSharedTriangles(final long fingerprint, final float[] contour) {
        if (!shareByContour) {
            return null;
        }
        synchronized (sharedContourCache) {
            return sharedContourCache.get(new ContourKey(fingerprint, contour));
        }
    }

    private void storeSharedTriangles(final long fingerprint, final float[] contour, final float[] triangles) {
        if (!shareByContour || triangles == null) {
            return;
        }
        synchronized (sharedContourCache) {
            sharedContourCache.put(new ContourKey(fingerprint, contour), triangles);
        }
    }

    private static void draw(CachedMesh mesh, float r, float g, float b, ShipMaskDraw target) {
        float[] triangles = mesh.resolve();
        if (triangles == null) {
            mesh.warnings.warn((mesh.contour.length >>> 1) - 1);
            renderWithGlu(mesh.contour, r, g, b, target == null ? GLU_CALLBACK : target);
        } else if (triangles.length != 0) {
            if (target != null) {
                target.triangles(triangles, r, g, b);
            } else {
                GL11.glColor3f(r, g, b);
                GL11.glBegin(GL11.GL_TRIANGLES);
                try {
                    for (int i = 0; i < triangles.length; i += 2) {
                        GL11.glVertex2f(triangles[i], triangles[i + 1]);
                    }
                } finally {
                    GL11.glEnd();
                }
            }
        }
    }

    private static float[] extractVertices(List<Bounds.BoundsSegment> segments) {
        if (segments.isEmpty()) {
            return EMPTY_TRIANGLES;
        }
        float[] xy = new float[(segments.size() + 1) * 2];
        Bounds.BoundsSegment first = segments.get(0);
        xy[0] = first.p1.x;
        xy[1] = first.p1.y;
        for (int i = 0; i < segments.size(); i++) {
            Bounds.BoundsSegment seg = segments.get(i);
            xy[(i + 1) * 2] = seg.p2.x;
            xy[(i + 1) * 2 + 1] = seg.p2.y;
        }
        return xy;
    }

    static long computeFingerprint(List<Bounds.BoundsSegment> segments) {
        long hash = segments.size();
        for (Bounds.BoundsSegment seg : segments) {
            hash = hash * 31 + Float.floatToRawIntBits(seg.p1.x);
            hash = hash * 31 + Float.floatToRawIntBits(seg.p1.y);
            hash = hash * 31 + Float.floatToRawIntBits(seg.p2.x);
            hash = hash * 31 + Float.floatToRawIntBits(seg.p2.y);
        }
        return hash;
    }

    static float[] triangulateWithGlu(float[] xy) {
        if (xy == null || xy.length < 6) {
            return EMPTY_TRIANGLES;
        }
        GluTriangleCapture capture = new GluTriangleCapture(Math.max(18, xy.length * 3));
        GLUtessellatorImpl tess = (GLUtessellatorImpl) GLU.gluNewTess();
        try {
            tess.gluTessCallback(GLU.GLU_TESS_BEGIN, capture);
            tess.gluTessCallback(GLU.GLU_TESS_VERTEX, capture);
            tess.gluTessCallback(GLU.GLU_TESS_END, capture);
            tess.gluTessCallback(GLU.GLU_TESS_COMBINE, capture);
            // 注册 GLU_TESS_EDGE_FLAG 强制 GLU 仅输出独立 GL_TRIANGLES。
            tess.gluTessCallback(GLU.GLU_TESS_EDGE_FLAG, capture);
            tess.gluTessProperty(GLU.GLU_TESS_WINDING_RULE, GLU.GLU_TESS_WINDING_ODD);
            tess.gluTessBeginPolygon(null);
            tess.gluTessBeginContour();
            for (int i = 0; i < xy.length; i += 2) {
                double[] data = {xy[i], xy[i + 1], 0.0};
                tess.gluTessVertex(data, 0, data);
            }
            tess.gluTessEndContour();
            tess.gluTessEndPolygon();
            return capture.finish();
        } catch (Throwable t) {
            LOGGER.warn("SSOptimizer: GLU 一次性三角化捕获异常，回退逐帧 GLU 绘制", t);
            return null;
        } finally {
            tess.gluDeleteTess();
        }
    }

    public static void renderWithGlu(Bounds bounds, float r, float g, float b) {
        float[] xy = extractVertices(bounds.origSegments);
        if (xy.length == 0) {
            return;
        }
        if (GlDispatch.canSubmitOwnedDraw()) {
            ShipMaskDraw.submit(target -> renderWithGlu(xy, r, g, b, target));
        } else {
            renderWithGlu(xy, r, g, b, GLU_CALLBACK);
        }
    }

    private static void renderWithGlu(float[] xy, float r, float g, float b, GLUtessellatorCallbackAdapter callback) {
        GLUtessellatorImpl tess = (GLUtessellatorImpl) GLU.gluNewTess();
        try {
            tess.gluTessCallback(GLU.GLU_TESS_VERTEX, callback);
            tess.gluTessCallback(GLU.GLU_TESS_BEGIN, callback);
            tess.gluTessCallback(GLU.GLU_TESS_END, callback);
            tess.gluTessCallback(GLU.GLU_TESS_COMBINE, GLU_CALLBACK);
            tess.gluTessProperty(GLU.GLU_TESS_WINDING_RULE, GLU.GLU_TESS_WINDING_ODD);
            tess.gluTessBeginPolygon(null);
            tess.gluTessBeginContour();
            for (int i = 0; i < xy.length; i += 2) {
                double[] data = {xy[i], xy[i + 1], 0.0, r, g, b};
                tess.gluTessVertex(data, 0, data);
            }
            tess.gluTessEndContour();
            tess.gluTessEndPolygon();
        } finally {
            tess.gluDeleteTess();
        }
    }

    private static final class GluTriangleCapture extends GLUtessellatorCallbackAdapter {
        private float[] coords;
        private int length;
        private int currentType = -1;
        private boolean invalidPrimitive;

        private GluTriangleCapture(int initialCapacity) {
            this.coords = new float[initialCapacity];
        }

        @Override
        public void begin(int type) {
            this.currentType = type;
            if (type != GL11.GL_TRIANGLES) {
                this.invalidPrimitive = true;
            }
        }

        @Override
        public void edgeFlag(boolean boundaryEdge) {
        }

        @Override
        public void vertex(Object vertexData) {
            if (invalidPrimitive || currentType != GL11.GL_TRIANGLES) {
                return;
            }
            double[] vertex = (double[]) vertexData;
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
        public void combine(double[] coords, Object[] data, float[] weight, Object[] outData) {
            for (int i = 0; i < outData.length; i++) {
                outData[i] = new double[]{coords[0], coords[1], coords[2]};
            }
        }

        private float[] finish() {
            if (invalidPrimitive || (length % 6) != 0) {
                return null;
            }
            if (length == 0) {
                return EMPTY_TRIANGLES;
            }
            return length == coords.length ? coords : Arrays.copyOf(coords, length);
        }
    }

    private static final class GluMaskCallback extends GLUtessellatorCallbackAdapter {
        @Override
        public void begin(int type) {
            GL11.glBegin(type);
        }

        @Override
        public void end() {
            GL11.glEnd();
        }

        @Override
        public void vertex(Object vertexData) {
            double[] coords = (double[]) vertexData;
            GL11.glVertex3d(coords[0], coords[1], coords[2]);
            GL11.glColor3d(coords[3], coords[4], coords[5]);
        }

        @Override
        public void combine(double[] coords, Object[] data, float[] weight, Object[] outData) {
            for (int i = 0; i < outData.length; i++) {
                outData[i] = new double[]{coords[0], coords[1], coords[2], 1.0, 1.0, 1.0};
            }
        }
    }

    private static final class ContourKey {
        private final long fingerprint;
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
        public boolean equals(final Object obj) {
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
        private final long fingerprint;
        private final float[] contour;
        private final WarningWindow warnings;
        private final PolygonTriangulator triangulator;
        private final ShipMaskMeshCache owner;
        private volatile float[] triangles;
        private boolean resolved;

        private CachedMesh(long fingerprint, float[] contour, WarningWindow warnings,
                           PolygonTriangulator triangulator, ShipMaskMeshCache owner) {
            this.fingerprint = fingerprint;
            this.contour = contour;
            this.warnings = warnings;
            this.triangulator = triangulator;
            this.owner = owner;
        }

        synchronized float[] resolve() {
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

        synchronized void warn(int segmentCount) {
            long now = System.nanoTime();
            if (lastWarn == Long.MIN_VALUE || now - lastWarn >= WARN_INTERVAL_NS) {
                lastWarn = now;
                LOGGER.warn("SSOptimizer: 船体蒙版耳切与 GLU 缓存三角化均失败，回退逐帧 GLU 剖分；轮廓段数 " + segmentCount);
            }
        }
    }
}
