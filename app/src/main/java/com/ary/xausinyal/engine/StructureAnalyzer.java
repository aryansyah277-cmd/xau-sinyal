package com.ary.xausinyal.engine;

import com.ary.xausinyal.engine.Analyzer.Candle;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Mesin analisa v3 — 90% teknikal, 10% berita. Tidak memakai DXY / korelasi dolar / order book.
 *
 * Teknikal (90):
 *   30  Struktur & tren: struktur H1 (12) + struktur H4 (8) + posisi EMA 20/50 H1 (10)
 *   20  Kualitas level kunci (swing H1/H4 teruji, high/low kemarin, angka bulat)
 *   20  Trigger entry M5 (pinbar / engulfing 12, Stochastic 5,3,3 menyilang 8)
 *   10  Kondisi pasar: sesi aktif (6) + volatilitas normal (4)
 *   10  Manajemen risiko: SL ketat (1-3x ATR M5), TP1 selalu R:R 1:2; berkurang bila ada level kuat sebelum TP1
 * Berita (10):
 *   10  Penuh bila tidak ada berita besar USD dekat. Mulai 60 menit menjelang rilis nilainya turun
 *       sampai 0 saat rilis, lalu pulih dalam 30 menit sesudahnya. Efek maksimal hanya 10 poin.
 *
 * Sinyal yang melawan struktur H1 dibatasi skornya maksimal 60 (di bawah batas notifikasi bawaan 70).
 */
public class StructureAnalyzer {

    public static final int NEWS_BEFORE_SEC = 3600; // mulai berpengaruh 60 menit sebelum rilis
    public static final int NEWS_AFTER_SEC = 1800;  // pulih penuh 30 menit sesudah rilis
    public static final int STALE_SEC = 1500;       // data lebih tua dari 25 menit = pasar tutup / data macet

    public static class Level {
        public double price; public int touches; public boolean pdh, pdl, round, round100, h4;
        Level(double p) { price = p; touches = 1; }
        public int strength() {
            return touches + (pdh || pdl ? 1 : 0) + (round ? 1 : 0) + (round100 ? 1 : 0) + (h4 ? 1 : 0);
        }
    }

    public static class Signal {
        public String side, kind;
        public double entry, sl, tp1, tp2, rr;
        public double nearSup = Double.NaN, nearRes = Double.NaN;
        public boolean blocked;
        public int score, sStructure, sLevel, sTrigger, sMarket, sRisk, sNews;
        public List<String> reasons = new ArrayList<>();

        public int technical() { return sStructure + sLevel + sTrigger + sMarket + sRisk; }

        public String title() {
            if ("SIAP".equals(kind)) return String.format(Locale.US, "SIAP-SIAP %s XAUUSD dekat %.1f", side, entry);
            if ("MOMENTUM".equals(kind)) return String.format(Locale.US, "MOMENTUM %s XAUUSD @ %.1f (skor %d)", side, entry, score);
            return String.format(Locale.US, "%s XAUUSD @ %.1f (skor %d)", side, entry, score);
        }

        public String body() {
            StringBuilder b = new StringBuilder();
            if ("SIAP".equals(kind))
                b.append(String.format(Locale.US, "Rencana: %s di %.1f | SL %.1f | TP %.1f", side, entry, sl, tp1));
            else
                b.append(String.format(Locale.US, "Entry %.1f | SL %.1f | TP1 %.1f | TP2 %.1f | R:R 1:%.1f", entry, sl, tp1, tp2, rr));
            if (!"SIAP".equals(kind))
                b.append(String.format(Locale.US,
                        "\nTeknikal %d/90 (struktur %d, level %d, trigger %d, pasar %d, risiko %d) • Berita %d/10",
                        technical(), sStructure, sLevel, sTrigger, sMarket, sRisk, sNews));
            String sr = srLine();
            if (!sr.isEmpty()) b.append("\n").append(sr);
            for (String r : reasons) b.append("\n• ").append(r);
            return b.toString();
        }

        /** "S 3613.9 • R 3628.5" untuk subteks notifikasi. */
        public String srShort() {
            if (Double.isNaN(nearSup) && Double.isNaN(nearRes)) return "";
            return String.format(Locale.US, "S %s • R %s",
                    Double.isNaN(nearSup) ? "-" : String.format(Locale.US, "%.1f", nearSup),
                    Double.isNaN(nearRes) ? "-" : String.format(Locale.US, "%.1f", nearRes));
        }

