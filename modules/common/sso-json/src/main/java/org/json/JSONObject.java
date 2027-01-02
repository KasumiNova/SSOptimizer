package org.json;

import github.kasuminova.ssoptimizer.util.collection.SchemaStringMap;
import github.kasuminova.ssoptimizer.util.collection.StringMap;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;

public class JSONObject {

    private static final class Null {

        @Override
        protected Object clone() {
            return this;
        }

        @Override
        public boolean equals(final @Nullable Object object) {
            return object == null || object == this;
        }

        @Override
        public int hashCode() {
            return 0;
        }

        @Override
        public String toString() {
            return "null";
        }

    }

    public static final Object NULL = new Null();

    // 常规对象直接持有 StringMap（强类型查找无接口虚派发）；CSV 同构行持有 SchemaStringMap。
    private @Nullable StringMap<Object>       map;
    private @Nullable SchemaStringMap<Object> schemaMap;

    public JSONObject() {
        this.map = new StringMap<>();
    }

    JSONObject(final StringMap<Object> backingMap) {
        this.map = backingMap;
    }

    JSONObject(final SchemaStringMap<Object> backingSchemaMap) {
        this.schemaMap = backingSchemaMap;
    }

    public JSONObject(final @Nullable JSONObject jo, final @Nullable String @Nullable [] names) {
        this();
        if (jo != null && names != null) {
            for (final String name : names) {
                if (name != null && !has(name)) {
                    final Object value = jo.opt(name);
                    if (value != null) {
                        try {
                            put(name, value);
                        } catch (final JSONException ignored) {
                            // 保持与 2010 版 org.json 构造器行为一致：跳过无效值。
                        }
                    }
                }
            }
        }
    }

    public JSONObject(final JSONTokener x) throws JSONException {
        if (x.isStringFastPathAtStart() && x.source != null) {
            this.map = FastJsonParser.parseObject(x.source, false);
            return;
        }
        this.map = new StringMap<>();
        parseFromTokener(x);
    }

    @SuppressWarnings("rawtypes")
    public JSONObject(final @Nullable Map map) {
        if (map == null) {
            this.map = new StringMap<>();
            return;
        }
        this.map = new StringMap<>(map.size());
        for (final Object obj : map.entrySet()) {
            final Map.Entry<?, ?> entry = (Map.Entry<?, ?>) obj;
            final Object value = entry.getValue();
            if (value != null) {
                final Object wrapped = wrap(value);
                if (wrapped != null) {
                    this.map.put(String.valueOf(entry.getKey()), wrapped);
                }
            }
        }
    }

    public JSONObject(final @Nullable Object bean) {
        this();
        populateMap(bean);
    }

    public JSONObject(final Object object, final @Nullable String[] names) {
        this();
        final Class<?> c = object.getClass();
        for (final String name : names) {
            if (name == null) {
                continue;
            }
            try {
                putOpt(name, c.getField(name).get(object));
            } catch (final Exception ignored) {
                // 保持与 2010 版 org.json 反射字段构造器一致：忽略不存在或不可访问字段。
            }
        }
    }

    public JSONObject(final @Nullable String source) throws JSONException {
        if (source == null) {
            throw new JSONException("A JSONObject text must begin with '{' at 0 [character 1 line 1]");
        }
        this.map = FastJsonParser.parseObject(source, false);
    }

    static JSONObject parseStrippingComments(final @Nullable String source) throws JSONException {
        if (source == null) {
            throw new JSONException("A JSONObject text must begin with '{' at 0 [character 1 line 1]");
        }
        return new JSONObject(FastJsonParser.parseObject(source, true));
    }

    static JSONObject wrapSchemaMap(final SchemaStringMap<Object> backing) {
        return new JSONObject(backing);
    }

