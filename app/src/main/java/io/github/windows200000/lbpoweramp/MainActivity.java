package io.github.windows200000.lbpoweramp;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;

public class MainActivity extends Activity {
    private final Handler h = new Handler(Looper.getMainLooper());
    private TextView status, recent;
    private EditText token;
    private SharedPreferences prefs;

    private void tick() { refresh(); h.postDelayed(this::tick, 2000); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = Uploader.prefs(this);
        startForegroundService(new Intent(this, PlayerService.class));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = (int) (16 * getResources().getDisplayMetrics().density);
        root.setPadding(p, p, p, p);
        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        setContentView(sv);

        TextView title = text("Poweramp ListenBrainz", 22, true);
        root.addView(title);
        status = text("", 14, false);
        root.addView(status);

        token = new EditText(this);
        token.setHint("ListenBrainz user token");
        token.setSingleLine(true);
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (!prefs.getString("token", "").isEmpty()) token.setHint("token saved - paste a new one to replace");
        root.addView(token);
        root.addView(button("Save and check token", v -> saveToken()));
        root.addView(button("Upload queue now", v -> { Uploader.kick(this); refresh(); }));

        CheckBox pn = new CheckBox(this);
        pn.setText("Send \"now playing\"");
        pn.setChecked(prefs.getBoolean("playing_now", true));
        pn.setOnCheckedChangeListener((c, on) -> prefs.edit().putBoolean("playing_now", on).apply());
        root.addView(pn);

        root.addView(button("Allow notifications", v -> requestPermissions(
                new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1)));
        root.addView(button("All-files access (read tags from files)", v -> startActivity(new Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName())))));
        root.addView(button("Don't optimise battery", v -> startActivity(new Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())))));
        root.addView(button("Export full log (JSON, Downloads)", v -> export()));

        root.addView(text("Recent plays (✓ uploaded, … queued, ✗ rejected)", 14, true));
        recent = text("", 12, false);
        recent.setTypeface(Typeface.MONOSPACE);
        root.addView(recent);
    }

    @Override protected void onResume() { super.onResume(); h.post(this::tick); }
    @Override protected void onPause() { super.onPause(); h.removeCallbacksAndMessages(null); }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 8, 0, 8);
        return t;
    }

    private Button button(String s, View.OnClickListener l) {
        Button bt = new Button(this);
        bt.setText(s);
        bt.setAllCaps(false);
        bt.setOnClickListener(l);
        return bt;
    }

    private void saveToken() {
        final String t = token.getText().toString().trim();
        if (t.isEmpty()) { status.setText("Paste your token first."); return; }
        status.setText("Checking token...");
        new Thread(() -> {
            final String r = Uploader.validate(t);
            runOnUiThread(() -> {
                if (r.startsWith("!")) {
                    status.setText("Token not accepted: " + r.substring(1));
                } else {
                    prefs.edit().putString("token", t).remove("auth_error").apply();
                    token.setText("");
                    token.setHint("token saved for " + r);
                    Uploader.kick(this);
                    status.setText("Token OK for user " + r);
                }
            });
        }).start();
    }

    private void export() {
        try {
            File f = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "poweramp-listens-" + System.currentTimeMillis() / 1000 + ".json");
            try (FileOutputStream o = new FileOutputStream(f)) {
                o.write(Store.get(this).exportAll().toString(1).getBytes("UTF-8"));
            }
            status.setText("Exported to " + f);
        } catch (Exception e) {
            status.setText("Export failed (grant All-files access?): " + e.getMessage());
        }
    }

    private void refresh() {
        Store s = Store.get(this);
        StringBuilder sb = new StringBuilder();
        sb.append("Plays logged: ").append(s.total()).append("   queued: ").append(s.count(Store.PENDING))
                .append("   rejected: ").append(s.count(Store.REJECTED)).append('\n');
        String err = prefs.getString("auth_error", "");
        sb.append(prefs.getString("token", "").isEmpty() ? "No token yet - plays are kept locally.\n" : "Token set.\n");
        if (!err.isEmpty()) sb.append(err).append('\n');
        sb.append("Upload: ").append(prefs.getString("upload_status", "-")).append('\n');
        sb.append("All-files access: ").append(Environment.isExternalStorageManager() ? "yes" : "no")
                .append("   battery exempt: ")
                .append(getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()) ? "yes" : "no");
        String cur = status.getText().toString();
        if (!cur.startsWith("Checking") && !cur.startsWith("Token") && !cur.startsWith("Exported")
                && !cur.startsWith("Export failed") && !cur.startsWith("Paste")) status.setText(sb);
        List<Store.Row> rows = s.recent(30);
        StringBuilder r = new StringBuilder();
        DateFormat df = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        for (Store.Row x : rows) {
            r.append(x.state == Store.SUBMITTED ? "✓ " : x.state == Store.REJECTED ? "✗ " : "… ")
                    .append(df.format(new Date(x.listenedAt * 1000))).append('\n').append("   ")
                    .append(x.artist).append(" - ").append(x.title).append('\n');
        }
        recent.setText(r.length() == 0 ? "(none yet)" : r);
    }
}
