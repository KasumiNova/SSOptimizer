package github.kasuminova.ssomagiclib.render.direct;

import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.ssomagiclib.pipeline.TrailFrameData;
import github.kasuminova.ssomagiclib.render.TrailShaderSources;
import org.apache.log4j.Logger;
import org.lwjgl.opengl.ContextCapabilities;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;

/**
 * 位于 transformerExclusions 内的原生 OpenGL 3.3+ 拖尾批量渲染器。
 * 所有含 OpenGL 调用的方法必须仅由 RenderThreadExecutor 调度到持有有效 GL 上下文的线程执行。
 */
public final class DirectTrailRenderer {
    private static final Logger LOGGER = Logger.getLogger(DirectTrailRenderer.class);

    private static final int INFO_LOG_MAX_LEN = 2048;
    private static final int MAX_QUADS_PER_DRAW = 16384;
    private static final int RING_SEGMENTS = 3;
    private static final int RING_SEGMENT_BYTES =
            MAX_QUADS_PER_DRAW * TrailFrameData.QUAD_VERTICES * TrailFrameData.VERTEX_STRIDE_BYTES;
    private static final int SAVED_ATTRIB_MASK =
            GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_TEXTURE_BIT;

    private final TrailFrameData.Pool framePool;
    private final FlareGlHost flareHost;
    private final GlStateTracker stateTracker;
    private final GlBackend fallbackBackend;
    private final StreamingRingBuffer vertexRingBuffer;
    private final Runnable onContextReinitFailed;
    private GlCapabilitiesProfile fallbackCapabilities;

    private final int[] slotTexScratch = new int[GlStateTracker.MAX_TRACKED_TEX_UNITS];

    private int programId;
    private int uOrtho = -1;
    private int vaoId;
    private int eboId;
    private int maxTextureSlots = 1;
    private int lastContextEpoch = -1;
    private boolean ready;
    private boolean loggedInitFailure;

    private int cachedBlendSrc = -1;
    private int cachedBlendDst = -1;
    private BlendMode cachedBlendMode;

    private TrailFrameData pendingData;
    private int pendingOrderStart;
    private int pendingOrderEnd;
    private int pendingFirstOrderSkipQuads;
    private int pendingChunkQuads;

    private final StreamingRingBuffer.BufferWriter chunkWriter = this::writeChunkVertices;

    public DirectTrailRenderer(TrailFrameData.Pool framePool,
                               FlareGlHost flareHost,
                               Runnable onContextReinitFailed) {
        this.framePool = framePool;
        this.flareHost = flareHost;
        this.onContextReinitFailed = onContextReinitFailed;
        if (flareHost != null) {
            this.stateTracker = flareHost.stateTracker();
            this.fallbackBackend = null;
            this.vertexRingBuffer = StreamingRingBuffer.create(
                    flareHost.backend(),
                    flareHost::capabilities,
                    RING_SEGMENT_BYTES * RING_SEGMENTS,
                    RING_SEGMENTS);
        } else {
            this.stateTracker = null;
            this.fallbackBackend = GlBackend.lwjgl3();
            this.vertexRingBuffer = StreamingRingBuffer.create(
                    fallbackBackend,
                    this::fallbackCapabilities,
                    RING_SEGMENT_BYTES * RING_SEGMENTS,
                    RING_SEGMENTS);
        }
    }