    private void parseFromTokener(final JSONTokener x) throws JSONException {
        if (x.nextClean() != '{') {
            throw x.syntaxError("A JSONObject text must begin with '{'");
        }
        for (;;) {
            char c = x.nextClean();
            switch (c) {
                case 0 -> throw x.syntaxError("A JSONObject text must end with '}'");
                case '}' -> {
                    return;
                }
                default -> {
                    x.back();
                    final String key = x.nextValue().toString();
                    c = x.nextClean();
                    if (c == '=') {
                        if (x.next() != '>') {
                            x.back();
                        }
                    } else if (c != ':') {
                        throw x.syntaxError("Expected a ':' after a key");
                    }
                    putOnce(key, x.nextValue());
                    switch (x.nextClean()) {
                        case ';', ',' -> {
                            if (x.nextClean() == '}') {
                                return;
                            }
                            x.back();
                        }
                        case '}' -> {
                            return;
                        }
                        default -> throw x.syntaxError("Expected a ',' or '}'");
                    }
                }
            }
        }
    }

    public JSONObject accumulate(final @Nullable String key, final @Nullable Object value) throws JSONException {
        testValidity(value);
        final Object object = opt(key);
        if (object == null) {
            put(key, value instanceof JSONArray ? new JSONArray().put(value) : value);
        } else if (object instanceof JSONArray arr) {
            arr.put(value);
        } else {
            put(key, new JSONArray().put(object).put(value));
        }
        return this;
    }

    public JSONObject append(final @Nullable String key, final @Nullable Object value) throws JSONException {
        testValidity(value);
        final Object object = opt(key);
        if (object == null) {
            put(key, new JSONArray().put(value));
        } else if (object instanceof JSONArray arr) {
            put(key, arr.put(value));
        } else {
            throw new JSONException("JSONObject[" + key + "] is not a JSONArray.");
        }
        return this;
    }

    public static String doubleToString(final double d) {
        if (Double.isInfinite(d) || Double.isNaN(d)) {
            return "null";
        }
        return trimTrailingZeros(Double.toString(d));
    }

    public Object get(final String key) throws JSONException {
        final Object object = opt(key);
        if (object == null) {
            throw new JSONException("JSONObject[" + quote(key) + "] not found.");
        }
        return object;
    }

    public boolean getBoolean(final String key) throws JSONException {
        final Object object = get(key);
        if (object == Boolean.FALSE || (object instanceof String s && s.equalsIgnoreCase("false"))) {
            return false;
        }
        if (object == Boolean.TRUE || (object instanceof String s && s.equalsIgnoreCase("true"))) {
            return true;
        }
        throw new JSONException("JSONObject[" + quote(key) + "] is not a Boolean.");
    }

    public double getDouble(final String key) throws JSONException {
        final Object object = get(key);
        if (object instanceof Number n) {
            return n.doubleValue();
        }
        if (object instanceof String s) {
            final Double parsed = parseStringToDoubleOrNull(s);
            if (parsed != null) {
                return parsed.doubleValue();
            }
        }
        throw new JSONException("JSONObject[" + quote(key) + "] is not a number.");
    }

    public int getInt(final String key) throws JSONException {
        final Object object = get(key);
        if (object instanceof Number n) {
            return n.intValue();
        }
        return (int) getDouble(key);
    }

    public JSONArray getJSONArray(final String key) throws JSONException {
        final Object object = get(key);
        if (object instanceof JSONArray arr) {
            return arr;
        }
        throw new JSONException("JSONObject[" + quote(key) + "] is not a JSONArray.");
    }

    public JSONObject getJSONObject(final String key) throws JSONException {
        final Object object = get(key);
        if (object instanceof JSONObject jo) {
            return jo;
        }
        throw new JSONException("JSONObject[" + quote(key) + "] is not a JSONObject.");
    }

    public long getLong(final String key) throws JSONException {
        final Object object = get(key);
        if (object instanceof Number n) {
            return n.longValue();
        }
        return (long) getDouble(key);
    }

    public static String @Nullable [] getNames(final @Nullable JSONObject jo) {
        if (jo == null) {
            return null;
        }
        final int length = jo.length();
        if (length == 0) {
            return null;
        }
        return jo.schemaMap != null ? jo.schemaMap.nonNullKeysArray() : Objects.requireNonNull(jo.map).nonNullKeysArray();
    }

    public static String @Nullable [] getNames(final @Nullable Object object) {
        if (object == null) {
            return null;
        }
        final Field[] fields = object.getClass().getFields();
        final int length = fields.length;
        if (length == 0) {
            return null;
        }
        final String[] names = new String[length];
        for (int i = 0; i < length; i++) {
            names[i] = fields[i].getName();
        }
        return names;
    }

