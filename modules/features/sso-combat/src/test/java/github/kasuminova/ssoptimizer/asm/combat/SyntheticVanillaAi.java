package github.kasuminova.ssoptimizer.asm.combat;

final class SyntheticVanillaAi implements VanillaAiPassThroughProcessorTest.SyntheticAdvance {

    static {
        VanillaAiPassThroughProcessorTest.TestBridge.register(new SyntheticVanillaAi());
    }

    @Override
    public void advance(final float amount) {
        if (amount == 0.0f) {
            return;
        }
        if (amount < 0.0f) {
            throw new IllegalStateException("uncaught");
        }
        if (amount == 2.0f) {
            try {
                throw new RuntimeException("caught-internally");
            } catch (final RuntimeException ignored) {
                return;
            }
        }
    }

}
