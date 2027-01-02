package github.kasuminova.ssoptimizer.mixin.loading;

import com.fs.starfarer.api.util.Misc;
import github.kasuminova.ssoptimizer.common.loading.spec.RuleTokenizer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;

import java.util.List;

@Mixin(value = Misc.class, remap = false)
public abstract class MiscTokenizerMixin {

    @Overwrite(remap = false)
    public static List<Misc.Token> tokenize(final String str) {
        return RuleTokenizer.tokenize(str);
    }

}
