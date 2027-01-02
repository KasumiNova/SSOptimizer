package github.kasuminova.flare2d.pass;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.texture.Texture2DDescriptor;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 不可变的离屏渲染目标声明描述，支持外部传入颜色附件纹理或由 Flare2D 托管创建 2D 颜色附件纹理。
 */
@ExperimentalFlareApi
public final class RenderTargetDescriptor {

    private final String name;
    private final int    width;
    private final int    height;

    private final int[] colorAttachments;

    private final List<Texture2DDescriptor> managedColorAttachments;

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
        final int[] externalAttachments = builder.colorAttachments;
        final List<Texture2DDescriptor> managedAttachments = builder.managedColorAttachments;
        final boolean hasExternal = externalAttachments != null && externalAttachments.length > 0;
        final boolean hasManaged = managedAttachments != null && !managedAttachments.isEmpty();
        if (hasExternal == hasManaged) {
            throw new IllegalArgumentException("离屏渲染目标必须在外部颜色附件与托管颜色附件中二选一且至少提供 1 个");
        }
        if (externalAttachments != null && externalAttachments.length > 0) {
            for (int i = 0; i < externalAttachments.length; i++) {
                if (externalAttachments[i] <= 0) {
                    throw new IllegalArgumentException(
                            "颜色附件纹理 ID 必须为正整数: index=" + i + ", textureId=" + externalAttachments[i]
                    );
                }
            }
            this.colorAttachments = Arrays.copyOf(externalAttachments, externalAttachments.length);
            this.managedColorAttachments = List.of();
        } else {
            final List<Texture2DDescriptor> nonNullManaged = Objects.requireNonNull(managedAttachments);
            for (final Texture2DDescriptor tex : nonNullManaged) {
                Objects.requireNonNull(tex, "managedColorAttachment");
                if (tex.width() != this.width || tex.height() != this.height) {
                    throw new IllegalArgumentException(
                            "托管颜色附件尺寸必须与渲染目标一致: target=" + this.width + "x" + this.height
                                    + ", attachment=" + tex.width() + "x" + tex.height()
                    );
                }
            }
            this.colorAttachments = new int[0];
            this.managedColorAttachments = List.copyOf(nonNullManaged);
        }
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

    public boolean usesManagedColorAttachments() {
        return !managedColorAttachments.isEmpty();
    }

    public int colorAttachmentCount() {
        return usesManagedColorAttachments() ? managedColorAttachments.size() : colorAttachments.length;
    }

    public int colorAttachmentTexture(final int index) {
        return colorAttachments[index];
    }

    public Texture2DDescriptor managedColorAttachment(final int index) {
        return managedColorAttachments.get(index);
    }

    public boolean hasStencilAttachment() {
        return stencilAttachment;
    }

    public static Builder builder(final String name) {
        return new Builder(name);
    }

    /**
     * {@link RenderTargetDescriptor} 的链式构建器。
     */
    @ExperimentalFlareApi
    public static final class Builder {

        private final String name;
        private int          width;
        private int          height;

        private int @Nullable [] colorAttachments;

        private @Nullable List<Texture2DDescriptor> managedColorAttachments;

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
            this.managedColorAttachments = null;
            return this;
        }

        public Builder managedColorAttachments(final Texture2DDescriptor... descriptors) {
            Objects.requireNonNull(descriptors, "descriptors");
            this.managedColorAttachments = List.of(descriptors);
            this.colorAttachments = null;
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
