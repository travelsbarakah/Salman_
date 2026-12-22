package com.salman.goldbot;
import android.content.SharedPreferences;
import org.json.*;
import java.util.*;

/**
 * Update 16: several bots of the same strategy. A bot id is the strategy id ("sn") for bot number 1, or the
 * strategy id plus "#n" ("sn#2" to "sn#5") for the extra bots. Bot 1 keeps the plain setting keys; the extra bots
 * use the same keys with "@n" added (see Ns). The list of extra bots is saved in the setting "bots".
 */
public class Bots {
    static final int MAX = 5;

    static boolean validBase(String b) { return "ea".equals(b) || "sk".equals(b) || Ea.isNew(b); }

    static String base(String id) {
        int p = id.indexOf('#');
        return p < 0 ? id : id.substring(0, p);
    }

    static int num(String id) {
        int p = id.indexOf('#');
        if (p < 0) return 1;
        try { return Integer.parseInt(id.substring(p + 1)); } catch (Exception e) { return 0; }
    }

    static boolean valid(String id) {
        if (id == null || id.length() == 0) return false;
        int p = id.indexOf('#');
        if (p < 0) return validBase(id);
        String b = id.substring(0, p);
        if (!validBase(b)) return false;
        int n = num(id);
        return n >= 2 && n <= MAX && id.equals(b + "#" + n);
    }

    /** the settings this bot reads and writes */
    static SharedPreferences prefs(SharedPreferences sp, String id) {
        int n = num(id);
        return n <= 1 ? sp : new Ns(sp, n);
    }

    static String baseName(String b) {
        return Step17.is(b) ? Ea.name(b) : "Old " + (Ea.isNew(b) ? Ea.name(b) : "sk".equals(b) ? "SK" : "EMA + ADX");
    }

    static String name(String id) {
        int n = num(id);
        return baseName(base(id)) + (n >= 2 ? " #" + n : "");
    }

    static int tf(SharedPreferences sp, String id) {
        SharedPreferences p = prefs(sp, id);
        String b = base(id);
        if (Ea.isNew(b)) return Ea.tf(p, b);
        return "sk".equals(b) ? Sk.tf(p) : p.getInt("tf", 900);
    }

    // ------------------------------------------------------------ the list of extra bots

    static ArrayList<String> registry(SharedPreferences sp) {
        ArrayList<String> r = new ArrayList<String>();
        String s = sp.getString("bots", "");
        if (s == null || s.length() == 0) return r;
        String[] p = s.split(",");
        for (int i = 0; i < p.length; i++) {
            String x = p[i].trim();
            if (num(x) >= 2 && valid(x) && !r.contains(x)) r.add(x);
        }
        return r;
    }

    static void saveRegistry(SharedPreferences sp, ArrayList<String> r) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < r.size(); i++) { if (i > 0) b.append(","); b.append(r.get(i)); }
        sp.edit().putString("bots", b.toString()).apply();
    }

    /** settings that belong to bot 1 of a strategy (copied when a new bot is made from it); runtime memory is not copied */
    static boolean cfgKey(String b, String k) {
        if (k.equals("stake") || k.equals("mult")) return true;
        if (k.indexOf('@') >= 0 || k.endsWith("_last") || k.endsWith("_day") || k.equals("lastT")) return false;
        if (k.startsWith("st_") && valid(k.substring(3))) return false;     // bot state, not a setting
        if (k.startsWith("err_")) return false;
        if ("ea".equals(b)) return k.equals("tf") || k.equals("fon") || k.equals("sh") || k.equals("eh") || k.equals("adx") || k.equals("atr") || k.startsWith("adx_") || k.startsWith("atr_") || k.startsWith("ea_");
        return k.startsWith(b + "_");
    }

    static void put(SharedPreferences.Editor ed, String k, Object v) {
        if (v instanceof String) ed.putString(k, (String) v);
        else if (v instanceof Integer) ed.putInt(k, (Integer) v);
        else if (v instanceof Long) ed.putLong(k, (Long) v);
        else if (v instanceof Boolean) ed.putBoolean(k, (Boolean) v);
        else if (v instanceof Float) ed.putFloat(k, (Float) v);
    }

    /** makes a new extra bot of the same strategy as src with a copy of src's settings. Returns its id, or "" when the strategy already has the most bots. */
    static String create(SharedPreferences sp, String src) {
        if (!valid(src)) return "";
        String b = base(src);
        ArrayList<String> reg = registry(sp);
        int n = 0;
        for (int i = 2; i <= MAX; i++) { if (!reg.contains(b + "#" + i)) { n = i; break; } }
        if (n == 0) return "";
        String nid = b + "#" + n, suf = "@" + n;
        int sn = num(src);
        String from = "@" + sn;
        SharedPreferences.Editor ed = sp.edit();
        Map<String, Object> all = new HashMap<String, Object>(sp.getAll());   // a copy: safe while we write
        for (Map.Entry<String, Object> e : all.entrySet()) {
            String k = e.getKey(), nk = null;
            if (sn >= 2) {
                if (k.endsWith(from)) {
                    String core = k.substring(0, k.length() - from.length());
                    if (!core.endsWith("_last") && !core.endsWith("_day") && !core.equals("lastT")) nk = core + suf;
                }
            } else if (cfgKey(b, k)) nk = k + suf;
            if (nk != null) put(ed, nk, e.getValue());
        }
        ed.apply();
        reg.add(nid);
        saveRegistry(sp, reg);
        return nid;
    }

    /** removes an extra bot: its settings, its entry in the list and its trade list. Bot 1 cannot be removed. */
    static void delete(SharedPreferences sp, String id) {
        int n = num(id);
        if (n < 2 || !valid(id)) return;
        ArrayList<String> reg = registry(sp);
        reg.remove(id);
        saveRegistry(sp, reg);
        String suf = "@" + n;
        SharedPreferences.Editor ed = sp.edit();
        for (String k : new ArrayList<String>(sp.getAll().keySet())) { if (k.endsWith(suf)) ed.remove(k); }
        ed.remove("st_" + id).remove("err_" + id);
        ed.apply();
        synchronized (BotService.LOCK) {
            try {
                JSONArray a = new JSONArray(sp.getString("trades", "[]"));
                JSONArray keep = new JSONArray();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o == null) continue;
                    if (id.equals(o.optString("sid")) || id.equals(o.optString("ea"))) continue;
                    keep.put(o);
                }
                sp.edit().putString("trades", keep.toString()).apply();
            } catch (Exception e) { }
        }
    }
}
