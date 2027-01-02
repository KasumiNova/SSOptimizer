package github.kasuminova.ssoptimizer.mixin.save;

import com.thoughtworks.xstream.io.HierarchicalStreamReader;
import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import github.kasuminova.ssoptimizer.common.config.SsoConfig;
import github.kasuminova.ssoptimizer.common.config.SsoConfigSchema;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlReader;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlWriter;
import github.kasuminova.ssoptimizer.mapping.GameMixinSignatures;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.InputStream;
import java.io.OutputStream;

@Mixin(targets = GameMixinSignatures.SaveXmlDriver.TARGET_CLASS)
public abstract class SaveXmlDriverMixin {

    @Inject(
            method = GameMixinSignatures.SaveXmlDriver.CREATE_WRITER,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$createFastUtf8Writer(final OutputStream out,
                                                  final CallbackInfoReturnable<HierarchicalStreamWriter> cir) {
        if (SsoConfig.getBoolean(SsoConfigSchema.SAVE_QUEUED_XML_WRITER)) {
            cir.setReturnValue(new FastUtf8XmlWriter(out));
        }
    }

    @Inject(
            method = GameMixinSignatures.SaveXmlDriver.CREATE_READER,
            at = @At("HEAD"),
            cancellable = true,
            remap = false
    )
    private void ssoptimizer$createFastUtf8Reader(final InputStream in,
                                                  final CallbackInfoReturnable<HierarchicalStreamReader> cir) {
        if (SsoConfig.getBoolean(SsoConfigSchema.SAVE_QUEUED_XML_WRITER)) {
            cir.setReturnValue(new FastUtf8XmlReader(in));
        }
    }

}
