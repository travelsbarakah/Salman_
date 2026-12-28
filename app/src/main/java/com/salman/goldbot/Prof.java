package com.salman.goldbot;
import android.content.SharedPreferences;

/** Update 35: each bot remembers its strategy settings per market and time frame. Stake and multiplier are not part of it. */
public class Prof {
    static String[] keys(String b, int tf) {
        if (b.equals("ea")) return new String[]{Strat.key("adx", tf), Strat.key("atr", tf), "sh", "eh", "fon", "ea_ex", "ea_rev", "ea_cc"};
        if (b.equals("sk")) return new String[]{"sk_as", "sk_ae", "sk_sh", "sk_eh", "sk_buf", "sk_fon", "sk_ex", "sk_rev", "sk_cc"};
        return new String[]{b + "_adx", b + "_max", b + "_p3", b + "_p4", b + "_p5", b + "_fon", b + "_ex", b + "_rev", b + "_cc"};
    }
    static boolean isInt(String k) { return k.equals("sh") || k.equals("eh"); }
    static boolean isBool(String k) { return k.endsWith("_rev") || k.endsWith("_cc"); }

    static void copy(SharedPreferences p, SharedPreferences.Editor e, String from, String to) {
        if (!p.contains(from)) e.remove(to);
        else if (isBool(from)) e.putBoolean(to, p.getBoolean(from, false));
        else if (isInt(from)) e.putInt(to, p.getInt(from, 0));
        else e.putString(to, p.getString(from, ""));
    }

    /** store = true: remember the current settings for this chart. false: bring this chart's settings back, if any. */
    static void move(SharedPreferences p, String b, String sym, int tf, boolean store) {
        String pre = "pf." + b + "." + sym + "." + tf + ".";
        if (!store && !p.getBoolean(pre + "has_cc", false)) return;   // new chart: starts as a copy
        SharedPreferences.Editor e = p.edit();
        for (String k : keys(b, tf)) {
            String saved = pre + k;
            copy(p, e, store ? k : saved, store ? saved : k);
        }
        if (store) e.putBoolean(pre + "has_cc", true);
        e.apply();
    }
}
