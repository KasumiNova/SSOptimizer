package ssoptimizer.standalone.mixin;

import com.thoughtworks.xstream.mapper.SecurityMapper;
import com.thoughtworks.xstream.security.AnyTypePermission;
import com.thoughtworks.xstream.security.TypePermission;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Overwrite;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "com.thoughtworks.xstream.XStream", remap = false)
public abstract class XStreamCompatMixin {

    @Shadow
    private int collectionUpdateLimit;

    @Shadow
    private SecurityMapper securityMapper;

    @Shadow
    public abstract void addPermission(TypePermission permission);

    @Inject(
            method = "<init>(Lcom/thoughtworks/xstream/converters/reflection/ReflectionProvider;"
                    + "Lcom/thoughtworks/xstream/io/HierarchicalStreamDriver;"
                    + "Lcom/thoughtworks/xstream/core/ClassLoaderReference;"
                    + "Lcom/thoughtworks/xstream/mapper/Mapper;"
                    + "Lcom/thoughtworks/xstream/converters/ConverterLookup;"
                    + "Lcom/thoughtworks/xstream/converters/ConverterRegistry;)V",
            at = @At("RETURN")
    )
    private void ssoptimizer$disableCollectionUpdateLimit(final CallbackInfo ci) {
        this.collectionUpdateLimit = 0;
    }

    @Overwrite
    protected void setupSecurity() {
        if (this.securityMapper != null) {
            addPermission(AnyTypePermission.ANY);
        }
    }

}
