package com.salman.goldbot;
import java.util.Locale;

/** EMA + ADX strategy maths, shared by the live engine (BotService) and the backtest. */
public class Strat {
    static final int NF = 9;
    static final String[] SHORT = {
        "Trend (EMA50 vs EMA200)", "ADX above minimum", "ADX is rising", "DI side (buyers / sellers)",
        "Price crosses EMA20", "Candle colour", "Inside session hours", "ATR above minimum", "New candle only"
    };

    static class Ind {
        int n;
        double[] o, h, l, c, E20, E50, E200, pdi, mdi, ax, atr;
    }

    static class Res {
        boolean[] ok = new boolean[NF];
        String[] nm = new String[NF];
        String[] dt = new String[NF];
        boolean buy, bull, bear, fire;
        double sl, tp, entry, atr;
    }

    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    static double[] ema(double[] v, int p) {
        double[] r = new double[v.length];
        double k = 2.0 / (p + 1);
        r[0] = v[0];
        for (int i = 1; i < v.length; i++) r[i] = v[i] * k + r[i - 1] * (1 - k);
        return r;
    }

    /** all indicators for every candle (they only look backwards, so one pass serves the whole series) */
    static Ind calc(double[] o, double[] h, double[] l, double[] c) {
        int n = c.length;
        Ind x = new Ind();
        x.n = n; x.o = o; x.h = h; x.l = l; x.c = c;
        x.E20 = ema(c, 20); x.E50 = ema(c, 50); x.E200 = ema(c, 200);
        double[] tr = new double[n], pd = new double[n], md = new double[n];
        for (int i = 1; i < n; i++) {
            tr[i] = Math.max(h[i] - l[i], Math.max(Math.abs(h[i] - c[i - 1]), Math.abs(l[i] - c[i - 1])));
            double u = h[i] - h[i - 1], d = l[i - 1] - l[i];
            pd[i] = (u > d && u > 0) ? u : 0;
            md[i] = (d > u && d > 0) ? d : 0;
        }
        x.pdi = new double[n]; x.mdi = new double[n]; x.ax = new double[n]; x.atr = new double[n];
        if (n < 40) return x;
        double st = 0, sP = 0, sM = 0;
        for (int i = 1; i <= 14; i++) { st += tr[i]; sP += pd[i]; sM += md[i]; }
        double[] dx = new double[n];
        for (int i = 14; i < n; i++) {
            if (i > 14) { st = st - st / 14 + tr[i]; sP = sP - sP / 14 + pd[i]; sM = sM - sM / 14 + md[i]; }
            x.pdi[i] = 100 * sP / st;
            x.mdi[i] = 100 * sM / st;
            double s = x.pdi[i] + x.mdi[i];
            dx[i] = s == 0 ? 0 : 100 * Math.abs(x.pdi[i] - x.mdi[i]) / s;
            x.atr[i] = st / 14;
        }
        double sd = 0;
        for (int i = 14; i < 28; i++) sd += dx[i];
        x.ax[27] = sd / 14;
        for (int i = 28; i < n; i++) x.ax[i] = (x.ax[i - 1] * 13 + dx[i]) / 14;
        return x;
    }

    /**
     * Check all flags on candle L.
     * en[i] false = that flag is switched off: it shows as is, but it is not needed.
     * If the trend flag is off the direction comes from +DI / -DI instead of the EMAs.
     */
    static Res eval(Ind x, int L, boolean[] en, double adxMin, double atrMin, int sh, int eh, int hr, boolean newCandle) {
        Res r = new Res();
        double[] c = x.c, o = x.o;
        r.bull = x.E50[L] > x.E200[L];
        r.bear = x.E50[L] < x.E200[L];
        r.buy = en[0] ? !r.bear : (x.pdi[L] >= x.mdi[L]);
        boolean isBuy = r.buy;
        boolean[] ok = r.ok;
        String[] nm = r.nm, dt = r.dt;
        ok[0] = isBuy ? r.bull : r.bear;
        nm[0] = isBuy ? "Trend is up (EMA50 above EMA200)" : "Trend is down (EMA50 below EMA200)";
        dt[0] = "EMA50 " + f(x.E50[L]) + "  EMA200 " + f(x.E200[L]);
        ok[1] = x.ax[L] > adxMin;
        nm[1] = "ADX above " + f(adxMin);
        dt[1] = "ADX now " + f(x.ax[L]);
        ok[2] = x.ax[L] > x.ax[L - 2];
        nm[2] = "ADX is rising";
        dt[2] = "now " + f(x.ax[L]) + ", two candles ago " + f(x.ax[L - 2]);
        ok[3] = isBuy ? x.pdi[L] > x.mdi[L] : x.mdi[L] > x.pdi[L];
        nm[3] = isBuy ? "Buyers stronger (+DI above -DI)" : "Sellers stronger (-DI above +DI)";
        dt[3] = "+DI " + f(x.pdi[L]) + "  -DI " + f(x.mdi[L]);
        ok[4] = isBuy ? (c[L - 1] <= x.E20[L - 1] && c[L] > x.E20[L]) : (c[L - 1] >= x.E20[L - 1] && c[L] < x.E20[L]);
        nm[4] = isBuy ? "Price crossed up through EMA20" : "Price crossed down through EMA20";
        dt[4] = "close " + f(c[L]) + "  EMA20 " + f(x.E20[L]);
        ok[5] = isBuy ? c[L] > o[L] : c[L] < o[L];
        nm[5] = isBuy ? "Candle is green" : "Candle is red";
        dt[5] = "open " + f(o[L]) + "  close " + f(c[L]);
        ok[6] = hr >= sh && hr < eh;
        nm[6] = "Inside session " + sh + " to " + eh + " UTC";
        dt[6] = "hour now " + hr + " UTC";
        ok[7] = x.atr[L] > atrMin;
        nm[7] = "ATR above " + f(atrMin);
        dt[7] = "ATR now " + f(x.atr[L]);
        ok[8] = newCandle;
        nm[8] = "Not traded on this candle yet";
        dt[8] = newCandle ? "new candle" : "already used";
        boolean all = true;
        for (int i = 0; i < NF; i++) if (en[i] && !ok[i]) all = false;
        r.fire = all && (!en[0] || r.bull || r.bear);
        r.entry = c[L];
        r.atr = x.atr[L];
        double lo = Math.min(x.l[L], Math.min(x.l[L - 1], x.l[L - 2]));
        double hi = Math.max(x.h[L], Math.max(x.h[L - 1], x.h[L - 2]));
        r.sl = isBuy ? lo - 0.5 * r.atr : hi + 0.5 * r.atr;
        r.tp = c[L] + 2 * (c[L] - r.sl);
        return r;
    }

    /** "111111111" style text kept in settings; anything missing counts as on */
    static boolean[] parseOn(String s) {
        boolean[] e = new boolean[NF];
        for (int i = 0; i < NF; i++) e[i] = !(s != null && i < s.length() && s.charAt(i) == '0');
        return e;
    }

    static String key(String base, int tf) { return tf == 900 ? base : base + "_" + tf; }

    /** guess: ATR size shrinks on faster charts, so the default minimum is scaled from the 15 minute value */
    static String defAtr(int tf) {
        double v = 1.0 * Math.sqrt(tf / 900.0);
        return String.format(Locale.US, "%.2f", v);
    }

    static String tfName(int tf) {
        return tf == 60 ? "M1" : tf == 300 ? "M5" : tf == 900 ? "M15" : tf == 1800 ? "M30" : tf == 3600 ? "H1" : (tf / 60) + "m";
    }
}
