package io.github.windows200000.lbpoweramp;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Local log of every counted play. This is the source of truth; uploading is just a queue on top. */
final class Store extends SQLiteOpenHelper {
    static final int PENDING = 0, SUBMITTED = 1, REJECTED = 2;

    static final class Row {
        long id, listenedAt, playedMs, durationMs;
        String artist, title, album, meta, error;
        int state, attempts;
    }

    private static Store inst;

    static synchronized Store get(Context c) {
        if (inst == null) inst = new Store(c.getApplicationContext());
        return inst;
    }

    private Store(Context c) {
        super(c, "listens.db", null, 1);
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE listens(id INTEGER PRIMARY KEY AUTOINCREMENT, listened_at INTEGER NOT NULL,"
                + " artist TEXT, title TEXT, album TEXT, played_ms INTEGER, duration_ms INTEGER,"
                + " meta TEXT NOT NULL, raw TEXT, state INTEGER NOT NULL DEFAULT 0,"
                + " attempts INTEGER NOT NULL DEFAULT 0, error TEXT)");
        db.execSQL("CREATE INDEX idx_state ON listens(state, listened_at)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) { }

    long insert(long listenedAt, String artist, String title, String album, long playedMs, long durMs,
                String meta, String raw, int state, String error) {
        ContentValues v = new ContentValues();
        v.put("listened_at", listenedAt);
        v.put("artist", artist);
        v.put("title", title);
        v.put("album", album);
        v.put("played_ms", playedMs);
        v.put("duration_ms", durMs);
        v.put("meta", meta);
        v.put("raw", raw);
        v.put("state", state);
        v.put("error", error);
        return getWritableDatabase().insert("listens", null, v);
    }

    private static Row row(Cursor c) {
        Row r = new Row();
        r.id = c.getLong(0);
        r.listenedAt = c.getLong(1);
        r.artist = c.getString(2);
        r.title = c.getString(3);
        r.album = c.getString(4);
        r.playedMs = c.getLong(5);
        r.durationMs = c.getLong(6);
        r.meta = c.getString(7);
        r.state = c.getInt(8);
        r.attempts = c.getInt(9);
        r.error = c.getString(10);
        return r;
    }

    private static final String COLS =
            "id,listened_at,artist,title,album,played_ms,duration_ms,meta,state,attempts,error";

    List<Row> pending(int limit) {
        List<Row> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT " + COLS
                + " FROM listens WHERE state=0 ORDER BY listened_at LIMIT " + limit, null)) {
            while (c.moveToNext()) out.add(row(c));
        }
        return out;
    }

    List<Row> recent(int limit) {
        List<Row> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT " + COLS
                + " FROM listens ORDER BY listened_at DESC LIMIT " + limit, null)) {
            while (c.moveToNext()) out.add(row(c));
        }
        return out;
    }

    void mark(long id, int state, String error) {
        ContentValues v = new ContentValues();
        v.put("state", state);
        v.put("error", error);
        getWritableDatabase().update("listens", v, "id=?", new String[]{String.valueOf(id)});
    }

    void bump(long id, String error) {
        getWritableDatabase().execSQL("UPDATE listens SET attempts=attempts+1, error=? WHERE id=?",
                new Object[]{error, id});
    }

    int count(int state) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM listens WHERE state=" + state, null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    int total() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT COUNT(*) FROM listens", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /** Everything, including the raw Poweramp broadcast extras, for backup/export. */
    JSONArray exportAll() throws JSONException {
        JSONArray a = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT listened_at,played_ms,duration_ms,state,meta,raw"
                + " FROM listens ORDER BY listened_at", null)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                o.put("listened_at", c.getLong(0));
                o.put("played_ms", c.getLong(1));
                o.put("duration_ms", c.getLong(2));
                o.put("state", c.getInt(3));
                o.put("track_metadata", new JSONObject(c.getString(4)));
                String raw = c.getString(5);
                if (raw != null) o.put("poweramp_raw", new JSONObject(raw));
                a.put(o);
            }
        }
        return a;
    }
}
