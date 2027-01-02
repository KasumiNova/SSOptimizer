package github.kasuminova.ssoptimizer.common.render.campaign;

public interface FleetViewContrailStateBridge {

    void ssoptimizer$resetContrailLodState();

    boolean ssoptimizer$hasAdvanceContrailFrame();

    boolean ssoptimizer$shouldEmitContrailsThisFrame();

    float ssoptimizer$getContrailViewMult();

}
