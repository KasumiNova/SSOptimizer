package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.graphics.TextureLoader;
import com.fs.graphics.TextureObject;
import github.kasuminova.ssoptimizer.common.loading.texture.compress.TextureDimensionSupport;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.FastResourceImageDecoder;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConversionResult;
import github.kasuminova.ssoptimizer.common.loading.texture.decode.TexturePixelConverter;
import github.kasuminova.ssoptimizer.common.loading.texture.residency.TextureResourceLoader;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.HashMap;

/**
 * GL 上传调用的织入目标由 TextureLoaderUploadMixin 处理。
 */
@Mixin(targets = GameClassNames.TEXTURE_LOADER_DOTTED)
public abstract class TextureLoaderMixin {

    @Shadow(remap = false)
    private HashMap<String, TextureObject> textureCache;

    @Shadow(remap = false)
    private int imageWidth;

    @Shadow(remap = false)
    private int imageHeight;

    @Shadow(remap = false)
    private Color upperHalfColor;

    @Shadow(remap = false)
    private Color averageColor;

    @Shadow(remap = false)
    private Color lowerHalfColor;

    @Overwrite(remap = false)
    private ByteBuffer convertPixels(final BufferedImage image, final TextureObject texture) {
        final TexturePixelConversionResult result = TexturePixelConverter.convert(image);
        this.imageWidth = image.getWidth();
        this.imageHeight = image.getHeight();
        texture.setTextureHeight(result.textureHeight());
        texture.setTextureWidth(result.textureWidth());
        this.upperHalfColor = result.upperHalfColor();
        this.averageColor = result.averageColor();
        this.lowerHalfColor = result.lowerHalfColor();
        return result.buffer();
    }

    @Overwrite(remap = false)
    private int textureDimension(final int size) {
        return TextureDimensionSupport.textureDimension(size);
    }

    @Overwrite(remap = false)
    public TextureObject loadTexture(final String path) throws IOException {
        return TextureResourceLoader.loadTexture((TextureLoader) (Object) this, this.textureCache, path);
    }

    @Redirect(
            method = "readImage",
            remap = false,
            at = @At(
                    value = "INVOKE",
                    target = "Ljavax/imageio/ImageIO;read(Ljava/io/InputStream;)Ljava/awt/image/BufferedImage;"
            )
    )
    private @Nullable BufferedImage ssoptimizer$decodeImage(final InputStream inputStream,
                                                            final String path)
            throws IOException {
        return FastResourceImageDecoder.decode(path, inputStream);
    }

}
