package github.kasuminova.flare2d;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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

    private GlCapabilitiesProfile capabilities;

    private int nextVaoId = 10;
    private int nextBufferId = 100;
    private int nextShaderId = 1000;
    private int nextProgramId = 2000;
    private long nextSyncId = 5000L;

    final List<String> calls = new ArrayList<>();
    final List<DrawCall> drawCalls = new ArrayList<>();
    final Map<Integer, ByteBuffer> buffers = new HashMap<>();
    final Map<Integer, Map<String, Integer>> uniformBindings = new HashMap<>();
    final List<Long> createdSyncs = new ArrayList<>();
    final List<Long> waitedSyncs = new ArrayList<>();
    final List<Long> deletedSyncs = new ArrayList<>();
    int programLinkCount;
    boolean failOnVertexAttribPointer;
    boolean failOnCompileShader;
    int nextClientWaitStatus = GL32.GL_CONDITION_SATISFIED;

    int currentProgram;
    int currentVao;
    int currentArrayBuffer;
    int currentVao0ElementArrayBuffer;
    int currentActiveTextureUnit = GL13.GL_TEXTURE0;
    final int[] boundTex2d = new int[16];
    final boolean[] tex2dEnabled = new boolean[16];
    boolean blendEnabled;
    int blendSrcRgb = GL11.GL_ONE;
    int blendDstRgb = GL11.GL_ZERO;
    int blendSrcAlpha = GL11.GL_ONE;
    int blendDstAlpha = GL11.GL_ZERO;
    int blendEqRgb = GL14.GL_FUNC_ADD;
    int blendEqAlpha = GL14.GL_FUNC_ADD;
    boolean alphaTestEnabled;
    int alphaFunc = GL11.GL_ALWAYS;
    float alphaRef;
    boolean stencilEnabled;
    boolean colorMaskR = true;
    boolean colorMaskG = true;
    boolean colorMaskB = true;
    boolean colorMaskA = true;
    final Map<Integer, Long> vaoAttribOffsets = new HashMap<>();

    FakeGlBackend(final GlCapabilitiesProfile capabilities) {
        this.capabilities = capabilities;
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
        } else if (target == GL15.GL_ELEMENT_ARRAY_BUFFER && currentVao == 0) {
            currentVao0ElementArrayBuffer = buffer;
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
    public ByteBuffer mapBufferRange(final int target, final long offset, final long length, final int accessFlags) {
        calls.add("mapBufferRange:" + target + ":" + offset + ":" + length);
        if (target == GL15.GL_ARRAY_BUFFER) {
            return buffers.get(currentArrayBuffer);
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
    public int linkProgram(final int vertexShader, final int fragmentShader) {
        final int id = nextProgramId++;
        programLinkCount++;
        uniformBindings.put(id, new HashMap<>());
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
    public void uniform1f(final int location, final float value) {
        calls.add("uniform1f:" + location + ":" + value);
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
    public void colorMask(final boolean red, final boolean green, final boolean blue, final boolean alpha) {
        colorMaskR = red;
        colorMaskG = green;
        colorMaskB = blue;
        colorMaskA = alpha;
        calls.add("colorMask:" + red + ":" + green + ":" + blue + ":" + alpha);
    }

    @Override
    public void stencilFunc(final int func, final int ref, final int mask) {
        calls.add("stencilFunc:" + func + ":" + ref + ":" + mask);
    }

    @Override
    public void stencilOp(final int sfail, final int dpfail, final int dppass) {
        calls.add("stencilOp:" + sfail + ":" + dpfail + ":" + dppass);
    }

    @Override
    public int getInteger(final int pname) {
        calls.add("getInteger:" + pname);
        return switch (pname) {
            case GL20.GL_CURRENT_PROGRAM -> currentProgram;
            case GL30.GL_VERTEX_ARRAY_BINDING -> currentVao;
            case GL15.GL_ARRAY_BUFFER_BINDING -> currentArrayBuffer;
            case GL15.GL_ELEMENT_ARRAY_BUFFER_BINDING -> currentVao0ElementArrayBuffer;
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
            default -> 0;
        };
    }

    @Override
    public boolean isEnabled(final int capability) {
        calls.add("isEnabled:" + capability);
        return switch (capability) {
            case GL11.GL_BLEND -> blendEnabled;
            case GL11.GL_STENCIL_TEST -> stencilEnabled;
            case GL11.GL_ALPHA_TEST -> alphaTestEnabled;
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
    public void getBooleanv(final int pname, final boolean[] out) {
        calls.add("getBooleanv:" + pname);
        if (pname == GL11.GL_COLOR_WRITEMASK && out.length >= 4) {
            out[0] = colorMaskR;
            out[1] = colorMaskG;
            out[2] = colorMaskB;
            out[3] = colorMaskA;
        }
    }

    @Override
    public void drawArrays(final int mode, final int first, final int count) {
        drawCalls.add(new DrawCall("drawArrays", mode, first, count, 1, 0, currentProgram, currentVao, boundTex2d.clone()));
        calls.add("drawArrays:" + mode + ":" + first + ":" + count);
    }

    @Override
    public void drawElements(final int mode, final int count, final int type, final long indicesOffset) {
        drawCalls.add(new DrawCall("drawElements", mode, 0, count, 1, 0, currentProgram, currentVao, boundTex2d.clone()));
        calls.add("drawElements:" + mode + ":" + count);
    }

    @Override
    public void drawElementsBaseVertex(final int mode, final int count, final int type,
                                       final long indicesOffset, final int baseVertex) {
        if (!capabilities.drawElementsBaseVertex()) {
            throw new UnsupportedOperationException("drawElementsBaseVertex unsupported");
        }
        drawCalls.add(new DrawCall("drawElementsBaseVertex", mode, baseVertex, count, 1, 0, currentProgram, currentVao, boundTex2d.clone()));
        calls.add("drawElementsBaseVertex:" + mode + ":" + count + ":" + baseVertex);
    }

    @Override
    public void drawArraysInstanced(final int mode, final int first, final int count, final int instanceCount) {
        drawCalls.add(new DrawCall("drawArraysInstanced", mode, first, count, instanceCount, 0, currentProgram, currentVao, boundTex2d.clone()));
        calls.add("drawArraysInstanced:" + mode + ":" + first + ":" + count + ":" + instanceCount);
    }

    @Override
    public void drawArraysInstancedBaseInstance(final int mode, final int first, final int count,
                                                final int instanceCount, final int baseInstance) {
        if (!capabilities.baseInstance()) {
            throw new UnsupportedOperationException("baseInstance unsupported");
        }
        drawCalls.add(new DrawCall("drawArraysInstancedBaseInstance", mode, first, count, instanceCount, baseInstance, currentProgram, currentVao, boundTex2d.clone()));
        calls.add("drawArraysInstancedBaseInstance:" + mode + ":" + first + ":" + count + ":" + instanceCount + ":" + baseInstance);
    }
}
