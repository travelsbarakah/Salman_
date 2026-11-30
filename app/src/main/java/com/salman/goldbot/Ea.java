package com.salman.goldbot;
import android.content.SharedPreferences;
import java.util.Locale;

/**
 * The three MT5 EAs ported to the phone (update 8), named like the EA files:
 *  sb = Strict_1_Min_BTC   (Bollinger reference candle, trailing stop, 3 same colour candles in profit)
 *  sn = Sniper             (SwingOffsetEA: swing offset trigger, trailing stop, two candle exits)
 *  bb = BB_BuySell_EA_v2   (Bollinger reclaim, stop on a candle CLOSE, 3 same colour candles in profit)
 * Every strategy has 3 flags; only the last one (ADX above minimum) has an on/off switch.
 * The same functions run the live engine (BotService) and the backtest (Backtest).
 */
public class Ea {
    static final String SB = "sb", SN = "sn", BB = "bb";
    static final String GOLD = "frxXAUUSD", BTC = "cryBTCUSD";
    static final int NF = 3, ADX = 2, WARM = 60;
    static final double PT = 0.01;          // GUESS: one MT5 point = 0.01 price units on gold and Bitcoin
    static final double CAP = 0.95;         // GUESS: Deriv may refuse a stop equal to the whole stake, so the safety stop is capped just under it
    static final int BBLEN = 20;
    static final double BBDEV = 1.5;

    static boolean isNew(String id) { return SB.equals(id) || SN.equals(id) || BB.equals(id); }

    static String name(String id) {
        return SB.equals(id) ? "Strict_1_Min_BTC" : SN.equals(id) ? "Sniper" : "BB_BuySell_EA_v2";
    }

    static String sym(SharedPreferences sp, String id) {
        if (!isNew(id)) return GOLD;
        String d = SB.equals(id) ? BTC : GOLD;
        String s = sp.getString(id + "_sym", d);
        return (s.equals(GOLD) || s.equals(BTC)) ? s : d;
    }

    static String symName(String sym) { return BTC.equals(sym) ? "BTC" : "Gold"; }

    static int tf(SharedPreferences sp, String id) {
        int g = sp.getInt(id + "_tf", 60);
        return (g == 60 || g == 300 || g == 900) ? g : 60;
    }

    static double num(SharedPreferences sp, String k, double d) {
        try { return Double.parseDouble(sp.getString(k, "").trim()); } catch (Exception e) { return d; }
    }

    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    /** settings: adx = ADX minimum, max = trades at once, p3 and p4 are explained per strategy in the page labels */
    static class P {
        double adx, p3, p4;
        int max;
    }

    static P params(SharedPreferences sp, String id) {
        P p = new P();
        p.adx = num(sp, id + "_adx", 20);
        p.max = (int) Math.max(1, Math.min(20, num(sp, id + "_max", SN.equals(id) ? 1 : 3)));
        if (SB.equals(id)) { p.p3 = num(sp, id + "_p3", 50); p.p4 = num(sp, id + "_p4", 1000); }
        else if (SN.equals(id)) { p.p3 = Math.max(1, num(sp, id + "_p3", 5)); p.p4 = Math.max(0.1, num(sp, id + "_p4", 2.8)); }
        else { p.p3 = Math.max(1, num(sp, id + "_p3", 3)); p.p4 = 0; }
        return p;
    }

    /** Candles plus the indicators the EAs use. */
    static class Ctx {
        Strat.Ind x;
        double[] bas, up, lo;
    }

    static Ctx ctx(Strat.Ind x) {
        Ctx k = new Ctx();
        k.x = x;
        int n = x.n;
        k.bas = new double[n]; k.up = new double[n]; k.lo = new double[n];
        for (int i = BBLEN - 1; i < n; i++) {
            double s = 0, q = 0;
            for (int a = i - BBLEN + 1; a <= i; a++) s += x.c[a];
            double m = s / BBLEN;
            for (int a = i - BBLEN + 1; a <= i; a++) q += (x.c[a] - m) * (x.c[a] - m);
            double sd = Math.sqrt(q / BBLEN);
            k.bas[i] = m; k.up[i] = m + BBDEV * sd; k.lo[i] = m - BBDEV * sd;
        }
        return k;
    }

    /** signal memory (armed set-ups, swings), rebuilt by replaying candles */
    static class St {
        boolean bArm, sArm, sellF, buyF;
        double bH, sL, swH, swL;
        int bBar = -1, sBar = -1;
    }

    static class Res {
        boolean[] ok = new boolean[NF];
        String[] nm = new String[NF];
        String[] dt = new String[NF];
        boolean buy, fire;
        double entry, sl;
        String info = "";
    }

