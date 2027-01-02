package org.json;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Writer;
import java.lang.reflect.Array;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;

public class JSONArray {

    private static final @Nullable Object[] EMPTY = new Object[0];

    private static final int DEFAULT_CAPACITY = 8;

    private @Nullable Object[] elements;

    private int size;

    public JSONArray() {
        this.elements = EMPTY;
        this.size = 0;
    }

    JSONArray(final int initialCapacity) {
        this.elements = initialCapacity <= 0 ? EMPTY : new Object[initialCapacity];
        this.size = 0;
    }

    private JSONArray(final @Nullable Object[] exactElements, final int exactSize) {
        this.elements = exactElements;
        this.size = exactSize;
    }

    static JSONArray fromExactArray(final @Nullable Object[] array) {
        return new JSONArray(array, array.length);
    }

    public JSONArray(final JSONTokener x) throws JSONException {
        if (x.isStringFastPathAtStart() && x.source != null) {
            final JSONArray parsed = FastJsonParser.parseArray(x.source, false);
            this.elements = parsed.elements;
            this.size = parsed.size;
            return;
        }
        this.elements = EMPTY;
        this.size = 0;
        parseFromTokener(x);
    }

    public JSONArray(final @Nullable String source) throws JSONException {
        if (source == null) {
            throw new JSONException("A JSONArray text must start with '[' at 0 [character 1 line 1]");
        }
        final JSONArray parsed = FastJsonParser.parseArray(source, false);
        this.elements = parsed.elements;
        this.size = parsed.size;
    }

    @SuppressWarnings("rawtypes")
    public JSONArray(final @Nullable Collection collection) {
        if (collection == null || collection.isEmpty()) {
            this.elements = EMPTY;
            this.size = 0;
            return;
        }
        final @Nullable Object[] arr = new Object[collection.size()];
        int i = 0;
        for (final Object o : collection) {
            arr[i++] = JSONObject.wrap(o);
        }
        this.elements = arr;
        this.size = i;
    }

    public JSONArray(final @Nullable Object array) throws JSONException {
        if (array != null && array.getClass().isArray()) {
            final int length = Array.getLength(array);
            if (length == 0) {
                this.elements = EMPTY;
                this.size = 0;
            } else {
                final @Nullable Object[] arr = new Object[length];
                for (int i = 0; i < length; i++) {
                    arr[i] = JSONObject.wrap(Array.get(array, i));
                }
                this.elements = arr;
                this.size = length;
            }
            return;
        }
        throw new JSONException("JSONArray initial value should be a string or collection or array.");
    }

    private void parseFromTokener(final JSONTokener x) throws JSONException {
        final char c = x.nextClean();
        final char q;
        if (c == '[') {
            q = ']';
        } else if (c == '(') {
            q = ')';
        } else {
            throw x.syntaxError("A JSONArray text must start with '['");
        }
        if (x.nextClean() == q) {
            return;
        }
        x.back();
        for (;;) {
            if (x.nextClean() == ',') {
                x.back();
                appendRaw(JSONObject.NULL);
            } else {
                x.back();
                appendRaw(x.nextValue());
            }
            final char sep = x.nextClean();
            switch (sep) {
                case ';', ',' -> {
                    if (x.nextClean() == q) {
                        return;
                    }
                    x.back();
                }
                case ']', ')' -> {
                    if (q != sep) {
                        throw x.syntaxError("Expected a '" + q + "'");
                    }
                    return;
                }
                default -> throw x.syntaxError("Expected a ',' or ']'");
            }
        }
    }

    void appendRaw(final @Nullable Object value) {
        final int s = this.size;
        if (s == this.elements.length) {
            grow(s + 1);
        }
        this.elements[s] = value;
        this.size = s + 1;
    }

    private void grow(final int minCapacity) {
        final int oldCap = this.elements.length;
        int newCap = oldCap == 0 ? DEFAULT_CAPACITY : oldCap + (oldCap >>> 1);
        if (newCap < minCapacity) {
            newCap = minCapacity;
        }
        this.elements = Arrays.copyOf(this.elements, newCap);
    }

    public Object get(final int index) throws JSONException {
        final Object object = opt(index);
        if (object == null) {
            throw new JSONException("JSONArray[" + index + "] not found.");
        }
        return object;
    }

    public boolean getBoolean(final int index) throws JSONException {
        final Object object = get(index);
        if (object == Boolean.FALSE || (object instanceof String s && s.equalsIgnoreCase("false"))) {
            return false;
        }
        if (object == Boolean.TRUE || (object instanceof String s && s.equalsIgnoreCase("true"))) {
            return true;
        }
        throw new JSONException("JSONArray[" + index + "] is not a Boolean.");
    }

