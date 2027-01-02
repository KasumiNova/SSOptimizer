package org.json;

import org.jspecify.annotations.Nullable;

import java.util.Iterator;

public class JSONML {

    private static Object parse(final XMLTokener x, final boolean arrayForm, final @Nullable JSONArray ja) throws JSONException {
        for (;;) {
            Object token = x.nextContent();
            if (token == XML.LT) {
                token = x.nextToken();
                if (token instanceof Character) {
                    if (token == XML.SLASH) {
                        token = x.nextToken();
                        if (!(token instanceof String)) {
                            throw new JSONException("Expected a closing name instead of '" + token + "'.");
                        }
                        if (x.nextToken() != XML.GT) {
                            throw x.syntaxError("Misshaped close tag");
                        }
                        return token;
                    } else if (token == XML.BANG) {
                        final char c = x.next();
                        if (c == '-') {
                            if (x.next() == '-') {
                                x.skipPast("-->");
                            }
                            x.back();
                        } else if (c == '[') {
                            token = x.nextToken();
                            if ("CDATA".equals(token) && x.next() == '[') {
                                if (ja != null) {
                                    ja.put(x.nextCDATA());
                                }
                            } else {
                                throw x.syntaxError("Expected 'CDATA['");
                            }
                        } else {
                            int i = 1;
                            do {
                                token = x.nextMeta();
                                if (token == null) {
                                    throw x.syntaxError("Missing '>' after '<!'.");
                                } else if (token == XML.LT) {
                                    i += 1;
                                } else if (token == XML.GT) {
                                    i -= 1;
                                }
                            } while (i > 0);
                        }
                    } else if (token == XML.QUEST) {
                        x.skipPast("?>");
                    } else {
                        throw x.syntaxError("Misshaped tag");
                    }
                } else {
                    if (!(token instanceof String tagName)) {
                        throw x.syntaxError("Bad tagName '" + token + "'.");
                    }
                    final JSONArray newja = new JSONArray();
                    final JSONObject newjo = new JSONObject();
                    if (arrayForm) {
                        newja.put(tagName);
                        if (ja != null) {
                            ja.put(newja);
                        }
                    } else {
                        newjo.put("tagName", tagName);
                        if (ja != null) {
                            ja.put(newjo);
                        }
                    }
                    token = null;
                    for (;;) {
                        if (token == null) {
                            token = x.nextToken();
                        }
                        if (token == null) {
                            throw x.syntaxError("Misshaped tag");
                        }
                        if (!(token instanceof String attribute)) {
                            break;
                        }
                        if (!arrayForm && ("tagName".equals(attribute) || "childNode".equals(attribute))) {
                            throw x.syntaxError("Reserved attribute.");
                        }
                        token = x.nextToken();
                        if (token == XML.EQ) {
                            token = x.nextToken();
                            if (!(token instanceof String)) {
                                throw x.syntaxError("Missing value");
                            }
                            newjo.accumulate(attribute, JSONObject.stringToValue((String) token));
                            token = null;
                        } else {
                            newjo.accumulate(attribute, "");
                        }
                    }
                    if (arrayForm && newjo.length() > 0) {
                        newja.put(newjo);
                    }
                    if (token == XML.SLASH) {
                        if (x.nextToken() != XML.GT) {
                            throw x.syntaxError("Misshaped tag");
                        }
                        if (ja == null) {
                            return arrayForm ? newja : newjo;
                        }
                    } else {
                        if (token != XML.GT) {
                            throw x.syntaxError("Misshaped tag");
                        }
                        final String closeTag = (String) parse(x, arrayForm, newja);
                        if (closeTag != null) {
                            if (!closeTag.equals(tagName)) {
                                throw x.syntaxError("Mismatched '" + tagName + "' and '" + closeTag + "'");
                            }
                            if (!arrayForm && newja.length() > 0) {
                                newjo.put("childNodes", newja);
                            }
                            if (ja == null) {
                                return arrayForm ? newja : newjo;
                            }
                        }
                    }
                }
            } else if (ja != null) {
                ja.put(token instanceof String s ? JSONObject.stringToValue(s) : token);
            }
        }
    }

    public static JSONArray toJSONArray(final @Nullable String string) throws JSONException {
        return toJSONArray(new XMLTokener(string));
    }

    public static JSONArray toJSONArray(final XMLTokener x) throws JSONException {
        return (JSONArray) parse(x, true, null);
    }

    public static JSONObject toJSONObject(final XMLTokener x) throws JSONException {
        return (JSONObject) parse(x, false, null);
    }

    public static JSONObject toJSONObject(final @Nullable String string) throws JSONException {
        return toJSONObject(new XMLTokener(string));
    }

    public static String toString(final JSONArray ja) throws JSONException {
        final StringBuilder sb = new StringBuilder();
        final String tagName = ja.getString(0);
        XML.noSpace(tagName);
        final String escapedTag = XML.escape(tagName);
        sb.append('<').append(escapedTag);

        final Object e = ja.opt(1);
        int i;
        if (e instanceof JSONObject jo) {
            i = 2;
            final Iterator<?> keys = jo.keys();
            while (keys.hasNext()) {
                final String k = keys.next().toString();
                XML.noSpace(k);
                final String v = jo.optString(k);
                if (v != null) {
                    sb.append(' ').append(XML.escape(k)).append("=\"").append(XML.escape(v)).append('"');
                }
            }
        } else {
            i = 1;
        }

        final int length = ja.length();
        if (i >= length) {
            sb.append("/>");
        } else {
            sb.append('>');
            do {
                final Object elem = ja.get(i);
                i += 1;
                if (elem != null) {
                    if (elem instanceof String s) {
                        sb.append(XML.escape(s));
                    } else if (elem instanceof JSONObject jo) {
                        sb.append(toString(jo));
                    } else if (elem instanceof JSONArray arr) {
                        sb.append(toString(arr));
                    }
                }
            } while (i < length);
            sb.append("</").append(escapedTag).append('>');
        }
        return sb.toString();
    }

    public static String toString(final JSONObject jo) throws JSONException {
        final StringBuilder sb = new StringBuilder();
        final String tagName = jo.optString("tagName");
        if (tagName.isEmpty()) {
            final String raw = jo.toString();
            return raw == null ? "null" : XML.escape(raw);
        }
        XML.noSpace(tagName);
        final String escapedTag = XML.escape(tagName);
        sb.append('<').append(escapedTag);

        final Iterator<?> keys = jo.keys();
        while (keys.hasNext()) {
            final String k = keys.next().toString();
            if (!"tagName".equals(k) && !"childNodes".equals(k)) {
                XML.noSpace(k);
                final String v = jo.optString(k);
                if (v != null) {
                    sb.append(' ').append(XML.escape(k)).append("=\"").append(XML.escape(v)).append('"');
                }
            }
        }

        final JSONArray ja = jo.optJSONArray("childNodes");
        if (ja == null) {
            sb.append("/>");
        } else {
            sb.append('>');
            final int len = ja.length();
            for (int i = 0; i < len; i++) {
                final Object e = ja.get(i);
                if (e != null) {
                    if (e instanceof String s) {
                        sb.append(XML.escape(s));
                    } else if (e instanceof JSONObject childJo) {
                        sb.append(toString(childJo));
                    } else if (e instanceof JSONArray childJa) {
                        sb.append(toString(childJa));
                    }
                }
            }
            sb.append("</").append(escapedTag).append('>');
        }
        return sb.toString();
    }

}
