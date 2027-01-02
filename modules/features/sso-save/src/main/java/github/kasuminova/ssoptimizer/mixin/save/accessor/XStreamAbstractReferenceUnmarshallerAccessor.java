package github.kasuminova.ssoptimizer.mixin.save.accessor;

import com.thoughtworks.xstream.core.util.FastStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(targets = "com.thoughtworks.xstream.core.AbstractReferenceUnmarshaller")
public interface XStreamAbstractReferenceUnmarshallerAccessor {

    @Accessor(value = "values", remap = false)
    void ssoptimizer$setValues(@Nullable Map values);

    @Accessor(value = "parentStack", remap = false)
    void ssoptimizer$setParentStack(@Nullable FastStack parentStack);

}