    public String getString(final String key) throws JSONException {
        return get(key).toString();
    }

    public boolean has(final @Nullable String key) {
        if (key == null) {
            return false;
        }
        return schemaMap != null ? schemaMap.containsKey(key) : Objects.requireNonNull(map).containsKey(key);
    }

    public JSONObject increment(final String key) throws JSONException {
        final Object value = opt(key);
        if (value == null) {
            put(key, 1);
        } else if (value instanceof Integer i) {
            put(key, i.intValue() + 1);
        } else if (value instanceof Long l) {
            put(key, l.longValue() + 1L);
        } else if (value instanceof Double d) {
            put(key, d.doubleValue() + 1.0d);
        } else if (value instanceof Float f) {
            put(key, f.floatValue() + 1.0f);
        } else {
            throw new JSONException("Unable to increment [" + key + "].");
        }
        return this;
    }

    public boolean isNull(final @Nullable String key) {
        return NULL.equals(opt(key));
    }

    @SuppressWarnings("rawtypes")
    public Iterator keys() {
        return schemaMap != null ? schemaMap.keySet().iterator() : Objects.requireNonNull(map).keySet().iterator();
    }

    public int length() {
        return schemaMap != null ? schemaMap.size() : Objects.requireNonNull(map).size();
    }

    public @Nullable JSONArray names() {
        final String[] ks = schemaMap != null ? schemaMap.nonNullKeysArray() : Objects.requireNonNull(map).nonNullKeysArray();
        if (ks.length == 0) {
            return null;
        }
        return JSONArray.fromExactArray(ks);
    }

    public static String numberToString(final @Nullable Number n) throws JSONException {
        if (n == null) {
            throw new JSONException("Null pointer");
        }
        testValidity(n);
        return trimTrailingZeros(n.toString());
    }

    public @Nullable Object opt(final @Nullable String key) {
        if (key == null) {
            return null;
        }
        return schemaMap != null ? schemaMap.get(key) : Objects.requireNonNull(map).get(key);
    }

    public boolean optBoolean(final @Nullable String key) {
        return optBoolean(key, false);
    }

    public boolean optBoolean(final @Nullable String key, final boolean defaultValue) {
        final Object object = opt(key);
        if (object == null) {
            return defaultValue;
        }
        if (object == Boolean.FALSE || (object instanceof String s && s.equalsIgnoreCase("false"))) {
            return false;
        }
        if (object == Boolean.TRUE || (object instanceof String s && s.equalsIgnoreCase("true"))) {
            return true;
        }
        return defaultValue;
    }

    public double optDouble(final @Nullable String key) {
        return optDouble(key, Double.NaN);
    }

    public double optDouble(final @Nullable String key, final double defaultValue) {
        final Object object = opt(key);
        if (object == null) {
            return defaultValue;
        }
        if (object instanceof Number n) {
            return n.doubleValue();
        }
        if (object instanceof String s) {
            final Double parsed = parseStringToDoubleOrNull(s);
            if (parsed != null) {
                return parsed.doubleValue();
            }
        }
        return defaultValue;
    }

    public int optInt(final @Nullable String key) {
        return optInt(key, 0);
    }

    public int optInt(final @Nullable String key, final int defaultValue) {
        final Object object = opt(key);
        if (object == null) {
            return defaultValue;
        }
        if (object instanceof Number n) {
            return n.intValue();
        }
        if (object instanceof String s) {
            final Double parsed = parseStringToDoubleOrNull(s);
            if (parsed != null) {
                return (int) parsed.doubleValue();
            }
        }
        return defaultValue;
    }

    public @Nullable JSONArray optJSONArray(final @Nullable String key) {
        final Object object = opt(key);
        return object instanceof JSONArray arr ? arr : null;
    }

    public @Nullable JSONObject optJSONObject(final @Nullable String key) {
        final Object object = opt(key);
        return object instanceof JSONObject jo ? jo : null;
    }

    public long optLong(final @Nullable String key) {
        return optLong(key, 0L);
    }

