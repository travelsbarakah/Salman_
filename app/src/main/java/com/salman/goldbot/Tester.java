package com.salman.goldbot;
import android.content.SharedPreferences;
import org.json.*;
import java.io.*;
import java.util.*;

/**
 * The Test page engine (update 11). Runs a list of tests one after another in one background thread.
 * A test = one strategy + one time frame + one exit option, on saved past candles (Backtest.java keeps them).
 * Every finished test is saved on the phone as a record: a small summary file (for the list) and a
 * detail file (settings used, every trade, results by day). Nothing is traded here.
 *
 * Exit options:
 *   own   = the strategy's own exit (EMA + ADX and SK: stop and 1:2 target; the three EA strategies: their EA rules)
 *   r12   = fixed stop loss and take profit 1:2
 *   trail = stop loss that trails behind the lowest low (buy) or highest high (sell) of the last 3 candles
 *   c3    = exit at the close after 3 same-colour candles in a row in the trade direction, while in profit
 * The start stop always comes from the strategy. Update 22: every trade pays the commission read from Deriv
 * (Cost.java) plus the user's extra cost, and a trade is closed at a loss equal to the stake (stop-out).
 * Still no spread or slippage.
 */
public class Tester {
    static final String OWN = "own", R12 = "r12", TRAIL = "trail", C3 = "c3", TC3 = "tc3";
    static final int R_SL = 1, R_TP = 2, R_TRAIL = 3, R_C3 = 4, R_EA = 5, R_SAFE = 6, R_EASTOP = 7, R_SO = 8;
    static final int MAX_JOBS = 120, MAX_TRADES_SAVED = 3000, MAX_RECORDS = 200;
    static final Object LOCK = new Object();

    static volatile boolean running = false;
    static volatile int total = 0, done = 0, failed = 0;
    static volatile String label = "", lastErr = "";
    static int seq = 0;

    static class Job { String sid, mode, sym = ""; int tf; Ovr ov; JSONObject spec; boolean custom; }

    static String symOf(SharedPreferences sp, Job j) { return j.sym.length() > 0 ? j.sym : Ea.sym(sp, j.sid); }

    /** candles of one market and time frame, with the indicators (shared by tests that use the same data) */
    static class Data {
        String sym;
        int tf, n;
        long[] ep;
        double[] o, h, l, c;
        Strat.Ind x;
        Ea.Ctx k;
    }

    static class Pos {
        Ea.Tr t = new Ea.Tr();
        double sl0, tp, safeP, slUsd;
        long openT;
    }

    // ------------------------------------------------------------ small helpers

