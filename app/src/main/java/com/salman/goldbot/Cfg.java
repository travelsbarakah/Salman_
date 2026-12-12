package com.salman.goldbot;
import android.content.SharedPreferences;

/** The five settings boxes of a strategy: read them and write them (used by the Strategy page, and by the Test page for test-only copies). */
public class Cfg {
    static String fmt(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }

    static double d(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    /** tf is only used by EMA + ADX (its ADX and ATR minimums are per time frame) */
    static String load(SharedPreferences sp, String id, int tf) {
        if (Ea.isNew(id)) {
            Ea.P p = Ea.params(sp, id);
            return fmt(p.adx) + "," + p.max + "," + fmt(p.p3) + "," + fmt(p.p4) + "," + ((id.equals(Ea.BR) || id.equals(Ea.TP) || id.equals(Ea.SM) || id.equals(Ea.C2)) ? fmt(p.p5) : "");
        }
        if ("sk".equals(id)) {
            return sp.getString("sk_as", "0") + "," + sp.getString("sk_ae", "7") + "," + sp.getString("sk_sh", "7") + "," + sp.getString("sk_eh", "11") + "," + sp.getString("sk_buf", "0.25");
        }
        int g = tf > 0 ? tf : sp.getInt("tf", 900);
        return sp.getString(Strat.key("adx", g), "20") + "," + sp.getString(Strat.key("atr", g), Strat.defAtr(g)) + "," + sp.getInt("sh", 7) + "," + sp.getInt("eh", 20) + ",";
    }

    static void save(SharedPreferences.Editor ed, String id, int tf, String a, String b, String c, String dd, String e) {
        if (Ea.isNew(id)) {
            ed.putString(id + "_adx", String.valueOf(Math.max(0, d(a, 20))));
            ed.putString(id + "_max", String.valueOf((int) Math.max(0, Math.min(20, d(b, 0)))));
            if (id.equals(Ea.SB)) {
                ed.putString(id + "_p3", String.valueOf((int) Math.max(0, Math.min(500, d(c, 50)))));
                ed.putString(id + "_p4", String.valueOf(Math.max(1, d(dd, 1000))));
            } else if (id.equals(Ea.SN)) {
                ed.putString(id + "_p3", String.valueOf((int) Math.max(1, Math.min(50, d(c, 5)))));
                ed.putString(id + "_p4", String.valueOf(Math.max(0.1, d(dd, 2.8))));
            } else if (id.equals(Ea.BB)) {
                ed.putString(id + "_p3", String.valueOf((int) Math.max(1, Math.min(20, d(c, 3)))));
            } else {
                ed.putString(id + "_p3", fmt(Ea.cleanP3(id, d(c, Ea.defP3(id)))));
                ed.putString(id + "_p4", fmt(Ea.cleanP4(id, d(dd, Ea.defP4(id)))));
                if (id.equals(Ea.BR)) ed.putString(id + "_p5", fmt(Ea.cleanP5(d(e, 5))));
                if (id.equals(Ea.TP)) ed.putString(id + "_p5", fmt(Ea.cleanTpDay(d(e, 2))));
                if (id.equals(Ea.SM)) ed.putString(id + "_p5", fmt(Ea.cleanSmB(d(e, 1))));
                if (id.equals(Ea.C2)) ed.putString(id + "_p5", fmt(Ea.cleanCfSpike(d(e, 2))));
            }
        } else if ("sk".equals(id)) {
            ed.putString("sk_as", String.valueOf((int) Math.max(0, Math.min(23, d(a, 0)))));
            ed.putString("sk_ae", String.valueOf((int) Math.max(1, Math.min(24, d(b, 7)))));
            ed.putString("sk_sh", String.valueOf((int) Math.max(0, Math.min(23, d(c, 7)))));
            ed.putString("sk_eh", String.valueOf((int) Math.max(1, Math.min(24, d(dd, 11)))));
            ed.putString("sk_buf", String.valueOf(Math.max(0, d(e, 0.25))));
        } else {
            int g = tf;
            ed.putString(Strat.key("adx", g), String.valueOf(d(a, 20)));
            ed.putString(Strat.key("atr", g), String.valueOf(d(b, d(Strat.defAtr(g), 1))));
            ed.putInt("sh", (int) Math.max(0, Math.min(23, d(c, 7))));
            ed.putInt("eh", (int) Math.max(1, Math.min(24, d(dd, 20))));
        }
    }
}
