package com.ijat.audioflow;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {
    private static final int REQ_PICK = 11;
    private static final int REQ_NOTIF = 12;
    private static final int[] BITRATES = {128, 192, 256, 320};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<TextView> chips = new ArrayList<>();
    private final List<TextView> modeChips = new ArrayList<>();
    private final List<View> rows = new ArrayList<>();

    private LinearLayout list;
    private TextView empty, convertBtn, clearBtn, summary, hint;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            bindAll();
            ui.postDelayed(this, 250);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        getWindow().setStatusBarColor(0xFFF6EEFF);
        getWindow().setNavigationBarColor(0xFFE9F7F1);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);

        list = findViewById(R.id.list);
        empty = findViewById(R.id.empty);
        convertBtn = findViewById(R.id.convert);
        clearBtn = findViewById(R.id.clear);
        summary = findViewById(R.id.summary);
        hint = findViewById(R.id.hint);

        findViewById(R.id.picker).setOnClickListener(v -> pick());
        convertBtn.setOnClickListener(v -> startConversion());
        clearBtn.setOnClickListener(v -> {
            if (AppState.running) {
                startService(new Intent(this, ConvertService.class).setAction(ConvertService.ACTION_STOP));
            } else {
                synchronized (AppState.JOBS) {
                    AppState.JOBS.removeIf(j -> j.state != AppState.WORKING);
                }
            }
        });

        LinearLayout chipRow = findViewById(R.id.chips);
        for (int kb : BITRATES) {
            TextView c = (TextView) getLayoutInflater().inflate(R.layout.chip, chipRow, false);
            c.setText(kb + " kbps");
            c.setSelected(kb == AppState.bitrate);
            c.setOnClickListener(v -> {
                if (AppState.running) return;
                AppState.bitrate = kb;
                for (TextView o : chips) o.setSelected(o == c);
            });
            chips.add(c);
            chipRow.addView(c);
        }

        LinearLayout modeRow = findViewById(R.id.modes);
        String[] labels = {"Voice only", "Full audio"};
        for (int m = 0; m < 2; m++) {
            TextView c = (TextView) getLayoutInflater().inflate(R.layout.chip, modeRow, false);
            c.setText(labels[m]);
            final boolean vo = m == 0;
            c.setSelected(vo == AppState.voiceOnly);
            c.setOnClickListener(v -> {
                if (AppState.running) return;
                AppState.voiceOnly = vo;
                for (TextView o : modeChips) o.setSelected(o == c);
                bindAll();
            });
            modeChips.add(c);
            modeRow.addView(c);
        }

        handleIntent(getIntent());
        rebuildRows();
        bindAll();
    }

    @Override
    protected void onResume() {
        super.onResume();
        rebuildRows();
        bindAll();
        ui.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(tick);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
        rebuildRows();
        bindAll();
    }

    private void handleIntent(Intent i) {
        if (i == null) return;
        String a = i.getAction();
        if (Intent.ACTION_SEND.equals(a)) {
            Uri u = i.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            if (u != null) addUri(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(a)) {
            ArrayList<Uri> us = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
            if (us != null) for (Uri u : us) addUri(u);
        } else if (Intent.ACTION_VIEW.equals(a) && i.getData() != null) {
            addUri(i.getData());
        }
    }

    private void pick() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"video/*", "audio/*", "application/ogg"});
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, REQ_PICK);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK || res != RESULT_OK || data == null) return;
        ClipData cd = data.getClipData();
        if (cd != null) {
            for (int i = 0; i < cd.getItemCount(); i++) addUri(cd.getItemAt(i).getUri());
        } else if (data.getData() != null) {
            addUri(data.getData());
        }
        rebuildRows();
        bindAll();
    }

    private void addUri(Uri u) {
        synchronized (AppState.JOBS) {
            for (AppState.Job j : AppState.JOBS) if (j.uri.equals(u)) return;
            AppState.Job it = new AppState.Job();
            it.uri = u;
            it.name = "audio";
            try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int s = c.getColumnIndex(OpenableColumns.SIZE);
                    if (n >= 0) it.name = c.getString(n);
                    if (s >= 0) it.size = c.getLong(s);
                }
            } catch (Exception ignored) {
            }
            AppState.JOBS.add(it);
        }
    }

    /** Builds one row per job in the shared list (rows are rebuilt only when the count changes). */
    private void rebuildRows() {
        List<AppState.Job> snapshot;
        synchronized (AppState.JOBS) {
            snapshot = new ArrayList<>(AppState.JOBS);
        }
        if (rows.size() == snapshot.size()) return;
        list.removeAllViews();
        rows.clear();
        for (AppState.Job j : snapshot) {
            View row = LayoutInflater.from(this).inflate(R.layout.item_file, list, false);
            ((TextView) row.findViewById(R.id.name)).setText(j.name);
            ((TextView) row.findViewById(R.id.meta)).setText(
                    (j.size > 0 ? Formatter.formatShortFileSize(this, j.size) + "  \u2192  " : "") + "MP3");
            row.findViewById(R.id.remove).setOnClickListener(v -> {
                if (AppState.running && j.state == AppState.WORKING) return;
                synchronized (AppState.JOBS) {
                    AppState.JOBS.remove(j);
                }
                rebuildRows();
                bindAll();
            });
            row.findViewById(R.id.play).setOnClickListener(v -> openResult(j, false));
            row.findViewById(R.id.share).setOnClickListener(v -> openResult(j, true));
            rows.add(row);
            list.addView(row);
        }
    }

    private void bindAll() {
        rebuildRows();
        List<AppState.Job> snapshot;
        synchronized (AppState.JOBS) {
            snapshot = new ArrayList<>(AppState.JOBS);
        }
        for (int k = 0; k < snapshot.size() && k < rows.size(); k++) bindRow(snapshot.get(k), rows.get(k));

        boolean running = AppState.running;
        boolean has = !snapshot.isEmpty();
        int pending = 0;
        for (AppState.Job j : snapshot) if (j.state == AppState.WAITING || j.state == AppState.STOPPED) pending++;

        empty.setVisibility(has ? View.GONE : View.VISIBLE);
        clearBtn.setVisibility(has ? View.VISIBLE : View.GONE);
        clearBtn.setText(running ? "Stop" : "Clear");
        convertBtn.setEnabled(!running && pending > 0);
        convertBtn.setAlpha(convertBtn.isEnabled() ? 1f : 0.5f);
        String verb = AppState.voiceOnly ? "Extract voice" : "Convert to MP3";
        convertBtn.setText(running ? "Working in background\u2026"
                : pending > 0 ? verb + (pending > 1 ? " \u00b7 " + pending + " files" : "") : verb);
        summary.setVisibility(has ? View.VISIBLE : View.GONE);
        summary.setText(snapshot.size() + (snapshot.size() == 1 ? " file" : " files") + " \u00b7 saved in Music/Audixa");
        hint.setVisibility(running ? View.VISIBLE : View.GONE);
        for (TextView c : chips) c.setAlpha(running ? 0.4f : 1f);
        for (TextView c : modeChips) c.setAlpha(running ? 0.4f : 1f);
        if (running) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void bindRow(AppState.Job j, View row) {
        ProgressBar bar = row.findViewById(R.id.bar);
        TextView status = row.findViewById(R.id.status);
        View play = row.findViewById(R.id.play), share = row.findViewById(R.id.share);
        boolean showBar = j.state == AppState.WORKING || j.state == AppState.DONE;
        bar.setVisibility(showBar ? View.VISIBLE : View.GONE);
        bar.setProgress(Math.round(j.progress * 1000));
        boolean showStatus = j.state != AppState.WAITING || j.message.length() > 0;
        status.setVisibility(showStatus ? View.VISIBLE : View.GONE);
        switch (j.state) {
            case AppState.WAITING: status.setText(j.message); status.setTextColor(0xFF8F86B3); break;
            case AppState.WORKING: status.setText(j.message); status.setTextColor(0xFF8F86B3); break;
            case AppState.DONE: status.setText("Done \u2713"); status.setTextColor(0xFF4FAE8C); break;
            case AppState.ERROR: status.setText(j.message); status.setTextColor(0xFFD9779A); break;
            default: status.setText("Stopped"); status.setTextColor(0xFF8F86B3); break;
        }
        boolean done = j.state == AppState.DONE && j.result != null;
        play.setVisibility(done ? View.VISIBLE : View.GONE);
        share.setVisibility(done ? View.VISIBLE : View.GONE);
        row.findViewById(R.id.remove).setEnabled(!(AppState.running && j.state == AppState.WORKING));
    }

    private void openResult(AppState.Job it, boolean share) {
        if (it.result == null) return;
        Intent i = new Intent(share ? Intent.ACTION_SEND : Intent.ACTION_VIEW);
        if (share) {
            i.setType("audio/mpeg");
            i.putExtra(Intent.EXTRA_STREAM, it.result);
        } else {
            i.setDataAndType(it.result, "audio/mpeg");
        }
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(share ? Intent.createChooser(i, "Share MP3") : i);
        } catch (Exception e) {
            Toast.makeText(this, "No app found for this", Toast.LENGTH_SHORT).show();
        }
    }

    private void startConversion() {
        if (AppState.running) return;
        boolean any = false;
        synchronized (AppState.JOBS) {
            for (AppState.Job j : AppState.JOBS) {
                if (j.state == AppState.WAITING || j.state == AppState.STOPPED) {
                    j.state = AppState.WAITING;
                    j.progress = 0;
                    j.message = AppState.voiceOnly ? "Waiting\u2026" : "Waiting\u2026";
                    any = true;
                }
            }
        }
        if (!any) return;
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
        AppState.running = true;
        AppState.bitrate = AppState.bitrate;
        Intent svc = new Intent(this, ConvertService.class)
                .setAction(ConvertService.ACTION_START)
                .putExtra(ConvertService.EXTRA_KBPS, AppState.bitrate)
                .putExtra(ConvertService.EXTRA_VOICE, AppState.voiceOnly);
        startForegroundService(svc);
        bindAll();
    }
}