        /** "Support terdekat 3613.9 | Resisten terdekat 3628.5" (kosong bila tidak ada). */
        public String srLine() {
            if (Double.isNaN(nearSup) && Double.isNaN(nearRes)) return "";
            return String.format(Locale.US, "Support terdekat %s | Resisten terdekat %s",
                    Double.isNaN(nearSup) ? "-" : String.format(Locale.US, "%.1f", nearSup),
                    Double.isNaN(nearRes) ? "-" : String.format(Locale.US, "%.1f", nearRes));
        }
    }

    public static class Result {
        public double price, atrH1, stochK, stochD, volRatio = 1;
        public int trendH1, trendH4, trendM5, trendEma;
        public boolean stale, activeSession;
        public int dataAgeMin;
        public int newsPoints = 10;     // 0..10, 10 = tidak ada berita yang mengganggu
        public boolean newsNear;
        public String newsNote = "";
        public Level support, resistance;
        public double lastSwingHigh = Double.NaN, lastSwingLow = Double.NaN;
        public List<Signal> signals = new ArrayList<>();
        public String note = "";

        public static String trendName(int t) { return t > 0 ? "NAIK (HH/HL)" : t < 0 ? "TURUN (LH/LL)" : "SIDEWAYS"; }

        /** Satu baris untuk notifikasi status: harga + resisten & support terdekat. */
        public String shortLine() {
            return String.format(Locale.US, "Harga %.1f | Resisten %s | Support %s", price,
                    resistance == null ? "-" : String.format(Locale.US, "%.1f", resistance.price),
                    support == null ? "-" : String.format(Locale.US, "%.1f", support.price));
        }

        public String structLine() {
            return "Struktur H4: " + trendName(trendH4) + "\nStruktur H1: " + trendName(trendH1) + "\nStruktur M5: " + trendName(trendM5);
        }

        static String emaName(int t) { return t > 0 ? "NAIK" : t < 0 ? "TURUN" : "campur"; }

        public String summary() {
            StringBuilder b = new StringBuilder();
            b.append(String.format(Locale.US, "Harga: %.2f\n", price));
            b.append("Struktur H4: ").append(trendName(trendH4)).append("\n");
            b.append("Struktur H1: ").append(trendName(trendH1)).append("\n");
            b.append("Struktur M5: ").append(trendName(trendM5)).append("\n");
            b.append("EMA 20/50 H1: ").append(emaName(trendEma)).append("\n");
            if (!Double.isNaN(lastSwingHigh))
                b.append(String.format(Locale.US, "Swing H1: high %.1f / low %.1f\n", lastSwingHigh, lastSwingLow));
            b.append("Resisten: ").append(lv(resistance)).append("\n");
            b.append("Support : ").append(lv(support)).append("\n");
            b.append(String.format(Locale.US, "Stoch 5m: %.0f / %.0f   ATR H1: %.1f\n", stochK, stochD, atrH1));
            b.append(String.format(Locale.US, "Pasar: %s, volatilitas M5 %.1fx normal\n",
                    activeSession ? "sesi aktif" : "sesi sepi", volRatio));
            if (newsNear) b.append("📰 ").append(newsNote).append(" (efek berita ").append(10 - newsPoints).append("/10)\n");
            if (!note.isEmpty()) b.append(note).append("\n");
            return b.toString();
        }

        static String lv(Level l) {
            if (l == null) return "-";
            String tag = l.pdh ? " PDH" : l.pdl ? " PDL" : l.round100 ? " angka bulat" : "";
            return String.format(Locale.US, "%.1f (kekuatan %d%s)", l.price, l.strength(), tag);
        }
    }

    // ---------------- util ----------------
    static double atr(List<Candle> k, int n) {
        if (k.size() < n + 1) return 8;
        double s = 0;
        for (int i = k.size() - n; i < k.size(); i++) {
            Candle a = k.get(i), p = k.get(i - 1);
            s += Math.max(a.h - a.l, Math.max(Math.abs(a.h - p.c), Math.abs(a.l - p.c)));
        }
        return s / n;
    }

