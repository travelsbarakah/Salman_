package com.salman.goldbot;
import android.content.SharedPreferences;
import okhttp3.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

/** Runs the strategy on past gold candles from Deriv's public chart feed. Nothing is traded. */
public class Backtest {
    static final String URL = "wss://api.derivws.com/trading/v1/options/ws/public";
    static final String SYM = "frxXAUUSD";
    static final int MAX_PAGES = 12;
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

    static void start(final SharedPreferences sp, final int days) {
        if (busy) return;
        busy = true;
        put("running", "Downloading candles...");
        new Thread(new Runnable() {
            public void run() {
                try { Backtest.execute(sp, days); }
                catch (Exception e) { put("error", "Backtest failed: " + e); }
                finally { busy = false; }
            }
        }).start();
    }

    static double dd(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    static void execute(SharedPreferences sp, int days) throws Exception {
        int tf = sp.getInt("tf", 900);
        boolean[] en = Strat.parseOn(sp.getString("fon", ""));
        double stake = dd(sp.getString("stake", "10"), 10);
        double mult = dd(sp.getString("mult", "100"), 100);
        double lim = dd(sp.getString("lim", "30"), 30);
        double adxMin = dd(sp.getString(Strat.key("adx", tf), "20"), 20);
        double atrMin = dd(sp.getString(Strat.key("atr", tf), Strat.defAtr(tf)), 1);
        int sh = sp.getInt("sh", 7), eh = sp.getInt("eh", 20);

        // 1. download (newest first, going back in pages)
        long need = (long) days * 86400L / tf + 260;
        TreeMap<Long, double[]> map = new TreeMap<Long, double[]>();
        OkHttpClient cl = new OkHttpClient();
        final LinkedBlockingQueue<String> q = new LinkedBlockingQueue<String>();
        final CountDownLatch up = new CountDownLatch(1);
        WebSocket ws = cl.newWebSocket(new Request.Builder().url(URL).build(), new WebSocketListener() {
            public void onOpen(WebSocket x, Response r) { up.countDown(); }
            public void onMessage(WebSocket x, String m) { q.offer(m); }
            public void onFailure(WebSocket x, Throwable e, Response r) { q.offer("ERR " + e); up.countDown(); }
        });
        up.await(20, TimeUnit.SECONDS);
        long end = 0;
        int page = 5000;
        int pages = 0;
        try {
            while (map.size() < need && pages < MAX_PAGES) {
                String endS = end == 0 ? "\"latest\"" : String.valueOf(end);
                ws.send("{\"ticks_history\":\"" + SYM + "\",\"adjust_start_time\":1,\"count\":" + page + ",\"end\":" + endS + ",\"granularity\":" + tf + ",\"style\":\"candles\"}");
                String m = q.poll(25, TimeUnit.SECONDS);
                if (m == null) { if (map.isEmpty()) { put("error", "No answer from Deriv (timeout)"); return; } break; }
                if (m.startsWith("ERR")) { if (map.isEmpty()) { put("error", "Connection problem: " + m); return; } break; }
                JSONObject j = new JSONObject(m);
                if (j.has("error")) {
                    if (page > 1000) { page = 1000; continue; }
                    if (map.isEmpty()) { put("error", "Deriv said: " + j.getJSONObject("error").optString("message", m)); return; }
                    break;
                }
                JSONArray a = j.optJSONArray("candles");
                if (a == null || a.length() == 0) break;
                int before = map.size();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject k = a.getJSONObject(i);
                    map.put(k.getLong("epoch"), new double[]{k.getDouble("open"), k.getDouble("high"), k.getDouble("low"), k.getDouble("close")});
                }
                pages++;
                if (map.size() == before) break;
                end = map.firstKey() - 1;
                put("running", "Downloaded " + map.size() + " of about " + need + " candles...");
            }
        } finally { ws.close(1000, null); }
        // drop the candle that is still forming
        if (!map.isEmpty() && map.lastKey() + tf > System.currentTimeMillis() / 1000L) map.remove(map.lastKey());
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

        // 2. walk through the candles
        long cutoff = ep[n - 1] - (long) days * 86400L;
        int start = 210;
        while (start < n && ep[start] < cutoff) start++;
        if (start < 210) start = 210;
        HashMap<Long, Double> dayP = new HashMap<Long, Double>();
        HashMap<String, Integer> skip = new HashMap<String, Integer>();
        ArrayList<double[]> tr = new ArrayList<double[]>(); // t, side(1 buy / -1 sell), entry, sl, tp, pl, slUsd, tpUsd, win(1/0)
        int blocked = -1, unfinished = 0;
        int signals = 0;
        for (int i = start; i < n - 1; i++) {
            if (i <= blocked) continue;
            int hr = (int) (((ep[i] + tf) / 3600L) % 24L);
            Strat.Res r = Strat.eval(x, i, en, adxMin, atrMin, sh, eh, hr, true);
            if (!r.fire) continue;
            signals++;
            double slUsd = Math.round(stake * mult * Math.abs(r.entry - r.sl) / r.entry * 100.0) / 100.0;
            double tpUsd = Math.round(slUsd * 2.0 * 100.0) / 100.0;
            long day = ep[i] / 86400L;
            Double dp = dayP.get(day);
            String why = null;
            if (dp != null && dp <= -lim) why = "Daily loss limit reached";
            else if (slUsd > stake) why = "Stop loss bigger than the stake";
            else if (slUsd < 0.01) why = "Stop loss too small";
            if (why != null) { Integer k = skip.get(why); skip.put(why, k == null ? 1 : k + 1); continue; }
            int exit = -1;
            double pl = 0;
            for (int j = i + 1; j < n; j++) {
                boolean slHit = r.buy ? l[j] <= r.sl : h[j] >= r.sl;
                boolean tpHit = r.buy ? h[j] >= r.tp : l[j] <= r.tp;
                if (slHit) { exit = j; pl = -slUsd; break; }   // same candle touches both: count the loss
                if (tpHit) { exit = j; pl = tpUsd; break; }
            }
            if (exit < 0) { unfinished++; break; }
            long xd = ep[exit] / 86400L;
            Double old = dayP.get(xd);
            dayP.put(xd, (old == null ? 0 : old) + pl);
            blocked = exit;
            tr.add(new double[]{ep[i] + tf, r.buy ? 1 : -1, r.entry, r.sl, r.tp, pl, slUsd, tpUsd, pl > 0 ? 1 : 0});
        }

        // 3. numbers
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
        JSONObject sk = new JSONObject();
        for (Map.Entry<String, Integer> e : skip.entrySet()) sk.put(e.getKey(), e.getValue());
        out.put("skipped", sk);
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