    /** Look at closed candle i. Moves the memory on. en[ADX] false = ADX flag switched off. */
    static Res step(String id, Ctx k, int i, St st, P p, boolean[] en) {
        Res r = new Res();
        Strat.Ind x = k.x;
        double[] o = x.o, h = x.h, l = x.l, c = x.c;
        r.entry = c[i];
        boolean adxOk = x.ax[i] > p.adx;
        r.ok[ADX] = adxOk;
        r.nm[ADX] = "ADX above " + f(p.adx);
        r.dt[ADX] = "ADX now " + f(x.ax[i]);
        boolean a, b;
        if (BB.equals(id)) {
            double lo1 = k.lo[i], lo2 = k.lo[i - 1], up1 = k.up[i], up2 = k.up[i - 1];
            boolean rb1 = o[i] < lo1 && c[i] < lo1 && l[i] < lo1 && h[i] < lo1;
            boolean rb2 = o[i - 1] < lo2 && c[i - 1] < lo2 && l[i - 1] < lo2 && h[i - 1] < lo2;
            boolean rs1 = o[i] > up1 && c[i] > up1 && l[i] > up1 && h[i] > up1;
            boolean rs2 = o[i - 1] > up2 && c[i - 1] > up2 && l[i - 1] > up2 && h[i - 1] > up2;
            boolean buySig = (rb1 || rb2) && c[i] > lo1 && c[i - 1] <= lo2;
            boolean sellSig = (rs1 || rs2) && c[i] < up1 && c[i - 1] >= up2;
            r.buy = buySig ? true : sellSig ? false : c[i] < k.bas[i];
            a = r.buy ? (rb1 || rb2) : (rs1 || rs2);
            b = r.buy ? (c[i] > lo1 && c[i - 1] <= lo2) : (c[i] < up1 && c[i - 1] >= up2);
            r.nm[0] = r.buy ? "A candle was fully below the lower band" : "A candle was fully above the upper band";
            r.dt[0] = "lower " + f(lo1) + "  upper " + f(up1);
            r.nm[1] = r.buy ? "Last candle closed back above the lower band" : "Last candle closed back below the upper band";
            r.dt[1] = "close " + f(c[i]) + " (before: " + f(c[i - 1]) + ")";
            r.sl = r.buy ? l[i] : h[i];
        } else if (SB.equals(id)) {
            int maxArm = (int) p.p3;
            boolean below = o[i] < k.lo[i] && h[i] < k.lo[i] && l[i] < k.lo[i] && c[i] < k.lo[i];
            boolean above = o[i] > k.up[i] && h[i] > k.up[i] && l[i] > k.up[i] && c[i] > k.up[i];
            if (below) { st.bArm = true; st.bH = h[i]; st.bBar = i; }
            else if (st.bArm && maxArm > 0 && i - st.bBar > maxArm) st.bArm = false;
            if (above) { st.sArm = true; st.sL = l[i]; st.sBar = i; }
            else if (st.sArm && maxArm > 0 && i - st.sBar > maxArm) st.sArm = false;
            boolean bSig = st.bArm && c[i] > st.bH, sSig = st.sArm && c[i] < st.sL;
            r.buy = bSig ? true : sSig ? false : (st.bArm && !st.sArm) ? true : (st.sArm && !st.bArm) ? false : c[i] < k.bas[i];
            a = r.buy ? st.bArm : st.sArm;
            b = r.buy ? bSig : sSig;
            r.nm[0] = r.buy ? "Set-up armed (a candle was fully below the lower band)" : "Set-up armed (a candle was fully above the upper band)";
            r.dt[0] = a ? ("reference " + (r.buy ? "high " + f(st.bH) : "low " + f(st.sL))) : "not armed";
            r.nm[1] = r.buy ? "Candle closed above the reference high" : "Candle closed below the reference low";
            r.dt[1] = "close " + f(c[i]);
            double d = p.p4 * PT;
            r.sl = r.buy ? c[i] - d : c[i] + d;
        } else {
            boolean known = st.swH > 0 && st.swL > 0 && st.swH > st.swL;
            double leg = known ? st.swH - st.swL : 0, off = leg / p.p4;
            double sT = st.swH + off, bT = st.swL - off;
            boolean sTouch = known && !st.sellF && h[i] >= sT, bTouch = known && !st.buyF && l[i] <= bT;
            r.buy = sTouch ? false : bTouch ? true : c[i] < (st.swH + st.swL) / 2;
            a = known;
            b = r.buy ? bTouch : sTouch;
            r.nm[0] = "Swing high and swing low known";
            r.dt[0] = known ? ("high " + f(st.swH) + "  low " + f(st.swL)) : "no swings yet";
            r.nm[1] = r.buy ? "Price touched the buy trigger (below the swing low)" : "Price touched the sell trigger (above the swing high)";
            r.dt[1] = known ? ("trigger " + f(r.buy ? bT : sT) + "  candle " + f(r.buy ? l[i] : h[i])) : "";
            r.sl = sniperSl(k, i, r.buy, true);
        }
        r.ok[0] = a;
        r.ok[1] = b;
        r.fire = i >= WARM && a && b && (!en[ADX] || adxOk);
        if (r.fire) {
            if (SB.equals(id)) { if (r.buy) st.bArm = false; else st.sArm = false; }
            if (SN.equals(id)) { if (r.buy) st.buyF = true; else st.sellF = true; }
        }
        // Sniper: the swing is confirmed when the candle closes, after any touch during that candle
        if (SN.equals(id)) swings(k, i, (int) p.p3, st);
        return r;
    }

