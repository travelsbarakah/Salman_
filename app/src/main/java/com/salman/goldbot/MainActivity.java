package com.salman.goldbot;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.Manifest;
import android.content.pm.PackageInfo;
import android.net.Uri;
import androidx.core.content.FileProvider;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

public class MainActivity extends Activity {
    WebView w;
    SharedPreferences sp;
    Deriv dv;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences("bot", 0);
        Deriv.costSp = sp;
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
        w = new WebView(this);
        w.getSettings().setJavaScriptEnabled(true);
        w.getSettings().setDomStorageEnabled(true);
        w.setWebChromeClient(new WebChromeClient());
        dv = new Deriv(new Deriv.Out() {
            public void emit(String ch, String json) { js(ch, json); }
        });
        w.addJavascriptInterface(new Br(), "Bot");
        w.loadUrl("file:///android_asset/index.html");
        setContentView(w);
        if (sp.getBoolean("run", false)) startSvc();
    }

    void js(String ch, String json) {
        final String code = "window.onEv&&onEv(" + JSONObject.quote(ch) + "," + JSONObject.quote(json) + ")";
        runOnUiThread(new Runnable() {
            public void run() { w.evaluateJavascript(code, null); }
        });
    }

    @Override
    protected void onDestroy() {
        if (dv != null) dv.shutdown();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // update 14: Back goes to the previous page of the app; only when there is none does the app move to the background
        w.evaluateJavascript("window.goBack?String(goBack()):'false'", new ValueCallback<String>() {
            public void onReceiveValue(String v) { if (v == null || !v.contains("true")) moveTaskToBack(true); }
        });
    }

    void startSvc() {
        Intent i = new Intent(this, BotService.class);
        startForegroundService(i);
    }

    // ---- self update (GitHub release "latest")
    static final String REL_API = "https://api.github.com/repos/travelsbarakah/Salman_/releases/tags/latest";
    static final String APK_URL = "https://github.com/travelsbarakah/Salman_/releases/download/latest/GoldBot.apk";
    OkHttpClient http = new OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).followRedirects(true).build();
    volatile boolean updBusy = false;

    long myCode() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception e) { return 0; }
    }
    String myName() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "?"; }
    }
    void upd(String status, String msg, long latest) {
        try {
            JSONObject o = new JSONObject();
            o.put("status", status);
            o.put("msg", msg);
            o.put("current", myCode());
            o.put("name", myName());
            o.put("latest", latest);
            js("upd", o.toString());
        } catch (Exception e) { }
    }
    void checkUpdate() {
        new Thread(new Runnable() { public void run() {
            try {
                Request rq = new Request.Builder().url(REL_API).header("Accept", "application/vnd.github+json").build();
                Response r = http.newCall(rq).execute();
                String body = r.body() == null ? "" : r.body().string();
                if (!r.isSuccessful()) { upd("error", "Could not check (HTTP " + r.code() + "). The repo may be private or the release is missing.", 0); return; }
                String notes = new JSONObject(body).optString("body", "");
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("versionCode=(\\d+)").matcher(notes);
                if (!m.find()) { upd("error", "Release has no version number yet. Run one more build.", 0); return; }
                long latest = Long.parseLong(m.group(1));
                if (latest > myCode()) upd("new", "New version available", latest);
                else upd("same", "You have the latest version", latest);
            } catch (Exception e) { upd("error", "Check failed: " + e.getMessage(), 0); }
        } }).start();
    }
    void installUpdate() {
        if (updBusy) return;
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            upd("perm", "Allow 'Install unknown apps' for Gold Bot, come back, and tap Update again", 0);
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
            return;
        }
        updBusy = true;
        new Thread(new Runnable() { public void run() {
            try {
                File dir = new File(getCacheDir(), "updates");
                dir.mkdirs();
                File f = new File(dir, "GoldBot.apk");
                if (f.exists()) f.delete();
                Response r = http.newCall(new Request.Builder().url(APK_URL).build()).execute();
                if (!r.isSuccessful() || r.body() == null) { upd("error", "Download failed (HTTP " + r.code() + ")", 0); return; }
                long total = r.body().contentLength(), got = 0, lastPct = -1;
                InputStream in = r.body().byteStream();
                FileOutputStream out = new FileOutputStream(f);
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    got += n;
                    if (total > 0) {
                        long pct = got * 100 / total;
                        if (pct != lastPct && pct % 5 == 0) { lastPct = pct; upd("dl", "Downloading " + pct + "%", 0); }
                    }
                }
                out.close(); in.close();
                if (f.length() < 100000) { upd("error", "Downloaded file looks wrong", 0); return; }
                Uri u = FileProvider.getUriForFile(MainActivity.this, "com.salman.goldbot.fp", f);
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(u, "application/vnd.android.package-archive");
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                upd("dl", "Opening installer...", 0);
                startActivity(i);
            } catch (Exception e) { upd("error", "Update failed: " + e.getMessage(), 0); }
            finally { updBusy = false; }
        } }).start();
    }

    static double d(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    class Br {
        // ---- signal screener (from version 1)
        @JavascriptInterface public String state() { return sp.getString("state", "{}"); }
        @JavascriptInterface public String sigs() { return sp.getString("sigs", "[]"); }
        @JavascriptInterface public String err() { return sp.getString("err", ""); }
        @JavascriptInterface public boolean running() { return sp.getBoolean("run", false); }
        @JavascriptInterface public void start() { sp.edit().putBoolean("run", true).apply(); startSvc(); }
        @JavascriptInterface public void stop() {
            sp.edit().putBoolean("run", false).apply();
            stopService(new Intent(MainActivity.this, BotService.class));
        }
        @JavascriptInterface public String cfg() {
            return sp.getString("adx", "20") + "," + sp.getString("atr", "1") + "," + sp.getInt("sh", 7) + "," + sp.getInt("eh", 20);
        }
        @JavascriptInterface public void save(String a, String b, int c, int dd) {
            sp.edit().putString("adx", a).putString("atr", b).putInt("sh", c).putInt("eh", dd).apply();
        }
        @JavascriptInterface public void battery() {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        }

        // ---- Deriv connection (token never goes back to the page)
        @JavascriptInterface public String creds() {
            try {
                JSONObject o = new JSONObject();
                o.put("appId", sp.getString("appid", ""));
                o.put("hasToken", sp.getString("pat", "").length() > 0);
                return o.toString();
            } catch (Exception e) { return "{}"; }
        }
        @JavascriptInterface public void saveCreds(String appId, String token) {
            SharedPreferences.Editor e = sp.edit();
            e.putString("appid", appId == null ? "" : appId.trim());
            if (token != null && token.trim().length() > 0) e.putString("pat", token.trim());
            e.apply();
        }
        // update 28: the account saved last time (the page picks the first Demo account when there is none), and the start-on-boot switch
        @JavascriptInterface public String savedAcct() { return sp.getString("acct_id", ""); }
        @JavascriptInterface public String autoBoot() { return sp.getBoolean("autoboot", true) ? "1" : "0"; }
        @JavascriptInterface public void setAutoBoot(String v) { sp.edit().putBoolean("autoboot", "1".equals(v)).apply(); }
        @JavascriptInterface public void forgetToken() { sp.edit().remove("pat").apply(); }
        @JavascriptInterface public void login() { dv.login(sp.getString("appid", ""), sp.getString("pat", "")); }
        @JavascriptInterface public void useAccount(String id, String type, String currency) {
            sp.edit().putString("acct_id", id == null ? "" : id).putString("acct_type", type == null ? "" : type).putString("acct_cur", currency == null ? "USD" : currency).apply();
            dv.useAccount(id, type, currency);
        }
        @JavascriptInterface public void chart(String symbol, String gran) { dv.chart(symbol, (int) d(gran, 60)); }
        @JavascriptInterface public void order(String side, String symbol, String stake, String mult, String sl, String tp) {
            dv.order(side, symbol, d(stake, 0), d(mult, 0), d(sl, 0), d(tp, 0));
        }
        @JavascriptInterface public void close(String contractId) { dv.close((long) d(contractId, 0)); }
        @JavascriptInterface public void edit(String contractId, String sl, String tp) { dv.edit((long) d(contractId, 0), sl, tp); }
        @JavascriptInterface public void history() { dv.history(); }

        // ---- strategy page
        // update 13: several strategies can be on at the same time; this switches the OPEN strategy on or off, the others stay as they are
        @JavascriptInterface public void setStrat(boolean on) {
            String c = curId();
            ArrayList<String> l = BotService.liveList(sp);
            if (on) { if (!l.contains(c)) l.add(c); } else l.remove(c);
            saveLives(l);
        }
        void saveLives(ArrayList<String> l) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < l.size(); i++) { if (i > 0) b.append(","); b.append(l.get(i)); }
            sp.edit().putString("lives", b.toString()).putBoolean("run", !l.isEmpty()).putString("live", l.isEmpty() ? "ea" : l.get(0)).apply();
            if (l.isEmpty()) stopService(new Intent(MainActivity.this, BotService.class)); else startSvc();
        }
        @JavascriptInterface public String lives() {
            ArrayList<String> l = BotService.liveList(sp);
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < l.size(); i++) { if (i > 0) b.append(","); b.append(l.get(i)); }
            return b.toString();
        }
        @JavascriptInterface public String stateOf(String id) { return sp.getString("st_" + id, "{}"); }
        @JavascriptInterface public String errOf(String id) { return sp.getString("err_" + id, ""); }
        // exit logic of a strategy: own, r12, trail or c3
        @JavascriptInterface public String exOf(String id) { String x = BotService.validId(id) ? id : "ea"; return Ea.exMode(Bots.prefs(sp, x), Bots.base(x)); }
        @JavascriptInterface public void setEx(String id, String m) {
            if (!BotService.validId(id)) return;
            if (!(m.equals("own") || m.equals("r12") || m.equals("trail") || m.equals("c3") || m.equals("tc3"))) return;
            Bots.prefs(sp, id).edit().putString(Bots.base(id) + "_ex", m).apply();
        }
        // Reverse Logic of one strategy / bot (update 17): BUY becomes SELL and SELL becomes BUY
        @JavascriptInterface public boolean revOf(String id) { String x = BotService.validId(id) ? id : "ea"; return Bots.prefs(sp, x).getBoolean(Bots.base(x) + "_rev", false); }
        @JavascriptInterface public void setRevOf(String id, boolean on) {
            if (!BotService.validId(id)) return;
            Bots.prefs(sp, id).edit().putBoolean(Bots.base(id) + "_rev", on).apply();
        }
        // "signal candle must close in the signal direction" of one strategy / bot (update 18)
        @JavascriptInterface public boolean ccOf(String id) { String x = BotService.validId(id) ? id : "ea"; return Bots.prefs(sp, x).getBoolean(Bots.base(x) + "_cc", false); }
        @JavascriptInterface public void setCcOf(String id, boolean on) {
            if (!BotService.validId(id)) return;
            Bots.prefs(sp, id).edit().putBoolean(Bots.base(id) + "_cc", on).apply();
        }
        // saved settings of any strategy (the Test page starts its own copies from these)
        @JavascriptInterface public String cfgOf(String id, int tf) { return BotService.validId(id) ? Cfg.load(Bots.prefs(sp, id), Bots.base(id), tf) : ",,,,"; }
        @JavascriptInterface public String fonOf(String id) {
            if (!BotService.validId(id)) return "";
            String b = Bots.base(id);
            String key = Ea.isNew(b) ? b + "_fon" : b.equals("sk") ? "sk_fon" : "fon";
            boolean[] e = Strat.parseOn(Bots.prefs(sp, id).getString(key, ""));
            int nf = Ea.isNew(b) ? Ea.NF : b.equals("sk") ? Sk.NF : Strat.NF;
            StringBuilder bd = new StringBuilder();
            for (int i = 0; i < nf; i++) bd.append(e[i] ? '1' : '0');
            return bd.toString();
        }
        // candles for the trade window (answer comes to the page as event "tc")
        @JavascriptInterface public void tcandles(String symbol, int tf, int count) {
            if (!(Ea.GOLD.equals(symbol) || Ea.BTC.equals(symbol) || Ea.ETH.equals(symbol))) return;
            final String msg = "{\"ticks_history\":\"" + symbol + "\",\"adjust_start_time\":1,\"count\":" + Math.max(20, Math.min(3000, count)) + ",\"end\":\"latest\",\"granularity\":" + tf + ",\"style\":\"candles\"}";
            http.newWebSocket(new Request.Builder().url("wss://api.derivws.com/trading/v1/options/ws/public").build(), new okhttp3.WebSocketListener() {
                public void onOpen(okhttp3.WebSocket x, Response r) { x.send(msg); }
                public void onMessage(okhttp3.WebSocket x, String m) { js("tc", m); x.close(1000, null); }
                public void onFailure(okhttp3.WebSocket x, Throwable e, Response r) { js("tc", "{\"error\":{\"message\":\"Chart data failed\"}}"); }
            });
        }
        // update 15: saved candles between two times, for the test chart: JSON [[epoch,open,high,low,close],...]
        @JavascriptInterface public String candlesRange(String sym, int tf, long from, long to, int max) { return Backtest.range(getFilesDir(), sym, tf, from, to, max); }
        // update 16: P() = the settings of the open bot (bot 1 uses the plain keys, bots 2 to 5 their own copy), B() = its strategy
        SharedPreferences P() { return Bots.prefs(sp, curId()); }
        String B() { return Bots.base(curId()); }
        @JavascriptInterface public String stratCfg() { return P().getString("stake", "10") + "," + P().getString("mult", "") + "," + sp.getString("lim", "30"); }
        @JavascriptInterface public void stratSave(String stake, String mult, String lim) {
            P().edit().putString("stake", String.valueOf(d(stake, 10))).putString("mult", String.valueOf((long) d(mult, 100))).apply();
            sp.edit().putString("lim", String.valueOf(d(lim, 30))).apply();
        }
        // update 6, 7, 8, 12 and 16: strategy page (cur = the bot whose page is open, e.g. ea, sk, sb, sn, bb, rs, st, dn, mc, pa, br, bo, or sn#2 for an extra bot)
        String curId() {
            String s = sp.getString("cur", "ea");
            return Bots.valid(s) ? s : "ea";
        }
        boolean isSk() { return B().equals("sk"); }
        String fmt(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }
        @JavascriptInterface public String gbDef() { return Gb.DEF; }
        @JavascriptInterface public String gbRun(String rows, String cfg) { try { return Gb.run(rows, cfg); } catch (Exception e) { return ""; } }
        @JavascriptInterface public void setCur(String s) { sp.edit().putString("cur", Bots.valid(s) ? s : "ea").apply(); }
        @JavascriptInterface public String live() { return lives(); }
        @JavascriptInterface public int tfOf(String s) { return Bots.valid(s) ? Bots.tf(sp, s) : 900; }
        String fonKey() { String b = B(); return Ea.isNew(b) ? b + "_fon" : b.equals("sk") ? "sk_fon" : "fon"; }
        int nfCur() { String b = B(); return Ea.isNew(b) ? Ea.NF : b.equals("sk") ? Sk.NF : Strat.NF; }
        @JavascriptInterface public String flagsOn() {
            boolean[] e = Strat.parseOn(P().getString(fonKey(), ""));
            int nf = nfCur();
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < nf; i++) b.append(e[i] ? '1' : '0');
            return b.toString();
        }
        @JavascriptInterface public void setFlag(int i, boolean on) {
            int nf = nfCur();
            if (i < 0 || i >= nf) return;
            if (Ea.isNew(B()) && i != Ea.ADX) return;   // the EA rules themselves cannot be switched off
            String key = fonKey();
            boolean[] e = Strat.parseOn(P().getString(key, ""));
            e[i] = on;
            StringBuilder b = new StringBuilder();
            for (int k = 0; k < Strat.NF; k++) b.append(e[k] ? '1' : '0');
            P().edit().putString(key, b.toString()).apply();
        }
        @JavascriptInterface public int tf() { return tfOf(curId()); }
        @JavascriptInterface public void setTf(int g) {
            Prof.move(P(), B(), sym(), tf(), true);
            applyTf(g);
            Prof.move(P(), B(), sym(), tf(), false);
        }
        void applyTf(int g) {
            String c = B();
            if (Ea.isNew(c)) { if (g == 60 || g == 300 || g == 900) P().edit().putInt(c + "_tf", g).apply(); return; }
            if (isSk()) { if (g == 300 || g == 900) P().edit().putInt("sk_tf", g).apply(); return; }
            if (g != 60 && g != 300 && g != 900 && g != 1800 && g != 3600) return;
            P().edit().putInt("tf", g).apply();
        }
        // symbol of the open bot (only the strategies from update 8 on can change it)
        @JavascriptInterface public String sym() { return Ea.sym(P(), B()); }
        @JavascriptInterface public void setSym(String s) {
            Prof.move(P(), B(), sym(), tf(), true);
            applySym(s);
            Prof.move(P(), B(), sym(), tf(), false);
        }
        @JavascriptInterface public void setChart(int g, String s) {   // both at once, so no in-between chart is remembered
            Prof.move(P(), B(), sym(), tf(), true);
            applyTf(g);
            if (s.length() > 0) applySym(s);
            Prof.move(P(), B(), sym(), tf(), false);
        }
        void applySym(String s) {
            String c = B();
            if (Ea.isNew(c) && (Ea.GOLD.equals(s) || Ea.BTC.equals(s) || Ea.ETH.equals(s))) P().edit().putString(c + "_sym", s).apply();
        }
        // five values for the settings boxes of the open bot
        @JavascriptInterface public String tfCfg() { String c = B(); return Cfg.load(P(), c, c.equals("ea") ? P().getInt("tf", 900) : 0); }
        @JavascriptInterface public void tfSave(String a, String b, String c, String dd, String e) {
            SharedPreferences.Editor ed = P().edit();
            String id = B();
            Cfg.save(ed, id, id.equals("ea") ? P().getInt("tf", 900) : 0, a, b, c, dd, e);
            ed.apply();
        }
        // update 22: broker costs for the tests
        @JavascriptInterface public void readCosts() {
            double st = d(sp.getString("stake", "10"), 10), mu = d(sp.getString("mult", "100"), 100);
            String[] ss = new String[]{Ea.GOLD, Ea.BTC, Ea.ETH};
            for (int q = 0; q < ss.length; q++) { dv.quote(ss[q], st, mu); dv.quote(ss[q], st * 2, mu); }
        }
        @JavascriptInterface public String costInfo() { return Cost.info(sp); }
        @JavascriptInterface public String xcost() { return sp.getString("xcost", "0"); }
        @JavascriptInterface public void setXcost(String v) { sp.edit().putString("xcost", String.valueOf(Math.max(0, d(v, 0)))).apply(); }
        @JavascriptInterface public String cman() { return sp.getString("cman", ""); }
        @JavascriptInterface public void setCman(String v) {
            if (v == null || v.trim().length() == 0) sp.edit().remove("cman").apply();
            else sp.edit().putString("cman", String.valueOf(Math.max(0, d(v, 0)))).apply();
        }
        // update 16: several bots of one strategy
        @JavascriptInterface public String newBot(String src) { return Bots.create(sp, src); }
        @JavascriptInterface public String bots() {
            ArrayList<String> r = Bots.registry(sp);
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < r.size(); i++) { if (i > 0) b.append(","); b.append(r.get(i)); }
            return b.toString();
        }
        @JavascriptInterface public void delBot(String id) {
            if (!Bots.valid(id) || Bots.num(id) < 2) return;
            ArrayList<String> l = BotService.liveList(sp);
            if (l.remove(id)) saveLives(l);
            Bots.delete(sp, id);
        }
        // update 11: the Test page
        @JavascriptInterface public String tStart(String jobs, int days, boolean refresh) { return Tester.start(sp, getFilesDir(), jobs, days, refresh); }
        @JavascriptInterface public String tState() { return Tester.state(); }
        @JavascriptInterface public void tCancel() { Tester.cancel(); }
        @JavascriptInterface public String tList() { return Tester.list(getFilesDir()); }
        @JavascriptInterface public String tGet(String id) { return Tester.get(getFilesDir(), id); }
        @JavascriptInterface public void tDel(String id) { Tester.del(getFilesDir(), id); }
        @JavascriptInterface public void tDelAll() { Tester.delAll(getFilesDir()); }
        @JavascriptInterface public String cacheInfo(String sid, int tf) { return Backtest.info(getFilesDir(), Ea.sym(Bots.prefs(sp, sid), Bots.base(sid)), tf); }
        @JavascriptInterface public String cacheInfoSym(String sym, int tf) { return Backtest.info(getFilesDir(), sym, tf); }
        @JavascriptInterface public void clearCache() { Backtest.clear(getFilesDir()); }
        @JavascriptInterface public String symOf(String sid) { return Bots.valid(sid) ? Ea.sym(Bots.prefs(sp, sid), Bots.base(sid)) : Ea.GOLD; }
        // daily loss limit (Settings page); 0 = no limit
        @JavascriptInterface public String lim() { return sp.getString("lim", "30"); }
        @JavascriptInterface public void setLim(String v) {
            double x = d(v, 30);
            if (x < 0) x = 0;
            sp.edit().putString("lim", fmt(x)).apply();
        }
        @JavascriptInterface public String trades() { return sp.getString("trades", "[]"); }
        @JavascriptInterface public void clearTrades() { sp.edit().putString("trades", "[]").apply(); }

        // ---- self update
        @JavascriptInterface public String version() { return myName() + " (build " + myCode() + ")"; }
        @JavascriptInterface public void checkUpdate() { MainActivity.this.checkUpdate(); }
        @JavascriptInterface public void installUpdate() { MainActivity.this.installUpdate(); }
    }
}
