package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * 不可变的着色器源码、采样器 uniform 名称清单、片元输出绑定清单，以及可选的 GL 2.1（GLSL 1.20）兼容源码。
 */
@ExperimentalFlareApi
public record ShaderSource(
        String name,
        String vertexSource,
        String fragmentSource,
        List<String> textureSamplerUniforms,
        List<String> fragDataOutputs,
        @Nullable String fallbackVertexSource,
        @Nullable String fallbackFragmentSource,
        List<String> attributeBindings
) {

    public ShaderSource(final String name,
                        final String vertexSource,
                        final String fragmentSource,
                        final List<String> textureSamplerUniforms) {
        this(name, vertexSource, fragmentSource, textureSamplerUniforms, List.of(), null, null, List.of());
    }

    public ShaderSource(final String name,
                        final String vertexSource,
                        final String fragmentSource,
                        final List<String> textureSamplerUniforms,
                        final List<String> fragDataOutputs) {
        this(name, vertexSource, fragmentSource, textureSamplerUniforms, fragDataOutputs, null, null, List.of());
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
        if ((fallbackVertexSource == null) != (fallbackFragmentSource == null)) {
            throw new IllegalArgumentException("fallbackVertexSource 与 fallbackFragmentSource 必须同时提供或同时为空");
        }
        if (fallbackVertexSource != null && fallbackFragmentSource != null
                && (fallbackVertexSource.isBlank() || fallbackFragmentSource.isBlank())) {
            throw new IllegalArgumentException("GL 2.1 兼容着色器源码不能为空白");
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
        if (attributeBindings == null) {
            attributeBindings = List.of();
        } else {
            for (String binding : attributeBindings) {
                if (binding == null || binding.isBlank()) {
                    throw new IllegalArgumentException("attributeBindings 不能包含空名称");
                }
            }
            attributeBindings = List.copyOf(attributeBindings);
        }
    }

    /**
     * 返回是否提供了用于 Tier 2B（GL 2.0/2.1 无 VAO 路径）的兼容着色器源码。
     */
    public boolean hasGl21Fallback() {
        return fallbackVertexSource != null && fallbackFragmentSource != null;
    }

    /**
     * 为当前着色器附加 GL 2.1（GLSL 1.20）兼容变体及按 location 下标排列的属性名绑定表。
     */
    public ShaderSource withGl21Fallback(final String gl21VertexSource,
                                         final String gl21FragmentSource,
                                         final List<String> attribNames) {
        return new ShaderSource(
                name,
                vertexSource,
                fragmentSource,
                textureSamplerUniforms,
                fragDataOutputs,
                gl21VertexSource,
                gl21FragmentSource,
                attribNames
        );
    }

    /**
     * 构造未显式指定采样器 uniform 列表与片元输出绑定的着色器源码。
     */
    public static ShaderSource of(final String name, final String vertexSource, final String fragmentSource) {
        return new ShaderSource(name, vertexSource, fragmentSource, List.of(), List.of(), null, null, List.of());
    }

}