    static double dd(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    static double r2(double v) { return Math.round(v * 100.0) / 100.0; }

    static String f2(double v) { return String.format(Locale.US, "%.2f", v); }

    static String fn(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }

    static boolean validSid(String s) { return "ea".equals(s) || "sk".equals(s) || Ea.isNew(s); }

    static String sname(String sid) { return Ea.isNew(sid) ? Ea.name(sid) : "sk".equals(sid) ? "SK" : "EMA + ADX Gold"; }

    static String modeName(String sid, String mode) {
        boolean old = !Ea.isEa(sid);
        if (OWN.equals(mode)) return old ? "1:2" : "EA's own exit";
        if (R12.equals(mode)) return "1:2";
        if (TRAIL.equals(mode)) return "Trailing SL";
        if (TC3.equals(mode)) return "Trail + 3 Candle";
        return "3 Candle";
    }

    static String reasonName(int r) {
        switch (r) {
            case R_SL: return "Stop loss";
            case R_TP: return "Take profit";
            case R_TRAIL: return "Trailing stop";
            case R_C3: return "3 candles in a row";
            case R_EA: return "EA exit rule";
            case R_SAFE: return "Safety stop (Deriv)";
            case R_EASTOP: return "EA stop";
            case R_SO: return "Stop-out (loss = stake)";
            default: return "";
        }
    }

    // ------------------------------------------------------------ progress (read by the page every second)

    static String state() {
        try {
            JSONObject o = new JSONObject();
            o.put("running", running);
            o.put("total", total);
            o.put("done", done);
            o.put("failed", failed);
            o.put("label", label);
            o.put("msg", running ? Backtest.progress : "");
            o.put("err", lastErr);
            return o.toString();
        } catch (Exception e) { return "{\"running\":false}"; }
    }

    static void cancel() { Backtest.cancel = true; }

    // ------------------------------------------------------------ start

    /** jobsJson: [{"s":"sb","tf":60,"mode":"trail"}, ...]. Returns "" when started, otherwise the reason. */
    static String start(final SharedPreferences sp, final File dir, String jobsJson, final int days, final boolean refresh) {
        final ArrayList<Job> jobs = new ArrayList<Job>();
        try {
            JSONArray a = new JSONArray(jobsJson);
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Job j = new Job();
                j.sid = o.getString("s");
                j.tf = o.getInt("tf");
                j.mode = o.getString("mode");
                if (!validSid(j.sid)) continue;
                j.sym = o.optString("a", "");
                if (!(Ea.GOLD.equals(j.sym) || Ea.BTC.equals(j.sym) || Ea.ETH.equals(j.sym))) j.sym = "";
                // update 13: test-only copies of the settings (the saved live settings are never touched)
                j.ov = new Ovr(sp);
                j.spec = new JSONObject();
                JSONArray bx = o.optJSONArray("b");
                if (bx != null && bx.length() >= 5) {
                    Cfg.save(j.ov.edit(), j.sid, j.tf, bx.optString(0), bx.optString(1), bx.optString(2), bx.optString(3), bx.optString(4));
                    j.spec.put("b", bx);
                    j.custom = true;
                }
                String ks = o.optString("k", ""), ms = o.optString("m", "");   // update 16: stake and multiplier of the bot being tested
                if (dd(ks, 0) > 0) { j.ov.edit().putString("stake", ks); j.spec.put("k", ks); }
                if (dd(ms, 0) > 0) { j.ov.edit().putString("mult", ms); j.spec.put("m", ms); }
                if (o.has("cc")) {   // update 18: candle filter changed on the Test card (test only)
                    boolean cv = o.optInt("cc", 0) == 1;
                    if (cv != sp.getBoolean(j.sid + "_cc", false)) { j.ov.edit().putBoolean(j.sid + "_cc", cv); j.spec.put("cc", cv ? 1 : 0); j.custom = true; }
                }
                if (o.has("rev")) {   // update 17: Reverse Logic changed on the Test card (test only)
                    boolean rv = o.optInt("rev", 0) == 1;
                    if (rv != sp.getBoolean(j.sid + "_rev", false)) { j.ov.edit().putBoolean(j.sid + "_rev", rv); j.spec.put("rev", rv ? 1 : 0); j.custom = true; }
                }
                String fon = o.optString("fon", "");
                if (fon.length() > 0 && Ea.isNew(j.sid)) {
                    j.ov.edit().putString(j.sid + "_fon", fon);
                    j.spec.put("fon", fon);
                    j.custom = true;
                }
                if (!(j.tf == 60 || j.tf == 300 || j.tf == 900 || j.tf == 1800 || j.tf == 3600)) continue;
                if ("sk".equals(j.sid) && j.tf != 300 && j.tf != 900) continue;
                if (!(OWN.equals(j.mode) || R12.equals(j.mode) || TRAIL.equals(j.mode) || C3.equals(j.mode) || TC3.equals(j.mode))) continue;
                if (!Ea.isEa(j.sid) && OWN.equals(j.mode)) j.mode = R12;   // their own exit is the stop and the 1:2 target
                boolean dup = false;
                for (int q = 0; q < jobs.size(); q++) {
                    Job z = jobs.get(q);
                    if (z.sid.equals(j.sid) && z.tf == j.tf && z.mode.equals(j.mode) && z.sym.equals(j.sym)) dup = true;
                }
                if (!dup) jobs.add(j);
            }
        } catch (Exception e) { return "Could not read the test list"; }
        if (jobs.isEmpty()) return "Nothing to test";
        if (jobs.size() > MAX_JOBS) return "Too many tests at once (most " + MAX_JOBS + ")";
        synchronized (LOCK) {
            if (running) return "A test run is already going. Wait or press Cancel.";
            running = true;
            total = jobs.size(); done = 0; failed = 0; label = ""; lastErr = "";
            Backtest.cancel = false;
            Backtest.progress = "Starting...";
        }
        final int dd2 = Math.max(1, Math.min(365, days));
        new Thread(new Runnable() {
            public void run() {
                try { runAll(sp, dir, jobs, dd2, refresh); }
                catch (Throwable e) { lastErr = "Test run stopped: " + e; }
                finally {
                    if (Backtest.cancel && lastErr.length() == 0) lastErr = "Cancelled";
                    label = "";
                    running = false;
                }
            }
        }).start();
        return "";
    }