    public double getDouble(final int index) throws JSONException {
        final Object object = get(index);
        if (object instanceof Number n) {
            return n.doubleValue();
        }
        if (object instanceof String s) {
            final Double parsed = JSONObject.parseStringToDoubleOrNull(s);
            if (parsed != null) {
                return parsed.doubleValue();
            }
        }
        throw new JSONException("JSONArray[" + index + "] is not a number.");
    }

    public int getInt(final int index) throws JSONException {
        final Object object = get(index);
        if (object instanceof Number n) {
            return n.intValue();
        }
        return (int) getDouble(index);
    }

    public JSONArray getJSONArray(final int index) throws JSONException {
        final Object object = get(index);
        if (object instanceof JSONArray arr) {
            return arr;
        }
        throw new JSONException("JSONArray[" + index + "] is not a JSONArray.");
    }

    public JSONObject getJSONObject(final int index) throws JSONException {
        final Object object = get(index);
        if (object instanceof JSONObject jo) {
            return jo;
        }
        throw new JSONException("JSONArray[" + index + "] is not a JSONObject.");
    }

    public long getLong(final int index) throws JSONException {
        final Object object = get(index);
        if (object instanceof Number n) {
            return n.longValue();
        }
        return (long) getDouble(index);
    }

    public String getString(final int index) throws JSONException {
        return get(index).toString();
    }

    public boolean isNull(final int index) {
        return JSONObject.NULL.equals(opt(index));
    }

    public String join(final String separator) throws JSONException {
        final int len = this.size;
        if (len == 0) {
            return "";
        }
        final StringBuilder sb = new StringBuilder(len * 16);
        final @Nullable Object[] els = this.elements;
        for (int i = 0; i < len; i++) {
            if (i > 0) {
                sb.append(separator);
            }
            JSONObject.appendValueCompact(sb, els[i]);
        }
        return sb.toString();
    }

    public int length() {
        return this.size;
    }

    public @Nullable Object opt(final int index) {
        return (index < 0 || index >= this.size) ? null : this.elements[index];
    }

    public boolean optBoolean(final int index) {
        return optBoolean(index, false);
    }