    /** Swing tinggi/rendah terkonfirmasi (w candle kiri & kanan). Mengembalikan {highs, lows} berisi {harga, index}. */
    static List<double[]>[] swings(List<Candle> k, int w, int lookback) {
        List<double[]> hs = new ArrayList<>(), ls = new ArrayList<>();
        int from = Math.max(w, k.size() - lookback);
        for (int i = from; i < k.size() - w; i++) {
            Candle c = k.get(i);
            boolean hi = true, lo = true;
            for (int j = i - w; j <= i + w; j++) {
                if (j == i) continue;
                if (k.get(j).h > c.h || (j > i && k.get(j).h == c.h)) hi = false;
                if (k.get(j).l < c.l || (j > i && k.get(j).l == c.l)) lo = false;
            }
            if (hi) hs.add(new double[]{c.h, i});
            if (lo) ls.add(new double[]{c.l, i});
        }
        @SuppressWarnings("unchecked") List<double[]>[] r = new List[]{hs, ls};
        return r;
    }

    /** Tren dari struktur swing + break of structure. */
    static int trend(List<Candle> k, int w, int lookback, double[] outLast) {
        if (k.size() < w * 2 + 6) return 0;
        List<double[]>[] sw = swings(k, w, lookback);
        List<double[]> hs = sw[0], ls = sw[1];
        if (hs.size() < 2 || ls.size() < 2) return 0;
        double h2 = hs.get(hs.size() - 1)[0], h1 = hs.get(hs.size() - 2)[0];
        double l2 = ls.get(ls.size() - 1)[0], l1 = ls.get(ls.size() - 2)[0];
        if (outLast != null) { outLast[0] = h2; outLast[1] = l2; }
        double close = k.get(k.size() - 1).c;
        // break of structure: close menembus swing terakhir mengalahkan pola lama
        if (close > h2) return 1;
        if (close < l2) return -1;
        if (h2 > h1 && l2 > l1) return 1;
        if (h2 < h1 && l2 < l1) return -1;
        return 0;
    }

    static double[] stoch(List<Candle> k) { return Analyzer.stoch(k, 5, 3, 3); }

    /**
     * Efek berita: 10 poin penuh bila tidak ada berita dekat. Turun linear dari 60 menit sebelum rilis
     * sampai 0 saat rilis, lalu naik linear kembali ke 10 dalam 30 menit sesudahnya.
     * @return {poin 0..10, selisih detik ke berita terdekat (negatif = sudah rilis)}; poin 10 bila tidak ada berita dekat
     */
    static double[] newsEffect(long nowSec, long[] newsTimes) {
        double pts = 10, nearest = Double.NaN;
        if (newsTimes == null) return new double[]{10, Double.NaN};
        for (long nt : newsTimes) {
            double d = nt - nowSec; // >0 : belum rilis
            double p;
            if (d >= 0 && d <= NEWS_BEFORE_SEC) p = 10.0 * d / NEWS_BEFORE_SEC;
            else if (d < 0 && d >= -NEWS_AFTER_SEC) p = 10.0 * (-d) / NEWS_AFTER_SEC;
            else continue;
            if (p < pts) { pts = p; nearest = d; }
        }
        return new double[]{pts, nearest};
    }