    public boolean initialize() {
        destroyResources();
        ContextCapabilities caps = GLContext.getCapabilities();
        if (caps == null || !caps.OpenGL33) {
            logFailureOnce("[SSO-MagicLib] OpenGL 版本低于 3.3，拖尾渲染将退回 MagicLib 原版路径");
            return false;
        }

        boolean useTracker = stateTracker != null;
        if (useTracker) {
            stateTracker.captureLegacyProgramIfUnknown();
            stateTracker.captureLegacyVaoIfUnknown();
            stateTracker.captureLegacyArrayBufferIfUnknown();
        }
        try {
            int hwUnits = GL11.glGetInteger(GL20.GL_MAX_TEXTURE_IMAGE_UNITS);
            maxTextureSlots = Math.max(1, Math.min(GlStateTracker.MAX_TRACKED_TEX_UNITS, hwUnits));

            programId = compileAndLinkProgram(
                    TrailShaderSources.TRAIL_VERT,
                    TrailShaderSources.buildSlottedFrag(maxTextureSlots),
                    "MAGIC_TRAIL_SLOTTED_" + maxTextureSlots);
            if (programId == 0) {
                destroyResources();
                return false;
            }

            GL20.glUseProgram(programId);
            uOrtho = GL20.glGetUniformLocation(programId, "uOrtho");
            for (int i = 0; i < maxTextureSlots; i++) {
                GL20.glUniform1i(GL20.glGetUniformLocation(programId, "uTex" + i), i);
            }

            // 先绑定自有 VAO 再绑定 EBO，避免修改兼容域 VAO 0 的 GL_ELEMENT_ARRAY_BUFFER 绑定。
            vaoId = GL30.glGenVertexArrays();
            GL30.glBindVertexArray(vaoId);

            int vboId = vertexRingBuffer.ensureInitialized();
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vboId);
            eboId = createAndBindStaticQuadEbo(MAX_QUADS_PER_DRAW);

            GL20.glEnableVertexAttribArray(0);
            GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, TrailFrameData.VERTEX_STRIDE_BYTES, 0L);

