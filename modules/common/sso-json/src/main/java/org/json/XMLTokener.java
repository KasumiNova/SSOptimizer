package org.json;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;

public class XMLTokener extends JSONTokener {

    @SuppressWarnings("rawtypes")
    public static final HashMap entity;

    static {
        final HashMap<String, Character> map = new HashMap<>(8);
        map.put("amp", XML.AMP);
        map.put("apos", XML.APOS);
        map.put("gt", XML.GT);
        map.put("lt", XML.LT);
        map.put("quot", XML.QUOT);
        entity = map;
    }

    public XMLTokener(final @Nullable String s) {
        super(s);
    }

    public String nextCDATA() throws JSONException {
        final StringBuilder sb = new StringBuilder();
        for (;;) {
            final char c = next();
            if (end()) {
                throw syntaxError("Unclosed CDATA");
            }
            sb.append(c);
            final int i = sb.length() - 3;
            if (i >= 0 && sb.charAt(i) == ']' && sb.charAt(i + 1) == ']' && sb.charAt(i + 2) == '>') {
                sb.setLength(i);
                return sb.toString();
            }
        }
    }

    public @Nullable Object nextContent() throws JSONException {
        char c;
        do {
            c = next();
        } while (Character.isWhitespace(c));
        if (c == 0) {
            return null;
        }
        if (c == '<') {
            return XML.LT;
        }
        final StringBuilder sb = new StringBuilder();
        for (;;) {
            if (c == '<' || c == 0) {
                back();
                return sb.toString().trim();
            }
            if (c == '&') {
                sb.append(nextEntity(c));
            } else {
                sb.append(c);
            }
            c = next();
        }
    }

    public Object nextEntity(final char a) throws JSONException {
        final StringBuilder sb = new StringBuilder();
        for (;;) {
            final char c = next();
            if (Character.isLetterOrDigit(c) || c == '#') {
                sb.append(Character.toLowerCase(c));
            } else if (c == ';') {
                break;
            } else {
                throw syntaxError("Missing ';' in XML entity: &" + sb);
            }
        }
        final String s = sb.toString();
        final Object e = entity.get(s);
        return e != null ? e : a + s + ";";
    }

    public Object nextMeta() throws JSONException {
        char c;
        do {
            c = next();
        } while (Character.isWhitespace(c));
        switch (c) {
            case 0 -> throw syntaxError("Misshaped meta tag");
            case '<' -> {
                return XML.LT;
            }
            case '>' -> {
                return XML.GT;
            }
            case '/' -> {
                return XML.SLASH;
            }
            case '=' -> {
                return XML.EQ;
            }
            case '!' -> {
                return XML.BANG;
            }
            case '?' -> {
                return XML.QUEST;
            }
            case '"', '\'' -> {
                final char q = c;
                for (;;) {
                    c = next();
                    if (c == 0) {
                        throw syntaxError("Unterminated string");
                    }
                    if (c == q) {
                        return Boolean.TRUE;
                    }
                }
            }
            default -> {
                for (;;) {
                    c = next();
                    if (Character.isWhitespace(c)) {
                        return Boolean.TRUE;
                    }
                    switch (c) {
                        case 0, '<', '>', '/', '=', '!', '?', '"', '\'' -> {
                            back();
                            return Boolean.TRUE;
                        }
                        default -> {
                        }
                    }
                }
            }
        }
    }

    public Object nextToken() throws JSONException {
        char c;
        do {
            c = next();
        } while (Character.isWhitespace(c));
        switch (c) {
            case 0 -> throw syntaxError("Misshaped element");
            case '<' -> throw syntaxError("Misplaced '<'");
            case '>' -> {
                return XML.GT;
            }
            case '/' -> {
                return XML.SLASH;
            }
            case '=' -> {
                return XML.EQ;
            }
            case '!' -> {
                return XML.BANG;
            }
            case '?' -> {
                return XML.QUEST;
            }
            case '"', '\'' -> {
                final char q = c;
                final StringBuilder sb = new StringBuilder();
                for (;;) {
                    c = next();
                    if (c == 0) {
                        throw syntaxError("Unterminated string");
                    }
                    if (c == q) {
                        return sb.toString();
                    }
                    if (c == '&') {
                        sb.append(nextEntity(c));
                    } else {
                        sb.append(c);
                    }
                }
            }
            default -> {
                final StringBuilder sb = new StringBuilder();
                for (;;) {
                    sb.append(c);
                    c = next();
                    if (Character.isWhitespace(c)) {
                        return sb.toString();
                    }
                    switch (c) {
                        case 0 -> {
                            return sb.toString();
                        }
                        case '>', '/', '=', '!', '?', '[', ']' -> {
                            back();
                            return sb.toString();
                        }
                        case '<', '"', '\'' -> throw syntaxError("Bad character in a name");
                        default -> {
                        }
                    }
                }
            }
        }
    }

    public boolean skipPast(final String to) throws JSONException {
        final int length = to.length();
        final char[] circle = new char[length];
        for (int i = 0; i < length; i++) {
            final char c = next();
            if (c == 0) {
                return false;
            }
            circle[i] = c;
        }
        int offset = 0;
        for (;;) {
            int j = offset;
            boolean b = true;
            for (int i = 0; i < length; i++) {
                if (circle[j] != to.charAt(i)) {
                    b = false;
                    break;
                }
                j++;
                if (j >= length) {
                    j -= length;
                }
            }
            if (b) {
                return true;
            }
            final char c = next();
            if (c == 0) {
                return false;
            }
            circle[offset] = c;
            offset++;
            if (offset >= length) {
                offset -= length;
            }
        }
    }

}
