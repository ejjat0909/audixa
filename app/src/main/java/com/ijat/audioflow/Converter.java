package com.ijat.audioflow;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/** Video/audio file -> MP3 in Music/Audixa. Decodes with MediaCodec, encodes with LAME. */
final class Converter {
    interface Progress {
        void onProgress(float fraction);
    }

    /** Receives decoded interleaved 16-bit PCM. */
    private interface PcmSink {
        void format(int channels, int rate) throws Exception;
        void write(short[] pcm, int frames) throws Exception;
    }

    private volatile boolean cancelled;

    boolean isCancelledFlag() {
        return cancelled;
    }

    void cancel() {
        cancelled = true;
    }

    Uri convert(Context ctx, Uri source, String baseName, int kbps, boolean voiceOnly, Progress progress) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        String name = voiceOnly ? baseName + " (voice)" : baseName;
        ContentValues v = new ContentValues();
        v.put(MediaStore.Audio.Media.DISPLAY_NAME, name + ".mp3");
        v.put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg");
        v.put(MediaStore.Audio.Media.TITLE, name);
        v.put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Audixa");
        v.put(MediaStore.Audio.Media.IS_PENDING, 1);
        Uri out = cr.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
        if (out == null) throw new IOException("Could not create the output file");

        boolean ok = false;
        try (OutputStream os = new BufferedOutputStream(cr.openOutputStream(out), 1 << 16)) {
            if (voiceOnly) {
                voiceToMp3(ctx, source, kbps, os, progress);
            } else {
                Mp3Sink sink = new Mp3Sink(os, kbps, 2);
                try {
                    decode(ctx, source, sink, progress, 0f, 1f);
                    sink.finish();
                } finally {
                    sink.close();
                }
            }
            ok = true;
        } finally {
            if (!ok) cr.delete(out, null, null);
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.Audio.Media.IS_PENDING, 0);
        cr.update(out, done, null, null);
        return out;
    }

    // ---- voice-only path: decode -> 44.1k stereo temp file -> AI separation -> MP3 ----

    private void voiceToMp3(Context ctx, Uri source, int kbps, OutputStream os, Progress progress) throws Exception {
        File tmp = File.createTempFile("pcm", ".raw", ctx.getCacheDir());
        try {
            final long[] frames = {0};
            try (OutputStream raw = new BufferedOutputStream(new FileOutputStream(tmp), 1 << 16)) {
                ResampleSink rs = new ResampleSink(raw, frames);
                decode(ctx, source, rs, progress, 0f, 0.08f);
            }
            if (frames[0] == 0) throw new IOException("Nothing could be decoded from this file");
            Mp3Sink mp3 = new Mp3Sink(os, kbps, 2);
            try {
                mp3.format(2, 44100);
                new VoiceSeparator().separate(ctx, tmp, frames[0],
                        (pcm, n) -> mp3.write(pcm, n),
                        f -> progress.onProgress(0.08f + 0.92f * f), this);
                mp3.finish();
            } finally {
                mp3.close();
            }
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    /** Converts any decoded layout to 44.1 kHz stereo and writes raw little-endian PCM16. */
    private static final class ResampleSink implements PcmSink {
        private final OutputStream out;
        private final long[] counter;
        private int ch = 2, rate = 44100;
        private double step = 1, pos = 0;
        private long base = 0;
        private short prevL, prevR;
        private byte[] buf = new byte[0];

        ResampleSink(OutputStream out, long[] counter) {
            this.out = out;
            this.counter = counter;
        }

        @Override
        public void format(int channels, int rate) {
            this.ch = channels;
            this.rate = rate;
            this.step = rate / 44100.0;
        }

        @Override
        public void write(short[] pcm, int frames) throws IOException {
            int need = (int) (frames / step + 4) * 4;
            if (buf.length < need) buf = new byte[need];
            int o = 0;
            while (pos + 1 <= base + frames - 1) {
                long i0 = (long) Math.floor(pos);
                double fr = pos - i0;
                short l0, r0, l1, r1;
                if (i0 < base) {
                    l0 = prevL;
                    r0 = prevR;
                } else {
                    int k = (int) (i0 - base);
                    l0 = pcm[k * ch];
                    r0 = pcm[k * ch + (ch > 1 ? 1 : 0)];
                }
                int k1 = (int) (i0 + 1 - base);
                l1 = pcm[k1 * ch];
                r1 = pcm[k1 * ch + (ch > 1 ? 1 : 0)];
                short l = (short) Math.round(l0 + (l1 - l0) * fr);
                short r = (short) Math.round(r0 + (r1 - r0) * fr);
                buf[o++] = (byte) l;
                buf[o++] = (byte) (l >> 8);
                buf[o++] = (byte) r;
                buf[o++] = (byte) (r >> 8);
                counter[0]++;
                pos += step;
            }
            if (frames > 0) {
                prevL = pcm[(frames - 1) * ch];
                prevR = pcm[(frames - 1) * ch + (ch > 1 ? 1 : 0)];
            }
            base += frames;
            out.write(buf, 0, o);
        }
    }

    private static final class Mp3Sink implements PcmSink {
        private final OutputStream os;
        private final int kbps;
        private int outCh;
        private Mp3Encoder enc;
        private byte[] mp3 = new byte[0];

        Mp3Sink(OutputStream os, int kbps, int unused) {
            this.os = os;
            this.kbps = kbps;
        }

        @Override
        public void format(int channels, int rate) {
            outCh = Math.min(channels, 2);
            if (enc != null) enc.close();
            enc = new Mp3Encoder(outCh, rate, kbps);
        }

        @Override
        public void write(short[] pcm, int frames) throws Exception {
            int need = (int) (1.25 * frames + 7200);
            if (mp3.length < need) mp3 = new byte[need];
            int n = enc.encode(pcm, frames, mp3);
            if (n > 0) os.write(mp3, 0, n);
        }

        void finish() throws Exception {
            if (enc == null) throw new IOException("Nothing could be decoded from this file");
            if (mp3.length < 7200) mp3 = new byte[7200];
            int n = enc.flush(mp3);
            if (n > 0) os.write(mp3, 0, n);
        }

        void close() {
            if (enc != null) enc.close();
        }

        int channels() {
            return outCh;
        }
    }

    // ---- decoding ----

    /** Decodes the first audio track; sink gets interleaved PCM with min(channels, 2) channels. */
    private void decode(Context ctx, Uri source, PcmSink sink, Progress progress, float p0, float p1) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(ctx, source, null);
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String m = f.getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) throw new IOException("This file has no audio track");
            ex.selectTrack(track);
            long durationUs = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;

            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean started = false;
            int channels = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            boolean isFloat = false;
            short[] pcm = new short[0];

            while (true) {
                if (cancelled) throw new InterruptedException("Cancelled");
                if (!inputDone) {
                    int idx = codec.dequeueInputBuffer(10_000);
                    if (idx >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(idx);
                        int n = ex.readSampleData(ib, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(idx, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }

                int oi = codec.dequeueOutputBuffer(info, 10_000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            && of.getInteger(MediaFormat.KEY_PCM_ENCODING) == 4; // ENCODING_PCM_FLOAT
                } else if (oi >= 0) {
                    if (info.size > 0) {
                        int outCh = Math.min(channels, 2);
                        if (!started) {
                            sink.format(outCh, rate);
                            started = true;
                        }
                        ByteBuffer ob = codec.getOutputBuffer(oi);
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ob.order(ByteOrder.nativeOrder());
                        int samples = info.size / (isFloat ? 4 : 2);
                        int frames = samples / channels;
                        if (pcm.length < frames * outCh) pcm = new short[frames * outCh];
                        if (isFloat) {
                            FloatBuffer fb = ob.asFloatBuffer();
                            for (int f = 0; f < frames; f++)
                                for (int c = 0; c < outCh; c++) {
                                    float s = fb.get(f * channels + c);
                                    pcm[f * outCh + c] = (short) (Math.max(-1f, Math.min(1f, s)) * 32767f);
                                }
                        } else {
                            ShortBuffer sb = ob.asShortBuffer();
                            if (channels == outCh) {
                                sb.get(pcm, 0, frames * outCh);
                            } else {
                                for (int f = 0; f < frames; f++)
                                    for (int c = 0; c < outCh; c++) pcm[f * outCh + c] = sb.get(f * channels + c);
                            }
                        }
                        sink.write(pcm, frames);
                        if (durationUs > 0) {
                            float f = Math.min(1f, (float) info.presentationTimeUs / durationUs);
                            progress.onProgress(p0 + (p1 - p0) * f);
                        }
                    }
                    boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    codec.releaseOutputBuffer(oi, false);
                    if (eos) break;
                }
            }
            progress.onProgress(p1);
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) { }
                codec.release();
            }
            ex.release();
        }
    }
}
