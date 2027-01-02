package github.kasuminova.ssoptimizer.mixin.save.accessor;

import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.thoughtworks.xstream.io.WriterWrapper")
public interface XStreamWriterWrapperAccessor {

    @Accessor(value = "wrapped", remap = false)
    HierarchicalStreamWriter ssoptimizer$getWrapped();

}
