package com.ijat.audioflow;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;


/** Foreground service so conversion keeps going while the app is in the background or the screen is off. */
public class ConvertService extends Service {
    static final String ACTION_START = "com.ijat.audioflow.START";
    static final String ACTION_STOP = "com.ijat.audioflow.STOP";
    static final String EXTRA_KBPS = "kbps";
    static final String EXTRA_VOICE = "voice";
    private static final String CHANNEL = "conversion";
    private static final int NID = 41;

    private Converter converter;
    private volatile boolean active;
    private PowerManager.WakeLock wakeLock;
    private long lastNotify;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Converting", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Shows the progress of voice extraction and MP3 conversion");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_STOP.equals(intent.getAction())) {
            if (converter != null) converter.cancel();
            return START_NOT_STICKY;
        }
        if (ACTION_START.equals(intent.getAction())) {
            if (active) return START_NOT_STICKY;
            active = true;
            AppState.running = true;
            final int kbps = intent.getIntExtra(EXTRA_KBPS, AppState.bitrate);
            final boolean voice = intent.getBooleanExtra(EXTRA_VOICE, AppState.voiceOnly);
            startInForeground(buildNotification(true, "Starting\u2026", null, 0, 0, 0));

            PowerManager pm = getSystemService(PowerManager.class);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "audixa:convert");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(6 * 60 * 60 * 1000L);
            converter = new Converter();
            final Converter conv = converter;
            Thread t = new Thread(() -> work(conv, kbps, voice), "audioflow-convert");
            t.start();
        }
        return START_NOT_STICKY;
    }

    private void startInForeground(Notification n) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING);
        } else {
            startForeground(NID, n);
        }
    }

    private void work(Converter conv, int kbps, boolean voice) {
        int total = 0, index = 0, done = 0, failed = 0;
        synchronized (AppState.JOBS) {
            for (AppState.Job j : AppState.JOBS) if (j.state == AppState.WAITING || j.state == AppState.STOPPED) total++;
        }
        final int totalFiles = total;
        boolean stopped = false;
        for (AppState.Job j : AppState.JOBS) {
            if (j.state != AppState.WAITING && j.state != AppState.STOPPED) continue;
            if (conv.isCancelledFlag()) {
                stopped = true;
                break;
            }
            index++;
            j.state = AppState.WORKING;
            j.progress = 0;
            j.message = voice ? "Preparing\u2026" : "Converting\u2026";
            final AppState.Job job = j;
            final int idx = index;
            try {
                String base = j.name.replaceAll("\\.[^.]{1,5}$", "");
                Uri out = conv.convert(this, j.uri, base, kbps, voice, f -> {
                    job.progress = f;
                    if (voice) job.message = f < 0.08f ? "Reading audio\u2026" : "Separating voice\u2026 " + Math.round(f * 100) + "%";
                    else job.message = "Converting\u2026 " + Math.round(f * 100) + "%";
                    notifyProgress(idx, totalFiles, job);
                });
                j.result = out;
                j.progress = 1f;
                j.state = AppState.DONE;
                j.message = "Done \u2713";
                done++;
            } catch (InterruptedException e) {
                j.state = AppState.STOPPED;
                j.message = "Stopped";
                stopped = true;
                j.progress = 0;
                break;
            } catch (Throwable e) {
                String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                j.state = AppState.ERROR;
                j.message = "Couldn\u2019t convert: " + m;
                failed++;
            }
        }
        if (stopped || conv.isCancelledFlag()) {
            for (AppState.Job j : AppState.JOBS)
                if (j.state == AppState.WAITING) j.message = "";
        }
        active = false;
        AppState.running = false;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();

        NotificationManager nm = getSystemService(NotificationManager.class);
        if (done > 0 && failed == 0) {
            Notification n = buildNotification(false,
                    done == 1 ? "Voice saved \u2713" : done + " files saved \u2713",
                    voice ? "Tap to open" : "Tap to open", 0, 0, 0);
            n.flags |= Notification.FLAG_AUTO_CANCEL;
            stopForeground(STOP_FOREGROUND_DETACH);
            nm.notify(NID, n);
        } else if (done > 0) {
            Notification n = buildNotification(false, done + " saved, " + failed + " failed",
                    "Tap to open", 0, 0, 0);
            n.flags |= Notification.FLAG_AUTO_CANCEL;
            stopForeground(STOP_FOREGROUND_DETACH);
            nm.notify(NID, n);
        } else if (stopped) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else if (failed > 0) {
            Notification n = buildNotification(false, "Couldn\u2019t convert", "Tap to see what went wrong", 0, 0, 0);
            n.flags |= Notification.FLAG_AUTO_CANCEL;
            stopForeground(STOP_FOREGROUND_DETACH);
            nm.notify(NID, n);
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE);
        }
        stopSelf();
    }

    private void notifyProgress(int idx, int total, AppState.Job job) {
        long now = System.currentTimeMillis();
        if (now - lastNotify < 400 && job.progress < 1f) return;
        lastNotify = now;
        String title = (AppState.voiceOnly ? "Extracting voice" : "Converting to MP3")
                + (total > 1 ? " \u00b7 " + idx + " of " + total : "");
        String text = job.name + " \u2014 " + Math.round(job.progress * 100) + "%";
        getSystemService(NotificationManager.class).notify(NID,
                buildNotification(true, title, text, (int) (job.progress * 1000), 1000, idx * 1000 / Math.max(1, total)));
    }

    private Notification buildNotification(boolean ongoing, String title, String text, int progress, int max, int overallPermille) {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title)
                .setContentIntent(pi)
                .setOnlyAlertOnce(true)
                .setOngoing(ongoing);
        if (text != null) b.setContentText(text);
        if (ongoing && max > 0) {
            b.setProgress(max, progress, false);
            if (overallPermille > 0) b.setSubText("Overall " + (overallPermille / 10) + "%");
            Intent stop = new Intent(this, ConvertService.class).setAction(ACTION_STOP);
            PendingIntent sp = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            b.addAction(new Notification.Action.Builder(null, "Stop", sp).build());
        }
        return b.build();
    }

    @Override
    public void onDestroy() {
        if (converter != null) converter.cancel();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
