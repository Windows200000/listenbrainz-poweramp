package io.github.windows200000.lbpoweramp;

import android.os.Bundle;

import org.json.JSONObject;

/** Dumps any Bundle (e.g. broadcast extras) to JSON so nothing Poweramp sends is lost. */
final class Raw {
    static JSONObject json(Bundle b) {
        JSONObject o = new JSONObject();
        if (b == null) return o;
        try {
            for (String k : b.keySet()) {
                Object v = b.get(k);
                if (v instanceof Bundle) o.put(k, json((Bundle) v));
                else if (v instanceof int[] || v instanceof long[] || v instanceof String[] || v instanceof byte[])
                    o.put(k, "[array omitted]");
                else if (v instanceof Boolean || v instanceof Number || v instanceof String) o.put(k, v);
                else if (v != null) o.put(k, String.valueOf(v));
            }
        } catch (Exception ignored) {
        }
        return o;
    }
}
