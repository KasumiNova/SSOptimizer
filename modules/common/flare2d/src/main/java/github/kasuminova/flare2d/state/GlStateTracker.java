package github.kasuminova.flare2d.state;

import github.kasuminova.flare2d.ExperimentalFlareApi;
import github.kasuminova.flare2d.backend.GlBackend;
import org.jspecify.annotations.Nullable;

/**
 * 维护兼容域与现代域之间 OpenGL 状态切换与精确还原的双域状态跟踪器。
 *
 * <p>线程模型约束：仅限渲染线程独占访问。兼容域外部调用通过 {@code onLegacy*} 系列方法同步基线，
 * 现代域绘制前调用 {@link #enterModern} 按最小差异提交状态并标记脏位，
 * 返回兼容域前调用 {@link #ensureLegacy()} 仅还原被现代域修改过的状态项。
 */
@ExperimentalFlareApi
public interface GlStateTracker {

    /**
     * 跟踪 2D 纹理绑定的最大纹理单元数（{@code GL_TEXTURE0..GL_TEXTURE15}）。
     */
    int MAX_TRACKED_TEX_UNITS = 16;

    /**
     * 返回当前执行域。
     */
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
                     @Nullable BlendMode blend,
                     @Nullable StencilMode stencil,
                     @Nullable AlphaTestMode alphaTest,
                     int @Nullable [] textures,
                     int textureCount
    );

    /**
     * 进入或保持在现代域，支持完整声明式 {@link StencilState} 与 {@link ColorMask}。
     *
     * @param stencil   模板测试完整状态，为 {@code null} 时按 {@link StencilState#INHERIT} 处理
     * @param colorMask 颜色通道写入掩码，为 {@code null} 时沿用兼容域当前掩码
     */
    default void enterModern(final int program,
                             final int vao,
                             final @Nullable BlendMode blend,
                             final @Nullable StencilState stencil,
                             final @Nullable ColorMask colorMask,
                             final @Nullable AlphaTestMode alphaTest,
                             final int @Nullable [] textures,
                             final int textureCount
    ) {
        enterModern(
                program,
                vao,
                blend,
                stencil,
                -1,
                colorMask,
                alphaTest,
                textures,
                textureCount
        );
    }

    /**
     * 进入或保持在现代域，支持完整声明式 {@link StencilState}、可选动态模板参考值覆盖与 {@link ColorMask}。
     *
     * @param stencil            模板测试完整状态，为 {@code null} 时按 {@link StencilState#INHERIT} 处理
     * @param stencilRefOverride 非负值时在 {@code stencil} 开启且覆盖参数时替代 {@link StencilState#ref()}；负值表示沿用声明值
     * @param colorMask          颜色通道写入掩码，为 {@code null} 时沿用兼容域当前掩码
     */
    default void enterModern(final int program,
                             final int vao,
                             final @Nullable BlendMode blend,
                             final @Nullable StencilState stencil,
                             final int stencilRefOverride,
                             final @Nullable ColorMask colorMask,
                             final @Nullable AlphaTestMode alphaTest,
                             final int @Nullable [] textures,
                             final int textureCount
    ) {
        enterModern(
                program,
                vao,
                blend,
                stencil == null ? StencilMode.INHERIT : stencil.mode(),
                alphaTest,
                textures,
                textureCount
        );
    }

    /**
     * 在现代域执行全屏模板清零前调用，确保模板写入掩码为 {@code 0xFF} 并记录脏位，
     * 使退出到兼容域时能够精确还原兼容域的模板掩码。
     */
    default void prepareModernStencilClear() {
    }

    /**
     * 返回兼容域可能修改模板缓冲或切换绘制帧缓冲的递增纪元号。
     * 回放器据此判断动态模板参考值是否需要重新清零模板缓冲。
     */
    default long legacyStencilTouchedEpoch() {
        return 0L;
    }

    /**
     * 记录兼容域执行了包含 {@code GL_STENCIL_BUFFER_BIT} 的 {@code glClear}，推进模板污染纪元。
     */
    default void onLegacyClearStencilBuffer() {
    }

    /**
     * 确保当前回到兼容域。
     * 若已在 {@link GlExecutionDomain#LEGACY} 则不执行任何 GL 调用；
     * 若处于 {@link GlExecutionDomain#MODERN} 则依据脏位图逐项还原受污染的兼容域状态。
     */
    void ensureLegacy();

    /**
     * 记录现代域内部编译或初始化时已切换当前着色器程序。
     */
    void onModernProgramBound(int program);

    /**
     * 记录现代域内部初始化时已切换当前 VAO。
     */
    void onModernVaoBound(int vao);

    /**
     * 记录现代域内部上传或配置属性时已修改 {@code GL_ARRAY_BUFFER} 绑定。
     */
    void onModernArrayBufferBound(int buffer);

    /**
     * 记录现代域内部在默认 VAO 0 上已修改 {@code GL_ELEMENT_ARRAY_BUFFER} 绑定。
     */
    void onModernVao0ElementArrayBufferBound(int buffer);

    /**
     * 进入或保持在现代域，按最小差异绑定目标 VAO 并标记脏位，不修改着色器程序。
     */
    void setModernVao(int vao);

    /**
     * 进入或保持在现代域，按最小差异切换当前活跃纹理单元并标记脏位。
     */
    void setModernActiveTextureUnit(int textureUnit);

    /**
     * 进入或保持在现代域，按最小差异切换客户端纹理坐标阵列单元（{@code glClientActiveTexture}）并标记脏位。
     */
    default void setModernClientActiveTextureUnit(int textureUnit) {
    }

    /**
     * 进入或保持在现代域，按最小差异设置指定纹理单元的 {@code GL_TEXTURE_2D} 启用态并标记脏位。
     *
     * @param unit    纹理单元下标，范围 {@code [0, MAX_TRACKED_TEX_UNITS)}
     * @param enabled 目标启用态
     */
    void setModernTexture2dEnabled(int unit, boolean enabled);

    /**
     * 进入或保持在现代域，按最小差异应用混合模式并标记脏位，不修改着色器程序与 VAO。
     */
    void setModernBlend(BlendMode blend);

    /**
     * 记录现代域外部代码（例如原生绘制函数）已在指定纹理单元上绑定 {@code GL_TEXTURE_2D} 纹理，
     * 并在返回兼容域时自动还原该单元的兼容域绑定。
     */
    void onModernTexture2dBound(int unit, int textureId);

    /**
     * 将现代域中指定纹理单元的 2D 纹理绑定缓存标记为未知并置脏位，
     * 强制后续 {@link #ensureLegacy()} 无条件还原该纹理单元。
     */
    void invalidateModernTexture2d(int unit);

    /**
     * 将现代域的 {@code GL_ARRAY_BUFFER} 与默认 VAO 0 上的 {@code GL_ELEMENT_ARRAY_BUFFER}
     * 绑定缓存标记为未知并置脏位，强制后续 {@link #ensureLegacy()} 无条件还原两者，不触发着色器切换。
     */
    void invalidateModernVao0Buffers();

    /**
     * 将现代域的着色器程序、VAO 与 {@code GL_ARRAY_BUFFER} 绑定缓存全部标记为未知并置脏位，
     * 强制后续 {@link #ensureLegacy()} 无条件向后端下发还原调用。
     * 用于着色器编译或 VAO 初始化中途抛异常时避免误判当前绑定状态。
     */
    void invalidateModernBindings();

    /**
     * 记录现代域内部修改了颜色写入掩码。
     */
    void onModernColorMaskChanged(boolean red, boolean green, boolean blue, boolean alpha);

    /**
     * 若兼容域中 {@code GL_CURRENT_PROGRAM} 为未知，在覆盖前按需读取一次驱动权威值建立基线。
     */
    default void captureLegacyProgramIfUnknown() {
    }

    /**
     * 若兼容域中 {@code GL_VERTEX_ARRAY_BINDING} 为未知，在覆盖前按需读取一次驱动权威值建立基线。
     */
    default void captureLegacyVaoIfUnknown() {
    }

    /**
     * 若兼容域中 {@code GL_ARRAY_BUFFER_BINDING} 为未知，在覆盖前按需读取一次驱动权威值建立基线。
     */
    default void captureLegacyArrayBufferIfUnknown() {
    }

    /**
     * 若兼容域中默认 VAO 0 上的 {@code GL_ELEMENT_ARRAY_BUFFER_BINDING} 为未知，在覆盖前按需读取一次驱动权威值建立基线。
     */
    default void captureLegacyVao0ElementArrayBufferIfUnknown() {
    }

    /**
     * 若兼容域中 {@code GL_MATRIX_MODE} 为未知，在覆盖前按需读取一次驱动权威值建立基线。
     */
    default void captureLegacyMatrixModeIfUnknown() {
    }

    /**
     * 若兼容域中指定纹理单元的 2D 绑定为未知，在覆盖前按需读取一次驱动权威值建立基线。
     */
    default void captureLegacyTexture2dIfUnknown(int unit) {
    }

    /**
     * 若兼容域中颜色写入掩码为未知，在覆盖前按需读取一次驱动权威值建立基线。
     */
    default void captureLegacyColorMaskIfUnknown() {
    }

    /**
     * 返回当前现代域是否存在尚未还原的脏状态位。
     */
    boolean hasDirtyModernState();

    void onLegacyUseProgram(int program);

    void onLegacyBindVao(int vao);

    void onLegacyDeleteVao(int vao);

    void onLegacyBindBuffer(int target, int buffer);

    void onLegacyDeleteBuffer(int buffer);

    /**
     * 记录兼容域中的帧缓冲绑定变化（支持 {@code GL_FRAMEBUFFER}、{@code GL_DRAW_FRAMEBUFFER} 与 {@code GL_READ_FRAMEBUFFER}）。
     */
    default void onLegacyBindFramebuffer(int target, int framebuffer) {
    }

    /**
     * 记录兼容域中的帧缓冲删除操作；当目标帧缓冲正绑定在 Draw 或 Read 槽位时将其归零。
     */
    default void onLegacyDeleteFramebuffer(int framebuffer) {
    }

    void onLegacyActiveTexture(int textureUnit);

    /**
     * 记录兼容域通过 {@code glClientActiveTexture} 切换后的客户端纹理坐标阵列单元。
     */
    default void onLegacyClientActiveTexture(int textureUnit) {
    }

    void onLegacyBindTexture2d(int textureId);

    void onLegacyBindTexture2dUnit(int unit, int textureId);

    void onLegacyDeleteTexture2d(int textureId);

    void onLegacyBlendFunc(int sfactor, int dfactor);

    void onLegacyBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha);

    void onLegacyBlendEquation(int mode);

    void onLegacyBlendEquationSeparate(int modeRgb, int modeAlpha);

    void onLegacyEnable(int capability);

    void onLegacyDisable(int capability);

    /**
     * 显式同步指定纹理单元在兼容域中的 {@code GL_TEXTURE_2D} 启用态。
     */
    void onLegacyTexture2dEnabled(int unit, boolean enabled);

    /**
     * 仅将指定纹理单元的兼容域 {@code GL_TEXTURE_2D} 启用态标记为未知。
     */
    void invalidateLegacyTexture2dEnable(int unit);

    void onLegacyAlphaFunc(int func, float ref);

    void onLegacyColorMask(boolean red, boolean green, boolean blue, boolean alpha);

    void onLegacyTexEnv(int target, int pname, int param);

    void onLegacyMatrixMode(int mode);

    /**
     * 仅将指定纹理单元的兼容域 2D 绑定标记为未知。
     */
    void invalidateLegacyTexture2dUnit(int unit);

    /**
     * 仅将非零纹理单元（{@code GL_TEXTURE1..GL_TEXTURE15}）的兼容域 2D 绑定标记为未知。
     */
    void invalidateLegacyNonZeroTexture2dUnits();

    /**
     * 将兼容域着色器程序绑定标记为未知。
     */
    void invalidateLegacyProgram();

    /**
     * 将兼容域活跃纹理单元标记为未知。
     */
    void invalidateLegacyActiveTextureUnit();

    /**
     * 将兼容域客户端纹理坐标阵列单元标记为未知。
     */
    default void invalidateLegacyClientActiveTextureUnit() {
    }

    /**
     * 将兼容域混合因子标记为未知。
     */
    void invalidateLegacyBlendFunc();

    /**
     * 将兼容域混合方程标记为未知。
     */
    void invalidateLegacyBlendEquation();

    /**
     * 将兼容域颜色写入掩码标记为未知。
     */
    void invalidateLegacyColorMask();

    /**
     * 将兼容域指定开关能力（如 {@code GL_BLEND}、{@code GL_ALPHA_TEST}、{@code GL_STENCIL_TEST}）标记为未知。
     */
    void invalidateLegacyCapability(int capability);

    /**
     * 将兼容域 Alpha Test 比较函数标记为未知。
     */
    void invalidateLegacyAlphaFunc();

    /**
     * 将兼容域模板参数（Func、Mask、Op）标记为未知，强制后续覆盖前重新采样驱动状态。
     */
    default void invalidateLegacyStencilParams() {
    }

    /**
     * 记录兼容域 {@code glEnable/glDisable(GL_SCISSOR_TEST)} 的精确启用态。
     */
    default void onLegacyScissorEnabled(final boolean enabled) {
    }

    /**
     * 将兼容域 {@code GL_SCISSOR_TEST} 启用态标记为未知，下次解析时回读驱动一次。
     */
    default void invalidateLegacyScissorEnabled() {
    }

    /**
     * 记录兼容域 {@code glClearStencil(int)} 的精确清零模板值。
     */
    default void onLegacyClearStencil(final int value) {
    }

    /**
     * 将兼容域 {@code GL_STENCIL_CLEAR_VALUE} 标记为未知，下次解析时回读驱动一次。
     */
    default void invalidateLegacyClearStencil() {
    }

    /**
     * 记录兼容域 {@code glStencilFunc} 对 front 与 back 面同时生效的比较函数、参考值与读掩码。
     */
    default void onLegacyStencilFunc(int func, int ref, int readMask) {
    }

    /**
     * 记录兼容域 {@code glStencilOp} 对 front 与 back 面同时生效的模板操作。
     */
    default void onLegacyStencilOp(int fail, int depthFail, int depthPass) {
    }

    /**
     * 记录兼容域 {@code glStencilMask} 对 front 与 back 面同时生效的写掩码。
     */
    default void onLegacyStencilMask(int writeMask) {
    }

    /**
     * 记录兼容域 {@code glStencilFuncSeparate} 对指定面的比较函数、参考值与读掩码；未知 face 使模板参数失效。
     */
    default void onLegacyStencilFuncSeparate(int face, int func, int ref, int readMask) {
        invalidateLegacyStencilParams();
    }

    /**
     * 记录兼容域 {@code glStencilOpSeparate} 对指定面的模板操作；未知 face 使模板参数失效。
     */
    default void onLegacyStencilOpSeparate(int face, int fail, int depthFail, int depthPass) {
        invalidateLegacyStencilParams();
    }

    /**
     * 记录兼容域 {@code glStencilMaskSeparate} 对指定面的写掩码；未知 face 使模板参数失效。
     */
    default void onLegacyStencilMaskSeparate(int face, int writeMask) {
        invalidateLegacyStencilParams();
    }

    /**
     * 将兼容域的 {@code GL_TEXTURE_ENV} 状态标记为未知。
     */
    default void invalidateLegacyTexEnv() {
    }

    /**
     * 恢复兼容域按纹理单元记录的 {@code GL_TEXTURE_ENV} 非默认位图与已知位图（供 {@code glPopAttrib} 使用）。
     */
    default void restoreLegacyTexEnvState(int nonDefaultMask, int knownMask) {
    }

    /**
     * 将兼容域矩阵模式标记为未知。
     */
    default void invalidateLegacyMatrixMode() {
    }

    /**
     * 将兼容域所有跟踪项标记为未知，强制后续现代域切换显式下发状态。
     */
    void invalidateLegacyUnknown();

    /**
     * 上下文重建后将兼容域与现代域状态全部重置为新上下文初始值。
     */
    void onContextRecreated();

    int legacyProgram();

    /**
     * 返回兼容域着色器程序绑定当前是否已知。
     */
    default boolean isLegacyProgramKnown() {
        return true;
    }

    int legacyVao();

    int legacyVao0ArrayBuffer();

    int legacyVao0ElementArrayBuffer();

    /**
     * 返回兼容域最近记录的 Draw 帧缓冲 ID；仅在 {@link #isLegacyDrawFramebufferKnown()} 为 {@code true} 时有效。
     */
    default int legacyDrawFramebuffer() {
        return 0;
    }

    /**
     * 返回兼容域 Draw 帧缓冲绑定当前是否已知。
     */
    default boolean isLegacyDrawFramebufferKnown() {
        return false;
    }

    /**
     * 返回兼容域最近记录的 Read 帧缓冲 ID；仅在 {@link #isLegacyReadFramebufferKnown()} 为 {@code true} 时有效。
     */
    default int legacyReadFramebuffer() {
        return 0;
    }

    /**
     * 返回兼容域 Read 帧缓冲绑定当前是否已知。
     */
    default boolean isLegacyReadFramebufferKnown() {
        return false;
    }

    /**
     * 返回兼容域最近记录的 {@code GL_UNIFORM_BUFFER} 通用绑定 ID；仅在 {@link #isLegacyUniformBufferKnown()} 为 {@code true} 时有效。
     */
    default int legacyUniformBuffer() {
        return 0;
    }

    /**
     * 返回兼容域 {@code GL_UNIFORM_BUFFER} 通用绑定当前是否已知。
     */
    default boolean isLegacyUniformBufferKnown() {
        return false;
    }

    /**
     * 返回兼容域最近记录的 {@code GL_SHADER_STORAGE_BUFFER} 通用绑定 ID；仅在 {@link #isLegacyShaderStorageBufferKnown()} 为 {@code true} 时有效。
     */
    default int legacyShaderStorageBuffer() {
        return 0;
    }

    /**
     * 返回兼容域 {@code GL_SHADER_STORAGE_BUFFER} 通用绑定当前是否已知。
     */
    default boolean isLegacyShaderStorageBufferKnown() {
        return false;
    }

    int legacyActiveTextureUnit();

    /**
     * 返回兼容域活跃纹理单元当前是否已知；未知时外部代码若需精确保存活跃单元应向 GL 查询。
     */
    default boolean isLegacyActiveTextureUnitKnown() {
        return false;
    }

    /**
     * 返回兼容域客户端纹理坐标阵列单元（{@code GL_CLIENT_ACTIVE_TEXTURE}）。
     */
    default int legacyClientActiveTextureUnit() {
        return org.lwjgl.opengl.GL13.GL_TEXTURE0;
    }

    /**
     * 返回兼容域客户端纹理坐标阵列单元当前是否已知。
     */
    default boolean isLegacyClientActiveTextureUnitKnown() {
        return false;
    }

    int legacyBoundTexture2d(int unit);

    boolean isLegacyTexture2dKnown(int unit);

    boolean isLegacyTexture2dEnabled(int unit);

    boolean isLegacyTexture2dEnableKnown(int unit);

    /**
     * 返回是否存在非零纹理单元（unit &gt; 0）启用了 {@code GL_TEXTURE_2D} 或其启用态未知。
     */
    default boolean hasLegacyNonZeroTexture2dEnabledOrUnknown() {
        for (int unit = 1; unit < MAX_TRACKED_TEX_UNITS; unit++) {
            if (!isLegacyTexture2dEnableKnown(unit) || isLegacyTexture2dEnabled(unit)) {
                return true;
            }
        }
        return false;
    }

    BlendMode legacyBlendMode();

    default boolean isLegacyBlendEnableKnown() {
        return true;
    }

    default boolean isLegacyBlendFuncKnown() {
        return true;
    }

    default boolean isLegacyBlendEquationKnown() {
        return true;
    }

    boolean isLegacyAlphaTestEnabled();

    default boolean isLegacyAlphaTestEnableKnown() {
        return true;
    }

    int legacyAlphaFunc();

    float legacyAlphaRef();

    default boolean isLegacyAlphaFuncKnown() {
        return true;
    }

    boolean isLegacyStencilEnabled();

    default boolean isLegacyStencilEnableKnown() {
        return true;
    }

    /**
     * 返回兼容域最近记录的 {@code GL_SCISSOR_TEST} 启用态；仅在 {@link #isLegacyScissorEnabledKnown()} 为 {@code true} 时有效。
     */
    default boolean isLegacyScissorEnabled() {
        return false;
    }

    /**
     * 返回兼容域 {@code GL_SCISSOR_TEST} 启用态当前是否已知。
     */
    default boolean isLegacyScissorEnabledKnown() {
        return false;
    }

    /**
     * 返回兼容域最近记录的 {@code GL_STENCIL_CLEAR_VALUE}；仅在 {@link #isLegacyClearStencilKnown()} 为 {@code true} 时有效。
     */
    default int legacyClearStencil() {
        return 0;
    }

    /**
     * 返回兼容域 {@code GL_STENCIL_CLEAR_VALUE} 当前是否已知。
     */
    default boolean isLegacyClearStencilKnown() {
        return false;
    }

    default boolean isLegacyColorMaskKnown() {
        return true;
    }

    default boolean legacyColorMaskRed() {
        return true;
    }

    default boolean legacyColorMaskGreen() {
        return true;
    }

    default boolean legacyColorMaskBlue() {
        return true;
    }

    default boolean legacyColorMaskAlpha() {
        return true;
    }

    boolean isLegacyFogEnabled();

    boolean isLegacyTexEnvDefault();

    /**
     * 返回兼容域按纹理单元记录的 {@code GL_TEXTURE_ENV} 非默认位图（位 {@code i} 为 1 表示单元 {@code i} 非默认）。
     */
    default int legacyTexEnvNonDefaultMask() {
        return isLegacyTexEnvDefault() ? 0 : 1;
    }

    /**
     * 返回兼容域按纹理单元记录的 {@code GL_TEXTURE_ENV} 已知位图（位 {@code i} 为 1 表示单元 {@code i} 状态已知）。
     */
    default int legacyTexEnvKnownMask() {
        return (1 << MAX_TRACKED_TEX_UNITS) - 1;
    }

    /**
     * 返回兼容域 {@code GL_TEXTURE_ENV} 追踪状态是否全部单元已知。
     */
    default boolean isLegacyTexEnvKnown() {
        final int allMask = (1 << MAX_TRACKED_TEX_UNITS) - 1;
        return (legacyTexEnvKnownMask() & allMask) == allMask;
    }

    int legacyMatrixMode();

    default boolean isLegacyMatrixModeKnown() {
        return true;
    }

    /**
     * 创建基于给定 {@link GlBackend} 的状态跟踪器实例。
     */
    static GlStateTracker create(final GlBackend backend) {
        return new GlStateTrackerImpl(backend);
    }

}
