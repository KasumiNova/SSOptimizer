package github.kasuminova.ssoptimizer.mixin.campaign;

import github.kasuminova.ssoptimizer.common.campaign.MemoryHostilityFlags;
import github.kasuminova.ssoptimizer.common.campaign.MemoryHostilityFlagsBridge;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.LinkedHashMap;

@Mixin(targets = GameMixinSignatures.Memory.TARGET_CLASS, remap = false)
public abstract class MemoryHostilityFlagsMixin implements MemoryHostilityFlagsBridge {

    @Unique
    private static final int FLAG_SCANNED = 8;

    @Shadow
    private @Nullable LinkedHashMap<String, Object> data;

    // 保守单调位掩码：bit 0..2 对应三类敌对记忆键，bit 3 表示已对当前 data 做过全量扫描；unset/过期无需清除标志位。
    @Unique
    private transient int ssoptimizer$cfaiFlags;

    @Inject(method = GameMixinSignatures.Memory.SET, at = @At("RETURN"), remap = false)
    private void ssoptimizer$onSet(final @Nullable String key, final @Nullable Object value, final CallbackInfo ci) {
        ssoptimizer$recordKeyWrite(key);
    }

    @Inject(method = GameMixinSignatures.Memory.SET_WITH_EXPIRE, at = @At("RETURN"), remap = false)
    private void ssoptimizer$onSetWithExpire(final @Nullable String key,
                                             final @Nullable Object value,
                                             final float expire,
                                             final CallbackInfo ci) {
        ssoptimizer$recordKeyWrite(key);
    }

    @Inject(method = GameMixinSignatures.Memory.CLEAR, at = @At("RETURN"), remap = false)
    private void ssoptimizer$onClear(final CallbackInfo ci) {
        this.ssoptimizer$cfaiFlags = FLAG_SCANNED;
    }

    @Inject(method = GameMixinSignatures.Memory.READ_RESOLVE, at = @At("HEAD"), remap = false)
    private void ssoptimizer$onReadResolve(final CallbackInfoReturnable<Object> cir) {
        this.ssoptimizer$cfaiFlags = 0;
    }

    @Override
    public int ssoptimizer$getCfaiHostilityFlags() {
        int flags = this.ssoptimizer$cfaiFlags;
        if ((flags & FLAG_SCANNED) == 0) {
            int scanned = FLAG_SCANNED;
            final LinkedHashMap<String, Object> map = this.data;
            if (map != null && !map.isEmpty()) {
                for (final String key : map.keySet()) {
                    scanned |= MemoryHostilityFlags.classifyKey(key);
                    if ((scanned & FLAG_ALL) == FLAG_ALL) {
                        break;
                    }
                }
            }
            this.ssoptimizer$cfaiFlags = scanned;
            flags = scanned;
        }
        return flags & FLAG_ALL;
    }

    @Unique
    private void ssoptimizer$recordKeyWrite(final @Nullable String key) {
        final int flags = this.ssoptimizer$cfaiFlags;
        if ((flags & FLAG_SCANNED) == 0) {
            return;
        }
        final int bit = MemoryHostilityFlags.classifyKey(key);
        if (bit != 0) {
            this.ssoptimizer$cfaiFlags = flags | bit;
        }
    }

}
