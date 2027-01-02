package github.kasuminova.ssoptimizer.mixin.core;

import com.fs.starfarer.util.ScissorStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Stack;

@Mixin(value = ScissorStack.class, remap = false)
public interface ScissorStackAccessor {

    @Accessor("rectStack")
    static Stack<?> ssoptimizer$getRectStack() {
        throw new AssertionError();
    }

}