    static void runAll(SharedPreferences sp, File dir, ArrayList<Job> jobs, int days, boolean refresh) {
        final SharedPreferences fsp = sp;
        // jobs on the same market and time frame follow each other, so the candles are read once
        Collections.sort(jobs, new Comparator<Job>() {
            public int compare(Job a, Job b) {
                int c = symOf(fsp, a).compareTo(symOf(fsp, b));
                if (c != 0) return c;
                return a.tf < b.tf ? -1 : (a.tf > b.tf ? 1 : 0);
            }
        });
        HashSet<String> fresh = new HashSet<String>();
        // update 20: some strategies need more candles before the first test day (H1 trend, previous day), so load the most any job of the group needs
        HashMap<String, Long> extra = new HashMap<String, Long>();
        for (int q = 0; q < jobs.size(); q++) {
            Job j0 = jobs.get(q);
            String k0 = symOf(sp, j0) + "_" + j0.tf;
            Long old0 = extra.get(k0);
            long e0 = Ea.isNew(j0.sid) ? Ea.extraCandles(j0.sid, j0.tf) : 260;
            if (old0 == null || e0 > old0) extra.put(k0, e0);
        }
        Data data = null;
        for (int q = 0; q < jobs.size(); q++) {
            Job j = jobs.get(q);
            if (Backtest.cancel) break;
            String sym = symOf(sp, j);
            label = "Test " + (q + 1) + " of " + jobs.size() + ": " + sname(j.sid) + " - " + Ea.symName(sym) + " - " + Strat.tfName(j.tf) + " - " + modeName(j.sid, j.mode);
            try {
                if (data == null || !data.sym.equals(sym) || data.tf != j.tf) {
                    data = null;
                    data = load(dir, sym, j.tf, days, refresh && fresh.add(sym + "_" + j.tf), extra.get(sym + "_" + j.tf));
                }
                if (Backtest.cancel) break;
                Backtest.progress = "Testing " + data.n + " candles...";
                save(dir, run(j.ov, j, data, days));
            } catch (Throwable e) {
                if (Backtest.cancel) break;
                failed++;
                lastErr = sname(j.sid) + " " + Strat.tfName(j.tf) + ": " + (e.getMessage() == null ? e.toString() : e.getMessage());
            }
            done++;
        }
        if (Backtest.cancel) lastErr = "Cancelled after " + done + " of " + jobs.size() + " tests";
    }

    static Data load(File dir, String sym, int tf, int days, boolean refresh, long extra) throws Exception {
        long need = (long) days * 86400L / tf + Math.max(260, extra);
        TreeMap<Long, double[]> map = Backtest.candles(dir, sym, tf, need, refresh);
        int n = map.size();
        if (n < 300) throw new Exception("Only " + n + " " + Strat.tfName(tf) + " candles came back, not enough to test");
        Data d = new Data();
        d.sym = sym; d.tf = tf; d.n = n;
        d.ep = new long[n];
        d.o = new double[n]; d.h = new double[n]; d.l = new double[n]; d.c = new double[n];
        int idx = 0;
        for (Map.Entry<Long, double[]> e : map.entrySet()) {
            d.ep[idx] = e.getKey();
            double[] v = e.getValue();
            d.o[idx] = v[0]; d.h[idx] = v[1]; d.l[idx] = v[2]; d.c[idx] = v[3];
            idx++;
        }
        map.clear();
        d.x = Strat.calc(d.o, d.h, d.l, d.c);
        return d;
    }

    // ------------------------------------------------------------ one test

    static class Rec {
        String id;
        JSONObject sum, det;
    }

