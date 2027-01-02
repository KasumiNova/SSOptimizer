package github.kasuminova.ssoptimizer.mixin.render.accessor;

import com.fs.util.container.repo.ObjectRepository;
import github.kasuminova.ssoptimizer.mapping.GameClassNames;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = GameClassNames.LISTENER_REGISTRY_DOTTED, remap = false)
public interface ListenerRegistryAccessor {

    @Accessor("repository")
    ObjectRepository ssoptimizer$getRepository();

}
