package github.kasuminova.ssoptimizer.mixin.save.accessor;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.ErrorWriter;
import com.thoughtworks.xstream.core.util.FastStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(targets = "com.thoughtworks.xstream.core.TreeUnmarshaller")
public interface XStreamTreeUnmarshallerAccessor {

    @Accessor(value = "types", remap = false)
    FastStack ssoptimizer$getTypes();

    @Invoker(value = "addInformationTo", remap = false)
    void ssoptimizer$addInformationTo(ErrorWriter errorWriter, Class type, Converter converter, @Nullable Object parent);

}
