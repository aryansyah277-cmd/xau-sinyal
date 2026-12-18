package com.ary.xausinyal.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * Model data dan indikator dasar (pure Java, tanpa dependensi Android).
 * Mesin analisa utama ada di {@link StructureAnalyzer}.
 */
public class Analyzer {

    public static class Candle {
        public final long t; // detik epoch UTC (waktu buka candle)
        public final double o, h, l, c;
        public Candle(long t, double o, double h, double l, double c) {
            this.t = t; this.o = o; this.h = h; this.l = l; this.c = c;
        }
    }

    /** Ringkasan order book FastBull (hanya info tampilan, tidak masuk skor). */
    public static class OrderBook {
        public double[] price;      // harga tiap baris
        public double[] ordBuy;     // open orders sisi buy
        public double[] ordSell;    // open orders sisi sell (nilai absolut)
        public double[] posBuy;     // open positions long
        public double[] posSell;    // open positions short
        public double[] posPrice;
        public double longPct = 50; // % posisi long dari total
    }

    // ---------- Indikator ----------
    public static List<Candle> aggregate(List<Candle> src, int sec) {
        List<Candle> out = new ArrayList<>();
        long bucket = -1;
        double o = 0, h = 0, l = 0, c = 0;
        for (Candle k : src) {
            long b = (k.t / sec) * sec;
            if (b != bucket) {
                if (bucket >= 0) out.add(new Candle(bucket, o, h, l, c));
                bucket = b; o = k.o; h = k.h; l = k.l; c = k.c;
            } else {
                h = Math.max(h, k.h); l = Math.min(l, k.l); c = k.c;
            }
        }
        if (bucket >= 0) out.add(new Candle(bucket, o, h, l, c));
        return out;
    }

    public static double atr(List<Candle> k, int n) {
        if (k.size() < n + 1) return 5;
        double s = 0;
        for (int i = k.size() - n; i < k.size(); i++) {
            Candle a = k.get(i), p = k.get(i - 1);
            s += Math.max(a.h - a.l, Math.max(Math.abs(a.h - p.c), Math.abs(a.l - p.c)));
        }
        return s / n;
    }

    /** Stochastic (k, smoothK, d). Mengembalikan {K_prev, D_prev, K, D}. */
    public static double[] stoch(List<Candle> k, int len, int sm, int d) {
        int n = k.size();
        double[] raw = new double[n];
        for (int i = 0; i < n; i++) {
            if (i < len - 1) { raw[i] = Double.NaN; continue; }
            double hh = -1e18, ll = 1e18;
            for (int j = i - len + 1; j <= i; j++) { hh = Math.max(hh, k.get(j).h); ll = Math.min(ll, k.get(j).l); }
            raw[i] = hh - ll == 0 ? 50 : 100 * (k.get(i).c - ll) / (hh - ll);
        }
        double[] K = sma(raw, sm), D = sma(K, d);
        return new double[]{K[n - 2], D[n - 2], K[n - 1], D[n - 1]};
    }

    static double[] sma(double[] a, int n) {
        double[] r = new double[a.length];
        for (int i = 0; i < a.length; i++) {
            if (i < n - 1) { r[i] = Double.NaN; continue; }
            double s = 0; boolean ok = true;
            for (int j = i - n + 1; j <= i; j++) { if (Double.isNaN(a[j])) { ok = false; break; } s += a[j]; }
            r[i] = ok ? s / n : Double.NaN;
        }
        return r;
    }

    public static double ema(List<Candle> k, int n, int endExclusiveOffset) {
        int end = k.size() - endExclusiveOffset;
        double a = 2.0 / (n + 1), e = k.get(Math.max(0, end - n * 3)).c;
        for (int i = Math.max(0, end - n * 3); i < end; i++) e = a * k.get(i).c + (1 - a) * e;
        return e;
    }
}
