package github.kasuminova.ssoptimizer.mixin.save.accessor;

import com.thoughtworks.xstream.core.util.ObjectIdDictionary;
import com.thoughtworks.xstream.io.path.PathTracker;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.thoughtworks.xstream.core.AbstractReferenceMarshaller")
public interface XStreamAbstractReferenceMarshallerAccessor {

    @Accessor(value = "references", remap = false)
    void ssoptimizer$setReferences(@Nullable ObjectIdDictionary references);

    @Accessor(value = "implicitElements", remap = false)
    void ssoptimizer$setImplicitElements(@Nullable ObjectIdDictionary implicitElements);

    @Accessor(value = "pathTracker", remap = false)
    void ssoptimizer$setPathTracker(@Nullable PathTracker pathTracker);

}
