package github.kasuminova.flare2d.texture;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.lwjgl.opengl.GL11;

/**
 * Flare2D 托管的 2D 纹理句柄，生命周期与当前 OpenGL 上下文纪元绑定。
 */
@ExperimentalFlareApi
public interface Texture2D extends AutoCloseable {

    /**
     * 2D 纹理目标常量（对应 {@code GL_TEXTURE_2D}），供与外部引擎纹理包装互通时避免引用 LWJGL 常量。
     */
    int TARGET_2D = GL11.GL_TEXTURE_2D;

    Texture2DDescriptor descriptor();

    int textureId();

    int width();

    int height();

    boolean isReady();

    int preparedContextEpoch();

    /**
     * 上下文重建后作废已失效的纹理 ID。
     */
    void onContextRecreated();

    @Override
    void close();

}