    static Rec run(SharedPreferences sp, Job j, Data d, int days) throws Exception {
        String sid = j.sid, mode = j.mode;
        boolean sk = "sk".equals(sid), neu = Ea.isNew(sid), own = OWN.equals(mode);
        int tf = j.tf;
        String sym = d.sym;
        boolean[] en = Strat.parseOn(sp.getString(neu ? sid + "_fon" : sk ? "sk_fon" : "fon", ""));
        double stake = dd(sp.getString("stake", "10"), 10);
        double mult = dd(sp.getString("mult", "100"), 100);
        double lim = dd(sp.getString("lim", "30"), 30);
        final double comm = Cost.perTrade(sp, sym, stake, mult);   // update 22: dollars paid on every trade
        double adxMin = dd(sp.getString(Strat.key("adx", tf), "20"), 20);
        double atrMin = dd(sp.getString(Strat.key("atr", tf), Strat.defAtr(tf)), 1);
        int sh = sp.getInt("sh", 7), eh = sp.getInt("eh", 20);
        int kas = Sk.hour(sp, "sk_as", 0), kae = Sk.hour(sp, "sk_ae", 7), ksh = Sk.hour(sp, "sk_sh", 7), keh = Sk.hour(sp, "sk_eh", 11);
        double kbuf = Sk.num(sp, "sk_buf", 0.25);
        Ea.P p = neu ? Ea.params(sp, sid) : null;
        boolean rev = sp.getBoolean(sid + "_rev", false);   // update 17: Reverse Logic
        boolean cc = sp.getBoolean(sid + "_cc", false);      // update 18: signal candle must close in the signal direction
        int maxOpen = (neu && p.max > 0) ? p.max : Integer.MAX_VALUE;   // 0 = no limit

        int n = d.n;
        long[] ep = d.ep;
        double[] o = d.o, h = d.h, l = d.l, c = d.c;
        Strat.Ind x = d.x;
        if (neu && d.k == null) d.k = Ea.ctx(x, ep, d.tf);
        Ea.Ctx k = d.k;
        Ea.St st = neu ? new Ea.St() : null;

        long cutoff = ep[n - 1] - (long) days * 86400L;
        int warm = neu ? (Ea.isEa(sid) ? 80 : 210) : sk ? 30 : 210;
        int start = warm;
        while (start < n && ep[start] < cutoff) start++;
        if (start < warm) start = warm;
        int from = neu ? 21 : start;

        HashMap<Long, Double> dayP = new HashMap<Long, Double>();
        HashMap<Long, Integer> dayN = new HashMap<Long, Integer>();
        HashSet<Long> tradedDays = new HashSet<Long>();
        HashSet<Long> limDays = new HashSet<Long>();
        HashMap<String, Integer> skip = new HashMap<String, Integer>();
        ArrayList<double[]> tr = new ArrayList<double[]>();   // openT, closeT, side, entry, exit, sl0, tp, pl, reason
        ArrayList<Pos> open = new ArrayList<Pos>();
        int signals = 0;

        for (int i = from; i < n; i++) {
            if ((i & 4095) == 0 && Backtest.cancel) throw new Exception("Cancelled");

            // 1. trades that were open before this candle
            for (int q = open.size() - 1; q >= 0; q--) {
                Pos ps = open.get(q);
                Ea.Tr t = ps.t;
                double ex = Double.NaN;
                int why = 0;
                if (neu && own) {
                    double eff = Ea.BB.equals(sid) ? ps.safeP : (t.buy ? Math.max(t.sl, ps.safeP) : Math.min(t.sl, ps.safeP));
                    boolean pierced = t.buy ? l[i] <= eff : h[i] >= eff;
                    if (pierced) { ex = eff; why = (eff == ps.safeP) ? R_SAFE : R_EASTOP; }
                    else {
                        ex = Ea.manage(sid, t, k, i, p, stake, mult);
                        if (!Double.isNaN(ex)) why = R_EA;
                    }
                } else {
                    boolean slHit = t.buy ? l[i] <= t.sl : h[i] >= t.sl;
                    if (R12.equals(mode)) {
                        boolean tpHit = t.buy ? h[i] >= ps.tp : l[i] <= ps.tp;
                        if (slHit) { ex = t.sl; why = R_SL; }          // one candle touches both: count the loss
                        else if (tpHit) { ex = ps.tp; why = R_TP; }
                    } else if (TRAIL.equals(mode)) {
                        if (slHit) { ex = t.sl; why = (t.sl != ps.sl0) ? R_TRAIL : R_SL; }
                        else {
                            double nl = t.buy ? Math.min(l[i], Math.min(l[i - 1], l[i - 2])) : Math.max(h[i], Math.max(h[i - 1], h[i - 2]));
                            if (t.buy ? nl > t.sl : nl < t.sl) t.sl = nl;
                        }
                    } else if (TC3.equals(mode)) {
                        // update 18: trailing stop + 3 candles in a row, the count only runs while the trade is in profit
                        if (slHit) { ex = t.sl; why = (t.sl != ps.sl0) ? R_TRAIL : R_SL; }
                        else {
                            boolean same = t.buy ? c[i] > o[i] : c[i] < o[i];
                            boolean prof = Ea.plAt(t, c[i], stake, mult) > 0;
                            if (prof) t.trOn = true;   // update 19: the trailing stop starts once the trade is in profit
                            if (t.trOn) {
                                double nl = t.buy ? Math.min(l[i], Math.min(l[i - 1], l[i - 2])) : Math.max(h[i], Math.max(h[i - 1], h[i - 2]));
                                if (t.buy ? nl > t.sl : nl < t.sl) t.sl = nl;
                            }
                            t.streak = (prof && same) ? t.streak + 1 : 0;
                            if (t.streak >= 3) { ex = c[i]; why = R_C3; }
                        }
                    } else {
                        if (slHit) { ex = t.sl; why = R_SL; }
                        else {
                            boolean same = t.buy ? c[i] > o[i] : c[i] < o[i];
                            t.streak = same ? t.streak + 1 : 0;
                            if (t.streak >= 3) {
                                if (Ea.plAt(t, c[i], stake, mult) > 0) { ex = c[i]; why = R_C3; }
                                else t.streak = 0;
                            }
                        }
                    }
                }
                if (Double.isNaN(ex) && mult > 0) {
                    // update 22: Deriv closes a multiplier when the loss reaches the stake (stop-out)
                    double so = t.buy ? t.entry * (1 - 1.0 / mult) : t.entry * (1 + 1.0 / mult);
                    if (t.buy ? l[i] <= so : h[i] >= so) { ex = so; why = R_SO; }
                }
                if (Double.isNaN(ex)) continue;
                double pl = (why == R_SAFE) ? -ps.slUsd : (why == R_SO) ? -stake : Ea.plAt(t, ex, stake, mult);
                if (pl < -stake) pl = -stake;
                pl = r2(pl - comm);
                long xd = ep[i] / 86400L;
                Double old = dayP.get(xd);
                dayP.put(xd, (old == null ? 0 : old) + pl);
                Integer on = dayN.get(xd);
                dayN.put(xd, on == null ? 1 : on + 1);
                tr.add(new double[]{ps.openT, ep[i] + tf, t.buy ? 1 : -1, t.entry, ex, ps.sl0, ps.tp, pl, why});
                open.remove(q);
            }

            // 2. new signal on this candle
            boolean fire, buy;
            double entry, sl;
            long day = ep[i] / 86400L;
            if (neu) {
                Ea.Res r = Ea.step(sid, k, i, st, p, en);     // always run: it keeps the set-up memory up to date
                if (i < start || i >= n - 1 || !r.fire) continue;
                fire = true; buy = r.buy; entry = r.entry; sl = r.sl;
            } else {
                if (i < start || i >= n - 1) continue;
                if (sk) {
                    Sk.Res r = Sk.eval(x, ep, i, en, tf, kas, kae, ksh, keh, kbuf, tradedDays.contains(day));
                    fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl;
                } else {
                    int hr = (int) (((ep[i] + tf) / 3600L) % 24L);
                    Strat.Res r = Strat.eval(x, i, en, adxMin, atrMin, sh, eh, hr, true);
                    fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl;
                }
                if (!fire) continue;
                if (sk) tradedDays.add(day);
            }
            signals++;
            if (cc && !(buy ? c[i] > o[i] : c[i] < o[i])) {
                if (sk) tradedDays.remove(day);
                String w0 = "Signal candle not closed in its direction";
                Integer k0 = skip.get(w0); skip.put(w0, k0 == null ? 1 : k0 + 1);
                continue;
            }
            if (rev) { buy = !buy; sl = 2 * entry - sl; }
            double raw = stake * mult * Math.abs(entry - sl) / entry;
            double slUsd;
            if (neu) slUsd = own ? Ea.safeUsd(sid, stake, mult, entry, sl) : Math.min(r2(stake * Ea.CAP), r2(raw));
            else slUsd = r2(raw);
            Double dp = dayP.get(day);
            String why = null;
            if (lim > 0 && dp != null && dp <= -lim) { why = "Daily loss limit reached"; limDays.add(day); }
            else if (open.size() >= maxOpen) why = maxOpen == 1 ? "A trade is already open" : "Max " + maxOpen + " trades already open";
            else if (!neu && slUsd > stake) why = "Stop loss bigger than the stake";
            else if (slUsd < 0.01) why = "Stop loss too small";
            if (why != null) { Integer kk = skip.get(why); skip.put(why, kk == null ? 1 : kk + 1); continue; }
            Pos ps = new Pos();
            Ea.Tr t = ps.t;
            t.buy = buy; t.entry = entry;
            ps.openT = ep[i] + tf;
            ps.slUsd = slUsd;
            if (neu && own) {
                t.sl = sl;
                ps.sl0 = sl;
                ps.safeP = buy ? entry * (1 - slUsd / (stake * mult)) : entry * (1 + slUsd / (stake * mult));
            } else {
                double slP = neu ? (buy ? entry - slUsd / (stake * mult) * entry : entry + slUsd / (stake * mult) * entry) : sl;
                t.sl = slP;
                ps.sl0 = slP;
                double dist = Math.abs(entry - slP);
                ps.tp = R12.equals(mode) ? (buy ? entry + 2 * dist : entry - 2 * dist) : 0;
            }
            open.add(ps);
        }
        return build(sp, j, d, days, tr, skip, signals, open.size(), dayP, dayN, limDays.size(), start, stake, mult, lim, en, p, adxMin, atrMin, sh, eh, kas, kae, ksh, keh, kbuf);
    }

