package github.kasuminova.ssoptimizer.common.render;

public final class CombatStateTraversalHook {

    private CombatStateTraversalHook() {
    }

    public static boolean shouldCallFinish(boolean debugMode) {
        return debugMode;
    }

    public static void callFinishIfEnabled() {
    }

}
