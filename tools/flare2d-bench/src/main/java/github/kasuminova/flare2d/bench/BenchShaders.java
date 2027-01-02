package github.kasuminova.flare2d.bench;

import github.kasuminova.flare2d.host.FlareGlHost;
import github.kasuminova.flare2d.pipeline.PrimitiveTopology;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.Standard2DProfile;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferLease;
import github.kasuminova.ssoptimizer.util.buffer.DirectBufferPool;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.nio.ByteBuffer;

/**
 * 与 {@code Standard2DPipelines} 等价的基准管线、着色器与测试纹理池工厂。
 */
public final class BenchShaders {

    public static final int STRIDE_20B       = 20;
    public static final int STRIDE_24B       = 24;
    public static final int STRIDE_SOLID_12B = 12;

    public static final VertexLayout LAYOUT_20B = VertexLayout.builder(STRIDE_20B)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .ubyteNormalizedAttribute(2, 4, 16, 0)
            .build();

    public static final VertexLayout LAYOUT_24B = VertexLayout.builder(STRIDE_24B)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .ubyteNormalizedAttribute(2, 4, 16, 0)
            .floatAttribute(3, 1, 20, 0)
            .build();

    public static final VertexLayout LAYOUT_SOLID_12B = VertexLayout.builder(STRIDE_SOLID_12B)
            .floatAttribute(0, 2, 0, 0)
            .ubyteNormalizedAttribute(1, 4, 8, 0)
            .build();

    private static final String SINGLE_VS = """
            #version 330 compatibility
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            layout(location = 2) in vec4 aColor;
            out vec2 vUv;
            out vec4 vColor;
            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * vec4(aPos, 0.0, 1.0);
                vUv = aUv;
                vColor = aColor;
            }
            """;

    private static final String SINGLE_FS = """
            #version 330 compatibility
            uniform sampler2D uTex;
            in vec2 vUv;
            in vec4 vColor;
            out vec4 fragColor;
            void main() {
                fragColor = texture(uTex, vUv) * vColor;
            }
            """;

    private static final String MULTI_VS = """
            #version 330 compatibility
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            layout(location = 2) in vec4 aColor;
            layout(location = 3) in float aTexSlot;
            out vec2 vUv;
            out vec4 vColor;
            flat out int vTexSlot;
            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * vec4(aPos, 0.0, 1.0);
                vUv = aUv;
                vColor = aColor;
                vTexSlot = int(aTexSlot + 0.5);
            }
            """;

    private static final String SOLID_VS = """
            #version 330 compatibility
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec4 aColor;
            out vec4 vColor;
            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * vec4(aPos, 0.0, 1.0);
                vColor = aColor;
            }
            """;

    private static final String SOLID_FS = """
            #version 330 compatibility
            in vec4 vColor;
            out vec4 fragColor;
            void main() {
                fragColor = vColor;
            }
            """;

    private BenchShaders() {
    }

    public static RenderPipeline registerSingleTextured(final FlareGlHost host, final String name) {
        return host.registerPipeline(RenderPipelineDescriptor.builder(name)
                .shader(ShaderSource.of(name, SINGLE_VS, SINGLE_FS))
                .vertexLayout(LAYOUT_20B)
                .primitiveTopology(PrimitiveTopology.TRIANGLES)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .standard2dProfile(Standard2DProfile.TEXTURED_COLOR)
                .textureSlotCount(1)
                .build());
    }

    public static RenderPipeline registerMultiTextured(final FlareGlHost host, final String name, final int slots) {
        return host.registerPipeline(RenderPipelineDescriptor.builder(name)
                .shader(ShaderSource.of(name, MULTI_VS, buildMultiFs(slots)))
                .vertexLayout(LAYOUT_24B)
                .primitiveTopology(PrimitiveTopology.TRIANGLES)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .standard2dProfile(Standard2DProfile.TEXTURED_COLOR)
                .textureSlotCount(slots)
                .texSlotAttributeByteOffset(20)
                .build());
    }

