package org.json;

import java.util.Iterator;

public class CookieList {

    public static JSONObject toJSONObject(final String string) throws JSONException {
        final JSONObject o = new JSONObject();
        final JSONTokener x = new JSONTokener(string);
        while (x.more()) {
            final String name = Cookie.unescape(x.nextTo('='));
            x.next('=');
            o.put(name, Cookie.unescape(x.nextTo(';')));
            x.next();
        }
        return o;
    }

    public static String toString(final JSONObject o) throws JSONException {
        boolean b = false;
        final Iterator<?> keys = o.keys();
        final StringBuilder sb = new StringBuilder();
        while (keys.hasNext()) {
            final String s = keys.next().toString();
            if (!o.isNull(s)) {
                if (b) {
                    sb.append(';');
                }
                sb.append(Cookie.escape(s));
                sb.append('=');
                sb.append(Cookie.escape(o.getString(s)));
                b = true;
            }
        }
        return sb.toString();
    }

}
