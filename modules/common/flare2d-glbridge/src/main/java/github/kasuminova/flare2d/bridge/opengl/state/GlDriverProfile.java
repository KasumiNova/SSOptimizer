package github.kasuminova.flare2d.bridge.opengl.state;

import org.jspecify.annotations.Nullable;

import java.util.Locale;

/**
 * 渲染线程当前 OpenGL 驱动特征档案，用于识别需要帧尾同步呈递保护的平台驱动。
 */
public final class GlDriverProfile {

    public static final int WINDOWS_INTEL_MAX_ATLAS_SIZE = 4096;

    public static final GlDriverProfile UNKNOWN = new GlDriverProfile("", "", "", "", false);

    private final String  osName;
    private final String  vendor;
    private final String  renderer;
    private final String  version;
    private final boolean windowsIntel;

    private GlDriverProfile(final String osName,
                            final String vendor,
                            final String renderer,
                            final String version,
                            final boolean windowsIntel) {
        this.osName = osName;
        this.vendor = vendor;
        this.renderer = renderer;
        this.version = version;
        this.windowsIntel = windowsIntel;
    }

    /**
     * 按操作系统与 OpenGL 字符串判定驱动特征。
     * 仅匹配 Windows 原生 Intel OpenGL ICD，不误伤 Linux Mesa 或 Zink 转换层。
     */
    public static GlDriverProfile detect(final @Nullable String osName,
                                         final @Nullable String vendor,
                                         final @Nullable String renderer,
                                         final @Nullable String version) {
        final String safeOs = normalize(osName);
        final String safeVendor = normalize(vendor);
        final String safeRenderer = normalize(renderer);
        final String safeVersion = normalize(version);

        final String osLower = safeOs.toLowerCase(Locale.ROOT);
        final String vendorLower = safeVendor.toLowerCase(Locale.ROOT);
        final String rendererLower = safeRenderer.toLowerCase(Locale.ROOT);
        final String versionLower = safeVersion.toLowerCase(Locale.ROOT);

        final boolean isWindows = osLower.contains("win");
        final boolean isSoftwareOrTranslation = vendorLower.contains("mesa")
                || rendererLower.contains("mesa")
                || rendererLower.contains("zink")
                || rendererLower.contains("llvmpipe")
                || versionLower.contains("mesa");
        final boolean isIntelIcd = !isSoftwareOrTranslation
                && (vendorLower.contains("intel")
                        || (vendorLower.isEmpty() && rendererLower.contains("intel")));

        return new GlDriverProfile(safeOs, safeVendor, safeRenderer, safeVersion, isWindows && isIntelIcd);
    }

    private static String normalize(final @Nullable String value) {
        return value == null ? "" : value.trim();
    }

    public String osName() {
        return osName;
    }

    public String vendor() {
        return vendor;
    }

    public String renderer() {
        return renderer;
    }

    public String version() {
        return version;
    }

    public boolean isWindowsIntel() {
        return windowsIntel;
    }

    /**
     * Windows Intel OpenGL 驱动在主上下文与共享上下文（SharedDrawable）并发进入 ICD 时
     * 易触发表面与显存损坏；返回 true 时在渲染线程任务边界与 aux 原生调用之间加互斥锁，
     * 既隔离共享上下文并发，又保持主线程逻辑录制与渲染线程的帧间并行。
     */
    public boolean requireSharedContextLock() {
        return windowsIntel;
    }

    /**
     * Windows Intel OpenGL 兼容上下文在 VAO 0 上将持久化 VBO 与客户端顶点数组（glVertexPointer +
     * glDrawArrays(GL_QUADS/GL_QUAD_STRIP) 且带非零 first 偏移）交替提交时，
     * 易触发顶点步长或偏移异常导致星云/背景四边形拉伸；返回 true 时由批内 OP_DRAW 直接走 glBegin/glEnd 回放。
     */
    public boolean avoidClientVertexArrays() {
        return windowsIntel;
    }

    /**
     * Windows Intel OpenGL ICD（尤其是 Gen9 Skylake 等驱动的 ig9icd64.dll）对
     * glDrawArraysInstancedBaseInstance、无逐顶点属性的纯实例 VAO（依赖 gl_VertexID）
     * 以及兼容上下文下的多采样器 switch 存在缺陷，会导致合批后的武器等 Sprite 丢失、错位或变黑/变白；
     * 返回 true 时 Sprite 渲染统一走 VBO + 静态 Quad EBO 路径。
     */
    public boolean avoidInstancedSpriteShader() {
        return windowsIntel;
    }

    /**
     * Windows Intel OpenGL ICD 对 GL_MAP_PERSISTENT_BIT | GL_MAP_COHERENT_BIT 持久映射缓冲存在
     * 老代次一致性风险，且在 Gen12+ 驱动上配套的 glFenceSync 会触发昂贵的命令缓冲强制刷出；
     * 返回 true 时关闭持久映射，改用非持久动态 VBO 上传路径。
     */
    public boolean avoidPersistentBufferMapping() {
        return windowsIntel;
    }

    /**
     * 限制单张图集纹理的安全边长上限。
     * Windows Intel 核显共享内存环境下 8192² 含 mipmap 单页高达 ~341 MiB，易触发分配失败、
     * mipmap 不完整或长时间驱动停顿，限制为 4096²（~85 MiB）可显著提高稳定性。
     */
    public int maxSafeAtlasTextureSize() {
        return windowsIntel ? WINDOWS_INTEL_MAX_ATLAS_SIZE : Integer.MAX_VALUE;
    }

    public String summary() {
        final String v = vendor.isEmpty() ? "unknown" : vendor;
        final String r = renderer.isEmpty() ? "unknown" : renderer;
        final String ver = version.isEmpty() ? "unknown" : version;
        return "vendor=" + v + ", renderer=" + r + ", version=" + ver;
    }

    public String profileTag() {
        if (windowsIntel) {
            return "WINDOWS_INTEL";
        }
        final String vendorLower = vendor.toLowerCase(Locale.ROOT);
        final String rendererLower = renderer.toLowerCase(Locale.ROOT);
        final String versionLower = version.toLowerCase(Locale.ROOT);
        if (vendorLower.isEmpty() && rendererLower.isEmpty() && versionLower.isEmpty()) {
            return "UNKNOWN";
        }
        if (vendorLower.contains("mesa") || rendererLower.contains("mesa") || versionLower.contains("mesa")) {
            return "MESA";
        }
        if (vendorLower.contains("nvidia") || rendererLower.contains("nvidia")) {
            return "NVIDIA";
        }
        if (vendorLower.contains("amd") || vendorLower.contains("ati")
                || rendererLower.contains("radeon") || rendererLower.contains("amd")) {
            return "AMD";
        }
        if (vendorLower.contains("intel") || rendererLower.contains("intel")) {
            return "INTEL";
        }
        return "OTHER";
    }

}
