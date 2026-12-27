package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.Standard2DProfile;
import github.kasuminova.flare2d.pipeline.VertexAttribute;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;

final class Tier2ReplayHelper {
    private static final String MVP_UNIFORM_NAME = "uMvp";

    private final GlBackend backend;
    private final GlStateTracker stateTracker;
    private final StreamingRingBuffer ringBuffer;
    private final IdentityHashMap<RenderPipeline, float[]> tier2aMvpMatrices = new IdentityHashMap<>();

    Tier2ReplayHelper(final GlBackend backend,
                      final GlStateTracker stateTracker,
                      final StreamingRingBuffer ringBuffer) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.stateTracker = Objects.requireNonNull(stateTracker, "stateTracker");
        this.ringBuffer = Objects.requireNonNull(ringBuffer, "ringBuffer");
    }

    boolean isTier2A(final RenderPipelineDescriptor desc) {
        return desc.standard2dProfile() != Standard2DProfile.NONE;
    }

    boolean isTier2B(final RenderPipelineDescriptor desc) {
        return desc.standard2dProfile() == Standard2DProfile.NONE && desc.shader().hasGl21Fallback();
    }

    void recordTier2AMatrix(final RenderPipeline pipeline, final String uniformName, final float[] matrix16) {
        if (MVP_UNIFORM_NAME.equals(uniformName)) {
            tier2aMvpMatrices.put(pipeline, Arrays.copyOf(matrix16, 16));
        }
    }

    void unregisterPipeline(final RenderPipeline pipeline) {
        tier2aMvpMatrices.remove(pipeline);
    }

    void drawArraysTier2A(final RenderPipeline pipeline,
                          final BlendMode effectiveBlend,
                          final int[] textures,
                          final int textureCount,
                          final ByteBuffer dataPage,
                          final int offset,
                          final int byteLength,
                          final int vertexCount) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        final Standard2DProfile profile = desc.standard2dProfile();
        final AlphaTestMode effectiveAlpha = profile == Standard2DProfile.TEXTURED_COLOR_ALPHA_DISCARD
                ? AlphaTestMode.NOT_EQUAL_ZERO
                : desc.alphaTestMode();
        final RingSlice slice = uploadVertices(dataPage, offset, byteLength, desc.vertexLayout().strideBytes());
        final boolean vboBound = ringBuffer.lastUploadBoundArrayBuffer();
        stateTracker.enterModern(
                0,
                0,
                effectiveBlend,
                desc.stencilState(),
                desc.colorMask(),
                effectiveAlpha,
                textures,
                textureCount
        );
        stateTracker.setModernTexture2dEnabled(0, profile != Standard2DProfile.SOLID_COLOR);
        ensureVboBound(slice.bufferId(), vboBound);
        final float[] mvp = tier2aMvpMatrices.get(pipeline);
        final boolean pushedMvp = mvp != null;
        if (pushedMvp) {
            pushProjectionAndIdentityModelView(mvp);
        }
        try {
            enableAndBindTier2APointers(desc.vertexLayout(), profile, slice.byteOffset());
            try {
                backend.drawArrays(desc.primitiveMode(), 0, vertexCount);
            } finally {
                disableTier2APointers(desc.vertexLayout(), profile);
            }
        } finally {
            if (pushedMvp) {
                popProjectionAndModelView();
            }
        }
    }

    void drawIndexedTier2A(final RenderPipeline pipeline,
                           final BlendMode effectiveBlend,
                           final int[] textures,
                           final int textureCount,
                           final int elementBufferId,
                           final int indexCount,
                           final int indexType,
                           final long indicesOffset,
                           final ByteBuffer dataPage,
                           final int offset,
                           final int byteLength) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        final Standard2DProfile profile = desc.standard2dProfile();
        final AlphaTestMode effectiveAlpha = profile == Standard2DProfile.TEXTURED_COLOR_ALPHA_DISCARD
                ? AlphaTestMode.NOT_EQUAL_ZERO
                : desc.alphaTestMode();
        final RingSlice slice = uploadVertices(dataPage, offset, byteLength, desc.vertexLayout().strideBytes());
        final boolean vboBound = ringBuffer.lastUploadBoundArrayBuffer();
        stateTracker.enterModern(
                0,
                0,
                effectiveBlend,
                desc.stencilState(),
                desc.colorMask(),
                effectiveAlpha,
                textures,
                textureCount
        );
        stateTracker.setModernTexture2dEnabled(0, profile != Standard2DProfile.SOLID_COLOR);
        ensureVboBound(slice.bufferId(), vboBound);
        stateTracker.captureLegacyVao0ElementArrayBufferIfUnknown();
        backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elementBufferId);
        stateTracker.onModernVao0ElementArrayBufferBound(elementBufferId);

        final float[] mvp = tier2aMvpMatrices.get(pipeline);
        final boolean pushedMvp = mvp != null;
        if (pushedMvp) {
            pushProjectionAndIdentityModelView(mvp);
        }
        try {
            enableAndBindTier2APointers(desc.vertexLayout(), profile, slice.byteOffset());
            try {
                backend.drawElements(desc.primitiveMode(), indexCount, indexType, indicesOffset);
            } finally {
                disableTier2APointers(desc.vertexLayout(), profile);
            }
        } finally {
            if (pushedMvp) {
                popProjectionAndModelView();
            }
        }
    }

    void drawArraysTier2B(final RenderPipeline pipeline,
                          final int contextEpoch,
                          final BlendMode effectiveBlend,
                          final int[] textures,
                          final int textureCount,
                          final ByteBuffer dataPage,
                          final int offset,
                          final int byteLength,
                          final int vertexCount) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        prepareTier2BProgram(pipeline, contextEpoch);
        final RingSlice slice = uploadVertices(dataPage, offset, byteLength, desc.vertexLayout().strideBytes());
        final boolean vboBound = ringBuffer.lastUploadBoundArrayBuffer();
        stateTracker.enterModern(
                pipeline.fallbackProgramId(),
                0,
                effectiveBlend,
                desc.stencilState(),
                desc.colorMask(),
                desc.alphaTestMode(),
                textures,
                textureCount
        );
        ensureVboBound(slice.bufferId(), vboBound);
        final List<VertexAttribute> attrs = desc.vertexLayout().attributes();
        enableAndBindTier2BAttributes(desc.vertexLayout(), attrs, slice.byteOffset());
        try {
            backend.drawArrays(desc.primitiveMode(), 0, vertexCount);
        } finally {
            disableTier2BAttributes(attrs);
        }
    }

    void drawIndexedTier2B(final RenderPipeline pipeline,
                           final int contextEpoch,
                           final BlendMode effectiveBlend,
                           final int[] textures,
                           final int textureCount,
                           final int elementBufferId,
                           final int indexCount,
                           final int indexType,
                           final long indicesOffset,
                           final ByteBuffer dataPage,
                           final int offset,
                           final int byteLength) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        prepareTier2BProgram(pipeline, contextEpoch);
        final RingSlice slice = uploadVertices(dataPage, offset, byteLength, desc.vertexLayout().strideBytes());
        final boolean vboBound = ringBuffer.lastUploadBoundArrayBuffer();
        stateTracker.enterModern(
                pipeline.fallbackProgramId(),
                0,
                effectiveBlend,
                desc.stencilState(),
                desc.colorMask(),
                desc.alphaTestMode(),
                textures,
                textureCount
        );
        ensureVboBound(slice.bufferId(), vboBound);
        stateTracker.captureLegacyVao0ElementArrayBufferIfUnknown();
        backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elementBufferId);
        stateTracker.onModernVao0ElementArrayBufferBound(elementBufferId);
        final List<VertexAttribute> attrs = desc.vertexLayout().attributes();
        enableAndBindTier2BAttributes(desc.vertexLayout(), attrs, slice.byteOffset());
        try {
            backend.drawElements(desc.primitiveMode(), indexCount, indexType, indicesOffset);
        } finally {
            disableTier2BAttributes(attrs);
        }
    }

    void applyUniform1fTier2B(final RenderPipeline pipeline, final int contextEpoch,
                              final String name, final float x) {
        final int loc = prepareTier2BUniform(pipeline, contextEpoch, name);
        if (loc >= 0) {
            backend.uniform1f(loc, x);
        }
    }

    void applyUniform2fTier2B(final RenderPipeline pipeline, final int contextEpoch,
                              final String name, final float x, final float y) {
        final int loc = prepareTier2BUniform(pipeline, contextEpoch, name);
        if (loc >= 0) {
            backend.uniform2f(loc, x, y);
        }
    }

    void applyUniform4fTier2B(final RenderPipeline pipeline, final int contextEpoch,
                              final String name, final float x, final float y, final float z, final float w) {
        final int loc = prepareTier2BUniform(pipeline, contextEpoch, name);
        if (loc >= 0) {
            backend.uniform4f(loc, x, y, z, w);
        }
    }

    void applyUniformMatrix4fTier2B(final RenderPipeline pipeline, final int contextEpoch,
                                    final String name, final float[] matrix16) {
        final int loc = prepareTier2BUniform(pipeline, contextEpoch, name);
        if (loc >= 0) {
            backend.uniformMatrix4fv(loc, false, matrix16);
        }
    }

    private int prepareTier2BUniform(final RenderPipeline pipeline, final int contextEpoch, final String name) {
        prepareTier2BProgram(pipeline, contextEpoch);
        final int loc = pipeline.fallbackUniformLocation(name);
        if (loc >= 0) {
            stateTracker.captureLegacyProgramIfUnknown();
            backend.useProgram(pipeline.fallbackProgramId());
            stateTracker.onModernProgramBound(pipeline.fallbackProgramId());
        }
        return loc;
    }

    private void prepareTier2BProgram(final RenderPipeline pipeline, final int contextEpoch) {
        final boolean willCompile = !pipeline.isFallbackReady();
        if (willCompile) {
            stateTracker.captureLegacyProgramIfUnknown();
        }
        if (pipeline.prepareFallbackGl21(contextEpoch)) {
            stateTracker.onModernProgramBound(pipeline.fallbackProgramId());
        }
    }

    private RingSlice uploadVertices(final ByteBuffer dataPage,
                                     final int offset,
                                     final int byteLength,
                                     final int strideBytes) {
        stateTracker.captureLegacyArrayBufferIfUnknown();
        final RingSlice slice = ringBuffer.upload(dataPage, offset, byteLength, strideBytes);
        if (ringBuffer.lastUploadBoundArrayBuffer()) {
            stateTracker.onModernArrayBufferBound(slice.bufferId());
        }
        return slice;
    }

    private void ensureVboBound(final int vbo, final boolean alreadyBound) {
        if (alreadyBound) {
            return;
        }
        stateTracker.captureLegacyArrayBufferIfUnknown();
        backend.bindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        stateTracker.onModernArrayBufferBound(vbo);
    }

    private void enableAndBindTier2APointers(final VertexLayout layout,
                                             final Standard2DProfile profile,
                                             final long baseOffset) {
        final int stride = layout.strideBytes();
        final List<VertexAttribute> attrs = layout.attributes();
        final boolean textured = profile != Standard2DProfile.SOLID_COLOR;
        for (int i = 0; i < attrs.size(); i++) {
            final VertexAttribute attr = attrs.get(i);
            final int loc = attr.location();
            final long attrOffset = baseOffset + attr.byteOffset();
            if (loc == 0) {
                backend.enableClientState(GL11.GL_VERTEX_ARRAY);
                backend.vertexPointer(attr.components(), attr.glType(), stride, attrOffset);
            } else if (textured && loc == 1) {
                backend.enableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                backend.texCoordPointer(attr.components(), attr.glType(), stride, attrOffset);
            } else if ((textured && loc == 2) || (!textured && loc == 1)) {
                backend.enableClientState(GL11.GL_COLOR_ARRAY);
                backend.colorPointer(attr.components(), attr.glType(), stride, attrOffset);
            }
        }
    }

    private void disableTier2APointers(final VertexLayout layout, final Standard2DProfile profile) {
        final List<VertexAttribute> attrs = layout.attributes();
        final boolean textured = profile != Standard2DProfile.SOLID_COLOR;
        for (int i = attrs.size() - 1; i >= 0; i--) {
            final int loc = attrs.get(i).location();
            if (loc == 0) {
                backend.disableClientState(GL11.GL_VERTEX_ARRAY);
            } else if (textured && loc == 1) {
                backend.disableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            } else if ((textured && loc == 2) || (!textured && loc == 1)) {
                backend.disableClientState(GL11.GL_COLOR_ARRAY);
            }
        }
    }

    private void enableAndBindTier2BAttributes(final VertexLayout layout,
                                               final List<VertexAttribute> attrs,
                                               final long baseOffset) {
        final int stride = layout.strideBytes();
        for (int i = 0; i < attrs.size(); i++) {
            final VertexAttribute attr = attrs.get(i);
            final long attrOffset = baseOffset + attr.byteOffset();
            backend.enableVertexAttribArray(attr.location());
            if (attr.integerAttribute()) {
                backend.vertexAttribIPointer(
                        attr.location(),
                        attr.components(),
                        attr.glType(),
                        stride,
                        attrOffset
                );
            } else {
                backend.vertexAttribPointer(
                        attr.location(),
                        attr.components(),
                        attr.glType(),
                        attr.normalized(),
                        stride,
                        attrOffset
                );
            }
        }
    }

    private void disableTier2BAttributes(final List<VertexAttribute> attrs) {
        for (int i = attrs.size() - 1; i >= 0; i--) {
            backend.disableVertexAttribArray(attrs.get(i).location());
        }
    }

    private void pushProjectionAndIdentityModelView(final float[] mvp) {
        stateTracker.captureLegacyMatrixModeIfUnknown();
        backend.matrixMode(GL11.GL_PROJECTION);
        backend.pushMatrix();
        backend.loadMatrixf(mvp);
        backend.matrixMode(GL11.GL_MODELVIEW);
        backend.pushMatrix();
        backend.loadIdentity();
    }

    private void popProjectionAndModelView() {
        backend.matrixMode(GL11.GL_MODELVIEW);
        backend.popMatrix();
        backend.matrixMode(GL11.GL_PROJECTION);
        backend.popMatrix();
        final int prevMode = stateTracker.isLegacyMatrixModeKnown()
                ? stateTracker.legacyMatrixMode()
                : GL11.GL_MODELVIEW;
        backend.matrixMode(prevMode);
    }

    void onContextRecreated() {
        tier2aMvpMatrices.clear();
    }

    void close() {
        tier2aMvpMatrices.clear();
    }
}