    // ---------------- analisa ----------------
    /**
     * @param m5        candle XAUUSD 5m yang sudah close (lama -> baru), idealnya >= 1500 candle (±5 hari)
     * @param newsTimes waktu berita besar USD (epoch detik), boleh null
     * @param nowSec    waktu sekarang (epoch detik)
     */
    public static Result analyze(List<Candle> m5, long[] newsTimes, long nowSec) {
        Result r = new Result();
        if (m5 == null || m5.size() < 300) { r.note = "Data harga belum cukup (butuh ±1 hari data 5m)."; return r; }
        Candle last = m5.get(m5.size() - 1), prev = m5.get(m5.size() - 2);
        r.price = last.c;
        r.dataAgeMin = (int) Math.max(0, (nowSec - (last.t + 300)) / 60);
        r.stale = nowSec - (last.t + 300) > STALE_SEC;

        List<Candle> h1 = Analyzer.aggregate(m5, 3600);
        List<Candle> h4 = Analyzer.aggregate(m5, 14400);
        r.atrH1 = atr(h1, 14);
        double atr = r.atrH1;
        double[] lastSw = new double[]{Double.NaN, Double.NaN};
        r.trendH1 = trend(h1, 2, 72, lastSw);
        r.lastSwingHigh = lastSw[0]; r.lastSwingLow = lastSw[1];
        r.trendH4 = h4.size() >= 12 ? trend(h4, 2, 40, null) : 0;
        if (h1.size() >= 55) {
            double e20 = Analyzer.ema(h1, 20, 0), e50 = Analyzer.ema(h1, 50, 0);
            r.trendEma = (e20 > e50 && last.c > e50) ? 1 : (e20 < e50 && last.c < e50) ? -1 : 0;
        }
        r.trendM5 = trend(m5, 3, 150, null);
        double[] st = stoch(m5);
        r.stochK = st[2]; r.stochD = st[3];

        // ---- kondisi pasar: sesi + volatilitas
        int hourUtc = (int) ((nowSec % 86400) / 3600);
        r.activeSession = hourUtc >= 7 && hourUtc < 21; // London + New York
        double atr5 = atr(m5, 14), atr5Day = atr(m5, 288);
        r.volRatio = atr5Day > 0 ? atr5 / atr5Day : 1;

        // ---- berita (10%)
        double[] ne = newsEffect(nowSec, newsTimes);
        r.newsPoints = (int) Math.round(ne[0]);
        r.newsNear = r.newsPoints < 10;
        if (r.newsNear) {
            long mnt = Math.round(Math.abs(ne[1]) / 60.0);
            r.newsNote = ne[1] >= 0 ? "Berita besar USD " + mnt + " menit lagi — volatilitas bisa melonjak"
                    : "Berita besar USD rilis " + mnt + " menit lalu — pasar belum tenang";
        }

        // ---- level kunci
        double tol = Math.max(3, atr * 0.25);
        List<Level> levels = new ArrayList<>();
        List<double[]>[] sw = swings(h1, 2, 120);
        for (double[] s : sw[0]) addLevel(levels, s[0], tol);
        for (double[] s : sw[1]) addLevel(levels, s[0], tol);
        // swing H4 = level lebih kuat
        if (h4.size() >= 8) {
            List<double[]>[] s4 = swings(h4, 2, 40);
            for (double[] s : s4[0]) addLevel(levels, s[0], tol).h4 = true;
            for (double[] s : s4[1]) addLevel(levels, s[0], tol).h4 = true;
        }
        // high/low hari sebelumnya (hari UTC)
        long dayStart = (nowSec / 86400) * 86400;
        double pdh = -1e9, pdl = 1e9;
        for (Candle c : h1) if (c.t >= dayStart - 86400 && c.t < dayStart) { pdh = Math.max(pdh, c.h); pdl = Math.min(pdl, c.l); }
        if (pdh > 0) { Level L = addLevel(levels, pdh, tol); L.pdh = true; }
        if (pdl < 1e8) { Level L = addLevel(levels, pdl, tol); L.pdl = true; }
        // angka bulat: kelipatan 50 menandai level yang ada; kelipatan 100 juga dibuat sebagai level
        // sendiri (penting saat harga di area tertinggi/terendah baru dan tidak ada swing lama di atas/bawah)
        double base = Math.floor((r.price - 250) / 50) * 50;
        for (double rn = base; rn <= r.price + 250; rn += 50) {
            boolean hundred = Math.round(rn) % 100 == 0;
            boolean found = false;
            for (Level L : levels) if (Math.abs(L.price - rn) <= tol) {
                L.round = true; if (hundred) L.round100 = true; found = true;
            }
            if (!found && hundred) {
                Level n = new Level(rn); n.touches = 0; n.round = true; n.round100 = true; levels.add(n);
            }
        }
        Collections.sort(levels, (a, b) -> Double.compare(a.price, b.price));
        for (Level L : levels) {
            if (L.price < r.price && (r.support == null || L.price > r.support.price)) r.support = L;
            if (L.price > r.price && (r.resistance == null || L.price < r.resistance.price)) r.resistance = L;
        }
        if (r.stale) {
            r.note = "⏸ Data harga tidak update " + r.dataAgeMin + " menit (pasar tutup / akhir pekan). Tidak ada sinyal.";
            return r;
        }

        // ---- trigger M5
        double body = Math.abs(last.c - last.o), range = Math.max(0.01, last.h - last.l);
        double lowerWick = Math.min(last.o, last.c) - last.l, upperWick = last.h - Math.max(last.o, last.c);
        boolean pinBull = lowerWick >= Math.max(body, range * 0.15) * 1.2 && last.c > last.l + range * 0.55;
        boolean pinBear = upperWick >= Math.max(body, range * 0.15) * 1.2 && last.c < last.h - range * 0.55;
        boolean engBull = last.c > last.o && prev.c < prev.o && last.c >= prev.o && last.o <= prev.c;
        boolean engBear = last.c < last.o && prev.c > prev.o && last.c <= prev.o && last.o >= prev.c;
        boolean stUp = st[0] <= st[1] && st[2] > st[3] && Math.min(st[0], st[1]) < 30;
        boolean stDn = st[0] >= st[1] && st[2] < st[3] && Math.max(st[0], st[1]) > 70;

        double zone = Math.max(2.5, atr * 0.2);
        double recentLow = Math.min(last.l, Math.min(prev.l, m5.get(m5.size() - 3).l));
        double recentHigh = Math.max(last.h, Math.max(prev.h, m5.get(m5.size() - 3).h));

        for (Level L : levels) {
            // BUY: harga menyentuh zona level lalu close kembali di atasnya
            if (recentLow <= L.price + zone && recentLow >= L.price - zone * 1.6 && last.c > L.price && last.c - L.price <= atr * 0.6
                    && (pinBull || engBull || stUp)) {
                Signal s = buildTight(true, "PANTUL", last.c, Math.min(L.price, recentLow), atr5, levels);
                s.reasons.add(String.format(Locale.US, "Retest level %.1f (kekuatan %d)", L.price, L.strength()));
                score(s, r, true, L, pinBull || engBull, stUp, pinBull ? "pinbar" : engBull ? "engulfing" : null);
                add(r, s);
            }
            // SELL: harga menyentuh zona level lalu close kembali di bawahnya
            if (recentHigh >= L.price - zone && recentHigh <= L.price + zone * 1.6 && last.c < L.price && L.price - last.c <= atr * 0.6
                    && (pinBear || engBear || stDn)) {
                Signal s = buildTight(false, "PANTUL", last.c, Math.max(L.price, recentHigh), atr5, levels);
                s.reasons.add(String.format(Locale.US, "Retest level %.1f (kekuatan %d)", L.price, L.strength()));
                score(s, r, false, L, pinBear || engBear, stDn, pinBear ? "pinbar" : engBear ? "engulfing" : null);
                add(r, s);
            }
        }
        // ===== MOMENTUM: candle 5m impuls kuat menembus level kunci (tidak melawan struktur H1) =====
        boolean impulse = body >= Math.max(3, atr5 * 1.3);
        if (impulse && r.volRatio <= 3.5) {
            boolean bullClose = last.c > last.o && last.c >= last.h - range * 0.25;
            boolean bearClose = last.c < last.o && last.c <= last.l + range * 0.25;
            for (Level L : levels) {
                if (L.strength() < 2) continue;
                if (bullClose && r.trendH1 >= 0 && prev.c <= L.price && last.c > L.price + 1 && last.c - L.price <= atr * 1.2) {
                    Signal s = buildTight(true, "MOMENTUM", last.c, L.price, atr5, levels);
                    s.reasons.add(String.format(Locale.US, "Momentum naik: candle 5m impuls menembus %.1f (kekuatan %d)", L.price, L.strength()));
                    s.reasons.add(String.format(Locale.US, "Jangan mengejar — lebih aman tunggu pullback ke %.1f", L.price));
                    score(s, r, true, L, true, false, "impuls kuat");
                    add(r, s);
                }
                if (bearClose && r.trendH1 <= 0 && prev.c >= L.price && last.c < L.price - 1 && L.price - last.c <= atr * 1.2) {
                    Signal s = buildTight(false, "MOMENTUM", last.c, L.price, atr5, levels);
                    s.reasons.add(String.format(Locale.US, "Momentum turun: candle 5m impuls menembus %.1f (kekuatan %d)", L.price, L.strength()));
                    s.reasons.add(String.format(Locale.US, "Jangan mengejar — lebih aman tunggu pullback ke %.1f", L.price));
                    score(s, r, false, L, true, false, "impuls kuat");
                    add(r, s);
                }
            }
        }
        // satu sinyal terbaik per arah
        Signal bb = null, bs = null;
        for (Signal g : r.signals) {
            if ("BUY".equals(g.side)) { if (bb == null || g.score > bb.score) bb = g; }
            else if (bs == null || g.score > bs.score) bs = g;
        }
        r.signals.clear();
        if (bb != null) r.signals.add(bb);
        if (bs != null) r.signals.add(bs);

        // SIAP-SIAP: harga mendekati level kuat searah struktur
        if (r.signals.isEmpty()) {
            if (r.trendH1 >= 0 && r.support != null && r.support.strength() >= 3 && r.price - r.support.price <= atr * 0.6 && r.price - r.support.price > zone) {
                Signal s = buildTight(true, "SIAP", r.support.price, r.support.price, atr5, levels);
                s.reasons.add("Struktur H1 " + Result.trendName(r.trendH1) + ", harga mendekati support kuat");
                s.reasons.add("Tunggu candle 5m pantul (pinbar/engulfing) di level");
                if (r.newsNear) s.reasons.add("📰 " + r.newsNote);
                r.signals.add(s);
            } else if (r.trendH1 <= 0 && r.resistance != null && r.resistance.strength() >= 3 && r.resistance.price - r.price <= atr * 0.6 && r.resistance.price - r.price > zone) {
                Signal s = buildTight(false, "SIAP", r.resistance.price, r.resistance.price, atr5, levels);
                s.reasons.add("Struktur H1 " + Result.trendName(r.trendH1) + ", harga mendekati resisten kuat");
                s.reasons.add("Tunggu candle 5m ditolak (pinbar/engulfing) di level");
                if (r.newsNear) s.reasons.add("📰 " + r.newsNote);
                r.signals.add(s);
            }
        }
        for (Signal g : r.signals) {
            g.nearSup = r.support != null ? r.support.price : Double.NaN;
            g.nearRes = r.resistance != null ? r.resistance.price : Double.NaN;
        }
        return r;
    }