    public long optLong(final @Nullable String key, final long defaultValue) {
        final Object object = opt(key);
        if (object == null) {
            return defaultValue;
        }
        if (object instanceof Number n) {
            return n.longValue();
        }
        if (object instanceof String s) {
            final Double parsed = parseStringToDoubleOrNull(s);
            if (parsed != null) {
                return (long) parsed.doubleValue();
            }
        }
        return defaultValue;
    }

    public String optString(final @Nullable String key) {
        final Object object = opt(key);
        return object != null ? object.toString() : "";
    }

    public @Nullable String optString(final @Nullable String key, final @Nullable String defaultValue) {
        final Object object = opt(key);
        return object != null ? object.toString() : defaultValue;
    }

    private void populateMap(final @Nullable Object bean) {
        if (bean == null) {
            return;
        }
        final Class<?> klass = bean.getClass();
        final boolean includeSuperClass = klass.getClassLoader() != null;
        final Method[] methods = includeSuperClass ? klass.getMethods() : klass.getDeclaredMethods();
        for (final Method method : methods) {
            try {
                if (Modifier.isPublic(method.getModifiers())) {
                    final String name = method.getName();
                    String key = "";
                    if (name.startsWith("get")) {
                        if ("getClass".equals(name) || "getDeclaringClass".equals(name)) {
                            key = "";
                        } else {
                            key = name.substring(3);
                        }
                    } else if (name.startsWith("is")) {
                        key = name.substring(2);
                    }
                    if (!key.isEmpty() && Character.isUpperCase(key.charAt(0)) && method.getParameterTypes().length == 0) {
                        if (key.length() == 1) {
                            key = key.toLowerCase(Locale.ROOT);
                        } else if (!Character.isUpperCase(key.charAt(1))) {
                            key = Character.toLowerCase(key.charAt(0)) + key.substring(1);
                        }
                        final Object result = method.invoke(bean);
                        if (result != null) {
                            final Object wrapped = wrap(result);
                            if (wrapped != null) {
                                putInternal(key, wrapped);
                            }
                        }
                    }
                }
            } catch (final Exception ignored) {
                // 保持与 2010 版 org.json Bean 内省一致：忽略单个 getter 调用异常。
            }
        }
    }

    public JSONObject put(final @Nullable String key, final boolean value) throws JSONException {
        return put(key, value ? Boolean.TRUE : Boolean.FALSE);
    }

    @SuppressWarnings("rawtypes")
    public JSONObject put(final @Nullable String key, final @Nullable Collection value) throws JSONException {
        return put(key, new JSONArray(value));
    }

    public JSONObject put(final @Nullable String key, final double value) throws JSONException {
        return put(key, Double.valueOf(value));
    }

    public JSONObject put(final @Nullable String key, final int value) throws JSONException {
        return put(key, Integer.valueOf(value));
    }

    public JSONObject put(final @Nullable String key, final long value) throws JSONException {
        return put(key, Long.valueOf(value));
    }

    @SuppressWarnings("rawtypes")
    public JSONObject put(final @Nullable String key, final @Nullable Map value) throws JSONException {
        return put(key, new JSONObject(value));
    }

    public JSONObject put(final @Nullable String key, final @Nullable Object value) throws JSONException {
        if (key == null) {
            throw new JSONException("Null key.");
        }
        if (value != null) {
            testValidity(value);
            putInternal(key, value);
        } else {
            remove(key);
        }
        return this;
    }

    public JSONObject putOnce(final @Nullable String key, final @Nullable Object value) throws JSONException {
        if (key != null && value != null) {
            if (opt(key) != null) {
                throw new JSONException("Duplicate key \"" + key + "\"");
            }
            put(key, value);
        }
        return this;
    }

    public JSONObject putOpt(final @Nullable String key, final @Nullable Object value) throws JSONException {
        if (key != null && value != null) {
            put(key, value);
        }
        return this;
    }

    public static String quote(final @Nullable String string) {
        if (string == null || string.isEmpty()) {
            return "\"\"";
        }
        final StringBuilder sb = new StringBuilder(string.length() + 4);
        appendQuoted(sb, string);
        return sb.toString();
    }

