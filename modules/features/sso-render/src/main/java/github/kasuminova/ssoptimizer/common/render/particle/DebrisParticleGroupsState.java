package github.kasuminova.ssoptimizer.common.render.particle;

import com.fs.graphics.particle.DynamicParticleGroup;
import org.jspecify.annotations.Nullable;

public final class DebrisParticleGroupsState {

    private volatile DynamicParticleGroup @Nullable [] additiveGroups;
    private volatile DynamicParticleGroup @Nullable [] allGroups;

    public DynamicParticleGroup @Nullable [] additiveGroupsOrNull() {
        return this.additiveGroups;
    }

    public DynamicParticleGroup[] ensureAdditiveGroups(final DynamicParticleGroup[] normal) {
        final DynamicParticleGroup[] additive = this.additiveGroups;
        if (additive != null && additive.length == normal.length) {
            return additive;
        }
        return ensureAdditiveGroupsSlow(normal);
    }

    private synchronized DynamicParticleGroup[] ensureAdditiveGroupsSlow(final DynamicParticleGroup[] normal) {
        DynamicParticleGroup[] additive = this.additiveGroups;
        if (additive == null || additive.length != normal.length) {
            additive = new DynamicParticleGroup[normal.length];
            for (int i = 0; i < normal.length; i++) {
                additive[i] = new DynamicParticleGroup();
            }
            this.additiveGroups = additive;
            this.allGroups = null;
        }
        return additive;
    }

    public DynamicParticleGroup[] particleGroups(final DynamicParticleGroup[] normal) {
        final DynamicParticleGroup[] additive = ensureAdditiveGroups(normal);
        DynamicParticleGroup[] combined = this.allGroups;
        final int total = normal.length + additive.length;
        if (combined == null || combined.length != total) {
            combined = new DynamicParticleGroup[total];
            System.arraycopy(normal, 0, combined, 0, normal.length);
            System.arraycopy(additive, 0, combined, normal.length, additive.length);
            this.allGroups = combined;
        }
        return combined;
    }

}
