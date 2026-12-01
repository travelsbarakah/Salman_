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
        Notification n = new Notification.Builder(this, "run").setContentTitle("Gold Bot running").setContentText("Strategy on: " + liveLabel()).setSmallIcon(android.R.drawable.ic_menu_compass).build();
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
                        try { Thread.sleep(liveTf() <= 300 ? 20000 : 60000); } catch (Exception e) { }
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
            if (ch.equals("status") && json.startsWith("trade|up")) { sp.edit().putString("serr", "").putString("err", "").apply(); return; }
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

    void execute(String sname, String side, double entry, double slP, double tpP, long ep) throws Exception {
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
        else if (lim > 0 && dayPnl() <= -lim) why = "Daily loss limit reached";
        else if (slUsd > stake) why = "Stop loss $" + f(slUsd) + " is bigger than the stake";
        else if (slUsd < 0.01) why = "Stop loss too small";
        JSONObject o = new JSONObject();
        o.put("t", ep);
        o.put("s", sname);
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

    // ------------------------------------------------------------ strategies (maths in Strat.java and Sk.java)

    boolean liveSk() { return sp.getString("live", "ea").equals("sk"); }

    String liveId() {
        String s = sp.getString("live", "ea");
        return (s.equals("sk") || Ea.isNew(s)) ? s : "ea";
    }

    int liveTf() {
        String id = liveId();
        if (Ea.isNew(id)) return Ea.tf(sp, id);
        return liveSk() ? Sk.tf(sp) : sp.getInt("tf", 900);
    }

    String liveLabel() {
        String id = liveId();
        if (Ea.isNew(id)) return Ea.name(id) + " " + Ea.symName(Ea.sym(sp, id)) + " " + Strat.tfName(Ea.tf(sp, id));
        return id.equals("sk") ? "SK gold " + Strat.tfName(Sk.tf(sp)) : "EMA + ADX gold " + Strat.tfName(sp.getInt("tf", 900));
    }

    // ------------------------------------------------------------ update 8: the three EA strategies

    int openOf(String sname) {
        int k = 0;
        synchronized (LOCK) {
            JSONArray a = trades();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null || !sname.equals(o.optString("s"))) continue;
                String st = o.optString("state");
                if (st.equals("sent") || st.equals("open")) k++;
            }
        }
        return k;
    }

    void execNew(String id, String side, double entry, double vsl, long ep) throws Exception {
        double stake = dd(sp.getString("stake", "10"), 10);
        double mult = dd(sp.getString("mult", "100"), 100);
        double lim = dd(sp.getString("lim", "30"), 30);
        Ea.P p = Ea.params(sp, id);
        String sym = Ea.sym(sp, id), sname = Ea.name(id);
        double slUsd = Ea.safeUsd(id, stake, mult, entry, vsl);
        double tpUsd = Ea.isEa(id) ? 0 : Math.round(slUsd * 2.0 * 100.0) / 100.0;   // update 12 strategies: stop and 1:2 target, both held by Deriv
        String type = sp.getString("acct_type", "");
        String why = "";
        if (!type.equals("demo")) why = "No demo account selected (Accounts tab)";
        else if (dv == null || !dv.trdUp) why = "Not connected to the demo account yet";
        else if (openOf(sname) >= p.max) why = "Max " + p.max + " trades already open";
        else if (lim > 0 && dayPnl() <= -lim) why = "Daily loss limit reached";
        else if (slUsd < 0.01) why = "Stop loss too small";
        JSONObject o = new JSONObject();
        o.put("t", ep);
        o.put("s", sname);
        o.put("ea", id);
        o.put("side", side);
        o.put("entry", entry);
        o.put("sl", vsl);
        o.put("vsl", vsl);
        o.put("slUsd", slUsd);
        o.put("tpUsd", tpUsd);
        o.put("cnt", 0);
        o.put("streak", 0);
        o.put("lastEp", ep);
        if (!why.isEmpty()) {
            o.put("state", "skipped");
            o.put("note", why);
            addTrade(o);
            return;
        }
        o.put("state", "sent");
        addTrade(o);
        sentAt = System.currentTimeMillis();
        dv.order(side, sym, stake, mult, slUsd, tpUsd);
    }

    /** open trades of this strategy: run the EA exit rules on every candle that closed since, and on the live price */
    void manageOpen(String id, Ea.Ctx k, long[] ea, int L, double curPx) {
        if (dv == null || !dv.trdUp) return;
        double stake = dd(sp.getString("stake", "10"), 10);
        double mult = dd(sp.getString("mult", "100"), 100);
        Ea.P p = Ea.params(sp, id);
        synchronized (LOCK) {
            JSONArray a = trades();
            boolean ch = false;
            for (int q = 0; q < a.length(); q++) {
                JSONObject o = a.optJSONObject(q);
                if (o == null || !id.equals(o.optString("ea")) || !"open".equals(o.optString("state"))) continue;
                long cid = o.optLong("id", 0);
                if (cid == 0 || o.optBoolean("closing", false)) continue;
                Ea.Tr t = new Ea.Tr();
                t.buy = "BUY".equals(o.optString("side"));
                t.entry = o.optDouble("entry", 0);
                t.sl = o.optDouble("vsl", 0);
                t.cnt = o.optInt("cnt", 0);
                t.streak = o.optInt("streak", 0);
                long last = o.optLong("lastEp", 0);
                double ex = Double.NaN;
                for (int j = 0; j <= L && Double.isNaN(ex); j++) {
                    if (ea[j] <= last) continue;
                    ex = Ea.manage(id, t, k, j, p, stake, mult);
                    last = ea[j];
                }
                if (Double.isNaN(ex) && Ea.tickSl(id, t, curPx)) ex = curPx;
                try {
                    o.put("vsl", t.sl);
                    o.put("cnt", t.cnt);
                    o.put("streak", t.streak);
                    o.put("lastEp", last);
                    if (!Double.isNaN(ex)) {
                        o.put("closing", true);
                        o.put("note", "Closed by the " + Ea.name(id) + " exit rule");
                    }
                } catch (Exception e) { }
                ch = true;
                if (!Double.isNaN(ex)) dv.close(cid);
            }
            if (ch) saveTrades(a);
        }
    }

    void check() throws Exception {
        if (sentAt > 0 && System.currentTimeMillis() - sentAt > 30000) onFail("No answer from Deriv");
        final int tf = liveTf();
        final boolean sk = liveSk();
        final String lid = liveId();
        final boolean neu = Ea.isNew(lid);
        final String sym = Ea.sym(sp, lid);
        final CountDownLatch lt = new CountDownLatch(1);
        final String[] res = new String[1];
        final int count = neu ? Ea.liveCount(lid, Ea.params(sp, lid), tf) : sk ? 500 : 400;
        WebSocket ws = cl.newWebSocket(new Request.Builder().url(URL).build(), new WebSocketListener() {
            public void onOpen(WebSocket x, Response r) {
                x.send("{\"ticks_history\":\"" + sym + "\",\"adjust_start_time\":1,\"count\":" + count + ",\"end\":\"latest\",\"granularity\":" + tf + ",\"style\":\"candles\"}");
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
        int n = a.length() - 1;   // the last candle is still forming: leave it out
        if (n < 60) { sp.edit().putString("err", "Too few candles: " + n).apply(); return; }
        double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n];
        long[] ea = new long[n];
        for (int i = 0; i < n; i++) {
            JSONObject k = a.getJSONObject(i);
            o[i] = k.getDouble("open"); h[i] = k.getDouble("high"); l[i] = k.getDouble("low"); c[i] = k.getDouble("close");
            ea[i] = k.getLong("epoch");
        }
        long ep = ea[n - 1];
        double curPx = a.getJSONObject(a.length() - 1).getDouble("close");
        Strat.Ind x = Strat.calc(o, h, l, c);
        int L = n - 1;
        JSONArray fl = new JSONArray();
        boolean fire, buy;
        double entry, sl, tp;
        String info;
        String sname;
        if (neu) {
            sname = Ea.name(lid);
            boolean[] en = Strat.parseOn(sp.getString(lid + "_fon", ""));
            Ea.P ep8 = Ea.params(sp, lid);
            Ea.Ctx k = Ea.ctx(x, ea, tf);
            Ea.St st = new Ea.St();
            Ea.Res r = null;
            for (int i = 21; i <= L; i++) r = Ea.step(lid, k, i, st, ep8, en);
            for (int i = 0; i < Ea.NF; i++) {
                JSONObject q = new JSONObject();
                q.put("n", r.nm[i]); q.put("ok", r.ok[i]); q.put("v", r.dt[i]); q.put("on", i != Ea.ADX || en[i]);
                fl.put(q);
            }
            fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl; tp = Ea.isEa(lid) ? 0 : r.entry + 2 * (r.entry - r.sl);
            if (fire && sp.getLong(lid + "_last", 0) == ep) fire = false;
            if (fire) sp.edit().putLong(lid + "_last", ep).apply();
            info = Ea.symName(sym) + " " + f(c[L]) + "  |  ADX " + f(x.ax[L]) + "  |  open " + openOf(sname) + " of " + ep8.max;
            if (Ea.isEa(lid)) manageOpen(lid, k, ea, L, curPx);   // the six newer strategies leave stop and target to Deriv
        } else if (sk) {
            sname = "SK";
            boolean[] en = Strat.parseOn(sp.getString("sk_fon", ""));
            long day = ep / 86400L;
            boolean traded = sp.getLong("sk_day", -1) == day;
            Sk.Res r = Sk.eval(x, ea, L, en, tf, Sk.hour(sp, "sk_as", 0), Sk.hour(sp, "sk_ae", 7), Sk.hour(sp, "sk_sh", 7), Sk.hour(sp, "sk_eh", 11), Sk.num(sp, "sk_buf", 0.25), traded);
            for (int i = 0; i < Sk.NF; i++) {
                JSONObject q = new JSONObject();
                q.put("n", r.nm[i]); q.put("ok", r.ok[i]); q.put("v", r.dt[i]); q.put("on", en[i]);
                fl.put(q);
            }
            fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl; tp = r.tp; info = r.info;
            if (fire) sp.edit().putLong("sk_day", day).apply();
        } else {
            sname = "EMA + ADX";
            boolean[] en = Strat.parseOn(sp.getString("fon", ""));
            double adxMin = dd(sp.getString(Strat.key("adx", tf), "20"), 20);
            double atrMin = dd(sp.getString(Strat.key("atr", tf), Strat.defAtr(tf)), 1);
            int sh = sp.getInt("sh", 7), eh = sp.getInt("eh", 20);
            int hr = Calendar.getInstance(TimeZone.getTimeZone("UTC")).get(Calendar.HOUR_OF_DAY);
            boolean fresh = sp.getLong("lastT", 0) != ep;
            Strat.Res r = Strat.eval(x, L, en, adxMin, atrMin, sh, eh, hr, fresh);
            for (int i = 0; i < Strat.NF; i++) {
                JSONObject q = new JSONObject();
                q.put("n", r.nm[i]); q.put("ok", r.ok[i]); q.put("v", r.dt[i]); q.put("on", en[i]);
                fl.put(q);
            }
            fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl; tp = r.tp;
            info = "Gold " + f(c[L]) + "  |  Trend " + (r.bull ? "UP" : r.bear ? "DOWN" : "SIDE") + "  |  ADX " + f(x.ax[L]);
            if (fire) sp.edit().putLong("lastT", ep).apply();
        }
        String side = buy ? "BUY" : "SELL";
        if (fire) {
            String msg = side + " @ " + f(entry) + "  SL " + f(sl) + ((neu && Ea.isEa(lid)) ? "" : "  TP " + f(tp)) + "  (" + Strat.tfName(tf) + ")";
            Notification nn = new Notification.Builder(this, "sig").setContentTitle((neu ? Ea.symName(sym).toUpperCase() : "GOLD") + " " + side + " - " + sname).setContentText(msg).setSmallIcon(android.R.drawable.ic_menu_compass).setAutoCancel(true).build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify((int) (ep % 100000), nn);
            if (neu) execNew(lid, side, entry, sl, ep); else execute(sname, side, entry, sl, tp, ep);
        }

        double lim = dd(sp.getString("lim", "30"), 30);
        int openN = openCount();
        double dp = dayPnl();
        String type = sp.getString("acct_type", "");
        boolean conn = dv != null && dv.trdUp;
        String stage = openN > 0 ? "open" : (lim > 0 && dp <= -lim ? "limit" : (fire ? "signal" : "waiting"));
        String note = "";
        if (!type.equals("demo")) note = "Pick the Demo account in the Accounts tab to allow auto trades. Signals only until then.";
        else if (!conn) note = "Connecting to the demo account...";
        JSONObject stt = new JSONObject();
        stt.put("price", c[L]); stt.put("ts", System.currentTimeMillis());
        stt.put("flags", fl); stt.put("stage", stage); stt.put("dir", side); stt.put("tf", tf); stt.put("live", lid); stt.put("info", info);
        stt.put("dayPnl", dp); stt.put("openN", openN); stt.put("conn", conn); stt.put("note", note);
        stt.put("serr", sp.getString("serr", ""));
        sp.edit().putString("state", stt.toString()).putString("err", "").apply();
    }
}
