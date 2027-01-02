package github.kasuminova.flare2d.texture;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.backend.GlBackend;
import github.kasuminova.flare2d.backend.GlCapabilitiesProfile;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL21;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;

/**
 * 渲染线程专用的 2D 纹理上传与原地压缩升级工具，集中封装像素解包状态保护与 GL 错误检查。
 */
@ExperimentalFlareApi
public final class TextureUploads {

    private static final int MAX_STALE_ERROR_DRAIN = 16;

    private TextureUploads() {
    }

    public static final class TextureUploadException extends RuntimeException {

        private final int glError;

        public TextureUploadException(final String stage, final int width, final int height, final int glError) {
            super("[Flare2D] 2D 纹理上传失败: stage=" + stage + ", size=" + width + "x" + height
                    + ", glError=0x" + Integer.toHexString(glError));
            this.glError = glError;
        }

        public int glError() {
            return glError;
        }

    }

    /**
     * 在渲染线程创建并分配一张 2D 纹理（{@code pixels} 为 {@code null} 时分配空存储）。
     */
    public static int upload2d(final GlBackend backend,
                               final GlCapabilitiesProfile caps,
                               final Texture2DDescriptor desc,
                               final @Nullable ByteBuffer pixels) {
        Objects.requireNonNull(backend, "backend");
        Objects.requireNonNull(caps, "caps");
        Objects.requireNonNull(desc, "desc");

        final int prevTex = backend.getInteger(GL11.GL_TEXTURE_BINDING_2D);
        final int prevAlign = backend.getInteger(GL11.GL_UNPACK_ALIGNMENT);
        final int prevRowLen = backend.getInteger(GL11.GL_UNPACK_ROW_LENGTH);
        final int prevSkipRows = backend.getInteger(GL11.GL_UNPACK_SKIP_ROWS);
        final int prevSkipPixels = backend.getInteger(GL11.GL_UNPACK_SKIP_PIXELS);
        final int prevPbo = caps.pixelBufferObject()
                ? backend.getInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING)
                : 0;

