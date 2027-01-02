package github.kasuminova.flare2d.host;

import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import github.kasuminova.flare2d.memory.RingSlice;
import github.kasuminova.flare2d.memory.RingSliceView;
import github.kasuminova.flare2d.memory.StreamingRingBuffer;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.Standard2DProfile;
import github.kasuminova.flare2d.pipeline.VertexAttribute;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlStateTracker;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

final class Tier2ReplayHelper {

    private static final String MVP_UNIFORM_NAME    = "uMvp";
    private static final int    CLIENT_BIT_VERTEX   = 1;
    private static final int    CLIENT_BIT_TEXCOORD = 1 << 1;
    private static final int    CLIENT_BIT_COLOR    = 1 << 2;

    private final GlBackend           backend;
    private final GlStateTracker      stateTracker;
    private final StreamingRingBuffer ringBuffer;

    private final Supplier<GlCapabilitiesProfile> capabilitiesSupplier;

    private final IdentityHashMap<RenderPipeline, float[]> tier2aMvpMatrices = new IdentityHashMap<>();

    private final SavedClientArray savedVertexArray   = new SavedClientArray();
    private final SavedClientArray savedTexCoordArray = new SavedClientArray();
    private final SavedClientArray savedColorArray    = new SavedClientArray();
    private SavedVertexAttrib[]    savedVertexAttribs = new SavedVertexAttrib[8];

    private final float[] savedProjectionMatrix = new float[16];
    private final float[] savedModelViewMatrix  = new float[16];
    private int           savedMatrixMode       = GL11.GL_MODELVIEW;

    private boolean mvpScopeActive;
    private boolean mvpOverridden;

    private float @Nullable [] activeMvp;

    private int  tier2VaoId;
    private int  tier2VaoBoundEbo;
    private int  tier2VaoClientStateMask;
    private int  tier2VaoGenericAttribMask;
    private int  tier2VaoPointerVbo;
    private long tier2VaoPointerBaseOffset = -1L;

    private @Nullable VertexLayout      tier2VaoPointerLayout;
    private @Nullable Standard2DProfile tier2VaoPointerProfile;

    Tier2ReplayHelper(final GlBackend backend,
                      final GlStateTracker stateTracker,
                      final StreamingRingBuffer ringBuffer,
                      final Supplier<GlCapabilitiesProfile> capabilitiesSupplier) {
        this.backend = Objects.requireNonNull(backend, "backend");
        this.stateTracker = Objects.requireNonNull(stateTracker, "stateTracker");
        this.ringBuffer = Objects.requireNonNull(ringBuffer, "ringBuffer");
        this.capabilitiesSupplier = Objects.requireNonNull(capabilitiesSupplier, "capabilitiesSupplier");
        for (int i = 0; i < savedVertexAttribs.length; i++) {
            savedVertexAttribs[i] = new SavedVertexAttrib();
        }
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

    void beginMvpScope() {
        mvpScopeActive = true;
    }

    void endMvpScope() {
        mvpScopeActive = false;
        restoreMvpIfOverridden();
    }

    void drawArraysTier2A(final RenderPipeline pipeline,
                          final BlendMode effectiveBlend,
                          final int stencilRefOverride,
                          final int @Nullable [] textures,
                          final int textureCount,
                          final ByteBuffer dataPage,
                          final int offset,
                          final int byteLength,
                          final int vertexCount) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        final RingSlice slice = uploadVertices(dataPage, offset, byteLength, desc.vertexLayout().strideBytes());
        drawArraysSliceTier2A(pipeline, effectiveBlend, stencilRefOverride, textures, textureCount,
                slice, ringBuffer.lastUploadBoundArrayBuffer(), vertexCount);
    }

