package github.kasuminova.flare2d.texture;

import github.kasuminova.flare2d.ExperimentalFlareApi;

import java.util.Objects;

/**
 * 不可变的 2D 纹理声明描述。
 */
@ExperimentalFlareApi
public final class Texture2DDescriptor {

    private final String        name;
    private final int           width;
    private final int           height;
    private final PixelFormat   format;
    private final TextureFilter minFilter;
    private final TextureFilter magFilter;
    private final TextureWrap   wrapS;
    private final TextureWrap   wrapT;
    private final boolean       generateMipmap;

    private Texture2DDescriptor(final Builder builder) {
        this.name = Objects.requireNonNull(builder.name, "name");
        if (this.name.isBlank()) {
            throw new IllegalArgumentException("纹理名称不能为空白");
        }
        if (builder.width <= 0 || builder.height <= 0) {
            throw new IllegalArgumentException("纹理尺寸必须为正整数: " + builder.width + "x" + builder.height);
        }
        this.width = builder.width;
        this.height = builder.height;
        this.format = Objects.requireNonNull(builder.format, "format");
        this.minFilter = Objects.requireNonNull(builder.minFilter, "minFilter");
        this.magFilter = Objects.requireNonNull(builder.magFilter, "magFilter");
        this.wrapS = Objects.requireNonNull(builder.wrapS, "wrapS");
        this.wrapT = Objects.requireNonNull(builder.wrapT, "wrapT");
        this.generateMipmap = builder.generateMipmap;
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

    public PixelFormat format() {
        return format;
    }

    public TextureFilter minFilter() {
        return minFilter;
    }

    public TextureFilter magFilter() {
        return magFilter;
    }

    public TextureWrap wrapS() {
        return wrapS;
    }

    public TextureWrap wrapT() {
        return wrapT;
    }

    public boolean generateMipmap() {
        return generateMipmap;
    }

    public static Builder builder(final String name) {
        return new Builder(name);
    }

    @ExperimentalFlareApi
    public static final class Builder {

        private final String  name;
        private int           width;
        private int           height;
        private PixelFormat   format    = PixelFormat.RGBA8;
        private TextureFilter minFilter = TextureFilter.LINEAR;
        private TextureFilter magFilter = TextureFilter.LINEAR;
        private TextureWrap   wrapS     = TextureWrap.CLAMP_TO_EDGE;
        private TextureWrap   wrapT     = TextureWrap.CLAMP_TO_EDGE;
        private boolean       generateMipmap;

        private Builder(final String name) {
            this.name = Objects.requireNonNull(name, "name");
        }

        public Builder size(final int width, final int height) {
            this.width = width;
            this.height = height;
            return this;
        }

        public Builder format(final PixelFormat format) {
            this.format = format;
            return this;
        }

        public Builder filter(final TextureFilter minFilter, final TextureFilter magFilter) {
            this.minFilter = minFilter;
            this.magFilter = magFilter;
            return this;
        }

        public Builder wrap(final TextureWrap wrapS, final TextureWrap wrapT) {
            this.wrapS = wrapS;
            this.wrapT = wrapT;
            return this;
        }

        public Builder generateMipmap(final boolean generateMipmap) {
            this.generateMipmap = generateMipmap;
            return this;
        }

        public Texture2DDescriptor build() {
            return new Texture2DDescriptor(this);
        }

    }

}
