package com.salman.goldbot;
import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import okhttp3.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

public class BotService extends Service {
    static final String URL = "wss://api.derivws.com/trading/v1/options/ws/public";
    static final String SYM = "frxXAUUSD";
    static final Object LOCK = new Object();
    volatile boolean run = false;
    volatile long sentAt = 0;
    Thread th;
    SharedPreferences sp;
    OkHttpClient cl = new OkHttpClient();
    PowerManager.WakeLock wl;
    Deriv dv;

    public IBinder onBind(Intent i) { return null; }

    public int onStartCommand(Intent i, int f, int id) {
        sp = getSharedPreferences("bot", 0);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("run", "Bot running", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel("sig", "Signals", NotificationManager.IMPORTANCE_HIGH));
        Notification n = new Notification.Builder(this, "run").setContentTitle("Gold Bot running").setContentText("Strategy on: gold 15m").setSmallIcon(android.R.drawable.ic_menu_compass).build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, n);
        if (wl == null) {
            wl = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "gold:w");
            wl.acquire();
        }
        if (th == null || !th.isAlive()) {
            run = true;
            th = new Thread(new Runnable() {
                public void run() {
                    while (BotService.this.run) {
                        try {
                            startDv();
                            check();
                        } catch (Exception e) {
                            sp.edit().putString("err", String.valueOf(e)).apply();
                        }
                        try { Thread.sleep(60000); } catch (Exception e) { }
                    }
                }
            });
            th.start();
        }
        return START_STICKY;
    }

    public void onDestroy() {
        run = false;
        if (th != null) th.interrupt();
        stopDv();
        if (wl != null && wl.isHeld()) wl.release();
        super.onDestroy();
    }

    // ------------------------------------------------------------ trading connection (demo only)

    void startDv() {
        String id = sp.getString("acct_id", "");
        String type = sp.getString("acct_type", "");
        String cur = sp.getString("acct_cur", "USD");
        if (id.isEmpty() || !type.equals("demo")) { stopDv(); return; }
        String app = sp.getString("appid", "");
        String pat = sp.getString("pat", "");
        if (app.isEmpty() || pat.isEmpty()) return;
        if (dv != null && dv.acctId.equals(id)) {
            if (!dv.trdUp && !dv.wantTrade) dv.useAccount(id, type, cur);
            return;
        }
        stopDv();
        dv = new Deriv(new Deriv.Out() {
            public void emit(String ch, String json) { onDv(ch, json); }
        });
        dv.setCreds(app, pat);
        dv.useAccount(id, type, cur);
    }

    void stopDv() {
        if (dv != null) { dv.shutdown(); dv = null; }
    }

    void onDv(String ch, String json) {
        try {
            if (ch.equals("err")) {
                sp.edit().putString("serr", json).apply();
                if (sentAt > 0) onFail(json);
                return;
            }
            if (!ch.equals("trd")) return;
            JSONObject m = new JSONObject(json);
            JSONObject er = m.optJSONObject("error");
            if (er != null) {
                String msg = er.optString("message", "error");
                sp.edit().putString("serr", msg).apply();
                if (sentAt > 0) onFail(msg);
                return;
            }
            String mt = m.optString("msg_type", "");
            if (mt.equals("buy")) {
                JSONObject b = m.optJSONObject("buy");
                if (b != null) { sp.edit().putString("serr", "").apply(); onBuy(b.optLong("contract_id", 0)); }
            } else if (mt.equals("proposal_open_contract")) {
                JSONObject c = m.optJSONObject("proposal_open_contract");
                if (c != null) onContract(c);
            }
        } catch (Exception e) { }
    }

    // ------------------------------------------------------------ trade list (saved on the phone)

    JSONArray trades() {
        try { return new JSONArray(sp.getString("trades", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    void saveTrades(JSONArray a) { sp.edit().putString("trades", a.toString()).apply(); }

    void addTrade(JSONObject o) {
        synchronized (LOCK) {
            JSONArray old = trades();
            JSONArray nw = new JSONArray();
            nw.put(o);
            for (int i = 0; i < old.length() && i < 99; i++) nw.put(old.opt(i));
            saveTrades(nw);
        }
    }

    void onBuy(long cid) {
        synchronized (LOCK) {
            JSONArray a = trades();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && "sent".equals(o.optString("state"))) {
                    try { o.put("id", cid); o.put("state", "open"); } catch (Exception e) { }
                    break;
                }
            }
            saveTrades(a);
        }
        sentAt = 0;
    }

    void onFail(String msg) {
        synchronized (LOCK) {
            JSONArray a = trades();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && "sent".equals(o.optString("state"))) {
                    try { o.put("state", "failed"); o.put("note", msg); } catch (Exception e) { }
                    break;
                }
            }
            saveTrades(a);
        }
        sentAt = 0;
    }

    void onContract(JSONObject c) {
        long cid = c.optLong("contract_id", 0);
        if (cid == 0) return;
        synchronized (LOCK) {
            JSONArray a = trades();
            boolean ch = false;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null || o.optLong("id", 0) != cid) continue;
                if (!"open".equals(o.optString("state"))) break;
                try {
                    o.put("profit", c.optDouble("profit", 0));
                    if (c.optInt("is_sold", 0) == 1) {
                        o.put("state", "closed");
                        o.put("closeT", System.currentTimeMillis() / 1000L);
                    }
                    ch = true;
                } catch (Exception e) { }
                break;
            }
            if (ch) saveTrades(a);
        }
    }

    int openCount() {
        int k = 0;
        synchronized (LOCK) {
            JSONArray a = trades();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String s = o.optString("state");
                if (s.equals("sent") || s.equals("open")) k++;
            }
        }
        return k;
    }

    double dayPnl() {
        double sum = 0;
        long start = (System.currentTimeMillis() / 86400000L) * 86400L;
        synchronized (LOCK) {
            JSONArray a = trades();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null || !"closed".equals(o.optString("state"))) continue;
                if (o.optLong("closeT", 0) >= start) sum += o.optDouble("profit", 0);
            }
        }
        return sum;
    }

    static double dd(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    // ------------------------------------------------------------ place the trade (demo only)

    void execute(String side, double entry, double slP, double tpP, long ep) throws Exception {
        double stake = dd(sp.getString("stake", "10"), 10);
        double mult = dd(sp.getString("mult", "100"), 100);
        double lim = dd(sp.getString("lim", "30"), 30);
        double slUsd = Math.round(stake * mult * Math.abs(entry - slP) / entry * 100.0) / 100.0;
        double tpUsd = Math.round(slUsd * 2.0 * 100.0) / 100.0;
        String type = sp.getString("acct_type", "");
        String why = "";
        if (!type.equals("demo")) why = "No demo account selected (Accounts tab)";
        else if (dv == null || !dv.trdUp) why = "Not connected to the demo account yet";
        else if (openCount() > 0) why = "A trade is already open";
        else if (dayPnl() <= -lim) why = "Daily loss limit reached";
        else if (slUsd > stake) why = "Stop loss $" + f(slUsd) + " is bigger than the stake";
        else if (slUsd < 0.01) why = "Stop loss too small";
        JSONObject o = new JSONObject();
        o.put("t", ep);
        o.put("side", side);
        o.put("entry", entry);
        o.put("sl", slP);
        o.put("tp", tpP);
        o.put("slUsd", slUsd);
        o.put("tpUsd", tpUsd);
        if (!why.isEmpty()) {
            o.put("state", "skipped");
            o.put("note", why);
            addTrade(o);
            return;
        }
        o.put("state", "sent");
        addTrade(o);
        sentAt = System.currentTimeMillis();
        dv.order(side, SYM, stake, mult, slUsd, tpUsd);
    }

    // ------------------------------------------------------------ strategy: EMA + ADX, gold 15 minutes

    static double[] ema(double[] v, int p) {
        double[] r = new double[v.length];
        double k = 2.0 / (p + 1);
        r[0] = v[0];
        for (int i = 1; i < v.length; i++) r[i] = v[i] * k + r[i - 1] * (1 - k);
        return r;
    }

    void check() throws Exception {
        if (sentAt > 0 && System.currentTimeMillis() - sentAt > 30000) onFail("No answer from Deriv");
        final CountDownLatch lt = new CountDownLatch(1);
        final String[] res = new String[1];
        WebSocket ws = cl.newWebSocket(new Request.Builder().url(URL).build(), new WebSocketListener() {
            public void onOpen(WebSocket x, Response r) {
                x.send("{\"ticks_history\":\"" + SYM + "\",\"adjust_start_time\":1,\"count\":400,\"end\":\"latest\",\"granularity\":900,\"style\":\"candles\"}");
            }
            public void onMessage(WebSocket x, String m) { res[0] = m; lt.countDown(); }
            public void onFailure(WebSocket x, Throwable e, Response r) { res[0] = "ERR " + e; lt.countDown(); }
        });
        lt.await(20, TimeUnit.SECONDS);
        ws.close(1000, null);
        if (res[0] == null || res[0].startsWith("ERR")) { sp.edit().putString("err", String.valueOf(res[0])).apply(); return; }
        JSONObject j = new JSONObject(res[0]);
        if (!j.has("candles")) { sp.edit().putString("err", res[0]).apply(); return; }
        JSONArray a = j.getJSONArray("candles");
        int n = a.length() - 1;
        double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n];
        for (int i = 0; i < n; i++) {
            JSONObject k = a.getJSONObject(i);
            o[i] = k.getDouble("open"); h[i] = k.getDouble("high"); l[i] = k.getDouble("low"); c[i] = k.getDouble("close");
        }
        long ep = a.getJSONObject(n - 1).getLong("epoch");
        double[] E20 = ema(c, 20), E50 = ema(c, 50), E200 = ema(c, 200);
        double[] tr = new double[n], pd = new double[n], md = new double[n];
        for (int i = 1; i < n; i++) {
            tr[i] = Math.max(h[i] - l[i], Math.max(Math.abs(h[i] - c[i - 1]), Math.abs(l[i] - c[i - 1])));
            double u = h[i] - h[i - 1], d = l[i - 1] - l[i];
            pd[i] = (u > d && u > 0) ? u : 0;
            md[i] = (d > u && d > 0) ? d : 0;
        }
        double st = 0, sP = 0, sM = 0;
        for (int i = 1; i <= 14; i++) { st += tr[i]; sP += pd[i]; sM += md[i]; }
        double[] dx = new double[n], pdi = new double[n], mdi = new double[n], ax = new double[n];
        for (int i = 14; i < n; i++) {
            if (i > 14) { st = st - st / 14 + tr[i]; sP = sP - sP / 14 + pd[i]; sM = sM - sM / 14 + md[i]; }
            pdi[i] = 100 * sP / st;
            mdi[i] = 100 * sM / st;
            double s = pdi[i] + mdi[i];
            dx[i] = s == 0 ? 0 : 100 * Math.abs(pdi[i] - mdi[i]) / s;
        }
        double sd = 0;
        for (int i = 14; i < 28; i++) sd += dx[i];
        ax[27] = sd / 14;
        for (int i = 28; i < n; i++) ax[i] = (ax[i - 1] * 13 + dx[i]) / 14;
        double atr = st / 14;
        int L = n - 1;
        boolean bull = E50[L] > E200[L], bear = E50[L] < E200[L];
        double adxMin = dd(sp.getString("adx", "20"), 20), atrMin = dd(sp.getString("atr", "1"), 1);
        int sh = sp.getInt("sh", 7), eh = sp.getInt("eh", 20);
        int hr = Calendar.getInstance(TimeZone.getTimeZone("UTC")).get(Calendar.HOUR_OF_DAY);
        boolean ses = hr >= sh && hr < eh;
        boolean isBuy = !bear;

        // the list of flags that must all be green
        boolean[] ok = new boolean[9];
        String[] nm = new String[9];
        String[] dt = new String[9];
        ok[0] = isBuy ? bull : bear;
        nm[0] = isBuy ? "Trend is up (EMA50 above EMA200)" : "Trend is down (EMA50 below EMA200)";
        dt[0] = "EMA50 " + f(E50[L]) + "  EMA200 " + f(E200[L]);
        ok[1] = ax[L] > adxMin;
        nm[1] = "ADX above " + f(adxMin);
        dt[1] = "ADX now " + f(ax[L]);
        ok[2] = ax[L] > ax[L - 2];
        nm[2] = "ADX is rising";
        dt[2] = "now " + f(ax[L]) + ", two candles ago " + f(ax[L - 2]);
        ok[3] = isBuy ? pdi[L] > mdi[L] : mdi[L] > pdi[L];
        nm[3] = isBuy ? "Buyers stronger (+DI above -DI)" : "Sellers stronger (-DI above +DI)";
        dt[3] = "+DI " + f(pdi[L]) + "  -DI " + f(mdi[L]);
        ok[4] = isBuy ? (c[L - 1] <= E20[L - 1] && c[L] > E20[L]) : (c[L - 1] >= E20[L - 1] && c[L] < E20[L]);
        nm[4] = isBuy ? "Price crossed up through EMA20" : "Price crossed down through EMA20";
        dt[4] = "close " + f(c[L]) + "  EMA20 " + f(E20[L]);
        ok[5] = isBuy ? c[L] > o[L] : c[L] < o[L];
        nm[5] = isBuy ? "Candle is green" : "Candle is red";
        dt[5] = "open " + f(o[L]) + "  close " + f(c[L]);
        ok[6] = ses;
        nm[6] = "Inside session " + sh + " to " + eh + " UTC";
        dt[6] = "hour now " + hr + " UTC";
        ok[7] = atr > atrMin;
        nm[7] = "ATR above " + f(atrMin);
        dt[7] = "ATR now " + f(atr);
        ok[8] = sp.getLong("lastT", 0) != ep;
        nm[8] = "Not traded on this candle yet";
        dt[8] = ok[8] ? "new candle" : "already used";
        boolean all = true;
        JSONArray fl = new JSONArray();
        for (int i = 0; i < 9; i++) {
            if (!ok[i]) all = false;
            JSONObject x = new JSONObject();
            x.put("n", nm[i]); x.put("ok", ok[i]); x.put("v", dt[i]);
            fl.put(x);
        }
        String side = isBuy ? "BUY" : "SELL";
        boolean fire = all && (bull || bear);

        if (fire) {
            double lo = Math.min(l[L], Math.min(l[L - 1], l[L - 2])), hi = Math.max(h[L], Math.max(h[L - 1], h[L - 2]));
            double sl = side.equals("BUY") ? lo - 0.5 * atr : hi + 0.5 * atr;
            double tp = c[L] + 2 * (c[L] - sl);
            sp.edit().putLong("lastT", ep).apply();
            String msg = side + " @ " + f(c[L]) + "  SL " + f(sl) + "  TP " + f(tp);
            Notification nn = new Notification.Builder(this, "sig").setContentTitle("GOLD " + side).setContentText(msg).setSmallIcon(android.R.drawable.ic_menu_compass).setAutoCancel(true).build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify((int) (ep % 100000), nn);
            execute(side, c[L], sl, tp, ep);
        }

        double lim = dd(sp.getString("lim", "30"), 30);
        int openN = openCount();
        double dp = dayPnl();
        String type = sp.getString("acct_type", "");
        boolean conn = dv != null && dv.trdUp;
        String stage = openN > 0 ? "open" : (dp <= -lim ? "limit" : (fire ? "signal" : "waiting"));
        String note = "";
        if (!type.equals("demo")) note = "Pick the Demo account in the Accounts tab to allow auto trades. Signals only until then.";
        else if (!conn) note = "Connecting to the demo account...";
        JSONObject stt = new JSONObject();
        stt.put("price", c[L]); stt.put("e50", E50[L]); stt.put("e200", E200[L]); stt.put("adx", ax[L]); stt.put("atr", atr);
        stt.put("trend", bull ? "UP" : bear ? "DOWN" : "SIDE"); stt.put("ses", ses); stt.put("ts", System.currentTimeMillis());
        stt.put("flags", fl); stt.put("stage", stage); stt.put("dir", bull ? "BUY" : bear ? "SELL" : "NONE");
        stt.put("dayPnl", dp); stt.put("openN", openN); stt.put("conn", conn); stt.put("note", note);
        stt.put("serr", sp.getString("serr", ""));
        sp.edit().putString("state", stt.toString()).putString("err", "").apply();
    }
}
