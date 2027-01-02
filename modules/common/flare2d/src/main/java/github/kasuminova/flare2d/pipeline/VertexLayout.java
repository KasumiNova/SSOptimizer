package github.kasuminova.flare2d.pipeline;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.backend.GlBackend;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 不可变的交错顶点或实例缓冲布局描述。
 *
 * <p>构建时保证全部属性具有唯一 {@code location} 且属性区间完整位于 {@code [0, strideBytes]} 之内。
 */
@ExperimentalFlareApi
public final class VertexLayout {

    /**
     * 无顶点属性的空布局，用于全屏三角形等程序化生成顶点的管线。
     */
    public static final VertexLayout EMPTY = new VertexLayout();

    private final int strideBytes;

    private final List<VertexAttribute> attributes;

    private VertexLayout() {
        this.strideBytes = 0;
        this.attributes = List.of();
    }

    private VertexLayout(final int strideBytes, final List<VertexAttribute> attributes) {
        if (strideBytes <= 0) {
            throw new IllegalArgumentException("strideBytes 必须大于 0: " + strideBytes);
        }
        Objects.requireNonNull(attributes, "attributes");
        if (attributes.isEmpty()) {
            throw new IllegalArgumentException("VertexLayout 至少需要一个顶点属性");
        }
        final Set<Integer> seenLocations = new HashSet<>(attributes.size() * 2);
        for (VertexAttribute attribute : attributes) {
            Objects.requireNonNull(attribute, "attribute");
            if (!seenLocations.add(attribute.location())) {
                throw new IllegalArgumentException("存在重复的顶点属性 location: " + attribute.location());
            }
            final long endOffset = (long) attribute.byteOffset() + attribute.byteSize();
            if (endOffset > strideBytes) {
                throw new IllegalArgumentException(
                        "顶点属性越界: location=" + attribute.location()
                                + ", offset=" + attribute.byteOffset()
                                + ", size=" + attribute.byteSize()
                                + ", strideBytes=" + strideBytes
                );
            }
        }
        this.strideBytes = strideBytes;
        this.attributes = List.copyOf(attributes);
    }

    /**
     * 返回每条记录的字节步长。
     */
    public int strideBytes() {
        return strideBytes;
    }

    /**
     * 返回不可变的顶点属性列表。
     */
    public List<VertexAttribute> attributes() {
        return attributes;
    }

    /**
     * 返回该布局是否不包含任何顶点属性。
     */
    public boolean isEmpty() {
        return attributes.isEmpty();
    }

    /**
     * 在渲染线程将本布局的全部属性指针与实例化除数绑定到指定 VAO 与 VBO（起始偏移为 0）。
     */
    public void applyToVao(final GlBackend backend, final int vao, final int vbo) {
        applyToVao(backend, vao, vbo, 0L);
    }

    /**
     * 在渲染线程将本布局的全部属性指针与实例化除数绑定到指定 VAO 与 VBO，并在所有属性偏移上叠加 {@code baseByteOffset}。
     */
    public void applyToVao(final GlBackend backend, final int vao, final int vbo, final long baseByteOffset) {
        Objects.requireNonNull(backend, "backend");
        if (baseByteOffset < 0L) {
            throw new IllegalArgumentException("baseByteOffset 不能为负数: " + baseByteOffset);
        }
        backend.bindVertexArray(vao);
        if (attributes.isEmpty()) {
            return;
        }
        backend.bindBuffer(GL15.GL_ARRAY_BUFFER, vbo);
        for (int i = 0; i < attributes.size(); i++) {
            final VertexAttribute attr = attributes.get(i);
            backend.enableVertexAttribArray(attr.location());
            if (attr.integerAttribute()) {
                backend.vertexAttribIPointer(
                        attr.location(),
                        attr.components(),
                        attr.glType(),
                        strideBytes,
                        baseByteOffset + attr.byteOffset()
                );
            } else {
                backend.vertexAttribPointer(
                        attr.location(),
                        attr.components(),
                        attr.glType(),
                        attr.normalized(),
                        strideBytes,
                        baseByteOffset + attr.byteOffset()
                );
            }
            backend.vertexAttribDivisor(attr.location(), attr.divisor());
        }
    }

    /**
     * 创建指定步长的布局构建器。
     */
    public static Builder builder(final int strideBytes) {
        return new Builder(strideBytes);
    }

    @Override
    public boolean equals(final Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof VertexLayout other)) {
            return false;
        }
        return strideBytes == other.strideBytes && attributes.equals(other.attributes);
    }

    @Override
    public int hashCode() {
        return Objects.hash(strideBytes, attributes);
    }

    @Override
    public String toString() {
        return "VertexLayout[strideBytes=" + strideBytes + ", attributes=" + attributes + "]";
    }

    /**
     * {@link VertexLayout} 的链式构建器。
     */
    @ExperimentalFlareApi
    public static final class Builder {

        private final int strideBytes;

        private final List<VertexAttribute> attributes = new ArrayList<>();

        private Builder(final int strideBytes) {
            if (strideBytes <= 0) {
                throw new IllegalArgumentException("strideBytes 必须大于 0: " + strideBytes);
            }
            this.strideBytes = strideBytes;
        }

        public Builder attribute(final VertexAttribute attribute) {
            attributes.add(Objects.requireNonNull(attribute, "attribute"));
            return this;
        }

        public Builder attribute(final int location,
                                 final int components,
                                 final int glType,
                                 final boolean normalized,
                                 final int byteOffset,
                                 final int divisor) {
            attributes.add(new VertexAttribute(location, components, glType, normalized, byteOffset, divisor, false));
            return this;
        }

        public Builder attribute(final int location,
                                 final int components,
                                 final VertexFormat format,
                                 final boolean normalized,
                                 final int byteOffset,
                                 final int divisor) {
            Objects.requireNonNull(format, "format");
            return attribute(location, components, format.glType(), normalized, byteOffset, divisor);
        }

        public Builder ubyteNormalizedAttribute(final int location,
                                                final int components,
                                                final int byteOffset,
                                                final int divisor) {
            return attribute(location, components, VertexFormat.UNSIGNED_BYTE, true, byteOffset, divisor);
        }

        public Builder floatAttribute(final int location,
                                      final int components,
                                      final int byteOffset,
                                      final int divisor) {
            return attribute(location, components, GL11.GL_FLOAT, false, byteOffset, divisor);
        }

        public Builder integerAttribute(final int location,
                                        final int components,
                                        final int glType,
                                        final int byteOffset,
                                        final int divisor) {
            attributes.add(new VertexAttribute(location, components, glType, false, byteOffset, divisor, true));
            return this;
        }

        public Builder uintAttribute(final int location,
                                     final int components,
                                     final int byteOffset,
                                     final int divisor) {
            return integerAttribute(location, components, GL11.GL_UNSIGNED_INT, byteOffset, divisor);
        }

        public VertexLayout build() {
            return new VertexLayout(strideBytes, attributes);
        }

    }

}
