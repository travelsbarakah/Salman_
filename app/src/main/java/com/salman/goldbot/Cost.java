package com.salman.goldbot;
import android.content.SharedPreferences;
import org.json.*;

/**
 * Update 22: broker costs for the tests (Deriv Multipliers).
 * The commission is read from Deriv's own price quote (field "commission") and kept as a rate:
 * commission / (stake x multiplier). A test charges rate x stake x multiplier on every trade, plus an optional
 * extra cost per trade that the user types. GUESS: the commission is proportional to stake x multiplier;
 * when two different stakes were read, the page shows whether that held.
 */
public class Cost {
    static String key(String sym, double mult) { return sym + "_" + Math.round(mult * 100); }

    static double dd(String s, double d) { try { return Double.parseDouble(s.trim()); } catch (Exception e) { return d; } }

    /** commission rate as a fraction of stake x multiplier, NaN when nothing was read yet */
    static double rate(SharedPreferences sp, String sym, double mult) {
        double man = dd(sp.getString("cman", ""), -1);
        if (man >= 0) return man / 100.0;
        double r = dd(sp.getString("cr_" + key(sym, mult), ""), -1);
        return r >= 0 ? r : Double.NaN;
    }

    /** extra cost per trade in dollars (the user's own number, default 0) */
    static double extra(SharedPreferences sp) { return Math.max(0, dd(sp.getString("xcost", "0"), 0)); }

    /** dollars charged for one trade */
    static double perTrade(SharedPreferences sp, String sym, double stake, double mult) {
        double r = rate(sp, sym, mult);
        return (Double.isNaN(r) ? 0 : r * stake * mult) + extra(sp);
    }

    static void learn(SharedPreferences sp, String sym, double mult, double stake, double comm) {
        if (sp == null || sym == null || stake <= 0 || mult <= 0 || comm < 0 || Double.isNaN(comm)) return;
        String k = key(sym, mult);
        double rate = comm / (stake * mult);
        double oldStake = dd(sp.getString("cs_" + k, ""), 0), oldRate = dd(sp.getString("cr_" + k, ""), -1);
        String flag = sp.getString("cf_" + k, "0");
        if (oldStake > 0 && Math.abs(oldStake - stake) > 0.0001 && oldRate >= 0) {
            double hi = Math.max(rate, oldRate);
            flag = (Math.abs(rate - oldRate) <= 0.08 * hi + 1e-9) ? "1" : "2";   // 1 = same rate at two stakes, 2 = not proportional
        }
        String list = sp.getString("cost_list", "");
        String tag = sym + "|" + Math.round(mult);
        if (!(("," + list + ",").contains("," + tag + ","))) list = list.length() == 0 ? tag : list + "," + tag;
        sp.edit().putString("cr_" + k, String.valueOf(rate)).putString("cs_" + k, String.valueOf(stake))
                .putString("cc_" + k, String.valueOf(comm)).putString("cf_" + k, flag)
                .putString("ct_" + k, String.valueOf(System.currentTimeMillis())).putString("cost_list", list).apply();
    }

    /** what was read so far, for the page */
    static String info(SharedPreferences sp) {
        JSONArray a = new JSONArray();
        try {
            String list = sp.getString("cost_list", "");
            if (list.length() > 0) for (String tag : list.split(",")) {
                String[] q = tag.split("\\|");
                if (q.length < 2) continue;
                double mult = dd(q[1], 0);
                String k = key(q[0], mult);
                JSONObject o = new JSONObject();
                o.put("sym", q[0]);
                o.put("mult", mult);
                o.put("rate", dd(sp.getString("cr_" + k, ""), 0));
                o.put("stake", dd(sp.getString("cs_" + k, ""), 0));
                o.put("comm", dd(sp.getString("cc_" + k, ""), 0));
                o.put("flag", sp.getString("cf_" + k, "0"));
                a.put(o);
            }
        } catch (Exception e) { }
        return a.toString();
    }
}
