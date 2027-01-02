package github.kasuminova.flare2d.bridge.opengl.draw;

import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.bridge.opengl.state.RenderExecutionState;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.apache.log4j.Logger;
import org.jspecify.annotations.Nullable;
import org.lwjgl.LWJGLException;
import org.lwjgl.opengl.ARBVertexArrayObject;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.EXTDirectStateAccess;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;
import org.lwjgl.util.glu.GLU;
import org.lwjgl.util.glu.Sphere;

import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 渲染线程独占的单位球 VBO/IBO 网格缓存，替代 {@code Sphere.draw} 在 {@code GLU_FILL} 下的立即模式提交。
 */
public final class GluSphereMeshCache {

    private static final Logger LOGGER = Logger.getLogger(GluSphereMeshCache.class);

    private static final int MAX_CACHED_MESHES      = 64;
    private static final int MAX_SUPPORTED_SEGMENTS = 65535;
    private static final int MAX_CACHED_VERTICES    = 262_144;

    private static final long   NO_KEY          = Long.MIN_VALUE;
    private static final Sphere FALLBACK_SPHERE = new Sphere();

    private static final AtomicInteger CONTEXT_EPOCH = new AtomicInteger();

    private static int  cachedEpoch = -1;
    private static long lastKey     = NO_KEY;

    private static @Nullable CachedMesh lastMesh;

    private static final LinkedHashMap<Long, CachedMesh> CACHE = new LinkedHashMap<Long, CachedMesh>(16, 0.75f, true) {

        @Override
        protected boolean removeEldestEntry(final Map.Entry<Long, CachedMesh> eldest) {
            if (size() > MAX_CACHED_MESHES) {
                final CachedMesh evicted = eldest.getValue();
                if (lastMesh == evicted) {
                    lastKey = NO_KEY;
                    lastMesh = null;
                }
                evicted.deleteBuffers();
                return true;
            }
            return false;
        }

    };

    private static final class CachedMesh {

        final int     vbo;
        final int     ibo;
        final int     indexCount;
        final int     indexType;
        final int     strideBytes;
        final int     normalOffsetBytes;
        final int     texCoordOffsetBytes;
        final boolean hasNormals;
        final boolean hasTexCoords;

        CachedMesh(final int vbo,
                   final int ibo,
                   final int indexCount,
                   final int indexType,
                   final int strideBytes,
                   final int normalOffsetBytes,
                   final int texCoordOffsetBytes,
                   final boolean hasNormals,
                   final boolean hasTexCoords) {
            this.vbo = vbo;
            this.ibo = ibo;
            this.indexCount = indexCount;
            this.indexType = indexType;
            this.strideBytes = strideBytes;
            this.normalOffsetBytes = normalOffsetBytes;
            this.texCoordOffsetBytes = texCoordOffsetBytes;
            this.hasNormals = hasNormals;
            this.hasTexCoords = hasTexCoords;
        }

        void deleteBuffers() {
            if (vbo != 0) {
                GL15.glDeleteBuffers(vbo);
            }
            if (ibo != 0) {
                GL15.glDeleteBuffers(ibo);
            }
        }

    }

    private GluSphereMeshCache() {
    }

    public static boolean canAccelerate(final int drawStyle,
                                        final int normals,
                                        final int slices,
                                        final int stacks,
                                        final float radius) {
        if (drawStyle != GLU.GLU_FILL
                || normals == GLU.GLU_FLAT
                || slices < 3
                || slices > MAX_SUPPORTED_SEGMENTS
                || stacks < 2
                || stacks > MAX_SUPPORTED_SEGMENTS
                || !(radius > 0.0f)
                || !Float.isFinite(radius)) {
            return false;
        }
        return (long) (stacks + 1) * (slices + 1) <= MAX_CACHED_VERTICES;
    }

    /**
     * 仅标记上下文纪元递增；旧句柄已随销毁的上下文失效，留待渲染线程清空映射表。
     */
    public static void onContextRecreated() {
        CONTEXT_EPOCH.incrementAndGet();
    }

    /**
     * 仅限渲染线程在销毁或变更 OpenGL 窗口前调用，上下文当前有效时主动释放缓存的 VBO 与 IBO。
     */
    public static void releaseAllOnRenderThread() {
        final int epoch = CONTEXT_EPOCH.get();
        if (cachedEpoch == epoch && !CACHE.isEmpty() && isDisplayContextCurrent()) {
            for (final CachedMesh mesh : CACHE.values()) {
                mesh.deleteBuffers();
            }
        }
        CACHE.clear();
        lastKey = NO_KEY;
        lastMesh = null;
        cachedEpoch = epoch;
    }

