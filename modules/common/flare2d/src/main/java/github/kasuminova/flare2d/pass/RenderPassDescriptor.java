package github.kasuminova.flare2d.pass;

import github.kasuminova.flare2d.ExperimentalFlareApi;

import java.util.Objects;

/**
 * 不可变的声明式渲染通道描述，显式规定目标帧缓冲、视口、裁剪、LoadOp/StoreOp 与固定状态基线。
 */
@ExperimentalFlareApi
public final class RenderPassDescriptor {

    private final RenderTarget target;
    private final int          viewportX;
    private final int          viewportY;
    private final int          viewportWidth;
    private final int          viewportHeight;
    private final boolean      scissorEnabled;
    private final int          scissorX;
    private final int          scissorY;
    private final int          scissorWidth;
    private final int          scissorHeight;
    private final LoadOp       colorLoadOp;
    private final StoreOp      colorStoreOp;
    private final float        clearRed;
    private final float        clearGreen;
    private final float        clearBlue;
    private final float        clearAlpha;
    private final LoadOp       stencilLoadOp;
    private final StoreOp      stencilStoreOp;
    private final int          clearStencil;
    private final boolean      disableDepthTest;
    private final boolean      disableCullFace;
    private final boolean      enableAllColorMasksOnEnter;

    private RenderPassDescriptor(final Builder builder) {
        this.target = Objects.requireNonNull(builder.target, "target");
        this.viewportX = builder.viewportX;
        this.viewportY = builder.viewportY;
        this.viewportWidth = builder.viewportCustom ? builder.viewportWidth : this.target.width();
        this.viewportHeight = builder.viewportCustom ? builder.viewportHeight : this.target.height();
        if (this.viewportWidth <= 0 || this.viewportHeight <= 0) {
            throw new IllegalArgumentException(
                    "视口尺寸必须为正整数: " + this.viewportWidth + "x" + this.viewportHeight
            );
        }
        this.scissorEnabled = builder.scissorEnabled;
        this.scissorX = builder.scissorX;
        this.scissorY = builder.scissorY;
        this.scissorWidth = builder.scissorWidth;
        this.scissorHeight = builder.scissorHeight;
        if (this.scissorEnabled && (this.scissorWidth < 0 || this.scissorHeight < 0)) {
            throw new IllegalArgumentException(
                    "裁剪矩形宽高不能为负数: " + this.scissorWidth + "x" + this.scissorHeight
            );
        }
        this.colorLoadOp = Objects.requireNonNull(builder.colorLoadOp, "colorLoadOp");
        this.colorStoreOp = Objects.requireNonNull(builder.colorStoreOp, "colorStoreOp");
        this.clearRed = builder.clearRed;
        this.clearGreen = builder.clearGreen;
        this.clearBlue = builder.clearBlue;
        this.clearAlpha = builder.clearAlpha;
        this.stencilLoadOp = Objects.requireNonNull(builder.stencilLoadOp, "stencilLoadOp");
        this.stencilStoreOp = Objects.requireNonNull(builder.stencilStoreOp, "stencilStoreOp");
        this.clearStencil = builder.clearStencil;
        this.disableDepthTest = builder.disableDepthTest;
        this.disableCullFace = builder.disableCullFace;
        this.enableAllColorMasksOnEnter = builder.enableAllColorMasksOnEnter;
    }

    public RenderTarget target() {
        return target;
    }

    public int viewportX() {
        return viewportX;
    }

    public int viewportY() {
        return viewportY;
    }

    public int viewportWidth() {
        return viewportWidth;
    }

    public int viewportHeight() {
        return viewportHeight;
    }

    public boolean scissorEnabled() {
        return scissorEnabled;
    }

    public int scissorX() {
        return scissorX;
    }

    public int scissorY() {
        return scissorY;
    }

    public int scissorWidth() {
        return scissorWidth;
    }

    public int scissorHeight() {
        return scissorHeight;
    }

