package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;

import java.util.List;
import java.util.Objects;

/**
 * 不可变的着色器源码、采样器 uniform 名称清单与片元输出绑定清单。
 */
@ExperimentalFlareApi
public record ShaderSource(
        String name,
        String vertexSource,
        String fragmentSource,
        List<String> textureSamplerUniforms,
        List<String> fragDataOutputs
) {
    public ShaderSource(final String name,
                        final String vertexSource,
                        final String fragmentSource,
                        final List<String> textureSamplerUniforms) {
        this(name, vertexSource, fragmentSource, textureSamplerUniforms, List.of());
    }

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
        if (fragDataOutputs == null) {
            fragDataOutputs = List.of();
        } else {
            for (String output : fragDataOutputs) {
                if (output == null || output.isBlank()) {
                    throw new IllegalArgumentException("fragDataOutputs 不能包含空名称");
                }
            }
            fragDataOutputs = List.copyOf(fragDataOutputs);
        }
    }

    /** 构造未显式指定采样器 uniform 列表与片元输出绑定的着色器源码。 */
    public static ShaderSource of(final String name, final String vertexSource, final String fragmentSource) {
        return new ShaderSource(name, vertexSource, fragmentSource, List.of(), List.of());
    }
}
