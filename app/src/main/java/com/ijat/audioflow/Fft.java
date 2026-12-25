package com.ijat.audioflow;

/** Mixed-radix (2, 3, 5 and other small primes) complex FFT for one fixed size. */
final class Fft {
    private final int n;
    private final double[] cos, sin;
    private final double[] tr, ti;
    private final double[] sr, si;

    Fft(int n) {
        this.n = n;
        cos = new double[n];
        sin = new double[n];
        for (int i = 0; i < n; i++) {
            cos[i] = Math.cos(2 * Math.PI * i / n);
            sin[i] = Math.sin(2 * Math.PI * i / n);
        }
        tr = new double[n];
        ti = new double[n];
        sr = new double[64];
        si = new double[64];
    }

    /** In place. sign = -1 forward, +1 inverse (no scaling). */
    void transform(double[] re, double[] im, int sign) {
        rec(re, im, 0, 1, tr, ti, 0, n, sign);
        System.arraycopy(tr, 0, re, 0, n);
        System.arraycopy(ti, 0, im, 0, n);
    }

    private void rec(double[] xr, double[] xi, int off, int stride,
                     double[] yr, double[] yi, int yo, int len, int sign) {
        if (len == 1) {
            yr[yo] = xr[off];
            yi[yo] = xi[off];
            return;
        }
        int p = 2;
        while (len % p != 0) p++;
        int m = len / p;
        for (int q = 0; q < p; q++) {
            rec(xr, xi, off + q * stride, stride * p, yr, yi, yo + q * m, m, sign);
        }
        int step = n / len;
        for (int k = 0; k < m; k++) {
            for (int q = 0; q < p; q++) {
                int idx = yo + q * m + k;
                int tw = (int) (((long) q * k * step) % n);
                double c = cos[tw], s = sign * sin[tw];
                sr[q] = yr[idx] * c - yi[idx] * s;
                si[q] = yr[idx] * s + yi[idx] * c;
            }
            for (int r = 0; r < p; r++) {
                double ar = 0, ai = 0;
                for (int q = 0; q < p; q++) {
                    int tw = (int) (((long) q * r * m * step) % n);
                    double c = cos[tw], s = sign * sin[tw];
                    ar += sr[q] * c - si[q] * s;
                    ai += sr[q] * s + si[q] * c;
                }
                yr[yo + r * m + k] = ar;
                yi[yo + r * m + k] = ai;
            }
        }
    }
}
