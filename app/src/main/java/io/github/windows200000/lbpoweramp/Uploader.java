package io.github.windows200000.lbpoweramp;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Queue-based uploader: plays are always stored locally first and retried until accepted. */
final class Uploader {
    static final String API = "https://api.listenbrainz.org/1/";
    private static final ExecutorService EX = Executors.newSingleThreadExecutor();
    private static volatile boolean queued;

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("lbp", Context.MODE_PRIVATE);
    }

    static void kick(Context c) {
        final Context app = c.getApplicationContext();
        if (queued) return;
        queued = true;
        EX.execute(() -> {
            queued = false;
            try { run(app); } catch (Throwable t) { status(app, "upload error: " + t); }
        });
    }

    static void playingNow(Context c, JSONObject trackMetadata) {
        final Context app = c.getApplicationContext();
        EX.execute(() -> {
            String token = prefs(app).getString("token", "");
            if (token.isEmpty() || !prefs(app).getBoolean("playing_now", true)) return;
            try {
                JSONObject body = new JSONObject().put("listen_type", "playing_now")
                        .put("payload", new JSONArray().put(new JSONObject().put("track_metadata", trackMetadata)));
                post("submit-listens", body.toString(), token);
            } catch (Exception ignored) {
            }
        });
    }

    private static void run(Context c) throws Exception {
        String token = prefs(c).getString("token", "");
        if (token.isEmpty()) { status(c, "no token set - plays are kept locally"); return; }
        Store st = Store.get(c);
        while (true) {
            List<Store.Row> rows = st.pending(50);
            if (rows.isEmpty()) { status(c, "all uploaded"); return; }
            JSONArray payload = new JSONArray();
            for (Store.Row r : rows)
                payload.put(new JSONObject().put("listened_at", r.listenedAt).put("track_metadata", new JSONObject(r.meta)));
            String body = new JSONObject().put("listen_type", "import").put("payload", payload).toString();
            int[] code = new int[1];
            String resp;
            try {
                resp = post("submit-listens", body, token, code);
            } catch (Exception e) {
                for (Store.Row r : rows) st.bump(r.id, "network: " + e.getMessage());
                status(c, "offline, will retry (" + st.count(Store.PENDING) + " queued)");
                return;
            }
            if (code[0] == 200) {
                for (Store.Row r : rows) st.mark(r.id, Store.SUBMITTED, null);
                prefs(c).edit().remove("auth_error").apply();
            } else if (code[0] == 401) {
                prefs(c).edit().putString("auth_error", "ListenBrainz rejected the token").apply();
                status(c, "token rejected (401)");
                return;
            } else if (code[0] == 429) {
                status(c, "rate limited, will retry");
                Thread.sleep(30_000);
                return;
            } else if (code[0] == 400) {
                if (rows.size() == 1) {
                    st.mark(rows.get(0).id, Store.REJECTED, "400: " + resp);
                } else {
                    for (Store.Row r : rows) {          // find the bad one(s) by sending singly
                        String one = new JSONObject().put("listen_type", "single").put("payload", new JSONArray()
                                .put(new JSONObject().put("listened_at", r.listenedAt)
                                        .put("track_metadata", new JSONObject(r.meta)))).toString();
                        int[] c1 = new int[1];
                        String r1 = post("submit-listens", one, token, c1);
                        if (c1[0] == 200) st.mark(r.id, Store.SUBMITTED, null);
                        else if (c1[0] == 400) st.mark(r.id, Store.REJECTED, "400: " + r1);
                        else { st.bump(r.id, "http " + c1[0]); return; }
                    }
                }
            } else {
                for (Store.Row r : rows) st.bump(r.id, "http " + code[0]);
                status(c, "server error " + code[0] + ", will retry");
                return;
            }
        }
    }

    static void status(Context c, String s) {
        prefs(c).edit().putString("upload_status", s).putLong("upload_status_at", System.currentTimeMillis()).apply();
    }

    private static String post(String ep, String json, String token) throws Exception {
        return post(ep, json, token, new int[1]);
    }

    private static String post(String ep, String json, String token, int[] code) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(API + ep).openConnection();
        try {
            h.setConnectTimeout(15000);
            h.setReadTimeout(30000);
            h.setRequestMethod("POST");
            h.setDoOutput(true);
            h.setRequestProperty("Authorization", "Token " + token);
            h.setRequestProperty("Content-Type", "application/json");
            try (OutputStream o = h.getOutputStream()) { o.write(json.getBytes(StandardCharsets.UTF_8)); }
            code[0] = h.getResponseCode();
            return read(code[0] >= 400 ? h.getErrorStream() : h.getInputStream());
        } finally {
            h.disconnect();
        }
    }

    /** Returns the user name for a valid token, otherwise an explanation starting with "!" . */
    static String validate(String token) {
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(API + "validate-token").openConnection();
            h.setConnectTimeout(15000);
            h.setReadTimeout(20000);
            h.setRequestProperty("Authorization", "Token " + token);
            int code = h.getResponseCode();
            String body = read(code >= 400 ? h.getErrorStream() : h.getInputStream());
            JSONObject o = new JSONObject(body);
            if (o.optBoolean("valid")) return o.optString("user_name");
            return "!" + o.optString("message", "invalid token");
        } catch (Exception e) {
            return "!" + e.getMessage();
        }
    }

    private static String read(InputStream in) throws Exception {
        if (in == null) return "";
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        in.close();
        return b.toString("UTF-8");
    }
}
