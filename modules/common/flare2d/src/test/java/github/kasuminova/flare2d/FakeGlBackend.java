package github.kasuminova.flare2d;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL43;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class FakeGlBackend implements GlBackend {

    record DrawCall(
            String kind,
            int mode,
            int first,
            int count,
            int instanceCount,
            int baseInstance,
            int program,
            int vao,
            int[] boundTextures
    ) {
    }

    record DrawStateSnapshot(
            boolean blendEnabled,
            int blendSrcRgb,
            int blendDstRgb,
            boolean stencilEnabled,
            int stencilFunc,
            int stencilRef,
            int stencilValueMask,
            int stencilWriteMask
    ) {
    }

    private GlCapabilitiesProfile capabilities;

    private int  nextVaoId          = 10;
    private int  nextBufferId       = 100;
    private int  nextTextureId      = 200;
    private int  nextFboId          = 300;
    private int  nextRboId          = 400;
    private int  nextShaderId       = 1000;
    private int  nextProgramId      = 2000;
    private long nextSyncId         = 5000L;
    private long nextBindlessHandle = 9000L;

    final List<String> calls = new ArrayList<>();

    final List<DrawCall>          drawCalls  = new ArrayList<>();
    final List<DrawStateSnapshot> drawStates = new ArrayList<>();

    final Map<Integer, ByteBuffer> buffers = new HashMap<>();

    final Map<Integer, Map<String, Integer>> uniformBindings    = new HashMap<>();
    final Map<Integer, List<String>>         programFragOutputs = new HashMap<>();

    final Map<Integer, Integer> ssboIndexedBindings = new HashMap<>();

    final Map<Integer, Long> textureBindlessHandles  = new HashMap<>();
    final Set<Long>          residentBindlessHandles = new HashSet<>();

    final List<Long> createdSyncs = new ArrayList<>();
    final List<Long> waitedSyncs  = new ArrayList<>();
    final List<Long> deletedSyncs = new ArrayList<>();

    int     programLinkCount;
    int     framebufferStatus    = GL30.GL_FRAMEBUFFER_COMPLETE;
    boolean failOnVertexAttribPointer;
    boolean failOnCompileShader;
    boolean failMapBufferRange;
    int     nextClientWaitStatus = GL32.GL_CONDITION_SATISFIED;

    final List<Integer> mapBufferRangeAccessFlags = new ArrayList<>();

    int currentProgram;
    int currentVao;
    int currentArrayBuffer;
    int currentVao0ElementArrayBuffer;
    int currentGenericUbo;
    int currentGenericSsbo;
    int currentDrawFramebuffer;
    int currentReadFramebuffer;
    int currentRenderbuffer;
    int lastReadPixelsReadFbo    = -1;
    int currentActiveTextureUnit = GL13.GL_TEXTURE0;

    final Map<Integer, Integer> vaoElementArrayBuffers = new HashMap<>();

    final int[]     boundTex2d   = new int[32];
    final boolean[] tex2dEnabled = new boolean[32];

    boolean blendEnabled;
    int     blendSrcRgb   = GL11.GL_ONE;
    int     blendDstRgb   = GL11.GL_ZERO;
    int     blendSrcAlpha = GL11.GL_ONE;
    int     blendDstAlpha = GL11.GL_ZERO;
    int     blendEqRgb    = GL14.GL_FUNC_ADD;
    int     blendEqAlpha  = GL14.GL_FUNC_ADD;
    boolean alphaTestEnabled;
    int     alphaFunc     = GL11.GL_ALWAYS;
    float   alphaRef;
    boolean depthTestEnabled;
    boolean scissorTestEnabled;
    boolean cullFaceEnabled;

    boolean stencilEnabled;
    int     stencilWriteMask     = 0xFF;
    int     stencilFunc          = GL11.GL_ALWAYS;
    int     stencilRef;
    int     stencilValueMask     = 0xFF;
    int     stencilFail          = GL11.GL_KEEP;
    int     stencilDepthFail     = GL11.GL_KEEP;
    int     stencilPass          = GL11.GL_KEEP;
    int     stencilBackWriteMask = 0xFF;
    int     stencilBackFunc      = GL11.GL_ALWAYS;
    int     stencilBackRef;
    int     stencilBackValueMask = 0xFF;
    int     stencilBackFail      = GL11.GL_KEEP;
    int     stencilBackDepthFail = GL11.GL_KEEP;
    int     stencilBackPass      = GL11.GL_KEEP;
    int     clearStencilValue;
    int     stencilBits          = 8;

    final int[]   viewport   = {0, 0, 1280, 720};
    final int[]   scissorBox = {0, 0, 1280, 720};
    final float[] clearColor = {0.0f, 0.0f, 0.0f, 0.0f};

    boolean colorMaskR = true;
    boolean colorMaskG = true;
    boolean colorMaskB = true;
    boolean colorMaskA = true;

    final boolean[][]        attachmentColorMasks = new boolean[8][4];
    final Map<Integer, Long> vaoAttribOffsets     = new HashMap<>();

    FakeGlBackend(final GlCapabilitiesProfile capabilities) {
        this.capabilities = capabilities;
        for (boolean[] mask : attachmentColorMasks) {
            Arrays.fill(mask, true);
        }
    }

    static GlCapabilitiesProfile fullModernCapabilities() {
        return new GlCapabilitiesProfile(
                true, true, true, true, false,
                16, 32, 16, 10, "FakeVendor", "FakeRenderer"
        );
    }

    static GlCapabilitiesProfile gl33OnlyCapabilities() {
        return new GlCapabilitiesProfile(
                true, false, false, false, false,
                8, 16, 16, 10, "FakeVendor", "FakeGL33"
        );
    }

    void setCapabilities(final GlCapabilitiesProfile capabilities) {
        this.capabilities = capabilities;
    }

    void clearCallLog() {
        calls.clear();
    }

    @Override
    public GlCapabilitiesProfile probeCapabilities() {
        calls.add("probeCapabilities");
        return capabilities;
    }

    @Override
    public int createVertexArray() {
        final int id = nextVaoId++;
        calls.add("createVertexArray:" + id);
        return id;
    }

    @Override
    public void bindVertexArray(final int vao) {
        currentVao = vao;
        calls.add("bindVertexArray:" + vao);
    }

    @Override
    public void deleteVertexArray(final int vao) {
        calls.add("deleteVertexArray:" + vao);
    }

    @Override
    public void enableVertexAttribArray(final int location) {
        calls.add("enableVertexAttribArray:" + location);
    }

    @Override
    public void vertexAttribPointer(final int location, final int components, final int glType,
                                    final boolean normalized, final int strideBytes, final long byteOffset) {
        if (failOnVertexAttribPointer) {
            throw new IllegalStateException("模拟 VAO 属性配置失败");
        }
        vaoAttribOffsets.put(location, byteOffset);
        calls.add("vertexAttribPointer:" + location + ":" + components + ":" + strideBytes + ":" + byteOffset);
    }

    @Override
    public void vertexAttribIPointer(final int location, final int components, final int glType,
                                     final int strideBytes, final long byteOffset) {
        if (failOnVertexAttribPointer) {
            throw new IllegalStateException("模拟 VAO 整数属性配置失败");
        }
        vaoAttribOffsets.put(location, byteOffset);
        calls.add("vertexAttribIPointer:" + location + ":" + components + ":" + glType + ":" + strideBytes + ":" + byteOffset);
    }

    @Override
    public void vertexAttribDivisor(final int location, final int divisor) {
        calls.add("vertexAttribDivisor:" + location + ":" + divisor);
    }

    @Override
    public int createBuffer() {
        final int id = nextBufferId++;
        calls.add("createBuffer:" + id);
        return id;
    }

    @Override
    public void bindBuffer(final int target, final int buffer) {
        if (target == GL15.GL_ARRAY_BUFFER) {
            currentArrayBuffer = buffer;
        } else if (target == GL15.GL_ELEMENT_ARRAY_BUFFER) {
            if (currentVao == 0) {
                currentVao0ElementArrayBuffer = buffer;
            } else {
                vaoElementArrayBuffers.put(currentVao, buffer);
            }
        } else if (target == GL31.GL_UNIFORM_BUFFER) {
            currentGenericUbo = buffer;
        } else if (target == GL43.GL_SHADER_STORAGE_BUFFER) {
            currentGenericSsbo = buffer;
        }
        calls.add("bindBuffer:" + target + ":" + buffer);
    }

    @Override
    public void bufferData(final int target, final long sizeBytes, final int usage) {
        if (target == GL15.GL_ARRAY_BUFFER && currentArrayBuffer != 0) {
            buffers.put(currentArrayBuffer, ByteBuffer.allocate((int) sizeBytes).order(ByteOrder.nativeOrder()));
        }
        calls.add("bufferData:" + target + ":" + sizeBytes);
    }

    @Override
    public void bufferData(final int target, final ByteBuffer data, final int usage) {
        final int len = data.remaining();
        final ByteBuffer copy = ByteBuffer.allocate(len).order(ByteOrder.nativeOrder());
        copy.put(data.duplicate()).flip();
        if (target == GL15.GL_ARRAY_BUFFER && currentArrayBuffer != 0) {
            buffers.put(currentArrayBuffer, copy);
        }
        calls.add("bufferData:" + target + ":" + len);
    }

    @Override
    public void bufferStorage(final int target, final long sizeBytes, final int flags) {
        if (!capabilities.bufferStorage()) {
            throw new UnsupportedOperationException("bufferStorage unsupported");
        }
        if (target == GL15.GL_ARRAY_BUFFER && currentArrayBuffer != 0) {
            buffers.put(currentArrayBuffer, ByteBuffer.allocate((int) sizeBytes).order(ByteOrder.nativeOrder()));
        }
        calls.add("bufferStorage:" + target + ":" + sizeBytes);
    }

    @Override
    public @Nullable ByteBuffer mapBufferRange(final int target, final long offset, final long length, final int accessFlags) {
        calls.add("mapBufferRange:" + target + ":" + offset + ":" + length);
        mapBufferRangeAccessFlags.add(accessFlags);
        if (target == GL15.GL_ARRAY_BUFFER) {
            if (failMapBufferRange) {
                return null;
            }
            final ByteBuffer buf = buffers.get(currentArrayBuffer);
            if (buf == null) {
                return null;
            }
            return buf.slice((int) offset, (int) length).order(ByteOrder.nativeOrder());
        }
        return null;
    }

    @Override
    public void bufferSubData(final int target, final long offset, final ByteBuffer data) {
        final ByteBuffer dst = buffers.get(currentArrayBuffer);
        if (dst != null) {
            final int len = data.remaining();
            final byte[] tmp = new byte[len];
            data.get(data.position(), tmp, 0, len);
            dst.put((int) offset, tmp, 0, len);
        }
        calls.add("bufferSubData:" + target + ":" + offset + ":" + data.remaining());
    }

    @Override
    public void bufferSubData(final int target, final long offset, final byte[] data, final int srcOffset, final int length) {
        final ByteBuffer dst = buffers.get(currentArrayBuffer);
        if (dst != null) {
            dst.put((int) offset, data, srcOffset, length);
        }
        calls.add("bufferSubData:" + target + ":" + offset + ":" + length);
    }

    @Override
    public void unmapBuffer(final int target) {
        calls.add("unmapBuffer:" + target);
    }

    @Override
    public void bindBufferBase(final int target, final int index, final int buffer) {
        if (target == GL43.GL_SHADER_STORAGE_BUFFER) {
            ssboIndexedBindings.put(index, buffer);
            currentGenericSsbo = buffer;
        }
        calls.add("bindBufferBase:" + target + ":" + index + ":" + buffer);
    }

    @Override
    public void copyBufferSubData(final int readTarget, final int writeTarget,
                                  final long readOffset, final long writeOffset, final long sizeBytes) {
        calls.add("copyBufferSubData:" + readTarget + ":" + writeTarget + ":" + readOffset + ":" + writeOffset + ":" + sizeBytes);
    }

    @Override
    public void deleteBuffer(final int buffer) {
        buffers.remove(buffer);
        calls.add("deleteBuffer:" + buffer);
    }

    @Override
    public long fenceSync() {
        final long id = nextSyncId++;
        createdSyncs.add(id);
        calls.add("fenceSync:" + id);
        return id;
    }

    @Override
    public int clientWaitSync(final long sync, final int flags, final long timeoutNanos) {
        waitedSyncs.add(sync);
        calls.add("clientWaitSync:" + sync);
        return nextClientWaitStatus;
    }

    @Override
    public void deleteSync(final long sync) {
        deletedSyncs.add(sync);
        calls.add("deleteSync:" + sync);
    }

    @Override
    public int compileShader(final int shaderType, final String source) {
        if (failOnCompileShader) {
            throw new IllegalStateException("模拟着色器编译失败");
        }
        final int id = nextShaderId++;
        calls.add("compileShader:" + shaderType + ":" + id);
        return id;
    }

    @Override
    public int linkProgram(final int vertexShader, final int fragmentShader, final List<String> fragDataOutputs) {
        final int id = nextProgramId++;
        programLinkCount++;
        uniformBindings.put(id, new HashMap<>());
        programFragOutputs.put(id, fragDataOutputs == null ? List.of() : List.copyOf(fragDataOutputs));
        calls.add("linkProgram:" + id);
        return id;
    }

    @Override
    public void deleteShader(final int shader) {
        calls.add("deleteShader:" + shader);
    }

    @Override
    public int getUniformLocation(final int program, final String name) {
        final int loc = Math.abs(name.hashCode() % 100) + 1;
        uniformBindings.computeIfAbsent(program, _ -> new HashMap<>()).put(name, -1);
        calls.add("getUniformLocation:" + program + ":" + name);
        return loc;
    }

    @Override
    public void uniform1i(final int location, final int value) {
        calls.add("uniform1i:" + location + ":" + value);
    }

    @Override
    public void uniform4i(final int location, final int x, final int y, final int z, final int w) {
        calls.add("uniform4i:" + location);
    }

    @Override
    public int getUniformBlockIndex(final int program, final String blockName) {
        calls.add("getUniformBlockIndex:" + program + ":" + blockName);
        return 0;
    }

    @Override
    public void uniformBlockBinding(final int program, final int blockIndex, final int bindingPoint) {
        calls.add("uniformBlockBinding:" + program + ":" + blockIndex + ":" + bindingPoint);
    }

    @Override
    public void uniform1f(final int location, final float value) {
        calls.add("uniform1f:" + location + ":" + value);
    }

    @Override
    public void uniform2f(final int location, final float x, final float y) {
        calls.add("uniform2f:" + location);
    }

    @Override
    public void uniform3f(final int location, final float x, final float y, final float z) {
        calls.add("uniform3f:" + location);
    }

    @Override
    public void uniform4f(final int location, final float x, final float y, final float z, final float w) {
        calls.add("uniform4f:" + location);
    }

    @Override
    public void uniformMatrix4fv(final int location, final boolean transpose, final float[] matrix) {
        calls.add("uniformMatrix4fv:" + location);
    }

    @Override
    public void useProgram(final int program) {
        currentProgram = program;
        calls.add("useProgram:" + program);
    }

    @Override
    public void deleteProgram(final int program) {
        calls.add("deleteProgram:" + program);
    }

    @Override
    public void enable(final int capability) {
        if (capability == GL11.GL_BLEND) {
            blendEnabled = true;
        } else if (capability == GL11.GL_ALPHA_TEST) {
            alphaTestEnabled = true;
        } else if (capability == GL11.GL_STENCIL_TEST) {
            stencilEnabled = true;
        } else if (capability == GL11.GL_DEPTH_TEST) {
            depthTestEnabled = true;
        } else if (capability == GL11.GL_SCISSOR_TEST) {
            scissorTestEnabled = true;
        } else if (capability == GL11.GL_CULL_FACE) {
            cullFaceEnabled = true;
        } else if (capability == GL11.GL_TEXTURE_2D) {
            final int unit = currentActiveTextureUnit - GL13.GL_TEXTURE0;
            if (unit >= 0 && unit < tex2dEnabled.length) {
                tex2dEnabled[unit] = true;
            }
        }
        calls.add("enable:" + capability);
    }

    @Override
    public void disable(final int capability) {
        if (capability == GL11.GL_BLEND) {
            blendEnabled = false;
        } else if (capability == GL11.GL_ALPHA_TEST) {
            alphaTestEnabled = false;
        } else if (capability == GL11.GL_STENCIL_TEST) {
            stencilEnabled = false;
        } else if (capability == GL11.GL_DEPTH_TEST) {
            depthTestEnabled = false;
        } else if (capability == GL11.GL_SCISSOR_TEST) {
            scissorTestEnabled = false;
        } else if (capability == GL11.GL_CULL_FACE) {
            cullFaceEnabled = false;
        } else if (capability == GL11.GL_TEXTURE_2D) {
            final int unit = currentActiveTextureUnit - GL13.GL_TEXTURE0;
            if (unit >= 0 && unit < tex2dEnabled.length) {
                tex2dEnabled[unit] = false;
            }
        }
        calls.add("disable:" + capability);
    }

    @Override
    public void blendFuncSeparate(final int srcRgb, final int dstRgb, final int srcAlpha, final int dstAlpha) {
        blendSrcRgb = srcRgb;
        blendDstRgb = dstRgb;
        blendSrcAlpha = srcAlpha;
        blendDstAlpha = dstAlpha;
        calls.add("blendFuncSeparate:" + srcRgb + ":" + dstRgb + ":" + srcAlpha + ":" + dstAlpha);
    }

    @Override
    public void blendEquationSeparate(final int modeRgb, final int modeAlpha) {
        blendEqRgb = modeRgb;
        blendEqAlpha = modeAlpha;
        calls.add("blendEquationSeparate:" + modeRgb + ":" + modeAlpha);
    }

    @Override
    public void alphaFunc(final int func, final float ref) {
        alphaFunc = func;
        alphaRef = ref;
        calls.add("alphaFunc:" + func + ":" + ref);
    }

    @Override
    public void activeTexture(final int textureUnit) {
        currentActiveTextureUnit = textureUnit;
        calls.add("activeTexture:" + (textureUnit - GL13.GL_TEXTURE0));
    }

    @Override
    public int createTexture() {
        final int id = nextTextureId++;
        calls.add("createTexture:" + id);
        return id;
    }

    @Override
    public void deleteTexture(final int textureId) {
        calls.add("deleteTexture:" + textureId);
    }

    @Override
    public boolean isTexture(final int textureId) {
        return textureId > 0;
    }

    @Override
    public void bindTexture(final int target, final int textureId) {
        if (target == GL11.GL_TEXTURE_2D) {
            bindTexture2d(textureId);
            return;
        }
        calls.add("bindTexture:" + target + ":" + textureId);
    }

    @Override
    public void bindTexture2d(final int textureId) {
        final int unit = currentActiveTextureUnit - GL13.GL_TEXTURE0;
        if (unit >= 0 && unit < boundTex2d.length) {
            boundTex2d[unit] = textureId;
        }
        calls.add("bindTexture2d:" + textureId);
    }

    @Override
    public void texParameteri(final int target, final int pname, final int param) {
        calls.add("texParameteri:" + target + ":" + pname + ":" + param);
    }

    @Override
    public void pixelStorei(final int pname, final int param) {
        calls.add("pixelStorei:" + pname + ":" + param);
    }

    @Override
    public void texImage1dNull(final int target, final int level, final int internalFormat,
                               final int width, final int format, final int type) {
        calls.add("texImage1dNull:" + target + ":" + level + ":" + width);
    }

    @Override
    public void texSubImage1d(final int target, final int level, final int xOffset,
                              final int width, final int format, final int type, final ByteBuffer pixels) {
        calls.add("texSubImage1d:" + target + ":" + level + ":" + xOffset + ":" + width);
    }

    @Override
    public void texImage2dNull(final int target, final int level, final int internalFormat,
                               final int width, final int height, final int format, final int type) {
        calls.add("texImage2dNull:" + target + ":" + level + ":" + width + "x" + height);
    }

    @Override
    public void texImage2d(final int target, final int level, final int internalFormat,
                           final int width, final int height, final int format, final int type,
                           final @Nullable ByteBuffer pixels) {
        calls.add("texImage2d:" + target + ":" + level + ":" + width + "x" + height);
    }

    @Override
    public void texSubImage2d(final int target, final int level, final int xOffset, final int yOffset,
                              final int width, final int height, final int format, final int type,
                              final ByteBuffer pixels) {
        calls.add("texSubImage2d:" + target + ":" + level + ":" + xOffset + "," + yOffset + ":" + width + "x" + height);
    }

    @Override
    public void compressedTexImage2d(final int target, final int level, final int internalFormat,
                                     final int width, final int height, final ByteBuffer data) {
        calls.add("compressedTexImage2d:" + target + ":" + level + ":" + width + "x" + height);
    }

    @Override
    public void generateMipmap(final int target) {
        calls.add("generateMipmap:" + target);
    }

    @Override
    public void copyTexImage2d(final int target, final int level, final int internalFormat,
                               final int x, final int y, final int width, final int height, final int border) {
        calls.add("copyTexImage2d:" + target + ":" + width + "x" + height);
    }

    @Override
    public void copyTexSubImage2d(final int target, final int level, final int xOffset, final int yOffset,
                                  final int x, final int y, final int width, final int height) {
        calls.add("copyTexSubImage2d:" + target + ":" + width + "x" + height);
    }

    @Override
    public int createFramebuffer() {
        final int id = nextFboId++;
        calls.add("createFramebuffer:" + id);
        return id;
    }

    @Override
    public void bindFramebuffer(final int target, final int framebuffer) {
        if (target == GL30.GL_FRAMEBUFFER) {
            currentDrawFramebuffer = framebuffer;
            currentReadFramebuffer = framebuffer;
        } else if (target == GL30.GL_DRAW_FRAMEBUFFER) {
            currentDrawFramebuffer = framebuffer;
        } else if (target == GL30.GL_READ_FRAMEBUFFER) {
            currentReadFramebuffer = framebuffer;
        }
        calls.add("bindFramebuffer:" + target + ":" + framebuffer);
    }

    @Override
    public void deleteFramebuffer(final int framebuffer) {
        calls.add("deleteFramebuffer:" + framebuffer);
    }

    @Override
    public void framebufferTexture2d(final int target, final int attachment, final int textarget,
                                     final int texture, final int level) {
        calls.add("framebufferTexture2d:" + attachment + ":" + texture);
    }

    @Override
    public void framebufferRenderbuffer(final int target, final int attachment,
                                        final int renderbufferTarget, final int renderbuffer) {
        calls.add("framebufferRenderbuffer:" + attachment + ":" + renderbuffer);
    }

    @Override
    public int checkFramebufferStatus(final int target) {
        calls.add("checkFramebufferStatus:" + target);
        return framebufferStatus;
    }

    @Override
    public void drawBuffers(final int[] attachments) {
        calls.add("drawBuffers:" + attachments.length);
    }

    @Override
    public int createRenderbuffer() {
        final int id = nextRboId++;
        calls.add("createRenderbuffer:" + id);
        return id;
    }

    @Override
    public void bindRenderbuffer(final int target, final int renderbuffer) {
        currentRenderbuffer = renderbuffer;
        calls.add("bindRenderbuffer:" + renderbuffer);
    }

    @Override
    public void renderbufferStorage(final int target, final int internalFormat, final int width, final int height) {
        calls.add("renderbufferStorage:" + internalFormat + ":" + width + "x" + height);
    }

    @Override
    public void renderbufferStorageMultisample(final int target, final int samples,
                                               final int internalFormat, final int width, final int height) {
        calls.add("renderbufferStorageMultisample:" + samples + ":" + width + "x" + height);
    }

    @Override
    public int getRenderbufferParameteri(final int target, final int pname) {
        return 0;
    }

    @Override
    public void deleteRenderbuffer(final int renderbuffer) {
        calls.add("deleteRenderbuffer:" + renderbuffer);
    }

    @Override
    public void blitFramebuffer(final int srcX0, final int srcY0, final int srcX1, final int srcY1,
                                final int dstX0, final int dstY0, final int dstX1, final int dstY1,
                                final int mask, final int filter) {
        calls.add("blitFramebuffer:" + srcX1 + "x" + srcY1 + "->" + dstX1 + "x" + dstY1);
    }

    @Override
    public void viewport(final int x, final int y, final int width, final int height) {
        viewport[0] = x;
        viewport[1] = y;
        viewport[2] = width;
        viewport[3] = height;
        calls.add("viewport:" + x + ":" + y + ":" + width + ":" + height);
    }

    @Override
    public void scissor(final int x, final int y, final int width, final int height) {
        scissorBox[0] = x;
        scissorBox[1] = y;
        scissorBox[2] = width;
        scissorBox[3] = height;
        calls.add("scissor:" + x + ":" + y + ":" + width + ":" + height);
    }

    @Override
    public void clearColor(final float red, final float green, final float blue, final float alpha) {
        clearColor[0] = red;
        clearColor[1] = green;
        clearColor[2] = blue;
        clearColor[3] = alpha;
        calls.add("clearColor:" + red + ":" + green + ":" + blue + ":" + alpha);
    }

    @Override
    public void clearStencil(final int value) {
        clearStencilValue = value;
        calls.add("clearStencil:" + value);
    }

    @Override
    public void clear(final int mask) {
        calls.add("clear:" + mask);
    }

    @Override
    public void colorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        colorMaskR = red;
        colorMaskG = green;
        colorMaskB = blue;
        colorMaskA = alpha;
        for (boolean[] mask : attachmentColorMasks) {
            mask[0] = red;
            mask[1] = green;
            mask[2] = blue;
            mask[3] = alpha;
        }
        calls.add("colorMask:" + red + ":" + green + ":" + blue + ":" + alpha);
    }

    @Override
    public void colorMaski(final int index, final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        if (index >= 0 && index < attachmentColorMasks.length) {
            attachmentColorMasks[index][0] = red;
            attachmentColorMasks[index][1] = green;
            attachmentColorMasks[index][2] = blue;
            attachmentColorMasks[index][3] = alpha;
        }
        calls.add("colorMaski:" + index + ":" + red + ":" + green + ":" + blue + ":" + alpha);
    }

    @Override
    public void stencilMask(final int mask) {
        stencilWriteMask = mask;
        stencilBackWriteMask = mask;
        calls.add("stencilMask:" + mask);
    }

    @Override
    public void stencilMaskSeparate(final int face, final int mask) {
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            stencilWriteMask = mask;
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            stencilBackWriteMask = mask;
        }
        calls.add("stencilMaskSeparate:" + face + ":" + mask);
    }

    @Override
    public void stencilFunc(final int func, final int ref, final int mask) {
        stencilFunc = func;
        stencilRef = ref;
        stencilValueMask = mask;
        stencilBackFunc = func;
        stencilBackRef = ref;
        stencilBackValueMask = mask;
        calls.add("stencilFunc:" + func + ":" + ref + ":" + mask);
    }

    @Override
    public void stencilFuncSeparate(final int face, final int func, final int ref, final int mask) {
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            stencilFunc = func;
            stencilRef = ref;
            stencilValueMask = mask;
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            stencilBackFunc = func;
            stencilBackRef = ref;
            stencilBackValueMask = mask;
        }
        calls.add("stencilFuncSeparate:" + face + ":" + func + ":" + ref + ":" + mask);
    }

    @Override
    public void stencilOp(final int sfail, final int dpfail, final int dppass) {
        stencilFail = sfail;
        stencilDepthFail = dpfail;
        stencilPass = dppass;
        stencilBackFail = sfail;
        stencilBackDepthFail = dpfail;
        stencilBackPass = dppass;
        calls.add("stencilOp:" + sfail + ":" + dpfail + ":" + dppass);
    }

    @Override
    public void stencilOpSeparate(final int face, final int sfail, final int dpfail, final int dppass) {
        if (face == GL11.GL_FRONT || face == GL11.GL_FRONT_AND_BACK) {
            stencilFail = sfail;
            stencilDepthFail = dpfail;
            stencilPass = dppass;
        }
        if (face == GL11.GL_BACK || face == GL11.GL_FRONT_AND_BACK) {
            stencilBackFail = sfail;
            stencilBackDepthFail = dpfail;
            stencilBackPass = dppass;
        }
        calls.add("stencilOpSeparate:" + face + ":" + sfail + ":" + dpfail + ":" + dppass);
    }

    @Override
    public void drawBuffer(final int mode) {
        calls.add("drawBuffer:" + mode);
    }

    @Override
    public void readBuffer(final int mode) {
        calls.add("readBuffer:" + mode);
    }

    @Override
    public void readPixels(final int x, final int y, final int width, final int height,
                           final int format, final int type, final ByteBuffer pixels) {
        lastReadPixelsReadFbo = currentReadFramebuffer;
        calls.add("readPixels:" + x + ":" + y + ":" + width + "x" + height);
    }

    @Override
    public long getTextureHandleArb(final int textureId) {
        final long handle = textureBindlessHandles.computeIfAbsent(textureId, _ -> nextBindlessHandle++);
        calls.add("getTextureHandleArb:" + textureId + ":" + handle);
        return handle;
    }

    @Override
    public void makeTextureHandleResidentArb(final long handle) {
        residentBindlessHandles.add(handle);
        calls.add("makeTextureHandleResidentArb:" + handle);
    }

    @Override
    public void makeTextureHandleNonResidentArb(final long handle) {
        residentBindlessHandles.remove(handle);
        calls.add("makeTextureHandleNonResidentArb:" + handle);
    }

    @Override
    public int getError() {
        return GL11.GL_NO_ERROR;
    }

    @Override
    public boolean getBoolean(final int pname) {
        return false;
    }

    @Override
    public String getString(final int pname) {
        return "";
    }

    @Override
    public int getInteger(final int pname) {
        calls.add("getInteger:" + pname);
        return switch (pname) {
            case GL20.GL_CURRENT_PROGRAM -> currentProgram;
            case GL30.GL_VERTEX_ARRAY_BINDING -> currentVao;
            case GL15.GL_ARRAY_BUFFER_BINDING -> currentArrayBuffer;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING -> currentVao0ElementArrayBuffer;
            case GL31.GL_UNIFORM_BUFFER_BINDING -> currentGenericUbo;
            case GL43.GL_SHADER_STORAGE_BUFFER_BINDING -> currentGenericSsbo;
            case GL30.GL_DRAW_FRAMEBUFFER_BINDING -> currentDrawFramebuffer;
            case GL30.GL_READ_FRAMEBUFFER_BINDING -> currentReadFramebuffer;
            case GL30.GL_RENDERBUFFER_BINDING -> currentRenderbuffer;
            case GL13.GL_ACTIVE_TEXTURE -> currentActiveTextureUnit;
            case GL11.GL_TEXTURE_BINDING_2D -> {
                final int unit = currentActiveTextureUnit - GL13.GL_TEXTURE0;
                yield (unit >= 0 && unit < boundTex2d.length) ? boundTex2d[unit] : 0;
            }
            case GL14.GL_BLEND_SRC_RGB -> blendSrcRgb;
            case GL14.GL_BLEND_DST_RGB -> blendDstRgb;
            case GL14.GL_BLEND_SRC_ALPHA -> blendSrcAlpha;
            case GL14.GL_BLEND_DST_ALPHA -> blendDstAlpha;
            case GL20.GL_BLEND_EQUATION_RGB -> blendEqRgb;
            case GL20.GL_BLEND_EQUATION_ALPHA -> blendEqAlpha;
            case GL11.GL_ALPHA_TEST_FUNC -> alphaFunc;
            case GL11.GL_STENCIL_WRITEMASK -> stencilWriteMask;
            case GL11.GL_STENCIL_FUNC -> stencilFunc;
            case GL11.GL_STENCIL_REF -> stencilRef;
            case GL11.GL_STENCIL_VALUE_MASK -> stencilValueMask;
            case GL11.GL_STENCIL_FAIL -> stencilFail;
            case GL11.GL_STENCIL_PASS_DEPTH_FAIL -> stencilDepthFail;
            case GL11.GL_STENCIL_PASS_DEPTH_PASS -> stencilPass;
            case GL20.GL_STENCIL_BACK_WRITEMASK -> stencilBackWriteMask;
            case GL20.GL_STENCIL_BACK_FUNC -> stencilBackFunc;
            case GL20.GL_STENCIL_BACK_REF -> stencilBackRef;
            case GL20.GL_STENCIL_BACK_VALUE_MASK -> stencilBackValueMask;
            case GL20.GL_STENCIL_BACK_FAIL -> stencilBackFail;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_FAIL -> stencilBackDepthFail;
            case GL20.GL_STENCIL_BACK_PASS_DEPTH_PASS -> stencilBackPass;
            case GL11.GL_STENCIL_CLEAR_VALUE -> clearStencilValue;
            case GL11.GL_STENCIL_BITS -> stencilBits;
            default -> 0;
        };
    }

    @Override
    public void getIntegerv(final int pname, final int[] out) {
        calls.add("getIntegerv:" + pname);
        if (pname == GL11.GL_VIEWPORT && out.length >= 4) {
            System.arraycopy(viewport, 0, out, 0, 4);
        } else if (pname == GL11.GL_SCISSOR_BOX && out.length >= 4) {
            System.arraycopy(scissorBox, 0, out, 0, 4);
        }
    }

    @Override
    public boolean isEnabled(final int capability) {
        calls.add("isEnabled:" + capability);
        return switch (capability) {
            case GL11.GL_BLEND -> blendEnabled;
            case GL11.GL_STENCIL_TEST -> stencilEnabled;
            case GL11.GL_ALPHA_TEST -> alphaTestEnabled;
            case GL11.GL_DEPTH_TEST -> depthTestEnabled;
            case GL11.GL_SCISSOR_TEST -> scissorTestEnabled;
            case GL11.GL_CULL_FACE -> cullFaceEnabled;
            case GL11.GL_TEXTURE_2D -> {
                final int unit = currentActiveTextureUnit - GL13.GL_TEXTURE0;
                yield unit >= 0 && unit < tex2dEnabled.length && tex2dEnabled[unit];
            }
            default -> false;
        };
    }

    @Override
    public float getFloat(final int pname) {
        calls.add("getFloat:" + pname);
        return pname == GL11.GL_ALPHA_TEST_REF ? alphaRef : 0.0f;
    }

    @Override
    public void getFloatv(final int pname, final float[] out) {
        calls.add("getFloatv:" + pname);
        if (pname == GL11.GL_COLOR_CLEAR_VALUE && out.length >= 4) {
            System.arraycopy(clearColor, 0, out, 0, 4);
        }
    }

    @Override
    public void getBooleanv(final int pname, final boolean[] out) {
        calls.add("getBooleanv:" + pname);
        if (pname == GL11.GL_COLOR_WRITEMASK && out.length >= 4) {
            out[0] = colorMaskR;
            out[1] = colorMaskG;
            out[2] = colorMaskB;
            out[3] = colorMaskA;
        }
    }

    private void recordDrawState() {
        drawStates.add(new DrawStateSnapshot(
                blendEnabled, blendSrcRgb, blendDstRgb,
                stencilEnabled, stencilFunc, stencilRef, stencilValueMask, stencilWriteMask
        ));
    }

    @Override
    public void drawArrays(final int mode, final int first, final int count) {
        drawCalls.add(new DrawCall("drawArrays", mode, first, count, 1, 0, currentProgram, currentVao, boundTex2d.clone()));
        recordDrawState();
        calls.add("drawArrays:" + mode + ":" + first + ":" + count);
    }

    @Override
    public void drawElements(final int mode, final int count, final int type, final long indicesOffset) {
        drawCalls.add(new DrawCall("drawElements", mode, 0, count, 1, 0, currentProgram, currentVao, boundTex2d.clone()));
        recordDrawState();
        calls.add("drawElements:" + mode + ":" + count);
    }

    @Override
    public void drawElementsBaseVertex(final int mode, final int count, final int type,
                                       final long indicesOffset, final int baseVertex) {
        if (!capabilities.drawElementsBaseVertex()) {
            throw new UnsupportedOperationException("drawElementsBaseVertex unsupported");
        }
        drawCalls.add(new DrawCall("drawElementsBaseVertex", mode, baseVertex, count, 1, 0, currentProgram, currentVao, boundTex2d.clone()));
        recordDrawState();
        calls.add("drawElementsBaseVertex:" + mode + ":" + count + ":" + baseVertex);
    }

    @Override
    public void drawArraysInstanced(final int mode, final int first, final int count, final int instanceCount) {
        drawCalls.add(new DrawCall("drawArraysInstanced", mode, first, count, instanceCount, 0, currentProgram, currentVao, boundTex2d.clone()));
        recordDrawState();
        calls.add("drawArraysInstanced:" + mode + ":" + first + ":" + count + ":" + instanceCount);
    }

    @Override
    public void drawArraysInstancedBaseInstance(final int mode, final int first, final int count,
                                                final int instanceCount, final int baseInstance) {
        if (!capabilities.baseInstance()) {
            throw new UnsupportedOperationException("baseInstance unsupported");
        }
        drawCalls.add(new DrawCall("drawArraysInstancedBaseInstance", mode, first, count, instanceCount, baseInstance, currentProgram, currentVao,
                boundTex2d.clone()));
        recordDrawState();
        calls.add("drawArraysInstancedBaseInstance:" + mode + ":" + first + ":" + count + ":" + instanceCount + ":" + baseInstance);
    }

}
