package com.salman.goldbot;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import android.Manifest;
import org.json.JSONObject;

public class MainActivity extends Activity {
    WebView w;
    SharedPreferences sp;
    Deriv dv;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        sp = getSharedPreferences("bot", 0);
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
        moveTaskToBack(true);
    }

    void startSvc() {
        Intent i = new Intent(this, BotService.class);
        startForegroundService(i);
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
        @JavascriptInterface public void forgetToken() { sp.edit().remove("pat").apply(); }
        @JavascriptInterface public void login() { dv.login(sp.getString("appid", ""), sp.getString("pat", "")); }
        @JavascriptInterface public void useAccount(String id, String type, String currency) { dv.useAccount(id, type, currency); }
        @JavascriptInterface public void chart(String symbol, String gran) { dv.chart(symbol, (int) d(gran, 60)); }
        @JavascriptInterface public void order(String side, String symbol, String stake, String mult, String sl, String tp) {
            dv.order(side, symbol, d(stake, 0), d(mult, 0), d(sl, 0), d(tp, 0));
        }
        @JavascriptInterface public void close(String contractId) { dv.close((long) d(contractId, 0)); }
        @JavascriptInterface public void edit(String contractId, String sl, String tp) { dv.edit((long) d(contractId, 0), sl, tp); }
        @JavascriptInterface public void history() { dv.history(); }
    }
}
