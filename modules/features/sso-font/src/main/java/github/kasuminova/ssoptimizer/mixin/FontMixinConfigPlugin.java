package github.kasuminova.ssoptimizer.mixin;

public final class FontMixinConfigPlugin extends AbstractSsoMixinConfigPlugin {

    public FontMixinConfigPlugin() {
        super();
    }

    @Override
    protected boolean shouldApplyModuleMixin(final String targetClassName, final String mixinClassName) {
        return true;
    }

}
