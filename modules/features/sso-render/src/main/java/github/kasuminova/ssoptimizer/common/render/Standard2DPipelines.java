package github.kasuminova.ssoptimizer.common.render;

import github.kasuminova.flare2d.FlareDevice;
import github.kasuminova.flare2d.bridge.opengl.state.BridgeSupport;
import github.kasuminova.flare2d.command.CommandSegment;
import github.kasuminova.flare2d.parallel.CommandEncoderPool;
import github.kasuminova.flare2d.pipeline.PrimitiveTopology;
import github.kasuminova.flare2d.pipeline.RenderPipeline;
import github.kasuminova.flare2d.pipeline.RenderPipelineDescriptor;
import github.kasuminova.flare2d.pipeline.ShaderSource;
import github.kasuminova.flare2d.pipeline.Standard2DProfile;
import github.kasuminova.flare2d.pipeline.VertexLayout;
import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendEquation;
import github.kasuminova.flare2d.state.BlendFactor;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.ColorMask;
import github.kasuminova.flare2d.state.CompareFunc;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.flare2d.state.StencilOp;
import github.kasuminova.flare2d.state.StencilState;
import github.kasuminova.ssoptimizer.util.buffer.LittleEndianBytes;
import org.jspecify.annotations.Nullable;

/**
 * {@code sso-render} 共享的标准 2D Flare2D 管线注册表与编码器池。
 * 所有管线均声明了 {@link Standard2DProfile}，在 OpenGL 3.3+ 走 Tier 1 现代着色器，
 * 在 Windows Intel 核显兼容保护或 OpenGL 1.5~3.2 环境下由 Flare2D 自动切入 Tier 2A VBO/EBO 兼容加速。
 */
public final class Standard2DPipelines {

    public static final int MULTI_TEX_SLOTS = 4;

    public static final int POS_UV_COLOR_VERTEX_BYTES      = 20;
    public static final int POS_UV_COLOR_SLOT_VERTEX_BYTES = 24;
    public static final int POS_COLOR_VERTEX_BYTES         = 12;

    public static final VertexLayout POS_UV_COLOR_LAYOUT = VertexLayout.builder(POS_UV_COLOR_VERTEX_BYTES)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .ubyteNormalizedAttribute(2, 4, 16, 0)
            .build();

    public static final VertexLayout POS_UV_COLOR_SLOT_LAYOUT = VertexLayout.builder(POS_UV_COLOR_SLOT_VERTEX_BYTES)
            .floatAttribute(0, 2, 0, 0)
            .floatAttribute(1, 2, 8, 0)
            .ubyteNormalizedAttribute(2, 4, 16, 0)
            .floatAttribute(3, 1, 20, 0)
            .build();

    public static final VertexLayout POS_COLOR_LAYOUT = VertexLayout.builder(POS_COLOR_VERTEX_BYTES)
            .floatAttribute(0, 2, 0, 0)
            .ubyteNormalizedAttribute(1, 4, 8, 0)
            .build();

    private static final String TEXTURED_WORLD_VS = """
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

    private static final String TEXTURED_MVP_VS = """
            #version 330 compatibility
            uniform mat4 uMvp;
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            layout(location = 2) in vec4 aColor;

            out vec2 vUv;
            out vec4 vColor;

            void main() {
                gl_Position = uMvp * vec4(aPos, 0.0, 1.0);
                vUv = aUv;
                vColor = aColor;
            }
            """;

    private static final String TEXTURED_FS = """
            #version 330 compatibility
            uniform sampler2D uTex;

            in vec2 vUv;
            in vec4 vColor;

            out vec4 fragColor;

            void main() {
                fragColor = texture(uTex, vUv) * vColor;
            }
            """;

    private static final String TEXTURED_ALPHA_DISCARD_FS = """
            #version 330 compatibility
            uniform sampler2D uTex;

            in vec2 vUv;
            in vec4 vColor;

            out vec4 fragColor;

            void main() {
                vec4 c = texture(uTex, vUv) * vColor;
                if (c.a == 0.0) {
                    discard;
                }
                fragColor = c;
            }
            """;

    private static final String SOLID_WORLD_VS = """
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

