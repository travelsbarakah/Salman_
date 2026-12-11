package com.salman.goldbot;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public class Deriv {
    public interface Out { void emit(String ch, String json); }

    static final String PUB = "wss://api.derivws.com/trading/v1/options/ws/public";
    static final String REST = "https://api.derivws.com";

    final Out out;
    final OkHttpClient cl = new OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).build();
    final OkHttpClient rest = new OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build();

    WebSocket pub, trd;
    int pubGen = 0, trdGen = 0, retry = 0, reqN = 100;
    volatile boolean trdUp = false, wantTrade = false;
    String sym = "frxXAUUSD";
    int gran = 60;
    String appId = "", pat = "", acctId = "", acctType = "", cur = "USD";
    final Map<Integer, JSONObject> pend = new HashMap<Integer, JSONObject>();

    public Deriv(Out o) { out = o; }

    // update 22: broker costs. Commission is read from Deriv's own quote and kept by Cost.
    static android.content.SharedPreferences costSp;
    final Map<Integer, JSONObject> quotes = new HashMap<Integer, JSONObject>();

    static double numOf(Object v) {
        if (v == null || v == JSONObject.NULL) return Double.NaN;
        if (v instanceof Number) return ((Number) v).doubleValue();
        try { return Double.parseDouble(String.valueOf(v).trim()); } catch (Exception e) { return Double.NaN; }
    }

    /** asks Deriv for a price quote only (no buy) to read the commission */
    public void quote(String symbol, double stake, double mult) {
        if (!ready()) return;
        try {
            JSONObject p = new JSONObject();
            int id = nextId();
            p.put("proposal", 1);
            p.put("amount", num(stake));
            p.put("basis", "stake");
            p.put("contract_type", "MULTUP");
            p.put("currency", cur);
            p.put("multiplier", num(mult));
            p.put("underlying_symbol", clean(symbol));
            p.put("req_id", id);
            JSONObject q = new JSONObject();
            q.put("sym", symbol);
            q.put("stake", stake);
            q.put("mult", mult);
            synchronized (quotes) { quotes.put(Integer.valueOf(id), q); }
            trd.send(p.toString());
        } catch (Exception e) {
            out.emit("err", "Quote error: " + e.getMessage());
        }
    }

    void onQuote(JSONObject qd, JSONObject m) {
        try {
            JSONObject o = new JSONObject();
            o.put("sym", qd.getString("sym"));
            o.put("stake", qd.getDouble("stake"));
            o.put("mult", qd.getDouble("mult"));
            JSONObject er = m.optJSONObject("error"), pr = m.optJSONObject("proposal");
            if (er != null || pr == null) {
                o.put("ok", false);
                o.put("err", er != null ? er.optString("message", "Deriv refused the quote") : "No answer from Deriv");
            } else {
                double comm = numOf(pr.opt("commission"));
                if (Double.isNaN(comm)) { o.put("ok", false); o.put("err", "Deriv sent no commission for this quote"); }
                else {
                    o.put("ok", true);
                    o.put("commission", comm);
                    double ask = numOf(pr.opt("ask_price"));
                    if (!Double.isNaN(ask)) o.put("ask", ask);
                    Cost.learn(costSp, qd.getString("sym"), qd.getDouble("mult"), qd.getDouble("stake"), comm);
                }
            }
            out.emit("cost", o.toString());
        } catch (Exception e) {
            out.emit("err", "Quote error: " + e.getMessage());
        }
    }

    public void setCreds(String app, String token) {
        appId = app == null ? "" : app.trim();
        pat = token == null ? "" : token.trim();
    }

    static String clean(String s) { return s == null ? "" : s.replaceAll("[^A-Za-z0-9_]", ""); }

    static String brief(String s) {
        if (s == null) return "";
        s = s.replace("\n", " ");
        return s.length() > 180 ? s.substring(0, 180) : s;
    }

    static Object num(double v) {
        if (v == Math.floor(v) && Math.abs(v) < 1e12) return Long.valueOf((long) v);
        return Double.valueOf(v);
    }

    synchronized int nextId() { return ++reqN; }

    // ---------------------------------------------------------------- chart (public, no login)

    public synchronized void chart(String s, int g) {
        sym = clean(s);
        gran = g;
        openPub();
    }

    String histReq() {
        return "{\"ticks_history\":\"" + sym + "\",\"style\":\"candles\",\"granularity\":" + gran
                + ",\"count\":150,\"end\":\"latest\",\"subscribe\":1}";
    }

    synchronized void openPub() {
        final int gen = ++pubGen;
        if (pub != null) {
            try { pub.close(1000, null); } catch (Exception e) { }
        }
        pub = cl.newWebSocket(new Request.Builder().url(PUB).build(), new WebSocketListener() {
            @Override public void onOpen(WebSocket x, Response r) {
                if (gen == pubGen) x.send(histReq());
            }
            @Override public void onMessage(WebSocket x, String t) {
                if (gen == pubGen) out.emit("pub", t);
            }
            @Override public void onClosed(WebSocket x, int c, String r) { pubLost(gen); }
            @Override public void onFailure(WebSocket x, Throwable e, Response r) { pubLost(gen); }
        });
    }

    void pubLost(final int gen) {
        if (gen != pubGen) return;
        out.emit("status", "chart|down");
        new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(3000); } catch (Exception e) { }
                synchronized (Deriv.this) {
                    if (gen == pubGen) openPub();
                }
            }
        }).start();
    }

    // ---------------------------------------------------------------- login (list accounts)

    public void login(String app, String token) {
        appId = app == null ? "" : app.trim();
        pat = token == null ? "" : token.trim();
        if (appId.isEmpty() || pat.isEmpty()) {
            out.emit("err", "Type the App ID and the token in Settings first");
            return;
        }
        new Thread(new Runnable() {
            public void run() {
                try {
                    Request r = new Request.Builder().url(REST + "/trading/v1/options/accounts")
                            .header("Authorization", "Bearer " + pat)
                            .header("Deriv-App-ID", appId).build();
                    Response res = rest.newCall(r).execute();
                    String body = res.body() == null ? "" : res.body().string();
                    if (!res.isSuccessful()) {
                        out.emit("err", "Login failed (" + res.code() + "). " + brief(body));
                        return;
                    }
                    Object top = new JSONTokener(body).nextValue();
                    Object d = top;
                    if (top instanceof JSONObject) {
                        JSONObject jo = (JSONObject) top;
                        d = jo.has("data") ? jo.get("data") : jo;
                    }
                    if (d instanceof JSONObject && ((JSONObject) d).has("accounts")) {
                        d = ((JSONObject) d).get("accounts");
                    }
                    JSONArray arr = new JSONArray();
                    if (d instanceof JSONArray) arr = (JSONArray) d;
                    else if (d instanceof JSONObject) arr.put(d);
                    out.emit("accounts", arr.toString());
                } catch (Exception e) {
                    out.emit("err", "Login error: " + e.getMessage());
                }
            }
        }).start();
    }

    // ---------------------------------------------------------------- trading socket (OTP)

    public synchronized void useAccount(String id, String type, String currency) {
        acctId = clean(id);
        acctType = type == null ? "" : type;
        cur = (currency == null || currency.isEmpty()) ? "USD" : currency;
        wantTrade = true;
        retry = 0;
        openTrade();
    }

    synchronized void openTrade() {
        final int gen = ++trdGen;
        trdUp = false;
        if (trd != null) {
            try { trd.close(1000, null); } catch (Exception e) { }
            trd = null;
        }
        final String id = acctId, type = acctType, a = appId, p = pat;
        out.emit("status", "trade|connecting");
        new Thread(new Runnable() {
            public void run() {
                try {
                    Request r = new Request.Builder()
                            .url(REST + "/trading/v1/options/accounts/" + id + "/otp")
                            .header("Authorization", "Bearer " + p)
                            .header("Deriv-App-ID", a)
                            .post(RequestBody.create(new byte[0], (MediaType) null)).build();
                    Response res = rest.newCall(r).execute();
                    String body = res.body() == null ? "" : res.body().string();
                    if (!res.isSuccessful()) {
                        out.emit("err", "Could not open the account (" + res.code() + "). " + brief(body));
                        tradeLost(gen);
                        return;
                    }
                    JSONObject j = new JSONObject(body);
                    JSONObject d = j.has("data") ? j.getJSONObject("data") : j;
                    String url = d.getString("url");
                    if (type.equals("demo") && url.indexOf("/ws/demo") < 0) {
                        out.emit("err", "Safety stop: the demo account gave a non-demo link");
                        wantTrade = false;
                        return;
                    }
                    if (type.equals("real") && url.indexOf("/ws/real") < 0) {
                        out.emit("err", "Safety stop: the real account gave a non-real link");
                        wantTrade = false;
                        return;
                    }
                    synchronized (Deriv.this) {
                        if (gen != trdGen) return;
                        trd = cl.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
                            @Override public void onOpen(WebSocket x, Response rr) {
                                if (gen != trdGen) return;
                                trdUp = true;
                                retry = 0;
                                x.send("{\"balance\":1,\"subscribe\":1}");
                                x.send("{\"proposal_open_contract\":1,\"subscribe\":1}");
                                out.emit("status", "trade|up|" + type);
                            }
                            @Override public void onMessage(WebSocket x, String t) {
                                if (gen == trdGen) handleTrade(x, t);
                            }
                            @Override public void onClosed(WebSocket x, int c, String rr) { tradeLost(gen); }
                            @Override public void onFailure(WebSocket x, Throwable e, Response rr) { tradeLost(gen); }
                        });
                    }
                } catch (Exception e) {
                    out.emit("err", "Connect error: " + e.getMessage());
                    tradeLost(gen);
                }
            }
        }).start();
    }

    void tradeLost(final int gen) {
        if (!wantTrade || gen != trdGen) return;
        trdUp = false;
        out.emit("status", "trade|down");
        retry++;
        if (retry > 8) {
            wantTrade = false;
            out.emit("err", "Stopped retrying. Tap the account again to reconnect.");
            return;
        }
        final long wait = Math.min(3000L * retry, 15000L);
        new Thread(new Runnable() {
            public void run() {
                try { Thread.sleep(wait); } catch (Exception e) { }
                synchronized (Deriv.this) {
                    if (wantTrade && gen == trdGen) openTrade();
                }
            }
        }).start();
    }

    void handleTrade(WebSocket x, String t) {
        try {
            JSONObject m = new JSONObject(t);
            String mt = m.optString("msg_type", "");
            int rid = m.optInt("req_id", 0);
            JSONObject qd = null;
            if (rid > 0) synchronized (quotes) { qd = quotes.remove(Integer.valueOf(rid)); }
            if (qd != null) { onQuote(qd, m); return; }
            if (mt.equals("proposal") && rid > 0) {
                JSONObject pr = m.optJSONObject("proposal");
                JSONObject pd;
                synchronized (pend) { pd = pend.remove(Integer.valueOf(rid)); }
                if (pr != null && pd != null && m.optJSONObject("error") == null) {
                    double cm = numOf(pr.opt("commission"));      // update 22: every real order also teaches the commission
                    if (!Double.isNaN(cm)) Cost.learn(costSp, pd.optString("underlying_symbol", ""), pd.optDouble("multiplier", 0), pd.optDouble("amount", 0), cm);
                    JSONObject b = new JSONObject();
                    b.put("buy", pr.getString("id"));
                    b.put("price", pr.getDouble("ask_price"));
                    b.put("req_id", nextId());
                    x.send(b.toString());
                    return;
                }
            }
            if (mt.equals("buy")) {
                JSONObject by = m.optJSONObject("buy");
                if (by != null && by.has("contract_id")) {
                    x.send("{\"proposal_open_contract\":1,\"contract_id\":" + by.getLong("contract_id") + ",\"subscribe\":1}");
                }
            }
            if (rid > 0) {
                synchronized (pend) { pend.remove(Integer.valueOf(rid)); }
            }
            out.emit("trd", t);
        } catch (Exception e) {
            out.emit("err", "Reply error: " + e.getMessage());
        }
    }

    boolean ready() {
        if (trd == null || !trdUp) {
            out.emit("err", "Not connected to an account yet");
            return false;
        }
        return true;
    }

    public void order(String side, String symbol, double stake, double mult, double sl, double tp) {
        if (!ready()) return;
        try {
            JSONObject p = new JSONObject();
            int id = nextId();
            p.put("proposal", 1);
            p.put("amount", num(stake));
            p.put("basis", "stake");
            p.put("contract_type", side.equals("BUY") ? "MULTUP" : "MULTDOWN");
            p.put("currency", cur);
            p.put("multiplier", num(mult));
            p.put("underlying_symbol", clean(symbol));
            if (sl > 0 || tp > 0) {
                JSONObject lo = new JSONObject();
                if (sl > 0) lo.put("stop_loss", num(sl));
                if (tp > 0) lo.put("take_profit", num(tp));
                p.put("limit_order", lo);
            }
            p.put("req_id", id);
            synchronized (pend) { pend.put(Integer.valueOf(id), p); }
            trd.send(p.toString());
        } catch (Exception e) {
            out.emit("err", "Order error: " + e.getMessage());
        }
    }

    public void close(long contractId) {
        if (!ready()) return;
        trd.send("{\"sell\":" + contractId + ",\"price\":0,\"req_id\":" + nextId() + "}");
    }

    // blank = keep as it is, 0 = remove, number = set (money amounts)
    public void edit(long contractId, String sl, String tp) {
        if (!ready()) return;
        try {
            JSONObject lo = new JSONObject();
            if (sl != null && !sl.trim().isEmpty()) {
                double v = Double.parseDouble(sl.trim());
                lo.put("stop_loss", v > 0 ? num(v) : JSONObject.NULL);
            }
            if (tp != null && !tp.trim().isEmpty()) {
                double v = Double.parseDouble(tp.trim());
                lo.put("take_profit", v > 0 ? num(v) : JSONObject.NULL);
            }
            if (lo.length() == 0) {
                out.emit("err", "Nothing to change");
                return;
            }
            JSONObject m = new JSONObject();
            m.put("contract_update", 1);
            m.put("contract_id", contractId);
            m.put("limit_order", lo);
            m.put("req_id", nextId());
            trd.send(m.toString());
        } catch (Exception e) {
            out.emit("err", "Edit error: " + e.getMessage());
        }
    }

    public void history() {
        if (!ready()) return;
        trd.send("{\"profit_table\":1,\"description\":1,\"limit\":50,\"sort\":\"DESC\",\"req_id\":" + nextId() + "}");
    }

    public synchronized void shutdown() {
        wantTrade = false;
        pubGen++;
        trdGen++;
        try { if (pub != null) pub.close(1000, null); } catch (Exception e) { }
        try { if (trd != null) trd.close(1000, null); } catch (Exception e) { }
    }
}
