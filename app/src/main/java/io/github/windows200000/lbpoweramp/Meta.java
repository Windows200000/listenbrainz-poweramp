package io.github.windows200000.lbpoweramp;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.MediaMetadataRetriever;
import android.os.Bundle;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Everything we know about one track. Poweramp's own broadcast is the primary source; tags read
 * straight from the file fill the gaps (and add MusicBrainz IDs / ISRC when they exist).
 */
final class Meta {
    static final String VERSION = "0.2.0";

    String title, artist, album, albumArtist, genre, date, isrc, recordingMbid, releaseMbid, path;
    int trackNo = -1;
    long durMs = -1;
    String releaseGroupMbid, trackMbid, label, originUrl;
    final List<String> artistMbids = new ArrayList<>();
    final List<String> workMbids = new ArrayList<>();
    JSONObject rawTrack = new JSONObject();   // full Poweramp track bundle (kept locally)
    JSONObject fileTags = new JSONObject();   // tags found in the file (kept locally)
    String tagSource = "poweramp";

    boolean usable() {
        return artist != null && !artist.isEmpty() && title != null && !title.isEmpty();
    }

    static Meta from(Context ctx, Bundle t) {
        Meta m = new Meta();
        m.rawTrack = Raw.json(t);
        m.title = str(t, "title");
        m.artist = str(t, "artist");
        m.album = str(t, "album");
        m.albumArtist = str(t, "albumArtist", "album_artist", "albumartist");
        m.genre = str(t, "genre");
        m.path = str(t, "realPath", "real_path", "path");
        String y = str(t, "year");
        if (y != null) m.date = y;
        String tn = str(t, "trackNumber", "track_number", "track", "number");
        m.trackNo = parseInt(tn);
        long ms = lng(t, "durMs");
        if (ms <= 0) {
            long s = lng(t, "dur", "duration");
            if (s > 0) ms = s * 1000;
        }
        m.durMs = ms > 0 ? ms : -1;
        m.readFile(ctx);
        return m;
    }

    private void readFile(Context ctx) {
        File f = resolve(path);
        if (f == null || !f.canRead()) return;
        try {
            Map<String, List<String>> tags;
            String n = f.getName().toLowerCase(Locale.ROOT);
            if (n.endsWith(".mka") || n.endsWith(".mkv") || n.endsWith(".webm")) {
                tags = MkvTags.read(f);
            } else {
                tags = retriever(f);
            }
            if (tags.isEmpty()) return;
            for (Map.Entry<String, List<String>> e : tags.entrySet()) {
                JSONArray a = new JSONArray();
                for (String v : e.getValue()) a.put(v);
                fileTags.put(e.getKey(), a);
            }
            if (isEmpty(title)) { title = first(tags, "TITLE"); if (!isEmpty(title)) tagSource = "file"; }
            if (isEmpty(artist)) { artist = join(tags, "ARTIST"); if (!isEmpty(artist)) tagSource = "file"; }
            if (isEmpty(album)) album = first(tags, "ALBUM");
            if (isEmpty(albumArtist)) albumArtist = first(tags, "ALBUMARTIST", "ALBUM_ARTIST", "ALBUM ARTIST");
            if (isEmpty(genre)) genre = first(tags, "GENRE");
            if (isEmpty(date)) date = first(tags, "DATE", "DATE_RELEASED", "YEAR", "ORIGINALDATE");
            if (trackNo < 0) trackNo = parseInt(first(tags, "TRACKNUMBER", "PART_NUMBER", "TRACK"));
            isrc = first(tags, "ISRC");
            recordingMbid = first(tags, "MUSICBRAINZ_TRACKID", "MUSICBRAINZ_RECORDINGID");
            releaseMbid = first(tags, "MUSICBRAINZ_ALBUMID", "MUSICBRAINZ_RELEASEID");
            releaseGroupMbid = first(tags, "MUSICBRAINZ_RELEASEGROUPID");
            trackMbid = first(tags, "MUSICBRAINZ_RELEASETRACKID");
            label = first(tags, "LABEL", "ORGANIZATION", "PUBLISHER");
            String u = first(tags, "PURL", "URL", "WEBPAGE");
            if (u != null && u.startsWith("http")) originUrl = u;
            List<String> wm = tags.get("MUSICBRAINZ_WORKID");
            if (wm != null) workMbids.addAll(wm);
            List<String> am = tags.get("MUSICBRAINZ_ARTISTID");
            if (am != null) artistMbids.addAll(am);
        } catch (Exception ignored) {
        }
    }

