package github.kasuminova.ssoptimizer.common.loading.texture.compress;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TextureDimensionSupportTest {
    @AfterEach
    void tearDown() {
        TextureDimensionSupport.resetCachedSupport();
    }

    @Test
    void defaultsToPowerOfTwoWithoutContext() {
        assertFalse(TextureDimensionSupport.useNpotTextures());
        assertEquals(0, TextureDimensionSupport.textureDimension(0));
        assertEquals(2, TextureDimensionSupport.textureDimension(1));
        assertEquals(1024, TextureDimensionSupport.textureDimension(513));
    }
}