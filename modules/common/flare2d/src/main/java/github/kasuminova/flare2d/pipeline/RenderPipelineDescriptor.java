package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.ColorMask;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.flare2d.state.StencilState;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;

import java.util.Objects;

/**
 * 不可变的渲染管线声明描述，定义着色器、顶点布局、图元拓扑、固定状态及多纹理合批槽位配置。
 */
@ExperimentalFlareApi
public final class RenderPipelineDescriptor {

    /**
     * 管线允许声明的最大纹理槽位数；自动多纹理合批仍受 {@link GlStateTracker#MAX_TRACKED_TEX_UNITS} 限制。
     */
    public static final int MAX_PIPELINE_TEXTURE_SLOTS = 32;

    private final String       name;
    private final ShaderSource shader;
    private final VertexLayout vertexLayout;
    private final int          primitiveMode;
    private final int          verticesPerInstance;

    private final BlendMode     blendMode;
    private final boolean       dynamicBlend;
    private final StencilMode   stencilMode;
    private final StencilState  stencilState;
    private final AlphaTestMode alphaTestMode;

    private final @Nullable ColorMask colorMask;

    private final Standard2DProfile standard2dProfile;

    private final int     textureSlotCount;
    private final int     texSlotAttributeByteOffset;
    private final boolean premultipliedAlphaAddBatching;
    private final boolean dynamicStencilRef;

    private RenderPipelineDescriptor(final Builder builder) {
        this.name = Objects.requireNonNull(builder.name, "name");
        if (this.name.isBlank()) {
            throw new IllegalArgumentException("管线名称不能为空白");
        }
        this.shader = Objects.requireNonNull(builder.shader, "shader");
        this.vertexLayout = Objects.requireNonNull(builder.vertexLayout, "vertexLayout");
        this.primitiveMode = builder.primitiveMode;
        if (builder.verticesPerInstance < 1) {
            throw new IllegalArgumentException("verticesPerInstance 必须大于等于 1: " + builder.verticesPerInstance);
        }
        this.verticesPerInstance = builder.verticesPerInstance;
        this.blendMode = Objects.requireNonNull(builder.blendMode, "blendMode");
        this.dynamicBlend = builder.dynamicBlend;
        this.stencilState = Objects.requireNonNull(builder.stencilState, "stencilState");
        this.stencilMode = this.stencilState.mode();
        this.colorMask = builder.colorMask;
        this.alphaTestMode = Objects.requireNonNull(builder.alphaTestMode, "alphaTestMode");
        this.standard2dProfile = Objects.requireNonNull(builder.standard2dProfile, "standard2dProfile");
        if (builder.textureSlotCount < 0 || builder.textureSlotCount > MAX_PIPELINE_TEXTURE_SLOTS) {
            throw new IllegalArgumentException(
                    "textureSlotCount 必须在 [0, " + MAX_PIPELINE_TEXTURE_SLOTS + "] 范围内: " + builder.textureSlotCount
            );
        }
        this.textureSlotCount = builder.textureSlotCount;
        if (builder.texSlotAttributeByteOffset < -1) {
            throw new IllegalArgumentException("texSlotAttributeByteOffset 不能小于 -1: " + builder.texSlotAttributeByteOffset);
        }
        if (builder.texSlotAttributeByteOffset >= 0 && builder.textureSlotCount > GlStateTracker.MAX_TRACKED_TEX_UNITS) {
            throw new IllegalArgumentException(
                    "自动多纹理合批的 textureSlotCount 不能超过 " + GlStateTracker.MAX_TRACKED_TEX_UNITS
                            + ": " + builder.textureSlotCount
            );
        }
        if (builder.texSlotAttributeByteOffset >= 0
                && (long) builder.texSlotAttributeByteOffset + Float.BYTES > this.vertexLayout.strideBytes()) {
            throw new IllegalArgumentException(
                    "texSlotAttributeByteOffset 越界: offset=" + builder.texSlotAttributeByteOffset
                            + ", strideBytes=" + this.vertexLayout.strideBytes()
            );
        }
        this.texSlotAttributeByteOffset = builder.texSlotAttributeByteOffset;
        if (builder.premultipliedAlphaAddBatching) {
            if (this.textureSlotCount <= 1 || this.texSlotAttributeByteOffset < 0) {
                throw new IllegalArgumentException(
                        "启用 premultipliedAlphaAddBatching 的管线必须先启用多纹理槽位合批: " + this.name
                );
            }
            if (this.textureSlotCount > GlStateTracker.MAX_TRACKED_TEX_UNITS) {
                throw new IllegalArgumentException(
                        "premultipliedAlphaAddBatching 仅支持不超过 " + GlStateTracker.MAX_TRACKED_TEX_UNITS
                                + " 个纹理槽位: " + this.textureSlotCount
                );
            }
        }
        this.premultipliedAlphaAddBatching = builder.premultipliedAlphaAddBatching;
        if (builder.dynamicStencilRef
                && (this.stencilState.mode() != StencilMode.ENABLED || !this.stencilState.overrideParameters())) {
            throw new IllegalArgumentException(
                    "启用 dynamicStencilRef 的管线必须声明显式开启且覆盖参数的 StencilState: " + this.name
            );
        }
        this.dynamicStencilRef = builder.dynamicStencilRef;
    }

    public String name() {
        return name;
    }

    public ShaderSource shader() {
        return shader;
    }

    public VertexLayout vertexLayout() {
        return vertexLayout;
    }

    public int primitiveMode() {
        return primitiveMode;
    }

    public int verticesPerInstance() {
        return verticesPerInstance;
    }

    public BlendMode blendMode() {
        return blendMode;
    }

