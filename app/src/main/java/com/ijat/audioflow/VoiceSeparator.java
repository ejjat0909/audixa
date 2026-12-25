package com.ijat.audioflow;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * On-device vocal isolation with the MDX-Net "Voc_FT" model (ONNX).
 * Input: 44.1 kHz stereo 16-bit PCM file. Output: vocals only, streamed to a sink.
 */
final class VoiceSeparator {
    interface Sink {
        void write(short[] interleaved, int frames) throws Exception;
    }

    interface Progress {
        void onProgress(float fraction);
    }

    private static final int N = 7680;          // FFT size
    private static final int HOP = 1024;
    private static final int F = 3072;          // frequency bins used by the model
    private static final int T = 256;           // frames per chunk
    private static final int CH = HOP * (T - 1); // samples per model chunk
    private static final int TRIM = N / 2;
    private static final int GEN = CH - 2 * TRIM;
    private static final float COMP = 1.021f;

    private final Fft fft = new Fft(N);
    private final double[] win = new double[N];
    private final double[] env = new double[CH + N];

    VoiceSeparator() {
        for (int i = 0; i < N; i++) win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / N);
        for (int t = 0; t < T; t++) {
            int start = t * HOP;
            for (int i = 0; i < N; i++) env[start + i] += win[i] * win[i];
        }
    }

    private static File modelFile(Context ctx) throws Exception {
        File f = new File(ctx.getFilesDir(), "voc_ft.onnx");
        if (f.exists() && f.length() > 60_000_000L) return f;
        File tmp = new File(ctx.getFilesDir(), "voc_ft.onnx.part");
        try (InputStream in = ctx.getAssets().open("voc_ft.onnx");
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        if (!tmp.renameTo(f)) throw new java.io.IOException("Could not prepare the voice model");
        return f;
    }

    void separate(Context ctx, File pcm, long frames, Sink sink, Progress progress, Converter cancel) throws Exception {
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        try (OrtSession.SessionOptions opts = new OrtSession.SessionOptions()) {
            opts.setIntraOpNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())));
            opts.setMemoryPatternOptimization(false);
            try (OrtSession session = env.createSession(modelFile(ctx).getAbsolutePath(), opts);
                 RandomAccessFile raf = new RandomAccessFile(pcm, "r")) {
                run(env, session, raf, frames, sink, progress, cancel);
            }
        }
    }

    private void run(OrtEnvironment ortEnv, OrtSession session, RandomAccessFile raf, long frames,
                     Sink sink, Progress progress, Converter cancel) throws Exception {
        float[][] seg = new float[2][CH];
        ByteBuffer inBuf = ByteBuffer.allocateDirect(4 * F * T * 4).order(ByteOrder.nativeOrder());
        FloatBuffer inF = inBuf.asFloatBuffer();
        float[][] voc = new float[2][CH];
        byte[] raw = new byte[CH * 4];
        short[] outPcm = new short[GEN * 2];
        long chunks = (frames + GEN - 1) / GEN;
        double[] re = new double[N], im = new double[N];
        long[] shape = {1, 4, F, T};
        String inName = session.getInputNames().iterator().next();

        for (long c = 0; c < chunks; c++) {
            if (cancel.isCancelledFlag()) throw new InterruptedException("Cancelled");
            long st = c * GEN;                  // first output frame of this chunk
            long first = st - TRIM;             // first input frame (may be negative -> zeros)
            readSegment(raf, frames, first, seg, raw);

            // forward STFT -> model input [ch*2 + (re,im)][F][T]
            for (int ch = 0; ch < 2; ch++) {
                for (int t = 0; t < T; t++) {
                    int centre = t * HOP;
                    for (int i = 0; i < N; i++) {
                        int j = centre - N / 2 + i;
                        if (j < 0) j = -j;
                        if (j >= CH) j = 2 * (CH - 1) - j;
                        re[i] = seg[ch][j] * win[i];
                        im[i] = 0;
                    }
                    fft.transform(re, im, -1);
                    int baseRe = (ch * 2) * F * T, baseIm = (ch * 2 + 1) * F * T;
                    for (int f = 0; f < F; f++) {
                        inF.put(baseRe + f * T + t, (float) re[f]);
                        inF.put(baseIm + f * T + t, (float) im[f]);
                    }
                }
            }
            inF.rewind();

            float[] out;
            try (OnnxTensor tensor = OnnxTensor.createTensor(ortEnv, inF, shape);
                 OrtSession.Result res = session.run(Collections.singletonMap(inName, tensor))) {
                FloatBuffer ob = ((OnnxTensor) res.get(0)).getFloatBuffer();
                out = new float[4 * F * T];
                ob.get(out);
            }

            // inverse STFT with overlap-add
            for (int ch = 0; ch < 2; ch++) java.util.Arrays.fill(voc[ch], 0f);
            double[][] acc = new double[2][CH + N];
            for (int ch = 0; ch < 2; ch++) {
                int baseRe = (ch * 2) * F * T, baseIm = (ch * 2 + 1) * F * T;
                for (int t = 0; t < T; t++) {
                    java.util.Arrays.fill(re, 0);
                    java.util.Arrays.fill(im, 0);
                    for (int f = 0; f < F; f++) {
                        double a = out[baseRe + f * T + t], b = out[baseIm + f * T + t];
                        re[f] = a;
                        im[f] = b;
                        if (f > 0) {
                            re[N - f] = a;
                            im[N - f] = -b;
                        }
                    }
                    fft.transform(re, im, 1);
                    int start = t * HOP;
                    for (int i = 0; i < N; i++) acc[ch][start + i] += re[i] / N * win[i];
                }
                for (int i = 0; i < CH; i++) {
                    double e = env[i + N / 2];
                    voc[ch][i] = (float) (acc[ch][i + N / 2] / (e < 1e-8 ? 1 : e));
                }
            }

            int n = (int) Math.min(GEN, frames - st);
            for (int i = 0; i < n; i++) {
                for (int ch = 0; ch < 2; ch++) {
                    float v = voc[ch][TRIM + i] * COMP;
                    v = Math.max(-1f, Math.min(1f, v));
                    outPcm[i * 2 + ch] = (short) (v * 32767f);
                }
            }
            sink.write(outPcm, n);
            progress.onProgress((float) (c + 1) / chunks);
        }
    }

    /** Fills seg with CH frames starting at frame `first` (zeros outside the file). */
    private static void readSegment(RandomAccessFile raf, long frames, long first, float[][] seg, byte[] raw) throws Exception {
        java.util.Arrays.fill(seg[0], 0f);
        java.util.Arrays.fill(seg[1], 0f);
        long from = Math.max(0, first);
        long to = Math.min(frames, first + CH);
        if (to <= from) return;
        int count = (int) (to - from);
        raf.seek(from * 4);
        raf.readFully(raw, 0, count * 4);
        ByteBuffer bb = ByteBuffer.wrap(raw, 0, count * 4).order(ByteOrder.LITTLE_ENDIAN);
        int dst = (int) (from - first);
        for (int i = 0; i < count; i++) {
            seg[0][dst + i] = bb.getShort() / 32768f;
            seg[1][dst + i] = bb.getShort() / 32768f;
        }
    }
}
