package github.kasuminova.ssoptimizer.common.loading.texture.decode;

import github.kasuminova.ssoptimizer.common.loading.texture.compress.AlphaKind;
import java.awt.*;
import java.nio.ByteBuffer;

public record TexturePixelConversionResult(ByteBuffer buffer,
                                           int textureWidth,
                                           int textureHeight,
                                           Color averageColor,
                                           Color upperHalfColor,
                                           Color lowerHalfColor,
                                           AlphaKind alphaKind) {
}