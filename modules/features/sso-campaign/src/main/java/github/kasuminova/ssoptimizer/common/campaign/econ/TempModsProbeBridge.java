package github.kasuminova.ssoptimizer.common.campaign.econ;

import org.jspecify.annotations.Nullable;

public interface TempModsProbeBridge {

    boolean ssoptimizer$hasTempMods();

    void ssoptimizer$setTempModAddedListener(@Nullable Runnable listener);

}