    void drawArraysSliceTier2A(final RenderPipeline pipeline,
                               final BlendMode effectiveBlend,
                               final int stencilRefOverride,
                               final int @Nullable [] textures,
                               final int textureCount,
                               final RingSliceView slice,
                               final boolean vboBound,
                               final int vertexCount) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        final Standard2DProfile profile = desc.standard2dProfile();
        final AlphaTestMode effectiveAlpha = profile == Standard2DProfile.TEXTURED_COLOR_ALPHA_DISCARD
                ? AlphaTestMode.NOT_EQUAL_ZERO
                : desc.alphaTestMode();
        final boolean usePrivateVao = supportsVao();
        final int targetVao = usePrivateVao ? acquireTier2Vao() : 0;
        stateTracker.enterModern(
                0,
                targetVao,
                effectiveBlend,
                desc.stencilState(),
                stencilRefOverride,
                desc.colorMask(),
                effectiveAlpha,
                textures,
                textureCount
        );
        stateTracker.setModernTexture2dEnabled(0, profile != Standard2DProfile.SOLID_COLOR);
        final VertexLayout layout = desc.vertexLayout();
        final int stride = layout.strideBytes();
        final boolean aligned = isElementAlignedSlice(slice, stride);
        final float[] mvp = tier2aMvpMatrices.get(pipeline);
        final boolean standaloneMvp = !mvpScopeActive;
        if (standaloneMvp) {
            beginMvpScope();
        }
        try {
            applyMvpForTier2A(mvp);
            if (profile != Standard2DProfile.SOLID_COLOR) {
                stateTracker.setModernClientActiveTextureUnit(GL13.GL_TEXTURE0);
            }
            if (usePrivateVao) {
                final long pointerBaseOffset = aligned ? 0L : slice.byteOffset();
                final int firstVertex = aligned ? slice.baseElement() : 0;
                preparePrivateVaoTier2A(layout, profile, slice.bufferId(), vboBound, pointerBaseOffset);
                backend.drawArrays(desc.primitiveMode(), firstVertex, vertexCount);
            } else {
                ensureVboBound(slice.bufferId(), vboBound);
                captureTier2AClientArrays(layout, profile);
                try {
                    enableAndBindTier2APointers(layout, profile, slice.byteOffset());
                    backend.drawArrays(desc.primitiveMode(), 0, vertexCount);
                } finally {
                    restoreTier2AClientArrays();
                }
            }
        } finally {
            if (standaloneMvp) {
                endMvpScope();
            }
        }
    }

    void drawIndexedTier2A(final RenderPipeline pipeline,
                           final BlendMode effectiveBlend,
                           final int stencilRefOverride,
                           final int @Nullable [] textures,
                           final int textureCount,
                           final int elementBufferId,
                           final int indexCount,
                           final int indexType,
                           final long indicesOffset,
                           final ByteBuffer dataPage,
                           final int offset,
                           final int byteLength) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        final RingSlice slice = uploadVertices(dataPage, offset, byteLength, desc.vertexLayout().strideBytes());
        drawIndexedSliceTier2A(pipeline, effectiveBlend, stencilRefOverride, textures, textureCount,
                elementBufferId, indexCount, indexType, indicesOffset,
                slice, ringBuffer.lastUploadBoundArrayBuffer());
    }

    void drawIndexedSliceTier2A(final RenderPipeline pipeline,
                                final BlendMode effectiveBlend,
                                final int stencilRefOverride,
                                final int @Nullable [] textures,
                                final int textureCount,
                                final int elementBufferId,
                                final int indexCount,
                                final int indexType,
                                final long indicesOffset,
                                final RingSliceView slice,
                                final boolean vboBound) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        final Standard2DProfile profile = desc.standard2dProfile();
        final AlphaTestMode effectiveAlpha = profile == Standard2DProfile.TEXTURED_COLOR_ALPHA_DISCARD
                ? AlphaTestMode.NOT_EQUAL_ZERO
                : desc.alphaTestMode();
        final boolean usePrivateVao = supportsVao();
        final int targetVao = usePrivateVao ? acquireTier2Vao() : 0;
        stateTracker.enterModern(
                0,
                targetVao,
                effectiveBlend,
                desc.stencilState(),
                stencilRefOverride,
                desc.colorMask(),
                effectiveAlpha,
                textures,
                textureCount
        );
        stateTracker.setModernTexture2dEnabled(0, profile != Standard2DProfile.SOLID_COLOR);
        bindElementBuffer(usePrivateVao, elementBufferId);

        final VertexLayout layout = desc.vertexLayout();
        final int stride = layout.strideBytes();
        final boolean useBaseVertex = usePrivateVao
                && supportsDrawElementsBaseVertex()
                && isElementAlignedSlice(slice, stride);
        final float[] mvp = tier2aMvpMatrices.get(pipeline);
        final boolean standaloneMvp = !mvpScopeActive;
        if (standaloneMvp) {
            beginMvpScope();
        }
        try {
            applyMvpForTier2A(mvp);
            if (profile != Standard2DProfile.SOLID_COLOR) {
                stateTracker.setModernClientActiveTextureUnit(GL13.GL_TEXTURE0);
            }
            if (usePrivateVao) {
                final long pointerBaseOffset = useBaseVertex ? 0L : slice.byteOffset();
                preparePrivateVaoTier2A(layout, profile, slice.bufferId(), vboBound, pointerBaseOffset);
                if (useBaseVertex) {
                    backend.drawElementsBaseVertex(
                            desc.primitiveMode(), indexCount, indexType, indicesOffset, slice.baseElement());
                } else {
                    backend.drawElements(desc.primitiveMode(), indexCount, indexType, indicesOffset);
                }
            } else {
                ensureVboBound(slice.bufferId(), vboBound);
                captureTier2AClientArrays(layout, profile);
                try {
                    enableAndBindTier2APointers(layout, profile, slice.byteOffset());
                    backend.drawElements(desc.primitiveMode(), indexCount, indexType, indicesOffset);
                } finally {
                    restoreTier2AClientArrays();
                }
            }
        } finally {
            if (standaloneMvp) {
                endMvpScope();
            }
        }
    }

    void drawArraysTier2B(final RenderPipeline pipeline,
                          final int contextEpoch,
                          final BlendMode effectiveBlend,
                          final int stencilRefOverride,
                          final int @Nullable [] textures,
                          final int textureCount,
                          final ByteBuffer dataPage,
                          final int offset,
                          final int byteLength,
                          final int vertexCount) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        prepareTier2BProgram(pipeline, contextEpoch);
        final RingSlice slice = uploadVertices(dataPage, offset, byteLength, desc.vertexLayout().strideBytes());
        drawArraysSliceTier2B(pipeline, contextEpoch, effectiveBlend, stencilRefOverride, textures, textureCount,
                slice, ringBuffer.lastUploadBoundArrayBuffer(), vertexCount);
    }

    void drawArraysSliceTier2B(final RenderPipeline pipeline,
                               final int contextEpoch,
                               final BlendMode effectiveBlend,
                               final int stencilRefOverride,
                               final int @Nullable [] textures,
                               final int textureCount,
                               final RingSliceView slice,
                               final boolean vboBound,
                               final int vertexCount) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        prepareTier2BProgram(pipeline, contextEpoch);
        restoreMvpIfOverridden();
        final boolean usePrivateVao = supportsVao();
        final int targetVao = usePrivateVao ? acquireTier2Vao() : 0;
        stateTracker.enterModern(
                pipeline.fallbackProgramId(),
                targetVao,
                effectiveBlend,
                desc.stencilState(),
                stencilRefOverride,
                desc.colorMask(),
                desc.alphaTestMode(),
                textures,
                textureCount
        );
        ensureVboBound(slice.bufferId(), vboBound);
        final List<VertexAttribute> attrs = desc.vertexLayout().attributes();
        if (usePrivateVao) {
            final int highLocCount = preparePrivateVaoTier2B(desc.vertexLayout(), attrs, slice.byteOffset());
            try {
                backend.drawArrays(desc.primitiveMode(), 0, vertexCount);
            } finally {
                if (highLocCount > 0) {
                    disableHighTier2BAttributes(attrs);
                }
            }
        } else {
            final int savedCount = captureTier2BAttributes(attrs);
            try {
                enableAndBindTier2BAttributes(desc.vertexLayout(), attrs, slice.byteOffset());
                backend.drawArrays(desc.primitiveMode(), 0, vertexCount);
            } finally {
                restoreTier2BAttributes(savedCount);
            }
        }
    }

    void drawIndexedTier2B(final RenderPipeline pipeline,
                           final int contextEpoch,
                           final BlendMode effectiveBlend,
                           final int stencilRefOverride,
                           final int @Nullable [] textures,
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
        drawIndexedSliceTier2B(pipeline, contextEpoch, effectiveBlend, stencilRefOverride, textures, textureCount,
                elementBufferId, indexCount, indexType, indicesOffset,
                slice, ringBuffer.lastUploadBoundArrayBuffer());
    }

    void drawIndexedSliceTier2B(final RenderPipeline pipeline,
                                final int contextEpoch,
                                final BlendMode effectiveBlend,
                                final int stencilRefOverride,
                                final int @Nullable [] textures,
                                final int textureCount,
                                final int elementBufferId,
                                final int indexCount,
                                final int indexType,
                                final long indicesOffset,
                                final RingSliceView slice,
                                final boolean vboBound) {
        final RenderPipelineDescriptor desc = pipeline.descriptor();
        prepareTier2BProgram(pipeline, contextEpoch);
        restoreMvpIfOverridden();
        final boolean usePrivateVao = supportsVao();
        final int targetVao = usePrivateVao ? acquireTier2Vao() : 0;
        stateTracker.enterModern(
                pipeline.fallbackProgramId(),
                targetVao,
                effectiveBlend,
                desc.stencilState(),
                stencilRefOverride,
                desc.colorMask(),
                desc.alphaTestMode(),
                textures,
                textureCount
        );
        ensureVboBound(slice.bufferId(), vboBound);
        bindElementBuffer(usePrivateVao, elementBufferId);
        final List<VertexAttribute> attrs = desc.vertexLayout().attributes();
        if (usePrivateVao) {
            final int highLocCount = preparePrivateVaoTier2B(desc.vertexLayout(), attrs, slice.byteOffset());
            try {
                backend.drawElements(desc.primitiveMode(), indexCount, indexType, indicesOffset);
            } finally {
                if (highLocCount > 0) {
                    disableHighTier2BAttributes(attrs);
                }
            }
        } else {
            final int savedCount = captureTier2BAttributes(attrs);
            try {
                enableAndBindTier2BAttributes(desc.vertexLayout(), attrs, slice.byteOffset());
                backend.drawElements(desc.primitiveMode(), indexCount, indexType, indicesOffset);
            } finally {
                restoreTier2BAttributes(savedCount);
            }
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

    private boolean supportsVao() {
        final GlCapabilitiesProfile caps = capabilitiesSupplier.get();
        return caps != null && caps.vertexArrayObject();
    }

    private boolean supportsGl30() {
        final GlCapabilitiesProfile caps = capabilitiesSupplier.get();
        return caps != null && caps.gl30();
    }

    private boolean supportsDrawElementsBaseVertex() {
        final GlCapabilitiesProfile caps = capabilitiesSupplier.get();
        return caps != null && caps.drawElementsBaseVertex();
    }

    private static boolean isElementAlignedSlice(final RingSliceView slice, final int stride) {
        return stride > 0 && slice.byteOffset() == (long) slice.baseElement() * stride;
    }

    private int acquireTier2Vao() {
        if (tier2VaoId == 0) {
            stateTracker.captureLegacyVaoIfUnknown();
            tier2VaoId = backend.createVertexArray();
        }
        return tier2VaoId;
    }

    private void bindElementBuffer(final boolean usePrivateVao, final int elementBufferId) {
        if (usePrivateVao) {
            if (tier2VaoBoundEbo != elementBufferId) {
                backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elementBufferId);
                tier2VaoBoundEbo = elementBufferId;
            }
            return;
        }
        stateTracker.captureLegacyVao0ElementArrayBufferIfUnknown();
        backend.bindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, elementBufferId);
        stateTracker.onModernVao0ElementArrayBufferBound(elementBufferId);
    }

    private void preparePrivateVaoTier2A(final VertexLayout layout,
                                         final Standard2DProfile profile,
                                         final int vboId,
                                         final boolean vboBound,
                                         final long baseOffset) {
        if (tier2VaoGenericAttribMask != 0) {
            int remaining = tier2VaoGenericAttribMask;
            while (remaining != 0) {
                final int loc = Integer.numberOfTrailingZeros(remaining);
                remaining &= (remaining - 1);
                backend.disableVertexAttribArray(loc);
            }
            tier2VaoGenericAttribMask = 0;
        }
        final int targetMask = computeTier2AClientStateMask(layout, profile);
        final int diffMask = targetMask ^ tier2VaoClientStateMask;
        if (diffMask != 0) {
            if ((diffMask & CLIENT_BIT_VERTEX) != 0) {
                if ((targetMask & CLIENT_BIT_VERTEX) != 0) {
                    backend.enableClientState(GL11.GL_VERTEX_ARRAY);
                } else {
                    backend.disableClientState(GL11.GL_VERTEX_ARRAY);
                }
            }
            if ((diffMask & CLIENT_BIT_TEXCOORD) != 0) {
                stateTracker.setModernClientActiveTextureUnit(GL13.GL_TEXTURE0);
                if ((targetMask & CLIENT_BIT_TEXCOORD) != 0) {
                    backend.enableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                } else {
                    backend.disableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
                }
            }
            if ((diffMask & CLIENT_BIT_COLOR) != 0) {
                if ((targetMask & CLIENT_BIT_COLOR) != 0) {
                    backend.enableClientState(GL11.GL_COLOR_ARRAY);
                } else {
                    backend.disableClientState(GL11.GL_COLOR_ARRAY);
                }
            }
            tier2VaoClientStateMask = targetMask;
        }
        if (tier2VaoPointerVbo == vboId
                && tier2VaoPointerBaseOffset == baseOffset
                && tier2VaoPointerLayout == layout
                && tier2VaoPointerProfile == profile) {
            return;
        }
        ensureVboBound(vboId, vboBound);
        bindTier2APointersOnly(layout, profile, baseOffset);
        tier2VaoPointerVbo = vboId;
        tier2VaoPointerBaseOffset = baseOffset;
        tier2VaoPointerLayout = layout;
        tier2VaoPointerProfile = profile;
    }

    private int preparePrivateVaoTier2B(final VertexLayout layout,
                                        final List<VertexAttribute> attrs,
                                        final long baseOffset) {
        if (tier2VaoClientStateMask != 0) {
            if ((tier2VaoClientStateMask & CLIENT_BIT_COLOR) != 0) {
                backend.disableClientState(GL11.GL_COLOR_ARRAY);
            }
            if ((tier2VaoClientStateMask & CLIENT_BIT_TEXCOORD) != 0) {
                stateTracker.setModernClientActiveTextureUnit(GL13.GL_TEXTURE0);
                backend.disableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
            }
            if ((tier2VaoClientStateMask & CLIENT_BIT_VERTEX) != 0) {
                backend.disableClientState(GL11.GL_VERTEX_ARRAY);
            }
            tier2VaoClientStateMask = 0;
            tier2VaoPointerVbo = 0;
            tier2VaoPointerBaseOffset = -1L;
            tier2VaoPointerLayout = null;
            tier2VaoPointerProfile = null;
        }
        int targetMask = 0;
        int highLocCount = 0;
        final int stride = layout.strideBytes();
        for (int i = 0; i < attrs.size(); i++) {
            final VertexAttribute attr = attrs.get(i);
            final int loc = attr.location();
            if (loc >= 0 && loc < 32) {
                final int bit = 1 << loc;
                targetMask |= bit;
                if ((tier2VaoGenericAttribMask & bit) == 0) {
                    backend.enableVertexAttribArray(loc);
                    tier2VaoGenericAttribMask |= bit;
                }
            } else {
                backend.enableVertexAttribArray(loc);
                highLocCount++;
            }
            final long attrOffset = baseOffset + attr.byteOffset();
            if (attr.integerAttribute()) {
                backend.vertexAttribIPointer(loc, attr.components(), attr.glType(), stride, attrOffset);
            } else {
                backend.vertexAttribPointer(loc, attr.components(), attr.glType(), attr.normalized(), stride, attrOffset);
            }
        }
        int toDisable = tier2VaoGenericAttribMask & ~targetMask;
        while (toDisable != 0) {
            final int loc = Integer.numberOfTrailingZeros(toDisable);
            toDisable &= (toDisable - 1);
            backend.disableVertexAttribArray(loc);
        }
        tier2VaoGenericAttribMask = targetMask;
        return highLocCount;
    }

    private void disableHighTier2BAttributes(final List<VertexAttribute> attrs) {
        for (int i = attrs.size() - 1; i >= 0; i--) {
            final int loc = attrs.get(i).location();
            if (loc < 0 || loc >= 32) {
                backend.disableVertexAttribArray(loc);
            }
        }
    }

    private static int computeTier2AClientStateMask(final VertexLayout layout, final Standard2DProfile profile) {
        int mask = 0;
        final List<VertexAttribute> attrs = layout.attributes();
        final boolean textured = profile != Standard2DProfile.SOLID_COLOR;
        for (int i = 0; i < attrs.size(); i++) {
            final int loc = attrs.get(i).location();
            if (loc == 0) {
                mask |= CLIENT_BIT_VERTEX;
            } else if (textured && loc == 1) {
                mask |= CLIENT_BIT_TEXCOORD;
            } else if ((textured && loc == 2) || (!textured && loc == 1)) {
                mask |= CLIENT_BIT_COLOR;
            }
        }
        return mask;
    }

    private void bindTier2APointersOnly(final VertexLayout layout,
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
                backend.vertexPointer(attr.components(), attr.glType(), stride, attrOffset);
            } else if (textured && loc == 1) {
                backend.texCoordPointer(attr.components(), attr.glType(), stride, attrOffset);
            } else if ((textured && loc == 2) || (!textured && loc == 1)) {
                backend.colorPointer(attr.components(), attr.glType(), stride, attrOffset);
            }
        }
    }

    private void captureTier2AClientArrays(final VertexLayout layout, final Standard2DProfile profile) {
        savedVertexArray.touched = false;
        savedTexCoordArray.touched = false;
        savedColorArray.touched = false;
        final List<VertexAttribute> attrs = layout.attributes();
        final boolean textured = profile != Standard2DProfile.SOLID_COLOR;
        for (int i = 0; i < attrs.size(); i++) {
            final int loc = attrs.get(i).location();
            if (loc == 0 && !savedVertexArray.touched) {
                savedVertexArray.capture(
                        backend,
                        GL11.GL_VERTEX_ARRAY,
                        GL11.GL_VERTEX_ARRAY_SIZE,
                        GL11.GL_VERTEX_ARRAY_TYPE,
                        GL11.GL_VERTEX_ARRAY_STRIDE,
                        GL15.GL_VERTEX_ARRAY_BUFFER_BINDING,
                        GL11.GL_VERTEX_ARRAY_POINTER
                );
            } else if (textured && loc == 1 && !savedTexCoordArray.touched) {
                savedTexCoordArray.capture(
                        backend,
                        GL11.GL_TEXTURE_COORD_ARRAY,
                        GL11.GL_TEXTURE_COORD_ARRAY_SIZE,
                        GL11.GL_TEXTURE_COORD_ARRAY_TYPE,
                        GL11.GL_TEXTURE_COORD_ARRAY_STRIDE,
                        GL15.GL_TEXTURE_COORD_ARRAY_BUFFER_BINDING,
                        GL11.GL_TEXTURE_COORD_ARRAY_POINTER
                );
            } else if (((textured && loc == 2) || (!textured && loc == 1)) && !savedColorArray.touched) {
                savedColorArray.capture(
                        backend,
                        GL11.GL_COLOR_ARRAY,
                        GL11.GL_COLOR_ARRAY_SIZE,
                        GL11.GL_COLOR_ARRAY_TYPE,
                        GL11.GL_COLOR_ARRAY_STRIDE,
                        GL15.GL_COLOR_ARRAY_BUFFER_BINDING,
                        GL11.GL_COLOR_ARRAY_POINTER
                );
            }
        }
    }

    private void restoreTier2AClientArrays() {
        if (savedColorArray.touched) {
            restoreClientArray(savedColorArray, GL11.GL_COLOR_ARRAY);
            savedColorArray.touched = false;
        }
        if (savedTexCoordArray.touched) {
            restoreClientArray(savedTexCoordArray, GL11.GL_TEXTURE_COORD_ARRAY);
            savedTexCoordArray.touched = false;
        }
        if (savedVertexArray.touched) {
            restoreClientArray(savedVertexArray, GL11.GL_VERTEX_ARRAY);
            savedVertexArray.touched = false;
        }
    }

    private void restoreClientArray(final SavedClientArray saved, final int arrayCap) {
        if (saved.size > 0 && saved.type != 0) {
            stateTracker.captureLegacyArrayBufferIfUnknown();
            backend.bindBuffer(GL15.GL_ARRAY_BUFFER, saved.buffer);
            stateTracker.onModernArrayBufferBound(saved.buffer);
            if (arrayCap == GL11.GL_VERTEX_ARRAY) {
                backend.vertexPointer(saved.size, saved.type, saved.stride, saved.pointer);
            } else if (arrayCap == GL11.GL_TEXTURE_COORD_ARRAY) {
                backend.texCoordPointer(saved.size, saved.type, saved.stride, saved.pointer);
            } else if (arrayCap == GL11.GL_COLOR_ARRAY) {
                backend.colorPointer(saved.size, saved.type, saved.stride, saved.pointer);
            }
        }
        if (saved.enabled) {
            backend.enableClientState(arrayCap);
        } else {
            backend.disableClientState(arrayCap);
        }
    }

    private int captureTier2BAttributes(final List<VertexAttribute> attrs) {
        final int count = attrs.size();
        ensureSavedVertexAttribCapacity(count);
        final boolean queryInteger = supportsGl30();
        for (int i = 0; i < count; i++) {
            final int loc = attrs.get(i).location();
            final SavedVertexAttrib saved = savedVertexAttribs[i];
            saved.location = loc;
            saved.enabled = backend.getVertexAttribI(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_ENABLED) != 0;
            saved.size = backend.getVertexAttribI(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_SIZE);
            saved.type = backend.getVertexAttribI(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_TYPE);
            saved.normalized = backend.getVertexAttribI(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_NORMALIZED) != 0;
            saved.stride = backend.getVertexAttribI(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_STRIDE);
            saved.buffer = backend.getVertexAttribI(loc, GL15.GL_VERTEX_ATTRIB_ARRAY_BUFFER_BINDING);
            saved.integerAttr = queryInteger
                    && backend.getVertexAttribI(loc, GL30.GL_VERTEX_ATTRIB_ARRAY_INTEGER) != 0;
            saved.pointer = backend.getVertexAttribPointer(loc, GL20.GL_VERTEX_ATTRIB_ARRAY_POINTER);
        }
        return count;
    }

    private void restoreTier2BAttributes(final int count) {
        for (int i = count - 1; i >= 0; i--) {
            final SavedVertexAttrib saved = savedVertexAttribs[i];
            if (saved.size > 0 && saved.type != 0) {
                stateTracker.captureLegacyArrayBufferIfUnknown();
                backend.bindBuffer(GL15.GL_ARRAY_BUFFER, saved.buffer);
                stateTracker.onModernArrayBufferBound(saved.buffer);
                if (saved.integerAttr) {
                    backend.vertexAttribIPointer(saved.location, saved.size, saved.type, saved.stride, saved.pointer);
                } else {
                    backend.vertexAttribPointer(
                            saved.location, saved.size, saved.type, saved.normalized, saved.stride, saved.pointer);
                }
            }
            if (saved.enabled) {
                backend.enableVertexAttribArray(saved.location);
            } else {
                backend.disableVertexAttribArray(saved.location);
            }
        }
    }

    private void ensureSavedVertexAttribCapacity(final int needed) {
        if (savedVertexAttribs.length >= needed) {
            return;
        }
        final int oldLen = savedVertexAttribs.length;
        savedVertexAttribs = Arrays.copyOf(savedVertexAttribs, needed);
        for (int i = oldLen; i < needed; i++) {
            savedVertexAttribs[i] = new SavedVertexAttrib();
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

    private void applyMvpForTier2A(final float @Nullable [] mvp) {
        if (mvp == null) {
            restoreMvpIfOverridden();
            return;
        }
        if (mvpOverridden) {
            if (activeMvp == mvp || Arrays.equals(activeMvp, mvp)) {
                return;
            }
            loadProjectionWithIdentityModelView(mvp);
            activeMvp = mvp;
            return;
        }
        saveProjectionAndModelView();
        mvpOverridden = true;
        loadProjectionWithIdentityModelView(mvp);
        activeMvp = mvp;
    }

    void restoreMvpIfOverridden() {
        if (!mvpOverridden) {
            return;
        }
        mvpOverridden = false;
        activeMvp = null;
        restoreProjectionAndModelView();
    }

    // GL_PROJECTION 栈最小深度仅为 2，用 getFloatv/loadMatrixf 直接保存与恢复以避免 GL_STACK_OVERFLOW。
    private void saveProjectionAndModelView() {
        final int queriedMode = backend.getInteger(GL11.GL_MATRIX_MODE);
        savedMatrixMode = queriedMode != 0 ? queriedMode : GL11.GL_MODELVIEW;
        backend.getFloatv(GL11.GL_PROJECTION_MATRIX, savedProjectionMatrix);
        backend.getFloatv(GL11.GL_MODELVIEW_MATRIX, savedModelViewMatrix);
    }

    private void loadProjectionWithIdentityModelView(final float[] mvp) {
        backend.matrixMode(GL11.GL_PROJECTION);
        backend.loadMatrixf(mvp);
        backend.matrixMode(GL11.GL_MODELVIEW);
        backend.loadIdentity();
    }

    private void restoreProjectionAndModelView() {
        backend.matrixMode(GL11.GL_MODELVIEW);
        backend.loadMatrixf(savedModelViewMatrix);
        backend.matrixMode(GL11.GL_PROJECTION);
        backend.loadMatrixf(savedProjectionMatrix);
        backend.matrixMode(savedMatrixMode);
    }

    void onContextRecreated() {
        resetPrivateVaoCache();
        tier2VaoId = 0;
        tier2aMvpMatrices.clear();
        mvpScopeActive = false;
        mvpOverridden = false;
        activeMvp = null;
    }

    void close() {
        resetPrivateVaoCache();
        if (tier2VaoId != 0) {
            backend.deleteVertexArray(tier2VaoId);
            tier2VaoId = 0;
        }
        tier2aMvpMatrices.clear();
        mvpScopeActive = false;
        mvpOverridden = false;
        activeMvp = null;
    }

    private void resetPrivateVaoCache() {
        tier2VaoBoundEbo = 0;
        tier2VaoClientStateMask = 0;
        tier2VaoGenericAttribMask = 0;
        tier2VaoPointerVbo = 0;
        tier2VaoPointerBaseOffset = -1L;
        tier2VaoPointerLayout = null;
        tier2VaoPointerProfile = null;
    }

    private static final class SavedClientArray {

        boolean touched;
        boolean enabled;
        int     size;
        int     type;
        int     stride;
        int     buffer;
        long    pointer;

        void capture(final GlBackend backend,
                     final int enableCap,
                     final int sizePname,
                     final int typePname,
                     final int stridePname,
                     final int bufferPname,
                     final int pointerPname) {
            this.touched = true;
            this.enabled = backend.isEnabled(enableCap);
            this.size = backend.getInteger(sizePname);
            this.type = backend.getInteger(typePname);
            this.stride = backend.getInteger(stridePname);
            this.buffer = backend.getInteger(bufferPname);
            this.pointer = backend.getPointer(pointerPname);
        }

    }

    private static final class SavedVertexAttrib {

        int     location;
        boolean enabled;
        int     size;
        int     type;
        boolean normalized;
        int     stride;
        int     buffer;
        boolean integerAttr;
        long    pointer;

    }

}
