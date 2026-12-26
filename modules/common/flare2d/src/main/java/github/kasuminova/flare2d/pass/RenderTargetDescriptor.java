package github.kasuminova.flare2d.pass;

import github.kasuminova.flare2d.ExperimentalFlareApi;

import java.util.Arrays;
import java.util.Objects;

/**
 * 不可变的离屏渲染目标声明描述，定义外部颜色附件纹理、尺寸与可选模板附件。
 */
@ExperimentalFlareApi
public final class RenderTargetDescriptor {
    private final String name;
    private final int width;
    private final int height;
    private final int[] colorAttachments;
    private final boolean stencilAttachment;

    private RenderTargetDescriptor(final Builder builder) {
        this.name = Objects.requireNonNull(builder.name, "name");
        if (this.name.isBlank()) {
            throw new IllegalArgumentException("渲染目标名称不能为空白");
        }
        if (builder.width <= 0 || builder.height <= 0) {
            throw new IllegalArgumentException(
                    "渲染目标尺寸必须为正整数: " + builder.width + "x" + builder.height
            );
        }
        this.width = builder.width;
        this.height = builder.height;
        if (builder.colorAttachments == null || builder.colorAttachments.length == 0) {
            throw new IllegalArgumentException("离屏渲染目标至少需要 1 个颜色附件纹理");
        }
        for (int i = 0; i < builder.colorAttachments.length; i++) {
            if (builder.colorAttachments[i] <= 0) {
                throw new IllegalArgumentException(
                        "颜色附件纹理 ID 必须为正整数: index=" + i + ", textureId=" + builder.colorAttachments[i]
                );
            }
        }
        this.colorAttachments = Arrays.copyOf(builder.colorAttachments, builder.colorAttachments.length);
        this.stencilAttachment = builder.stencilAttachment;
    }

    public String name() {
        return name;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int colorAttachmentCount() {
        return colorAttachments.length;
    }

    public int colorAttachmentTexture(final int index) {
        return colorAttachments[index];
    }

    public boolean hasStencilAttachment() {
        return stencilAttachment;
    }

    public static Builder builder(final String name) {
        return new Builder(name);
    }

    /** {@link RenderTargetDescriptor} 的链式构建器。 */
    @ExperimentalFlareApi
    public static final class Builder {
        private final String name;
        private int width;
        private int height;
        private int[] colorAttachments;
        private boolean stencilAttachment;

        private Builder(final String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        public Builder size(final int width, final int height) {
            this.width = width;
            this.height = height;
            return this;
        }

        public Builder colorAttachments(final int... textureIds) {
            this.colorAttachments = Objects.requireNonNull(textureIds, "textureIds");
            return this;
        }

        public Builder stencilAttachment(final boolean enabled) {
            this.stencilAttachment = enabled;
            return this;
        }

        public RenderTargetDescriptor build() {
            return new RenderTargetDescriptor(this);
        }
    }
}