    /**
     * SL ketat: tepat di balik ekstrem trigger/level + buffer kecil berbasis ATR M5 (risiko dibatasi
     * antara 1x dan 3x ATR M5). TP1 selalu R:R 1:2, TP2 R:R 1:3.
     */
    static Signal buildTight(boolean buy, String kind, double entry, double anchor, double atr5, List<Level> levels) {
        double buf = Math.max(1.5, atr5 * 0.6), minRisk = Math.max(2.5, atr5), maxRisk = Math.max(4, atr5 * 3);
        double risk = Math.abs(entry - (buy ? anchor - buf : anchor + buf));
        risk = Math.max(minRisk, Math.min(maxRisk, risk));
        double sl = buy ? entry - risk : entry + risk;
        double tp1 = buy ? entry + risk * 2 : entry - risk * 2;
        double tp2 = buy ? entry + risk * 3 : entry - risk * 3;
        Signal s = build(buy ? "BUY" : "SELL", kind, entry, sl, tp1, tp2);
        // level kuat yang berdiri di antara entry dan TP1
        Level block = null;
        for (Level L : levels) {
            if (L.strength() < 3) continue;
            boolean between = buy ? (L.price > entry + 0.5 && L.price < tp1 - 0.5) : (L.price < entry - 0.5 && L.price > tp1 + 0.5);
            if (between && (block == null || Math.abs(L.price - entry) < Math.abs(block.price - entry))) block = L;
        }
        if (block != null) {
            s.blocked = true;
            s.reasons.add(String.format(Locale.US, "⚠ Level kuat %.1f ada sebelum TP1 — pertimbangkan amankan sebagian profit di sana", block.price));
        }
        return s;
    }

