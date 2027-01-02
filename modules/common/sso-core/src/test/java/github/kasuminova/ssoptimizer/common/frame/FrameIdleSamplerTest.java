package github.kasuminova.ssoptimizer.common.frame;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameIdleSamplerTest {

    @Test
    void computesLogicAndRenderIdlePercentagesAcrossOneSecondWindow() {
        final FrameIdleSampler sampler = new FrameIdleSampler();
        long nowNs = 10_000_000_000L;
        long logicIdleNs = 0L;
        long renderIdleNs = 0L;

        assertFalse(sampler.recordFrame(nowNs, logicIdleNs, renderIdleNs));

        // 50 帧，每帧 20ms：Logic 空闲 15ms（75%），Render 空闲 4ms（20%）。
        for (int i = 1; i <= 50; i++) {
            nowNs += 20_000_000L;
            logicIdleNs += 15_000_000L;
            renderIdleNs += 4_000_000L;
            final boolean refreshed = sampler.recordFrame(nowNs, logicIdleNs, renderIdleNs);
            if (i < 50) {
                assertFalse(refreshed);
            } else {
                assertTrue(refreshed);
            }
        }

        assertEquals(50, sampler.fps());
        assertEquals(75, sampler.logicIdlePercent());
        assertEquals(20, sampler.renderIdlePercent());
        assertEquals(
                "FPS:  50, Logic Idle:  75%, Render Idle:  20%",
                FrameIdleSampler.formatHudText(sampler.fps(), sampler.logicIdlePercent(), sampler.renderIdlePercent())
        );
    }

    @Test
    void resetsPartialWindowAfterInactiveGap() {
        final FrameIdleSampler sampler = new FrameIdleSampler();
        long nowNs = 1_000_000_000L;
        long logicIdleNs = 0L;
        long renderIdleNs = 0L;

        assertFalse(sampler.recordFrame(nowNs, logicIdleNs, renderIdleNs));
        for (int i = 0; i < 10; i++) {
            nowNs += 20_000_000L;
            logicIdleNs += 10_000_000L;
            renderIdleNs += 10_000_000L;
            assertFalse(sampler.recordFrame(nowNs, logicIdleNs, renderIdleNs));
        }

        // 模拟窗口切出挂起 2 秒，期间渲染线程空等 2 秒。
        nowNs += 2_000_000_000L;
        renderIdleNs += 2_000_000_000L;
        assertFalse(sampler.recordFrame(nowNs, logicIdleNs, renderIdleNs));

        // 恢复后跑满 1 秒：40 帧，每帧 25ms，Logic 空闲 0ms（0%），Render 空闲 20ms（80%）。
        for (int i = 1; i <= 40; i++) {
            nowNs += 25_000_000L;
            renderIdleNs += 20_000_000L;
            final boolean refreshed = sampler.recordFrame(nowNs, logicIdleNs, renderIdleNs);
            assertEquals(i == 40, refreshed);
        }

        assertEquals(40, sampler.fps());
        assertEquals(0, sampler.logicIdlePercent());
        assertEquals(80, sampler.renderIdlePercent());
    }

    @Test
    void clampsOverflowAndCounterRegressionWithinZeroToHundred() {
        final FrameIdleSampler sampler = new FrameIdleSampler();
        long nowNs = 5_000_000_000L;
        long logicIdleNs = 500_000_000L;
        long renderIdleNs = 500_000_000L;

        assertFalse(sampler.recordFrame(nowNs, logicIdleNs, renderIdleNs));

        // 10 帧各 100ms：Logic 累计增幅大于墙钟（模拟异步采样边界抖动），Render 出现回退。
        for (int i = 1; i <= 10; i++) {
            nowNs += 100_000_000L;
            logicIdleNs += 130_000_000L;
            renderIdleNs -= 10_000_000L;
            final boolean refreshed = sampler.recordFrame(nowNs, logicIdleNs, renderIdleNs);
            assertEquals(i == 10, refreshed);
        }

        assertEquals(10, sampler.fps());
        assertEquals(100, sampler.logicIdlePercent());
        assertEquals(0, sampler.renderIdlePercent());
    }

}