    /** Sniper: pivot swing found on closed candle i (pivot is R candles back). A new swing re-arms both triggers. */
    static void swings(Ctx k, int i, int R, St st) {
        int pi = i - R;
        if (pi - R < 0) return;
        double[] h = k.x.h, l = k.x.l;
        boolean isH = true;
        for (int a = i - R + 1; a <= i && isH; a++) if (h[a] >= h[pi]) isH = false;
        if (isH) for (int a = pi - 1; a >= pi - R; a--) if (h[a] >= h[pi]) { isH = false; break; }
        if (isH) { st.swH = h[pi]; st.sellF = false; st.buyF = false; }
        boolean isL = true;
        for (int a = i - R + 1; a <= i && isL; a++) if (l[a] <= l[pi]) isL = false;
        if (isL) for (int a = pi - 1; a >= pi - R; a--) if (l[a] <= l[pi]) { isL = false; break; }
        if (isL) { st.swL = l[pi]; st.sellF = false; st.buyF = false; }
    }

    /** Sniper stop: previous candle low or high, at least 4000 points away, plus 6000 points more on entry. Trailing uses 3 candles and no extra. */
    static double sniperSl(Ctx k, int i, boolean buy, boolean initial) {
        double[] h = k.x.h, l = k.x.l;
        double ref = k.x.c[i], minD = 4000 * PT, buf = initial ? 6000 * PT : 0;
        double lvl;
        if (initial) lvl = buy ? l[i - 1] : h[i - 1];
        else {
            lvl = buy ? l[i] : h[i];
            for (int a = i - 1; a >= i - 2; a--) lvl = buy ? Math.min(lvl, l[a]) : Math.max(lvl, h[a]);
        }
        double dist = buy ? ref - lvl : lvl - ref;
        double sl = dist < minD ? (buy ? ref - minD : ref + minD) : lvl;
        return buy ? sl - buf : sl + buf;
    }

    // ------------------------------------------------------------ open trades

    static class Tr {
        boolean buy;
        double entry, sl;
        int cnt, streak;
    }

    static double plAt(Tr t, double price, double stake, double mult) {
        return (t.buy ? 1 : -1) * (price - t.entry) * stake * mult / t.entry;
    }

    /**
     * A candle j has just closed and the trade was open before it. Returns the exit price,
     * or NaN to keep the trade. Updates t (stop, counters).
     */
    static double manage(String id, Tr t, Ctx k, int j, P p, double stake, double mult) {
        double[] o = k.x.o, h = k.x.h, l = k.x.l, c = k.x.c;
        boolean matches = t.buy ? c[j] > o[j] : c[j] < o[j];
        double pl = plAt(t, c[j], stake, mult);
        if (BB.equals(id)) {
            if (t.buy ? c[j] < t.sl : c[j] > t.sl) return c[j];
            if (matches) {
                t.cnt++;
                if (t.cnt >= (int) p.p3) {
                    if (pl > 0) return c[j];
                    t.cnt = 0;
                }
            }
            return Double.NaN;
        }
        if (t.buy ? l[j] <= t.sl : h[j] >= t.sl) return t.sl;
        if (SB.equals(id)) {
            double d = p.p4 * PT, nearest = t.buy ? c[j] - d : c[j] + d;
            if (t.buy ? nearest > t.sl : nearest < t.sl) t.sl = nearest;
            if (pl < 0) t.streak = 0; else t.streak = matches ? t.streak + 1 : 0;
            if (t.streak >= 3) return c[j];
            return Double.NaN;
        }
        // Sniper
        if (pl < 0) t.cnt = 0; else if (matches) t.cnt++;
        boolean three = j >= 2;
        for (int a = j; a >= j - 2 && three; a--) if (t.buy ? c[a] <= o[a] : c[a] >= o[a]) three = false;
        if (t.cnt >= 3 || three) return c[j];
        double ns = sniperSl(k, j, t.buy, false);
        if (t.buy ? ns > t.sl : ns < t.sl) t.sl = ns;
        return Double.NaN;
    }

    /** between candle closes: has the price already gone through the stop? (the EA stops are real broker stops, except BB_BuySell_EA_v2) */
    static boolean tickSl(String id, Tr t, double price) {
        if (BB.equals(id)) return false;
        return t.buy ? price <= t.sl : price >= t.sl;
    }

    /** the stop the Deriv server holds (money amount). Capped just under the stake. BB_BuySell_EA_v2 closes on a candle close, so Deriv only gets the cap. */
    static double safeUsd(String id, double stake, double mult, double entry, double vsl) {
        double cap = Math.round(stake * CAP * 100.0) / 100.0;
        if (BB.equals(id)) return cap;
        double raw = Math.round(stake * mult * Math.abs(entry - vsl) / entry * 100.0) / 100.0;
        return Math.min(cap, raw);
    }
}
