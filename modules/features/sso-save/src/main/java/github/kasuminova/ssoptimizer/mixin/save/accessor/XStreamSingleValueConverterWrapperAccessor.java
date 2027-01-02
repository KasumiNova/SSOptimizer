package github.kasuminova.ssoptimizer.mixin.save.accessor;

import com.thoughtworks.xstream.converters.SingleValueConverter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.thoughtworks.xstream.converters.SingleValueConverterWrapper")
public interface XStreamSingleValueConverterWrapperAccessor {

    @Accessor(value = "wrapped", remap = false)
    SingleValueConverter ssoptimizer$getWrapped();

}