    private static final String TEXTURED_WORLD_MULTI_VS = """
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

    private static final String TEXTURED_WORLD_MULTI_PREMULT_VS = """
            #version 330 compatibility
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            layout(location = 2) in vec4 aColor;
            layout(location = 3) in float aTexSlot;

            out vec2 vUv;
            out vec4 vColor;
            flat out int vTexSlot;
            flat out int vBlendMode;

            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * vec4(aPos, 0.0, 1.0);
                vUv = aUv;
                vColor = aColor;
                int raw = int(aTexSlot + 0.5);
                vTexSlot = raw & 15;
                vBlendMode = raw >> 4;
            }
            """;

    private static final String TEXTURED_MULTI_SAMPLE_FN = """
            vec4 sampleTex(int slot, vec2 uv) {
                if (slot < 2) {
                    return slot == 0 ? texture(uTextures[0], uv) : texture(uTextures[1], uv);
                }
                return slot == 2 ? texture(uTextures[2], uv) : texture(uTextures[3], uv);
            }
            """;

    private static final String TEXTURED_MULTI_FS = """
            #version 330 compatibility
            uniform sampler2D uTextures[4];

            in vec2 vUv;
            in vec4 vColor;
            flat in int vTexSlot;

            out vec4 fragColor;

            """ + TEXTURED_MULTI_SAMPLE_FN + """
            void main() {
                fragColor = sampleTex(vTexSlot, vUv) * vColor;
            }
            """;

    private static final String TEXTURED_MULTI_PREMULT_FS = """
            #version 330 compatibility
            uniform sampler2D uTextures[4];

            in vec2 vUv;
            in vec4 vColor;
            flat in int vTexSlot;
            flat in int vBlendMode;

            out vec4 fragColor;

            """ + TEXTURED_MULTI_SAMPLE_FN + """
            void main() {
                vec4 c = sampleTex(vTexSlot, vUv) * vColor;
                if (vBlendMode == 0) {
                    fragColor = vec4(c.rgb * c.a, c.a);
                } else if (vBlendMode == 1) {
                    fragColor = vec4(c.rgb * c.a, 0.0);
                } else {
                    fragColor = c;
                }
            }
            """;

    private static final String TEXTURED_MULTI_ALPHA_DISCARD_FS = """
            #version 330 compatibility
            uniform sampler2D uTextures[4];

            in vec2 vUv;
            in vec4 vColor;
            flat in int vTexSlot;

            out vec4 fragColor;

            """ + TEXTURED_MULTI_SAMPLE_FN + """
            void main() {
                vec4 c = sampleTex(vTexSlot, vUv) * vColor;
                if (c.a == 0.0) {
                    discard;
                }
                fragColor = c;
            }
            """;

    private static final ShaderSource TEXTURED_WORLD_SHADER       = ShaderSource.of("sso-std2d-textured-world", TEXTURED_WORLD_VS,
            TEXTURED_FS);
    private static final ShaderSource TEXTURED_MVP_SHADER         = ShaderSource.of("sso-std2d-textured-mvp", TEXTURED_MVP_VS,
            TEXTURED_FS);
    private static final ShaderSource SOLID_WORLD_SHADER          = ShaderSource.of("sso-std2d-solid-world", SOLID_WORLD_VS, SOLID_FS);
    private static final ShaderSource TEXTURED_WORLD_MULTI_SHADER = ShaderSource.of("sso-std2d-textured-world-multi",
            TEXTURED_WORLD_MULTI_VS, TEXTURED_MULTI_FS);

    private static final ShaderSource TEXTURED_WORLD_ALPHA_DISCARD_SHADER       = ShaderSource.of("sso-std2d-textured-world-alpha-discard",
            TEXTURED_WORLD_VS, TEXTURED_ALPHA_DISCARD_FS);
    private static final ShaderSource TEXTURED_WORLD_MULTI_PREMULT_SHADER       = ShaderSource.of("sso-std2d-textured-world-multi-premult",
            TEXTURED_WORLD_MULTI_PREMULT_VS, TEXTURED_MULTI_PREMULT_FS);
    private static final ShaderSource TEXTURED_WORLD_MULTI_ALPHA_DISCARD_SHADER = ShaderSource.of("sso-std2d-textured-world-multi-alpha-discard",
            TEXTURED_WORLD_MULTI_VS, TEXTURED_MULTI_ALPHA_DISCARD_FS);

    private static final CommandEncoderPool ENCODER_POOL       = new CommandEncoderPool(2048, 64, 8_192, 2 * 1024 * 1024, 128L * 1024L * 1024L);
    private static final CommandEncoderPool LARGE_ENCODER_POOL = new CommandEncoderPool(256, 16, 32_768, 2 * 1024 * 1024, 128L * 1024L * 1024L);

    private static volatile @Nullable RenderPipeline texturedWorldTriangles;
    private static volatile @Nullable RenderPipeline solidWorldTriangles;
    private static volatile @Nullable RenderPipeline solidWorldTriangleStrip;
    private static volatile @Nullable RenderPipeline solidWorldTriangleFan;
    private static volatile @Nullable RenderPipeline texturedOrthoAll;
    private static volatile @Nullable RenderPipeline texturedOrthoAlphaOnly;
    private static volatile @Nullable RenderPipeline texturedWorldRgbOnly;
    private static volatile @Nullable RenderPipeline solidWorldStencilClearZero;
    private static volatile @Nullable RenderPipeline texturedWorldStencilWriteOneAlphaDiscard;
    private static volatile @Nullable RenderPipeline texturedWorldStencilEqualOne;
    private static volatile @Nullable RenderPipeline solidWorldStencilWriteRef;
    private static volatile @Nullable RenderPipeline solidWorldStencilEqualRef;
    private static volatile @Nullable RenderPipeline texturedWorldStencilWriteRefAlphaDiscard;
    private static volatile @Nullable RenderPipeline texturedWorldStencilAlwaysWriteRefAlphaDiscard;
    private static volatile @Nullable RenderPipeline texturedWorldStencilEqualRef;

    private Standard2DPipelines() {
    }

    /**
     * 将 0..255 的 RGBA 分量打包为小端序内存中按 R, G, B, A 字节排列的 int（供 {@code ByteBuffer.putInt} 写入顶点色）。
     */
    public static int packAbgr(final int r, final int g, final int b, final int a) {
        return (r & 0xFF) | ((g & 0xFF) << 8) | ((b & 0xFF) << 16) | ((a & 0xFF) << 24);
    }

    /**
     * 向小端序堆数组写入 24 字节多纹理顶点，并将默认纹理槽位初始化为 {@code 0.0f}。
     */
    public static void putPosUvColorSlot0(final byte[] dst,
                                          final int offset,
                                          final float x,
                                          final float y,
                                          final float u,
                                          final float v,
                                          final int abgr) {
        LittleEndianBytes.putPosUvColorVertex(dst, offset, x, y, u, v, abgr);
        LittleEndianBytes.putInt(dst, offset + 20, 0);
    }

    /**
     * 将 {@code 0xRRGGBBAA} 整数重排为小端序顶点色 int（内存中按 R, G, B, A 字节顺序存放）。
     */
    public static int rgbaToAbgr(final int rgba) {
        return ((rgba >>> 24) & 0xFF)
                | (((rgba >>> 16) & 0xFF) << 8)
                | (((rgba >>> 8) & 0xFF) << 16)
                | ((rgba & 0xFF) << 24);
    }

    public static CommandEncoderPool encoderPool() {
        return ENCODER_POOL;
    }

    /**
     * 面向粒子、尾迹等单次写入几十 KB 以上的大批次编码器池，减少扩容拷贝且避免大页滞留小段池。
     */
    public static CommandEncoderPool largeEncoderPool() {
        return LARGE_ENCODER_POOL;
    }

    /**
     * 提交已封口命令段；若提交流程抛出异常则立即释放命令段，避免编码器泄漏。
     */
    public static void submitSegment(final CommandSegment segment) {
        boolean submitted = false;
        try {
            BridgeSupport.submitCommandSegment(segment);
            submitted = true;
        } finally {
            if (!submitted) {
                segment.release();
            }
        }
    }

    public static int maxDrawBytes() {
        final int segBytes = BridgeSupport.flareHost().streamingBuffer().segmentSizeBytes();
        return Math.max(256 * 1024, segBytes - 4096);
    }

    public static RenderPipeline texturedWorldTriangles() {
        RenderPipeline p = texturedWorldTriangles;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = texturedWorldTriangles;
                if (p == null) {
                    p = registerTexturedWorld("sso-std2d-tex-tri", PrimitiveTopology.TRIANGLES,
                            StencilState.INHERIT, null, false, true, false);
                    texturedWorldTriangles = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline solidWorldTriangles() {
        RenderPipeline p = solidWorldTriangles;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = solidWorldTriangles;
                if (p == null) {
                    p = registerSolidWorld("sso-std2d-solid-tri", PrimitiveTopology.TRIANGLES,
                            StencilState.INHERIT, null);
                    solidWorldTriangles = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline solidWorldTriangleStrip() {
        RenderPipeline p = solidWorldTriangleStrip;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = solidWorldTriangleStrip;
                if (p == null) {
                    p = registerSolidWorld("sso-std2d-solid-strip", PrimitiveTopology.TRIANGLE_STRIP,
                            StencilState.INHERIT, null);
                    solidWorldTriangleStrip = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline solidWorldTriangleFan() {
        RenderPipeline p = solidWorldTriangleFan;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = solidWorldTriangleFan;
                if (p == null) {
                    p = registerSolidWorld("sso-std2d-solid-fan", PrimitiveTopology.TRIANGLE_FAN,
                            StencilState.INHERIT, null);
                    solidWorldTriangleFan = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline texturedOrthoAll() {
        RenderPipeline p = texturedOrthoAll;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = texturedOrthoAll;
                if (p == null) {
                    p = registerTexturedOrtho("sso-std2d-ortho-all", ColorMask.ALL);
                    texturedOrthoAll = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline texturedOrthoAlphaOnly() {
        RenderPipeline p = texturedOrthoAlphaOnly;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = texturedOrthoAlphaOnly;
                if (p == null) {
                    p = registerTexturedOrtho("sso-std2d-ortho-alpha", ColorMask.ALPHA_ONLY);
                    texturedOrthoAlphaOnly = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline texturedWorldRgbOnly() {
        RenderPipeline p = texturedWorldRgbOnly;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = texturedWorldRgbOnly;
                if (p == null) {
                    p = registerTexturedWorld("sso-std2d-tex-rgb-only", PrimitiveTopology.TRIANGLES,
                            StencilState.INHERIT, ColorMask.RGB_ONLY, false);
                    texturedWorldRgbOnly = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline solidWorldStencilClearZero() {
        RenderPipeline p = solidWorldStencilClearZero;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = solidWorldStencilClearZero;
                if (p == null) {
                    p = registerSolidWorld("sso-std2d-stencil-clear0", PrimitiveTopology.TRIANGLES,
                            StencilState.enabled(CompareFunc.NEVER, 0, 1, 0xFF,
                                    StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE),
                            null, false);
                    solidWorldStencilClearZero = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline texturedWorldStencilWriteOneAlphaDiscard() {
        RenderPipeline p = texturedWorldStencilWriteOneAlphaDiscard;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = texturedWorldStencilWriteOneAlphaDiscard;
                if (p == null) {
                    p = registerTexturedWorld("sso-std2d-stencil-write1", PrimitiveTopology.TRIANGLES,
                            StencilState.enabled(CompareFunc.NEVER, 1, 1, 0xFF,
                                    StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE),
                            null, true, false, false);
                    texturedWorldStencilWriteOneAlphaDiscard = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline texturedWorldStencilEqualOne() {
        RenderPipeline p = texturedWorldStencilEqualOne;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = texturedWorldStencilEqualOne;
                if (p == null) {
                    p = registerTexturedWorld("sso-std2d-stencil-eq1", PrimitiveTopology.TRIANGLES,
                            StencilState.enabled(CompareFunc.EQUAL, 1, 1, 0xFF,
                                    StencilOp.KEEP, StencilOp.KEEP, StencilOp.KEEP),
                            null, false, true, false);
                    texturedWorldStencilEqualOne = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline solidWorldStencilWriteRef() {
        RenderPipeline p = solidWorldStencilWriteRef;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = solidWorldStencilWriteRef;
                if (p == null) {
                    p = registerSolidWorld("sso-std2d-solid-stencil-write", PrimitiveTopology.TRIANGLES,
                            StencilState.enabled(CompareFunc.NEVER, 1, 0xFF, 0xFF,
                                    StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE),
                            null, true);
                    solidWorldStencilWriteRef = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline solidWorldStencilEqualRef() {
        RenderPipeline p = solidWorldStencilEqualRef;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = solidWorldStencilEqualRef;
                if (p == null) {
                    p = registerSolidWorld("sso-std2d-solid-stencil-eq", PrimitiveTopology.TRIANGLES,
                            StencilState.enabled(CompareFunc.EQUAL, 1, 0xFF, 0xFF,
                                    StencilOp.KEEP, StencilOp.KEEP, StencilOp.KEEP),
                            null, true);
                    solidWorldStencilEqualRef = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline texturedWorldStencilWriteRefAlphaDiscard() {
        RenderPipeline p = texturedWorldStencilWriteRefAlphaDiscard;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = texturedWorldStencilWriteRefAlphaDiscard;
                if (p == null) {
                    p = registerTexturedWorld("sso-std2d-stencil-write", PrimitiveTopology.TRIANGLES,
                            StencilState.enabled(CompareFunc.NEVER, 1, 0xFF, 0xFF,
                                    StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE),
                            null, true, false, true);
                    texturedWorldStencilWriteRefAlphaDiscard = p;
                }
            }
        }
        return p;
    }

    /**
     * 正常输出颜色的同时，将非零 Alpha 像素写入当前动态模板参考值（用于船体覆层与武器受损贴花裁剪）。
     */
    public static RenderPipeline texturedWorldStencilAlwaysWriteRefAlphaDiscard() {
        RenderPipeline p = texturedWorldStencilAlwaysWriteRefAlphaDiscard;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = texturedWorldStencilAlwaysWriteRefAlphaDiscard;
                if (p == null) {
                    p = registerTexturedWorld("sso-std2d-stencil-always-write", PrimitiveTopology.TRIANGLES,
                            StencilState.enabled(CompareFunc.ALWAYS, 1, 0xFF, 0xFF,
                                    StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE),
                            null, true, false, true);
                    texturedWorldStencilAlwaysWriteRefAlphaDiscard = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline texturedWorldStencilEqualRef() {
        RenderPipeline p = texturedWorldStencilEqualRef;
        if (p == null) {
            synchronized (Standard2DPipelines.class) {
                p = texturedWorldStencilEqualRef;
                if (p == null) {
                    p = registerTexturedWorld("sso-std2d-stencil-eq", PrimitiveTopology.TRIANGLES,
                            StencilState.enabled(CompareFunc.EQUAL, 1, 0xFF, 0xFF,
                                    StencilOp.KEEP, StencilOp.KEEP, StencilOp.KEEP),
                            null, false, true, true);
                    texturedWorldStencilEqualRef = p;
                }
            }
        }
        return p;
    }

    public static RenderPipeline registerTexturedWorld(final String name,
                                                       final PrimitiveTopology topology,
                                                       final StencilState stencilState,
                                                       final @Nullable ColorMask colorMask,
                                                       final boolean alphaDiscard) {
        return registerTexturedWorld(name, topology, stencilState, colorMask, alphaDiscard, false, false);
    }

    private static RenderPipeline registerTexturedWorld(final String name,
                                                        final PrimitiveTopology topology,
                                                        final StencilState stencilState,
                                                        final @Nullable ColorMask colorMask,
                                                        final boolean alphaDiscard,
                                                        final boolean premultipliedAlphaAddBatching,
                                                        final boolean dynamicStencilRef) {
        final FlareDevice device = BridgeSupport.flareDevice();
        final boolean multiTex = topology == PrimitiveTopology.TRIANGLES;
        final ShaderSource shader;
        if (multiTex) {
            if (alphaDiscard) {
                shader = TEXTURED_WORLD_MULTI_ALPHA_DISCARD_SHADER;
            } else if (premultipliedAlphaAddBatching) {
                shader = TEXTURED_WORLD_MULTI_PREMULT_SHADER;
            } else {
                shader = TEXTURED_WORLD_MULTI_SHADER;
            }
        } else {
            shader = alphaDiscard ? TEXTURED_WORLD_ALPHA_DISCARD_SHADER : TEXTURED_WORLD_SHADER;
        }
        final AlphaTestMode alphaTestMode;
        if (alphaDiscard) {
            alphaTestMode = AlphaTestMode.NOT_EQUAL_ZERO;
        } else if (multiTex && premultipliedAlphaAddBatching) {
            alphaTestMode = AlphaTestMode.DISABLED;
        } else {
            alphaTestMode = AlphaTestMode.INHERIT;
        }
        final RenderPipelineDescriptor.Builder builder = RenderPipelineDescriptor.builder(name)
                .shader(shader)
                .vertexLayout(multiTex ? POS_UV_COLOR_SLOT_LAYOUT : POS_UV_COLOR_LAYOUT)
                .primitiveTopology(topology)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .stencilState(stencilState)
                .dynamicStencilRef(dynamicStencilRef)
                .colorMask(colorMask)
                .alphaTestMode(alphaTestMode)
                .standard2dProfile(alphaDiscard
                        ? Standard2DProfile.TEXTURED_COLOR_ALPHA_DISCARD
                        : Standard2DProfile.TEXTURED_COLOR);
        if (multiTex) {
            builder.textureSlotCount(MULTI_TEX_SLOTS)
                    .texSlotAttributeByteOffset(POS_UV_COLOR_VERTEX_BYTES)
                    .premultipliedAlphaAddBatching(premultipliedAlphaAddBatching);
        } else {
            builder.textureSlotCount(1);
        }
        return device.registerPipeline(builder.build());
    }

    public static RenderPipeline registerSolidWorld(final String name,
                                                    final PrimitiveTopology topology,
                                                    final StencilState stencilState,
                                                    final @Nullable ColorMask colorMask) {
        return registerSolidWorld(name, topology, stencilState, colorMask, false);
    }

    private static RenderPipeline registerSolidWorld(final String name,
                                                     final PrimitiveTopology topology,
                                                     final StencilState stencilState,
                                                     final @Nullable ColorMask colorMask,
                                                     final boolean dynamicStencilRef) {
        final FlareDevice device = BridgeSupport.flareDevice();
        return device.registerPipeline(RenderPipelineDescriptor.builder(name)
                .shader(SOLID_WORLD_SHADER)
                .vertexLayout(POS_COLOR_LAYOUT)
                .primitiveTopology(topology)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.INHERIT)
                .stencilState(stencilState)
                .dynamicStencilRef(dynamicStencilRef)
                .colorMask(colorMask)
                .alphaTestMode(AlphaTestMode.INHERIT)
                .standard2dProfile(Standard2DProfile.SOLID_COLOR)
                .textureSlotCount(0)
                .build());
    }

    /**
     * 同步传统 2D 纹理开关与混合状态；当 {@code src} 或 {@code dst} 为 {@code null} 时保留当前混合因子不覆盖。
     */
    public static void recordLegacyTextureBlend(final boolean enableTexture2d,
                                                final boolean enableBlend,
                                                final @Nullable BlendFactor src,
                                                final @Nullable BlendFactor dst,
                                                final @Nullable BlendEquation eq) {
        BridgeSupport.recordLegacyTextureBlend(enableTexture2d, enableBlend, src, dst, eq);
    }

    private static RenderPipeline registerTexturedOrtho(final String name, final ColorMask colorMask) {
        final FlareDevice device = BridgeSupport.flareDevice();
        return device.registerPipeline(RenderPipelineDescriptor.builder(name)
                .shader(TEXTURED_MVP_SHADER)
                .vertexLayout(POS_UV_COLOR_LAYOUT)
                .primitiveTopology(PrimitiveTopology.TRIANGLES)
                .blendMode(BlendMode.ALPHA)
                .dynamicBlend(true)
                .stencilMode(StencilMode.DISABLED)
                .colorMask(colorMask)
                .alphaTestMode(AlphaTestMode.DISABLED)
                .standard2dProfile(Standard2DProfile.TEXTURED_COLOR)
                .textureSlotCount(1)
                .build());
    }

}