            GL20.glEnableVertexAttribArray(1);
            GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, TrailFrameData.VERTEX_STRIDE_BYTES, 8L);

            GL20.glEnableVertexAttribArray(2);
            GL20.glVertexAttribPointer(2, 4, GL11.GL_UNSIGNED_BYTE, true, TrailFrameData.VERTEX_STRIDE_BYTES, 16L);

            GL20.glEnableVertexAttribArray(3);
            GL30.glVertexAttribIPointer(3, 1, GL11.GL_INT, TrailFrameData.VERTEX_STRIDE_BYTES, 20L);

            lastContextEpoch = flareHost != null ? flareHost.contextEpoch() : 0;
            ready = true;
            LOGGER.info("[SSO-MagicLib] 拖尾批量渲染管线已就绪（slots=" + maxTextureSlots
                    + ", persistentRing=" + vertexRingBuffer.isPersistent()
                    + ", flareTracker=" + useTracker + "）");
            return true;
        } catch (RuntimeException | Error failure) {
            logFailureOnce("[SSO-MagicLib] 拖尾批量渲染管线初始化失败，将退回 MagicLib 原版路径", failure);
            destroyResources();
            return false;
        } finally {
            if (useTracker) {
                stateTracker.invalidateModernBindings();
                stateTracker.ensureLegacy();
            } else {
                GL20.glUseProgram(0);
                GL30.glBindVertexArray(0);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
            }
        }
    }

    public boolean isReady() {
        return ready && programId != 0 && vaoId != 0 && eboId != 0;
    }

    public int maxTextureSlots() {
        return maxTextureSlots;
    }

    public void renderFrameAndRecycle(TrailFrameData data) {
        if (data == null) {
            return;
        }
        try {
            if (data.batchCount() <= 0) {
                return;
            }
            if (!ensureEpochReady()) {
                return;
            }
            renderBatches(data);
        } catch (RuntimeException | Error failure) {
            LOGGER.error("[SSO-MagicLib] 拖尾批量渲染发生异常", failure);
        } finally {
            pendingData = null;
            framePool.release(data);
        }
    }

    public void destroy() {
        boolean hadRingBuffer = vertexRingBuffer.bufferId() != 0;
        destroyResources();
        if (stateTracker != null && hadRingBuffer) {
            stateTracker.onModernArrayBufferBound(0);
            stateTracker.ensureLegacy();
        }
    }

    private void destroyResources() {
        ready = false;
        if (vaoId != 0) {
            GL30.glDeleteVertexArrays(vaoId);
            vaoId = 0;
        }
        if (eboId != 0) {
            GL15.glDeleteBuffers(eboId);
            eboId = 0;
        }
        if (programId != 0) {
            GL20.glDeleteProgram(programId);
            programId = 0;
        }
        uOrtho = -1;
        vertexRingBuffer.close();
        fallbackCapabilities = null;
        cachedBlendMode = null;
        cachedBlendSrc = -1;
        cachedBlendDst = -1;
    }

    private boolean ensureEpochReady() {
        if (flareHost != null) {
            int epoch = flareHost.contextEpoch();
            if (ready && epoch != lastContextEpoch) {
                // 上下文重建后旧句柄已失效，仅放弃本地引用并重新初始化。
                ready = false;
                programId = 0;
                vaoId = 0;
                eboId = 0;
                uOrtho = -1;
                vertexRingBuffer.onContextRecreated();
                boolean reinitialized = initialize();
                if (!reinitialized && onContextReinitFailed != null) {
                    onContextReinitFailed.run();
                }
                return reinitialized;
            }
        }
        return isReady();
    }

    private void renderBatches(TrailFrameData data) {
        float vw = data.visibleWidth();
        float vh = data.visibleHeight();
        if (vw <= 0.0f || vh <= 0.0f) {
            return;
        }
        float orthoX = data.llx();
        float orthoY = data.lly();
        float orthoScaleX = 2.0f / vw;
        float orthoScaleY = 2.0f / vh;

        boolean useTracker = stateTracker != null;
        boolean pushedAttrib = false;
        boolean orthoUploaded = false;
        int touchedFallbackSlots = 0;
        int currentBlendSrc = -1;
        int currentBlendDst = -1;

        try {
            if (!useTracker) {
                GL11.glPushAttrib(SAVED_ATTRIB_MASK);
                pushedAttrib = true;
                GL11.glEnable(GL11.GL_BLEND);
                GL20.glUseProgram(programId);
                GL30.glBindVertexArray(vaoId);
                GL20.glUniform4f(uOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                orthoUploaded = true;
            }

            int[] allSlotTextures = data.batchSlotTexturesArray();
            int batchCount = data.batchCount();

            for (int b = 0; b < batchCount; b++) {
                int orderStart = data.batchOrderStart(b);
                int orderEnd = orderStart + data.batchOrderCount(b);
                int batchQuads = countWrittenQuads(data, orderStart, orderEnd);
                if (batchQuads <= 0) {
                    continue;
                }

                int slotOffset = data.batchSlotOffset(b);
                int slotCount = Math.min(data.batchSlotCount(b), maxTextureSlots);
                int blendSrc = data.batchBlendSrc(b);
                int blendDst = data.batchBlendDst(b);

                if (useTracker) {
                    resolveUnknownLegacyTex2dUnits(slotCount);
                    for (int s = 0; s < slotCount; s++) {
                        int tex = allSlotTextures[slotOffset + s];
                        slotTexScratch[s] = tex > 0 ? tex : 0;
                    }
                    stateTracker.enterModern(
                            programId,
                            vaoId,
                            resolveBlendMode(blendSrc, blendDst),
                            StencilMode.INHERIT,
                            AlphaTestMode.INHERIT,
                            slotTexScratch,
                            slotCount);
                    if (!orthoUploaded) {
                        GL20.glUniform4f(uOrtho, orthoX, orthoY, orthoScaleX, orthoScaleY);
                        orthoUploaded = true;
                    }
                } else {
                    if (blendSrc != currentBlendSrc || blendDst != currentBlendDst) {
                        GL11.glBlendFunc(blendSrc, blendDst);
                        currentBlendSrc = blendSrc;
                        currentBlendDst = blendDst;
                    }
                    for (int s = 0; s < slotCount; s++) {
                        GL13.glActiveTexture(GL13.GL_TEXTURE0 + s);
                        int tex = allSlotTextures[slotOffset + s];
                        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex > 0 ? tex : 0);
                    }
                    if (slotCount > touchedFallbackSlots) {
                        touchedFallbackSlots = slotCount;
                    }
                }

                drawBatchChunked(data, orderStart, orderEnd, useTracker);
            }
        } finally {
            if (useTracker) {
                stateTracker.ensureLegacy();
            } else {
                for (int s = 1; s < touchedFallbackSlots; s++) {
                    GL13.glActiveTexture(GL13.GL_TEXTURE0 + s);
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
                }
                GL20.glUseProgram(0);
                GL30.glBindVertexArray(0);
                GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                if (pushedAttrib) {
                    GL11.glPopAttrib();
                }
            }
        }
    }

    private void resolveUnknownLegacyTex2dUnits(int slotCount) {
        if (slotCount <= 0) {
            return;
        }
        int savedActive = -1;
        for (int unit = 0; unit < slotCount; unit++) {
            if (stateTracker.isLegacyTexture2dKnown(unit)) {
                continue;
            }
            if (savedActive < 0) {
                savedActive = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            }
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
            int bound = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            stateTracker.onLegacyBindTexture2dUnit(unit, bound);
        }
        if (savedActive >= 0) {
            GL13.glActiveTexture(savedActive);
        }
    }

    private void drawBatchChunked(TrailFrameData data, int orderStart, int orderEnd, boolean useTracker) {
        int curOrder = orderStart;
        int skipInCurOrder = 0;

        while (curOrder < orderEnd) {
            int remainingInCur = data.orderedWrittenQuads(curOrder) - skipInCurOrder;
            if (remainingInCur <= 0) {
                curOrder++;
                skipInCurOrder = 0;
                continue;
            }

            int chunkQuads = 0;
            int scanOrder = curOrder;
            int scanSkip = skipInCurOrder;
            while (scanOrder < orderEnd && chunkQuads < MAX_QUADS_PER_DRAW) {
                int avail = data.orderedWrittenQuads(scanOrder) - scanSkip;
                if (avail <= 0) {
                    scanOrder++;
                    scanSkip = 0;
                    continue;
                }
                int take = Math.min(avail, MAX_QUADS_PER_DRAW - chunkQuads);
                chunkQuads += take;
                if (take == avail) {
                    scanOrder++;
                    scanSkip = 0;
                } else {
                    scanSkip += take;
                }
            }

            if (chunkQuads <= 0) {
                break;
            }

            pendingData = data;
            pendingOrderStart = curOrder;
            pendingOrderEnd = orderEnd;
            pendingFirstOrderSkipQuads = skipInCurOrder;
            pendingChunkQuads = chunkQuads;

            int chunkVertices = chunkQuads * TrailFrameData.QUAD_VERTICES;
            int byteLength = chunkVertices * TrailFrameData.VERTEX_STRIDE_BYTES;
            RingSlice slice;
            try {
                slice = vertexRingBuffer.write(byteLength, TrailFrameData.VERTEX_STRIDE_BYTES, chunkWriter);
            } finally {
                if (useTracker && vertexRingBuffer.lastUploadBoundArrayBuffer()) {
                    int bufId = vertexRingBuffer.bufferId();
                    if (bufId != 0) {
                        stateTracker.onModernArrayBufferBound(bufId);
                    } else {
                        stateTracker.invalidateModernVao0Buffers();
                    }
                }
            }

            GL32.glDrawElementsBaseVertex(
                    GL11.GL_TRIANGLES,
                    chunkQuads * 6,
                    GL11.GL_UNSIGNED_INT,
                    0L,
                    slice.baseElement());

            curOrder = scanOrder;
            skipInCurOrder = scanSkip;
        }
    }

    private void writeChunkVertices(ByteBuffer dst, int dstOffset) {
        TrailFrameData data = pendingData;
        int[] src = data.vertexWordsArray();
        int remainingQuads = pendingChunkQuads;
        int curOrder = pendingOrderStart;
        int skipQuads = pendingFirstOrderSkipQuads;

        IntBuffer intDst = dst.duplicate().order(ByteOrder.nativeOrder())
                .position(dstOffset)
                .limit(dstOffset + remainingQuads * TrailFrameData.QUAD_WORDS * Integer.BYTES)
                .asIntBuffer();

        while (remainingQuads > 0 && curOrder < pendingOrderEnd) {
            int availQuads = data.orderedWrittenQuads(curOrder) - skipQuads;
            if (availQuads > 0) {
                int takeQuads = Math.min(availQuads, remainingQuads);
                int srcWordOffset = (data.orderedQuadBase(curOrder) + skipQuads) * TrailFrameData.QUAD_WORDS;
                intDst.put(src, srcWordOffset, takeQuads * TrailFrameData.QUAD_WORDS);
                remainingQuads -= takeQuads;
            }
            curOrder++;
            skipQuads = 0;
        }
    }

    private static int countWrittenQuads(TrailFrameData data, int orderStart, int orderEnd) {
        int total = 0;
        for (int o = orderStart; o < orderEnd; o++) {
            total += data.orderedWrittenQuads(o);
        }
        return total;
    }

    private static int createAndBindStaticQuadEbo(int maxQuads) {
        int indexCount = maxQuads * 6;
        ByteBuffer buf = ByteBuffer.allocateDirect(indexCount * Integer.BYTES).order(ByteOrder.nativeOrder());
        IntBuffer indices = buf.asIntBuffer();
        for (int q = 0; q < maxQuads; q++) {
            int base = q * 4;
            indices.put(base);
            indices.put(base + 1);
            indices.put(base + 2);
            indices.put(base);
            indices.put(base + 2);
            indices.put(base + 3);
        }
        indices.flip();

        int ebo = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, ebo);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, buf, GL15.GL_STATIC_DRAW);
        return ebo;
    }

    private BlendMode resolveBlendMode(int blendSrc, int blendDst) {
        if (blendSrc == GL11.GL_SRC_ALPHA && blendDst == GL11.GL_ONE_MINUS_SRC_ALPHA) {
            return BlendMode.ALPHA;
        }
        if (blendSrc == GL11.GL_SRC_ALPHA && blendDst == GL11.GL_ONE) {
            return BlendMode.ADDITIVE;
        }
        if (blendSrc == GL11.GL_ONE && blendDst == GL11.GL_ONE_MINUS_SRC_ALPHA) {
            return BlendMode.PREMULTIPLIED_ALPHA;
        }
        if (cachedBlendMode != null && cachedBlendSrc == blendSrc && cachedBlendDst == blendDst) {
            return cachedBlendMode;
        }
        cachedBlendSrc = blendSrc;
        cachedBlendDst = blendDst;
        cachedBlendMode = BlendMode.of(blendSrc, blendDst);
        return cachedBlendMode;
    }

    private GlCapabilitiesProfile fallbackCapabilities() {
        GlCapabilitiesProfile cached = fallbackCapabilities;
        if (cached == null) {
            cached = fallbackBackend.probeCapabilities();
            fallbackCapabilities = cached;
        }
        return cached;
    }

    private static int compileAndLinkProgram(String vertSrc, String fragSrc, String label) {
        int vert = compileShader(GL20.GL_VERTEX_SHADER, vertSrc, label + "_VERT");
        if (vert == 0) {
            return 0;
        }
        int frag = compileShader(GL20.GL_FRAGMENT_SHADER, fragSrc, label + "_FRAG");
        if (frag == 0) {
            GL20.glDeleteShader(vert);
            return 0;
        }
        int program = GL20.glCreateProgram();
        GL20.glAttachShader(program, vert);
        GL20.glAttachShader(program, frag);
        GL30.glBindFragDataLocation(program, 0, "oColor");
        GL20.glLinkProgram(program);
        GL20.glDeleteShader(vert);
        GL20.glDeleteShader(frag);

        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-MagicLib] 着色器程序链接失败 (" + label + "): "
                    + GL20.glGetProgramInfoLog(program, INFO_LOG_MAX_LEN));
            GL20.glDeleteProgram(program);
            return 0;
        }
        return program;
    }

    private static int compileShader(int type, String source, String label) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-MagicLib] 着色器编译失败 (" + label + "): "
                    + GL20.glGetShaderInfoLog(shader, INFO_LOG_MAX_LEN));
            GL20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private void logFailureOnce(String message) {
        if (!loggedInitFailure) {
            loggedInitFailure = true;
            LOGGER.warn(message);
        }
    }

    private void logFailureOnce(String message, Throwable failure) {
        if (!loggedInitFailure) {
            loggedInitFailure = true;
            LOGGER.warn(message, failure);
        }
    }
}