    static Level addLevel(List<Level> lv, double p, double tol) {
        for (Level L : lv) if (Math.abs(L.price - p) <= tol) {
            if (L.touches == 0) { L.price = p; L.touches = 1; } // level angka bulat buatan kini teruji harga nyata
            else { L.price = (L.price * L.touches + p) / (L.touches + 1); L.touches++; }
            return L;
        }
        Level n = new Level(p);
        lv.add(n);
        return n;
    }

    static Level nextAbove(List<Level> lv, double from, int minStrength) {
        Level best = null;
        for (Level L : lv) if (L.price > from && L.strength() >= minStrength && (best == null || L.price < best.price)) best = L;
        return best;
    }

    static Level nextBelow(List<Level> lv, double from, int minStrength) {
        Level best = null;
        for (Level L : lv) if (L.price < from && L.strength() >= minStrength && (best == null || L.price > best.price)) best = L;
        return best;
    }

    static double nextAboveOr(List<Level> lv, Level tp, double entry, double sl) {
        Level n = nextAbove(lv, tp.price + 2, 1);
        return n != null ? n.price - 1 : tp.price + (entry - sl);
    }

    static double nextBelowOr(List<Level> lv, Level tp, double entry, double sl) {
        Level n = nextBelow(lv, tp.price - 2, 1);
        return n != null ? n.price + 1 : tp.price - (sl - entry);
    }

