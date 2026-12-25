package com.ijat.audioflow;

import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/** Shared state between the screen and the background conversion service (same process). */
final class AppState {
    static final int WAITING = 0, WORKING = 1, DONE = 2, ERROR = 3, STOPPED = 4;

    static final class Job {
        Uri uri;
        String name;
        long size;
        Uri result;
        volatile int state = WAITING;
        volatile String message = "";
        volatile float progress; // 0..1
    }

    static final List<Job> JOBS = new ArrayList<>();
    static volatile int bitrate = 192;
    static volatile boolean voiceOnly = true;
    static volatile boolean running = false;

    private AppState() {
    }
}
