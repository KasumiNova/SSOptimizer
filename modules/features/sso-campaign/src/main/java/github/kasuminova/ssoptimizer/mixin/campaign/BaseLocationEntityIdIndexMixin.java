package github.kasuminova.ssoptimizer.mixin.campaign;

import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import github.kasuminova.ssoptimizer.common.campaign.LocationEntityIdIndexBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** 为 BaseLocation.getEntityById 补充大小写不敏感索引，消除未命中星系时的全量遍历与 toLowerCase 分配。 */
@Mixin(targets = GameMixinSignatures.BaseLocation.TARGET_CLASS, remap = false)
public abstract class BaseLocationEntityIdIndexMixin implements LocationEntityIdIndexBridge {
    @Shadow
    private transient Map<String, SectorEntityToken> idToEntity;

    @Shadow
    private void rebuildIDToEntityMap() {
        throw new AssertionError("Shadow method was not transformed");
    }

    @Unique
    private transient Map<String, SectorEntityToken> ssoptimizer$idToEntityCI;

    @Override
    public void ssoptimizer$invalidateEntityIdIndex() {
        this.idToEntity = null;
        this.ssoptimizer$idToEntityCI = null;
    }

    @Inject(method = "getEntityById(Ljava/lang/String;)Lcom/fs/starfarer/api/campaign/SectorEntityToken;",
            at = @At("HEAD"), cancellable = true, remap = false)
    private void ssoptimizer$fastGetEntityById(final String id,
                                               final CallbackInfoReturnable<SectorEntityToken> cir) {
        if (id == null) {
            return;
        }
        if (this.idToEntity == null || this.ssoptimizer$idToEntityCI == null) {
            rebuildIDToEntityMap();
        }
        SectorEntityToken hit = this.idToEntity.get(id);
        if (hit == null) {
            hit = this.ssoptimizer$idToEntityCI.get(id.toLowerCase(Locale.ROOT));
        }
        if (hit == null) {
            cir.setReturnValue(null);
            return;
        }
        if (hit.getContainingLocation() == (LocationAPI) (Object) this) {
            cir.setReturnValue(hit);
            return;
        }
        ssoptimizer$invalidateEntityIdIndex();
    }

    @Inject(method = "rebuildIDToEntityMap()V", at = @At("TAIL"), remap = false)
    private void ssoptimizer$buildCaseInsensitiveIndex(final CallbackInfo ci) {
        final Map<String, SectorEntityToken> exact = this.idToEntity;
        if (exact == null) {
            this.ssoptimizer$idToEntityCI = null;
            return;
        }
        final Map<String, SectorEntityToken> ciMap = new HashMap<>(Math.max(16, exact.size() * 2));
        for (final Map.Entry<String, SectorEntityToken> entry : exact.entrySet()) {
            final String key = entry.getKey();
            if (key != null) {
                ciMap.put(key.toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        this.ssoptimizer$idToEntityCI = ciMap;
    }

    @Inject(method = "addObjectReal(Ljava/lang/Object;)V", at = @At("RETURN"), remap = false)
    private void ssoptimizer$onEntityAdded(final Object obj, final CallbackInfo ci) {
        if (this.idToEntity == null || this.ssoptimizer$idToEntityCI == null
                || !(obj instanceof SectorEntityToken token)) {
            return;
        }
        final String id = token.getId();
        if (id != null) {
            this.idToEntity.put(id, token);
            this.ssoptimizer$idToEntityCI.put(id.toLowerCase(Locale.ROOT), token);
        }
    }

    @Inject(method = "removeObjectReal(Ljava/lang/Object;)V", at = @At("HEAD"), remap = false)
    private void ssoptimizer$onEntityRemoved(final Object obj, final CallbackInfo ci) {
        if (obj instanceof SectorEntityToken) {
            ssoptimizer$invalidateEntityIdIndex();
        }
    }

    @Inject(method = "readResolve()Ljava/lang/Object;", at = @At("RETURN"), remap = false)
    private void ssoptimizer$resetOnReadResolve(final CallbackInfoReturnable<Object> cir) {
        ssoptimizer$invalidateEntityIdIndex();
    }
}
