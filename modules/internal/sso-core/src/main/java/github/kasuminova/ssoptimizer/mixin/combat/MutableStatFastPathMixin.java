package github.kasuminova.ssoptimizer.mixin.combat;

import com.fs.starfarer.api.combat.MutableStat;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashMap;
import java.util.LinkedHashMap;

/**
 * {@link MutableStat} 空表与未修饰拷贝快路径。
 * 保持 {@link MutableStatMutationMixin} 的 {@code PUTFIELD needsRecompute} 锚点完整不变。
 */
@Mixin(value = MutableStat.class, remap = false)
public abstract class MutableStatFastPathMixin {

    @Shadow
    private LinkedHashMap<String, MutableStat.StatMod> flatMods;

    @Shadow
    private LinkedHashMap<String, MutableStat.StatMod> percentMods;

    @Shadow
    private LinkedHashMap<String, MutableStat.StatMod> multMods;

    @Shadow
    private transient boolean needsRecompute;

    @Shadow
    public abstract boolean isUnmodified();

    @Shadow
    public abstract float getBaseValue();

    @Redirect(
            method = {
                    "unmodify(Ljava/lang/String;)V",
                    "unmodifyFlat(Ljava/lang/String;)V",
                    "unmodifyPercent(Ljava/lang/String;)V",
                    "unmodifyMult(Ljava/lang/String;)V"
            },
            at = @At(
                    value = "INVOKE",
                    target = "Ljava/util/HashMap;remove(Ljava/lang/Object;)Ljava/lang/Object;"
            )
    )
    private Object ssoptimizer$skipEmptyMapRemove(final HashMap<?, ?> map, final Object key) {
        return map.isEmpty() ? null : map.remove(key);
    }

    @Inject(method = "unmodify()V", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$skipNoopUnmodifyAll(final CallbackInfo ci) {
        if (!this.needsRecompute
                && (this.flatMods == null || this.flatMods.isEmpty())
                && (this.percentMods == null || this.percentMods.isEmpty())
                && (this.multMods == null || this.multMods.isEmpty())) {
            ci.cancel();
        }
    }

    @Inject(method = "createCopy()Lcom/fs/starfarer/api/combat/MutableStat;", at = @At("HEAD"), cancellable = true)
    private void ssoptimizer$fastCreateCopy(final CallbackInfoReturnable<MutableStat> cir) {
        if (this.isUnmodified()) {
            cir.setReturnValue(new MutableStat(this.getBaseValue()));
        }
    }
}
