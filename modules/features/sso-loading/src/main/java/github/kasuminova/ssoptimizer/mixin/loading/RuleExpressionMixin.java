package github.kasuminova.ssoptimizer.mixin.loading;

import github.kasuminova.ssoptimizer.common.loading.spec.RuleCommandClassResolver;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;

import java.util.List;

@Mixin(targets = GameClassNames.RULE_EXPRESSION_DOTTED, remap = false)
public abstract class RuleExpressionMixin {

    @Shadow
    @Final
    private static List<String> commandPackages;

    @Overwrite(remap = false)
    public static String getCommandClass(final String command) {
        return RuleCommandClassResolver.resolveGameCommand(command, commandPackages);
    }

}
