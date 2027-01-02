package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.MarshallingContext;
import com.thoughtworks.xstream.converters.UnmarshallingContext;
import com.thoughtworks.xstream.core.AbstractReferenceMarshaller;
import com.thoughtworks.xstream.core.DefaultConverterLookup;
import com.thoughtworks.xstream.core.TreeMarshaller;
import com.thoughtworks.xstream.io.HierarchicalStreamReader;
import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import com.thoughtworks.xstream.mapper.DefaultMapper;
import com.thoughtworks.xstream.mapper.ImmutableTypesMapper;
import com.thoughtworks.xstream.mapper.SystemAttributeAliasingMapper;
import github.kasuminova.ssoptimizer.common.save.xml.FastUtf8XmlWriter;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FastReferenceByIdStateTest {

    @Test
    void emitsIdOnceCrossReferencesAndHandlesSameNodeReplaceAndAncestorSkipping() {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final FastUtf8XmlWriter writer = new FastUtf8XmlWriter(out, 4096, 4, false);

        final DefaultConverterLookup lookup = new DefaultConverterLookup();
        final SystemAttributeAliasingMapper mapper = new SystemAttributeAliasingMapper(
                new ImmutableTypesMapper(new DefaultMapper(getClass().getClassLoader())));
        mapper.addAliasFor("id", "z");
        mapper.addAliasFor("reference", "ref");

        final TreeMarshaller owner = new TreeMarshaller(writer, lookup, mapper);
        final FastReferenceByIdState state = new FastReferenceByIdState(owner, lookup, mapper, writer, writer, 1);

        final Object root = new Object();
        final Object shared = new Object();
        final Object original = new Object();
        final Object replacement = new Object();

        final Converter leafConverter = new NoOpConverter();
        final Converter replacementConverter = new NoOpConverter() {

            @Override
            public void marshal(final Object source, final HierarchicalStreamWriter w, final MarshallingContext ctx) {
                w.setValue("replaced");
            }

        };
        final Converter originalConverter = new NoOpConverter() {

            @Override
            public void marshal(final Object source, final HierarchicalStreamWriter w, final MarshallingContext ctx) {
                state.replace(source, replacement);
                state.convert(replacement, replacementConverter);
            }

        };
        final Converter rootConverter = new NoOpConverter() {

            @Override
            public void marshal(final Object source, final HierarchicalStreamWriter w, final MarshallingContext ctx) {
                w.startNode("first");
                state.convert(shared, leafConverter);
                w.endNode();

                w.startNode("second");
                state.convert(shared, leafConverter);
                w.endNode();

                w.startNode("rep");
                state.convert(original, originalConverter);
                w.endNode();

                w.startNode("repRef");
                state.convert(replacement, replacementConverter);
                w.endNode();

                // 模拟父节点在子节点之后不打开新节点直接调用 convert：此时 currentNodeId < lastNodeId，不得补写重复 z 属性。
                state.convert(new Object(), leafConverter);
            }

        };

        state.prepareForRoot(root);
        writer.startNode("root");
        state.convert(root, rootConverter);
        writer.endNode();
        writer.flush();

        final String xml = out.toString(StandardCharsets.UTF_8);
        assertEquals(
                "<root z=\"1\"><first z=\"2\"/><second ref=\"2\"/><rep z=\"3\">replaced</rep><repRef ref=\"3\"/></root>",
                xml);
        assertEquals("2", state.lookupReference(shared));
        assertEquals("3", state.lookupReference(replacement));

        final Object implicit = new Object();
        state.registerImplicit(implicit);
        assertThrows(AbstractReferenceMarshaller.ReferencedImplicitElementException.class,
                () -> state.registerImplicit(implicit));
        assertTrue(state.referenceCount() >= 3);
    }

    private static class NoOpConverter implements Converter {

        @Override
        public void marshal(final Object source, final HierarchicalStreamWriter writer, final MarshallingContext context) {
        }

        @Override
        public @Nullable Object unmarshal(final HierarchicalStreamReader reader, final UnmarshallingContext context) {
            return null;
        }

        @Override
        public boolean canConvert(final Class type) {
            return true;
        }

    }

}
