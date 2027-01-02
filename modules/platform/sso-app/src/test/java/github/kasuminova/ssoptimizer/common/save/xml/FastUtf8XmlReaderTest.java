package github.kasuminova.ssoptimizer.common.save.xml;

import com.thoughtworks.xstream.io.StreamException;
import github.kasuminova.ssoptimizer.common.save.xstream.XmlUtf8NameCache;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FastUtf8XmlReaderTest {

    @Test
    void roundTripsFastUtf8XmlWriterOutputWithTrickyCharactersAndPrimitives() {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final FastUtf8XmlWriter writer = new FastUtf8XmlWriter(out, 4096, 4, true);

        final String trickyAttr = "a\"b&c<d>e\tf\ng\rh 中文🚀";
        final String trickyText = "1 < 2 & 3 > 0\r\nline2\t中文🚀";
        writer.startNode("Root$Inner_Name");
        writer.addAttribute("k_1$a", trickyAttr);
        writer.addEncodedIntAttribute(XmlUtf8NameCache.encodeAttrPrefix("z"), 42);
        writer.writeEncodedLeafInt(XmlUtf8NameCache.encode("minI"), Integer.MIN_VALUE);
        writer.writeEncodedLeafInt(XmlUtf8NameCache.encode("maxI"), Integer.MAX_VALUE);
        writer.writeEncodedLeafLong(XmlUtf8NameCache.encode("minL"), Long.MIN_VALUE);
        writer.writeEncodedLeafLong(XmlUtf8NameCache.encode("maxL"), Long.MAX_VALUE);
        writer.writeEncodedLeafBoolean(XmlUtf8NameCache.encode("bt"), true);
        writer.writeEncodedLeafBoolean(XmlUtf8NameCache.encode("bf"), false);
        writer.writeEncodedLeafFloat(XmlUtf8NameCache.encode("fl"), -12.5f);
        writer.writeEncodedLeafDouble(XmlUtf8NameCache.encode("db"), 3.141592653589793d);
        writer.writeEncodedLeafString(XmlUtf8NameCache.encode("txt"), trickyText);
        writer.writeEncodedLeafString(XmlUtf8NameCache.encode("empty"), "");
        writer.startNode("selfClose");
        writer.addAttribute("ref", "1a");
        writer.endNode();
        writer.endNode();
        writer.flush();

        final TrackingInputStream in = new TrackingInputStream(out.toByteArray());
        final FastUtf8XmlReader reader = new FastUtf8XmlReader(in, 4096);

        assertEquals("Root$Inner_Name", reader.getNodeName());
        assertEquals(2, reader.getAttributeCount());
        assertEquals("k_1$a", reader.getAttributeName(0));
        assertEquals(trickyAttr, reader.getAttribute("k_1$a"));
        assertEquals("42", reader.getAttribute("z"));
        assertNull(reader.getAttribute("missing"));

        assertEquals("minI", reader.peekNextChild());
        reader.moveDown();
        assertEquals(Integer.MIN_VALUE, reader.getValueAsInt());
        reader.moveUp();

        reader.moveDown();
        assertEquals("maxI", reader.getNodeName());
        assertEquals(Integer.MAX_VALUE, reader.getValueAsInt());
        reader.moveUp();

        reader.moveDown();
        assertEquals(Long.MIN_VALUE, reader.getValueAsLong());
        reader.moveUp();

        reader.moveDown();
        assertEquals(Long.MAX_VALUE, reader.getValueAsLong());
        reader.moveUp();

        reader.moveDown();
        assertTrue(reader.getValueAsBoolean());
        reader.moveUp();

        reader.moveDown();
        assertFalse(reader.getValueAsBoolean());
        reader.moveUp();

        reader.moveDown();
        assertEquals(-12.5f, reader.getValueAsFloat());
        reader.moveUp();

        reader.moveDown();
        assertEquals(3.141592653589793d, reader.getValueAsDouble());
        reader.moveUp();

        reader.moveDown();
        assertEquals(trickyText, reader.getValue());
        reader.moveUp();

        reader.moveDown();
        assertEquals("", reader.getValue());
        reader.moveUp();

        reader.moveDown();
        assertEquals("selfClose", reader.getNodeName());
        assertEquals("1a", reader.getAttribute("ref"));
        assertFalse(reader.hasMoreChildren());
        assertEquals("", reader.getValue());
        reader.moveUp();

        assertFalse(reader.hasMoreChildren());
        assertNull(reader.peekNextChild());
        reader.close();
        assertFalse(in.closed, "FastUtf8XmlReader.close 不得关闭底层 InputStream");
    }

    @Test
    void parsesBomCommentsCdataEntitiesOctalNumbersAndSkipsUnreadSubtreesAcrossBuffers() {
        final StringBuilder big = new StringBuilder();
        for (int i = 0; i < 1500; i++) {
            big.append("星域").append(i).append("&amp;");
        }
        final String xml = "\uFEFF<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n"
                + "<!-- 注释 -->\n"
                + "<!DOCTYPE root [<!ENTITY ignored \"x\">]>\n"
                + "<root a='x&#x9;y\tz\r\nw'>\n"
                + "  <cdata><![CDATA[raw <tag> & ]]>&#65;&#x1F680;</cdata>\n"
                + "  <octal>010</octal>\n"
                + "  <skipMe><nested attr=\"v\"><deep>text</deep></nested><self/></skipMe>\n"
                + "  <large>" + big + "</large>\n"
                + "  <crlf>a\r\nb\rc</crlf>\n"
                + "</root>\n";

        final FastUtf8XmlReader reader = new FastUtf8XmlReader(
                new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), 4096);
        assertEquals("root", reader.getNodeName());
        assertEquals("x\ty z w", reader.getAttribute("a"));

        reader.moveDown();
        assertEquals("cdata", reader.getNodeName());
        assertEquals("raw <tag> & A🚀", reader.getValue());
        reader.moveUp();

        reader.moveDown();
        assertEquals("octal", reader.getNodeName());
        assertEquals(8, reader.getValueAsInt());
        reader.moveUp();

        // 不消费 skipMe 的子节点，直接 moveUp 验证整棵子树被安全跳过
        reader.moveDown();
        assertEquals("skipMe", reader.getNodeName());
        assertTrue(reader.hasMoreChildren());
        reader.moveUp();

        reader.moveDown();
        assertEquals("large", reader.getNodeName());
        final String expectedBig = big.toString().replace("&amp;", "&");
        assertEquals(expectedBig, reader.getValue());
        reader.moveUp();

        reader.moveDown();
        assertEquals("crlf", reader.getNodeName());
        assertEquals("a\nb\nc", reader.getValue());
        reader.moveUp();

        assertFalse(reader.hasMoreChildren());
    }

    @Test
    void rejectsMalformedNumericEntitiesAndInvalidUtf8Sequences() {
        final FastUtf8XmlReader emptyHex = new FastUtf8XmlReader(
                new ByteArrayInputStream("<r>&#x;</r>".getBytes(StandardCharsets.UTF_8)));
        assertThrows(StreamException.class, emptyHex::getValue);

        final FastUtf8XmlReader outOfRange = new FastUtf8XmlReader(
                new ByteArrayInputStream("<r>&#x110000;</r>".getBytes(StandardCharsets.UTF_8)));
        assertThrows(StreamException.class, outOfRange::getValue);

        final FastUtf8XmlReader surrogateRef = new FastUtf8XmlReader(
                new ByteArrayInputStream("<r>&#xD800;</r>".getBytes(StandardCharsets.UTF_8)));
        assertThrows(StreamException.class, surrogateRef::getValue);

        final byte[] badUtf8 = new byte[] {'<', 'r', '>', (byte) 0xC0, (byte) 0xAF, '<', '/', 'r', '>'};
        final FastUtf8XmlReader overlong = new FastUtf8XmlReader(new ByteArrayInputStream(badUtf8));
        assertThrows(StreamException.class, overlong::getValue);
    }

    private static final class TrackingInputStream extends ByteArrayInputStream {

        boolean closed;

        TrackingInputStream(final byte[] buf) {
            super(buf);
        }

        @Override
        public void close() {
            closed = true;
        }

    }

}
