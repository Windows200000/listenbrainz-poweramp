package io.github.windows200000.lbpoweramp;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Listens to Poweramp's own API broadcasts (no notification access, no media-session polling),
 * decides when a play counts (min(4 min, half the track), pauses excluded) and logs + uploads it.
 */
public class PlayerService extends Service {
    static final String TAG = "LBP";
    static final String A_TRACK = "com.maxmpz.audioplayer.TRACK_CHANGED";
    static final String A_STATUS = "com.maxmpz.audioplayer.STATUS_CHANGED";
    static final String A_MODE = "com.maxmpz.audioplayer.PLAYING_MODE_CHANGED";
    private static final String CHANNEL = "svc";
    private static final int STATE_STOPPED = 0, STATE_PLAYING = 1, STATE_PAUSED = 2;

    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private boolean registered;
    private int lastState = -1;
    JSONObject lastMode = new JSONObject();
    private Current cur;
    private String headline = "Waiting for Poweramp";

    private static final class Current {
        Meta meta;
        JSONObject rawIntent;
        String id;
        long startedAt, accMs, lastStart, thr;
        boolean playing, recorded, ready;
        Runnable timer;
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!registered) {
            registered = true;
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Service status", NotificationManager.IMPORTANCE_LOW));
            startFg();
            BroadcastReceiver rx = new Rx(this);
            // status first so a sticky track broadcast can already see the playing state
            reg(rx, A_STATUS);
            reg(rx, A_MODE);
            reg(rx, A_TRACK);
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            cm.registerDefaultNetworkCallback(new Net(this));
            retry();
        }
        return START_STICKY;
    }

    private static final class Rx extends BroadcastReceiver {
        private final PlayerService s;
        Rx(PlayerService s) { this.s = s; }
        @Override public void onReceive(Context ctx, Intent i) {
            try {
                String a = i.getAction();
                if (A_STATUS.equals(a)) s.onStatus(i);
                else if (A_MODE.equals(a)) s.lastMode = Raw.json(i.getExtras());
                else if (A_TRACK.equals(a)) s.onTrack(i, isInitialStickyBroadcast());
            } catch (Throwable t) {
                Log.e(TAG, "receiver", t);
            }
        }
    }

    private static final class Net extends ConnectivityManager.NetworkCallback {
        private final Context c;
        Net(Context c) { this.c = c; }
        @Override public void onAvailable(Network n) { Uploader.kick(c); }
    }

    private void retry() {
        Uploader.kick(this);
        h.postDelayed(this::retry, 10 * 60 * 1000L);
    }

    private void reg(BroadcastReceiver rx, String action) {
        registerReceiver(rx, new IntentFilter(action), Context.RECEIVER_EXPORTED);
    }

    // ---- broadcasts -------------------------------------------------------------------------

    void onTrack(Intent i, boolean sticky) {
        Bundle t = i.getBundleExtra("track");
        long now = System.currentTimeMillis();
        if (t == null) { finishCurrent(); headline = "Waiting for Poweramp"; notifyStatus(); return; }
        String id = String.valueOf(t.get("id")) + "|" + t.get("path");
        if (cur != null && id.equals(cur.id) && cur.accMs + (cur.playing ? now - cur.lastStart : 0) < 3000
                && !sticky && now - cur.startedAt < 3000) return; // duplicate broadcast for the same play
        finishCurrent();
        final Current c = new Current();
        c.id = id;
        c.startedAt = now;
        c.playing = sticky ? lastState == STATE_PLAYING : lastState != STATE_STOPPED;
        c.lastStart = now;
        c.rawIntent = Raw.json(i.getExtras());
        cur = c;
        final Bundle tb = new Bundle(t);
        io.execute(() -> {
            try {
                c.meta = Meta.from(PlayerService.this, tb);
            } catch (Throwable e) {
                Log.e(TAG, "meta", e);
                return;
            }
            Log.i(TAG, "track bundle: " + c.meta.rawTrack + " | file tags: " + c.meta.fileTags.length() + " | usable=" + c.meta.usable());
            long d = c.meta.durMs;
            c.thr = d > 0 ? Math.max(Math.min(240_000, d / 2), Math.min(d, 15_000)) : 240_000;
            h.post(() -> {
                c.ready = true;
                if (cur != c) return;
                headline = (c.meta.usable() ? c.meta.artist + " - " + c.meta.title : "no artist/title found");
                notifyStatus();
                schedule(c);
                if (c.playing && c.meta.usable()) {
                    try { Uploader.playingNow(this, c.meta.toTrackMetadata(this)); } catch (Exception ignored) { }
                }
            });
        });
    }

    void onStatus(Intent i) {
        int state = i.getIntExtra("state", -1);
        lastState = state;
        long now = System.currentTimeMillis();
        Current c = cur;
        if (c == null) return;
        if (state == STATE_PLAYING && !c.playing) {
            c.playing = true;
            c.lastStart = now;
            if (c.ready) schedule(c);
        } else if ((state == STATE_PAUSED || state == STATE_STOPPED) && c.playing) {
            pause(c, now);
        }
    }

    private void pause(Current c, long now) {
        c.accMs += now - c.lastStart;
        c.playing = false;
        if (c.timer != null) { h.removeCallbacks(c.timer); c.timer = null; }
    }

    // ---- counting ---------------------------------------------------------------------------

    private long played(Current c) {
        return c.accMs + (c.playing ? System.currentTimeMillis() - c.lastStart : 0);
    }

    private void schedule(final Current c) {
        if (!c.playing || c.recorded) return;
        if (c.timer != null) h.removeCallbacks(c.timer);
        long remaining = c.thr - played(c);
        if (remaining <= 0) { record(c); return; }
        c.timer = () -> { if (cur == c) record(c); };
        h.postDelayed(c.timer, remaining);
    }

    private void finishCurrent() {
        Current c = cur;
        cur = null;
        if (c == null) return;
        if (c.timer != null) h.removeCallbacks(c.timer);
        if (!c.recorded && c.ready && played(c) >= c.thr) record(c);
    }

    private void record(final Current c) {
        if (c.recorded) return;
        c.recorded = true;
        final long played = played(c);
        final JSONObject mode = lastMode;
        final int st = lastState;
        io.execute(() -> {
            try {
                JSONObject raw = new JSONObject().put("track_broadcast", c.rawIntent)
                        .put("track_bundle", c.meta.rawTrack).put("file_tags", c.meta.fileTags)
                        .put("tag_source", c.meta.tagSource).put("playing_mode", mode).put("status_state", st);
                Store s = Store.get(this);
                if (c.meta.usable()) {
                    s.insert(c.startedAt / 1000, c.meta.artist, c.meta.title, c.meta.album, played, c.meta.durMs,
                            c.meta.toTrackMetadata(this, played).toString(), raw.toString(), Store.PENDING, null);
                    Log.i(TAG, "listen recorded: " + c.meta.artist + " - " + c.meta.title
                            + " [" + c.meta.tagSource + "]");
                    Uploader.kick(this);
                } else {
                    s.insert(c.startedAt / 1000, c.meta.artist, c.meta.title, c.meta.album, played, c.meta.durMs,
                            "{}", raw.toString(), Store.REJECTED, "missing artist/title");
                    Log.w(TAG, "play kept locally, missing artist/title");
                }
                h.post(this::notifyStatus);
            } catch (Exception e) {
                Log.e(TAG, "record", e);
            }
        });
    }

    // ---- notification -----------------------------------------------------------------------

    private Notification build() {
        int q = Store.get(this).count(Store.PENDING);
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Poweramp ListenBrainz")
                .setContentText(headline + (q > 0 ? "  -  " + q + " queued" : ""))
                .setOngoing(true).setContentIntent(pi).build();
    }

    private void startFg() {
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, build(), 0x40000000); // SPECIAL_USE
        else startForeground(1, build());
    }

    private void notifyStatus() {
        getSystemService(NotificationManager.class).notify(1, build());
    }
}