    public LoadOp colorLoadOp() {
        return colorLoadOp;
    }

    public StoreOp colorStoreOp() {
        return colorStoreOp;
    }

    public float clearRed() {
        return clearRed;
    }

    public float clearGreen() {
        return clearGreen;
    }

    public float clearBlue() {
        return clearBlue;
    }

    public float clearAlpha() {
        return clearAlpha;
    }

    public LoadOp stencilLoadOp() {
        return stencilLoadOp;
    }

    public StoreOp stencilStoreOp() {
        return stencilStoreOp;
    }

    public int clearStencil() {
        return clearStencil;
    }

    public boolean disableDepthTest() {
        return disableDepthTest;
    }

    public boolean disableCullFace() {
        return disableCullFace;
    }

    public boolean enableAllColorMasksOnEnter() {
        return enableAllColorMasksOnEnter;
    }

    public static Builder builder(final RenderTarget target) {
        return new Builder(target);
    }

    /**
     * {@link RenderPassDescriptor} 的链式构建器。
     */
    @ExperimentalFlareApi
    public static final class Builder {

        private final RenderTarget target;

        private boolean viewportCustom;
        private int     viewportX;
        private int     viewportY;
        private int     viewportWidth;
        private int     viewportHeight;

        private boolean scissorEnabled;
        private int     scissorX;
        private int     scissorY;
        private int     scissorWidth;
        private int     scissorHeight;

        private LoadOp  colorLoadOp  = LoadOp.LOAD;
        private StoreOp colorStoreOp = StoreOp.STORE;
        private float   clearRed;
        private float   clearGreen;
        private float   clearBlue;
        private float   clearAlpha;

        private LoadOp  stencilLoadOp  = LoadOp.LOAD;
        private StoreOp stencilStoreOp = StoreOp.STORE;
        private int     clearStencil;

        private boolean disableDepthTest = true;
        private boolean disableCullFace  = true;

        private boolean enableAllColorMasksOnEnter = true;

        private Builder(final RenderTarget target) {
            this.target = Objects.requireNonNull(target, "target");
        }

        public Builder viewport(final int x, final int y, final int width, final int height) {
            this.viewportCustom = true;
            this.viewportX = x;
            this.viewportY = y;
            this.viewportWidth = width;
            this.viewportHeight = height;
            return this;
        }

        public Builder scissor(final int x, final int y, final int width, final int height) {
            this.scissorEnabled = true;
            this.scissorX = x;
            this.scissorY = y;
            this.scissorWidth = width;
            this.scissorHeight = height;
            return this;
        }

        public Builder disableScissor() {
            this.scissorEnabled = false;
            return this;
        }

        public Builder colorLoadOp(final LoadOp op) {
            this.colorLoadOp = op;
            return this;
        }

        public Builder colorStoreOp(final StoreOp op) {
            this.colorStoreOp = op;
            return this;
        }

        public Builder clearColor(final float red, final float green, final float blue, final float alpha) {
            this.clearRed = red;
            this.clearGreen = green;
            this.clearBlue = blue;
            this.clearAlpha = alpha;
            return this;
        }

        public Builder stencilLoadOp(final LoadOp op) {
            this.stencilLoadOp = op;
            return this;
        }

        public Builder stencilStoreOp(final StoreOp op) {
            this.stencilStoreOp = op;
            return this;
        }

        public Builder clearStencil(final int value) {
            this.clearStencil = value;
            return this;
        }

        public Builder disableDepthTest(final boolean disable) {
            this.disableDepthTest = disable;
            return this;
        }

        public Builder disableCullFace(final boolean disable) {
            this.disableCullFace = disable;
            return this;
        }

        public Builder enableAllColorMasksOnEnter(final boolean enable) {
            this.enableAllColorMasksOnEnter = enable;
            return this;
        }

        public RenderPassDescriptor build() {
            return new RenderPassDescriptor(this);
        }

    }

}