    // ------------------------------------------------------------ result record

    static Rec build(SharedPreferences sp, Job j, Data d, int days, ArrayList<double[]> tr, HashMap<String, Integer> skip, int signals, int unfinished,
                     HashMap<Long, Double> dayP, HashMap<Long, Integer> dayN, int limDays, int start, double stake, double mult, double lim, boolean[] en, Ea.P p,
                     double adxMin, double atrMin, int sh, int eh, int kas, int kae, int ksh, int keh, double kbuf) throws Exception {
        String sid = j.sid;
        boolean sk = "sk".equals(sid), neu = Ea.isNew(sid);
        int wins = 0, losses = 0, streak = 0, maxStreak = 0;
        double net = 0, gw = 0, gl = 0, peak = 0, maxdd = 0, best = 0, worst = 0, held = 0;
        JSONArray eq = new JSONArray();
        int stepE = Math.max(1, tr.size() / 150);
        for (int i = 0; i < tr.size(); i++) {
            double[] t = tr.get(i);
            double pl = t[7];
            net += pl;
            held += t[1] - t[0];
            if (pl > 0) { wins++; gw += pl; streak = 0; } else { losses++; gl += -pl; streak++; if (streak > maxStreak) maxStreak = streak; }
            if (pl > best) best = pl;
            if (pl < worst) worst = pl;
            if (net > peak) peak = net;
            if (peak - net > maxdd) maxdd = peak - net;
            if (i % stepE == 0 || i == tr.size() - 1) eq.put(r2(net));
        }
        int nt = tr.size();
        long id0 = System.currentTimeMillis();
        String id;
        synchronized (LOCK) { seq = (seq + 1) % 100; id = id0 + String.format(Locale.US, "%02d", seq); }
        String sym = d.sym;
        JSONObject s = new JSONObject();
        s.put("id", id);
        s.put("created", id0);
        s.put("sid", sid);
        s.put("sname", sname(sid));
        s.put("symName", Ea.symName(sym));
        s.put("tf", j.tf);
        s.put("tfName", Strat.tfName(j.tf));
        s.put("custom", j.custom);
        s.put("mode", j.mode);
        s.put("modeName", modeName(sid, j.mode));
        s.put("asked", days);
        s.put("days", Math.round((d.ep[d.n - 1] - d.ep[start]) / 86400.0 * 10.0) / 10.0);
        s.put("trades", nt);
        s.put("wins", wins);
        s.put("winRate", nt == 0 ? 0 : wins * 100.0 / nt);
        s.put("net", r2(net));
        s.put("pf", gl == 0 ? (gw > 0 ? 99 : 0) : Math.min(99, gw / gl));
        s.put("maxdd", r2(maxdd));

        JSONObject det = new JSONObject(s.toString());
        det.put("sym", sym);
        det.put("from", d.ep[start]);
        det.put("to", d.ep[d.n - 1]);
        det.put("candles", d.n - start);
        det.put("signals", signals);
        det.put("losses", losses);
        det.put("gw", r2(gw));
        det.put("gl", r2(gl));
        det.put("best", best);
        det.put("worst", worst);
        det.put("avgWin", wins == 0 ? 0 : r2(gw / wins));
        det.put("avgLoss", losses == 0 ? 0 : r2(-gl / losses));
        det.put("maxLossStreak", maxStreak);
        det.put("avgMin", nt == 0 ? 0 : Math.round(held / nt / 60.0));
        det.put("unfinished", unfinished);
        det.put("limDays", limDays);
        det.put("stake", stake);
        det.put("mult", mult);
        det.put("lim", lim);
        JSONObject skj = new JSONObject();
        for (Map.Entry<String, Integer> e : skip.entrySet()) skj.put(e.getKey(), e.getValue());
        det.put("skipped", skj);
        det.put("eq", eq);

        // settings used (text lines) and the flags that were switched off
        JSONArray set = new JSONArray();
        set.put("Stake $" + fn(stake) + ", multiplier x" + fn(mult));
        {
            double cr = Cost.rate(sp, d.sym, mult), xc = Cost.extra(sp), cp = Cost.perTrade(sp, d.sym, stake, mult);
            set.put(Double.isNaN(cr) ? "Commission: NOT read from Deriv yet, 0 used (Test page > 6. Broker costs)"
                    : "Commission " + fn(Math.round(cr * 1000000.0) / 10000.0) + " % of stake x multiplier = $" + fn(Math.round(stake * mult * cr * 10000.0) / 10000.0) + " per trade");
            if (xc > 0) set.put("Extra cost $" + fn(xc) + " per trade");
            set.put("Stop-out: a trade closes when its loss reaches the stake. Every trade pays $" + fn(Math.round(cp * 10000.0) / 10000.0) + " (guess: charged on top of the profit or loss)");
        }
        if (sp.getBoolean(j.sid + "_cc", false)) set.put("Candle filter: ON (the signal candle must close in the signal direction)");
        if (sp.getBoolean(j.sid + "_rev", false)) set.put("Reverse Logic: ON (every BUY signal traded as SELL and every SELL as BUY)");
        set.put(lim > 0 ? "Daily loss limit $" + fn(lim) : "Daily loss limit: none");
        if (neu) {
            set.put("ADX minimum " + fn(p.adx) + (en[Ea.ADX] ? "" : " (ADX flag switched off)"));
            if (Ea.SN.equals(sid)) {
                set.put("Max open trades " + p.max);
                set.put("Swing size " + (int) p.p3 + " candles each side, offset divisor " + fn(p.p4));
            } else if (Ea.SB.equals(sid)) {
                set.put("Max trades at once " + p.max);
                set.put("Set-up valid for " + (int) p.p3 + " candles (0 = no limit), stop distance " + fn(p.p4) + " points");
            } else if (Ea.BB.equals(sid)) {
                set.put("Max trades at once " + p.max);
                set.put((int) p.p3 + " same-colour candles for the profit exit");
            } else {
                set.put("Max trades at once " + p.max);
                set.put(Ea.stdText(sid, p));
            }
        } else if (sk) {
            set.put("Asian range " + kas + " to " + kae + " UTC, trade window " + ksh + " to " + keh + " UTC");
            set.put("Stop buffer " + fn(kbuf) + " x ATR");
        } else {
            set.put("ADX minimum " + fn(adxMin) + ", ATR minimum " + fn(atrMin));
            set.put("Session " + sh + " to " + eh + " UTC");
        }
        if (j.custom) set.put("Test-only settings were used for this test (the live strategy settings are unchanged)");
        if (j.spec != null && j.custom) det.put("spec", j.spec);
        det.put("set", set);
        JSONArray off = new JSONArray();
        int nf = neu ? Ea.NF : sk ? Sk.NF : Strat.NF;
        for (int i = 0; i < nf; i++) if (!en[i]) off.put(i);
        det.put("flagsOff", off);

        // results by day (last 120 days with a closed trade)
        ArrayList<Long> keys = new ArrayList<Long>(dayP.keySet());
        Collections.sort(keys);
        JSONArray byDay = new JSONArray();
        for (int i = Math.max(0, keys.size() - 120); i < keys.size(); i++) {
            Long kd = keys.get(i);
            Integer cn = dayN.get(kd);
            JSONArray row = new JSONArray();
            row.put(kd * 86400L);
            row.put(r2(dayP.get(kd)));
            row.put(cn == null ? 0 : cn);
            byDay.put(row);
        }
        det.put("byDay", byDay);

        // every trade (the newest 3000 when there are more)
        JSONArray tl = new JSONArray();
        int from = Math.max(0, nt - MAX_TRADES_SAVED);
        for (int i = from; i < nt; i++) {
            double[] t = tr.get(i);
            JSONArray row = new JSONArray();
            row.put((long) t[0]); row.put((long) t[1]); row.put((int) t[2]);
            row.put(t[3]); row.put(t[4]); row.put(t[5]); row.put(t[6]); row.put(t[7]); row.put((int) t[8]);
            tl.put(row);
        }
        det.put("tl", tl);
        det.put("cut", from > 0);
        JSONArray rn = new JSONArray();
        for (int i = 0; i <= R_SO; i++) rn.put(reasonName(i));
        det.put("reasons", rn);

        Rec r = new Rec();
        r.id = id; r.sum = s; r.det = det;
        return r;
    }