    static void appendQuoted(final StringBuilder sb, final @Nullable String string) {
        if (string == null || string.isEmpty()) {
            sb.append("\"\"");
            return;
        }
        sb.append('"');
        char prev = 0;
        final int len = string.length();
        int runStart = 0;
        for (int i = 0; i < len; i++) {
            final char c = string.charAt(i);
            if (c >= ' ' && c != '"' && c != '\\' && !(c == '/' && prev == '<')
                    && (c < '\u0080' || (c >= '\u00a0' && c < '\u2000') || c >= '\u2100')) {
                prev = c;
                continue;
            }
            if (runStart < i) {
                sb.append(string, runStart, i);
            }
            switch (c) {
                case '\\', '"' -> sb.append('\\').append(c);
                case '/' -> {
                    if (prev == '<') {
                        sb.append('\\');
                    }
                    sb.append('/');
                }
                case '\b' -> sb.append("\\b");
                case '\t' -> sb.append("\\t");
                case '\n' -> sb.append("\\n");
                case '\f' -> sb.append("\\f");
                case '\r' -> sb.append("\\r");
                default -> {
                    if (c < ' ' || (c >= '\u0080' && c < '\u00a0') || (c >= '\u2000' && c < '\u2100')) {
                        appendUnicodeEscape(sb, c);
                    } else {
                        sb.append(c);
                    }
                }
            }
            runStart = i + 1;
            prev = c;
        }
        if (runStart < len) {
            sb.append(string, runStart, len);
        }
        sb.append('"');
    }

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static void appendUnicodeEscape(final StringBuilder sb, final char c) {
        sb.append("\\u")
                .append(HEX[(c >>> 12) & 0xF])
                .append(HEX[(c >>> 8) & 0xF])
                .append(HEX[(c >>> 4) & 0xF])
                .append(HEX[c & 0xF]);
    }

    public @Nullable Object remove(final @Nullable String key) {
        if (key == null) {
            return null;
        }
        return schemaMap != null ? schemaMap.remove(key) : Objects.requireNonNull(map).remove(key);
    }

    @SuppressWarnings("rawtypes")
    public Iterator sortedKeys() {
        final String[] sorted = schemaMap != null ? schemaMap.sortedNonNullKeysArray() : Objects.requireNonNull(map).sortedNonNullKeysArray();
        return Arrays.asList(sorted).iterator();
    }

    public static @Nullable Object stringToValue(final @Nullable String s) {
        if (s == null || s.isEmpty()) {
            return s;
        }
        return FastJsonParser.parsePrimitiveSlice(s, 0, s.length());
    }

    static void testValidity(final @Nullable Object o) throws JSONException {
        if (o != null) {
            if (o instanceof Double d) {
                if (d.isInfinite() || d.isNaN()) {
                    throw new JSONException("JSON does not allow non-finite numbers.");
                }
            } else if (o instanceof Float f) {
                if (f.isInfinite() || f.isNaN()) {
                    throw new JSONException("JSON does not allow non-finite numbers.");
                }
            }
        }
    }

    public @Nullable JSONArray toJSONArray(final @Nullable JSONArray names) throws JSONException {
        if (names == null || names.length() == 0) {
            return null;
        }
        final int len = names.length();
        final JSONArray ja = new JSONArray(len);
        for (int i = 0; i < len; i++) {
            ja.put(opt(names.getString(i)));
        }
        return ja;
    }

    @Override
    public @Nullable String toString() {
        try {
            final StringBuilder sb = new StringBuilder(Math.max(16, length() * 24));
            appendCompact(sb);
            return sb.toString();
        } catch (final Exception e) {
            return null;
        }
    }

    public String toString(final int indentFactor) throws JSONException {
        return toString(indentFactor, 0);
    }

    String toString(final int indentFactor, final int indent) throws JSONException {
        final int n = length();
        if (n == 0) {
            return "{}";
        }
        final StringBuilder sb = new StringBuilder(Math.max(32, n * 32));
        appendIndented(sb, indentFactor, indent);
        return sb.toString();
    }

