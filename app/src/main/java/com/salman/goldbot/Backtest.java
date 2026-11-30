package com.salman.goldbot;
import android.content.SharedPreferences;
import okhttp3.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Runs a strategy on past gold candles. Candles come from Deriv's public chart feed and are saved
 * on the phone (one file per time frame), so later tests only add the newest candles.
 * Nothing is traded here.
 */
public class Backtest {
    static final String URL = "wss://api.derivws.com/trading/v1/options/ws/public";
    static final String SYM = "frxXAUUSD";
    static final int MAX_PAGES = 12;
    static final int KEEP = 120000;           // most candles kept in one saved file
    static final int[] ALL_TF = {60, 300, 900, 1800, 3600};
    static volatile String state = "{\"status\":\"idle\"}";
    static volatile boolean busy = false;

    static String state() { return state; }

    static void put(String status, String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("status", status);
            o.put("msg", msg);
            state = o.toString();
        } catch (Exception e) { }
    }

    static double dd(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    // ------------------------------------------------------------ saved candles

    static File file(File dir, String sym, int tf) {
        return new File(dir, Ea.GOLD.equals(sym) ? "candles_" + tf + ".bin" : "candles_" + sym + "_" + tf + ".bin");
    }

    static TreeMap<Long, double[]> load(File dir, String sym, int tf) {
        TreeMap<Long, double[]> m = new TreeMap<Long, double[]>();
        File f = file(dir, sym, tf);
        if (!f.exists()) return m;
        DataInputStream in = null;
        try {
            in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 65536));
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                long e = in.readLong();
                m.put(e, new double[]{in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble()});
            }
        } catch (Exception e) { m.clear(); }
        finally { try { if (in != null) in.close(); } catch (Exception e) { } }
        return m;
    }

    static void save(File dir, String sym, int tf, TreeMap<Long, double[]> m) {
        while (m.size() > KEEP) m.remove(m.firstKey());
        DataOutputStream out = null;
        try {
            out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file(dir, sym, tf)), 65536));
            out.writeInt(m.size());
            for (Map.Entry<Long, double[]> e : m.entrySet()) {
                out.writeLong(e.getKey());
                double[] v = e.getValue();
                out.writeDouble(v[0]); out.writeDouble(v[1]); out.writeDouble(v[2]); out.writeDouble(v[3]);
            }
        } catch (Exception e) { }
        finally { try { if (out != null) out.close(); } catch (Exception e) { } }
    }

    /** what is saved for one time frame, as JSON for the page */
    static String info(File dir, String sym, int tf) {
        try {
            JSONObject o = new JSONObject();
            File f = file(dir, sym, tf);
            if (!f.exists()) { o.put("count", 0); return o.toString(); }
            TreeMap<Long, double[]> m = load(dir, sym, tf);
            o.put("count", m.size());
            if (!m.isEmpty()) o.put("days", Math.round((m.lastKey() - m.firstKey()) / 86400.0 * 10.0) / 10.0);
            o.put("upd", f.lastModified());
            return o.toString();
        } catch (Exception e) { return "{\"count\":0}"; }
    }

    static void clear(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (int i = 0; i < fs.length; i++) if (fs[i].getName().startsWith("candles_")) fs[i].delete();
    }

    // ------------------------------------------------------------ download

    static class Feed {
        WebSocket ws;
        LinkedBlockingQueue<String> q = new LinkedBlockingQueue<String>();
        int page = 5000;
        String sym = SYM;

        Feed(String symbol) throws Exception {
            sym = symbol;
            final CountDownLatch up = new CountDownLatch(1);
            final LinkedBlockingQueue<String> qq = q;
            ws = new OkHttpClient().newWebSocket(new Request.Builder().url(URL).build(), new WebSocketListener() {
                public void onOpen(WebSocket x, Response r) { up.countDown(); }
                public void onMessage(WebSocket x, String m) { qq.offer(m); }
                public void onFailure(WebSocket x, Throwable e, Response r) { qq.offer("ERR " + e); up.countDown(); }
            });
            up.await(20, TimeUnit.SECONDS);
        }

        /** one page of candles ending at epoch end (0 = latest); null when Deriv has none */
        JSONArray get(int tf, long end) throws Exception {
            while (true) {
                String endS = end == 0 ? "\"latest\"" : String.valueOf(end);
                ws.send("{\"ticks_history\":\"" + sym + "\",\"adjust_start_time\":1,\"count\":" + page + ",\"end\":" + endS + ",\"granularity\":" + tf + ",\"style\":\"candles\"}");
                String m = q.poll(25, TimeUnit.SECONDS);
                if (m == null) throw new Exception("No answer from Deriv (timeout)");
                if (m.startsWith("ERR")) throw new Exception("Connection problem: " + m);
                JSONObject j = new JSONObject(m);
                if (j.has("error")) {
                    if (page > 1000) { page = 1000; continue; }
                    throw new Exception("Deriv said: " + j.getJSONObject("error").optString("message", m));
                }
                JSONArray a = j.optJSONArray("candles");
                return (a == null || a.length() == 0) ? null : a;
            }
        }

        void close() { try { ws.close(1000, null); } catch (Exception e) { } }
    }

    static void merge(TreeMap<Long, double[]> map, JSONArray a) throws Exception {
        for (int i = 0; i < a.length(); i++) {
            JSONObject k = a.getJSONObject(i);
            map.put(k.getLong("epoch"), new double[]{k.getDouble("open"), k.getDouble("high"), k.getDouble("low"), k.getDouble("close")});
        }
    }

    static long firstEpoch(JSONArray a) throws Exception {
        long first = Long.MAX_VALUE;
        for (int i = 0; i < a.length(); i++) {
            long e = a.getJSONObject(i).getLong("epoch");
            if (e < first) first = e;
        }
        return first;
    }

    /**
     * Saved candles plus whatever is missing: first the newest ones (so there is no gap),
     * then older ones until about `need` candles are saved.
     */
    static TreeMap<Long, double[]> candles(File dir, String sym, int tf, long need, boolean refresh) throws Exception {
        if (refresh) file(dir, sym, tf).delete();
        TreeMap<Long, double[]> map = load(dir, sym, tf);
        long now = System.currentTimeMillis() / 1000L;
        boolean haveAll = !map.isEmpty() && now - map.lastKey() <= 2L * tf && map.size() >= need;
        if (haveAll) { put("running", "Using the saved " + Strat.tfName(tf) + " candles (" + map.size() + ")..."); return map; }
        put("running", map.isEmpty() ? "Downloading " + Strat.tfName(tf) + " candles..." : "Saved " + map.size() + " " + Strat.tfName(tf) + " candles, adding new ones...");
        Feed fd = new Feed(sym);
        int pages = 0;
        try {
            long end = 0;
            long target = map.isEmpty() ? 0 : map.lastKey();
            if (map.isEmpty() || now - map.lastKey() > 2L * tf) {
                while (pages < MAX_PAGES) {
                    JSONArray a = fd.get(tf, end);
                    if (a == null) break;
                    merge(map, a);
                    pages++;
                    long first = firstEpoch(a);
                    put("running", "Downloaded " + map.size() + " " + Strat.tfName(tf) + " candles...");
                    if (target == 0 || first <= target) break;
                    end = first - 1;
                }
            }
            while (map.size() < need && pages < MAX_PAGES && !map.isEmpty()) {
                int before = map.size();
                JSONArray a = fd.get(tf, map.firstKey() - 1);
                if (a == null) break;
                merge(map, a);
                pages++;
                put("running", "Downloaded " + map.size() + " of about " + need + " " + Strat.tfName(tf) + " candles...");
                if (map.size() == before) break;
            }
        } catch (Exception e) {
            if (map.isEmpty()) throw e;      // nothing to work with
        } finally { fd.close(); }
        // the candle that is still forming is not saved
        if (!map.isEmpty() && map.lastKey() + tf > System.currentTimeMillis() / 1000L) map.remove(map.lastKey());
        if (!map.isEmpty()) save(dir, sym, tf, map);
        return map;
    }

    // ------------------------------------------------------------ jobs

    static void start(final SharedPreferences sp, final File dir, final int days, final boolean refresh) {
        if (busy) return;
        busy = true;
        put("running", "Starting...");
        new Thread(new Runnable() {
            public void run() {
                try { Backtest.execute(sp, dir, days, refresh); }
                catch (Exception e) { put("error", "Backtest failed: " + e.getMessage()); }
                finally { busy = false; }
            }
        }).start();
    }

    /** download every time frame once, so later tests need nothing new */
    static void downloadAll(final SharedPreferences sp, final File dir, final int days) {
        if (busy) return;
        busy = true;
        put("running", "Starting...");
        new Thread(new Runnable() {
            public void run() {
                try {
                    for (int i = 0; i < ALL_TF.length; i++) {
                        int tf = ALL_TF[i];
                        Backtest.candles(dir, Ea.sym(sp, sp.getString("cur", "ea")), tf, (long) days * 86400L / tf + 260, false);
                    }
                    put("info", "All time frames are saved on the phone.");
                } catch (Exception e) { put("error", "Download failed: " + e.getMessage()); }
                finally { busy = false; }
            }
        }).start();
    }

    // ------------------------------------------------------------ the three EA strategies (update 8)

    /**
     * Runs Strict_1_Min_BTC, Sniper or BB_BuySell_EA_v2 over the candles. Entries and exits come from Ea.java.
     * Several trades can be open at once (up to the strategy's max). The Deriv safety stop is capped under the stake.
     * Returns {signals, trades still open at the end}.
     */
    static int[] runEa(String id, Ea.P p, boolean[] en, double stake, double mult, double lim, long[] ep, Strat.Ind x, int start, int tf,
                       ArrayList<double[]> tr, HashMap<String, Integer> skip) {
        Ea.Ctx k = Ea.ctx(x);
        int n = x.n, signals = 0;
        Ea.St st = new Ea.St();
        ArrayList<Ea.Tr> open = new ArrayList<Ea.Tr>();
        ArrayList<double[]> meta = new ArrayList<double[]>();   // slUsd, safe price, first stop
        HashMap<Long, Double> dayP = new HashMap<Long, Double>();
        double[] h = x.h, l = x.l, c = x.c;
        for (int i = 21; i < n; i++) {
            // 1. trades that were open before this candle
            for (int q = open.size() - 1; q >= 0; q--) {
                Ea.Tr t = open.get(q);
                double[] m = meta.get(q);
                double safeP = m[1];
                double eff = Ea.BB.equals(id) ? safeP : (t.buy ? Math.max(t.sl, safeP) : Math.min(t.sl, safeP));
                boolean pierced = t.buy ? l[i] <= eff : h[i] >= eff;
                double ex;
                double pl;
                if (pierced) {
                    ex = eff;
                    pl = (eff == safeP) ? -m[0] : Ea.plAt(t, ex, stake, mult);
                } else {
                    ex = Ea.manage(id, t, k, i, p, stake, mult);
                    pl = Double.isNaN(ex) ? 0 : Ea.plAt(t, ex, stake, mult);
                }
                if (Double.isNaN(ex)) continue;
                pl = Math.round(pl * 100.0) / 100.0;
                long xd = ep[i] / 86400L;
                Double old = dayP.get(xd);
                dayP.put(xd, (old == null ? 0 : old) + pl);
                tr.add(new double[]{ep[i] + tf, t.buy ? 1 : -1, t.entry, m[2], 0, pl, m[0], 0, pl > 0 ? 1 : 0});
                open.remove(q);
                meta.remove(q);
            }
            // 2. new signal on this candle
            Ea.Res r = Ea.step(id, k, i, st, p, en);
            if (i < start || !r.fire) continue;
            signals++;
            double slUsd = Ea.safeUsd(id, stake, mult, r.entry, r.sl);
            Double dp = dayP.get(ep[i] / 86400L);
            String why = null;
            if (dp != null && dp <= -lim) why = "Daily loss limit reached";
            else if (open.size() >= p.max) why = "Max " + p.max + " trades already open";
            else if (slUsd < 0.01) why = "Stop loss too small";
            if (why != null) { Integer kk = skip.get(why); skip.put(why, kk == null ? 1 : kk + 1); continue; }
            Ea.Tr t = new Ea.Tr();
            t.buy = r.buy; t.entry = r.entry; t.sl = r.sl;
            double safeP = r.buy ? r.entry * (1 - slUsd / (stake * mult)) : r.entry * (1 + slUsd / (stake * mult));
            open.add(t);
            meta.add(new double[]{slUsd, safeP, r.sl});
        }
        return new int[]{signals, open.size()};
    }

    // ------------------------------------------------------------ the test

    static void execute(SharedPreferences sp, File dir, int days, boolean refresh) throws Exception {
        String cid = sp.getString("cur", "ea");
        boolean sk = "sk".equals(cid);
        boolean neu = Ea.isNew(cid);
        String sym = Ea.sym(sp, cid);
        int tf = neu ? Ea.tf(sp, cid) : sk ? Sk.tf(sp) : sp.getInt("tf", 900);
        boolean[] en = Strat.parseOn(sp.getString(neu ? cid + "_fon" : sk ? "sk_fon" : "fon", ""));
        double stake = dd(sp.getString("stake", "10"), 10);
        double mult = dd(sp.getString("mult", "100"), 100);
        double lim = dd(sp.getString("lim", "30"), 30);
        double adxMin = dd(sp.getString(Strat.key("adx", tf), "20"), 20);
        double atrMin = dd(sp.getString(Strat.key("atr", tf), Strat.defAtr(tf)), 1);
        int sh = sp.getInt("sh", 7), eh = sp.getInt("eh", 20);
        int kas = Sk.hour(sp, "sk_as", 0), kae = Sk.hour(sp, "sk_ae", 7), ksh = Sk.hour(sp, "sk_sh", 7), keh = Sk.hour(sp, "sk_eh", 11);
        double kbuf = Sk.num(sp, "sk_buf", 0.25);

        long need = (long) days * 86400L / tf + 260;
        TreeMap<Long, double[]> map = candles(dir, sym, tf, need, refresh);
        int n = map.size();
        if (n < 300) { put("error", "Only " + n + " candles came back, not enough to test"); return; }
        put("running", "Testing " + n + " candles...");

        long[] ep = new long[n];
        double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n];
        int idx = 0;
        for (Map.Entry<Long, double[]> e : map.entrySet()) {
            ep[idx] = e.getKey();
            double[] v = e.getValue();
            o[idx] = v[0]; h[idx] = v[1]; l[idx] = v[2]; c[idx] = v[3];
            idx++;
        }
        Strat.Ind x = Strat.calc(o, h, l, c);

        long cutoff = ep[n - 1] - (long) days * 86400L;
        int warm = neu ? 80 : sk ? 30 : 210;
        int start = warm;
        while (start < n && ep[start] < cutoff) start++;
        if (start < warm) start = warm;
        HashMap<Long, Double> dayP = new HashMap<Long, Double>();
        HashSet<Long> tradedDays = new HashSet<Long>();
        HashMap<String, Integer> skip = new HashMap<String, Integer>();
        ArrayList<double[]> tr = new ArrayList<double[]>(); // close time, side, entry, sl, tp, pl, slUsd, tpUsd, win
        int blocked = -1, unfinished = 0, signals = 0;
        if (neu) {
            int[] rr = runEa(cid, Ea.params(sp, cid), en, stake, mult, lim, ep, x, start, tf, tr, skip);
            signals = rr[0];
            unfinished = rr[1];
        } else for (int i = start; i < n - 1; i++) {
            if (i <= blocked) continue;
            boolean fire, buy;
            double entry, sl, tp;
            long day = ep[i] / 86400L;
            if (sk) {
                Sk.Res r = Sk.eval(x, ep, i, en, tf, kas, kae, ksh, keh, kbuf, tradedDays.contains(day));
                fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl; tp = r.tp;
            } else {
                int hr = (int) (((ep[i] + tf) / 3600L) % 24L);
                Strat.Res r = Strat.eval(x, i, en, adxMin, atrMin, sh, eh, hr, true);
                fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl; tp = r.tp;
            }
            if (!fire) continue;
            signals++;
            if (sk) tradedDays.add(day);
            double slUsd = Math.round(stake * mult * Math.abs(entry - sl) / entry * 100.0) / 100.0;
            double tpUsd = Math.round(slUsd * 2.0 * 100.0) / 100.0;
            Double dp = dayP.get(day);
            String why = null;
            if (dp != null && dp <= -lim) why = "Daily loss limit reached";
            else if (slUsd > stake) why = "Stop loss bigger than the stake";
            else if (slUsd < 0.01) why = "Stop loss too small";
            if (why != null) { Integer k = skip.get(why); skip.put(why, k == null ? 1 : k + 1); continue; }
            int exit = -1;
            double pl = 0;
            for (int j = i + 1; j < n; j++) {
                boolean slHit = buy ? l[j] <= sl : h[j] >= sl;
                boolean tpHit = buy ? h[j] >= tp : l[j] <= tp;
                if (slHit) { exit = j; pl = -slUsd; break; }   // same candle touches both: count the loss
                if (tpHit) { exit = j; pl = tpUsd; break; }
            }
            if (exit < 0) { unfinished++; break; }
            long xd = ep[exit] / 86400L;
            Double old = dayP.get(xd);
            dayP.put(xd, (old == null ? 0 : old) + pl);
            blocked = exit;
            tr.add(new double[]{ep[i] + tf, buy ? 1 : -1, entry, sl, tp, pl, slUsd, tpUsd, pl > 0 ? 1 : 0});
        }

        int wins = 0, losses = 0;
        double net = 0, gw = 0, gl = 0, peak = 0, maxdd = 0, best = 0, worst = 0;
        JSONArray eq = new JSONArray();
        int stepE = Math.max(1, tr.size() / 150);
        for (int i = 0; i < tr.size(); i++) {
            double pl = tr.get(i)[5];
            net += pl;
            if (pl > 0) { wins++; gw += pl; } else { losses++; gl += -pl; }
            if (pl > best) best = pl;
            if (pl < worst) worst = pl;
            if (net > peak) peak = net;
            if (peak - net > maxdd) maxdd = peak - net;
            if (i % stepE == 0 || i == tr.size() - 1) eq.put(Math.round(net * 100.0) / 100.0);
        }
        JSONObject out = new JSONObject();
        out.put("status", "done");
        out.put("sname", neu ? Ea.name(cid) + " (" + Ea.symName(sym) + ")" : sk ? "SK" : "EMA + ADX");
        out.put("tf", Strat.tfName(tf));
        out.put("days", Math.round((ep[n - 1] - ep[start]) / 86400.0 * 10.0) / 10.0);
        out.put("asked", days);
        out.put("from", ep[start]);
        out.put("to", ep[n - 1]);
        out.put("candles", n - start);
        out.put("signals", signals);
        out.put("trades", tr.size());
        out.put("wins", wins);
        out.put("losses", losses);
        out.put("winRate", tr.size() == 0 ? 0 : wins * 100.0 / tr.size());
        out.put("net", Math.round(net * 100.0) / 100.0);
        out.put("pf", gl == 0 ? (gw > 0 ? 99 : 0) : gw / gl);
        out.put("maxdd", Math.round(maxdd * 100.0) / 100.0);
        out.put("best", best);
        out.put("worst", worst);
        out.put("unfinished", unfinished);
        out.put("stake", stake); out.put("mult", mult); out.put("lim", lim);
        JSONObject skj = new JSONObject();
        for (Map.Entry<String, Integer> e : skip.entrySet()) skj.put(e.getKey(), e.getValue());
        out.put("skipped", skj);
        out.put("eq", eq);
        JSONArray list = new JSONArray();
        for (int i = tr.size() - 1; i >= 0 && list.length() < 60; i--) {
            double[] t = tr.get(i);
            JSONObject q2 = new JSONObject();
            q2.put("t", (long) t[0]); q2.put("side", t[1] > 0 ? "BUY" : "SELL");
            q2.put("entry", t[2]); q2.put("sl", t[3]); q2.put("tp", t[4]);
            q2.put("pl", t[5]); q2.put("win", t[8] > 0);
            list.put(q2);
        }
        out.put("list", list);
        state = out.toString();
    }
}
