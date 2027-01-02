package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.ConverterLookup;

public interface FastReferenceMarshallerAccess {

    ConverterLookup ssoptimizer$converterLookup();

    int ssoptimizer$converterVersion();

    boolean ssoptimizer$isImmutableValueType(Class<?> type);

    void ssoptimizer$convertKnown(Object item, Converter converter);

}
