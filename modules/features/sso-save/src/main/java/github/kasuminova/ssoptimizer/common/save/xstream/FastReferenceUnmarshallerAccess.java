package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.ConverterLookup;

public interface FastReferenceUnmarshallerAccess {

    ConverterLookup ssoptimizer$converterLookup();

    int ssoptimizer$converterVersion();

    boolean ssoptimizer$isReferenceable(Class<?> type);

    String ssoptimizer$refAttrAlias();

    Object ssoptimizer$convertKnown(Object parent, Class<?> type, Converter converter);

}