    private static boolean isDisplayContextCurrent() {
        try {
            return Display.isCreated() && Display.isCurrent();
        } catch (LWJGLException | RuntimeException failure) {
            LOGGER.warn("[SSOptimizer] 查询 Display 上下文状态失败，跳过球体 VBO 显式删除", failure);
            return false;
        }
    }

    public static void drawOnRenderThread(final float radius,
                                          final int slices,
                                          final int stacks,
                                          final int normals,
                                          final int orientation,
                                          final boolean textureFlag) {
        ClientArrayScratch.ensureLegacyDomain();

        final ContextCapabilities caps = GLContext.getCapabilities();
        final boolean hasNormals = normals != GLU.GLU_NONE;
        final boolean scaled = radius != 1.0f;
        final RenderExecutionState execState = BridgeSupport.executionState();
        if (!caps.OpenGL15
                || BridgeSupport.isCompilingDisplayList()
                || (scaled && (execState.isMatrixModeUnknown() || execState.matrixMode() != GL11.GL_MODELVIEW))
                || (scaled && hasNormals && !caps.OpenGL12)) {
            drawLegacyFallback(radius, slices, stacks, normals, orientation, textureFlag);
            return;
        }

        syncContextEpoch();

        final boolean inside = orientation == GLU.GLU_INSIDE;
        final long key = packKey(slices, stacks, hasNormals, inside, textureFlag);

        final int savedVao = execState.boundVao();
        if (savedVao != 0) {
            bindVertexArrayCompat(caps, 0);
        }
        final int prevArrayBuffer = BridgeSupport.executedArrayBufferBinding();
        final int prevElementBuffer = execState.vao0ElementArrayBufferBinding();

        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
        try {
            if (caps.GL_EXT_direct_state_access) {
                EXTDirectStateAccess.glClientAttribDefaultEXT(GL11.GL_CLIENT_VERTEX_ARRAY_BIT);
            } else {
                GL11.glDisableClientState(GL11.GL_COLOR_ARRAY);
                GL11.glDisableClientState(GL11.GL_INDEX_ARRAY);
                GL11.glDisableClientState(GL11.GL_EDGE_FLAG_ARRAY);
                if (caps.OpenGL13) {
                    for (int unit = 1; unit < 4; unit++) {
                        GL13.glClientActiveTexture(GL13.GL_TEXTURE0 + unit);
                        GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                    }
                }
            }

            final CachedMesh mesh = getOrCreateMesh(key, slices, stacks, hasNormals, inside, textureFlag);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mesh.vbo);
            GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, mesh.ibo);

            GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
            GL11.glVertexPointer(3, GL11.GL_FLOAT, mesh.strideBytes, 0L);

            if (mesh.hasNormals) {
                GL11.glEnableClientState(GL11.GL_NORMAL_ARRAY);
                GL11.glNormalPointer(GL11.GL_FLOAT, mesh.strideBytes, mesh.normalOffsetBytes);
            } else {
                GL11.glDisableClientState(GL11.GL_NORMAL_ARRAY);
            }

            if (caps.OpenGL13) {
                GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
            }
            if (mesh.hasTexCoords) {
                GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                GL11.glTexCoordPointer(2, GL11.GL_FLOAT, mesh.strideBytes, mesh.texCoordOffsetBytes);
            } else {
                GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            }

