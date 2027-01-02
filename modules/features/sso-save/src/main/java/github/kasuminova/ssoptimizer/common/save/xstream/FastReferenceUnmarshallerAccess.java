package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.ConverterLookup;
import org.jspecify.annotations.Nullable;

public interface FastReferenceUnmarshallerAccess {

    ConverterLookup ssoptimizer$converterLookup();

    int ssoptimizer$converterVersion();

    boolean ssoptimizer$isReferenceable(Class<?> type);

    @Nullable
    String ssoptimizer$refAttrAlias();

    @Nullable
    Object ssoptimizer$convertKnown(@Nullable Object parent, Class<?> type, Converter converter);

}
