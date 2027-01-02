package org.json;

import github.kasuminova.ssoptimizer.util.collection.SchemaStringMap;
import github.kasuminova.ssoptimizer.util.collection.StringKeySchema;
import github.kasuminova.ssoptimizer.util.text.JsonCommentStripper;
import org.junit.jupiter.api.Test;

import java.io.FilterReader;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class SsoJsonParserTest {

    @Test
    void parsesStandardAndLegacyPermissiveSyntax() throws Exception {
        final String input = """
                {
                  "name": "Onslaught",
                  'single': 'hello\\nworld\\u0021',
                  unquotedKey = 42;
                  arrowKey => true,
                  tuple: (1, , 3.5, "x",),
                  nested: {a: 1, b: [0x10, -0x2a, 999999999999, 010, +7, 1e-3, -0.0],},
                  empty: {},
                  emptyArr: [],
                  nil: null,
                }
                """;
        final JSONObject obj = new JSONObject(input);
        assertEquals("Onslaught", obj.getString("name"));
        assertEquals("hello\nworld!", obj.getString("single"));
        assertEquals(42, obj.getInt("unquotedKey"));
        assertTrue(obj.getBoolean("arrowKey"));
        assertTrue(obj.isNull("nil"));
        assertTrue(JSONObject.NULL.equals(null));
        assertEquals("null", obj.optString("nil", "fallback"));
        assertEquals("fallback", obj.optString("absent", "fallback"));

        final JSONArray tuple = obj.getJSONArray("tuple");
        assertEquals(4, tuple.length());
        assertEquals(1, tuple.getInt(0));
        assertTrue(tuple.isNull(1));
        assertEquals(3.5, tuple.getDouble(2), 1e-12);
        assertEquals("x", tuple.getString(3));

        final JSONArray nums = obj.getJSONObject("nested").getJSONArray("b");
        assertEquals(16, nums.getInt(0));
        assertEquals("-0x2a", nums.getString(1));
        assertInstanceOf(Long.class, nums.get(2));
        assertEquals(999999999999L, nums.getLong(2));
        assertEquals(10, nums.getInt(3));
        assertEquals(7, nums.getInt(4));
        assertEquals(1e-3, nums.getDouble(5), 1e-15);
        assertEquals(-0.0, nums.getDouble(6));
    }

    @Test
    void readerTokenerMatchesStringFastPath() throws Exception {
        final String json = "{\"id\":\"wpn_1\",\"slots\":[{\"x\":1.25,\"y\":-2.5},{\"x\":0,\"y\":10}],\"flag\":false}";
        final JSONObject fromString = new JSONObject(json);
        final JSONObject fromReader = new JSONObject(new JSONTokener(new StringReader(json)));
        assertEquals(fromString.toString(2), fromReader.toString(2));

        // 超过初始转义缓冲 128 字符的长转义字符串必须完整保留前缀与转义内容。
        final String longPrefix = "A".repeat(160);
        final String longEscaped = "{\"long\":\"" + longPrefix + "\\n" + "B".repeat(160) + "\\\"end\"}";
        assertEquals(longPrefix + "\n" + "B".repeat(160) + "\"end", new JSONObject(longEscaped).getString("long"));
    }

    @Test
    void parseObjectStrippingCommentsMatchesStripThenParse() throws Exception {
        final String commented = """
                # header comment
                {
                  "hullId": "paragon", # inline comment
                  "color": "#ff8800", # hash inside string must survive
                  "hits": 25000#tight comment right after number
                  ,
                  "flags": [
                    "CAPITAL", # array comment
                    "SHIELDED",
                  ],
                  "empty": "" # trailing
                }
                # footer comment
                """;
        final JSONObject viaDirect = SsoJsonAccess.parseObjectStrippingComments(commented);
        final JSONObject viaStrip = new JSONObject(JsonCommentStripper.strip(commented));
        assertEquals(viaStrip.toString(2), viaDirect.toString(2));
        assertEquals("#ff8800", viaDirect.getString("color"));
        assertEquals(25000, viaDirect.getInt("hits"));
    }

    @Test
    void stringToValueNumberAndFallbackBoundaries() throws Exception {
        assertEquals("", JSONObject.stringToValue(""));
        assertEquals(Boolean.TRUE, JSONObject.stringToValue("TRUE"));
        assertEquals(Boolean.FALSE, JSONObject.stringToValue("False"));
        assertEquals(JSONObject.NULL, JSONObject.stringToValue("NULL"));
        assertEquals(Integer.valueOf(255), JSONObject.stringToValue("0xff"));
        assertEquals("0xFFFFFFFF", JSONObject.stringToValue("0xFFFFFFFF"));
        assertEquals(Integer.valueOf(Integer.MIN_VALUE), JSONObject.stringToValue("-2147483648"));
        assertEquals(Long.valueOf(2147483648L), JSONObject.stringToValue("2147483648"));
        assertEquals("999999999999999999999999", JSONObject.stringToValue("999999999999999999999999"));
        assertEquals(Double.valueOf(0.5), JSONObject.stringToValue(".5"));
        assertEquals(".", JSONObject.stringToValue("."));
        assertEquals("-", JSONObject.stringToValue("-"));
        assertEquals("1.2.3", JSONObject.stringToValue("1.2.3"));
        assertEquals("123abc", JSONObject.stringToValue("123abc"));
        assertEquals(Double.valueOf(1.5), JSONObject.stringToValue("1.5 "));
        assertEquals(Double.valueOf(1.0), JSONObject.stringToValue("0x1.0p0"));

        final JSONObject hexQuoted = new JSONObject("{\"hex\":\"0x10\"}");
        assertEquals(-1.0, hexQuoted.optDouble("hex", -1.0), 1e-12);
        assertThrows(JSONException.class, () -> hexQuoted.getDouble("hex"));

        // Reader 流上超过 4096 字符的 skipTo 未命中必须准确回退至起始位置。
        final String longStream = "x".repeat(5000) + "tail";
        final JSONTokener readerTokener = new JSONTokener(new FilterReader(new StringReader(longStream)) {

            @Override
            public boolean markSupported() {
                return false;
            }

        });
        assertEquals(0, readerTokener.skipTo('Z'));
        assertEquals('x', readerTokener.next());
    }

    @Test
    void optMethodsNeverThrowOnMissingOrWrongTypes() throws Exception {
        final JSONObject obj = new JSONObject("{\"str\":\"abc\",\"numStr\":\"12.7\",\"boolStr\":\"true\",\"nullVal\":null}");
        assertFalse(obj.optBoolean("missing"));
        assertTrue(obj.optBoolean("missing", true));
        assertTrue(obj.optBoolean("boolStr", false));
        assertTrue(obj.optBoolean("str", true));

        assertEquals(0, obj.optInt("missing"));
        assertEquals(99, obj.optInt("missing", 99));
        assertEquals(12, obj.optInt("numStr", -1));
        assertEquals(-1, obj.optInt("str", -1));
        assertEquals(-1, obj.optInt("nullVal", -1));

        assertEquals(12L, obj.optLong("numStr", -1L));
        assertEquals(12.7, obj.optDouble("numStr", -1.0), 1e-12);
        assertTrue(Double.isNaN(obj.optDouble("missing")));
        assertEquals(-3.5, obj.optDouble("str", -3.5), 1e-12);
        assertNull(obj.optJSONObject("missing"));
        assertNull(obj.optJSONArray("str"));
    }

    @Test
    void schemaBackedJsonObjectBehavesIdenticallyToStandard() throws Exception {
        final StringKeySchema schema = StringKeySchema.of(new String[] {"id", "dmg", "tag"});
        final SchemaStringMap<Object> backing = new SchemaStringMap<>(schema);
        backing.setAtSlot(0, "tachyon_lance");
        backing.setAtSlot(1, "3000");
        backing.setAtSlot(2, "ENERGY");

        final JSONObject row = SsoJsonAccess.wrapSchemaMap(backing);
        assertEquals("tachyon_lance", row.getString("id"));
        assertEquals(3000, row.getInt("dmg"));
        assertEquals("ENERGY", row.optString("tag"));
        assertTrue(row.has("id"));
        assertFalse(row.has("extra"));

        row.put("extra", true);
        assertTrue(row.getBoolean("extra"));
        assertEquals(4, row.length());
        assertEquals("3000", row.remove("dmg"));
        assertFalse(row.has("dmg"));
        assertEquals("{\"extra\": true,\n  \"id\": \"tachyon_lance\",\n  \"tag\": \"ENERGY\"\n}".replace("{\"extra", "{\n  \"extra"),
                row.toString(2));
    }

    @Test
    void formattingQuotingAndWriterRoundTrip() throws Exception {
        assertEquals("\"a<\\/b\\u0000\\t\\n\"", JSONObject.quote("a</b\0\t\n"));
        assertEquals("10", JSONObject.doubleToString(10.0));
        assertEquals("10.25", JSONObject.doubleToString(10.2500));
        assertEquals("null", JSONObject.doubleToString(Double.NaN));

        final StringWriter sw = new StringWriter();
        new JSONWriter(sw).object().key("k").array().value(1).value(true).value("v").endArray().endObject();
        assertEquals("{\"k\":[1,true,\"v\"]}", sw.toString());

        final String built = new JSONStringer().object().key("a").value(2.5).endObject().toString();
        assertEquals("{\"a\":2.5}", built);

        final JSONObject src = new JSONObject("{\"b\":1,\"a\":[2,{\"c\":3}]}");
        final Iterator<?> sorted = src.sortedKeys();
        assertEquals("a", sorted.next());
        assertEquals("b", sorted.next());
        assertFalse(sorted.hasNext());
    }

    @Test
    void malformedInputsAndInvalidNumbersThrowJsonException() {
        assertThrows(JSONException.class, () -> new JSONObject(""));
        assertThrows(JSONException.class, () -> new JSONObject("{\"a\":1"));
        assertThrows(JSONException.class, () -> new JSONObject("{\"a\":1,\"a\":2}"));
        assertThrows(JSONException.class, () -> new JSONObject("{\"a\":\"unterminated\n\"}"));
        assertThrows(JSONException.class, () -> new JSONObject("{\"a\":\"\\q\"}"));
        assertThrows(JSONException.class, () -> new JSONArray("[1,2"));
        assertThrows(JSONException.class, () -> new JSONObject().put(null, "x"));
        assertThrows(JSONException.class, () -> new JSONObject().put("nan", Double.NaN));
        assertThrows(JSONException.class, () -> new JSONArray().put(Double.POSITIVE_INFINITY));
    }

    @Test
    void auxiliaryFormatsXmlJsonmlCdlCookieHttpRoundTrip() throws Exception {
        final JSONObject xmlObj = XML.toJSONObject("<root attr=\"1\"><item>alpha</item><item>2</item></root>");
        final JSONObject root = xmlObj.getJSONObject("root");
        assertEquals(1, root.getInt("attr"));
        assertEquals(2, root.getJSONArray("item").length());

        final JSONArray jml = JSONML.toJSONArray("<tag k=\"v\">hello</tag>");
        assertEquals("tag", jml.getString(0));
        assertEquals("v", jml.getJSONObject(1).getString("k"));
        assertEquals("<tag k=\"v\">hello</tag>", JSONML.toString(jml));

        final JSONArray cdl = CDL.toJSONArray("a,b\n1,two\n3,four\n");
        assertNotNull(cdl);
        assertEquals(2, cdl.length());
        assertEquals("two", cdl.getJSONObject(0).getString("b"));

        final JSONObject cookie = Cookie.toJSONObject("sid=abc;path=/a%20b;secure");
        assertEquals("sid", cookie.getString("name"));
        assertEquals("abc", cookie.getString("value"));
        assertEquals("/a b", cookie.getString("path"));
        assertEquals("abc def", Cookie.unescape("abc%20def"));
        assertTrue(cookie.getBoolean("secure"));

        final JSONObject cookies = CookieList.toJSONObject("a=1;b=2");
        assertEquals("1", cookies.getString("a"));
        assertEquals("2", cookies.getString("b"));

        final JSONObject http = HTTP.toJSONObject("GET /index.html HTTP/1.1\nHost: example.com\n");
        assertEquals("GET", http.getString("Method"));
        assertEquals("example.com", http.getString("Host"));

        final Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("list", List.of(1, 2));
        assertEquals(2, new JSONObject(raw).getJSONArray("list").length());
    }

}