            boolean enabledRescale = false;
            if (scaled) {
                GL11.glPushMatrix();
                GL11.glScalef(radius, radius, radius);
                if (mesh.hasNormals && !GL11.glIsEnabled(GL12.GL_RESCALE_NORMAL)) {
                    GL11.glEnable(GL12.GL_RESCALE_NORMAL);
                    enabledRescale = true;
                }
            }
            try {
                GL11.glDrawElements(GL11.GL_TRIANGLES, mesh.indexCount, mesh.indexType, 0L);
            } finally {
                if (enabledRescale) {
                    GL11.glDisable(GL12.GL_RESCALE_NORMAL);
                }
                if (scaled) {
                    GL11.glPopMatrix();
                }
            }
        } finally {
            try {
                GL11.glPopClientAttrib();
            } finally {
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, prevArrayBuffer);
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, prevElementBuffer);
                if (savedVao != 0) {
                    bindVertexArrayCompat(caps, savedVao);
                }
            }
        }
    }

    private static void syncContextEpoch() {
        final int epoch = CONTEXT_EPOCH.get();
        if (cachedEpoch != epoch) {
            CACHE.clear();
            lastKey = NO_KEY;
            lastMesh = null;
            cachedEpoch = epoch;
        }
    }

    private static CachedMesh getOrCreateMesh(final long key,
                                              final int slices,
                                              final int stacks,
                                              final boolean hasNormals,
                                              final boolean inside,
                                              final boolean textureFlag) {
        if (lastKey == key && lastMesh != null) {
            return lastMesh;
        }
        final Long boxedKey = key;
        CachedMesh mesh = CACHE.get(boxedKey);
        if (mesh == null) {
            mesh = uploadMesh(GluSphereGeometry.build(slices, stacks, hasNormals, inside, textureFlag));
            CACHE.put(boxedKey, mesh);
        }
        lastKey = key;
        lastMesh = mesh;
        return mesh;
    }

    private static CachedMesh uploadMesh(final GluSphereGeometry geometry) {
        final float[] vertices = geometry.vertices();
        final int vertexBytes = vertices.length * Float.BYTES;
        final short[] shortIndices = geometry.shortIndices();
        final int[] intIndices = shortIndices == null ? Objects.requireNonNull(geometry.intIndices()) : null;
        final int indexType;
        final int indexBytes;
        if (shortIndices != null) {
            indexType = GL11.GL_UNSIGNED_SHORT;
            indexBytes = shortIndices.length * Short.BYTES;
        } else {
            indexType = GL11.GL_UNSIGNED_INT;
            indexBytes = Objects.requireNonNull(intIndices).length * Integer.BYTES;
        }

        try (DirectBufferLease vertexLease = DirectBufferPool.global().borrow(vertexBytes);
             DirectBufferLease indexLease = DirectBufferPool.global().borrow(indexBytes)) {
            final ByteBuffer vertexBuf = vertexLease.buffer();
            vertexBuf.asFloatBuffer().put(vertices);
            vertexBuf.limit(vertexBytes);

            final ByteBuffer indexBuf = indexLease.buffer();
            if (shortIndices != null) {
                indexBuf.asShortBuffer().put(shortIndices);
            } else {
                indexBuf.asIntBuffer().put(Objects.requireNonNull(intIndices));
            }
            indexBuf.limit(indexBytes);

            int vbo = 0;
            int ibo = 0;
            try {
                vbo = GL15.glGenBuffers();
                ibo = GL15.glGenBuffers();
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
                GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertexBuf, GL15.GL_STATIC_DRAW);
                GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ibo);
                GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuf, GL15.GL_STATIC_DRAW);
                return new CachedMesh(
                        vbo,
                        ibo,
                        geometry.indexCount(),
                        indexType,
                        geometry.strideBytes(),
                        geometry.normalOffsetBytes(),
                        geometry.texCoordOffsetBytes(),
                        geometry.hasNormals(),
                        geometry.hasTexCoords());
            } catch (RuntimeException | Error failure) {
                if (vbo != 0) {
                    GL15.glDeleteBuffers(vbo);
                }
                if (ibo != 0) {
                    GL15.glDeleteBuffers(ibo);
                }
                throw failure;
            }
        }
    }

    private static void drawLegacyFallback(final float radius,
                                           final int slices,
                                           final int stacks,
                                           final int normals,
                                           final int orientation,
                                           final boolean textureFlag) {
        FALLBACK_SPHERE.setDrawStyle(GLU.GLU_FILL);
        FALLBACK_SPHERE.setNormals(normals);
        FALLBACK_SPHERE.setOrientation(orientation);
        FALLBACK_SPHERE.setTextureFlag(textureFlag);
        FALLBACK_SPHERE.draw(radius, slices, stacks);
    }

    private static void bindVertexArrayCompat(final ContextCapabilities caps, final int vao) {
        if (caps.OpenGL30) {
            GL30.glBindVertexArray(vao);
        } else if (caps.GL_ARB_vertex_array_object) {
            ARBVertexArrayObject.glBindVertexArray(vao);
        }
    }

    private static long packKey(final int slices,
                                final int stacks,
                                final boolean hasNormals,
                                final boolean inside,
                                final boolean hasTexCoords) {
        return ((long) slices << 20)
                | ((long) stacks << 4)
                | (hasNormals ? 1L : 0L)
                | (inside ? 2L : 0L)
                | (hasTexCoords ? 4L : 0L);
    }

}
