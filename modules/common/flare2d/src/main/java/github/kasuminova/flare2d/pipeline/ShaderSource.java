package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;

import java.util.List;
import java.util.Objects;

/**
 * 不可变的着色器源码与采样器 uniform 名称清单。
 */
@ExperimentalFlareApi
public record ShaderSource(
        String name,
        String vertexSource,
        String fragmentSource,
        List<String> textureSamplerUniforms
) {
    public ShaderSource {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(vertexSource, "vertexSource");
        Objects.requireNonNull(fragmentSource, "fragmentSource");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name 不能为空白");
        }
        if (vertexSource.isBlank()) {
            throw new IllegalArgumentException("vertexSource 不能为空白");
        }
        if (fragmentSource.isBlank()) {
            throw new IllegalArgumentException("fragmentSource 不能为空白");
        }
        if (textureSamplerUniforms == null) {
            textureSamplerUniforms = List.of();
        } else {
            for (String uniform : textureSamplerUniforms) {
                if (uniform == null || uniform.isBlank()) {
                    throw new IllegalArgumentException("textureSamplerUniforms 不能包含空名称");
                }
            }
            textureSamplerUniforms = List.copyOf(textureSamplerUniforms);
        }
    }

    /** 构造未显式指定采样器 uniform 列表的着色器源码（管线将按 {@code uTextures[0..N-1]} 自动绑定）。 */
    public static ShaderSource of(final String name, final String vertexSource, final String fragmentSource) {
        return new ShaderSource(name, vertexSource, fragmentSource, List.of());
    }
}