    static Signal build(String side, String kind, double e, double sl, double tp1, double tp2) {
        Signal s = new Signal();
        s.side = side; s.kind = kind;
        s.entry = r1(e); s.sl = r1(sl); s.tp1 = r1(tp1); s.tp2 = r1(tp2);
        double risk = Math.abs(e - sl), rew = Math.abs(tp1 - e);
        s.rr = risk == 0 ? 0 : Math.round(rew / risk * 10) / 10.0;
        return s;
    }

    static double r1(double v) { return Math.round(v * 10) / 10.0; }

    static void score(Signal s, Result r, boolean buy, Level L, boolean candle, boolean stochX, String candleName) {
        int dir = buy ? 1 : -1;
        // Struktur & tren 30
        int st = 0;
        if (r.trendH1 == dir) { st += 12; s.reasons.add("Searah struktur H1 " + Result.trendName(r.trendH1)); }
        else if (r.trendH1 == 0) { st += 5; s.reasons.add("Struktur H1 sideways (entry di ujung range)"); }
        else s.reasons.add("⚠ Melawan struktur H1 " + Result.trendName(r.trendH1));
        if (r.trendH4 == dir) { st += 8; s.reasons.add("Searah struktur H4"); }
        else if (r.trendH4 == 0) st += 3;
        if (r.trendEma == dir) { st += 10; s.reasons.add("Searah EMA 20/50 H1"); }
        else if (r.trendEma == 0) st += 4;
        else s.reasons.add("⚠ Melawan EMA 20/50 H1");
        s.sStructure = st;
        // Level 20
        int k = L.strength();
        s.sLevel = k >= 4 ? 20 : k == 3 ? 15 : k == 2 ? 10 : 4;
        if (L.pdh || L.pdl) s.reasons.add(L.pdh ? "Level = high hari sebelumnya" : "Level = low hari sebelumnya");
        if (L.h4) s.reasons.add("Level juga swing H4");
        if (L.round100) s.reasons.add("Level angka bulat (kelipatan 100)");
        else if (L.round) s.reasons.add("Level dekat angka bulat");
        // Trigger 20
        int tg = 0;
        if (candle) { tg += 12; s.reasons.add("Candle 5m " + candleName + " di level"); }
        if (stochX) { tg += 8; s.reasons.add(buy ? "Stoch 5m menyilang naik dari bawah 30" : "Stoch 5m menyilang turun dari atas 70"); }
        s.sTrigger = tg;
        // Kondisi pasar 10
        int mk = r.activeSession ? 6 : 2;
        if (!r.activeSession) s.reasons.add("Sesi sepi (di luar London/New York) — gerakan kurang bisa diandalkan");
        if (r.volRatio > 2.0) { s.reasons.add(String.format(Locale.US, "⚠ Volatilitas M5 melonjak %.1fx normal", r.volRatio)); }
        else if (r.volRatio < 0.6) { mk += 1; s.reasons.add("Pasar sangat sepi (volatilitas rendah)"); }
        else mk += 4;
        s.sMarket = mk;
        // Risiko 10
        s.sRisk = s.blocked ? 5 : 10; // R:R tetap 1:2; berkurang bila ada level kuat sebelum TP1
        // Berita 10
        s.sNews = r.newsPoints;
        if (r.newsNear) s.reasons.add("📰 " + r.newsNote);

        int total = s.technical() + s.sNews;
        // melawan struktur H1: dibatasi di bawah batas notifikasi bawaan
        if (r.trendH1 == -dir && total > 60) total = 60;
        s.score = total;
    }

    static void add(Result r, Signal s) {
        if (s.rr < 1.5) return; // tidak ada entry di tengah range / R:R jelek
        if ("BUY".equals(s.side) && !(s.sl < s.entry && s.tp1 > s.entry)) return;
        if ("SELL".equals(s.side) && !(s.sl > s.entry && s.tp1 < s.entry)) return;
        r.signals.add(s);
    }
}
