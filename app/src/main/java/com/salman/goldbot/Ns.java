package com.salman.goldbot;
import android.content.SharedPreferences;
import java.util.*;

/**
 * Update 16: the settings of bot number n (2 to 5) of a strategy. Every settings key gets "@n" added
 * (stake@2, sn_adx@2, ...), except the shared ones (daily loss limit, account, token, trade list, bot state).
 * Bot number 1 of a strategy does not use this class: it keeps the plain keys, exactly as before.
 * Anything that is not set yet reads as its default.
 */
public class Ns implements SharedPreferences {
    static final HashSet<String> SHARED = new HashSet<String>(Arrays.asList(
        "lim", "acct_id", "acct_type", "acct_cur", "appid", "pat", "trades", "err", "serr",
        "lives", "run", "live", "cur", "state", "sigs", "bots"));

    final SharedPreferences base;
    final String suf;

    public Ns(SharedPreferences base, int n) { this.base = base; this.suf = "@" + n; }

    /** the real key for a key the engine asks for */
    String k(String key) {
        if (SHARED.contains(key)) return key;
        if (key.startsWith("st_") && Bots.valid(key.substring(3))) return key;     // bot state written by BotService
        if (key.startsWith("err_") && Bots.valid(key.substring(4))) return key;
        return key + suf;
    }

    public Map<String, ?> getAll() { return base.getAll(); }
    public String getString(String key, String d) { return base.getString(k(key), d); }
    public Set<String> getStringSet(String key, Set<String> d) { return base.getStringSet(k(key), d); }
    public int getInt(String key, int d) { return base.getInt(k(key), d); }
    public long getLong(String key, long d) { return base.getLong(k(key), d); }
    public float getFloat(String key, float d) { return base.getFloat(k(key), d); }
    public boolean getBoolean(String key, boolean d) { return base.getBoolean(k(key), d); }
    public boolean contains(String key) { return base.contains(k(key)); }
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }

    public Editor edit() {
        final Editor e = base.edit();
        return new Editor() {
            public Editor putString(String key, String v) { e.putString(k(key), v); return this; }
            public Editor putStringSet(String key, Set<String> v) { e.putStringSet(k(key), v); return this; }
            public Editor putInt(String key, int v) { e.putInt(k(key), v); return this; }
            public Editor putLong(String key, long v) { e.putLong(k(key), v); return this; }
            public Editor putFloat(String key, float v) { e.putFloat(k(key), v); return this; }
            public Editor putBoolean(String key, boolean v) { e.putBoolean(k(key), v); return this; }
            public Editor remove(String key) { e.remove(k(key)); return this; }
            public Editor clear() { return this; }
            public boolean commit() { return e.commit(); }
            public void apply() { e.apply(); }
        };
    }
}
