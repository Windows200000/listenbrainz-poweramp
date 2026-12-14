package io.github.windows200000.lbpoweramp;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Minimal Matroska/WebM (.mka/.mkv/.webm) tag reader. Walks only the top-level structure and seeks
 * over Clusters, so it is fast even for hour-long files. Names are upper-cased.
 */
final class MkvTags {
    private static final long SEGMENT = 0x18538067L, INFO = 0x1549A966L, TAGS = 0x1254C367L, TAG = 0x7373L,
            SIMPLETAG = 0x67C8L, TAGNAME = 0x45A3L, TAGSTRING = 0x4487L, TITLE = 0x7BA9L, CLUSTER = 0x1F43B675L;

    private final RandomAccessFile r;
    private final long fileLen;
    private final Map<String, List<String>> out = new LinkedHashMap<>();

    private MkvTags(RandomAccessFile r) throws IOException {
        this.r = r;
        this.fileLen = r.length();
    }

    static Map<String, List<String>> read(File f) throws IOException {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            MkvTags t = new MkvTags(r);
            try {
                t.walk(0, t.fileLen, 0);
            } catch (IOException | RuntimeException ignored) {
                // malformed or truncated: return what we have
            }
            return t.out;
        }
    }

    /** returns {value, nextPos, unknownFlag} or null */
    private long[] vint(long pos, boolean keepMarker) throws IOException {
        r.seek(pos);
        int b = r.read();
        if (b <= 0) return null;
        int len = Integer.numberOfLeadingZeros(b) - 24 + 1;
        if (len < 1 || len > 8) return null;
        int mask = 0xFF >> len;
        long v = keepMarker ? b : (b & mask);
        boolean ones = (b & mask) == mask;
        for (int i = 1; i < len; i++) {
            int c = r.read();
            if (c < 0) return null;
            v = (v << 8) | c;
            if (c != 0xFF) ones = false;
        }
        return new long[]{v, pos + len, ones ? 1 : 0};
    }

    private void walk(long pos, long end, int depth) throws IOException {
        while (pos < end) {
            long[] id = vint(pos, true);
            if (id == null) return;
            long[] sz = vint(id[1], false);
            if (sz == null) return;
            long start = sz[1];
            boolean unknown = sz[2] == 1;
            long dataEnd = unknown ? end : Math.min(end, start + sz[0]);
            long eid = id[0];
            if (eid == SEGMENT || eid == TAGS || eid == TAG || eid == INFO) {
                if (depth < 6) walk(start, dataEnd, depth + 1);
            } else if (eid == TITLE) {
                add("SEGMENT_TITLE", str(start, dataEnd));
            } else if (eid == SIMPLETAG) {
                simpleTag(start, dataEnd, 0);
            } else if (eid == CLUSTER && unknown) {
                return; // cannot skip an unknown-size cluster
            }
            if (dataEnd <= pos) return;
            pos = dataEnd;
        }
    }

    private void simpleTag(long pos, long end, int depth) throws IOException {
        String name = null, value = null;
        while (pos < end) {
            long[] id = vint(pos, true);
            if (id == null) return;
            long[] sz = vint(id[1], false);
            if (sz == null) return;
            long start = sz[1];
            long dataEnd = Math.min(end, start + sz[0]);
            if (id[0] == TAGNAME) name = str(start, dataEnd);
            else if (id[0] == TAGSTRING) value = str(start, dataEnd);
            else if (id[0] == SIMPLETAG && depth < 4) simpleTag(start, dataEnd, depth + 1);
            if (dataEnd <= pos) return;
            pos = dataEnd;
        }
        if (name != null && value != null) add(name, value);
    }

    private String str(long start, long end) throws IOException {
        int n = (int) Math.max(0, Math.min(end - start, 65536));
        byte[] b = new byte[n];
        r.seek(start);
        r.readFully(b);
        int l = n;
        while (l > 0 && b[l - 1] == 0) l--;
        return new String(b, 0, l, StandardCharsets.UTF_8).trim();
    }

    private void add(String name, String value) {
        if (name == null || value == null || value.isEmpty()) return;
        String k = name.toUpperCase(Locale.ROOT);
        List<String> l = out.get(k);
        if (l == null) out.put(k, l = new ArrayList<>());
        if (!l.contains(value)) l.add(value);
    }
}