    private static Map<String, List<String>> retriever(File f) {
        Map<String, List<String>> out = new java.util.LinkedHashMap<>();
        MediaMetadataRetriever mr = new MediaMetadataRetriever();
        try {
            mr.setDataSource(f.getAbsolutePath());
            put(out, "TITLE", mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
            put(out, "ARTIST", mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
            put(out, "ALBUM", mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM));
            put(out, "ALBUMARTIST", mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST));
            put(out, "GENRE", mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_GENRE));
            put(out, "DATE", mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_YEAR));
            put(out, "TRACKNUMBER", mr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER));
        } catch (Exception ignored) {
        } finally {
            try { mr.release(); } catch (Exception ignored) { }
        }
        return out;
    }

    private static void put(Map<String, List<String>> m, String k, String v) {
        if (v == null || v.trim().isEmpty()) return;
        List<String> l = new ArrayList<>();
        l.add(v.trim());
        m.put(k, l);
    }

    static File resolve(String p) {
        if (p == null || p.isEmpty()) return null;
        if (p.startsWith("/")) return new File(p);
        int i = p.indexOf('/');
        if (i < 0) return null;
        String vol = p.substring(0, i), rest = p.substring(i + 1);
        return new File("primary".equals(vol) ? "/storage/emulated/0/" + rest : "/storage/" + vol + "/" + rest);
    }

    /** ListenBrainz track_metadata. The local path is deliberately NOT included (profiles are public). */
    JSONObject toTrackMetadata(Context ctx) throws JSONException { return toTrackMetadata(ctx, -1); }

    JSONObject toTrackMetadata(Context ctx, long playedMs) throws JSONException {
        JSONObject tm = new JSONObject();
        tm.put("artist_name", artist);
        tm.put("track_name", title);
        if (!isEmpty(album)) tm.put("release_name", album);
        JSONObject ai = new JSONObject();
        ai.put("media_player", "Poweramp");
        String pv = powerampVersion(ctx);
        if (pv != null) ai.put("media_player_version", pv);
        ai.put("submission_client", "listenbrainz-poweramp (Windows200000 fork)");
        ai.put("submission_client_version", VERSION);
        if (durMs > 0) ai.put("duration_ms", durMs);
        if (trackNo > 0) ai.put("tracknumber", String.valueOf(trackNo));
        if (playedMs > 0) ai.put("duration_played_ms", playedMs);
        if (!isEmpty(albumArtist) && !albumArtist.equals(artist)) ai.put("release_artist_name", albumArtist);
        if (!isEmpty(isrc)) ai.put("isrc", isrc);
        if (!isEmpty(recordingMbid)) ai.put("recording_mbid", recordingMbid);
        if (!isEmpty(releaseMbid)) ai.put("release_mbid", releaseMbid);
        if (!isEmpty(releaseGroupMbid)) ai.put("release_group_mbid", releaseGroupMbid);
        if (!isEmpty(trackMbid)) ai.put("track_mbid", trackMbid);
        if (!workMbids.isEmpty()) ai.put("work_mbids", new JSONArray(workMbids));
        if (!isEmpty(label)) ai.put("label", label);
        if (!isEmpty(originUrl)) {
            ai.put("origin_url", originUrl);
            String host = android.net.Uri.parse(originUrl).getHost();
            if (host != null) {
                host = host.toLowerCase(Locale.ROOT);
                if (host.endsWith("youtube.com") || host.equals("youtu.be")) ai.put("music_service", host.startsWith("music.") ? "music.youtube.com" : "youtube.com");
                else if (host.endsWith("bandcamp.com")) ai.put("music_service", "bandcamp.com");
                else if (host.endsWith("soundcloud.com")) ai.put("music_service", "soundcloud.com");
            }
        }
        if (!artistMbids.isEmpty()) ai.put("artist_mbids", new JSONArray(artistMbids));
        if (!isEmpty(genre)) {
            JSONArray tags = new JSONArray();
            for (String g : genre.split("[;/]")) if (!g.trim().isEmpty()) tags.put(g.trim());
            ai.put("tags", tags);
        }
        if (!isEmpty(date)) ai.put("date", date);
        // Everything else Poweramp told us, minus file locations.
        JSONObject pa = new JSONObject();
        java.util.Iterator<String> it = rawTrack.keys();
        while (it.hasNext()) {
            String k = it.next();
            String lk = k.toLowerCase(Locale.ROOT);
            if (lk.contains("path") || lk.equals("title") || lk.equals("artist") || lk.equals("album")) continue;
            pa.put(k, rawTrack.get(k));
        }
        if (pa.length() > 0) ai.put("poweramp", pa);
        tm.put("additional_info", ai);
        return tm;
    }

    private static String powerampVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo("com.maxmpz.audioplayer", 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    static boolean isEmpty(String s) { return s == null || s.trim().isEmpty(); }

    private static String first(Map<String, List<String>> m, String... keys) {
        for (String k : keys) {
            List<String> l = m.get(k);
            if (l != null && !l.isEmpty()) return l.get(0);
        }
        return null;
    }

    private static String join(Map<String, List<String>> m, String key) {
        List<String> l = m.get(key);
        if (l == null || l.isEmpty()) return null;
        return String.join(", ", l);
    }

    private static String str(Bundle b, String... keys) {
        for (String k : keys) {
            Object v = b.get(k);
            if (v == null) continue;
            String s = String.valueOf(v).trim();
            if (!s.isEmpty() && !s.equals("null")) return s;
        }
        return null;
    }

    private static long lng(Bundle b, String... keys) {
        for (String k : keys) {
            Object v = b.get(k);
            if (v instanceof Number) return ((Number) v).longValue();
            if (v instanceof String) try { return Long.parseLong((String) v); } catch (NumberFormatException ignored) { }
        }
        return -1;
    }

    private static int parseInt(String s) {
        if (s == null) return -1;
        try {
            int i = s.indexOf('/');
            return Integer.parseInt((i > 0 ? s.substring(0, i) : s).trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
