package org.json;

import org.jspecify.annotations.Nullable;

public class CDL {

    private static @Nullable String getValue(final JSONTokener x) throws JSONException {
        char c;
        do {
            c = x.next();
        } while (c == ' ' || c == '\t');
        switch (c) {
            case 0 -> {
                return null;
            }
            case '"', '\'' -> {
                final char q = c;
                final StringBuilder sb = new StringBuilder();
                for (;;) {
                    c = x.next();
                    if (c == q) {
                        break;
                    }
                    if (c == 0 || c == '\n' || c == '\r') {
                        throw x.syntaxError("Missing close quote '" + q + "'.");
                    }
                    sb.append(c);
                }
                return sb.toString();
            }
            case ',' -> {
                x.back();
                return "";
            }
            default -> {
                x.back();
                return x.nextTo(',');
            }
        }
    }

    public static @Nullable JSONArray rowToJSONArray(final JSONTokener x) throws JSONException {
        final JSONArray ja = new JSONArray();
        for (;;) {
            final String value = getValue(x);
            char c = x.next();
            if (value == null || (ja.length() == 0 && value.isEmpty() && c != ',')) {
                return null;
            }
            ja.put(value);
            while (c != ',') {
                if (c != ' ') {
                    if (c == '\n' || c == '\r' || c == 0) {
                        return ja;
                    }
                    throw x.syntaxError("Bad character '" + c + "' (" + (int) c + ").");
                }
                c = x.next();
            }
        }
    }

    public static @Nullable JSONObject rowToJSONObject(final @Nullable JSONArray names, final JSONTokener x) throws JSONException {
        final JSONArray ja = rowToJSONArray(x);
        return ja != null ? ja.toJSONObject(names) : null;
    }

    public static String rowToString(final JSONArray ja) {
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ja.length(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            final Object o = ja.opt(i);
            if (o != null) {
                final String s = o.toString();
                if (s.indexOf(',') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0 || s.indexOf(0) >= 0) {
                    sb.append('"');
                    for (int j = 0; j < s.length(); j++) {
                        final char c = s.charAt(j);
                        if (c >= ' ' && c != '"') {
                            sb.append(c);
                        }
                    }
                    sb.append('"');
                } else {
                    sb.append(s);
                }
            }
        }
        sb.append('\n');
        return sb.toString();
    }

    public static @Nullable JSONArray toJSONArray(final @Nullable String string) throws JSONException {
        return toJSONArray(new JSONTokener(string));
    }

    public static @Nullable JSONArray toJSONArray(final JSONTokener x) throws JSONException {
        return toJSONArray(rowToJSONArray(x), x);
    }

    public static @Nullable JSONArray toJSONArray(final @Nullable JSONArray names, final @Nullable String string) throws JSONException {
        return toJSONArray(names, new JSONTokener(string));
    }

    public static @Nullable JSONArray toJSONArray(final @Nullable JSONArray names, final JSONTokener x) throws JSONException {
        if (names == null || names.length() == 0) {
            return null;
        }
        final JSONArray ja = new JSONArray();
        for (;;) {
            final JSONObject jo = rowToJSONObject(names, x);
            if (jo == null) {
                break;
            }
            ja.put(jo);
        }
        if (ja.length() == 0) {
            return null;
        }
        return ja;
    }

    public static @Nullable String toString(final JSONArray ja) throws JSONException {
        final JSONObject jo = ja.optJSONObject(0);
        if (jo != null) {
            final JSONArray names = jo.names();
            if (names != null) {
                return rowToString(names) + toString(names, ja);
            }
        }
        return null;
    }

    public static @Nullable String toString(final @Nullable JSONArray names, final JSONArray ja) throws JSONException {
        if (names == null || names.length() == 0) {
            return null;
        }
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ja.length(); i++) {
            final JSONObject jo = ja.optJSONObject(i);
            if (jo != null) {
                final JSONArray row = jo.toJSONArray(names);
                if (row != null) {
                    sb.append(rowToString(row));
                }
            }
        }
        return sb.toString();
    }

}
