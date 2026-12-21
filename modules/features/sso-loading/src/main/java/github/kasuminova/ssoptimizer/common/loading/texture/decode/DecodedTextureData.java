package github.kasuminova.ssoptimizer.common.loading.texture.decode;

public record DecodedTextureData(int imageWidth,
                                 int imageHeight,
                                 boolean hasAlpha,
                                 TexturePixelConversionResult conversionResult) {
}
