package github.kasuminova.ssoglib.render;

import github.kasuminova.ssoglib.pipeline.SpriteQuadMath;
import org.apache.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GLContext;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;
import java.util.Arrays;

public final class MrtQuadBatch {
    private static final Logger LOGGER = Logger.getLogger(MrtQuadBatch.class);

    private static final int MAX_TEXTURE_SLOTS = 16;
    private static final int MAX_BATCH_QUADS = 2048;
    private static final int VBO_CAPACITY_QUADS = 16383;
    private static final int VERTS_PER_QUAD = 4;
    private static final int INDICES_PER_QUAD = 6;
    private static final int FLOATS_PER_VERT = 16;
    private static final int VERTEX_STRIDE_BYTES = FLOATS_PER_VERT * Float.BYTES;
    private static final int QUAD_STRIDE_BYTES = VERTS_PER_QUAD * VERTEX_STRIDE_BYTES;
    private static final long VBO_SIZE_BYTES = (long) VBO_CAPACITY_QUADS * QUAD_STRIDE_BYTES;
    private static final int MAX_BATCH_FLOATS = MAX_BATCH_QUADS * VERTS_PER_QUAD * FLOATS_PER_VERT;

    private int batchProgram;
    private int uBatchOrtho = -1;

    private int barrelProgram;
    private int uBarrelNormMat = -1;
    private int uBarrelFlags = -1;

    private int vaoId;
    private int vboId;
    private int eboId;
    private int dummyTexId;

    private boolean ready;

    private final ByteBuffer vertexBytes = ByteBuffer
            .allocateDirect(MAX_BATCH_FLOATS * Float.BYTES)
            .order(ByteOrder.nativeOrder());
    private final FloatBuffer vertexFloats = vertexBytes.asFloatBuffer();
    private final float[] cornerScratch = new float[8];
    private final float[] normMatScratch = new float[4];

    private final int[] pendingSlots = new int[MAX_TEXTURE_SLOTS];
    private final int[] boundSlots = new int[MAX_TEXTURE_SLOTS];
    private int pendingSlotCount;

    private int quadCount;
    private int vboQuadCursor;
    private int currentBlendSrc = -1;
    private int currentBlendDst = -1;
    private boolean writeNormSurfEnabled = true;
    private boolean batchStateActive;

