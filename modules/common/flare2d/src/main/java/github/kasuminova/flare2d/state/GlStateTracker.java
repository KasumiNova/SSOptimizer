package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.backend.GlBackend;

/**
 * 维护兼容域与现代域之间 OpenGL 状态切换与精确还原的双域状态跟踪器。
 *
 * <p>线程模型约束：仅限渲染线程独占访问。兼容域外部调用通过 {@code onLegacy*} 系列方法同步基线，
 * 现代域绘制前调用 {@link #enterModern} 按最小差异提交状态并标记脏位，
 * 返回兼容域前调用 {@link #ensureLegacy()} 仅还原被现代域修改过的状态项。
 */
@ExperimentalFlareApi
public interface GlStateTracker {
    /** 跟踪 2D 纹理绑定的最大纹理单元数（{@code GL_TEXTURE0..GL_TEXTURE15}）。 */
    int MAX_TRACKED_TEX_UNITS = 16;

    /** 返回当前执行域。 */
    GlExecutionDomain domain();

    /**
     * 计算现代域可安全使用的连续纹理槽位上限（至少为 1，仅占用 {@code GL_TEXTURE0}）。
     * 当某个非零纹理单元在兼容域中的绑定未知时，返回该单元索引以避免覆写未知状态。
     */
    int availableTextureSlots(int maxHardwareSlots);

    /**
     * 进入或保持在现代域，按当前现代状态与目标状态的最小差异向 {@link GlBackend} 发送调用并置脏位。
     *
     * @param program      目标着色器程序 ID
     * @param vao          目标顶点数组对象 ID
     * @param blend        目标混合模式，为 {@code null} 时不修改混合状态
     * @param stencil      模板测试模式，为 {@code null} 时按 {@link StencilMode#INHERIT} 处理
     * @param alphaTest    Alpha Test 模式，为 {@code null} 时按 {@link AlphaTestMode#INHERIT} 处理
     * @param textures     纹理单元 {@code 0..textureCount-1} 对应的 2D 纹理 ID 数组
     * @param textureCount 需要绑定的纹理单元数量，范围 {@code [0, MAX_TRACKED_TEX_UNITS]}
     */
    void enterModern(
            int program,
            int vao,
            BlendMode blend,
            StencilMode stencil,
            AlphaTestMode alphaTest,
            int[] textures,
            int textureCount
    );

    /**
     * 确保当前回到兼容域。
     * 若已在 {@link GlExecutionDomain#LEGACY} 则不执行任何 GL 调用；
     * 若处于 {@link GlExecutionDomain#MODERN} 则依据脏位图逐项还原受污染的兼容域状态。
     */
    void ensureLegacy();

    /** 记录现代域内部编译或初始化时已切换当前着色器程序。 */
    void onModernProgramBound(int program);

    /** 记录现代域内部初始化时已切换当前 VAO。 */
    void onModernVaoBound(int vao);

    /** 记录现代域内部上传或配置属性时已修改 {@code GL_ARRAY_BUFFER} 绑定。 */
    void onModernArrayBufferBound(int buffer);

    /** 记录现代域内部修改了颜色写入掩码。 */
    void onModernColorMaskChanged(boolean red, boolean green, boolean blue, boolean alpha);

    /** 返回当前现代域是否存在尚未还原的脏状态位。 */
    boolean hasDirtyModernState();

    void onLegacyUseProgram(int program);

    void onLegacyBindVao(int vao);

    void onLegacyBindBuffer(int target, int buffer);

    void onLegacyActiveTexture(int textureUnit);

    void onLegacyBindTexture2d(int textureId);

    void onLegacyBindTexture2dUnit(int unit, int textureId);

    void onLegacyBlendFunc(int sfactor, int dfactor);

    void onLegacyBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha);

    void onLegacyBlendEquation(int mode);

    void onLegacyBlendEquationSeparate(int modeRgb, int modeAlpha);

    void onLegacyEnable(int capability);

    void onLegacyDisable(int capability);

    void onLegacyAlphaFunc(int func, float ref);

    void onLegacyColorMask(boolean red, boolean green, boolean blue, boolean alpha);

    void onLegacyTexEnv(int target, int pname, int param);

    void onLegacyMatrixMode(int mode);

    /** 将兼容域所有跟踪项标记为未知，强制后续现代域切换显式下发状态。 */
    void invalidateLegacyUnknown();

    /** 上下文重建后将兼容域与现代域状态全部重置为新上下文初始值。 */
    void onContextRecreated();

    int legacyProgram();

    int legacyVao();

    int legacyVao0ArrayBuffer();

    int legacyVao0ElementArrayBuffer();

    int legacyActiveTextureUnit();

    int legacyBoundTexture2d(int unit);

    boolean isLegacyTexture2dKnown(int unit);

    BlendMode legacyBlendMode();

    boolean isLegacyAlphaTestEnabled();

    int legacyAlphaFunc();

    float legacyAlphaRef();

    boolean isLegacyStencilEnabled();

    boolean isLegacyFogEnabled();

    boolean isLegacyTexEnvDefault();

    int legacyMatrixMode();

    /** 创建基于给定 {@link GlBackend} 的状态跟踪器实例。 */
    static GlStateTracker create(final GlBackend backend) {
        return new GlStateTrackerImpl(backend);
    }
}