    public boolean dynamicBlend() {
        return dynamicBlend;
    }

    public StencilMode stencilMode() {
        return stencilMode;
    }

    public StencilState stencilState() {
        return stencilState;
    }

    /**
     * 返回管线声明的颜色写入掩码；为 {@code null} 表示沿用兼容域当前掩码。
     */
    public @Nullable ColorMask colorMask() {
        return colorMask;
    }

    public AlphaTestMode alphaTestMode() {
        return alphaTestMode;
    }

    public Standard2DProfile standard2dProfile() {
        return standard2dProfile;
    }

    public int textureSlotCount() {
        return textureSlotCount;
    }

    /**
     * 返回每实例或每顶点字节流中 {@code float texSlot} 属性的字节偏移；返回 {@code -1} 表示不自动写入纹理槽位（单纹理模式）。
     * 启用自动多纹理合批（返回值 {@code >= 0}）时，调用方写入顶点数据必须将该偏移初始化为 {@code 0.0f}，
     * Flare2D 仅在合批分配到非零槽位（{@code slot > 0}）时原地回写槽位号。
     */
    public int texSlotAttributeByteOffset() {
        return texSlotAttributeByteOffset;
    }

    /**
     * 返回该管线是否启用多纹理槽位自动合批。
     */
    public boolean supportsMultiTextureBatching() {
        return textureSlotCount > 1 && texSlotAttributeByteOffset >= 0;
    }

    /**
     * 返回该管线是否在 Tier 1 回放期将 {@link BlendMode#ALPHA} 与 {@link BlendMode#ADDITIVE}
     * 归并为 {@link BlendMode#PREMULTIPLIED_ALPHA} 并通过顶点 {@code texSlot} 高位编码片元混合模式。
     * Tier 2 兼容路径始终保持原版动态 {@link BlendMode}，不受该开关影响。
     */
    public boolean supportsPremultipliedAlphaAddBatching() {
        return premultipliedAlphaAddBatching;
    }

    /**
     * 返回该管线在回放期是否使用会话当前分配的动态模板参考值替代 {@link StencilState#ref()}。
     */
    public boolean usesDynamicStencilRef() {
        return dynamicStencilRef;
    }

    public static Builder builder(final String name) {
        return new Builder(name);
    }

    /**
     * {@link RenderPipelineDescriptor} 的链式构建器。
     */
    @ExperimentalFlareApi
    public static final class Builder {

        private final String           name;
        private @Nullable ShaderSource shader;
        private @Nullable VertexLayout vertexLayout;

        private int primitiveMode       = GL11.GL_TRIANGLE_STRIP;
        private int verticesPerInstance = 4;

        private BlendMode     blendMode     = BlendMode.ALPHA;
        private boolean       dynamicBlend;
        private StencilState  stencilState  = StencilState.INHERIT;
        private AlphaTestMode alphaTestMode = AlphaTestMode.INHERIT;

        private @Nullable ColorMask colorMask;

        private Standard2DProfile standard2dProfile = Standard2DProfile.NONE;

        private int     textureSlotCount           = 1;
        private int     texSlotAttributeByteOffset = -1;
        private boolean premultipliedAlphaAddBatching;
        private boolean dynamicStencilRef;

        private Builder(final String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        public Builder shader(final ShaderSource shader) {
            this.shader = shader;
            return this;
        }

        public Builder vertexLayout(final VertexLayout vertexLayout) {
            this.vertexLayout = vertexLayout;
            return this;
        }

        public Builder primitiveMode(final int primitiveMode) {
            this.primitiveMode = primitiveMode;
            return this;
        }

        public Builder primitiveTopology(final PrimitiveTopology topology) {
            this.primitiveMode = Objects.requireNonNull(topology, "topology").glMode();
            return this;
        }

        public Builder verticesPerInstance(final int verticesPerInstance) {
            this.verticesPerInstance = verticesPerInstance;
            return this;
        }

        public Builder blendMode(final BlendMode blendMode) {
            this.blendMode = blendMode;
            return this;
        }

        public Builder dynamicBlend(final boolean dynamicBlend) {
            this.dynamicBlend = dynamicBlend;
            return this;
        }

        public Builder stencilMode(final StencilMode stencilMode) {
            this.stencilState = StencilState.fromMode(stencilMode);
            return this;
        }

        public Builder stencilState(final StencilState stencilState) {
            this.stencilState = Objects.requireNonNull(stencilState, "stencilState");
            return this;
        }

        public Builder colorMask(final @Nullable ColorMask colorMask) {
            this.colorMask = colorMask;
            return this;
        }

        public Builder alphaTestMode(final AlphaTestMode alphaTestMode) {
            this.alphaTestMode = alphaTestMode;
            return this;
        }

        public Builder standard2dProfile(final Standard2DProfile profile) {
            this.standard2dProfile = Objects.requireNonNull(profile, "profile");
            return this;
        }

        public Builder textureSlotCount(final int textureSlotCount) {
            this.textureSlotCount = textureSlotCount;
            return this;
        }

        public Builder texSlotAttributeByteOffset(final int texSlotAttributeByteOffset) {
            this.texSlotAttributeByteOffset = texSlotAttributeByteOffset;
            return this;
        }

        public Builder premultipliedAlphaAddBatching(final boolean premultipliedAlphaAddBatching) {
            this.premultipliedAlphaAddBatching = premultipliedAlphaAddBatching;
            return this;
        }

        public Builder dynamicStencilRef(final boolean dynamicStencilRef) {
            this.dynamicStencilRef = dynamicStencilRef;
            return this;
        }

        public RenderPipelineDescriptor build() {
            return new RenderPipelineDescriptor(this);
        }

    }

}