    public boolean initialize() {
        destroy();
        if (!GLContext.getCapabilities().OpenGL30) {
            return false;
        }

        batchProgram = compileMrtBatchProgram();
        if (batchProgram == 0) {
            return false;
        }
        barrelProgram = compileMrtBarrelProgram();
        if (barrelProgram == 0) {
            destroy();
            return false;
        }

        dummyTexId = createWhite1x1Texture();

        vaoId = GL30.glGenVertexArrays();
        vboId = GL15.glGenBuffers();
        eboId = GL15.glGenBuffers();

        GL30.glBindVertexArray(vaoId);

        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vboId);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, VBO_SIZE_BYTES, GL15.GL_STREAM_DRAW);

        ShortBuffer indices = BufferUtils.createShortBuffer(VBO_CAPACITY_QUADS * INDICES_PER_QUAD);
        for (int q = 0; q < VBO_CAPACITY_QUADS; q++) {
            short v = (short) (q * 4);
            indices.put(v);
            indices.put((short) (v + 1));
            indices.put((short) (v + 2));
            indices.put(v);
            indices.put((short) (v + 2));
            indices.put((short) (v + 3));
        }
        indices.flip();
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, eboId);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, indices, GL15.GL_STATIC_DRAW);

        GL20.glEnableVertexAttribArray(0);
        GL20.glVertexAttribPointer(0, 2, GL11.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 0L);
        GL20.glEnableVertexAttribArray(1);
        GL20.glVertexAttribPointer(1, 2, GL11.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 2L * Float.BYTES);
        GL20.glEnableVertexAttribArray(2);
        GL20.glVertexAttribPointer(2, 4, GL11.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 4L * Float.BYTES);
        GL20.glEnableVertexAttribArray(3);
        GL20.glVertexAttribPointer(3, 4, GL11.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 8L * Float.BYTES);
        GL20.glEnableVertexAttribArray(4);
        GL20.glVertexAttribPointer(4, 4, GL11.GL_FLOAT, false, VERTEX_STRIDE_BYTES, 12L * Float.BYTES);

        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 0);

        ready = true;
        return true;
    }

    public boolean isReady() {
        return ready;
    }

    public void beginFrame(float llx, float lly, float visibleWidth, float visibleHeight) {
        quadCount = 0;
        pendingSlotCount = 0;
        vertexFloats.clear();
        Arrays.fill(boundSlots, -1);
        currentBlendSrc = -1;
        currentBlendDst = -1;
        writeNormSurfEnabled = true;

        GL11.glEnable(GL11.GL_BLEND);
        GL30.glColorMaski(0, true, true, true, true);
        GL30.glColorMaski(1, true, true, true, true);
        GL30.glColorMaski(2, true, true, true, true);

        GL20.glUseProgram(batchProgram);
        GL20.glUniform4f(uBatchOrtho, llx, lly, 2.0f / visibleWidth, 2.0f / visibleHeight);
        GL30.glBindVertexArray(vaoId);
        batchStateActive = true;
    }

    public void setWriteNormSurf(boolean enabled) {
        if (writeNormSurfEnabled == enabled) {
            return;
        }
        flush();
        writeNormSurfEnabled = enabled;
        GL30.glColorMaski(1, enabled, enabled, enabled, enabled);
        GL30.glColorMaski(2, enabled, enabled, enabled, enabled);
    }

    public void drawQuad(int baseTexId, int matTexId, int normTexId, int surfTexId,
                         int blendSrc, int blendDst,
                         float pivotX, float pivotY,
                         float width, float height,
                         float centerX, float centerY,
                         float spriteAngleDeg,
                         float texX, float texY, float texWidth, float texHeight,
                         float matR, float matG, float matB, float matA,
                         float normAngleDeg, float oneMinusFlatness, float normSurfAlpha) {
        if (baseTexId <= 0) {
            return;
        }
        if (!batchStateActive) {
            resumeBatchState();
        }

        if (blendSrc != currentBlendSrc || blendDst != currentBlendDst) {
            flush();
            GL11.glBlendFunc(blendSrc, blendDst);
            currentBlendSrc = blendSrc;
            currentBlendDst = blendDst;
        } else if (quadCount >= MAX_BATCH_QUADS) {
            flush();
        }

        int effMat = matTexId > 0 ? matTexId : 0;
        int effNorm = (normTexId > 0 && oneMinusFlatness >= -0.5f) ? normTexId : 0;
        int effSurf = surfTexId > 0 ? surfTexId : 0;

        if (!canFitTextures(baseTexId, effMat, effNorm, effSurf)) {
            flush();
        }

        int baseSlot = allocateSlot(baseTexId);
        int matSlot = effMat > 0 ? allocateSlot(effMat) : -1;
        int normSlot = effNorm > 0 ? allocateSlot(effNorm) : -1;
        int surfSlot = effSurf > 0 ? allocateSlot(effSurf) : -1;
        float packedSlots = (float) SpriteQuadMath.packTextureSlots(baseSlot, matSlot, normSlot, surfSlot);

        SpriteQuadMath.computeCenteredQuadCorners(
                pivotX, pivotY, width, height, centerX, centerY, spriteAngleDeg, cornerScratch);

        float m00;
        float m01;
        float m10;
        float m11;
        if (normSlot >= 0) {
            float flipH = width < 0.0f ? -1.0f : 1.0f;
            float flipV = height < 0.0f ? -1.0f : 1.0f;
            SpriteQuadMath.computeNormalMatrix2x2(normAngleDeg, flipH, flipV, normMatScratch);
            m00 = normMatScratch[0];
            m01 = normMatScratch[1];
            m10 = normMatScratch[2];
            m11 = normMatScratch[3];
        } else {
            m00 = 1.0f;
            m01 = 0.0f;
            m10 = 0.0f;
            m11 = 1.0f;
            oneMinusFlatness = -1.0f;
        }

        float u0 = texX;
        float v0 = texY;
        float u1 = texX + texWidth;
        float v1 = texY + texHeight;

        putVertex(cornerScratch[0], cornerScratch[1], u0, v0,
                matR, matG, matB, matA, m00, m01, m10, m11, packedSlots, oneMinusFlatness, normSurfAlpha);
        putVertex(cornerScratch[2], cornerScratch[3], u1, v0,
                matR, matG, matB, matA, m00, m01, m10, m11, packedSlots, oneMinusFlatness, normSurfAlpha);
        putVertex(cornerScratch[4], cornerScratch[5], u1, v1,
                matR, matG, matB, matA, m00, m01, m10, m11, packedSlots, oneMinusFlatness, normSurfAlpha);
        putVertex(cornerScratch[6], cornerScratch[7], u0, v1,
                matR, matG, matB, matA, m00, m01, m10, m11, packedSlots, oneMinusFlatness, normSurfAlpha);
        quadCount++;
    }

    /**
     * 暂停批处理并切入固定管线兼容 MRT Shader，供 weapon.renderBarrel 单次调用同步写入三个附件。
     */
    public void beginBarrelRender(int matTexId, int normTexId, int surfTexId,
                                  float angleDeg, float flipH, float flipV,
                                  float oneMinusFlatness) {
        flush();
        if (batchStateActive) {
            GL30.glBindVertexArray(0);
            batchStateActive = false;
        }
        GL20.glUseProgram(barrelProgram);

        int effTex1 = matTexId > 0 ? matTexId : dummyTexId;
        int effTex2 = normTexId > 0 ? normTexId : dummyTexId;
        int effTex3 = surfTexId > 0 ? surfTexId : dummyTexId;

        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, effTex1);
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, effTex2);
        GL13.glActiveTexture(GL13.GL_TEXTURE3);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, effTex3);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);

        boundSlots[0] = -1;
        boundSlots[1] = effTex1;
        boundSlots[2] = effTex2;
        boundSlots[3] = effTex3;
        currentBlendSrc = -1;
        currentBlendDst = -1;

        float effFlatness = normTexId > 0 ? oneMinusFlatness : -1.0f;
        if (effFlatness >= -0.5f) {
            SpriteQuadMath.computeNormalMatrix2x2(angleDeg, flipH, flipV, normMatScratch);
            GL20.glUniform4f(uBarrelNormMat, normMatScratch[0], normMatScratch[1], normMatScratch[2], normMatScratch[3]);
        } else {
            GL20.glUniform4f(uBarrelNormMat, 1.0f, 0.0f, 0.0f, 1.0f);
        }
        GL20.glUniform4f(uBarrelFlags, matTexId > 0 ? 1.0f : 0.0f, effFlatness, surfTexId > 0 ? 1.0f : 0.0f, 1.0f);
    }

    /**
     * 暂停批处理并解除自定义 Shader/VAO，供外部固定管线绘制（如 Tessellate 模板或 MapObjectAPI）使用。
     */
    public void suspendForExternalDraw() {
        flush();
        if (batchStateActive) {
            GL30.glBindVertexArray(0);
            batchStateActive = false;
        }
        GL20.glUseProgram(0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        Arrays.fill(boundSlots, -1);
        currentBlendSrc = -1;
        currentBlendDst = -1;
    }

    public void resumeBatchState() {
        if (batchStateActive) {
            return;
        }
        GL11.glEnable(GL11.GL_BLEND);
        GL30.glColorMaski(0, true, true, true, true);
        GL30.glColorMaski(1, writeNormSurfEnabled, writeNormSurfEnabled, writeNormSurfEnabled, writeNormSurfEnabled);
        GL30.glColorMaski(2, writeNormSurfEnabled, writeNormSurfEnabled, writeNormSurfEnabled, writeNormSurfEnabled);
        GL20.glUseProgram(batchProgram);
        GL30.glBindVertexArray(vaoId);
        Arrays.fill(boundSlots, -1);
        currentBlendSrc = -1;
        currentBlendDst = -1;
        batchStateActive = true;
    }

    public void flush() {
        if (quadCount == 0) {
            return;
        }
        boolean touchedNonZeroUnit = false;
        for (int i = 0; i < pendingSlotCount; i++) {
            int texId = pendingSlots[i];
            if (boundSlots[i] != texId) {
                GL13.glActiveTexture(GL13.GL_TEXTURE0 + i);
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, texId);
                boundSlots[i] = texId;
                if (i != 0) {
                    touchedNonZeroUnit = true;
                }
            }
        }
        if (touchedNonZeroUnit) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }

        vertexFloats.flip();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, vboId);
        if (vboQuadCursor + quadCount > VBO_CAPACITY_QUADS) {
            GL15.glBufferData(GL15.GL_ARRAY_BUFFER, VBO_SIZE_BYTES, GL15.GL_STREAM_DRAW);
            vboQuadCursor = 0;
        }
        long byteOffset = (long) vboQuadCursor * QUAD_STRIDE_BYTES;
        long indexByteOffset = (long) vboQuadCursor * INDICES_PER_QUAD * Short.BYTES;
        GL15.glBufferSubData(GL15.GL_ARRAY_BUFFER, byteOffset, vertexFloats);
        GL11.glDrawElements(GL11.GL_TRIANGLES, quadCount * INDICES_PER_QUAD, GL11.GL_UNSIGNED_SHORT, indexByteOffset);

        vboQuadCursor += quadCount;
        vertexFloats.clear();
        quadCount = 0;
        pendingSlotCount = 0;
    }

    public void endFrame() {
        flush();
        if (!writeNormSurfEnabled) {
            GL30.glColorMaski(1, true, true, true, true);
            GL30.glColorMaski(2, true, true, true, true);
            writeNormSurfEnabled = true;
        }
        if (batchStateActive) {
            GL30.glBindVertexArray(0);
            batchStateActive = false;
        }
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL20.glUseProgram(0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    public void destroy() {
        ready = false;
        batchStateActive = false;
        vboQuadCursor = 0;
        if (batchProgram != 0) {
            GL20.glDeleteProgram(batchProgram);
            batchProgram = 0;
        }
        if (barrelProgram != 0) {
            GL20.glDeleteProgram(barrelProgram);
            barrelProgram = 0;
        }
        if (vaoId != 0) {
            GL30.glDeleteVertexArrays(vaoId);
            vaoId = 0;
        }
        if (vboId != 0) {
            GL15.glDeleteBuffers(vboId);
            vboId = 0;
        }
        if (eboId != 0) {
            GL15.glDeleteBuffers(eboId);
            eboId = 0;
        }
        if (dummyTexId != 0) {
            GL11.glDeleteTextures(dummyTexId);
            dummyTexId = 0;
        }
    }

    private boolean canFitTextures(int t0, int t1, int t2, int t3) {
        int needed = 0;
        if (findSlot(t0) < 0) {
            needed++;
        }
        if (t1 > 0 && t1 != t0 && findSlot(t1) < 0) {
            needed++;
        }
        if (t2 > 0 && t2 != t0 && t2 != t1 && findSlot(t2) < 0) {
            needed++;
        }
        if (t3 > 0 && t3 != t0 && t3 != t1 && t3 != t2 && findSlot(t3) < 0) {
            needed++;
        }
        return pendingSlotCount + needed <= MAX_TEXTURE_SLOTS;
    }

    private int findSlot(int texId) {
        for (int i = 0; i < pendingSlotCount; i++) {
            if (pendingSlots[i] == texId) {
                return i;
            }
        }
        return -1;
    }

    private int allocateSlot(int texId) {
        int existing = findSlot(texId);
        if (existing >= 0) {
            return existing;
        }
        int slot = pendingSlotCount++;
        pendingSlots[slot] = texId;
        return slot;
    }

    private void putVertex(float x, float y, float u, float v,
                           float matR, float matG, float matB, float matA,
                           float m00, float m01, float m10, float m11,
                           float packedSlots, float oneMinusFlatness, float normSurfAlpha) {
        vertexFloats.put(x).put(y).put(u).put(v)
                .put(matR).put(matG).put(matB).put(matA)
                .put(m00).put(m01).put(m10).put(m11)
                .put(packedSlots).put(oneMinusFlatness).put(normSurfAlpha).put(0.0f);
    }

    private int compileMrtBatchProgram() {
        int vert = compileShader(GL20.GL_VERTEX_SHADER, GlibShaderSources.MRT_BATCH_VERT, "MRT_BATCH_VERT");
        if (vert == 0) {
            return 0;
        }
        int frag = compileShader(GL20.GL_FRAGMENT_SHADER, GlibShaderSources.MRT_BATCH_FRAG, "MRT_BATCH_FRAG");
        if (frag == 0) {
            GL20.glDeleteShader(vert);
            return 0;
        }
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vert);
        GL20.glAttachShader(prog, frag);

        GL20.glBindAttribLocation(prog, 0, "aPos");
        GL20.glBindAttribLocation(prog, 1, "aUv");
        GL20.glBindAttribLocation(prog, 2, "aMatTint");
        GL20.glBindAttribLocation(prog, 3, "aNormMat");
        GL20.glBindAttribLocation(prog, 4, "aFlags");

        GL30.glBindFragDataLocation(prog, 0, "oMaterial");
        GL30.glBindFragDataLocation(prog, 1, "oNormal");
        GL30.glBindFragDataLocation(prog, 2, "oSurface");

        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vert);
        GL20.glDeleteShader(frag);

        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-GraphicsLib] MRT Batch 着色器链接失败: " + GL20.glGetProgramInfoLog(prog, 2048));
            GL20.glDeleteProgram(prog);
            return 0;
        }

        GL20.glUseProgram(prog);
        for (int i = 0; i < MAX_TEXTURE_SLOTS; i++) {
            GL20.glUniform1i(GL20.glGetUniformLocation(prog, "uTex" + i), i);
        }
        uBatchOrtho = GL20.glGetUniformLocation(prog, "uOrtho");
        GL20.glUseProgram(0);
        return prog;
    }

    private int compileMrtBarrelProgram() {
        int vert = compileShader(GL20.GL_VERTEX_SHADER, GlibShaderSources.MRT_BARREL_VERT, "MRT_BARREL_VERT");
        if (vert == 0) {
            return 0;
        }
        int frag = compileShader(GL20.GL_FRAGMENT_SHADER, GlibShaderSources.MRT_BARREL_FRAG, "MRT_BARREL_FRAG");
        if (frag == 0) {
            GL20.glDeleteShader(vert);
            return 0;
        }
        int prog = GL20.glCreateProgram();
        GL20.glAttachShader(prog, vert);
        GL20.glAttachShader(prog, frag);

        GL30.glBindFragDataLocation(prog, 0, "oMaterial");
        GL30.glBindFragDataLocation(prog, 1, "oNormal");
        GL30.glBindFragDataLocation(prog, 2, "oSurface");

        GL20.glLinkProgram(prog);
        GL20.glDeleteShader(vert);
        GL20.glDeleteShader(frag);

        if (GL20.glGetProgrami(prog, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-GraphicsLib] MRT Barrel 着色器链接失败: " + GL20.glGetProgramInfoLog(prog, 2048));
            GL20.glDeleteProgram(prog);
            return 0;
        }

        GL20.glUseProgram(prog);
        GL20.glUniform1i(GL20.glGetUniformLocation(prog, "uTexBase"), 0);
        GL20.glUniform1i(GL20.glGetUniformLocation(prog, "uTexMat"), 1);
        GL20.glUniform1i(GL20.glGetUniformLocation(prog, "uTexNorm"), 2);
        GL20.glUniform1i(GL20.glGetUniformLocation(prog, "uTexSurf"), 3);
        uBarrelNormMat = GL20.glGetUniformLocation(prog, "uNormMat");
        uBarrelFlags = GL20.glGetUniformLocation(prog, "uFlags");
        GL20.glUseProgram(0);
        return prog;
    }

    static int compileShader(int type, String source, String label) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, source);
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            LOGGER.error("[SSO-GraphicsLib] 着色器编译失败 (" + label + "): " + GL20.glGetShaderInfoLog(shader, 2048));
            GL20.glDeleteShader(shader);
            return 0;
        }
        return shader;
    }

    private static int createWhite1x1Texture() {
        int tex = GL11.glGenTextures();
        ByteBuffer pixel = BufferUtils.createByteBuffer(4);
        pixel.put((byte) 255).put((byte) 255).put((byte) 255).put((byte) 255).flip();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, 1, 1, 0, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixel);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        return tex;
    }
}