    public boolean optBoolean(final int index, final boolean defaultValue) {
        final Object object = opt(index);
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

    public double optDouble(final int index) {
        return optDouble(index, Double.NaN);
    }

    public double optDouble(final int index, final double defaultValue) {
        final Object object = opt(index);
        if (object == null) {
            return defaultValue;
        }
        if (object instanceof Number n) {
            return n.doubleValue();
        }
        if (object instanceof String s) {
            final Double parsed = JSONObject.parseStringToDoubleOrNull(s);
            if (parsed != null) {
                return parsed.doubleValue();
            }
        }
        return defaultValue;
    }

    public int optInt(final int index) {
        return optInt(index, 0);
    }

    public int optInt(final int index, final int defaultValue) {
        final Object object = opt(index);
        if (object == null) {
            return defaultValue;
        }
        if (object instanceof Number n) {
            return n.intValue();
        }
        if (object instanceof String s) {
            final Double parsed = JSONObject.parseStringToDoubleOrNull(s);
            if (parsed != null) {
                return (int) parsed.doubleValue();
            }
        }
        return defaultValue;
    }

    public @Nullable JSONArray optJSONArray(final int index) {
        final Object object = opt(index);
        return object instanceof JSONArray arr ? arr : null;
    }

    public @Nullable JSONObject optJSONObject(final int index) {
        final Object object = opt(index);
        return object instanceof JSONObject jo ? jo : null;
    }

    public long optLong(final int index) {
        return optLong(index, 0L);
    }

    public long optLong(final int index, final long defaultValue) {
        final Object object = opt(index);
        if (object == null) {
            return defaultValue;
        }
        if (object instanceof Number n) {
            return n.longValue();
        }
        if (object instanceof String s) {
            final Double parsed = JSONObject.parseStringToDoubleOrNull(s);
            if (parsed != null) {
                return (long) parsed.doubleValue();
            }
        }
        return defaultValue;
    }

    public String optString(final int index) {
        final Object object = opt(index);
        return object != null ? object.toString() : "";
    }

    public @Nullable String optString(final int index, final @Nullable String defaultValue) {
        final Object object = opt(index);
        return object != null ? object.toString() : defaultValue;
    }

    public JSONArray put(final boolean value) {
        appendRaw(value ? Boolean.TRUE : Boolean.FALSE);
        return this;
    }

    @SuppressWarnings("rawtypes")
    public JSONArray put(final @Nullable Collection value) {
        appendRaw(new JSONArray(value));
        return this;
    }

    public JSONArray put(final double value) throws JSONException {
        final Double d = Double.valueOf(value);
        JSONObject.testValidity(d);
        appendRaw(d);
        return this;
    }

    public JSONArray put(final int value) {
        appendRaw(Integer.valueOf(value));
        return this;
    }

    public JSONArray put(final long value) {
        appendRaw(Long.valueOf(value));
        return this;
    }

    @SuppressWarnings("rawtypes")
    public JSONArray put(final @Nullable Map value) {
        appendRaw(new JSONObject(value));
        return this;
    }

    public JSONArray put(final @Nullable Object value) {
        appendRaw(value);
        return this;
    }

    public JSONArray put(final int index, final boolean value) throws JSONException {
        return put(index, value ? Boolean.TRUE : Boolean.FALSE);
    }

    @SuppressWarnings("rawtypes")
    public JSONArray put(final int index, final @Nullable Collection value) throws JSONException {
        return put(index, new JSONArray(value));
    }

    public JSONArray put(final int index, final double value) throws JSONException {
        return put(index, Double.valueOf(value));
    }

    public JSONArray put(final int index, final int value) throws JSONException {
        return put(index, Integer.valueOf(value));
    }

    public JSONArray put(final int index, final long value) throws JSONException {
        return put(index, Long.valueOf(value));
    }

    @SuppressWarnings("rawtypes")
    public JSONArray put(final int index, final @Nullable Map value) throws JSONException {
        return put(index, new JSONObject(value));
    }

    public JSONArray put(final int index, final @Nullable Object value) throws JSONException {
        JSONObject.testValidity(value);
        if (index < 0) {
            throw new JSONException("JSONArray[" + index + "] not found.");
        }
        if (index < this.size) {
            this.elements[index] = value;
        } else {
            if (index >= this.elements.length) {
                grow(index + 1);
            }
            for (int i = this.size; i < index; i++) {
                this.elements[i] = JSONObject.NULL;
            }
            this.elements[index] = value;
            this.size = index + 1;
        }
        return this;
    }

    public @Nullable Object remove(final int index) {
        if (index < 0 || index >= this.size) {
            return null;
        }
        final Object old = this.elements[index];
        final int numMoved = this.size - index - 1;
        if (numMoved > 0) {
            System.arraycopy(this.elements, index + 1, this.elements, index, numMoved);
        }
        this.elements[--this.size] = null;
        return old;
    }

    public @Nullable JSONObject toJSONObject(final @Nullable JSONArray names) throws JSONException {
        if (names == null || names.length() == 0 || this.size == 0) {
            return null;
        }
        final JSONObject jo = new JSONObject();
        final int len = names.length();
        for (int i = 0; i < len; i++) {
            jo.put(names.getString(i), opt(i));
        }
        return jo;
    }

    @Override
    public @Nullable String toString() {
        try {
            final StringBuilder sb = new StringBuilder(Math.max(16, this.size * 16));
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
        final int len = this.size;
        if (len == 0) {
            return "[]";
        }
        final StringBuilder sb = new StringBuilder(Math.max(32, len * 24));
        appendIndented(sb, indentFactor, indent);
        return sb.toString();
    }

    void appendCompact(final StringBuilder sb) throws JSONException {
        sb.append('[');
        final int len = this.size;
        final @Nullable Object[] els = this.elements;
        for (int i = 0; i < len; i++) {
            if (i > 0) {
                sb.append(',');
            }
            JSONObject.appendValueCompact(sb, els[i]);
        }
        sb.append(']');
    }

    void appendIndented(final StringBuilder sb, final int indentFactor, final int indent) throws JSONException {
        final int len = this.size;
        if (len == 0) {
            sb.append("[]");
            return;
        }
        sb.append('[');
        final @Nullable Object[] els = this.elements;
        if (len == 1) {
            JSONObject.appendValueIndented(sb, els[0], indentFactor, indent);
        } else {
            final int newIndent = indent + indentFactor;
            sb.append('\n');
            for (int i = 0; i < len; i++) {
                if (i > 0) {
                    sb.append(",\n");
                }
                JSONObject.appendSpaces(sb, newIndent);
                JSONObject.appendValueIndented(sb, els[i], indentFactor, newIndent);
            }
            sb.append('\n');
            JSONObject.appendSpaces(sb, indent);
        }
        sb.append(']');
    }

    public Writer write(final Writer writer) throws JSONException {
        try {
            final StringBuilder sb = new StringBuilder(Math.max(16, this.size * 16));
            appendCompact(sb);
            writer.write(sb.toString());
            return writer;
        } catch (final IOException e) {
            throw new JSONException(e);
        }
    }

}
