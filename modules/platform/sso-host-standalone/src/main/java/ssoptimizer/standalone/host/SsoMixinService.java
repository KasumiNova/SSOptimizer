package ssoptimizer.standalone.host;

import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.service.mojang.MixinServiceLaunchWrapper;

import java.io.IOException;
import java.io.InputStream;

public final class SsoMixinService extends MixinServiceLaunchWrapper {

    @Override
    public String getName() {
        return "SSOptimizer-LaunchWrapper";
    }

    @Override
    public MixinEnvironment.CompatibilityLevel getMaxCompatibilityLevel() {
        return MixinEnvironment.CompatibilityLevel.JAVA_21;
    }

    @Override
    public byte @Nullable [] getClassBytes(String name, @Nullable String transformedName) throws IOException {
        byte[] fromLaunch = super.getClassBytes(name, transformedName);
        if (fromLaunch != null || !SandboxMixinSupport.hasModMixins()) {
            return fromLaunch;
        }
        String lookupName = (transformedName != null && !transformedName.isEmpty()) ? transformedName : name;
        return SandboxMixinSupport.readModClassBytes(lookupName);
    }

    @Override
    public @Nullable InputStream getResourceAsStream(String name) {
        InputStream fromLaunch = super.getResourceAsStream(name);
        if (fromLaunch != null || !SandboxMixinSupport.hasModMixins()) {
            return fromLaunch;
        }
        return SandboxMixinSupport.openModResource(name);
    }

}
