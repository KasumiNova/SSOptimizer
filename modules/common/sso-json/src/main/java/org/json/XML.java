package org.json;

import org.jspecify.annotations.Nullable;

import java.util.Iterator;

public class XML {

    public static final Character AMP   = Character.valueOf('&');
    public static final Character APOS  = Character.valueOf('\'');
    public static final Character BANG  = Character.valueOf('!');
    public static final Character EQ    = Character.valueOf('=');
    public static final Character GT    = Character.valueOf('>');
    public static final Character LT    = Character.valueOf('<');
    public static final Character QUEST = Character.valueOf('?');
    public static final Character QUOT  = Character.valueOf('"');
    public static final Character SLASH = Character.valueOf('/');

    public static String escape(final String string) {
        final StringBuilder sb = new StringBuilder(string.length());
        for (int i = 0; i < string.length(); i++) {
            final char c = string.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }

    public static void noSpace(final String string) throws JSONException {
        final int length = string.length();
        if (length == 0) {
            throw new JSONException("Empty string.");
        }
        for (int i = 0; i < length; i++) {
            if (Character.isWhitespace(string.charAt(i))) {
                throw new JSONException("'" + string + "' contains a space character.");
            }
        }
    }

    private static boolean parse(final XMLTokener x, final JSONObject context, final @Nullable String name) throws JSONException {
        Object t = x.nextToken();
        if (t == BANG) {
            final char c = x.next();
            if (c == '-') {
                if (x.next() == '-') {
                    x.skipPast("-->");
                    return false;
                }
                x.back();
            } else if (c == '[') {
                t = x.nextToken();
                if ("CDATA".equals(t) && x.next() == '[') {
                    final String s = x.nextCDATA();
                    if (!s.isEmpty()) {
                        context.accumulate("content", s);
                    }
                    return false;
                }
                throw x.syntaxError("Expected 'CDATA['");
            }
            int i = 1;
            do {
                t = x.nextMeta();
                if (t == null) {
                    throw x.syntaxError("Missing '>' after '<!'.");
                } else if (t == LT) {
                    i += 1;
                } else if (t == GT) {
                    i -= 1;
                }
            } while (i > 0);
            return false;
        } else if (t == QUEST) {
            x.skipPast("?>");
            return false;
        } else if (t == SLASH) {
            t = x.nextToken();
            if (name == null) {
                throw x.syntaxError("Mismatched close tag" + t);
            }
            if (!t.equals(name)) {
                throw x.syntaxError("Mismatched " + name + " and " + t);
            }
            if (x.nextToken() != GT) {
                throw x.syntaxError("Misshaped close tag");
            }
            return true;
        } else if (t instanceof Character) {
            throw x.syntaxError("Misshaped tag");
        } else {
            final String n = (String) t;
            t = null;
            final JSONObject o = new JSONObject();
            for (;;) {
                if (t == null) {
                    t = x.nextToken();
                }
                if (t instanceof String s) {
                    t = x.nextToken();
                    if (t == EQ) {
                        t = x.nextToken();
                        if (!(t instanceof String)) {
                            throw x.syntaxError("Missing value");
                        }
                        o.accumulate(s, JSONObject.stringToValue((String) t));
                        t = null;
                    } else {
                        o.accumulate(s, "");
                    }
                } else if (t == SLASH) {
                    if (x.nextToken() != GT) {
                        throw x.syntaxError("Misshaped tag");
                    }
                    context.accumulate(n, "");
                    return false;
                } else if (t == GT) {
                    for (;;) {
                        t = x.nextContent();
                        if (t == null) {
                            if (n != null) {
                                throw x.syntaxError("Unclosed tag " + n);
                            }
                            return false;
                        } else if (t instanceof String s) {
                            if (!s.isEmpty()) {
                                o.accumulate("content", JSONObject.stringToValue(s));
                            }
                        } else if (t == LT && parse(x, o, n)) {
                            if (o.length() == 0) {
                                context.accumulate(n, "");
                            } else {
                                final Object content = o.opt("content");
                                if (o.length() == 1 && content != null) {
                                    context.accumulate(n, content);
                                } else {
                                    context.accumulate(n, o);
                                }
                            }
                            return false;
                        }
                    }
                } else {
                    throw x.syntaxError("Misshaped tag");
                }
            }
        }
    }

    public static JSONObject toJSONObject(final @Nullable String string) throws JSONException {
        final JSONObject o = new JSONObject();
        final XMLTokener x = new XMLTokener(string);
        while (x.more() && x.skipPast("<")) {
            parse(x, o, null);
        }
        return o;
    }

    public static String toString(final @Nullable Object o) throws JSONException {
        return toString(o, null);
    }

    public static String toString(final @Nullable Object o, final @Nullable String tagName) throws JSONException {
        final StringBuilder b = new StringBuilder();
        if (o instanceof JSONObject jo) {
            if (tagName != null) {
                b.append('<').append(tagName).append('>');
            }
            final Iterator<?> keys = jo.keys();
            while (keys.hasNext()) {
                final String k = keys.next().toString();
                Object v = jo.opt(k);
                if (v == null) {
                    v = "";
                }
                if ("content".equals(k)) {
                    if (v instanceof JSONArray ja) {
                        final int len = ja.length();
                        for (int i = 0; i < len; i++) {
                            if (i > 0) {
                                b.append('\n');
                            }
                            b.append(escape(ja.get(i).toString()));
                        }
                    } else {
                        b.append(escape(v.toString()));
                    }
                } else if (v instanceof JSONArray ja) {
                    final int len = ja.length();
                    for (int i = 0; i < len; i++) {
                        final Object elem = ja.get(i);
                        if (elem instanceof JSONArray) {
                            b.append('<').append(k).append('>');
                            b.append(toString(elem));
                            b.append("</").append(k).append('>');
                        } else {
                            b.append(toString(elem, k));
                        }
                    }
                } else if ("".equals(v)) {
                    b.append('<').append(k).append("/>");
                } else {
                    b.append(toString(v, k));
                }
            }
            if (tagName != null) {
                b.append("</").append(tagName).append('>');
            }
            return b.toString();
        }
        if (o instanceof JSONArray ja) {
            final int len = ja.length();
            for (int i = 0; i < len; i++) {
                b.append(toString(ja.opt(i), tagName == null ? "array" : tagName));
            }
            return b.toString();
        }
        final String s = o == null ? "null" : escape(o.toString());
        return tagName == null
                ? "\"" + s + "\""
                : (s.isEmpty() ? "<" + tagName + "/>" : "<" + tagName + ">" + s + "</" + tagName + ">");
    }

}