        drainStaleErrors(backend);
        final int texture = backend.createTexture();
        if (texture == 0) {
            throw new TextureUploadException("createTexture", desc.width(), desc.height(), backend.getError());
        }
        try {
            if (prevPbo != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            }
            backend.bindTexture2d(texture);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, desc.minFilter().glFilter());
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, desc.magFilter().glFilter());
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, desc.wrapS().glWrap());
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, desc.wrapT().glWrap());

            final boolean wantMipmap = desc.generateMipmap() && pixels != null;
            final boolean explicitMipmap = wantMipmap && caps.framebufferObject();
            if (wantMipmap && !explicitMipmap) {
                backend.texParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_TRUE);
            }
            backend.pixelStorei(GL11.GL_UNPACK_ALIGNMENT, 1);
            backend.pixelStorei(GL11.GL_UNPACK_ROW_LENGTH, 0);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_ROWS, 0);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, 0);

            final PixelFormat fmt = desc.format();
            if (pixels == null) {
                backend.texImage2dNull(GL11.GL_TEXTURE_2D, 0, fmt.glInternalFormat(),
                        desc.width(), desc.height(), fmt.glFormat(), fmt.glType());
            } else {
                backend.texImage2d(GL11.GL_TEXTURE_2D, 0, fmt.glInternalFormat(),
                        desc.width(), desc.height(), fmt.glFormat(), fmt.glType(), pixels);
            }
            final int uploadError = backend.getError();
            if (uploadError != GL11.GL_NO_ERROR) {
                throw new TextureUploadException("texImage2d", desc.width(), desc.height(), uploadError);
            }
            if (explicitMipmap) {
                backend.generateMipmap(GL11.GL_TEXTURE_2D);
                final int mipError = backend.getError();
                if (mipError != GL11.GL_NO_ERROR) {
                    throw new TextureUploadException("generateMipmap", desc.width(), desc.height(), mipError);
                }
            }
            return texture;
        } catch (RuntimeException | Error failure) {
            backend.deleteTexture(texture);
            throw failure;
        } finally {
            backend.pixelStorei(GL11.GL_UNPACK_ALIGNMENT, prevAlign);
            backend.pixelStorei(GL11.GL_UNPACK_ROW_LENGTH, prevRowLen);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_ROWS, prevSkipRows);
            backend.pixelStorei(GL11.GL_UNPACK_SKIP_PIXELS, prevSkipPixels);
            if (prevPbo != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, prevPbo);
            }
            backend.bindTexture2d(prevTex);
        }
    }

    /**
     * 在渲染线程创建并上传多级压缩 2D 纹理。
     */
    public static int uploadCompressed2d(final GlBackend backend,
                                         final GlCapabilitiesProfile caps,
                                         final Texture2DDescriptor desc,
                                         final int glInternalFormat,
                                         final List<CompressedMipLevel> levels) {
        Objects.requireNonNull(backend, "backend");
        Objects.requireNonNull(caps, "caps");
        Objects.requireNonNull(desc, "desc");
        Objects.requireNonNull(levels, "levels");
        if (levels.isEmpty()) {
            throw new IllegalArgumentException("压缩纹理至少需要 1 个 mip 层级");
        }

        final int prevTex = backend.getInteger(GL11.GL_TEXTURE_BINDING_2D);
        final int prevPbo = caps.pixelBufferObject()
                ? backend.getInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING)
                : 0;

        drainStaleErrors(backend);
        final int texture = backend.createTexture();
        if (texture == 0) {
            throw new TextureUploadException("createTexture(compressed)", desc.width(), desc.height(), backend.getError());
        }
        try {
            if (prevPbo != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            }
            backend.bindTexture2d(texture);
            final boolean hasMipChain = levels.size() > 1;
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                    hasMipChain ? desc.minFilter().glFilter() : TextureFilter.LINEAR.glFilter());
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, desc.magFilter().glFilter());
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, desc.wrapS().glWrap());
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, desc.wrapT().glWrap());
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_FALSE);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, levels.size() - 1);

            for (int level = 0; level < levels.size(); level++) {
                final CompressedMipLevel mip = levels.get(level);
                backend.compressedTexImage2d(GL11.GL_TEXTURE_2D, level, glInternalFormat,
                        mip.width(), mip.height(), mip.data());
                final int err = backend.getError();
                if (err != GL11.GL_NO_ERROR) {
                    throw new TextureUploadException("compressedTexImage2d(level=" + level + ")",
                            mip.width(), mip.height(), err);
                }
            }
            return texture;
        } catch (RuntimeException | Error failure) {
            backend.deleteTexture(texture);
            throw failure;
        } finally {
            if (prevPbo != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, prevPbo);
            }
            backend.bindTexture2d(prevTex);
        }
    }

    /**
     * 在渲染线程原地将既有 2D 纹理替换为压缩 mip 链。
     * 返回 {@code 0} 表示成功，否则返回对应的 OpenGL 错误码（纹理不存在时返回 {@code -1}）。
     */
    public static int replaceCompressedInPlace(final GlBackend backend,
                                               final GlCapabilitiesProfile caps,
                                               final int textureId,
                                               final TextureFilter minFilter,
                                               final TextureFilter magFilter,
                                               final TextureWrap wrapS,
                                               final TextureWrap wrapT,
                                               final int glInternalFormat,
                                               final List<CompressedMipLevel> levels) {
        Objects.requireNonNull(backend, "backend");
        Objects.requireNonNull(caps, "caps");
        Objects.requireNonNull(levels, "levels");
        if (textureId <= 0 || levels.isEmpty() || !backend.isTexture(textureId)) {
            return -1;
        }

        final int prevTex = backend.getInteger(GL11.GL_TEXTURE_BINDING_2D);
        final int prevPbo = caps.pixelBufferObject()
                ? backend.getInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING)
                : 0;

        drainStaleErrors(backend);
        try {
            if (prevPbo != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            }
            backend.bindTexture2d(textureId);
            // 先验证 level 0 压缩上传成功，再改动纹理过滤与 mip 参数，避免失败时污染原有未压缩纹理。
            final CompressedMipLevel base = levels.get(0);
            backend.compressedTexImage2d(GL11.GL_TEXTURE_2D, 0, glInternalFormat,
                    base.width(), base.height(), base.data());
            final int baseErr = backend.getError();
            if (baseErr != GL11.GL_NO_ERROR) {
                return baseErr;
            }
            int maxUploadedLevel = 0;
            for (int level = 1; level < levels.size(); level++) {
                final CompressedMipLevel mip = levels.get(level);
                backend.compressedTexImage2d(GL11.GL_TEXTURE_2D, level, glInternalFormat,
                        mip.width(), mip.height(), mip.data());
                final int err = backend.getError();
                if (err != GL11.GL_NO_ERROR) {
                    applyCompressedParameters(backend, caps, minFilter, magFilter, wrapS, wrapT, maxUploadedLevel);
                    return err;
                }
                maxUploadedLevel = level;
            }
            applyCompressedParameters(backend, caps, minFilter, magFilter, wrapS, wrapT, maxUploadedLevel);
            return GL11.GL_NO_ERROR;
        } finally {
            if (prevPbo != 0) {
                backend.bindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, prevPbo);
            }
            backend.bindTexture2d(prevTex);
        }
    }

    private static void applyCompressedParameters(final GlBackend backend,
                                                  final GlCapabilitiesProfile caps,
                                                  final TextureFilter minFilter,
                                                  final TextureFilter magFilter,
                                                  final TextureWrap wrapS,
                                                  final TextureWrap wrapT,
                                                  final int maxUploadedLevel) {
        backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER,
                maxUploadedLevel > 0 ? minFilter.glFilter() : TextureFilter.LINEAR.glFilter());
        backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, magFilter.glFilter());
        backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, wrapS.glWrap());
        backend.texParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, wrapT.glWrap());
        if (caps.gl14()) {
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL14.GL_GENERATE_MIPMAP, GL11.GL_FALSE);
        }
        if (caps.gl12()) {
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_BASE_LEVEL, 0);
            backend.texParameteri(GL11.GL_TEXTURE_2D, GL12.GL_TEXTURE_MAX_LEVEL, maxUploadedLevel);
        }
    }

    private static void drainStaleErrors(final GlBackend backend) {
        for (int i = 0; i < MAX_STALE_ERROR_DRAIN; i++) {
            if (backend.getError() == GL11.GL_NO_ERROR) {
                return;
            }
        }
    }

}
