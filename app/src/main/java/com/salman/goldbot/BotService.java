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
        G.once(sp);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("run", "Bot running", NotificationManager.IMPORTANCE_LOW));
        nm.createNotificationChannel(new NotificationChannel("sig", "Signals", NotificationManager.IMPORTANCE_HIGH));
        Notification n = new Notification.Builder(this, "run").setContentTitle("Gold Bot running").setContentText("Strategies on: " + liveLabel()).setSmallIcon(android.R.drawable.ic_menu_compass).build();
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
                        try { startDv(); } catch (Exception e) { sp.edit().putString("err", String.valueOf(e)).apply(); }
                        if (sentAt > 0 && System.currentTimeMillis() - sentAt > 30000) onFail("No answer from Deriv");
                        ArrayList<String> ls = liveList(sp);
                        // update 13: every strategy that is switched on runs alone, one after the other
                        for (int q = 0; q < ls.size() && BotService.this.run; q++) {
                            String id = ls.get(q);
                            try { checkOne(id); }
                            catch (Exception e) { sp.edit().putString("err_" + id, String.valueOf(e)).apply(); }
                        }
                        try { Thread.sleep(ls.isEmpty() ? 5000 : (fastest(ls) <= 300 ? 20000 : 60000)); } catch (Exception e) { }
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
            for (int i = 0; i < old.length() && i < 399; i++) nw.put(old.opt(i));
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

    /** shared daily result of ALL strategies together: closed trades since midnight India time plus what the open trades show now */
    double dayPnl() {
        double sum = 0;
        long now = System.currentTimeMillis() / 1000L;
        long start = ((now + 19800L) / 86400L) * 86400L - 19800L;
        synchronized (LOCK) {
            JSONArray a = trades();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                String st = o.optString("state");
                if ("closed".equals(st)) { if (o.optLong("closeT", 0) >= start) sum += o.optDouble("profit", 0); }
                else if ("open".equals(st)) sum += o.optDouble("profit", 0);
            }
        }
        return sum;
    }

    static double dd(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    // ------------------------------------------------------------ which strategies are on (update 13)

    static boolean validId(String s) { return Bots.valid(s); }

    static ArrayList<String> liveList(SharedPreferences sp) {
        ArrayList<String> r = new ArrayList<String>();
        String s = sp.getString("lives", null);
        if (s == null) {
            if (sp.getBoolean("run", false)) { String l = sp.getString("live", "ea"); r.add(validId(l) ? l : "ea"); }
            return r;
        }
        String[] p = s.split(",");
        for (int i = 0; i < p.length; i++) { String x = p[i].trim(); if (validId(x) && !r.contains(x)) r.add(x); }
        return r;
    }

    int tfOf(String id) { return Bots.tf(sp, id); }

    int fastest(ArrayList<String> ls) {
        int m = 99999;
        for (int i = 0; i < ls.size(); i++) m = Math.min(m, tfOf(ls.get(i)));
        return m;
    }

    String nameOf(String id) { return Bots.name(id); }

    String liveLabel() {
        ArrayList<String> ls = liveList(sp);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < ls.size(); i++) { if (i > 0) b.append(", "); b.append(nameOf(ls.get(i))); }
        return b.length() == 0 ? "none" : b.toString();
    }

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

    static double r2(double v) { return Math.round(v * 100.0) / 100.0; }

    // ------------------------------------------------------------ place the trade (demo only)

    void place(String id, String side, double entry, double slP, long ep) throws Exception {
        SharedPreferences P = Bots.prefs(sp, id);   // update 16: the settings of this bot
        String bs = Bots.base(id);
        double stake = dd(P.getString("stake", "10"), 10);
        double mult = dd(P.getString("mult", "100"), 100);
        double lim = dd(sp.getString("lim", "30"), 30);
        boolean neu = Ea.isNew(bs), ea3 = Ea.isEa(bs);
        String mode = Ea.exMode(P, bs);
        boolean ownEa = ea3 && mode.equals("own");
        String sname = nameOf(id), sym = Ea.sym(P, bs);
        int maxOpen = neu ? Ea.params(P, bs).max : 0;   // 0 = no limit
        boolean buy = side.equals("BUY");
        double raw = r2(stake * mult * Math.abs(entry - slP) / entry);
        boolean g = Step17.is(bs);
        if (g) ownEa = false;
        double slUsd = neu ? (ownEa ? Ea.safeUsd(bs, stake, mult, entry, slP) : Math.min(r2(stake * Ea.CAP), raw)) : raw;
        double tpUsd = (!ownEa && mode.equals("r12")) ? r2(slUsd * 2.0) : 0;
        double dist = slUsd / (stake * mult) * entry;                 // price distance of the stop Deriv holds
        double derivPx = buy ? entry - dist : entry + dist;
        double tpPx = tpUsd > 0 ? (buy ? entry + 2 * dist : entry - 2 * dist) : 0;
        double vsl = ownEa ? slP : derivPx;
        if (g && mode.equals("own")) { tpUsd = r2(stake * mult * G.cfg(sp, P, bs).tp / entry); tpPx = buy ? entry + G.cfg(sp, P, bs).tp : entry - G.cfg(sp, P, bs).tp; }
        else if (g) vsl = slP;
        String type = sp.getString("acct_type", "");
        String why = "";
        if (!type.equals("demo")) why = "No demo account selected (Accounts tab)";
        else if (dv == null || !dv.trdUp) why = "Not connected to the demo account yet";
        else if (maxOpen > 0 && openOf(sname) >= maxOpen) why = maxOpen == 1 ? "A trade is already open" : "Max " + maxOpen + " trades already open";
        else if (lim > 0 && dayPnl() <= -lim) why = "Daily loss limit reached (all strategies together)";
        else if (!neu && slUsd > stake) why = "Stop loss $" + f(slUsd) + " is bigger than the stake";
        else if (slUsd < 0.01) why = "Stop loss too small";
        JSONObject o = new JSONObject();
        o.put("t", ep);
        o.put("s", sname);
        o.put("sid", id);
        if (neu) o.put("ea", id);
        o.put("sym", sym);
        o.put("side", side);
        o.put("entry", entry);
        o.put("sl", vsl);
        o.put("vsl", vsl);
        o.put("slP", derivPx);
        o.put("tp", tpPx);
        o.put("slUsd", slUsd);
        o.put("tpUsd", tpUsd);
        o.put("ex", mode);
        o.put("stake", stake);
        o.put("mult", mult);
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
        o.put("openT", System.currentTimeMillis() / 1000L);
        addTrade(o);
        sentAt = System.currentTimeMillis();
        dv.order(side, sym, stake, mult, slUsd, tpUsd);
        // one order at a time: wait for Deriv's answer so two strategies never mix up their contracts
        long w = System.currentTimeMillis();
        while (sentAt > 0 && System.currentTimeMillis() - w < 12000) { try { Thread.sleep(150); } catch (Exception e) { break; } }
    }

    /** open trades of this strategy: run the EA exit rules on every candle that closed since, and on the live price */
    void manageOpen(String id, Ea.Ctx k, long[] ea, int L, double curPx) {
        if (dv == null || !dv.trdUp) return;
        SharedPreferences P = Bots.prefs(sp, id);
        String bs = Bots.base(id);
        double stake = dd(P.getString("stake", "10"), 10);
        double mult = dd(P.getString("mult", "100"), 100);
        Ea.P p = Ea.params(P, bs);
        synchronized (LOCK) {
            JSONArray a = trades();
            boolean ch = false;
            for (int q = 0; q < a.length(); q++) {
                JSONObject o = a.optJSONObject(q);
                if (o == null || !id.equals(o.optString("ea")) || !"open".equals(o.optString("state")) || !"own".equals(o.optString("ex", "own"))) continue;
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
                    ex = Ea.manage(bs, t, k, j, p, stake, mult);
                    last = ea[j];
                }
                if (Double.isNaN(ex) && Ea.tickSl(bs, t, curPx)) ex = curPx;
                try {
                    o.put("vsl", t.sl);
                    o.put("cnt", t.cnt);
                    o.put("streak", t.streak);
                    o.put("lastEp", last);
                    if (!Double.isNaN(ex)) {
                        o.put("closing", true);
                        o.put("note", "Closed by the " + Bots.name(id) + " exit rule");
                    }
                } catch (Exception e) { }
                ch = true;
                if (!Double.isNaN(ex)) dv.close(cid);
            }
            if (ch) saveTrades(a);
        }
    }

    /** update 13: trailing stop and 3 candle exit for open trades of ANY strategy (the app closes the trade at market) */
    void manageGen(String id, double[] o, double[] h, double[] l, double[] c, long[] ea, int L, double curPx) {
        if (Step17.is(Bots.base(id))) { G.manage(this, id, o, h, l, c, ea, L, curPx); return; }
        if (dv == null || !dv.trdUp) return;
        SharedPreferences P = Bots.prefs(sp, id);
        double stake = dd(P.getString("stake", "10"), 10);
        double mult = dd(P.getString("mult", "100"), 100);
        synchronized (LOCK) {
            JSONArray a = trades();
            boolean ch = false;
            for (int q = 0; q < a.length(); q++) {
                JSONObject r = a.optJSONObject(q);
                if (r == null || !"open".equals(r.optString("state")) || !id.equals(r.optString("sid"))) continue;
                String mode = r.optString("ex", "own");
                boolean trail = mode.equals("trail"), c3 = mode.equals("c3"), tc3 = mode.equals("tc3");
                if (!trail && !c3 && !tc3) continue;
                boolean viaSl = false;
                long cid = r.optLong("id", 0);
                if (cid == 0 || r.optBoolean("closing", false)) continue;
                Ea.Tr t = new Ea.Tr();
                t.buy = "BUY".equals(r.optString("side"));
                t.entry = r.optDouble("entry", 0);
                t.sl = r.optDouble("vsl", 0);
                t.streak = r.optInt("streak", 0);
                t.trOn = r.optBoolean("trOn", false);
                long last = r.optLong("lastEp", 0);
                double ex = Double.NaN;
                for (int j = 0; j <= L && Double.isNaN(ex); j++) {
                    if (ea[j] <= last) continue;
                    if (trail || tc3) {
                        boolean slHit = t.buy ? l[j] <= t.sl : h[j] >= t.sl;
                        if (slHit) { ex = t.sl; viaSl = true; }
                        else {
                            if (tc3) {   // update 18/19: Trail + 3 Candle - trailing stop and the count both start once the trade is in profit
                                boolean same = t.buy ? c[j] > o[j] : c[j] < o[j];
                                boolean prof = Ea.plAt(t, c[j], stake, mult) > 0;
                                if (prof) t.trOn = true;
                                if (t.trOn && j >= 2) {
                                    double nl = t.buy ? Math.min(l[j], Math.min(l[j - 1], l[j - 2])) : Math.max(h[j], Math.max(h[j - 1], h[j - 2]));
                                    if (t.buy ? nl > t.sl : nl < t.sl) t.sl = nl;
                                }
                                t.streak = (prof && same) ? t.streak + 1 : 0;
                                if (t.streak >= 3) ex = c[j];
                            } else if (j >= 2) {
                                double nl = t.buy ? Math.min(l[j], Math.min(l[j - 1], l[j - 2])) : Math.max(h[j], Math.max(h[j - 1], h[j - 2]));
                                if (t.buy ? nl > t.sl : nl < t.sl) t.sl = nl;
                            }
                        }
                    } else {
                        boolean same = t.buy ? c[j] > o[j] : c[j] < o[j];
                        t.streak = same ? t.streak + 1 : 0;
                        if (t.streak >= 3) {
                            if (Ea.plAt(t, c[j], stake, mult) > 0) ex = c[j]; else t.streak = 0;
                        }
                    }
                    last = ea[j];
                }
                if (Double.isNaN(ex) && (trail || tc3) && (t.buy ? curPx <= t.sl : curPx >= t.sl)) { ex = curPx; viaSl = true; }
                try {
                    r.put("vsl", t.sl);
                    r.put("streak", t.streak);
                    r.put("trOn", t.trOn);
                    r.put("lastEp", last);
                    if (!Double.isNaN(ex)) {
                        r.put("closing", true);
                        r.put("note", (trail || (tc3 && viaSl)) ? "Closed by the trailing stop" : tc3 ? "Closed after 3 candles in a row in profit" : "Closed after 3 candles in a row");
                    }
                } catch (Exception e) { }
                ch = true;
                if (!Double.isNaN(ex)) dv.close(cid);
            }
            if (ch) saveTrades(a);
        }
    }

    void checkOne(final String lid) throws Exception {
        final int tf = tfOf(lid);
        final String bs = Bots.base(lid);                     // update 16: strategy of this bot
        final SharedPreferences P = Bots.prefs(sp, lid);      // and its own settings
        final boolean sk = bs.equals("sk");
        final boolean neu = Ea.isNew(bs);
        final String sym = Ea.sym(P, bs);
        final CountDownLatch lt = new CountDownLatch(1);
        final String[] res = new String[1];
        final int count = Step17.is(bs) ? 5000 : neu ? Ea.liveCount(bs, Ea.params(P, bs), tf) : sk ? 500 : 400;
        WebSocket ws = cl.newWebSocket(new Request.Builder().url(URL).build(), new WebSocketListener() {
            public void onOpen(WebSocket x, Response r) {
                x.send("{\"ticks_history\":\"" + sym + "\",\"adjust_start_time\":1,\"count\":" + count + ",\"end\":\"latest\",\"granularity\":" + tf + ",\"style\":\"candles\"}");
            }
            public void onMessage(WebSocket x, String m) { res[0] = m; lt.countDown(); }
            public void onFailure(WebSocket x, Throwable e, Response r) { res[0] = "ERR " + e; lt.countDown(); }
        });
        lt.await(20, TimeUnit.SECONDS);
        ws.close(1000, null);
        if (res[0] == null || res[0].startsWith("ERR")) { sp.edit().putString("err_" + lid, String.valueOf(res[0])).apply(); return; }
        JSONObject j = new JSONObject(res[0]);
        if (!j.has("candles")) { sp.edit().putString("err_" + lid, res[0]).apply(); return; }
        JSONArray a = j.getJSONArray("candles");
        int n = a.length() - 1;   // the last candle is still forming: leave it out
        if (n < 60) { sp.edit().putString("err_" + lid, "Too few candles: " + n).apply(); return; }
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
        if (Step17.is(bs)) {
            sname = Bots.name(lid);
            Step17.Result r = Step17.run(bs.charAt(1) - '1', G.cfg(sp, P, bs), G.smooth(sp), o, h, l, c, ea);
            Step17.Trade t = r.open;
            fire = t != null && t.start == L && P.getLong(bs + "_last", 0) != ep;
            if (fire) P.edit().putLong(bs + "_last", ep).apply();
            buy = t != null && t.side == 1; entry = c[L]; sl = t != null ? t.sl : c[L]; tp = buy ? entry + G.cfg(sp, P, bs).tp : entry - G.cfg(sp, P, bs).tp;
            String tl = r.trend[L] == 1 ? "UP" : r.trend[L] == -1 ? "DOWN" : "NEUTRAL";
            info = Ea.symName(sym) + " " + f(c[L]) + "  |  Trend " + tl;
            String[] nm = {"Trend line", "Indicator trade open", "Entry on last candle"};
            boolean[] ok = {r.trend[L] != 0, t != null, t != null && t.start == L};
            for (int i = 0; i < 3; i++) { JSONObject q = new JSONObject(); q.put("n", nm[i]); q.put("ok", ok[i]); q.put("v", i == 0 ? tl : ""); q.put("on", true); fl.put(q); }
        } else if (neu) {
            sname = Bots.name(lid);
            boolean[] en = Strat.parseOn(P.getString(bs + "_fon", ""));
            Ea.P ep8 = Ea.params(P, bs);
            Ea.Ctx k = Ea.ctx(x, ea, tf);
            Ea.St st = new Ea.St();
            Ea.Res r = null;
            for (int i = 21; i <= L; i++) r = Ea.step(bs, k, i, st, ep8, en);
            for (int i = 0; i < Ea.NF; i++) {
                JSONObject q = new JSONObject();
                q.put("n", r.nm[i]); q.put("ok", r.ok[i]); q.put("v", r.dt[i]); q.put("on", i != Ea.ADX || en[i]);
                fl.put(q);
            }
            fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl; tp = Ea.isEa(bs) ? 0 : r.entry + 2 * (r.entry - r.sl);
            if (fire && P.getLong(bs + "_last", 0) == ep) fire = false;
            if (fire) P.edit().putLong(bs + "_last", ep).apply();
            info = Ea.symName(sym) + " " + f(c[L]) + "  |  ADX " + f(x.ax[L]) + "  |  open " + openOf(sname) + (ep8.max > 0 ? " of " + ep8.max : " (no limit)");
            if (Ea.isEa(bs)) manageOpen(lid, k, ea, L, curPx);   // the EA exit rules (only for trades whose exit is "own")
        } else if (sk) {
            sname = Bots.name(lid);
            boolean[] en = Strat.parseOn(P.getString("sk_fon", ""));
            long day = ep / 86400L;
            boolean traded = P.getLong("sk_day", -1) == day;
            Sk.Res r = Sk.eval(x, ea, L, en, tf, Sk.hour(P, "sk_as", 0), Sk.hour(P, "sk_ae", 7), Sk.hour(P, "sk_sh", 7), Sk.hour(P, "sk_eh", 11), Sk.num(P, "sk_buf", 0.25), traded);
            for (int i = 0; i < Sk.NF; i++) {
                JSONObject q = new JSONObject();
                q.put("n", r.nm[i]); q.put("ok", r.ok[i]); q.put("v", r.dt[i]); q.put("on", en[i]);
                fl.put(q);
            }
            fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl; tp = r.tp; info = r.info;
            if (fire) P.edit().putLong("sk_day", day).apply();
        } else {
            sname = Bots.name(lid);
            boolean[] en = Strat.parseOn(P.getString("fon", ""));
            double adxMin = dd(P.getString(Strat.key("adx", tf), "20"), 20);
            double atrMin = dd(P.getString(Strat.key("atr", tf), Strat.defAtr(tf)), 1);
            int sh = P.getInt("sh", 7), eh = P.getInt("eh", 20);
            int hr = Calendar.getInstance(TimeZone.getTimeZone("UTC")).get(Calendar.HOUR_OF_DAY);
            boolean fresh = P.getLong("lastT", 0) != ep;
            Strat.Res r = Strat.eval(x, L, en, adxMin, atrMin, sh, eh, hr, fresh);
            for (int i = 0; i < Strat.NF; i++) {
                JSONObject q = new JSONObject();
                q.put("n", r.nm[i]); q.put("ok", r.ok[i]); q.put("v", r.dt[i]); q.put("on", en[i]);
                fl.put(q);
            }
            fire = r.fire; buy = r.buy; entry = r.entry; sl = r.sl; tp = r.tp;
            info = "Gold " + f(c[L]) + "  |  Trend " + (r.bull ? "UP" : r.bear ? "DOWN" : "SIDE") + "  |  ADX " + f(x.ax[L]);
            if (fire) P.edit().putLong("lastT", ep).apply();
        }
        manageGen(lid, o, h, l, c, ea, L, curPx);
        if (fire && !Step17.is(bs) && P.getBoolean(bs + "_cc", false) && !(buy ? c[L] > o[L] : c[L] < o[L])) {   // update 18: the signal candle must close in the signal direction
            fire = false;
            if (sk) P.edit().putLong("sk_day", -1).apply();   // SK: the day is not used up
            info = info + "  |  Signal skipped: last candle not " + (buy ? "green" : "red");
        }
        if (fire && !Step17.is(bs) && P.getBoolean(bs + "_rev", false)) {   // update 17: Reverse Logic of this strategy - BUY becomes SELL and SELL becomes BUY, stop on the other side of the entry
            buy = !buy;
            sl = 2 * entry - sl;
            tp = 2 * entry - tp;
        }
        String side = buy ? "BUY" : "SELL";
        if (fire) {
            String msg = side + " @ " + f(entry) + "  SL " + f(sl) + ((neu && Ea.isEa(bs)) ? "" : "  TP " + f(tp)) + "  (" + Strat.tfName(tf) + ")";
            Notification nn = new Notification.Builder(this, "sig").setContentTitle((neu ? Ea.symName(sym).toUpperCase() : "GOLD") + " " + side + " - " + sname).setContentText(msg).setSmallIcon(android.R.drawable.ic_menu_compass).setAutoCancel(true).build();
            ((NotificationManager) getSystemService(NOTIFICATION_SERVICE)).notify((int) (ep % 100000), nn);
            place(lid, side, entry, sl, ep);
        }

        double lim = dd(sp.getString("lim", "30"), 30);
        int openN = openOf(sname);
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
        sp.edit().putString("st_" + lid, stt.toString()).putString("state", stt.toString()).putString("err_" + lid, "").apply();
    }
}