    // ------------------------------------------------------------ saved records

    static File folder(File dir) {
        File f = new File(dir, "tests");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    static void write(File f, String text) throws Exception {
        File tmp = new File(f.getPath() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try { out.write(text.getBytes("UTF-8")); } finally { out.close(); }
        if (f.exists()) f.delete();
        if (!tmp.renameTo(f)) throw new Exception("Could not save the test record");
    }

    static String read(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        try {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return b.toString("UTF-8");
        } finally { in.close(); }
    }

    static void save(File dir, Rec r) throws Exception {
        File fo = folder(dir);
        write(new File(fo, "d_" + r.id + ".json"), r.det.toString());
        write(new File(fo, "s_" + r.id + ".json"), r.sum.toString());
        // keep the newest MAX_RECORDS
        String[] names = fo.list();
        if (names == null) return;
        ArrayList<String> ss = new ArrayList<String>();
        for (int i = 0; i < names.length; i++) if (names[i].startsWith("s_") && names[i].endsWith(".json")) ss.add(names[i]);
        if (ss.size() <= MAX_RECORDS) return;
        Collections.sort(ss);
        for (int i = 0; i < ss.size() - MAX_RECORDS; i++) {
            String id = ss.get(i).substring(2, ss.get(i).length() - 5);
            new File(fo, "s_" + id + ".json").delete();
            new File(fo, "d_" + id + ".json").delete();
        }
    }

    /** summaries, newest first, as a JSON array text */
    static String list(File dir) {
        JSONArray out = new JSONArray();
        try {
            String[] names = folder(dir).list();
            ArrayList<String> ss = new ArrayList<String>();
            if (names != null) for (int i = 0; i < names.length; i++) if (names[i].startsWith("s_") && names[i].endsWith(".json")) ss.add(names[i]);
            Collections.sort(ss);
            for (int i = ss.size() - 1; i >= 0; i--) {
                try { out.put(new JSONObject(read(new File(folder(dir), ss.get(i))))); } catch (Exception e) { }
            }
        } catch (Exception e) { }
        return out.toString();
    }

    static boolean okId(String id) {
        if (id == null || id.length() < 10 || id.length() > 30) return false;
        for (int i = 0; i < id.length(); i++) if (id.charAt(i) < '0' || id.charAt(i) > '9') return false;
        return true;
    }

    static String get(File dir, String id) {
        if (!okId(id)) return "{}";
        try { return read(new File(folder(dir), "d_" + id + ".json")); } catch (Exception e) { return "{}"; }
    }

    static void del(File dir, String id) {
        if (!okId(id)) return;
        new File(folder(dir), "s_" + id + ".json").delete();
        new File(folder(dir), "d_" + id + ".json").delete();
    }

    static void delAll(File dir) {
        File[] fs = folder(dir).listFiles();
        if (fs == null) return;
        for (int i = 0; i < fs.length; i++) fs[i].delete();
    }
}
