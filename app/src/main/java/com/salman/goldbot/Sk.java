package com.salman.goldbot;
import android.content.SharedPreferences;
import java.util.Locale;

/**
 * SK strategy: London open range sweep on gold.
 * Asian range = high/low of the candles that opened between the Asian start and end hour (UTC).
 * In the trade window, price pokes past one side of that range and then a candle closes back inside:
 * trade back into the range (sweep above = SELL, sweep below = BUY). Stop beyond the sweep, target 1:2,
 * one trade per day.
 */
public class Sk {
    static final int NF = 5;

    static class Res {
        boolean[] ok = new boolean[NF];
        String[] nm = new String[NF];
        String[] dt = new String[NF];
        boolean buy, fire, haveRange;
        double entry, sl, tp, atr, ah, al;
        String info = "";
    }

    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    static int tf(SharedPreferences sp) { return sp.getInt("sk_tf", 300); }

    static double num(SharedPreferences sp, String k, double d) {
        try { return Double.parseDouble(sp.getString(k, "").trim()); } catch (Exception e) { return d; }
    }

    static int hour(SharedPreferences sp, String k, int d) {
        int v = (int) num(sp, k, d);
        return Math.max(0, Math.min(24, v));
    }

    /** en[i] false = flag switched off, not needed. Needs x.atr, so L must be at least 20. */
    static Res eval(Strat.Ind x, long[] ep, int L, boolean[] en, int tf, int as, int ae, int sh, int eh, double buf, boolean tradedToday) {
        Res r = new Res();
        double[] c = x.c, h = x.h, l = x.l;
        long dayStart = (ep[L] / 86400L) * 86400L;
        long a0 = dayStart + as * 3600L, a1 = dayStart + ae * 3600L;
        long w0 = dayStart + sh * 3600L, w1 = dayStart + eh * 3600L;
        double ah = -1e18, al = 1e18, swH = -1e18, swL = 1e18;
        int cnt = 0;
        for (int k = L; k >= 0 && ep[k] >= dayStart; k--) {
            if (ep[k] >= a0 && ep[k] < a1) { cnt++; if (h[k] > ah) ah = h[k]; if (l[k] < al) al = l[k]; }
            if (ep[k] + tf >= w0) { if (h[k] > swH) swH = h[k]; if (l[k] < swL) swL = l[k]; }
        }
        int minCnt = (int) Math.floor(0.6 * (ae - as) * 3600.0 / tf);
        boolean have = cnt > 0 && ah > al;
        r.haveRange = have;
        r.ah = ah; r.al = al;
        double mid = have ? (ah + al) / 2 : c[L];
        boolean sweptUp = have && swH > ah, sweptDn = have && swL < al;
        boolean inside = have && c[L] < ah && c[L] > al;
        boolean freshUp = h[L] > ah || c[L - 1] > ah;
        boolean freshDn = l[L] < al || c[L - 1] < al;
        boolean sellSig = sweptUp && inside && freshUp;
        boolean buySig = sweptDn && inside && freshDn;
        boolean sell;
        if (sellSig && buySig) sell = c[L] >= mid;
        else if (sellSig) sell = true;
        else if (buySig) sell = false;
        else if (sweptUp && !sweptDn) sell = true;
        else if (sweptDn && !sweptUp) sell = false;
        else sell = c[L] >= mid;
        r.buy = !sell;
        long cs = ep[L] + tf;
        r.ok[0] = cs >= w0 && cs < w1;
        r.nm[0] = "Inside the trade window " + sh + " to " + eh + " UTC";
        r.dt[0] = "candle closes at hour " + ((cs - dayStart) / 3600L) + " UTC";
        r.ok[1] = have && cnt >= minCnt;
        r.nm[1] = "Asian range found (" + as + " to " + ae + " UTC)";
        r.dt[1] = have ? ("low " + f(al) + "  high " + f(ah) + "  (" + cnt + " candles)") : "no candles in the range yet";
        r.ok[2] = sell ? sweptUp : sweptDn;
        r.nm[2] = sell ? "Price swept above the range" : "Price swept below the range";
        r.dt[2] = have ? (sell ? ("highest high " + f(swH) + " vs range top " + f(ah)) : ("lowest low " + f(swL) + " vs range bottom " + f(al))) : "";
        r.ok[3] = inside && (sell ? freshUp : freshDn);
        r.nm[3] = sell ? "Candle closed back inside (from above)" : "Candle closed back inside (from below)";
        r.dt[3] = "close " + f(c[L]);
        r.ok[4] = !tradedToday;
        r.nm[4] = "No trade taken today yet";
        r.dt[4] = tradedToday ? "already traded today" : "first trade of the day";
        boolean all = have;
        for (int i = 0; i < NF; i++) if (en[i] && !r.ok[i]) all = false;
        r.fire = all;
        r.entry = c[L];
        r.atr = x.atr[L];
        double hi = Math.max(h[L], Math.max(h[L - 1], h[L - 2]));
        double lo = Math.min(l[L], Math.min(l[L - 1], l[L - 2]));
        if (swH > -1e17) hi = Math.max(hi, swH);
        if (swL < 1e17) lo = Math.min(lo, swL);
        r.sl = sell ? hi + buf * r.atr : lo - buf * r.atr;
        r.tp = c[L] + 2 * (c[L] - r.sl);
        r.info = "Gold " + f(c[L]) + "  |  " + (have ? ("Asian range " + f(al) + " - " + f(ah)) : "no Asian range yet");
        return r;
    }
}