    void appendCompact(final StringBuilder sb) throws JSONException {
        sb.append('{');
        final boolean[] first = {true};
        final @Nullable JSONException[] failure = {null};
        forEachEntry((k, v) -> {
            if (failure[0] != null) {
                return;
            }
            if (!first[0]) {
                sb.append(',');
            }
            first[0] = false;
            appendQuoted(sb, k);
            sb.append(':');
            try {
                appendValueCompact(sb, v);
            } catch (final JSONException e) {
                failure[0] = e;
            }
        });
        if (failure[0] != null) {
            throw failure[0];
        }
        sb.append('}');
    }

    void appendIndented(final StringBuilder sb, final int indentFactor, final int indent) throws JSONException {
        final int n = length();
        if (n == 0) {
            sb.append("{}");
            return;
        }
        final String[] sorted = schemaMap != null ? schemaMap.sortedNonNullKeysArray() : Objects.requireNonNull(map).sortedNonNullKeysArray();
        sb.append('{');
        if (n == 1) {
            final String key = sorted[0];
            appendQuoted(sb, key);
            sb.append(": ");
            appendValueIndented(sb, opt(key), indentFactor, indent);
        } else {
            final int newIndent = indent + indentFactor;
            for (int i = 0; i < sorted.length; i++) {
                if (i > 0) {
                    sb.append(",\n");
                } else {
                    sb.append('\n');
                }
                appendSpaces(sb, newIndent);
                final String key = sorted[i];
                appendQuoted(sb, key);
                sb.append(": ");
                appendValueIndented(sb, opt(key), indentFactor, newIndent);
            }
            if (sb.length() > 1) {
                sb.append('\n');
                appendSpaces(sb, indent);
            }
        }
        sb.append('}');
    }

    static String valueToString(final @Nullable Object value) throws JSONException {
        final StringBuilder sb = new StringBuilder();
        appendValueCompact(sb, value);
        return sb.toString();
    }

    static String valueToString(final @Nullable Object value, final int indentFactor, final int indent) throws JSONException {
        final StringBuilder sb = new StringBuilder();
        appendValueIndented(sb, value, indentFactor, indent);
        return sb.toString();
    }

    @SuppressWarnings("EqualsNull")
    static void appendValueCompact(final StringBuilder sb, final @Nullable Object value) throws JSONException {
        if (value == null || value == NULL || value.equals(null)) {
            sb.append("null");
            return;
        }
        if (value instanceof JSONString js) {
            final Object o;
            try {
                o = js.toJSONString();
            } catch (final Exception e) {
                throw new JSONException(e);
            }
            if (o instanceof String s) {
                sb.append(s);
                return;
            }
            throw new JSONException("Bad value from toJSONString: " + o);
        }
        if (value instanceof Number n) {
            sb.append(numberToString(n));
            return;
        }
        if (value instanceof Boolean) {
            sb.append(value.toString());
            return;
        }
        if (value instanceof JSONObject jo) {
            jo.appendCompact(sb);
            return;
        }
        if (value instanceof JSONArray ja) {
            ja.appendCompact(sb);
            return;
        }
        if (value instanceof Map<?, ?> m) {
            new JSONObject(m).appendCompact(sb);
            return;
        }
        if (value instanceof Collection<?> c) {
            new JSONArray(c).appendCompact(sb);
            return;
        }
        if (value.getClass().isArray()) {
            new JSONArray(value).appendCompact(sb);
            return;
        }
        appendQuoted(sb, value.toString());
    }

