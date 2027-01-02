package github.kasuminova.ssoptimizer.common.save.xml;

import github.kasuminova.ssoptimizer.common.save.xstream.XmlUtf8NameCache;
import org.junit.jupiter.api.Test;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FastUtf8XmlWriterTest {

    @Test
    void escapesTextAndAttributesAndRoundTripsThroughStax() throws Exception {
        final TrackingOutputStream out = new TrackingOutputStream();
        final FastUtf8XmlWriter writer = new FastUtf8XmlWriter(out, 4096, 4, true);

        final String trickyAttr = "a\"b&c<d>e\tf\ng\rh 中文🚀";
        final String trickyText = "1 < 2 & 3 > 0\r\nline2\t中文🚀";
        writer.startNode("Root$Inner_Name");
        writer.addAttribute("k_1$a", trickyAttr);
        writer.addEncodedIntAttribute(XmlUtf8NameCache.encodeAttrPrefix("minI"), Integer.MIN_VALUE);
        writer.addEncodedIntAttribute(XmlUtf8NameCache.encodeAttrPrefix("maxI"), Integer.MAX_VALUE);
        writer.addEncodedLongAttribute(XmlUtf8NameCache.encodeAttrPrefix("minL"), Long.MIN_VALUE);
        writer.addEncodedLongAttribute(XmlUtf8NameCache.encodeAttrPrefix("maxL"), Long.MAX_VALUE);
        writer.addEncodedBooleanAttribute(XmlUtf8NameCache.encodeAttrPrefix("t"), true);
        writer.addEncodedBooleanAttribute(XmlUtf8NameCache.encodeAttrPrefix("f"), false);
        writer.addEncodedFloatAttribute(XmlUtf8NameCache.encodeAttrPrefix("fl"), -12.5f);
        writer.addEncodedDoubleAttribute(XmlUtf8NameCache.encodeAttrPrefix("db"), 3.141592653589793d);
        writer.addEncodedIdAttribute(XmlUtf8NameCache.encodeAttrPrefix("z"), 46_655);

        writer.writeEncodedLeafInt(XmlUtf8NameCache.encode("i"), -42);
        writer.writeEncodedLeafLong(XmlUtf8NameCache.encode("l"), 987_654_321_012L);
        writer.writeEncodedLeafBoolean(XmlUtf8NameCache.encode("b"), true);
        writer.writeEncodedLeafFloat(XmlUtf8NameCache.encode("fl"), Float.NaN);
        writer.writeEncodedLeafDouble(XmlUtf8NameCache.encode("db"), Double.POSITIVE_INFINITY);
        writer.writeEncodedLeafString(XmlUtf8NameCache.encode("txt"), trickyText);
        writer.writeEncodedLeafString(XmlUtf8NameCache.encode("empty"), "");

        writer.startNode("selfClose");
        writer.addAttribute("ref", "z9");
        writer.endNode();

        writer.endNode();
        writer.flush();

        assertFalse(out.closed, "FastUtf8XmlWriter.flush/close 不得关闭底层 OutputStream");
        assertTrue(out.flushed);

        final String xml = out.toString(StandardCharsets.UTF_8);
        assertTrue(xml.startsWith("<?xml version=\"1.0\" ?><Root_-Inner__Name "));
        assertTrue(xml.contains("<selfClose ref=\"z9\"/>"));
        assertTrue(xml.contains("<empty></empty>"));

        final XMLStreamReader reader = XMLInputFactory.newInstance()
                .createXMLStreamReader(new ByteArrayInputStream(out.toByteArray()), "UTF-8");
        final Map<String, String> rootAttrs = new LinkedHashMap<>();
        final Map<String, String> elements = new LinkedHashMap<>();
        String currentElem = null;
        final StringBuilder textBuf = new StringBuilder();
        while (reader.hasNext()) {
            final int ev = reader.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                final String name = reader.getLocalName();
                if ("Root_-Inner__Name".equals(name)) {
                    for (int i = 0; i < reader.getAttributeCount(); i++) {
                        rootAttrs.put(reader.getAttributeLocalName(i), reader.getAttributeValue(i));
                    }
                } else {
                    currentElem = name;
                    textBuf.setLength(0);
                }
            } else if (ev == XMLStreamConstants.CHARACTERS && currentElem != null) {
                textBuf.append(reader.getText());
            } else if (ev == XMLStreamConstants.END_ELEMENT && currentElem != null) {
                elements.put(currentElem, textBuf.toString());
                currentElem = null;
            }
        }

        assertEquals(trickyAttr, rootAttrs.get("k__1_-a"));
        assertEquals(Integer.toString(Integer.MIN_VALUE), rootAttrs.get("minI"));
        assertEquals(Integer.toString(Integer.MAX_VALUE), rootAttrs.get("maxI"));
        assertEquals(Long.toString(Long.MIN_VALUE), rootAttrs.get("minL"));
        assertEquals(Long.toString(Long.MAX_VALUE), rootAttrs.get("maxL"));
        assertEquals("true", rootAttrs.get("t"));
        assertEquals("false", rootAttrs.get("f"));
        assertEquals("-12.5", rootAttrs.get("fl"));
        assertEquals("3.141592653589793", rootAttrs.get("db"));
        assertEquals("zzz", rootAttrs.get("z"));

        assertEquals("-42", elements.get("i"));
        assertEquals("987654321012", elements.get("l"));
        assertEquals("true", elements.get("b"));
        assertEquals("NaN", elements.get("fl"));
        assertEquals("Infinity", elements.get("db"));
        assertEquals(trickyText, elements.get("txt"));
        assertEquals("", elements.get("empty"));
    }

    @Test
    void writesMultiChunkLargePayloadAcrossChunkBoundaries() throws Exception {
        final TrackingOutputStream out = new TrackingOutputStream();
        final FastUtf8XmlWriter writer = new FastUtf8XmlWriter(out, 4096, 4, true);

        final StringBuilder large = new StringBuilder(30_000);
        for (int i = 0; i < 3000; i++) {
            large.append("段").append(i).append("&<>");
        }
        final String expected = large.toString();

        writer.startNode("blob");
        writer.setValue(expected);
        writer.endNode();
        writer.close();

        assertFalse(out.closed);
        final XMLStreamReader reader = XMLInputFactory.newInstance()
                .createXMLStreamReader(new ByteArrayInputStream(out.toByteArray()), "UTF-8");
        final StringBuilder actual = new StringBuilder();
        while (reader.hasNext()) {
            if (reader.next() == XMLStreamConstants.CHARACTERS) {
                actual.append(reader.getText());
            }
        }
        assertEquals(expected, actual.toString());
    }

    private static final class TrackingOutputStream extends ByteArrayOutputStream {

        boolean flushed;
        boolean closed;

        @Override
        public void flush() {
            flushed = true;
        }

        @Override
        public void close() {
            closed = true;
        }

    }

}
