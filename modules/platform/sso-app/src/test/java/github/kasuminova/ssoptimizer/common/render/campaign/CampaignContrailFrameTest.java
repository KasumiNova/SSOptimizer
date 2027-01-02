package github.kasuminova.ssoptimizer.common.render.campaign;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CampaignContrailFrameTest {

    @Test
    void farFleetThrottleStateAccumulatesDtAndFlushesOnStrideOrReentry() {
        final CampaignContrailFrame.LodThrottleState state = new CampaignContrailFrame.LodThrottleState();

        assertEquals(-1.0f, state.accumulateAndPoll(0.25f, 4));
        assertEquals(-1.0f, state.accumulateAndPoll(0.25f, 4));
        assertEquals(-1.0f, state.accumulateAndPoll(0.25f, 4));
        assertEquals(1.0f, state.accumulateAndPoll(0.25f, 4), 1e-6f);

        assertEquals(-1.0f, state.accumulateAndPoll(0.5f, 4));
        assertEquals(0.75f, state.consume(0.25f), 1e-6f);
        assertEquals(0.1f, state.consume(0.1f), 1e-6f);
    }

    @Test
    void effectiveMinSegLengthScalesWithZoomBeyondBaseAndRespectsDisable() {
        assertEquals(5.0f, CampaignContrailFrame.effectiveMinSegLength(5.0f, 1.0f, 2.5f), 1e-6f);
        assertEquals(5.0f, CampaignContrailFrame.effectiveMinSegLength(5.0f, 2.0f, 2.5f), 1e-6f);
        assertEquals(7.5f, CampaignContrailFrame.effectiveMinSegLength(5.0f, 3.0f, 2.5f), 1e-6f);
        assertEquals(15.0f, CampaignContrailFrame.effectiveMinSegLength(5.0f, 6.0f, 2.5f), 1e-6f);

        assertEquals(5.0f, CampaignContrailFrame.effectiveMinSegLength(5.0f, 6.0f, 0.0f), 1e-6f);
        assertEquals(5.0f, CampaignContrailFrame.effectiveMinSegLength(5.0f, 6.0f, -1.0f), 1e-6f);
        assertEquals(5.0f, CampaignContrailFrame.effectiveMinSegLength(5.0f, 0.0f, 2.5f), 1e-6f);
        assertEquals(5.0f, CampaignContrailFrame.effectiveMinSegLength(5.0f, Float.NaN, 2.5f), 1e-6f);
    }

}
