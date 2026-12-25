package com.ijat.audioflow;

/** Thin wrapper over LAME (compiled from source in src/main/jni). */
final class Mp3Encoder {
    static {
        System.loadLibrary("audioflowlame");
    }

    private static native long nInit(int channels, int rate, int kbps);
    private static native int nEncode(long h, short[] pcm, int frames, int channels, byte[] out);
    private static native int nFlush(long h, byte[] out);
    private static native void nClose(long h);

    private long handle;
    private final int channels;

    Mp3Encoder(int channels, int sampleRate, int kbps) {
        this.channels = channels;
        handle = nInit(channels, sampleRate, kbps);
        if (handle == 0) throw new IllegalStateException("Could not start the MP3 encoder");
    }

    /** pcm is interleaved 16-bit; returns bytes written to out. */
    int encode(short[] pcm, int frames, byte[] out) {
        int n = nEncode(handle, pcm, frames, channels, out);
        if (n < 0) throw new IllegalStateException("MP3 encoder error " + n);
        return n;
    }

    int flush(byte[] out) {
        return Math.max(0, nFlush(handle, out));
    }

    void close() {
        if (handle != 0) {
            nClose(handle);
            handle = 0;
        }
    }
}
