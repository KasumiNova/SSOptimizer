package github.kasuminova.flare2d;

import github.kasuminova.flare2d.state.AlphaTestMode;
import github.kasuminova.flare2d.state.BlendMode;
import github.kasuminova.flare2d.state.GlExecutionDomain;
import github.kasuminova.flare2d.state.CompareFunc;
import github.kasuminova.flare2d.state.GlStateTracker;
import github.kasuminova.flare2d.state.StencilMode;
import github.kasuminova.flare2d.state.StencilOp;
import github.kasuminova.flare2d.state.StencilState;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL31;
import org.lwjgl.opengl.GL43;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class GlStateTrackerTest {

    @Test
    void minimalDiffTransitionsAndExactDirtyBitRestoration() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        // 建立兼容域基线，并同步到模拟后端。
        tracker.onLegacyUseProgram(5);
        backend.currentProgram = 5;
        tracker.onLegacyBindVao(0);
        backend.currentVao = 0;
        tracker.onLegacyBindBuffer(GL15.GL_ARRAY_BUFFER, 42);
        backend.currentArrayBuffer = 42;
        tracker.onLegacyBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 99);
        backend.currentVao0ElementArrayBuffer = 99;
        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE2);
        backend.currentActiveTextureUnit = GL13.GL_TEXTURE2;
        tracker.onLegacyBindTexture2d(302);
        backend.boundTex2d[2] = 302;
        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE0);
        backend.currentActiveTextureUnit = GL13.GL_TEXTURE0;
        tracker.onLegacyBindTexture2d(300);
        backend.boundTex2d[0] = 300;
        tracker.onLegacyEnable(GL11.GL_BLEND);
        backend.blendEnabled = true;
        tracker.onLegacyBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
        backend.blendSrcRgb = GL11.GL_SRC_ALPHA;
        backend.blendDstRgb = GL11.GL_ONE_MINUS_SRC_ALPHA;
        backend.blendSrcAlpha = GL11.GL_ONE;
        backend.blendDstAlpha = GL11.GL_ZERO;
        tracker.onLegacyBlendEquation(GL14.GL_FUNC_ADD);
        backend.blendEqRgb = GL14.GL_FUNC_ADD;
        backend.blendEqAlpha = GL14.GL_FUNC_ADD;
        tracker.onLegacyEnable(GL11.GL_STENCIL_TEST);
        backend.stencilEnabled = true;
        tracker.onLegacyEnable(GL11.GL_ALPHA_TEST);
        backend.alphaTestEnabled = true;
        tracker.onLegacyAlphaFunc(GL11.GL_GREATER, 0.5f);
        backend.alphaFunc = GL11.GL_GREATER;
        backend.alphaRef = 0.5f;
        tracker.onLegacyColorMask(true, false, true, true);
        backend.colorMaskR = true;
        backend.colorMaskG = false;
        backend.colorMaskB = true;
        backend.colorMaskA = true;
        backend.clearCallLog();

        // 已在 LEGACY 时 ensureLegacy 不产生任何 GL 调用。
        tracker.ensureLegacy();
        assertTrue(backend.calls.isEmpty());
        assertEquals(GlExecutionDomain.LEGACY, tracker.domain());

        // 切入 MODERN：修改 program、vao、arrayBuffer、纹理单元 0 与 2、blend、stencil、alphaTest。
        tracker.onModernArrayBufferBound(777);
        backend.currentArrayBuffer = 777;
        tracker.enterModern(
                20,
                11,
                BlendMode.ADDITIVE,
                StencilMode.DISABLED,
                AlphaTestMode.NOT_EQUAL_ZERO,
                new int[]{500, 0, 502},
                3
        );
        assertEquals(GlExecutionDomain.MODERN, tracker.domain());
        assertTrue(tracker.hasDirtyModernState());
        assertEquals(20, backend.currentProgram);
        assertEquals(11, backend.currentVao);
        assertEquals(500, backend.boundTex2d[0]);
        assertEquals(0, backend.boundTex2d[1]);
        assertEquals(502, backend.boundTex2d[2]);
        assertFalse(backend.stencilEnabled);
        assertTrue(backend.alphaTestEnabled);
        assertEquals(GL11.GL_NOTEQUAL, backend.alphaFunc);
        assertEquals(0.0f, backend.alphaRef);

        // 相同参数再次 enterModern 应发出 0 次后端调用（最小差异）。
        backend.clearCallLog();
        tracker.enterModern(
                20,
                11,
                BlendMode.ADDITIVE,
                StencilMode.DISABLED,
                AlphaTestMode.NOT_EQUAL_ZERO,
                new int[]{500, 0, 502},
                3
        );
        assertTrue(backend.calls.isEmpty());

        // 在同一 MODERN 会话内仅切换纹理单元 2 与混合模式，且切回 Stencil INHERIT。
        tracker.enterModern(
                20,
                11,
                BlendMode.ALPHA,
                StencilMode.INHERIT,
                AlphaTestMode.NOT_EQUAL_ZERO,
                new int[]{500, 0, 602},
                3
        );
        assertFalse(backend.calls.stream().anyMatch(c -> c.startsWith("useProgram:")));
        assertFalse(backend.calls.stream().anyMatch(c -> c.startsWith("bindVertexArray:")));
        assertTrue(backend.stencilEnabled);
        assertEquals(602, backend.boundTex2d[2]);

        // 还原回 LEGACY：所有被污染的状态必须精确恢复，未触碰的 colorMask 与纹理单元 1 不应被冗余还原。
        backend.clearCallLog();
        tracker.ensureLegacy();
        assertEquals(GlExecutionDomain.LEGACY, tracker.domain());
        assertFalse(tracker.hasDirtyModernState());
        assertEquals(5, backend.currentProgram);
        assertEquals(0, backend.currentVao);
        assertEquals(42, backend.currentArrayBuffer);
        assertEquals(GL13.GL_TEXTURE0, backend.currentActiveTextureUnit);
        assertEquals(300, backend.boundTex2d[0]);
        assertEquals(0, backend.boundTex2d[1]);
        assertEquals(302, backend.boundTex2d[2]);
        assertTrue(backend.blendEnabled);
        assertEquals(GL11.GL_SRC_ALPHA, backend.blendSrcRgb);
        assertEquals(GL11.GL_ONE_MINUS_SRC_ALPHA, backend.blendDstRgb);
        assertEquals(GL11.GL_ONE, backend.blendSrcAlpha);
        assertEquals(GL11.GL_ZERO, backend.blendDstAlpha);
        assertTrue(backend.stencilEnabled);
        assertTrue(backend.alphaTestEnabled);
        assertEquals(GL11.GL_GREATER, backend.alphaFunc);
        assertEquals(0.5f, backend.alphaRef);
        assertFalse(backend.calls.stream().anyMatch(c -> c.startsWith("colorMask:")));
        assertFalse(backend.calls.stream().anyMatch(c -> c.equals("activeTexture:1")));

        // 验证还原顺序：纹理单元先于 VAO 和 Program 还原。
        final int texRestoreIdx = backend.calls.indexOf("bindTexture2d:300");
        final int vaoRestoreIdx = backend.calls.indexOf("bindVertexArray:0");
        final int arrayBufRestoreIdx = backend.calls.indexOf("bindBuffer:" + GL15.GL_ARRAY_BUFFER + ":42");
        final int progRestoreIdx = backend.calls.indexOf("useProgram:5");
        assertTrue(texRestoreIdx >= 0 && vaoRestoreIdx > texRestoreIdx);
        assertTrue(arrayBufRestoreIdx > vaoRestoreIdx);
        assertTrue(progRestoreIdx > arrayBufRestoreIdx);
    }

    @Test
    void invalidateUnknownForcesReemitAndLimitsTextureSlotsUntilContextRecreated() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        assertEquals(8, tracker.availableTextureSlots(8));

        tracker.invalidateLegacyUnknown();
        assertEquals(1, tracker.availableTextureSlots(8));
        assertFalse(tracker.isLegacyTexture2dKnown(0));
        assertFalse(tracker.isLegacyTexture2dKnown(1));

        // 即使目标值为默认值 0 / DISABLED，未知态下会先读取驱动真实基线；驱动真实值若非目标值则下发切换。
        backend.currentProgram = 7;
        backend.currentVao = 3;
        backend.blendEnabled = true;
        backend.stencilEnabled = true;
        backend.alphaTestEnabled = true;
        backend.boundTex2d[0] = 55;
        tracker.enterModern(0, 0, BlendMode.DISABLED, StencilMode.DISABLED, AlphaTestMode.DISABLED, new int[]{0}, 1);
        assertTrue(backend.calls.contains("useProgram:0"));
        assertTrue(backend.calls.contains("bindVertexArray:0"));
        assertTrue(backend.calls.contains("disable:" + GL11.GL_BLEND));
        assertTrue(backend.calls.contains("disable:" + GL11.GL_STENCIL_TEST));
        assertTrue(backend.calls.contains("disable:" + GL11.GL_ALPHA_TEST));
        assertTrue(backend.calls.contains("bindTexture2d:0"));

        // 退出现代域后必须精确恢复驱动原本的权威值，而不是错误写回 0 / false。
        tracker.ensureLegacy();
        assertEquals(7, backend.currentProgram);
        assertEquals(3, backend.currentVao);
        assertTrue(backend.blendEnabled);
        assertTrue(backend.stencilEnabled);
        assertTrue(backend.alphaTestEnabled);
        assertEquals(55, backend.boundTex2d[0]);

        // 上下文重建后应重置为全部已知的初始态。
        tracker.onContextRecreated();
        assertEquals(GlExecutionDomain.LEGACY, tracker.domain());
        assertFalse(tracker.hasDirtyModernState());
        assertEquals(16, tracker.availableTextureSlots(16));
        assertTrue(tracker.isLegacyTexture2dKnown(0));
        assertTrue(tracker.isLegacyTexture2dKnown(15));
    }

    @Test
    void unknownLegacyStateReadsAuthoritativeDriverValuesBeforeOverwrite() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        // 模拟外部原生操作在驱动中留下了非默认状态，同时使 tracker 全部失效为 unknown。
        backend.currentProgram = 19;
        backend.currentVao = 6;
        backend.blendEnabled = true;
        backend.blendSrcRgb = GL11.GL_DST_COLOR;
        backend.blendDstRgb = GL11.GL_SRC_COLOR;
        backend.blendSrcAlpha = GL11.GL_SRC_ALPHA;
        backend.blendDstAlpha = GL11.GL_ONE;
        backend.blendEqRgb = GL14.GL_FUNC_SUBTRACT;
        backend.blendEqAlpha = GL14.GL_FUNC_REVERSE_SUBTRACT;
        backend.alphaTestEnabled = true;
        backend.alphaFunc = GL11.GL_LESS;
        backend.alphaRef = 0.25f;
        backend.stencilEnabled = true;
        backend.colorMaskR = false;
        backend.colorMaskG = true;
        backend.colorMaskB = false;
        backend.colorMaskA = false;
        backend.currentActiveTextureUnit = GL13.GL_TEXTURE0;
        backend.boundTex2d[0] = 77;

        // 标为未知后，未知活跃纹理单元上的 onLegacyBindTexture2d 不能保留 bit 0。
        tracker.invalidateLegacyUnknown();
        tracker.onLegacyBindTexture2dUnit(0, 88);
        assertTrue(tracker.isLegacyTexture2dKnown(0));
        tracker.onLegacyBindTexture2d(99);
        assertFalse(tracker.isLegacyTexture2dKnown(0));

        // 进入现代域并覆盖状态前，tracker 必须按需读取驱动权威基线，而非假定为 0/false。
        tracker.enterModern(
                30,
                12,
                BlendMode.ADDITIVE,
                StencilMode.DISABLED,
                AlphaTestMode.NOT_EQUAL_ZERO,
                new int[]{400},
                1
        );
        tracker.captureLegacyColorMaskIfUnknown();
        tracker.onModernColorMaskChanged(false, false, true, true);
        backend.colorMaskR = false;
        backend.colorMaskG = false;
        backend.colorMaskB = true;
        backend.colorMaskA = true;

        // 切回 INHERIT 时应还原为进入现代域前从驱动读取到的权威基线（stencil=true, alpha=LESS 0.25）。
        tracker.enterModern(
                30,
                12,
                BlendMode.ADDITIVE,
                StencilMode.INHERIT,
                AlphaTestMode.INHERIT,
                new int[]{400},
                1
        );
        assertTrue(backend.stencilEnabled);
        assertTrue(backend.alphaTestEnabled);
        assertEquals(GL11.GL_LESS, backend.alphaFunc);
        assertEquals(0.25f, backend.alphaRef);

        // 再次覆盖后退出现代域，全部脏状态必须精确还原回驱动原本的权威值。
        tracker.enterModern(
                30,
                12,
                new BlendMode(true, GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL14.GL_MAX, GL14.GL_MIN),
                StencilMode.DISABLED,
                AlphaTestMode.NOT_EQUAL_ZERO,
                new int[]{400},
                1
        );
        tracker.ensureLegacy();

        assertEquals(GlExecutionDomain.LEGACY, tracker.domain());
        assertEquals(19, backend.currentProgram);
        assertEquals(6, backend.currentVao);
        assertEquals(77, backend.boundTex2d[0]);
        assertTrue(backend.blendEnabled);
        assertEquals(GL11.GL_DST_COLOR, backend.blendSrcRgb);
        assertEquals(GL11.GL_SRC_COLOR, backend.blendDstRgb);
        assertEquals(GL11.GL_SRC_ALPHA, backend.blendSrcAlpha);
        assertEquals(GL11.GL_ONE, backend.blendDstAlpha);
        assertEquals(GL14.GL_FUNC_SUBTRACT, backend.blendEqRgb);
        assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, backend.blendEqAlpha);
        assertTrue(backend.alphaTestEnabled);
        assertEquals(GL11.GL_LESS, backend.alphaFunc);
        assertEquals(0.25f, backend.alphaRef);
        assertTrue(backend.stencilEnabled);
        assertFalse(backend.colorMaskR);
        assertTrue(backend.colorMaskG);
        assertFalse(backend.colorMaskB);
        assertFalse(backend.colorMaskA);
    }

    @Test
    void captureHelpersSampleWithoutChangingDomainOrCurrentBindingsAndEnsureLegacyPreservesUnknownOrigin() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        backend.currentVao = 7;
        backend.currentVao0ElementArrayBuffer = 91;
        backend.currentActiveTextureUnit = GL13.GL_TEXTURE3;
        backend.boundTex2d[0] = 44;
        backend.boundTex2d[3] = 88;
        tracker.invalidateLegacyUnknown();
        backend.clearCallLog();

        // 在 LEGACY 域下采样 VAO 0 EBO 与 TEXTURE0 绑定，不得切入 MODERN 域也不得污染当前 VAO 与活跃纹理单元。
        tracker.captureLegacyVao0ElementArrayBufferIfUnknown();
        assertEquals(GlExecutionDomain.LEGACY, tracker.domain());
        assertEquals(7, backend.currentVao);
        assertEquals(91, tracker.legacyVao0ElementArrayBuffer());

        tracker.captureLegacyTexture2dIfUnknown(0);
        assertEquals(GlExecutionDomain.LEGACY, tracker.domain());
        assertEquals(GL13.GL_TEXTURE3, backend.currentActiveTextureUnit);
        assertEquals(44, tracker.legacyBoundTexture2d(0));

        // 即使跳过 enterModern 直接通知现代域脏位，ensureLegacy 切单元/切 VAO 0 前也必须先捕获权威基线再还原。
        tracker.invalidateLegacyUnknown();
        tracker.onModernTexture2dBound(0, 500);
        backend.boundTex2d[0] = 500;
        tracker.onModernVao0ElementArrayBufferBound(600);
        backend.currentVao0ElementArrayBuffer = 600;
        tracker.ensureLegacy();
        assertEquals(GL13.GL_TEXTURE3, backend.currentActiveTextureUnit);
        assertEquals(7, backend.currentVao);
    }

    @Test
    void inheritsBlendEquationRestoresVao0EboAndCommitsModernLegacyUpdates() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        // 建立兼容域基线：自定义混合方程 REVERSE_SUBTRACT、非 0 VAO、VAO 0 上的旧 EBO、TEXTURE0=100、TEXTURE1=101、GL_BLEND 开启。
        tracker.onLegacyBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 77);
        backend.currentVao0ElementArrayBuffer = 77;
        tracker.onLegacyBindVao(9);
        backend.currentVao = 9;
        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE1);
        tracker.onLegacyBindTexture2d(101);
        backend.boundTex2d[1] = 101;
        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE0);
        tracker.onLegacyBindTexture2d(100);
        backend.boundTex2d[0] = 100;
        tracker.onLegacyEnable(GL11.GL_BLEND);
        backend.blendEnabled = true;
        tracker.onLegacyBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        backend.blendSrcRgb = GL11.GL_SRC_ALPHA;
        backend.blendDstRgb = GL11.GL_ONE_MINUS_SRC_ALPHA;
        backend.blendSrcAlpha = GL11.GL_SRC_ALPHA;
        backend.blendDstAlpha = GL11.GL_ONE_MINUS_SRC_ALPHA;
        tracker.onLegacyBlendEquation(GL14.GL_FUNC_REVERSE_SUBTRACT);
        backend.blendEqRgb = GL14.GL_FUNC_REVERSE_SUBTRACT;
        backend.blendEqAlpha = GL14.GL_FUNC_REVERSE_SUBTRACT;
        backend.clearCallLog();

        // 现代域使用继承混合方程的模式，且仅槽位 0 与原值相同、槽位 1 绑定新纹理 201。
        tracker.enterModern(
                20,
                11,
                BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE),
                StencilMode.INHERIT,
                AlphaTestMode.INHERIT,
                new int[]{100, 201},
                2
        );
        assertFalse(backend.calls.stream().anyMatch(c -> c.startsWith("blendEquationSeparate:")));
        assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, backend.blendEqRgb);
        assertEquals(201, backend.boundTex2d[1]);

        // 现代域提交退出后的兼容基线：TEXTURE0 变为 201、GL_BLEND 关闭、blendFunc 保留 (SRC_ALPHA, ONE)。
        tracker.onLegacyBindTexture2dUnit(0, 201);
        tracker.onLegacyDisable(GL11.GL_BLEND);
        tracker.onLegacyBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        backend.clearCallLog();

        tracker.ensureLegacy();
        assertEquals(GlExecutionDomain.LEGACY, tracker.domain());
        assertEquals(201, backend.boundTex2d[0]);
        assertEquals(101, backend.boundTex2d[1]);
        assertEquals(GL13.GL_TEXTURE0, backend.currentActiveTextureUnit);
        assertFalse(backend.blendEnabled);
        assertEquals(GL11.GL_SRC_ALPHA, backend.blendSrcRgb);
        assertEquals(GL11.GL_ONE, backend.blendDstRgb);
        assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, backend.blendEqRgb);
        assertFalse(backend.calls.stream().anyMatch(c -> c.startsWith("blendFuncSeparate:")));
        assertFalse(backend.calls.stream().anyMatch(c -> c.startsWith("blendEquationSeparate:")));
        assertEquals(9, backend.currentVao);

        // 验证 VAO 0 的 EBO 恢复顺序：切回 VAO 0 恢复 EBO 77 后，再切回外部 VAO 9。
        backend.clearCallLog();
        tracker.onModernVaoBound(0);
        backend.currentVao = 0;
        tracker.onModernVao0ElementArrayBufferBound(555);
        backend.currentVao0ElementArrayBuffer = 555;
        tracker.ensureLegacy();
        assertEquals(77, backend.currentVao0ElementArrayBuffer);
        assertEquals(9, backend.currentVao);
        final int eboRestoreIdx = backend.calls.indexOf("bindBuffer:" + GL15.GL_ELEMENT_ARRAY_BUFFER + ":77");
        final int vaoRestoreIdx = backend.calls.indexOf("bindVertexArray:9");
        assertTrue(eboRestoreIdx >= 0 && vaoRestoreIdx > eboRestoreIdx);

        // 细粒度单单元失效与删除纹理/VAO/Buffer 状态机验证。
        tracker.invalidateLegacyTexture2dUnit(2);
        assertEquals(2, tracker.availableTextureSlots(8));
        tracker.onLegacyBindTexture2dUnit(2, 300);
        assertEquals(8, tracker.availableTextureSlots(8));
        tracker.onLegacyDeleteTexture2d(300);
        assertEquals(0, tracker.legacyBoundTexture2d(2));
        tracker.onLegacyDeleteVao(9);
        assertEquals(0, tracker.legacyVao());
        tracker.onLegacyDeleteBuffer(77);
        assertEquals(0, tracker.legacyVao0ElementArrayBuffer());

        // BlendMode 禁止仅单侧使用 INHERIT_EQUATION。
        assertThrows(IllegalArgumentException.class, () -> new BlendMode(
                true, GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                BlendMode.INHERIT_EQUATION, GL14.GL_FUNC_ADD));
        assertThrows(IllegalArgumentException.class, () -> new BlendMode(
                true, GL11.GL_SRC_ALPHA, GL11.GL_ONE, GL11.GL_SRC_ALPHA, GL11.GL_ONE,
                GL14.GL_FUNC_ADD, BlendMode.INHERIT_EQUATION));

        // invalidateModernBindings 强制还原已被前序现代调用绑定的非零 program/vao/arrayBuffer。
        tracker.onLegacyUseProgram(0);
        backend.currentProgram = 0;
        tracker.onLegacyBindVao(0);
        backend.currentVao = 0;
        tracker.onLegacyBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        backend.currentArrayBuffer = 0;
        tracker.enterModern(40, 15, null, StencilMode.INHERIT, AlphaTestMode.INHERIT, null, 0);
        backend.currentArrayBuffer = 888;
        tracker.invalidateModernBindings();
        tracker.ensureLegacy();
        assertEquals(0, backend.currentProgram);
        assertEquals(0, backend.currentVao);
        assertEquals(0, backend.currentArrayBuffer);
    }

    @Test
    void tracksPerUnitTexture2dEnableAndFixedPipelineModernScopeWithoutRedundantCalls() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        // 兼容域初始状态：TEXTURE0 已开启 TEXTURE_2D、绑纹理 100，BLEND 已开启为 ADDITIVE，VAO 0，VBO 0，EBO 0。
        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE0);
        tracker.onLegacyEnable(GL11.GL_TEXTURE_2D);
        backend.tex2dEnabled[0] = true;
        tracker.onLegacyBindTexture2d(100);
        backend.boundTex2d[0] = 100;
        tracker.onLegacyEnable(GL11.GL_BLEND);
        backend.blendEnabled = true;
        tracker.onLegacyBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);
        backend.blendSrcRgb = GL11.GL_SRC_ALPHA;
        backend.blendDstRgb = GL11.GL_ONE;
        backend.blendSrcAlpha = GL11.GL_SRC_ALPHA;
        backend.blendDstAlpha = GL11.GL_ONE;
        backend.clearCallLog();

        // 热路径：目标状态与兼容域完全一致时，不应发出任何多余 GL 调用。
        tracker.setModernVao(0);
        tracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
        tracker.setModernTexture2dEnabled(0, true);
        tracker.setModernBlend(BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE));
        assertTrue(backend.calls.isEmpty());
        assertFalse(tracker.hasDirtyModernState());

        // 若原生侧最后绑定的纹理与兼容域一致，且标脏后更新为同值，则 ensureLegacy 只还原缓冲不重绑纹理。
        tracker.invalidateModernTexture2d(0);
        tracker.invalidateModernVao0Buffers();
        tracker.onModernTexture2dBound(0, 100);
        tracker.ensureLegacy();
        assertFalse(backend.calls.stream().anyMatch(c -> c.startsWith("bindTexture2d:")));
        assertTrue(backend.calls.contains("bindBuffer:" + GL15.GL_ARRAY_BUFFER + ":0"));
        assertTrue(backend.calls.contains("bindBuffer:" + GL15.GL_ELEMENT_ARRAY_BUFFER + ":0"));
        assertFalse(backend.calls.stream().anyMatch(c -> c.startsWith("useProgram:")));

        // 切至非默认兼容基线：非 0 VAO、非 0 VBO/EBO、活跃单元 TEXTURE2、TEXTURE0 关闭 TEXTURE_2D、自定义混合方程。
        tracker.onLegacyBindBuffer(GL15.GL_ARRAY_BUFFER, 33);
        backend.currentArrayBuffer = 33;
        tracker.onLegacyBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, 44);
        backend.currentVao0ElementArrayBuffer = 44;
        tracker.onLegacyBindVao(7);
        backend.currentVao = 7;
        tracker.onLegacyDisable(GL11.GL_TEXTURE_2D);
        backend.tex2dEnabled[0] = false;
        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE2);
        backend.currentActiveTextureUnit = GL13.GL_TEXTURE2;
        tracker.onLegacyEnable(GL11.GL_TEXTURE_2D);
        backend.tex2dEnabled[2] = true;
        tracker.onLegacyDisable(GL11.GL_BLEND);
        backend.blendEnabled = false;
        tracker.onLegacyBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        backend.blendSrcRgb = GL11.GL_SRC_ALPHA;
        backend.blendDstRgb = GL11.GL_ONE_MINUS_SRC_ALPHA;
        backend.blendSrcAlpha = GL11.GL_SRC_ALPHA;
        backend.blendDstAlpha = GL11.GL_ONE_MINUS_SRC_ALPHA;
        tracker.onLegacyBlendEquation(GL14.GL_FUNC_SUBTRACT);
        backend.blendEqRgb = GL14.GL_FUNC_SUBTRACT;
        backend.blendEqAlpha = GL14.GL_FUNC_SUBTRACT;
        backend.clearCallLog();

        tracker.setModernVao(0);
        tracker.setModernActiveTextureUnit(GL13.GL_TEXTURE0);
        tracker.setModernTexture2dEnabled(0, true);
        tracker.setModernBlend(BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE));
        tracker.invalidateModernTexture2d(0);
        tracker.invalidateModernVao0Buffers();
        backend.boundTex2d[0] = 250;
        backend.currentArrayBuffer = 900;
        backend.currentVao0ElementArrayBuffer = 901;

        assertTrue(backend.tex2dEnabled[0]);
        assertTrue(backend.tex2dEnabled[2]);
        assertTrue(backend.blendEnabled);
        assertEquals(GL11.GL_SRC_ALPHA, backend.blendSrcRgb);
        assertEquals(GL11.GL_ONE, backend.blendDstRgb);
        assertEquals(GL14.GL_FUNC_SUBTRACT, backend.blendEqRgb);
        assertEquals(0, backend.currentVao);

        backend.clearCallLog();
        tracker.ensureLegacy();
        assertEquals(GlExecutionDomain.LEGACY, tracker.domain());
        assertFalse(tracker.hasDirtyModernState());
        assertFalse(backend.tex2dEnabled[0]);
        assertTrue(backend.tex2dEnabled[2]);
        assertEquals(100, backend.boundTex2d[0]);
        assertEquals(GL13.GL_TEXTURE2, backend.currentActiveTextureUnit);
        assertEquals(44, backend.currentVao0ElementArrayBuffer);
        assertEquals(7, backend.currentVao);
        assertEquals(33, backend.currentArrayBuffer);
        assertFalse(backend.blendEnabled);
        assertEquals(GL11.GL_SRC_ALPHA, backend.blendSrcRgb);
        assertEquals(GL11.GL_ONE_MINUS_SRC_ALPHA, backend.blendDstRgb);
        assertEquals(GL14.GL_FUNC_SUBTRACT, backend.blendEqRgb);

        // 未知态与单单元失效验证。
        tracker.invalidateLegacyTexture2dEnable(0);
        assertFalse(tracker.isLegacyTexture2dEnableKnown(0));
        assertTrue(tracker.isLegacyTexture2dEnableKnown(2));
        tracker.onLegacyTexture2dEnabled(0, true);
        assertTrue(tracker.isLegacyTexture2dEnableKnown(0));
        assertTrue(tracker.isLegacyTexture2dEnabled(0));
        tracker.invalidateLegacyActiveTextureUnit();
        tracker.onLegacyBindTexture2d(555);
        assertFalse(tracker.isLegacyTexture2dKnown(0));
        assertTrue(tracker.isLegacyTexture2dEnableKnown(0));
        assertTrue(tracker.isLegacyTexture2dEnableKnown(2));

        tracker.onLegacyEnable(GL11.GL_TEXTURE_2D);
        assertFalse(tracker.isLegacyTexture2dEnableKnown(0));
        assertFalse(tracker.isLegacyTexture2dEnableKnown(2));
        tracker.onContextRecreated();
        assertTrue(tracker.isLegacyTexture2dEnableKnown(0));
        assertFalse(tracker.isLegacyTexture2dEnabled(0));

        // StencilMode.ENABLED 在现代域开启模板测试并在切回兼容域时精确还原。
        tracker.onLegacyDisable(GL11.GL_STENCIL_TEST);
        tracker.enterModern(10, 2, BlendMode.DISABLED, StencilMode.ENABLED, AlphaTestMode.INHERIT, null, 0);
        assertTrue(backend.stencilEnabled);
        tracker.enterModern(10, 2, BlendMode.DISABLED, StencilMode.DISABLED, AlphaTestMode.INHERIT, null, 0);
        assertFalse(backend.stencilEnabled);
        tracker.enterModern(10, 2, BlendMode.DISABLED, StencilMode.ENABLED, AlphaTestMode.INHERIT, null, 0);
        assertTrue(backend.stencilEnabled);
        tracker.ensureLegacy();
        assertFalse(backend.stencilEnabled);
    }

    @Test
    void tracksLegacyFramebufferUniformAndShaderStorageBindings() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        assertTrue(tracker.isLegacyDrawFramebufferKnown());
        assertTrue(tracker.isLegacyReadFramebufferKnown());
        assertTrue(tracker.isLegacyUniformBufferKnown());
        assertTrue(tracker.isLegacyShaderStorageBufferKnown());
        assertEquals(0, tracker.legacyDrawFramebuffer());
        assertEquals(0, tracker.legacyReadFramebuffer());
        assertEquals(0, tracker.legacyUniformBuffer());
        assertEquals(0, tracker.legacyShaderStorageBuffer());

        tracker.onLegacyBindFramebuffer(GL30.GL_FRAMEBUFFER, 12);
        assertEquals(12, tracker.legacyDrawFramebuffer());
        assertEquals(12, tracker.legacyReadFramebuffer());

        tracker.onLegacyBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 21);
        assertEquals(21, tracker.legacyDrawFramebuffer());
        assertEquals(12, tracker.legacyReadFramebuffer());

        tracker.onLegacyBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 34);
        assertEquals(21, tracker.legacyDrawFramebuffer());
        assertEquals(34, tracker.legacyReadFramebuffer());

        tracker.onLegacyDeleteFramebuffer(0);
        assertEquals(21, tracker.legacyDrawFramebuffer());
        assertEquals(34, tracker.legacyReadFramebuffer());

        tracker.onLegacyDeleteFramebuffer(21);
        assertEquals(0, tracker.legacyDrawFramebuffer());
        assertEquals(34, tracker.legacyReadFramebuffer());

        tracker.onLegacyBindFramebuffer(GL30.GL_FRAMEBUFFER, 34);
        tracker.onLegacyDeleteFramebuffer(34);
        assertEquals(0, tracker.legacyDrawFramebuffer());
        assertEquals(0, tracker.legacyReadFramebuffer());

        tracker.onLegacyBindBuffer(GL31.GL_UNIFORM_BUFFER, 55);
        tracker.onLegacyBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 66);
        assertEquals(55, tracker.legacyUniformBuffer());
        assertEquals(66, tracker.legacyShaderStorageBuffer());

        tracker.onLegacyDeleteBuffer(0);
        assertEquals(55, tracker.legacyUniformBuffer());
        assertEquals(66, tracker.legacyShaderStorageBuffer());

        tracker.onLegacyDeleteBuffer(55);
        assertEquals(0, tracker.legacyUniformBuffer());
        assertEquals(66, tracker.legacyShaderStorageBuffer());

        tracker.onLegacyBindBuffer(GL31.GL_UNIFORM_BUFFER, 66);
        tracker.onLegacyDeleteBuffer(66);
        assertEquals(0, tracker.legacyUniformBuffer());
        assertEquals(0, tracker.legacyShaderStorageBuffer());

        tracker.onLegacyBindFramebuffer(GL30.GL_FRAMEBUFFER, 7);
        tracker.onLegacyBindBuffer(GL31.GL_UNIFORM_BUFFER, 8);
        tracker.onLegacyBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 9);
        tracker.invalidateLegacyUnknown();
        assertFalse(tracker.isLegacyDrawFramebufferKnown());
        assertFalse(tracker.isLegacyReadFramebufferKnown());
        assertFalse(tracker.isLegacyUniformBufferKnown());
        assertFalse(tracker.isLegacyShaderStorageBufferKnown());

        tracker.onLegacyDeleteFramebuffer(7);
        tracker.onLegacyDeleteBuffer(8);
        tracker.onLegacyDeleteBuffer(9);
        assertFalse(tracker.isLegacyDrawFramebufferKnown());
        assertFalse(tracker.isLegacyReadFramebufferKnown());
        assertFalse(tracker.isLegacyUniformBufferKnown());
        assertFalse(tracker.isLegacyShaderStorageBufferKnown());

        tracker.onLegacyBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, 15);
        assertTrue(tracker.isLegacyDrawFramebufferKnown());
        assertFalse(tracker.isLegacyReadFramebufferKnown());
        assertEquals(15, tracker.legacyDrawFramebuffer());

        tracker.onLegacyBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 16);
        assertTrue(tracker.isLegacyReadFramebufferKnown());
        assertEquals(16, tracker.legacyReadFramebuffer());

        tracker.onLegacyBindBuffer(GL31.GL_UNIFORM_BUFFER, 17);
        assertTrue(tracker.isLegacyUniformBufferKnown());
        assertFalse(tracker.isLegacyShaderStorageBufferKnown());
        assertEquals(17, tracker.legacyUniformBuffer());

        tracker.onLegacyBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 18);
        assertTrue(tracker.isLegacyShaderStorageBufferKnown());
        assertEquals(18, tracker.legacyShaderStorageBuffer());

        tracker.invalidateLegacyUnknown();
        tracker.onContextRecreated();
        assertTrue(tracker.isLegacyDrawFramebufferKnown());
        assertTrue(tracker.isLegacyReadFramebufferKnown());
        assertTrue(tracker.isLegacyUniformBufferKnown());
        assertTrue(tracker.isLegacyShaderStorageBufferKnown());
        assertEquals(0, tracker.legacyDrawFramebuffer());
        assertEquals(0, tracker.legacyReadFramebuffer());
        assertEquals(0, tracker.legacyUniformBuffer());
        assertEquals(0, tracker.legacyShaderStorageBuffer());
    }

    @Test
    void restoresSeparateFrontAndBackStencilParametersOnInheritAndEnsureLegacy() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.stencilMaskSeparate(GL11.GL_FRONT, 0x55);
        backend.stencilMaskSeparate(GL11.GL_BACK, 0xAA);
        backend.stencilFuncSeparate(GL11.GL_FRONT, GL11.GL_EQUAL, 3, 0x0F);
        backend.stencilFuncSeparate(GL11.GL_BACK, GL11.GL_NOTEQUAL, 7, 0xF0);
        backend.stencilOpSeparate(GL11.GL_FRONT, GL11.GL_ZERO, GL11.GL_REPLACE, GL11.GL_INCR);
        backend.stencilOpSeparate(GL11.GL_BACK, GL11.GL_INVERT, GL11.GL_DECR, GL11.GL_KEEP);

        final GlStateTracker tracker = GlStateTracker.create(backend);
        tracker.enterModern(
                10,
                20,
                BlendMode.ALPHA,
                github.kasuminova.flare2d.state.StencilState.enabled(
                        github.kasuminova.flare2d.state.CompareFunc.ALWAYS,
                        1,
                        0xFF,
                        0xFF,
                        github.kasuminova.flare2d.state.StencilOp.KEEP,
                        github.kasuminova.flare2d.state.StencilOp.KEEP,
                        github.kasuminova.flare2d.state.StencilOp.KEEP
                ),
                null,
                AlphaTestMode.INHERIT,
                null,
                0
        );
        assertEquals(0xFF, backend.stencilWriteMask);
        assertEquals(0xFF, backend.stencilBackWriteMask);
        assertEquals(GL11.GL_ALWAYS, backend.stencilFunc);
        assertEquals(GL11.GL_ALWAYS, backend.stencilBackFunc);

        tracker.enterModern(
                10,
                20,
                BlendMode.ALPHA,
                github.kasuminova.flare2d.state.StencilState.INHERIT,
                null,
                AlphaTestMode.INHERIT,
                null,
                0
        );
        assertEquals(0x55, backend.stencilWriteMask);
        assertEquals(0xAA, backend.stencilBackWriteMask);
        assertEquals(GL11.GL_EQUAL, backend.stencilFunc);
        assertEquals(3, backend.stencilRef);
        assertEquals(0x0F, backend.stencilValueMask);
        assertEquals(GL11.GL_NOTEQUAL, backend.stencilBackFunc);
        assertEquals(7, backend.stencilBackRef);
        assertEquals(0xF0, backend.stencilBackValueMask);
        assertEquals(GL11.GL_ZERO, backend.stencilFail);
        assertEquals(GL11.GL_REPLACE, backend.stencilDepthFail);
        assertEquals(GL11.GL_INCR, backend.stencilPass);
        assertEquals(GL11.GL_INVERT, backend.stencilBackFail);
        assertEquals(GL11.GL_DECR, backend.stencilBackDepthFail);
        assertEquals(GL11.GL_KEEP, backend.stencilBackPass);

        tracker.ensureLegacy();
        assertEquals(0x55, backend.stencilWriteMask);
        assertEquals(0xAA, backend.stencilBackWriteMask);
        assertEquals(GL11.GL_EQUAL, backend.stencilFunc);
        assertEquals(GL11.GL_NOTEQUAL, backend.stencilBackFunc);
        assertEquals(GL11.GL_ZERO, backend.stencilFail);
        assertEquals(GL11.GL_INVERT, backend.stencilBackFail);
    }

    @Test
    void restoresLegacySeparateBlendEquationsWhenSwitchingFromExplicitToInheritInSameSession() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        backend.blendEqRgb = GL14.GL_FUNC_REVERSE_SUBTRACT;
        backend.blendEqAlpha = GL14.GL_MAX;

        final GlStateTracker tracker = GlStateTracker.create(backend);
        tracker.onLegacyBlendEquationSeparate(GL14.GL_FUNC_REVERSE_SUBTRACT, GL14.GL_MAX);

        tracker.enterModern(10, 20, BlendMode.ALPHA, StencilMode.INHERIT, AlphaTestMode.INHERIT, null, 0);
        assertEquals(GL14.GL_FUNC_ADD, backend.blendEqRgb);
        assertEquals(GL14.GL_FUNC_ADD, backend.blendEqAlpha);

        tracker.enterModern(
                10,
                20,
                BlendMode.ofInheritingEquation(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA),
                StencilMode.INHERIT,
                AlphaTestMode.INHERIT,
                null,
                0
        );
        assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, backend.blendEqRgb);
        assertEquals(GL14.GL_MAX, backend.blendEqAlpha);

        tracker.ensureLegacy();
        assertEquals(GL14.GL_FUNC_REVERSE_SUBTRACT, backend.blendEqRgb);
        assertEquals(GL14.GL_MAX, backend.blendEqAlpha);
    }

    @Test
    void tracksPerUnitTexEnvAndHandlesUnknownOrOutOfRangeUnits() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        assertTrue(tracker.isLegacyTexEnvDefault());
        assertTrue(tracker.isLegacyTexEnvKnown());
        assertEquals(0, tracker.legacyTexEnvNonDefaultMask());

        // 单元 1 修改为非默认后，仅把单元 0 设回 GL_MODULATE 不得错误清除单元 1 的非默认状态。
        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE1);
        tracker.onLegacyTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        assertFalse(tracker.isLegacyTexEnvDefault());
        assertEquals(1 << 1, tracker.legacyTexEnvNonDefaultMask());

        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE0);
        tracker.onLegacyTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        assertFalse(tracker.isLegacyTexEnvDefault());
        assertEquals(1 << 1, tracker.legacyTexEnvNonDefaultMask());

        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE1);
        tracker.onLegacyTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        assertTrue(tracker.isLegacyTexEnvDefault());
        assertEquals(0, tracker.legacyTexEnvNonDefaultMask());

        // 保存快照，超出跟踪范围（单元 32）后标为未知，按快照恢复后重新变回已知。
        final int savedMask = tracker.legacyTexEnvNonDefaultMask();
        final int savedKnownMask = tracker.legacyTexEnvKnownMask();
        tracker.onLegacyActiveTexture(GL13.GL_TEXTURE0 + 32);
        tracker.onLegacyTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_REPLACE);
        assertFalse(tracker.isLegacyTexEnvKnown());
        assertFalse(tracker.isLegacyTexEnvDefault());

        tracker.restoreLegacyTexEnvState(savedMask, savedKnownMask);
        assertTrue(tracker.isLegacyTexEnvKnown());
        assertTrue(tracker.isLegacyTexEnvDefault());

        // 活跃纹理单元未知时执行 glTexEnv 必须把状态标为未知。
        tracker.invalidateLegacyActiveTextureUnit();
        tracker.onLegacyTexEnv(GL11.GL_TEXTURE_ENV, GL11.GL_TEXTURE_ENV_MODE, GL11.GL_MODULATE);
        assertFalse(tracker.isLegacyTexEnvKnown());
        assertFalse(tracker.isLegacyTexEnvDefault());

        tracker.onContextRecreated();
        assertTrue(tracker.isLegacyTexEnvKnown());
        assertTrue(tracker.isLegacyTexEnvDefault());
    }

    @Test
    void invalidatesModernCacheWhenLegacyColorMaskOrAlphaFuncMutatesDuringModernDomain() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        tracker.enterModern(
                10,
                20,
                BlendMode.ALPHA,
                github.kasuminova.flare2d.state.StencilState.INHERIT,
                github.kasuminova.flare2d.state.ColorMask.ALL,
                AlphaTestMode.NOT_EQUAL_ZERO,
                null,
                0
        );
        backend.clearCallLog();

        // 现代域期间外部兼容调用修改了 colorMask 与 alphaFunc。
        tracker.onLegacyColorMask(true, true, true, false);
        tracker.onLegacyAlphaFunc(GL11.GL_GREATER, 0.25f);

        // 后续再次进入现代域请求原现代值时，不得误用陈旧缓存跳过下发。
        tracker.enterModern(
                10,
                20,
                BlendMode.ALPHA,
                github.kasuminova.flare2d.state.StencilState.INHERIT,
                github.kasuminova.flare2d.state.ColorMask.ALL,
                AlphaTestMode.NOT_EQUAL_ZERO,
                null,
                0
        );
        assertTrue(backend.calls.stream().anyMatch(c -> c.startsWith("colorMask:")));
        assertTrue(backend.calls.stream().anyMatch(c -> c.startsWith("alphaFunc:")));

        // 退回兼容域时必须还原到更新后的兼容基线。
        tracker.ensureLegacy();
        assertFalse(backend.colorMaskA);
        assertEquals(GL11.GL_GREATER, backend.alphaFunc);
        assertEquals(0.25f, backend.alphaRef);
    }

    @Test
    void invalidateLegacyStencilParamsForcesDriverResampleBeforeNextOverride() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);
        final github.kasuminova.flare2d.state.StencilState writeOne =
                github.kasuminova.flare2d.state.StencilState.enabled(
                        github.kasuminova.flare2d.state.CompareFunc.ALWAYS,
                        1,
                        0xFF,
                        0xFF,
                        github.kasuminova.flare2d.state.StencilOp.REPLACE,
                        github.kasuminova.flare2d.state.StencilOp.REPLACE,
                        github.kasuminova.flare2d.state.StencilOp.REPLACE
                );

        backend.stencilFunc(GL11.GL_EQUAL, 2, 0x0F);
        tracker.enterModern(10, 20, BlendMode.ALPHA, writeOne, null, AlphaTestMode.INHERIT, null, 0);
        // 模拟在会话期间发生 glPopAttrib(GL_STENCIL_BUFFER_BIT) 改变了底层模板参数。
        backend.stencilFunc(GL11.GL_LESS, 5, 0x3F);
        tracker.invalidateLegacyStencilParams();

        // 再次请求覆盖模板参数时必须重新采样驱动权威值，再覆盖，并在 ensureLegacy 时还原为新权威值。
        tracker.enterModern(10, 20, BlendMode.ALPHA, writeOne, null, AlphaTestMode.INHERIT, null, 0);
        assertEquals(GL11.GL_ALWAYS, backend.stencilFunc);
        tracker.ensureLegacy();
        assertEquals(GL11.GL_LESS, backend.stencilFunc);
        assertEquals(5, backend.stencilRef);
        assertEquals(0x3F, backend.stencilValueMask);
    }

    @Test
    void preciseLegacyStencilNotificationsAvoidDriverResampleAndRestoreExactValues() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);
        final StencilState writeOne = StencilState.enabled(
                CompareFunc.ALWAYS, 1, 0xFF, 0xFF, StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE);
        final StencilState equalThree = StencilState.enabled(
                CompareFunc.EQUAL, 3, 0x0F, 0xF0, StencilOp.INCR, StencilOp.DECR, StencilOp.INVERT);

        // 兼容域通过精确通知建立全部 6 组模板参数（此前从未采样过驱动）。
        tracker.onLegacyStencilFunc(GL11.GL_EQUAL, 3, 0x0F);
        tracker.onLegacyStencilOp(GL11.GL_INCR, GL11.GL_DECR, GL11.GL_INVERT);
        tracker.onLegacyStencilMask(0xF0);
        backend.clearCallLog();

        tracker.enterModern(10, 20, BlendMode.ALPHA, writeOne, null, AlphaTestMode.INHERIT, null, 0);
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("getInteger:")).count(),
                "6 组模板参数全部精确已知时不得触发任何 glGetIntegerv");
        // 覆盖为 writeOne。
        assertEquals(GL11.GL_ALWAYS, backend.stencilFunc);
        assertEquals(1, backend.stencilRef);
        assertEquals(0xFF, backend.stencilValueMask);
        assertEquals(0xFF, backend.stencilWriteMask);
        assertEquals(GL11.GL_REPLACE, backend.stencilFail);
        assertEquals(GL11.GL_REPLACE, backend.stencilDepthFail);
        assertEquals(GL11.GL_REPLACE, backend.stencilPass);
        assertEquals(GL11.GL_ALWAYS, backend.stencilBackFunc);
        assertEquals(1, backend.stencilBackRef);
        assertEquals(0xFF, backend.stencilBackValueMask);
        assertEquals(0xFF, backend.stencilBackWriteMask);
        assertEquals(GL11.GL_REPLACE, backend.stencilBackFail);
        assertEquals(GL11.GL_REPLACE, backend.stencilBackDepthFail);
        assertEquals(GL11.GL_REPLACE, backend.stencilBackPass);

        // 退出后精确还原为 legacy 新值，且不触发任何驱动查询。
        tracker.ensureLegacy();
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("getInteger:")).count());
        assertEquals(GL11.GL_EQUAL, backend.stencilFunc);
        assertEquals(3, backend.stencilRef);
        assertEquals(0x0F, backend.stencilValueMask);
        assertEquals(0xF0, backend.stencilWriteMask);
        assertEquals(GL11.GL_INCR, backend.stencilFail);
        assertEquals(GL11.GL_DECR, backend.stencilDepthFail);
        assertEquals(GL11.GL_INVERT, backend.stencilPass);
        assertEquals(GL11.GL_EQUAL, backend.stencilBackFunc);
        assertEquals(3, backend.stencilBackRef);
        assertEquals(0x0F, backend.stencilBackValueMask);
        assertEquals(0xF0, backend.stencilBackWriteMask);
        assertEquals(GL11.GL_INCR, backend.stencilBackFail);
        assertEquals(GL11.GL_DECR, backend.stencilBackDepthFail);
        assertEquals(GL11.GL_INVERT, backend.stencilBackPass);

        // 再次进入现代域并覆盖不同参数，仍为 0 次查询；退出后仍精确还原。
        tracker.enterModern(10, 20, BlendMode.ALPHA, equalThree, null, AlphaTestMode.INHERIT, null, 0);
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("getInteger:")).count());
        tracker.ensureLegacy();
        assertEquals(GL11.GL_EQUAL, backend.stencilFunc);
        assertEquals(3, backend.stencilRef);
        assertEquals(0x0F, backend.stencilValueMask);
        assertEquals(0xF0, backend.stencilWriteMask);
        assertEquals(GL11.GL_INCR, backend.stencilFail);
        assertEquals(GL11.GL_DECR, backend.stencilDepthFail);
        assertEquals(GL11.GL_INVERT, backend.stencilPass);
    }

    @Test
    void separateStencilNotificationsUpdateFrontAndBackIndependently() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);
        final StencilState writeOne = StencilState.enabled(
                CompareFunc.ALWAYS, 1, 0xFF, 0xFF, StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE);

        tracker.onLegacyStencilFuncSeparate(GL11.GL_FRONT, GL11.GL_EQUAL, 2, 0x0F);
        tracker.onLegacyStencilFuncSeparate(GL11.GL_BACK, GL11.GL_GREATER, 5, 0xF0);
        tracker.onLegacyStencilOpSeparate(GL11.GL_FRONT, GL11.GL_INCR, GL11.GL_INCR, GL11.GL_INCR);
        tracker.onLegacyStencilOpSeparate(GL11.GL_BACK, GL11.GL_DECR, GL11.GL_DECR, GL11.GL_DECR);
        tracker.onLegacyStencilMaskSeparate(GL11.GL_FRONT, 0x0F);
        tracker.onLegacyStencilMaskSeparate(GL11.GL_BACK, 0xF0);
        backend.clearCallLog();

        tracker.enterModern(10, 20, BlendMode.ALPHA, writeOne, null, AlphaTestMode.INHERIT, null, 0);
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("getInteger:")).count());
        tracker.ensureLegacy();

        // 退出后 front / back 各自还原为独立值（非写一值）。
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("getInteger:")).count());
        assertEquals(GL11.GL_EQUAL, backend.stencilFunc);
        assertEquals(2, backend.stencilRef);
        assertEquals(0x0F, backend.stencilValueMask);
        assertEquals(GL11.GL_GREATER, backend.stencilBackFunc);
        assertEquals(5, backend.stencilBackRef);
        assertEquals(0xF0, backend.stencilBackValueMask);
        assertEquals(GL11.GL_INCR, backend.stencilFail);
        assertEquals(GL11.GL_INCR, backend.stencilDepthFail);
        assertEquals(GL11.GL_INCR, backend.stencilPass);
        assertEquals(GL11.GL_DECR, backend.stencilBackFail);
        assertEquals(GL11.GL_DECR, backend.stencilBackDepthFail);
        assertEquals(GL11.GL_DECR, backend.stencilBackPass);
        assertEquals(0x0F, backend.stencilWriteMask);
        assertEquals(0xF0, backend.stencilBackWriteMask);

        // GL_FRONT_AND_BACK 同时覆盖两面。
        tracker.onLegacyStencilFuncSeparate(GL11.GL_FRONT_AND_BACK, GL11.GL_NEVER, 7, 0x3C);
        tracker.onLegacyStencilOpSeparate(GL11.GL_FRONT_AND_BACK, GL11.GL_ZERO, GL11.GL_KEEP, GL11.GL_REPLACE);
        tracker.onLegacyStencilMaskSeparate(GL11.GL_FRONT_AND_BACK, 0x81);
        tracker.enterModern(10, 20, BlendMode.ALPHA, writeOne, null, AlphaTestMode.INHERIT, null, 0);
        tracker.ensureLegacy();
        assertEquals(GL11.GL_NEVER, backend.stencilFunc);
        assertEquals(GL11.GL_NEVER, backend.stencilBackFunc);
        assertEquals(7, backend.stencilRef);
        assertEquals(7, backend.stencilBackRef);
        assertEquals(0x3C, backend.stencilValueMask);
        assertEquals(0x3C, backend.stencilBackValueMask);
        assertEquals(GL11.GL_ZERO, backend.stencilFail);
        assertEquals(GL11.GL_ZERO, backend.stencilBackFail);
        assertEquals(GL11.GL_REPLACE, backend.stencilPass);
        assertEquals(GL11.GL_REPLACE, backend.stencilBackPass);
        assertEquals(0x81, backend.stencilWriteMask);
        assertEquals(0x81, backend.stencilBackWriteMask);
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("getInteger:")).count());
    }

    @Test
    void unknownFaceSeparateNotificationInvalidatesStencilParams() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);
        final StencilState writeOne = StencilState.enabled(
                CompareFunc.ALWAYS, 1, 0xFF, 0xFF, StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE);

        tracker.onLegacyStencilFunc(GL11.GL_EQUAL, 3, 0x0F);
        tracker.onLegacyStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
        tracker.onLegacyStencilMask(0xFF);
        backend.clearCallLog();

        // 未知 face 退化 invalidate：下次进入现代域必须重新采样驱动权威值。
        backend.stencilFunc(GL11.GL_LESS, 4, 0x3F);
        tracker.onLegacyStencilFuncSeparate(0x1234, GL11.GL_NEVER, 0, 0);
        tracker.enterModern(10, 20, BlendMode.ALPHA, writeOne, null, AlphaTestMode.INHERIT, null, 0);
        assertTrue(backend.calls.stream().anyMatch(c -> c.equals("getInteger:" + GL11.GL_STENCIL_FUNC)));
        tracker.ensureLegacy();
        assertEquals(GL11.GL_LESS, backend.stencilFunc);
        assertEquals(4, backend.stencilRef);
        assertEquals(0x3F, backend.stencilValueMask);
    }

    @Test
    void partialKnownStencilMaskOnlySamplesMissingComponentsAndReusesAcrossSessions() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);
        final StencilState writeOne = StencilState.enabled(
                CompareFunc.ALWAYS, 1, 0xFF, 0xFF, StencilOp.REPLACE, StencilOp.REPLACE, StencilOp.REPLACE);

        // 仅通知 front 面 func 与双面 mask，其余分量由驱动按位掩码补采，且不得覆盖已知分量。
        backend.stencilFuncSeparate(GL11.GL_FRONT, GL11.GL_NEVER, 9, 0x01);
        backend.stencilFuncSeparate(GL11.GL_BACK, GL11.GL_GREATER, 6, 0x7F);
        backend.stencilOpSeparate(GL11.GL_FRONT, GL11.GL_INCR, GL11.GL_DECR, GL11.GL_INVERT);
        backend.stencilOpSeparate(GL11.GL_BACK, GL11.GL_ZERO, GL11.GL_KEEP, GL11.GL_REPLACE);
        tracker.onLegacyStencilFuncSeparate(GL11.GL_FRONT, GL11.GL_EQUAL, 2, 0x0F);
        tracker.onLegacyStencilMask(0x55);
        backend.clearCallLog();

        tracker.enterModern(10, 20, BlendMode.ALPHA, writeOne, null, AlphaTestMode.INHERIT, null, 0);
        assertFalse(backend.calls.contains("getInteger:" + GL11.GL_STENCIL_FUNC));
        assertFalse(backend.calls.contains("getInteger:" + GL11.GL_STENCIL_WRITEMASK));
        assertTrue(backend.calls.contains("getInteger:" + GL20.GL_STENCIL_BACK_FUNC));
        assertTrue(backend.calls.contains("getInteger:" + GL11.GL_STENCIL_FAIL));
        tracker.ensureLegacy();

        assertEquals(GL11.GL_EQUAL, backend.stencilFunc);
        assertEquals(2, backend.stencilRef);
        assertEquals(0x0F, backend.stencilValueMask);
        assertEquals(GL11.GL_GREATER, backend.stencilBackFunc);
        assertEquals(6, backend.stencilBackRef);
        assertEquals(0x7F, backend.stencilBackValueMask);
        assertEquals(0x55, backend.stencilWriteMask);
        assertEquals(0x55, backend.stencilBackWriteMask);
        assertEquals(GL11.GL_INCR, backend.stencilFail);
        assertEquals(GL11.GL_ZERO, backend.stencilBackFail);

        // 补齐 6 组掩码后，后续再次切入现代域与清模板不再触发驱动查询。
        backend.clearCallLog();
        tracker.enterModern(10, 20, BlendMode.ALPHA, writeOne, null, AlphaTestMode.INHERIT, null, 0);
        tracker.ensureLegacy();
        tracker.prepareModernStencilClear();
        tracker.ensureLegacy();
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("getInteger:")).count());
    }

    @Test
    void resolvesScissorEnabledAndClearStencilWithoutQueriesUntilInvalidated() {
        final FakeGlBackend backend = new FakeGlBackend(FakeGlBackend.fullModernCapabilities());
        final GlStateTracker tracker = GlStateTracker.create(backend);

        // 干净上下文默认值：scissor 关闭、clearStencil=0，解析不应触发任何 GL 查询。
        assertTrue(tracker.isLegacyScissorEnabledKnown());
        assertTrue(tracker.isLegacyClearStencilKnown());
        assertFalse(tracker.resolveLegacyScissorEnabled());
        assertEquals(0, tracker.resolveLegacyClearStencil());
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("isEnabled:") || c.startsWith("getInteger:")).count());

        // 精确通知后保持已知且零查询。
        tracker.onLegacyScissorEnabled(true);
        tracker.onLegacyClearStencil(7);
        assertTrue(tracker.resolveLegacyScissorEnabled());
        assertEquals(7, tracker.resolveLegacyClearStencil());
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("isEnabled:") || c.startsWith("getInteger:")).count());

        // 驱动实际值变化 + 失效：仅查询一次并缓存。
        backend.scissorTestEnabled = false;
        backend.clearStencilValue = 3;
        tracker.invalidateLegacyScissorEnabled();
        tracker.invalidateLegacyClearStencil();
        assertFalse(tracker.resolveLegacyScissorEnabled());
        assertEquals(3, tracker.resolveLegacyClearStencil());
        assertFalse(tracker.resolveLegacyScissorEnabled());
        assertEquals(3, tracker.resolveLegacyClearStencil());
        assertEquals(1L, backend.calls.stream().filter(c -> c.equals("isEnabled:" + GL11.GL_SCISSOR_TEST)).count());
        assertEquals(1L, backend.calls.stream().filter(c -> c.equals("getInteger:" + GL11.GL_STENCIL_CLEAR_VALUE)).count());

        // 上下文重建回到规范默认值并保持已知，不再查询。
        backend.clearCallLog();
        tracker.onContextRecreated();
        assertTrue(tracker.isLegacyScissorEnabledKnown());
        assertTrue(tracker.isLegacyClearStencilKnown());
        assertFalse(tracker.resolveLegacyScissorEnabled());
        assertEquals(0, tracker.resolveLegacyClearStencil());
        assertEquals(0L, backend.calls.stream().filter(c -> c.startsWith("isEnabled:") || c.startsWith("getInteger:")).count());

        // invalidateLegacyUnknown 同时使两项未知。
        backend.scissorTestEnabled = true;
        backend.clearStencilValue = 5;
        tracker.invalidateLegacyUnknown();
        assertTrue(tracker.resolveLegacyScissorEnabled());
        assertEquals(5, tracker.resolveLegacyClearStencil());
        assertTrue(tracker.resolveLegacyScissorEnabled());
        assertEquals(1L, backend.calls.stream().filter(c -> c.equals("isEnabled:" + GL11.GL_SCISSOR_TEST)).count());
        assertEquals(1L, backend.calls.stream().filter(c -> c.equals("getInteger:" + GL11.GL_STENCIL_CLEAR_VALUE)).count());
    }
}
