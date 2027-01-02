package org.json;

import java.util.Iterator;

public class HTTP {

    public static final String CRLF = "\r\n";

    public static JSONObject toJSONObject(final String string) throws JSONException {
        final JSONObject o = new JSONObject();
        final HTTPTokener x = new HTTPTokener(string);
        final String t = x.nextToken();
        if (t.toUpperCase().startsWith("HTTP")) {
            o.put("HTTP-Version", t);
            o.put("Status-Code", x.nextToken());
            o.put("Reason-Phrase", x.nextTo('\0'));
            x.next();
        } else {
            o.put("Method", t);
            o.put("Request-URI", x.nextToken());
            o.put("HTTP-Version", x.nextToken());
        }
        while (x.more()) {
            final String name = x.nextTo(':');
            x.next(':');
            o.put(name, x.nextTo('\0'));
            x.next();
        }
        return o;
    }

    public static String toString(final JSONObject o) throws JSONException {
        final Iterator<?> keys = o.keys();
        final StringBuilder sb = new StringBuilder();
        if (o.has("Status-Code") && o.has("Reason-Phrase")) {
            sb.append(o.getString("HTTP-Version"));
            sb.append(' ');
            sb.append(o.getString("Status-Code"));
            sb.append(' ');
            sb.append(o.getString("Reason-Phrase"));
        } else if (o.has("Method") && o.has("Request-URI")) {
            sb.append(o.getString("Method"));
            sb.append(' ');
            sb.append('"');
            sb.append(o.getString("Request-URI"));
            sb.append('"');
            sb.append(' ');
            sb.append(o.getString("HTTP-Version"));
        } else {
            throw new JSONException("Not enough material for an HTTP header.");
        }
        sb.append(CRLF);
        while (keys.hasNext()) {
            final String s = keys.next().toString();
            if (!"HTTP-Version".equals(s) && !"Status-Code".equals(s)
                    && !"Reason-Phrase".equals(s) && !"Method".equals(s)
                    && !"Request-URI".equals(s) && !o.isNull(s)) {
                sb.append(s);
                sb.append(": ");
                sb.append(o.getString(s));
                sb.append(CRLF);
            }
        }
        sb.append(CRLF);
        return sb.toString();
    }

}