    public static RenderPipeline registerSolid(final FlareGlHost host, final String name) {
        return host.registerPipeline(RenderPipelineDescriptor.builder(name)
                .shader(ShaderSource.of(name, SOLID_VS, SOLID_FS))
                .vertexLayout(LAYOUT_SOLID_12B)
                .primitiveTopology(PrimitiveTopology.TRIANGLES)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .standard2dProfile(Standard2DProfile.SOLID_COLOR)
                .textureSlotCount(0)
                .build());
    }

    private static String buildMultiFs(final int slots) {
        if (slots != 4 && slots != 8 && slots != 16) {
            throw new IllegalArgumentException("仅支持 4、8、16 槽位着色器: " + slots);
        }
        final StringBuilder sb = new StringBuilder(512);
        sb.append("#version 330 compatibility\n");
        sb.append("uniform sampler2D uTextures[").append(slots).append("];\n");
        sb.append("in vec2 vUv;\nin vec4 vColor;\nflat in int vTexSlot;\nout vec4 fragColor;\n");
        sb.append("vec4 sampleTex(int slot, vec2 uv) {\n");
        appendBinaryTree(sb, 0, slots - 1, "    ");
        sb.append("}\nvoid main() {\n    fragColor = sampleTex(vTexSlot, vUv) * vColor;\n}\n");
        return sb.toString();
    }

    private static void appendBinaryTree(final StringBuilder sb, final int lo, final int hi, final String indent) {
        if (lo == hi) {
            sb.append(indent).append("return texture(uTextures[").append(lo).append("], uv);\n");
            return;
        }
        if (hi - lo == 1) {
            sb.append(indent)
                    .append("return slot == ").append(lo)
                    .append(" ? texture(uTextures[").append(lo).append("], uv)")
                    .append(" : texture(uTextures[").append(hi).append("], uv);\n");
            return;
        }
        final int mid = (lo + hi + 1) >>> 1;
        sb.append(indent).append("if (slot < ").append(mid).append(") {\n");
        appendBinaryTree(sb, lo, mid - 1, indent + "    ");
        sb.append(indent).append("}\n");
        appendBinaryTree(sb, mid, hi, indent);
    }

    public static int packAbgr(final int r, final int g, final int b, final int a) {
        return (r & 0xFF) | ((g & 0xFF) << 8) | ((b & 0xFF) << 16) | ((a & 0xFF) << 24);
    }

    public static int expectedTextureRgba(final int index) {
        final int r = 32 + ((index * 53) % 200);
        final int g = 40 + ((index * 97) % 195);
        final int b = 48 + ((index * 131) % 190);
        return (r << 24) | (g << 16) | (b << 8) | 0xFF;
    }

    /**
     * 创建带有唯一可识别纯色值的 2D 纹理池，兼顾真实纹理采样开销与逐槽像素校验。
     */
    public static int[] createTexturePool(final int count, final int texSize) {
        final int[] ids = new int[count];
        final int bytes = texSize * texSize * 4;
        try (DirectBufferLease lease = DirectBufferPool.global().borrow(bytes)) {
            final ByteBuffer pixels = lease.buffer();
            for (int i = 0; i < count; i++) {
                final int rgba = expectedTextureRgba(i);
                final byte r = (byte) ((rgba >>> 24) & 0xFF);
                final byte g = (byte) ((rgba >>> 16) & 0xFF);
                final byte b = (byte) ((rgba >>> 8) & 0xFF);
                final byte a = (byte) (rgba & 0xFF);
                pixels.clear();
                for (int p = 0; p < texSize * texSize; p++) {
                    pixels.put(r).put(g).put(b).put(a);
                }
                pixels.flip();

                final int tex = GL11.glGenTextures();
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, tex);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
                GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
                GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, texSize, texSize, 0,
                        GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
                ids[i] = tex;
            }
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        }
        return ids;
    }

    public static void deleteTextures(final int[] textureIds) {
        for (final int id : textureIds) {
            if (id != 0) {
                GL11.glDeleteTextures(id);
            }
        }
    }

}
