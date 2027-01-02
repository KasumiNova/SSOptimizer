package github.kasuminova.flare2d.bridge.opengl.state;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL31;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证 SimulatedGlState 与 RenderExecutionState 的原始位表纹理目标追踪在常规 ID（<65536）与溢出 ID（>=65536）
 * 下的 2D/非2D 切换、删除、上下文重建复位及稳态重复绑定行为完全等价。
 */
final class TextureTargetTrackingTest {

    @Test
    void simulatedGlStateTracksNormalAndOverflowTextureTargets() {
        final SimulatedGlState state = new SimulatedGlState();
        final int[] ids = {1, 42, 65535, 65536, 200_003};

        state.onActiveTexture(GL13.GL_TEXTURE1);
        for (final int id : ids) {
            state.onCreateTexture(GL11.GL_TEXTURE_2D, id);
            state.onBindTextureUnit(1, id);
            assertEquals(id, state.getInteger(GL11.GL_TEXTURE_BINDING_2D),
                    "2D 纹理按单元绑定应命中已知 2D 集合: id=" + id);

            // 切到非 2D 纹理目标（TEXTURE_3D），按单元绑定不得污染 2D 绑定槽，应更新 3D 绑定槽
            state.onBindTextureUnit(1, 0);
            state.onCreateTexture(GL12.GL_TEXTURE_3D, id);
            state.onBindTextureUnit(1, id);
            assertEquals(0, state.getInteger(GL11.GL_TEXTURE_BINDING_2D),
                    "非 2D 纹理不得覆盖 2D 绑定槽: id=" + id);
            assertEquals(id, state.getInteger(GL12.GL_TEXTURE_BINDING_3D),
                    "非 2D 纹理应写入对应 aux 槽: id=" + id);

            // 切回 2D（模拟复用句柄），应清掉非 2D 与 aux 槽映射
            state.onCreateTexture(GL11.GL_TEXTURE_2D, id);
            state.onBindTextureUnit(1, id);
            assertEquals(id, state.getInteger(GL11.GL_TEXTURE_BINDING_2D),
                    "切回 2D 后应恢复 2D 绑定追踪: id=" + id);

            // 删除后应立即移出纹理名集合；随后按单元绑定未知目标虽会重新登记名称，但 2D 目标追踪必须转未知态
            state.onDeleteTexture(id);
            assertFalse(state.isTexture(id), "删除后应移出纹理名集合: id=" + id);
            state.onBindTextureUnit(1, id);
            assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D),
                    "删除后再按单元绑定未知目标应转为未知态: id=" + id);
        }

        // 上下文重建复位应清空常规与溢出纹理目标表
        state.onCreateTexture(GL11.GL_TEXTURE_2D, 77);
        state.onCreateTexture(GL11.GL_TEXTURE_2D, 120_000);
        state.onContextRecreated();
        state.onActiveTexture(GL13.GL_TEXTURE2);
        state.onBindTextureUnit(2, 77);
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D), "onContextRecreated 后常规 ID 应回到未知态");
        state.onBindTextureUnit(2, 120_000);
        assertNull(state.getInteger(GL11.GL_TEXTURE_BINDING_2D), "onContextRecreated 后溢出 ID 应回到未知态");
    }

    @Test
    void renderExecutionStateTracksNormalAndOverflowTextureTargets() {
        final RenderExecutionState state = new RenderExecutionState();
        final int[] ids = {1, 513, 65535, 65536, 180_007};

        for (final int id : ids) {
            state.onCreateTexture(GL11.GL_TEXTURE_2D, id);
            state.onBindTextureUnit(1, id);
            assertTrue(state.isTex2dKnown(1), "已知 2D 纹理按单元绑定应保持 2D 绑定已知: id=" + id);
            assertEquals(id, state.boundTex2d(1), "已知 2D 纹理应写入单元 1 绑定: id=" + id);

            // 切到非 2D 目标（GL_TEXTURE_BUFFER）不得破坏已有 2D 绑定，也不得改写 2D 绑定值
            state.onTexture2dBoundUnit(1, 0);
            state.onCreateTexture(GL31.GL_TEXTURE_BUFFER, id);
            state.onBindTextureUnit(1, id);
            assertTrue(state.isTex2dKnown(1), "已知非 2D 纹理不得使 2D 绑定失效: id=" + id);
            assertEquals(0, state.boundTex2d(1), "已知非 2D 纹理不得改写 2D 绑定值: id=" + id);

            // 重复标记 2D 应幂等并覆盖旧的非 2D 态
            state.onTexture2dBoundUnit(1, id);
            state.onTexture2dBoundUnit(1, id);
            state.onBindTextureUnit(2, id);
            assertTrue(state.isTex2dKnown(2), "切回 2D 后单元 2 应识别为已知 2D: id=" + id);
            assertEquals(id, state.boundTex2d(2));

            // 删除后再次按单元绑定同一未登记 ID 应转为未知态
            state.onDeleteTexture(id);
            state.onBindTextureUnit(2, id);
            assertFalse(state.isTex2dKnown(2), "删除后再绑定未知目标应使单元 2 失效: id=" + id);
        }

        // 上下文重建应清空常规位表与溢出集合
        state.onCreateTexture(GL11.GL_TEXTURE_2D, 99);
        state.onCreateTexture(GL11.GL_TEXTURE_2D, 150_000);
        state.onContextRecreated();
        state.onActiveTexture(GL13.GL_TEXTURE0);
        state.onBindTextureUnit(1, 99);
        assertFalse(state.isTex2dKnown(1), "onContextRecreated 后常规 ID 应回到未知态");
        state.onBindTextureUnit(2, 150_000);
        assertFalse(state.isTex2dKnown(2), "onContextRecreated 后溢出 ID 应回到未知态");
    }

}
