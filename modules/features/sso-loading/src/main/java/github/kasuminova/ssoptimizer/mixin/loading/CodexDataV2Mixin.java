package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.api.impl.codex.CodexDataV2;
import github.kasuminova.ssoptimizer.common.loading.spec.BlueprintTagFilter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(value = CodexDataV2.class, remap = false)
public abstract class CodexDataV2Mixin {

    @Redirect(
            method = "init()V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/fs/starfarer/api/impl/codex/CodexDataV2;linkRelatedEntries()V"
            ),
            require = 1,
            remap = false
    )
    private static void ssoptimizer$linkRelatedEntriesWithTagIndex() {
        try (BlueprintTagFilter.Session ignored = BlueprintTagFilter.openCodexSession()) {
            CodexDataV2.linkRelatedEntries();
        }
    }

}
