package github.kasuminova.ssoptimizer.mixin.render.accessor;

import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(targets = GameClassNames.OBJECT_REPOSITORY_DOTTED, remap = false)
public interface ObjectRepositoryAccessor {

    @Accessor("lists")
    Map<?, ?> ssoptimizer$getLists();

}