    @SuppressWarnings("EqualsNull")
    static void appendValueIndented(final StringBuilder sb,
                                    final @Nullable Object value,
                                    final int indentFactor,
                                    final int indent)
            throws JSONException {
        if (value == null || value == NULL || value.equals(null)) {
            sb.append("null");
            return;
        }
        if (value instanceof JSONString js) {
            try {
                final Object o = js.toJSONString();
                if (o instanceof String s) {
                    sb.append(s);
                    return;
                }
            } catch (final Exception ignored) {
                // 保持与原版 valueToString(o, indentFactor, indent) 一致：异常时退回 quote。
            }
        }
        if (value instanceof Number n) {
            sb.append(numberToString(n));
            return;
        }
        if (value instanceof Boolean) {
            sb.append(value.toString());
            return;
        }
        if (value instanceof JSONObject jo) {
            jo.appendIndented(sb, indentFactor, indent);
            return;
        }
        if (value instanceof JSONArray ja) {
            ja.appendIndented(sb, indentFactor, indent);
            return;
        }
        if (value instanceof Map<?, ?> m) {
            new JSONObject(m).appendIndented(sb, indentFactor, indent);
            return;
        }
        if (value instanceof Collection<?> c) {
            new JSONArray(c).appendIndented(sb, indentFactor, indent);
            return;
        }
        if (value.getClass().isArray()) {
            new JSONArray(value).appendIndented(sb, indentFactor, indent);
            return;
        }
        appendQuoted(sb, value.toString());
    }

    static void appendSpaces(final StringBuilder sb, final int count) {
        for (int i = 0; i < count; i++) {
            sb.append(' ');
        }
    }

    static @Nullable Object wrap(final @Nullable Object object) {
        try {
            if (object == null) {
                return NULL;
            }
            if (object instanceof JSONObject
                    || object instanceof JSONArray
                    || NULL.equals(object)
                    || object instanceof JSONString
                    || object instanceof Byte
                    || object instanceof Character
                    || object instanceof Short
                    || object instanceof Integer
                    || object instanceof Long
                    || object instanceof Boolean
                    || object instanceof Float
                    || object instanceof Double
                    || object instanceof String) {
                return object;
            }
            if (object instanceof Collection<?> c) {
                return new JSONArray(c);
            }
            if (object.getClass().isArray()) {
                return new JSONArray(object);
            }
            if (object instanceof Map<?, ?> m) {
                return new JSONObject(m);
            }
            final Package objectPackage = object.getClass().getPackage();
            final String objectPackageName = objectPackage != null ? objectPackage.getName() : "";
            if (objectPackageName.startsWith("java.")
                    || objectPackageName.startsWith("javax.")
                    || object.getClass().getClassLoader() == null) {
                return object.toString();
            }
            return new JSONObject(object);
        } catch (final Exception e) {
            return null;
        }
    }

    public Writer write(final Writer writer) throws JSONException {
        try {
            final StringBuilder sb = new StringBuilder(Math.max(16, length() * 24));
            appendCompact(sb);
            writer.write(sb.toString());
            return writer;
        } catch (final IOException e) {
            throw new JSONException(e);
        }
    }

    private void putInternal(final String key, final Object value) {
        if (schemaMap != null) {
            schemaMap.put(key, value);
        } else {
            Objects.requireNonNull(map).put(key, value);
        }
    }

    private void forEachEntry(final BiConsumer<String, Object> consumer) {
        if (schemaMap != null) {
            schemaMap.forEach(consumer);
        } else {
            Objects.requireNonNull(map).forEach(consumer);
        }
    }

    static @Nullable Double parseStringToDoubleOrNull(final @Nullable String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        int start = 0;
        int end = s.length();
        while (start < end && s.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && s.charAt(end - 1) <= ' ') {
            end--;
        }
        if (start >= end) {
            return null;
        }
        final Double fast = FastJsonParser.tryParseSimpleDouble(s, start, end);
        if (fast != null) {
            return fast;
        }
        // 处理科学计数法、超长精度、十六进制浮点或 NaN/Infinity，与 Double.valueOf 保持一致（"0x10" 保持非法）。
        final char c0 = s.charAt(start);
        if ((c0 >= '0' && c0 <= '9') || c0 == '-' || c0 == '+' || c0 == '.' || c0 == 'N' || c0 == 'I') {
            try {
                return Double.valueOf(s);
            } catch (final NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static String trimTrailingZeros(final String s) {
        if (s.indexOf('.') > 0 && s.indexOf('e') < 0 && s.indexOf('E') < 0) {
            int end = s.length();
            while (end > 0 && s.charAt(end - 1) == '0') {
                end--;
            }
            if (end > 0 && s.charAt(end - 1) == '.') {
                end--;
            }
            if (end != s.length()) {
                return s.substring(0, end);
            }
        }
        return s;
    }

}
