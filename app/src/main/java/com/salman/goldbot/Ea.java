package com.salman.goldbot;
import android.content.SharedPreferences;
import java.util.Locale;

/**
 * The three MT5 EAs ported to the phone (update 8), named like the EA files:
 *  sb = Strict_1_Min_BTC   (Bollinger reference candle, trailing stop, 3 same colour candles in profit)
 *  sn = Sniper             (SwingOffsetEA: swing offset trigger, trailing stop, two candle exits)
 *  bb = BB_BuySell_EA_v2   (Bollinger reclaim, stop on a candle CLOSE, 3 same colour candles in profit)
 * Every strategy has 3 flags; only the last one (ADX above minimum) has an on/off switch.
 * The same functions run the live engine (BotService) and the backtest (Backtest).
 */
public class Ea {
    static final String SB = "sb", SN = "sn", BB = "bb";
    // update 12: six more strategies. Their own exit is the stop plus a 1:2 target (held by Deriv)
    static final String RS = "rs", ST = "st", DN = "dn", MC = "mc", PA = "pa", BR = "br";
    // update 16: the TradingView script "Breakout Entry/Exit v2 Strict"
    static final String BO = "bo";
    // update 20: Trend Pullback (H1 trend + ADX + M15 pullback to EMA20 + engulfing) and 3 Candle Top Down (video strategy)
    static final String TP = "tp", TD = "td";
    // update 21: SMC (H1 structure bias, liquidity sweep, change of character, order block / fair value gap, discount / premium, kill zone)
    static final String SM = "sm";
    // update 25: Confluence Engine V1 and V2 (the all-assets TradingView indicators): score of 5 confirmations + pullback or Supertrend flip
    static final String C1 = "c1", C2 = "c2";
    static boolean isCf(String id) { return C1.equals(id) || C2.equals(id); }
    // update 26: 18-Day MA Breakout (Inna Rosputnia's published system, MoneyShow 2022), daily candles built from the chart candles
    static final String IB = "ib";
    // update 28: Exhaustion Fade (video: price far above the 9 EMA and VWAP, exhaustion candle, fade it) and Trendline Break (video: trendline break + 200 EMA + big candle)
    static final String EF = "ef", TB = "tb";
    // update 29: Triple Indicator (KpsoClub Crazy Strategy #10 PDF): Supertrend 10 / 3 + Fisher Transform 9 + rising ADX 14
    static final String TR = "tr";
    static boolean adxFree(String id) { return isCf(id) || IB.equals(id) || EF.equals(id) || TB.equals(id) || TR.equals(id); }
    static final int SM_FROM = 7, SM_TO = 17, SM_WAIT = 20, SM_RETRACE = 30, SM_RECLAIM = 3, SM_H1R = 2;
    static final int TP_H1 = 3600, TP_MIN = 200, TP_FROM = 7, TP_TO = 20, TD_EXPIRE = 40, TD_PUSHWIN = 10;
    static final double BO_SQ = 5.0, BO_BODY = 0.6, BO_BUF = 0.1, BO_STRONG = 0.7;
    static final int BO_COOL = 15, BO_HTF = 900, BO_HLEN = 50;
    static final String GOLD = "frxXAUUSD", BTC = "cryBTCUSD", ETH = "cryETHUSD";   // ETH symbol is a GUESS (update 13)
    static final int NF = 3, ADX = 2, WARM = 60;
    static final double PT = 0.01;          // GUESS: one MT5 point = 0.01 price units on gold and Bitcoin
    static final double CAP = 0.95;         // GUESS: Deriv may refuse a stop equal to the whole stake, so the safety stop is capped just under it
    static final int BBLEN = 20;
    static final double BBDEV = 1.5;

    static boolean isEa(String id) { return SB.equals(id) || SN.equals(id) || BB.equals(id); }

    static boolean isStd(String id) { return Step17.is(id) || RS.equals(id) || ST.equals(id) || DN.equals(id) || MC.equals(id) || PA.equals(id) || BR.equals(id) || BO.equals(id) || TP.equals(id) || TD.equals(id) || SM.equals(id) || isCf(id) || IB.equals(id) || EF.equals(id) || TB.equals(id) || TR.equals(id); }

    /** true for every strategy that runs through this class (the 3 EA ones and the 6 added in update 12) */
    static boolean isNew(String id) { return isEa(id) || isStd(id); }

    static String name(String id) {
        if (Step17.is(id)) return Step17.NAMES[id.charAt(1) - '1'];
        if (RS.equals(id)) return "RSI Pullback (EMA200)";
        if (ST.equals(id)) return "Supertrend";
        if (DN.equals(id)) return "Donchian Breakout";
        if (MC.equals(id)) return "MACD Cross (EMA200)";
        if (PA.equals(id)) return "Engulfing / Pin Bar S-R";
        if (BR.equals(id)) return "BB Reclaim + Trend";
        if (BO.equals(id)) return "Breakout v2 Strict";
        if (TP.equals(id)) return "Trend Pullback (H1 + ADX)";
        if (TD.equals(id)) return "3 Candle Top Down";
        if (SM.equals(id)) return "SMC (Sweep + CHoCH + OB / FVG)";
        if (C1.equals(id)) return "Confluence Engine V1";
        if (C2.equals(id)) return "Confluence Engine V2";
        if (IB.equals(id)) return "18-Day MA Breakout (Inna Rosputnia)";
        if (EF.equals(id)) return "Exhaustion Fade (9 EMA + VWAP idea)";
        if (TB.equals(id)) return "Trendline Break (200 EMA)";
        if (TR.equals(id)) return "Triple Indicator (Supertrend + Fisher + ADX)";
        return SB.equals(id) ? "Strict_1_Min_BTC" : SN.equals(id) ? "Sniper" : "BB_BuySell_EA_v2";
    }

    static String sym(SharedPreferences sp, String id) {
        if (!isNew(id)) return GOLD;
        String d = SB.equals(id) ? BTC : GOLD;
        String s = sp.getString(id + "_sym", d);
        return (s.equals(GOLD) || s.equals(BTC) || s.equals(ETH)) ? s : d;
    }

    static String symName(String sym) { return BTC.equals(sym) ? "BTC" : ETH.equals(sym) ? "ETH" : "Gold"; }

    /** live exit choice of a strategy: own, r12, trail or c3 (update 13). Only the three EA strategies have a real "own" exit; for the others own = r12. */
    static String exMode(SharedPreferences sp, String id) {
        if (Step17.is(id)) { String g = sp.getString(id + "_ex", "own"); return g.equals("trail") || g.equals("c3") ? g : "own"; }
        String m = sp.getString(id + "_ex", "own");
        if (!(m.equals("own") || m.equals("r12") || m.equals("trail") || m.equals("c3") || m.equals("tc3"))) m = "own";
        if (m.equals("own") && !isEa(id)) m = "r12";
        return m;
    }

    static int tf(SharedPreferences sp, String id) {
        int dflt = (TP.equals(id) || isCf(id) || IB.equals(id) || TB.equals(id)) ? 900 : (TD.equals(id) || SM.equals(id) || EF.equals(id) || TR.equals(id)) ? 300 : 60;   // update 20: Trend Pullback runs on M15, 3 Candle Top Down on M5
        int g = sp.getInt(id + "_tf", dflt);
        return (g == 60 || g == 300 || g == 900) ? g : dflt;
    }

    static double num(SharedPreferences sp, String k, double d) {
        try { return Double.parseDouble(sp.getString(k, "").trim()); } catch (Exception e) { return d; }
    }

    static String f(double v) { return String.format(Locale.US, "%.2f", v); }

    /** settings: adx = ADX minimum, max = trades at once, p3 and p4 are explained per strategy in the page labels */
    static class P {
        double adx, p3, p4, p5;   // p5 is only used by BB Reclaim (trend time frame in minutes)
        int max;
    }

    static P params(SharedPreferences sp, String id) {
        P p = new P();
        p.adx = num(sp, id + "_adx", SM.equals(id) ? 0 : 20);   // SMC: ADX minimum 0 = the ADX flag always passes
        p.max = (int) Math.max(0, Math.min(20, num(sp, id + "_max", 0)));   // 0 = no limit (update 14)
        if (isStd(id)) { p.p3 = cleanP3(id, num(sp, id + "_p3", defP3(id))); p.p4 = cleanP4(id, num(sp, id + "_p4", defP4(id))); p.p5 = TP.equals(id) ? cleanTpDay(num(sp, id + "_p5", 2)) : SM.equals(id) ? cleanSmB(num(sp, id + "_p5", 1)) : C2.equals(id) ? cleanCfSpike(num(sp, id + "_p5", 2)) : cleanP5(num(sp, id + "_p5", 5)); }
        else if (SB.equals(id)) { p.p3 = num(sp, id + "_p3", 50); p.p4 = num(sp, id + "_p4", 1000); }
        else if (SN.equals(id)) { p.p3 = Math.max(1, num(sp, id + "_p3", 5)); p.p4 = Math.max(0.1, num(sp, id + "_p4", 2.8)); }
        else { p.p3 = Math.max(1, num(sp, id + "_p3", 3)); p.p4 = 0; }
        return p;
    }

    // ------------------------------------------------------------ settings of the six strategies added in update 12

    static double defP3(String id) {
        return RS.equals(id) ? 30 : ST.equals(id) ? 10 : DN.equals(id) ? 20 : MC.equals(id) ? 5 : PA.equals(id) ? 20 : BO.equals(id) ? 30 : TP.equals(id) ? 5 : TD.equals(id) ? 1 : SM.equals(id) ? 3 : isCf(id) ? 4 : IB.equals(id) ? 18 : EF.equals(id) ? 1.5 : TB.equals(id) ? 3 : TR.equals(id) ? 3 : 0;
    }

    static double defP4(String id) {
        return RS.equals(id) ? 0.5 : ST.equals(id) ? 3 : DN.equals(id) ? 2 : MC.equals(id) ? 0.5 : PA.equals(id) ? 0.5 : BO.equals(id) ? 1.5 : TP.equals(id) ? 0.5 : TD.equals(id) ? 0.1 : SM.equals(id) ? 0.3 : isCf(id) ? 4 : IB.equals(id) ? 0.1 : EF.equals(id) ? 0.1 : TB.equals(id) ? 1.0 : TR.equals(id) ? 0.1 : 8;
    }

    static double cleanP3(String id, double v) {
        if (RS.equals(id)) return Math.max(5, Math.min(50, v));
        if (ST.equals(id)) return Math.max(2, Math.min(50, Math.rint(v)));
        if (DN.equals(id)) return Math.max(2, Math.min(200, Math.rint(v)));
        if (MC.equals(id)) return Math.max(1, Math.min(50, Math.rint(v)));
        if (PA.equals(id)) return Math.max(3, Math.min(200, Math.rint(v)));
        if (BO.equals(id)) return Math.max(2, Math.min(200, Math.rint(v)));
        if (TP.equals(id)) return Math.max(2, Math.min(50, Math.rint(v)));       // stop behind the last N candles
        if (TD.equals(id)) return Math.max(0.3, Math.min(10, v));                // push size in x ATR
        if (SM.equals(id)) return Math.max(2, Math.min(10, Math.rint(v)));       // swing size: candles each side
        if (isCf(id)) return Math.max(1, Math.min(5, Math.rint(v)));             // minimum score (of 5)
        if (IB.equals(id)) return Math.max(5, Math.min(60, Math.rint(v)));       // moving average length in days
        if (EF.equals(id)) return Math.max(0.5, Math.min(5, v));                 // extension from the averages in x ATR
        if (TB.equals(id)) return Math.max(2, Math.min(10, Math.rint(v)));      // swing size: candles each side
        if (TR.equals(id)) return Math.max(1, Math.min(10, Math.rint(v)));      // candles the break may wait after the signal candle
        return v >= 0.5 ? 1 : 0;       // BR: 1 = wait for the trend to flip after the signal
    }

    static double cleanP4(String id, double v) {
        if (RS.equals(id) || MC.equals(id) || PA.equals(id)) return Math.max(0, Math.min(5, v));
        if (ST.equals(id)) return Math.max(0.5, Math.min(10, v));
        if (DN.equals(id)) return Math.max(0.1, Math.min(10, v));
        if (BO.equals(id)) return Math.max(0.5, Math.min(10, v));
        if (isCf(id)) return Math.max(2, Math.min(12, Math.rint(v)));                    // higher time frame = chart x
        if (IB.equals(id)) return Math.max(0, Math.min(2, v));                           // stop buffer in x daily ATR
        if (EF.equals(id) || TR.equals(id)) return Math.max(0, Math.min(2, v));          // stop buffer in x ATR
        if (TB.equals(id)) return Math.max(0, Math.min(3, v));                           // break candle size in x average candle (0 = off)
        if (TP.equals(id) || TD.equals(id) || SM.equals(id)) return Math.max(0, Math.min(5, v));   // stop buffer in x ATR
        return Math.max(1, Math.min(20, v));   // BR: trend bandwidth
    }

    /** Confluence Engine V2: skip when ATR is above this many times its 50 candle average (news spikes) */
    static double cleanCfSpike(double v) { return Math.max(1, Math.min(5, v)); }

    /** SMC: 1 = the H1 structure must agree with the trade, 0 = ignore it */
    static double cleanSmB(double v) { return v >= 0.5 ? 1 : 0; }

    /** Trend Pullback: most signals per UTC day (0 = no limit) */
    static double cleanTpDay(double v) { return Math.max(0, Math.min(20, Math.rint(v))); }

    /** BB Reclaim trend time frame in minutes: 5, 15, 30 or 60 */
    static double cleanP5(double v) { return v < 10 ? 5 : v < 22 ? 15 : v < 45 ? 30 : 60; }

    /** how many closed candles the live engine must fetch (BB Reclaim needs a long run for its trend line) */
    static int liveCount(String id, P p, int tf) {
        if (TP.equals(id)) {
            int T = Math.max(TP_H1, tf);
            return Math.max(500, Math.min(5000, (TP_MIN + 200) * (T / tf) + 60));   // 400 H1 bars: the EMA200 start-up error is then tiny
        }
        if (TD.equals(id)) return Math.max(500, Math.min(5000, 3 * 86400 / tf + 60));
        if (SM.equals(id)) return Math.max(500, Math.min(5000, 60 * (Math.max(TP_H1, tf) / tf) + 60));
        if (isCf(id)) return Math.max(500, Math.min(5000, 400 * (int) p.p4 + 60));       // 400 higher time frame bars
        if (IB.equals(id)) return Math.max(500, Math.min(5000, ((int) p.p3 + 4) * (86400 / tf) + 60));   // the moving average days plus 4
        if (BO.equals(id)) {
            int T = Math.max(BO_HTF, tf);
            return Math.max(500, Math.min(5000, (BO_HLEN + 12) * (T / tf) + (int) p.p3 + 60));
        }
        if (!BR.equals(id)) return 500;
        int T = Math.max((int) p.p5 * 60, tf);
        int K = (int) Math.ceil(4 * p.p4) + 1;
        int need = (K + 3) * (T / tf) + 60;
        return Math.max(500, Math.min(5000, need));
    }

    /** extra candles a test must load before its first day (warm-up) */
    static long extraCandles(String id, int tf) {
        if (TP.equals(id)) return (long) (TP_MIN + 200) * (Math.max(TP_H1, tf) / tf) + 260;
        if (TD.equals(id)) return 3L * 86400L / tf + 260;
        if (SM.equals(id)) return 60L * (Math.max(TP_H1, tf) / tf) + 260;
        if (IB.equals(id)) return 64L * (86400L / tf) + 260;      // worst case: 60 day average plus 4 days
        if (isCf(id)) return 240L * 12L + 260;       // worst case: higher time frame = chart x 12, 240 bars (the trend is known after 200)
        return 260;
    }

    /** text lines for the settings used, shown in a test record */
    static String stdText(String id, P p) {
        if (RS.equals(id)) return "RSI(14) level " + fn(p.p3) + " (sell uses " + fn(100 - p.p3) + "), stop buffer " + fn(p.p4) + " x ATR";
        if (ST.equals(id)) return "Supertrend ATR period " + (int) p.p3 + ", factor " + fn(p.p4);
        if (DN.equals(id)) return "Channel " + (int) p.p3 + " candles, stop " + fn(p.p4) + " x ATR";
        if (MC.equals(id)) return "MACD 12/26/9, stop behind the last " + (int) p.p3 + " candles plus " + fn(p.p4) + " x ATR";
        if (PA.equals(id)) return "Support / resistance over " + (int) p.p3 + " candles, stop buffer " + fn(p.p4) + " x ATR";
        if (TP.equals(id)) return "H1 EMA50 vs EMA200 sets the side (needs 200 H1 bars of history), pullback to the chart EMA20 within the last 3 candles, engulfing candle closing back on the trend side of EMA20, only " + TP_FROM + ":00 to " + TP_TO + ":00 UTC, stop behind the last " + (int) p.p3 + " candles plus " + fn(p.p4) + " x ATR, most " + (p.p5 > 0 ? fn(p.p5) : "no limit of") + " signals per UTC day (take profit 1:2 from the exit choice)";
        if (TD.equals(id)) return "Daily bias: previous UTC day high or low swept and closed back inside (long after a low sweep, short after a high sweep); the last 1H candle must have closed in the half that agrees; then a push of at least " + fn(p.p3) + " x ATR away from the last opposite coloured candle (that candle is the order block); entry when price comes back into the order block; stop beyond the order block plus " + fn(p.p4) + " x ATR (take profit 1:2 from the exit choice)";
        if (TR.equals(id)) return "Three must agree: Supertrend (10, 3) colour = direction; Fisher Transform (9) turns and crosses its signal line while passing zero in that direction (not when the Fisher keeps turning: more than 3 turns in 10 candles = sideways, skipped); ADX (14) is rising on that signal candle. Entry: within " + (int) p.p3 + " candles after the signal candle a candle closes beyond its high (buy) or low (sell) while the Supertrend colour still agrees. Stop beyond the signal candle and the candle before it plus " + fn(p.p4) + " x ATR, at least 0.3 x ATR (take profit and exit from the exit choice; the PDF exits when the Supertrend changes colour, closest is Trailing SL)";
        if (EF.equals(id)) return "Fade of an exhausted move: the candle before the signal closed at least " + fn(p.p3) + " x ATR beyond both the 9 EMA and the average price of the UTC day (a stand-in for VWAP, Deriv has no volume), after at least 3 of the 4 candles before it ran the same way; that candle is an exhaustion candle (long wick on the far side, small body, or opposite colour); entry when the next candle closes back through it (below its low to sell, above its high to buy); stop beyond the exhaustion candle plus " + fn(p.p4) + " x ATR, at least 0.3 x ATR (take profit 1:2 from the exit choice)";
        if (TB.equals(id)) return "Trendline break: a line through the last two swing highs (sloping down) or swing lows (sloping up), swing size " + (int) p.p3 + " candles each side, 5 to 80 candles old; a candle closes through it in the trade direction with the close on the right side of the 200 EMA and a candle at least " + fn(p.p4) + " x the average candle size (stand-in for volume, 0 = off); stop behind the last 5 candles plus 0.3 x ATR (at least 0.5 x ATR, trade skipped if bigger than 3 x ATR); take profit 1:2 from the exit choice";
        if (IB.equals(id)) return "Daily candles built from the chart candles (UTC days). Setup: the last two finished days both had their LOW above their " + (int) p.p3 + "-day average (buy) or their HIGH below it (sell). Entry: a chart candle closes beyond the highest high (buy) or lowest low (sell) of those two days, once per side per day. Stop: beyond the lowest low (buy) or highest high (sell) of those two days, plus " + fn(p.p4) + " x daily ATR, at least 0.3 x chart ATR (take profit 1:2 from the exit choice). Not built: her stop on the opposite average signal, adding to the position, the OBV or Wyckoff and fundamental checks";
        if (isCf(id)) return "Score of 5 confirmations (EMA50 above / below EMA200 with price on that side, higher time frame = chart x " + (int) p.p4 + " trend, trending market: ADX above " + fn(p.adx) + " and efficiency ratio above 0.25, RSI side of 50, Supertrend 10 / 3 direction) must be at least " + (int) p.p3 + ", plus a trigger: pullback to EMA20 that closes back in the trend direction, or a Supertrend flip; skips wild candles (range above 3 x ATR)" + (C2.equals(id) ? " and news spikes (ATR above " + fn(p.p5) + " x its 50 candle average)" : "") + "; stop behind the last 5 candles plus 0.3 x ATR (at least 0.5 x ATR, trade skipped if bigger than 3 x ATR); take profit 1:2 from the exit choice";
        if (SM.equals(id)) return "H1 structure (higher highs and higher lows = long, lower highs and lower lows = short; " + (p.p5 >= 0.5 ? "must agree" : "ignored") + "), swing size " + (int) p.p3 + " candles each side, liquidity sweep of the last swing low / high that closes back inside within " + SM_RECLAIM + " candles, then a close beyond the last swing high / low (change of character) within " + SM_WAIT + " candles, entry when price returns into the order block or fair value gap in the discount half (premium half for sells) within " + SM_RETRACE + " candles, only " + SM_FROM + ":00 to " + SM_TO + ":00 UTC, stop beyond the sweep extreme plus " + fn(p.p4) + " x ATR (take profit 1:2 from the exit choice)";
        if (BO.equals(id)) return "Breakout of the " + (int) p.p3 + " candle high or low (buffer 0.1 x ATR), candle body at least 0.6 x ATR, close in the outer 30 % of the candle, range under 5 x ATR, price on the right side of EMA50 and of the 15 min EMA50, at least 15 candles since the last signal, stop " + fn(p.p4) + " x ATR (take profit 1:2 from the exit choice)";
        return (p.p3 >= 0.5 ? "Waits for the trend to flip after the signal" : "Trades at once when the trend agrees") + ", trend bandwidth " + fn(p.p4) + ", trend time frame " + fn(p.p5) + " min (at least the chart time frame)";
    }

    static String fn(double v) { return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v); }

    /** Candles plus the indicators the strategies use. */
    static class Ctx {
        Strat.Ind x;
        double[] bas, up, lo;
        long[] ep;
        int tf;
        double[] rsi, macd, sig;
        // Supertrend (rebuilt when its settings change)
        double[] stLine;
        int[] stDir;
        int stPer = -1;
        double stF = -1;
        // BB Reclaim trend: 1 up, -1 down, 0 not known yet
        int[] brT;
        double brBw = -1;
        int brTm = -1;
        // Breakout v2 Strict: close and EMA of the last finished 15 minute bar, for every candle (NaN = not known yet)
        double[] boHc, boHe;
        // Trend Pullback: H1 EMA50 / EMA200 of the last finished H1 bar for every candle, and the trend (1, -1, 0 = not known yet)
        double[] tpE50, tpE200;
        int[] tpT;
        // 3 Candle Top Down: previous UTC day high / low, and high / low / close of the last finished H1 bar (NaN = not known yet)
        double[] pdh, pdl, hph, hpl, hpc;
        // SMC: H1 structure bias (1 = higher highs and higher lows, -1 = lower highs and lower lows, 0 = mixed) of the last finished H1 bar
        int[] smB;
        // Confluence Engine: higher time frame (chart x cfM) trend of the last finished bar: EMA50 vs EMA200 (1, -1, 0 = not known yet)
        int[] cfH;
        int cfM = -1;
        // 18-Day MA Breakout: for every candle, from the last two finished UTC days (NaN = no setup)
        double[] ibLvlL, ibStopL, ibLvlS, ibStopS, ibAtr;
        int ibN = -1;
        // Exhaustion Fade: 9 EMA and the average price of the UTC day, per candle
        double[] ema9, dayAvg;
        // Triple Indicator: Fisher Transform (9), its signal line is the previous value
        double[] fi;
    }

    static Ctx ctx(Strat.Ind x) { return ctx(x, null, 60); }

    static Ctx ctx(Strat.Ind x, long[] ep, int tf) {
        Ctx k = new Ctx();
        k.x = x;
        k.ep = ep;
        k.tf = tf;
        int n = x.n;
        k.bas = new double[n]; k.up = new double[n]; k.lo = new double[n];
        for (int i = BBLEN - 1; i < n; i++) {
            double s = 0, q = 0;
            for (int a = i - BBLEN + 1; a <= i; a++) s += x.c[a];
            double m = s / BBLEN;
            for (int a = i - BBLEN + 1; a <= i; a++) q += (x.c[a] - m) * (x.c[a] - m);
            double sd = Math.sqrt(q / BBLEN);
            k.bas[i] = m; k.up[i] = m + BBDEV * sd; k.lo[i] = m - BBDEV * sd;
        }
        // RSI(14), Wilder smoothing
        k.rsi = new double[n];
        double ag = 0, al = 0;
        for (int i = 1; i < n; i++) {
            double ch = x.c[i] - x.c[i - 1], g = ch > 0 ? ch : 0, ls = ch < 0 ? -ch : 0;
            if (i <= 14) { ag += g / 14; al += ls / 14; }
            else { ag = (ag * 13 + g) / 14; al = (al * 13 + ls) / 14; }
            k.rsi[i] = i < 14 ? 50 : (al == 0 ? 100 : 100 - 100 / (1 + ag / al));
        }
        // MACD 12 / 26 / 9
        double[] e12 = Strat.ema(x.c, 12), e26 = Strat.ema(x.c, 26);
        k.macd = new double[n];
        for (int i = 0; i < n; i++) k.macd[i] = e12[i] - e26[i];
        k.sig = Strat.ema(k.macd, 9);
        return k;
    }

    /** Supertrend line and direction (1 up, -1 down) for the given ATR period and factor; rebuilt only when they change. */
    static void ensureSt(Ctx k, int per, double f) {
        if (k.stDir != null && k.stPer == per && k.stF == f) return;
        int n = k.x.n;
        double[] h = k.x.h, l = k.x.l, c = k.x.c;
        double[] atr = new double[n], fu = new double[n], fd = new double[n];
        k.stLine = new double[n];
        k.stDir = new int[n];
        for (int i = 0; i < n; i++) {
            double tr = i == 0 ? h[0] - l[0] : Math.max(h[i] - l[i], Math.max(Math.abs(h[i] - c[i - 1]), Math.abs(l[i] - c[i - 1])));
            atr[i] = i == 0 ? tr : (atr[i - 1] * (per - 1) + tr) / per;
            double hl2 = (h[i] + l[i]) / 2, up = hl2 - f * atr[i], dn = hl2 + f * atr[i];
            if (i == 0) { fu[i] = up; fd[i] = dn; k.stDir[i] = 1; k.stLine[i] = up; continue; }
            fu[i] = (up > fu[i - 1] || c[i - 1] < fu[i - 1]) ? up : fu[i - 1];
            fd[i] = (dn < fd[i - 1] || c[i - 1] > fd[i - 1]) ? dn : fd[i - 1];
            int d = k.stDir[i - 1];
            if (d == -1 && c[i] > fd[i - 1]) d = 1;
            else if (d == 1 && c[i] < fu[i - 1]) d = -1;
            k.stDir[i] = d;
            k.stLine[i] = d == 1 ? fu[i] : fd[i];
        }
        k.stPer = per;
        k.stF = f;
    }

    /**
     * BB Reclaim trend (the TradingView indicator "BB Reclaim + Trend Filter"): an ALMA of the closes on the trend time frame
     * (5, 15, 30 or 60 minutes as set, or the chart's own time frame when that is slower). Trend is up when the ALMA now (live bar) is above the
     * ALMA one trend bar ago. ALMA offset 1.0 and sigma 500/bw give a Gaussian of width bw bars ending at the newest bar,
     * so a window of 4 x bw bars is the same as the indicator's 500 (the rest has no weight).
     */
    static void ensureBr(Ctx k, double bw, int tmin) {
        if (k.brT != null && k.brBw == bw && k.brTm == tmin) return;
        int n = k.x.n;
        long[] ep = k.ep;
        int T = Math.max(tmin * 60, k.tf);
        int K = (int) Math.ceil(4 * bw) + 1;
        double[] w = new double[K + 1];
        double ws = 0;
        for (int q = 0; q <= K; q++) { w[q] = Math.exp(-(double) q * q / (2 * bw * bw)); ws += w[q]; }
        int[] t = new int[n];
        double[] bc = new double[n + 1];
        int b = -1;
        long last = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            long bk = ep == null ? i : ep[i] / T;
            if (bk != last) { b++; last = bk; }
            bc[b] = k.x.c[i];                 // the bar in progress carries the newest close
            if (b >= K + 1) {
                double a = 0, cc = 0;
                for (int q = 0; q <= K; q++) { a += w[q] * bc[b - q]; cc += w[q] * bc[b - 1 - q]; }
                t[i] = (a / ws) > (cc / ws) ? 1 : -1;
            }
        }
        k.brT = t;
        k.brBw = bw;
        k.brTm = tmin;
    }

    /** Breakout v2 Strict: the close and the EMA(50) of the 15 minute bar that finished before each candle (like request.security with lookahead on and [1]). */
    static void ensureBo(Ctx k) {
        if (k.boHc != null) return;
        int n = k.x.n;
        long[] ep = k.ep;
        int T = Math.max(BO_HTF, k.tf);
        double[] bc = new double[n + 1];
        int[] bi = new int[n];
        int b = -1;
        long last = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            long bk = ep == null ? i : ep[i] / T;
            if (bk != last) { b++; last = bk; }
            bc[b] = k.x.c[i];
            bi[i] = b;
        }
        double[] cl = new double[b + 1];
        for (int q = 0; q <= b; q++) cl[q] = bc[q];
        double[] em = Strat.ema(cl, BO_HLEN);
        k.boHc = new double[n];
        k.boHe = new double[n];
        for (int i = 0; i < n; i++) {
            int pb = bi[i] - 1;
            if (pb >= 1) { k.boHc[i] = cl[pb]; k.boHe[i] = em[pb]; } else { k.boHc[i] = Double.NaN; k.boHe[i] = Double.NaN; }
        }
    }

    /** Trend Pullback: EMA50 and EMA200 on H1 bars built from the chart candles. Only the bar that finished before each candle is used. */
    static void ensureTp(Ctx k) {
        if (k.tpT != null) return;
        int n = k.x.n;
        long[] ep = k.ep;
        int T = Math.max(TP_H1, k.tf);
        double[] bc = new double[n + 1];
        int[] bi = new int[n];
        int b = -1;
        long last = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            long bk = ep == null ? i / Math.max(1, T / k.tf) : ep[i] / T;
            if (bk != last) { b++; last = bk; }
            bc[b] = k.x.c[i];
            bi[i] = b;
        }
        double[] cl = new double[b + 1];
        for (int q = 0; q <= b; q++) cl[q] = bc[q];
        double[] e50 = Strat.ema(cl, 50), e200 = Strat.ema(cl, 200);
        k.tpE50 = new double[n]; k.tpE200 = new double[n]; k.tpT = new int[n];
        for (int i = 0; i < n; i++) {
            int pb = bi[i] - 1;
            if (pb >= TP_MIN) {
                k.tpE50[i] = e50[pb]; k.tpE200[i] = e200[pb];
                k.tpT[i] = e50[pb] > e200[pb] ? 1 : e50[pb] < e200[pb] ? -1 : 0;
            } else { k.tpE50[i] = Double.NaN; k.tpE200[i] = Double.NaN; k.tpT[i] = 0; }
        }
    }

    /** 3 Candle Top Down: previous day range and the last finished H1 candle for every chart candle. */
    static void ensureTd(Ctx k) {
        if (k.pdh != null) return;
        int n = k.x.n;
        long[] ep = k.ep;
        int T = Math.max(TP_H1, k.tf);
        k.pdh = new double[n]; k.pdl = new double[n]; k.hph = new double[n]; k.hpl = new double[n]; k.hpc = new double[n];
        double[] h = k.x.h, l = k.x.l, c = k.x.c;
        long curDay = Long.MIN_VALUE, curBar = Long.MIN_VALUE;
        double dH = 0, dL = 0, pH = Double.NaN, pL = Double.NaN;
        int dCnt = 0;
        double bH = 0, bL = 0, bC = 0, qH = Double.NaN, qL = Double.NaN, qC = Double.NaN;
        boolean haveBar = false;
        for (int i = 0; i < n; i++) {
            long day = ep == null ? i / Math.max(1, 86400 / k.tf) : ep[i] / 86400L;
            long bar = ep == null ? i / Math.max(1, T / k.tf) : ep[i] / T;
            if (day != curDay) {
                if (curDay != Long.MIN_VALUE && dCnt >= 12) { pH = dH; pL = dL; }
                curDay = day; dCnt = 0;
            }
            if (bar != curBar) {
                if (haveBar) { qH = bH; qL = bL; qC = bC; }
                curBar = bar; haveBar = false;
            }
            // the values for candle i use only what finished before it (the day / H1 bar it belongs to is still open)
            k.pdh[i] = pH; k.pdl[i] = pL;
            k.hph[i] = qH; k.hpl[i] = qL; k.hpc[i] = qC;
            if (dCnt == 0) { dH = h[i]; dL = l[i]; } else { dH = Math.max(dH, h[i]); dL = Math.min(dL, l[i]); }
            dCnt++;
            if (!haveBar) { bH = h[i]; bL = l[i]; haveBar = true; } else { bH = Math.max(bH, h[i]); bL = Math.min(bL, l[i]); }
            bC = c[i];
        }
    }

    /** Confluence Engine: trend on bars of (chart time frame x mult), same as the indicator's request.security of the previous finished bar. */
    static void ensureCf(Ctx k, int mult) {
        if (k.cfH != null && k.cfM == mult) return;
        int n = k.x.n;
        long[] ep = k.ep;
        long T = (long) k.tf * mult;
        double[] bc = new double[n + 1];
        int[] bi = new int[n];
        int b = -1;
        long last = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            long bk = ep == null ? i / mult : ep[i] / T;
            if (bk != last) { b++; last = bk; }
            bc[b] = k.x.c[i];
            bi[i] = b;
        }
        double[] cl = new double[b + 1];
        for (int q = 0; q <= b; q++) cl[q] = bc[q];
        double[] e50 = Strat.ema(cl, 50), e200 = Strat.ema(cl, 200);
        k.cfH = new int[n];
        for (int i = 0; i < n; i++) {
            int pb = bi[i] - 1;
            k.cfH[i] = pb >= TP_MIN ? (e50[pb] > e200[pb] ? 1 : e50[pb] < e200[pb] ? -1 : 0) : 0;
        }
        k.cfM = mult;
    }

    /** Triple Indicator: Fisher Transform, the same formula as the TradingView built-in. */
    static void ensureFi(Ctx k) {
        if (k.fi != null) return;
        int n = k.x.n, len = 9;
        double[] h = k.x.h, l = k.x.l;
        k.fi = new double[n];
        double val = 0, f = 0;
        for (int i = 0; i < n; i++) {
            double hi = -1e300, lo = 1e300;
            for (int q = Math.max(0, i - len + 1); q <= i; q++) {
                double m = (h[q] + l[q]) / 2;
                hi = Math.max(hi, m); lo = Math.min(lo, m);
            }
            double hl2 = (h[i] + l[i]) / 2;
            double v = 0.66 * ((hl2 - lo) / Math.max(hi - lo, 0.001) - 0.5) + 0.67 * val;
            if (v > 0.99) v = 0.999; else if (v < -0.99) v = -0.999;
            val = v;
            f = 0.5 * Math.log((1 + val) / (1 - val)) + 0.5 * f;
            k.fi[i] = f;
        }
    }

    /** Exhaustion Fade: 9 EMA and the running average of the typical price since the UTC day started. */
    static void ensureEf(Ctx k) {
        if (k.ema9 != null) return;
        int n = k.x.n;
        k.ema9 = Strat.ema(k.x.c, 9);
        k.dayAvg = new double[n];
        long cur = Long.MIN_VALUE;
        double sum = 0;
        int cnt = 0;
        int per = Math.max(1, 86400 / k.tf);
        for (int i = 0; i < n; i++) {
            long day = k.ep == null ? i / per : k.ep[i] / 86400L;
            if (day != cur) { cur = day; sum = 0; cnt = 0; }
            sum += (k.x.h[i] + k.x.l[i] + k.x.c[i]) / 3.0;
            cnt++;
            k.dayAvg[i] = sum / cnt;
        }
    }

    /** Trendline Break: a swing high / low is confirmed R candles after it formed; keep the last two of each. */
    static void tbPivots(Ctx k, int i, int R, St st) {
        int pi = i - R;
        if (pi - R < 0) return;
        double[] h = k.x.h, l = k.x.l;
        boolean isH = true, isL = true;
        for (int a = pi - R; a <= pi + R; a++) {
            if (a == pi) continue;
            if (h[a] >= h[pi]) isH = false;
            if (l[a] <= l[pi]) isL = false;
        }
        if (isH) { st.tbH1 = st.tbH2; st.tbH1b = st.tbH2b; st.tbH2 = h[pi]; st.tbH2b = pi; }
        if (isL) { st.tbL1 = st.tbL2; st.tbL1b = st.tbL2b; st.tbL2 = l[pi]; st.tbL2b = pi; }
    }

    /** 18-Day MA Breakout: daily bars from the chart candles, the N day average of the closes, and the setup of the last two finished days. */
    static void ensureIb(Ctx k, int N) {
        if (k.ibLvlL != null && k.ibN == N) return;
        int n = k.x.n;
        long[] ep = k.ep;
        double[] h = k.x.h, l = k.x.l, c = k.x.c;
        int per = Math.max(1, 86400 / k.tf);
        java.util.ArrayList<double[]> days = new java.util.ArrayList<double[]>();   // {high, low, close}
        k.ibLvlL = new double[n]; k.ibStopL = new double[n]; k.ibLvlS = new double[n]; k.ibStopS = new double[n]; k.ibAtr = new double[n];
        long cur = Long.MIN_VALUE;
        double dh = 0, dl = 0, dc = 0;
        int cnt = 0;
        double[] ma = new double[0], atrD = new double[0];
        double lvL = Double.NaN, stL = Double.NaN, lvS = Double.NaN, stS = Double.NaN, at = Double.NaN;
        for (int i = 0; i < n; i++) {
            long day = ep == null ? i / per : ep[i] / 86400L;
            if (day != cur) {
                if (cur != Long.MIN_VALUE && cnt >= 12) {
                    days.add(new double[]{dh, dl, dc});
                    int m = days.size();
                    // the setup of the last two finished days (their own averages, like on a daily chart)
                    lvL = Double.NaN; stL = Double.NaN; lvS = Double.NaN; stS = Double.NaN; at = Double.NaN;
                    if (m >= N + 1) {
                        double[] d1 = days.get(m - 1), d2 = days.get(m - 2);
                        double m1 = 0, m2 = 0;
                        for (int q = m - N; q < m; q++) m1 += days.get(q)[2];
                        for (int q = m - 1 - N; q < m - 1; q++) m2 += days.get(q)[2];
                        m1 /= N; m2 /= N;
                        if (d1[1] > m1 && d2[1] > m2) { lvL = Math.max(d1[0], d2[0]); stL = Math.min(d1[1], d2[1]); }
                        if (d1[0] < m1 && d2[0] < m2) { lvS = Math.min(d1[1], d2[1]); stS = Math.max(d1[0], d2[0]); }
                        if (m >= 15) {
                            double sum = 0;
                            for (int q = m - 14; q < m; q++) {
                                double[] a = days.get(q), b = days.get(q - 1);
                                sum += Math.max(a[0] - a[1], Math.max(Math.abs(a[0] - b[2]), Math.abs(a[1] - b[2])));
                            }
                            at = sum / 14;
                        }
                    }
                }
                cur = day; cnt = 0;
            }
            if (cnt == 0) { dh = h[i]; dl = l[i]; } else { dh = Math.max(dh, h[i]); dl = Math.min(dl, l[i]); }
            dc = c[i];
            cnt++;
            k.ibLvlL[i] = lvL; k.ibStopL[i] = stL; k.ibLvlS[i] = lvS; k.ibStopS[i] = stS; k.ibAtr[i] = at;
        }
        k.ibN = N;
    }

    /** SMC: H1 structure bias from the last two swing highs and swing lows (pivot = higher / lower than 2 H1 bars each side). */
    static void ensureSm(Ctx k) {
        if (k.smB != null) return;
        int n = k.x.n;
        long[] ep = k.ep;
        int T = Math.max(TP_H1, k.tf);
        double[] bh = new double[n + 1], bl = new double[n + 1];
        int[] bi = new int[n];
        int b = -1;
        long last = Long.MIN_VALUE;
        for (int i = 0; i < n; i++) {
            long bk = ep == null ? i / Math.max(1, T / k.tf) : ep[i] / T;
            if (bk != last) { b++; last = bk; bh[b] = k.x.h[i]; bl[b] = k.x.l[i]; }
            else { bh[b] = Math.max(bh[b], k.x.h[i]); bl[b] = Math.min(bl[b], k.x.l[i]); }
            bi[i] = b;
        }
        int[] bias = new int[b + 1];
        double sh1 = Double.NaN, sh2 = Double.NaN, sl1 = Double.NaN, sl2 = Double.NaN;
        int cur = 0;
        int R = SM_H1R;
        for (int q = 0; q <= b; q++) {
            int pi = q - R;
            if (pi - R >= 0 && q < b + 1) {
                boolean isH = true, isL = true;
                for (int a = pi - R; a <= pi + R; a++) {
                    if (a == pi) continue;
                    if (bh[a] >= bh[pi]) isH = false;
                    if (bl[a] <= bl[pi]) isL = false;
                }
                if (isH) { sh1 = sh2; sh2 = bh[pi]; }
                if (isL) { sl1 = sl2; sl2 = bl[pi]; }
                if (!Double.isNaN(sh1) && !Double.isNaN(sl1)) {
                    if (sh2 > sh1 && sl2 > sl1) cur = 1;
                    else if (sh2 < sh1 && sl2 < sl1) cur = -1;
                    else cur = 0;
                }
            }
            bias[q] = cur;
        }
        k.smB = new int[n];
        for (int i = 0; i < n; i++) { int pb = bi[i] - 1; k.smB[i] = pb >= 0 ? bias[pb] : 0; }
    }

    /** SMC: a swing high / low on the chart is confirmed R candles after it formed. Keeps the latest of each. */
    static void smSwings(Ctx k, int i, int R, St st) {
        int pi = i - R;
        if (pi - R < 0) return;
        double[] h = k.x.h, l = k.x.l;
        boolean isH = true, isL = true;
        for (int a = pi - R; a <= pi + R; a++) {
            if (a == pi) continue;
            if (h[a] >= h[pi]) isH = false;
            if (l[a] <= l[pi]) isL = false;
        }
        if (isH) st.smSH = h[pi];
        if (isL) st.smSL = l[pi];
    }

    /** signal memory (armed set-ups, swings), rebuilt by replaying candles */
    static class St {
        int lastSig = -1000;    // Breakout v2 Strict: candle number of the last signal
        boolean bArm, sArm, sellF, buyF;
        int armed;              // BB Reclaim: 1 buy waiting for the trend, -1 sell waiting, 0 none
        double bH, sL, swH, swL;
        int bBar = -1, sBar = -1;
        // Trendline Break: the last two swing highs and swing lows (older = 1, newer = 2) with their candle numbers
        double tbH1, tbH2, tbL1, tbL2;
        int tbH1b = -1, tbH2b = -1, tbL1b = -1, tbL2b = -1;
        // Triple Indicator: the armed signal candle (1 = buy, -1 = sell, 0 = none)
        int trArm, trBar = -1000;
        double trHi, trLo, trSl;
        long ibDay = -1;        // 18-Day MA Breakout: signals already taken today
        boolean ibL, ibS;
        int tpN;                // Trend Pullback: signals on the current UTC day
        long tpDay = -1;
        long tdDay = -1;        // 3 Candle Top Down: UTC day of the memory below
        int tdBias;             // 1 long, -1 short, 0 none
        boolean tdSwL, tdSwH, obArm;
        int rBar = -1, obBar = -1, obPush = -1;
        double rH, rL, obH, obL;
        // SMC
        double smSH, smSL;                      // latest confirmed swing high / low (0 = none yet)
        int smDir, smStage, smStart = -1000, smExtBar = -1, smBrkBar = -1;   // stage 1 = waiting for the change of character, 2 = waiting for the return into the zone
        double smExt, smBrk, smBrkHi, smTop, smBot;
        double[] smPLvl = new double[2], smPExt = new double[2];             // sweeps waiting for their reclaim (0 = long, 1 = short)
        int[] smPBar = new int[]{-1000, -1000};
    }

    static class Res {
        boolean[] ok = new boolean[NF];
        String[] nm = new String[NF];
        String[] dt = new String[NF];
        boolean buy, fire;
        double entry, sl;
        String info = "";
    }

    /** Look at closed candle i. Moves the memory on. en[ADX] false = ADX flag switched off. */
    static Res step(String id, Ctx k, int i, St st, P p, boolean[] en) {
        Res r = new Res();
        Strat.Ind x = k.x;
        double[] o = x.o, h = x.h, l = x.l, c = x.c;
        r.entry = c[i];
        boolean adxOk = adxFree(id) || x.ax[i] > p.adx;     // Confluence Engine: ADX is part of the score, the flag always passes
        boolean extraOk = true;      // update 20: Trend Pullback day limit
        r.ok[ADX] = adxOk;
        r.nm[ADX] = "ADX above " + f(p.adx);
        r.dt[ADX] = "ADX now " + f(x.ax[i]);
        boolean a, b;
        if (BB.equals(id)) {
            double lo1 = k.lo[i], lo2 = k.lo[i - 1], up1 = k.up[i], up2 = k.up[i - 1];
            boolean rb1 = o[i] < lo1 && c[i] < lo1 && l[i] < lo1 && h[i] < lo1;
            boolean rb2 = o[i - 1] < lo2 && c[i - 1] < lo2 && l[i - 1] < lo2 && h[i - 1] < lo2;
            boolean rs1 = o[i] > up1 && c[i] > up1 && l[i] > up1 && h[i] > up1;
            boolean rs2 = o[i - 1] > up2 && c[i - 1] > up2 && l[i - 1] > up2 && h[i - 1] > up2;
            boolean buySig = (rb1 || rb2) && c[i] > lo1 && c[i - 1] <= lo2;
            boolean sellSig = (rs1 || rs2) && c[i] < up1 && c[i - 1] >= up2;
            r.buy = buySig ? true : sellSig ? false : c[i] < k.bas[i];
            a = r.buy ? (rb1 || rb2) : (rs1 || rs2);
            b = r.buy ? (c[i] > lo1 && c[i - 1] <= lo2) : (c[i] < up1 && c[i - 1] >= up2);
            r.nm[0] = r.buy ? "A candle was fully below the lower band" : "A candle was fully above the upper band";
            r.dt[0] = "lower " + f(lo1) + "  upper " + f(up1);
            r.nm[1] = r.buy ? "Last candle closed back above the lower band" : "Last candle closed back below the upper band";
            r.dt[1] = "close " + f(c[i]) + " (before: " + f(c[i - 1]) + ")";
            r.sl = r.buy ? l[i] : h[i];
        } else if (SB.equals(id)) {
            int maxArm = (int) p.p3;
            boolean below = o[i] < k.lo[i] && h[i] < k.lo[i] && l[i] < k.lo[i] && c[i] < k.lo[i];
            boolean above = o[i] > k.up[i] && h[i] > k.up[i] && l[i] > k.up[i] && c[i] > k.up[i];
            if (below) { st.bArm = true; st.bH = h[i]; st.bBar = i; }
            else if (st.bArm && maxArm > 0 && i - st.bBar > maxArm) st.bArm = false;
            if (above) { st.sArm = true; st.sL = l[i]; st.sBar = i; }
            else if (st.sArm && maxArm > 0 && i - st.sBar > maxArm) st.sArm = false;
            boolean bSig = st.bArm && c[i] > st.bH, sSig = st.sArm && c[i] < st.sL;
            r.buy = bSig ? true : sSig ? false : (st.bArm && !st.sArm) ? true : (st.sArm && !st.bArm) ? false : c[i] < k.bas[i];
            a = r.buy ? st.bArm : st.sArm;
            b = r.buy ? bSig : sSig;
            r.nm[0] = r.buy ? "Set-up armed (a candle was fully below the lower band)" : "Set-up armed (a candle was fully above the upper band)";
            r.dt[0] = a ? ("reference " + (r.buy ? "high " + f(st.bH) : "low " + f(st.sL))) : "not armed";
            r.nm[1] = r.buy ? "Candle closed above the reference high" : "Candle closed below the reference low";
            r.dt[1] = "close " + f(c[i]);
            double d = p.p4 * PT;
            r.sl = r.buy ? c[i] - d : c[i] + d;
        } else if (SN.equals(id)) {
            boolean known = st.swH > 0 && st.swL > 0 && st.swH > st.swL;
            double leg = known ? st.swH - st.swL : 0, off = leg / p.p4;
            double sT = st.swH + off, bT = st.swL - off;
            boolean sTouch = known && !st.sellF && h[i] >= sT, bTouch = known && !st.buyF && l[i] <= bT;
            r.buy = sTouch ? false : bTouch ? true : c[i] < (st.swH + st.swL) / 2;
            a = known;
            b = r.buy ? bTouch : sTouch;
            r.nm[0] = "Swing high and swing low known";
            r.dt[0] = known ? ("high " + f(st.swH) + "  low " + f(st.swL)) : "no swings yet";
            r.nm[1] = r.buy ? "Price touched the buy trigger (below the swing low)" : "Price touched the sell trigger (above the swing high)";
            r.dt[1] = known ? ("trigger " + f(r.buy ? bT : sT) + "  candle " + f(r.buy ? l[i] : h[i])) : "";
            r.sl = sniperSl(k, i, r.buy, true);
        } else {
            double[] E = x.E200;
            double atr = x.atr[i];
            boolean up200 = c[i] > E[i], dn200 = c[i] < E[i];
            String ma = f(E[i]);
            if (RS.equals(id)) {
                double lv = p.p3, rs0 = k.rsi[i], rs1 = k.rsi[i - 1];
                boolean bc = rs1 < lv && rs0 >= lv, sc = rs1 > 100 - lv && rs0 <= 100 - lv;
                r.buy = bc ? true : sc ? false : up200;
                a = r.buy ? up200 : dn200;
                b = r.buy ? bc : sc;
                r.nm[0] = r.buy ? "Price above EMA200 (uptrend)" : "Price below EMA200 (downtrend)";
                r.dt[0] = "close " + f(c[i]) + "  EMA200 " + ma;
                r.nm[1] = r.buy ? "RSI crossed back up through " + fn(lv) : "RSI crossed back down through " + fn(100 - lv);
                r.dt[1] = "RSI now " + f(rs0) + " (before " + f(rs1) + ")";
                double ext = r.buy ? l[i] : h[i];
                for (int q = i - 4; q < i; q++) ext = r.buy ? Math.min(ext, l[q]) : Math.max(ext, h[q]);
                r.sl = r.buy ? ext - p.p4 * atr : ext + p.p4 * atr;
            } else if (ST.equals(id)) {
                ensureSt(k, (int) p.p3, p.p4);
                boolean fu = k.stDir[i] == 1 && k.stDir[i - 1] == -1, fd = k.stDir[i] == -1 && k.stDir[i - 1] == 1;
                r.buy = fu ? true : fd ? false : k.stDir[i] == 1;
                a = r.buy ? up200 : dn200;
                b = r.buy ? fu : fd;
                r.nm[0] = r.buy ? "Price above EMA200 (uptrend)" : "Price below EMA200 (downtrend)";
                r.dt[0] = "close " + f(c[i]) + "  EMA200 " + ma;
                r.nm[1] = r.buy ? "Supertrend just turned up" : "Supertrend just turned down";
                r.dt[1] = "line " + f(k.stLine[i]) + "  trend " + (k.stDir[i] == 1 ? "UP" : "DOWN");
                r.sl = k.stLine[i];
            } else if (DN.equals(id)) {
                int N = (int) p.p3;
                double hh = -1e18, ll = 1e18;
                for (int q = i - N; q < i; q++) { if (q < 0) continue; hh = Math.max(hh, h[q]); ll = Math.min(ll, l[q]); }
                boolean bu = c[i] > hh, sd = c[i] < ll;
                r.buy = bu ? true : sd ? false : up200;
                a = r.buy ? up200 : dn200;
                b = r.buy ? bu : sd;
                r.nm[0] = r.buy ? "Price above EMA200 (uptrend)" : "Price below EMA200 (downtrend)";
                r.dt[0] = "close " + f(c[i]) + "  EMA200 " + ma;
                r.nm[1] = r.buy ? "Closed above the " + N + " candle high" : "Closed below the " + N + " candle low";
                r.dt[1] = "close " + f(c[i]) + "  high " + f(hh) + "  low " + f(ll);
                r.sl = r.buy ? c[i] - p.p4 * atr : c[i] + p.p4 * atr;
            } else if (MC.equals(id)) {
                boolean cu = k.macd[i - 1] <= k.sig[i - 1] && k.macd[i] > k.sig[i];
                boolean cd = k.macd[i - 1] >= k.sig[i - 1] && k.macd[i] < k.sig[i];
                r.buy = cu ? true : cd ? false : up200;
                a = r.buy ? up200 : dn200;
                b = r.buy ? cu : cd;
                r.nm[0] = r.buy ? "Price above EMA200 (uptrend)" : "Price below EMA200 (downtrend)";
                r.dt[0] = "close " + f(c[i]) + "  EMA200 " + ma;
                r.nm[1] = r.buy ? "MACD crossed up through its signal line" : "MACD crossed down through its signal line";
                r.dt[1] = "MACD " + String.format(Locale.US, "%.3f", k.macd[i]) + "  signal " + String.format(Locale.US, "%.3f", k.sig[i]);
                int L = (int) p.p3;
                double ext = r.buy ? l[i] : h[i];
                for (int q = i - L + 1; q < i; q++) if (q >= 0) ext = r.buy ? Math.min(ext, l[q]) : Math.max(ext, h[q]);
                r.sl = r.buy ? ext - p.p4 * atr : ext + p.p4 * atr;
            } else if (PA.equals(id)) {
                int N = (int) p.p3;
                double sup = 1e18, res = -1e18;
                for (int q = i - N; q < i; q++) { if (q < 0) continue; sup = Math.min(sup, l[q]); res = Math.max(res, h[q]); }
                double body = Math.abs(c[i] - o[i]), rng = h[i] - l[i];
                double lowW = Math.min(o[i], c[i]) - l[i], upW = h[i] - Math.max(o[i], c[i]);
                boolean bullEng = c[i - 1] < o[i - 1] && c[i] > o[i] && c[i] >= o[i - 1] && o[i] <= c[i - 1];
                boolean bearEng = c[i - 1] > o[i - 1] && c[i] < o[i] && c[i] <= o[i - 1] && o[i] >= c[i - 1];
                boolean bullPin = rng > 0 && lowW >= 2 * body && lowW >= 0.6 * rng;
                boolean bearPin = rng > 0 && upW >= 2 * body && upW >= 0.6 * rng;
                boolean bp = bullEng || bullPin, sp2 = bearEng || bearPin;
                boolean atSup = l[i] <= sup + 0.25 * atr, atRes = h[i] >= res - 0.25 * atr;
                r.buy = (bp && atSup) ? true : (sp2 && atRes) ? false : bp ? true : sp2 ? false : c[i] < (sup + res) / 2;
                a = r.buy ? atSup : atRes;
                b = r.buy ? bp : sp2;
                r.nm[0] = r.buy ? "Price is at support (near the " + N + " candle low)" : "Price is at resistance (near the " + N + " candle high)";
                r.dt[0] = "support " + f(sup) + "  resistance " + f(res);
                r.nm[1] = r.buy ? "Bullish engulfing or hammer candle" : "Bearish engulfing or shooting star candle";
                r.dt[1] = (r.buy ? (bullEng ? "engulfing" : bullPin ? "hammer" : "no pattern") : (bearEng ? "engulfing" : bearPin ? "shooting star" : "no pattern"));
                r.sl = r.buy ? Math.min(l[i], l[i - 1]) - p.p4 * atr : Math.max(h[i], h[i - 1]) + p.p4 * atr;
            } else if (TP.equals(id)) {
                // TP: Trend Pullback. H1 EMA50 / EMA200 side, ADX (the shared flag), M15 pullback to EMA20, engulfing candle.
                ensureTp(k);
                double e20 = x.E20[i];
                int t = k.tpT[i];
                boolean upH = t == 1, dnH = t == -1;
                boolean bullEng = c[i - 1] < o[i - 1] && c[i] > o[i] && c[i] >= o[i - 1] && o[i] <= c[i - 1];
                boolean bearEng = c[i - 1] > o[i - 1] && c[i] < o[i] && c[i] <= o[i - 1] && o[i] >= c[i - 1];
                boolean touchB = false, touchS = false;
                for (int q = i - 2; q <= i; q++) { if (q < 0) continue; if (l[q] <= x.E20[q]) touchB = true; if (h[q] >= x.E20[q]) touchS = true; }
                boolean pbB = touchB && c[i] > e20 && bullEng, pbS = touchS && c[i] < e20 && bearEng;
                int hr = k.ep == null ? 12 : (int) (((k.ep[i] + k.tf) / 3600L) % 24L);
                boolean hrOk = hr >= TP_FROM && hr < TP_TO;
                long day = k.ep == null ? i / Math.max(1, 86400 / k.tf) : k.ep[i] / 86400L;
                if (st.tpDay != day) { st.tpDay = day; st.tpN = 0; }
                boolean dayOk = p.p5 <= 0 || st.tpN < (int) p.p5;
                extraOk = dayOk;
                r.buy = pbB ? true : pbS ? false : upH ? true : dnH ? false : c[i] > E[i];
                a = (r.buy ? upH : dnH) && hrOk;
                b = r.buy ? pbB : pbS;
                r.nm[0] = r.buy ? "H1 trend up (EMA50 above EMA200), inside trading hours" : "H1 trend down (EMA50 below EMA200), inside trading hours";
                r.dt[0] = Double.isNaN(k.tpE50[i]) ? "H1 trend not known yet (needs 200 H1 bars)" : "H1 EMA50 " + f(k.tpE50[i]) + "  EMA200 " + f(k.tpE200[i]) + "  hour " + hr + " UTC" + (hrOk ? "" : " (outside " + TP_FROM + "-" + TP_TO + ")") + (dayOk ? "" : "  (day limit reached)");
                r.nm[1] = r.buy ? "Pullback touched EMA20, bullish engulfing candle closed above it" : "Pullback touched EMA20, bearish engulfing candle closed below it";
                r.dt[1] = "EMA20 " + f(e20) + "  close " + f(c[i]) + "  touched " + ((r.buy ? touchB : touchS) ? "yes" : "no") + "  engulfing " + ((r.buy ? bullEng : bearEng) ? "yes" : "no");
                int L = (int) p.p3;
                double ext = r.buy ? l[i] : h[i];
                for (int q = i - L + 1; q < i; q++) if (q >= 0) ext = r.buy ? Math.min(ext, l[q]) : Math.max(ext, h[q]);
                r.sl = r.buy ? ext - p.p4 * atr : ext + p.p4 * atr;
            } else if (TD.equals(id)) {
                // TD: 3 Candle Top Down (video). Daily sweep gives the bias, the last 1H candle must agree, entry at the order block.
                ensureTd(k);
                long day = k.ep == null ? i / Math.max(1, 86400 / k.tf) : k.ep[i] / 86400L;
                if (st.tdDay != day) {
                    st.tdDay = day; st.tdBias = 0; st.tdSwL = false; st.tdSwH = false; st.obArm = false; st.rBar = -1;
                }
                double pdh = k.pdh[i], pdl = k.pdl[i];
                boolean known = !Double.isNaN(pdh) && !Double.isNaN(pdl);
                int oldBias = st.tdBias;
                if (known) {
                    if (l[i] < pdl) st.tdSwL = true;
                    if (h[i] > pdh) st.tdSwH = true;
                    if (st.tdSwL && c[i] > pdl) { st.tdBias = 1; st.tdSwL = false; }
                    if (st.tdSwH && c[i] < pdh) { st.tdBias = -1; st.tdSwH = false; }
                }
                if (st.tdBias != oldBias) { st.obArm = false; st.rBar = -1; }
                int bias = st.tdBias;
                boolean lg = bias == 1;
                double hph = k.hph[i], hpl = k.hpl[i], hpc = k.hpc[i];
                boolean h1Known = !Double.isNaN(hpc);
                boolean h1Ok = bias != 0 && h1Known && (lg ? hpc > (hph + hpl) / 2 : hpc < (hph + hpl) / 2);
                boolean hit = false;
                if (bias != 0) {
                    boolean red = c[i] < o[i], green = c[i] > o[i];
                    if (st.obArm) {
                        if (i - st.obBar > TD_EXPIRE) st.obArm = false;
                        else if (i > st.obPush) {
                            if (lg ? c[i] < st.obL : c[i] > st.obH) st.obArm = false;          // the order block was broken
                            else if (lg ? l[i] <= st.obH : h[i] >= st.obL) hit = true;          // price is back in the order block
                        }
                    }
                    if (!st.obArm) {
                        if (lg ? red : green) { st.rBar = i; st.rH = h[i]; st.rL = l[i]; }
                        else if (st.rBar >= 0 && i - st.rBar <= TD_PUSHWIN) {
                            boolean pushed = lg ? c[i] > st.rH + p.p3 * atr : c[i] < st.rL - p.p3 * atr;
                            if (pushed) { st.obArm = true; st.obH = st.rH; st.obL = st.rL; st.obBar = st.rBar; st.obPush = i; }
                        }
                    }
                }
                r.buy = bias == 1 ? true : bias == -1 ? false : (known ? c[i] > (pdh + pdl) / 2 : true);
                a = h1Ok;
                b = hit;
                r.nm[0] = r.buy ? "Bias long: previous day low swept and closed back inside, last 1H candle closed in its upper half" : "Bias short: previous day high swept and closed back inside, last 1H candle closed in its lower half";
                r.dt[0] = !known ? "previous day not known yet" : "prev day high " + f(pdh) + "  low " + f(pdl) + "  bias " + (bias == 1 ? "LONG" : bias == -1 ? "SHORT" : "none yet") + (h1Known ? "  1H close " + f(hpc) + " (range " + f(hpl) + " to " + f(hph) + ")" : "");
                r.nm[1] = r.buy ? "Price is back in the order block (last red candle before the push up)" : "Price is back in the order block (last green candle before the push down)";
                r.dt[1] = st.obArm ? "order block " + f(st.obL) + " to " + f(st.obH) : "no order block waiting";
                if (st.obArm) r.sl = r.buy ? st.obL - p.p4 * atr : st.obH + p.p4 * atr;
                else r.sl = r.buy ? l[i] - p.p4 * atr : h[i] + p.p4 * atr;
            } else if (SM.equals(id)) {
                // SM: SMC. H1 structure bias, liquidity sweep, change of character, return into the order block / fair value gap.
                ensureSm(k);
                int R = (int) p.p3;
                smSwings(k, i, R, st);
                int hr = k.ep == null ? 12 : (int) (((k.ep[i] + k.tf) / 3600L) % 24L);
                boolean kz = hr >= SM_FROM && hr < SM_TO;
                int bias = k.smB[i];
                boolean useB = p.p5 >= 0.5;
                boolean hit = false;
                // 1. the running set-up
                if (st.smDir != 0) {
                    boolean lg0 = st.smDir == 1;
                    if (st.smStage == 1) {
                        if (lg0 ? l[i] < st.smExt : h[i] > st.smExt) { st.smExt = lg0 ? l[i] : h[i]; st.smExtBar = i; }
                        if (i - st.smStart > SM_WAIT) st.smDir = 0;
                        else if (lg0 ? c[i] > st.smBrk : c[i] < st.smBrk) {
                            // change of character: build the order block and the fair value gap of the move
                            double hiMove = h[i], loMove = l[i];
                            for (int q = st.smExtBar; q <= i; q++) { hiMove = Math.max(hiMove, h[q]); loMove = Math.min(loMove, l[q]); }
                            st.smBrkHi = lg0 ? hiMove : loMove;
                            double top = Double.NaN, bot = Double.NaN;
                            for (int q = st.smExtBar; q >= Math.max(1, st.smExtBar - 5); q--) {
                                if (lg0 ? c[q] < o[q] : c[q] > o[q]) { top = h[q]; bot = l[q]; break; }
                            }
                            for (int q = i - 1; q > st.smExtBar && q >= 1; q--) {
                                if (lg0 && l[q + 1] > h[q - 1]) { top = Double.isNaN(top) ? l[q + 1] : Math.max(top, l[q + 1]); bot = Double.isNaN(bot) ? h[q - 1] : Math.min(bot, h[q - 1]); break; }
                                if (!lg0 && h[q + 1] < l[q - 1]) { top = Double.isNaN(top) ? l[q - 1] : Math.max(top, l[q - 1]); bot = Double.isNaN(bot) ? h[q + 1] : Math.min(bot, h[q + 1]); break; }
                            }
                            if (Double.isNaN(top)) st.smDir = 0;
                            else { st.smStage = 2; st.smBrkBar = i; st.smTop = top; st.smBot = bot; }
                        }
                    } else {
                        if (i - st.smBrkBar > SM_RETRACE) st.smDir = 0;
                        else if (lg0 ? c[i] < st.smExt : c[i] > st.smExt) st.smDir = 0;          // the sweep extreme was taken out: set-up is dead
                        else if (i > st.smBrkBar) {
                            double eq = (st.smExt + st.smBrkHi) / 2;
                            boolean touch = lg0 ? l[i] <= st.smTop : h[i] >= st.smBot;
                            boolean disc = lg0 ? c[i] <= eq : c[i] >= eq;
                            hit = touch && disc && (lg0 ? c[i] >= st.smBot : c[i] <= st.smTop) && kz;
                        }
                    }
                }
                // 2. sweeps waiting for their reclaim and new sweeps (long = 0, short = 1)
                for (int sIdx = 0; sIdx < 2; sIdx++) {
                    boolean lg1 = sIdx == 0;
                    double lvl = lg1 ? st.smSL : st.smSH;
                    if (lvl > 0 && (lg1 ? l[i] < lvl : h[i] > lvl)) {
                        if (st.smPBar[sIdx] < 0 || i - st.smPBar[sIdx] > SM_RECLAIM || st.smPLvl[sIdx] != lvl) { st.smPLvl[sIdx] = lvl; st.smPExt[sIdx] = lg1 ? l[i] : h[i]; st.smPBar[sIdx] = i; }
                        else st.smPExt[sIdx] = lg1 ? Math.min(st.smPExt[sIdx], l[i]) : Math.max(st.smPExt[sIdx], h[i]);
                    }
                    if (st.smPBar[sIdx] >= 0 && i - st.smPBar[sIdx] <= SM_RECLAIM && (lg1 ? c[i] > st.smPLvl[sIdx] : c[i] < st.smPLvl[sIdx])) {
                        double brk = lg1 ? st.smSH : st.smSL;
                        boolean biasOk = !useB || (lg1 ? bias == 1 : bias == -1);
                        boolean free = st.smDir == 0 || st.smDir != (lg1 ? 1 : -1);
                        if (biasOk && free && brk > 0 && (lg1 ? brk > c[i] : brk < c[i])) {
                            st.smDir = lg1 ? 1 : -1; st.smStage = 1; st.smStart = i; st.smExt = st.smPExt[sIdx]; st.smExtBar = st.smPBar[sIdx]; st.smBrk = brk;
                        }
                        st.smPBar[sIdx] = -1000;
                    }
                }
                boolean lgd = st.smDir == 1;
                r.buy = st.smDir != 0 ? lgd : bias == 1 ? true : bias == -1 ? false : c[i] > E[i];
                a = (!useB || (r.buy ? bias == 1 : bias == -1)) && kz;
                b = hit;
                r.nm[0] = (useB ? (r.buy ? "H1 structure bullish (higher highs, higher lows)" : "H1 structure bearish (lower highs, lower lows)") : "H1 structure ignored") + ", inside trading hours";
                r.dt[0] = "H1 " + (bias == 1 ? "BULLISH" : bias == -1 ? "BEARISH" : "mixed") + "  hour " + hr + " UTC" + (kz ? "" : " (outside " + SM_FROM + "-" + SM_TO + ")");
                r.nm[1] = r.buy ? "Sweep of the swing low, change of character up, price back in the order block / fair value gap" : "Sweep of the swing high, change of character down, price back in the order block / fair value gap";
                r.dt[1] = st.smDir == 0 ? "no sweep set-up yet" : (st.smStage == 1 ? "sweep done at " + f(st.smExt) + ", waiting for a close beyond " + f(st.smBrk) : "zone " + f(st.smBot) + " to " + f(st.smTop) + ", waiting for price to return");
                if (st.smDir != 0) r.sl = r.buy ? st.smExt - p.p4 * atr : st.smExt + p.p4 * atr;
                else r.sl = r.buy ? l[i] - p.p4 * atr : h[i] + p.p4 * atr;
            } else if (isCf(id)) {
                // C1 / C2: Confluence Engine (copy of the TradingView indicators V1 and V2)
                boolean v2 = C2.equals(id);
                int mult = (int) p.p4, minSc = (int) p.p3;
                ensureCf(k, mult);
                ensureSt(k, 10, 3.0);
                int ht = k.cfH[i], sd = k.stDir[i];
                double ef = x.E50[i], es = E[i], rsv = k.rsi[i], e20 = x.E20[i];
                double den = 0;
                for (int q = i - 9; q <= i; q++) den += Math.abs(c[q] - c[q - 1]);
                double er = den > 0 ? Math.abs(c[i] - c[i - 10]) / den : 0;
                boolean regime = x.ax[i] > p.adx && er > 0.25;
                int scL = (ef > es && c[i] > es ? 1 : 0) + (ht == 1 ? 1 : 0) + (regime ? 1 : 0) + (rsv > 50 ? 1 : 0) + (sd == 1 ? 1 : 0);
                int scS = (ef < es && c[i] < es ? 1 : 0) + (ht == -1 ? 1 : 0) + (regime ? 1 : 0) + (rsv < 50 ? 1 : 0) + (sd == -1 ? 1 : 0);
                double lo5 = l[i], hi5 = h[i];
                for (int q = i - 4; q < i; q++) { lo5 = Math.min(lo5, l[q]); hi5 = Math.max(hi5, h[q]); }
                boolean pullL = lo5 <= e20 && c[i] > e20 && c[i] > h[i - 1] && c[i] > o[i];
                boolean pullS = hi5 >= e20 && c[i] < e20 && c[i] < l[i - 1] && c[i] < o[i];
                boolean flipUp = sd == 1 && k.stDir[i - 1] == -1, flipDn = sd == -1 && k.stDir[i - 1] == 1;
                boolean calm = (h[i] - l[i]) < 3 * atr;
                double avgAtr = 0;
                int cnt = 0;
                for (int q = Math.max(0, i - 49); q <= i; q++) { avgAtr += x.atr[q]; cnt++; }
                avgAtr /= Math.max(1, cnt);
                if (v2) calm = calm && atr < p.p5 * avgAtr;
                double slL = Math.min(lo5 - 0.3 * atr, c[i] - 0.5 * atr), slS = Math.max(hi5 + 0.3 * atr, c[i] + 0.5 * atr);
                boolean buyOk = (pullL || flipUp) && scL >= minSc && calm && (c[i] - slL) <= 3 * atr;
                boolean sellOk = (pullS || flipDn) && scS >= minSc && calm && (slS - c[i]) <= 3 * atr;
                boolean goL = buyOk && !sellOk, goS = sellOk && !buyOk;
                r.buy = goL ? true : goS ? false : scL != scS ? scL > scS : c[i] > es;
                a = (r.buy ? scL : scS) >= minSc && calm;
                b = r.buy ? goL : goS;
                r.nm[0] = "Score " + (r.buy ? scL : scS) + " of 5 (needs " + minSc + ")" + (v2 ? ", market calm (no wild candle, no news spike)" : ", no wild candle");
                r.dt[0] = "BUY " + scL + "/5  SELL " + scS + "/5  higher time frame " + (ht == 1 ? "UP" : ht == -1 ? "DOWN" : "not known yet") + "  RSI " + f(rsv) + "  ADX " + f(x.ax[i]) + "  efficiency " + f(er) + "  Supertrend " + (sd == 1 ? "UP" : "DOWN");
                r.nm[1] = r.buy ? "Pullback to EMA20 closed back up, or Supertrend just turned up" : "Pullback to EMA20 closed back down, or Supertrend just turned down";
                r.dt[1] = "pullback " + ((r.buy ? pullL : pullS) ? "yes" : "no") + "  Supertrend flip " + ((r.buy ? flipUp : flipDn) ? "yes" : "no") + "  stop distance " + f(r.buy ? c[i] - slL : slS - c[i]) + " (limit " + f(3 * atr) + ")";
                r.sl = r.buy ? slL : slS;
            } else if (TR.equals(id)) {
                // TR: Triple Indicator (KpsoClub Crazy Strategy #10): Supertrend + Fisher Transform + rising ADX
                ensureSt(k, 10, 3.0);
                ensureFi(k);
                int sd = k.stDir[i];
                double f0 = k.fi[i], s0 = k.fi[i - 1], f1 = k.fi[i - 1], s1 = k.fi[i - 2];
                boolean buyEv = (f0 > s0 && f1 <= s1 && f0 > 0) || (f0 > 0 && f1 <= 0 && f0 > s0);
                boolean sellEv = (f0 < s0 && f1 >= s1 && f0 < 0) || (f0 < 0 && f1 >= 0 && f0 < s0);
                boolean adxRise = x.ax[i] > x.ax[i - 1];
                int turns = 0;
                for (int q = i - 8; q <= i; q++) { double d1 = k.fi[q] - k.fi[q - 1], d0 = k.fi[q - 1] - k.fi[q - 2]; if ((d1 > 0) != (d0 > 0)) turns++; }
                boolean sideways = turns > 3;
                boolean hit = false;
                int hitDir = 0;
                double hitSl = 0;
                if (st.trArm != 0) {
                    if (i - st.trBar > (int) p.p3 || st.trArm != sd) st.trArm = 0;
                    else if (i > st.trBar && (st.trArm == 1 ? c[i] > st.trHi : c[i] < st.trLo)) { hit = true; hitDir = st.trArm; hitSl = st.trSl; }
                }
                if (!hit && !sideways && adxRise) {
                    if (sd == 1 && buyEv) { st.trArm = 1; st.trBar = i; st.trHi = h[i]; st.trLo = l[i]; st.trSl = Math.min(l[i - 1], l[i]); }
                    else if (sd == -1 && sellEv) { st.trArm = -1; st.trBar = i; st.trHi = h[i]; st.trLo = l[i]; st.trSl = Math.max(h[i - 1], h[i]); }
                }
                int armDir = hit ? hitDir : st.trArm;
                r.buy = armDir != 0 ? armDir == 1 : sd == 1;
                a = armDir != 0;
                b = hit;
                r.nm[0] = r.buy ? "Signal candle: Supertrend green, Fisher turned up through its signal line and zero, ADX rising" : "Signal candle: Supertrend red, Fisher turned down through its signal line and zero, ADX rising";
                r.dt[0] = "Supertrend " + (sd == 1 ? "GREEN" : "RED") + "  Fisher " + f(f0) + " (signal " + f(s0) + ")  ADX " + f(x.ax[i]) + (adxRise ? " rising" : " not rising") + "  Fisher turns in 10 candles " + turns + (sideways ? " (sideways, skipped)" : "");
                r.nm[1] = r.buy ? "A candle closed above the signal candle's high" : "A candle closed below the signal candle's low";
                r.dt[1] = armDir == 0 ? "no signal candle waiting" : "signal candle high " + f(st.trHi) + "  low " + f(st.trLo) + "  waiting " + (i - st.trBar) + " of " + (int) p.p3 + " candles";
                if (hit) r.sl = hitDir == 1 ? hitSl - p.p4 * atr : hitSl + p.p4 * atr;
                else if (st.trArm != 0) r.sl = st.trArm == 1 ? st.trSl - p.p4 * atr : st.trSl + p.p4 * atr;
                else r.sl = r.buy ? Math.min(l[i - 1], l[i]) - p.p4 * atr : Math.max(h[i - 1], h[i]) + p.p4 * atr;
            } else if (EF.equals(id)) {
                // EF: Exhaustion Fade (from the "80 % win rate" video, slides only; the VWAP is replaced by the day's average price)
                ensureEf(k);
                int bi = i - 1;
                double e9 = k.ema9[bi], av = k.dayAvg[bi];
                double rng = h[bi] - l[bi], body = Math.abs(c[bi] - o[bi]);
                double ext = p.p3 * atr;
                int upN = 0, dnN = 0;
                for (int q = i - 5; q <= i - 2; q++) { if (c[q] > o[q]) upN++; else if (c[q] < o[q]) dnN++; }
                boolean extUp = c[bi] - Math.max(e9, av) >= ext, extDn = Math.min(e9, av) - c[bi] >= ext;
                boolean exhTop = rng > 0 && ((h[bi] - Math.max(o[bi], c[bi])) / rng >= 0.4 || body / rng <= 0.3 || c[bi] < o[bi]);
                boolean exhBot = rng > 0 && ((Math.min(o[bi], c[bi]) - l[bi]) / rng >= 0.4 || body / rng <= 0.3 || c[bi] > o[bi]);
                boolean setS = extUp && upN >= 3, setL = extDn && dnN >= 3;
                boolean trS = c[i] < o[i] && c[i] < l[bi], trL = c[i] > o[i] && c[i] > h[bi];
                boolean sellOk = setS && exhTop && trS, buyOk = setL && exhBot && trL;
                r.buy = buyOk ? true : sellOk ? false : setL ? true : setS ? false : c[i] < e9;
                a = r.buy ? setL : setS;
                b = r.buy ? (exhBot && trL) : (exhTop && trS);
                r.nm[0] = r.buy ? "Price ran far BELOW the 9 EMA and the day's average, 3 of 4 candles down" : "Price ran far ABOVE the 9 EMA and the day's average, 3 of 4 candles up";
                r.dt[0] = "distance " + f(r.buy ? Math.min(e9, av) - c[bi] : c[bi] - Math.max(e9, av)) + " (needs " + f(ext) + ")  9 EMA " + f(e9) + "  day average " + f(av) + "  run " + (r.buy ? dnN : upN) + "/4";
                r.nm[1] = r.buy ? "Exhaustion candle at the low, then a candle closing above its high" : "Exhaustion candle at the top, then a candle closing below its low";
                r.dt[1] = "exhaustion " + ((r.buy ? exhBot : exhTop) ? "yes" : "no") + "  trigger candle " + ((r.buy ? trL : trS) ? "yes" : "no");
                r.sl = r.buy ? Math.min(l[bi], l[i]) - p.p4 * atr : Math.max(h[bi], h[i]) + p.p4 * atr;
            } else if (TB.equals(id)) {
                // TB: Trendline Break (from the @TRADEIQ2027 promo video, rules not shown: a close version)
                int R = (int) p.p3;
                tbPivots(k, i, R, st);
                double ar = 0;
                for (int q = i - 20; q < i; q++) ar += h[q] - l[q];
                ar /= 20;
                boolean big = p.p4 <= 0 || (h[i] - l[i]) >= p.p4 * ar;
                boolean dline = st.tbH1b >= 0 && st.tbH2b - st.tbH1b >= 5 && st.tbH1 > st.tbH2 && i - st.tbH2b <= 80;
                boolean aline = st.tbL1b >= 0 && st.tbL2b - st.tbL1b >= 5 && st.tbL1 < st.tbL2 && i - st.tbL2b <= 80;
                double slD = dline ? (st.tbH2 - st.tbH1) / (st.tbH2b - st.tbH1b) : 0, slA = aline ? (st.tbL2 - st.tbL1) / (st.tbL2b - st.tbL1b) : 0;
                double lvD = dline ? st.tbH2 + slD * (i - st.tbH2b) : Double.NaN, lvDp = dline ? st.tbH2 + slD * (i - 1 - st.tbH2b) : Double.NaN;
                double lvA = aline ? st.tbL2 + slA * (i - st.tbL2b) : Double.NaN, lvAp = aline ? st.tbL2 + slA * (i - 1 - st.tbL2b) : Double.NaN;
                boolean brkUp = dline && c[i] > lvD && c[i - 1] <= lvDp && c[i] > o[i];
                boolean brkDn = aline && c[i] < lvA && c[i - 1] >= lvAp && c[i] < o[i];
                double lo5 = l[i], hi5 = h[i];
                for (int q = i - 4; q < i; q++) { lo5 = Math.min(lo5, l[q]); hi5 = Math.max(hi5, h[q]); }
                double slL = Math.min(lo5 - 0.3 * atr, c[i] - 0.5 * atr), slS = Math.max(hi5 + 0.3 * atr, c[i] + 0.5 * atr);
                boolean buyOk = brkUp && c[i] > E[i] && big && (c[i] - slL) <= 3 * atr;
                boolean sellOk = brkDn && c[i] < E[i] && big && (slS - c[i]) <= 3 * atr;
                r.buy = buyOk ? true : sellOk ? false : dline ? true : aline ? false : c[i] > E[i];
                a = r.buy ? (dline && c[i] > E[i]) : (aline && c[i] < E[i]);
                b = r.buy ? buyOk : sellOk;
                r.nm[0] = r.buy ? "Falling trendline (last 2 swing highs) and the close is above the 200 EMA" : "Rising trendline (last 2 swing lows) and the close is below the 200 EMA";
                r.dt[0] = (r.buy ? (dline ? "line now " + f(lvD) : "no falling line") : (aline ? "line now " + f(lvA) : "no rising line")) + "  200 EMA " + f(E[i]) + "  close " + f(c[i]);
                r.nm[1] = r.buy ? "A bullish candle closed through the line, big enough" : "A bearish candle closed through the line, big enough";
                r.dt[1] = "break " + ((r.buy ? brkUp : brkDn) ? "yes" : "no") + "  candle size " + f(h[i] - l[i]) + " (needs " + f(p.p4 * ar) + ")  stop distance " + f(r.buy ? c[i] - slL : slS - c[i]) + " (limit " + f(3 * atr) + ")";
                r.sl = r.buy ? slL : slS;
            } else if (IB.equals(id)) {
                // IB: 18-Day MA Breakout (Inna Rosputnia, MoneyShow 2022), on daily bars built from the chart candles
                ensureIb(k, (int) p.p3);
                double lvl = k.ibLvlL[i], lvs = k.ibLvlS[i], dAtr = k.ibAtr[i];
                long day = k.ep == null ? i / Math.max(1, 86400 / k.tf) : k.ep[i] / 86400L;
                if (st.ibDay != day) { st.ibDay = day; st.ibL = false; st.ibS = false; }
                boolean setL = !Double.isNaN(lvl), setS = !Double.isNaN(lvs);
                boolean xL = setL && c[i] > lvl && c[i - 1] <= lvl && !st.ibL;
                boolean xS = setS && c[i] < lvs && c[i - 1] >= lvs && !st.ibS;
                r.buy = xL ? true : xS ? false : setL ? true : setS ? false : c[i] > E[i];
                a = r.buy ? setL : setS;
                b = r.buy ? xL : xS;
                r.nm[0] = r.buy ? "Last 2 days: both lows above their " + (int) p.p3 + "-day average" : "Last 2 days: both highs below their " + (int) p.p3 + "-day average";
                r.dt[0] = (setL ? "BUY setup, level " + f(lvl) : setS ? "SELL setup, level " + f(lvs) : "no setup today") + (Double.isNaN(dAtr) ? "  (daily average not known yet)" : "  daily ATR " + f(dAtr));
                r.nm[1] = r.buy ? "Candle closed above the highest high of those 2 days" : "Candle closed below the lowest low of those 2 days";
                r.dt[1] = "close " + f(c[i]) + (setL ? "  buy above " + f(lvl) : "") + (setS ? "  sell below " + f(lvs) : "") + ((r.buy ? st.ibL : st.ibS) ? "  (already taken today)" : "");
                double buf = Double.isNaN(dAtr) ? 0 : p.p4 * dAtr;
                if (r.buy && setL) r.sl = k.ibStopL[i] - buf;
                else if (!r.buy && setS) r.sl = k.ibStopS[i] + buf;
                else r.sl = r.buy ? l[i] - atr : h[i] + atr;
            } else if (BO.equals(id)) {
                // BO: Breakout Entry/Exit v2 Strict (TradingView). The entry rules only; stop and target come from the exit choice.
                ensureBo(k);
                int N = (int) p.p3;
                double atrP = x.atr[i - 1], e50 = x.E50[i];
                double hh = -1e18, ll = 1e18;
                for (int q = i - N; q < i; q++) { if (q < 0) continue; hh = Math.max(hh, h[q]); ll = Math.min(ll, l[q]); }
                double rg = h[i] - l[i];
                boolean squeeze = (hh - ll) <= BO_SQ * atrP;
                boolean bodyOk = Math.abs(c[i] - o[i]) >= BO_BODY * atr;
                boolean cool = i - st.lastSig >= BO_COOL;
                double hc = k.boHc[i], he = k.boHe[i];
                boolean upT = hc > he && c[i] > e50, dnT = hc < he && c[i] < e50;
                double bLv = hh + BO_BUF * atr, sLv = ll - BO_BUF * atr;
                boolean strongB = rg > 0 && c[i] >= l[i] + BO_STRONG * rg, strongS = rg > 0 && c[i] <= h[i] - BO_STRONG * rg;
                boolean bu = c[i] > bLv && c[i] > o[i] && bodyOk && squeeze && strongB && cool;
                boolean sdn = c[i] < sLv && c[i] < o[i] && bodyOk && squeeze && strongS && cool;
                r.buy = (bu && upT) ? true : (sdn && dnT) ? false : bu ? true : sdn ? false : upT ? true : dnT ? false : c[i] > e50;
                a = r.buy ? upT : dnT;
                b = r.buy ? bu : sdn;
                r.nm[0] = r.buy ? "Trend agrees: price above EMA50 and the 15 min trend is up" : "Trend agrees: price below EMA50 and the 15 min trend is down";
                r.dt[0] = Double.isNaN(hc) ? "15 min trend not known yet" : "close " + f(c[i]) + "  EMA50 " + f(e50) + "  15 min close " + f(hc) + " vs its EMA50 " + f(he);
                r.nm[1] = r.buy ? "Strong close above the " + N + " candle high" : "Strong close below the " + N + " candle low";
                r.dt[1] = "level " + f(r.buy ? bLv : sLv) + "  close " + f(c[i]) + "  range " + (squeeze ? "tight" : "too wide") + "  body " + (bodyOk ? "ok" : "small") + "  close position " + ((r.buy ? strongB : strongS) ? "ok" : "weak") + "  cool-down " + (cool ? "ok" : "waiting");
                r.sl = r.buy ? c[i] - p.p4 * atr : c[i] + p.p4 * atr;
            } else {
                // BR: BB Reclaim + Trend Filter (TradingView indicator by T4Dreamer), Bollinger 20 / 1.5
                ensureBr(k, p.p4, (int) p.p5);
                int t = k.brT[i], tPrev = k.brT[i - 1];
                boolean wait = p.p3 >= 0.5;
                double lo1 = k.lo[i - 1], up1 = k.up[i - 1];
                boolean readyB = o[i - 1] < lo1 && c[i - 1] < lo1 && l[i - 1] < lo1 && h[i - 1] < lo1;
                boolean readyS = o[i - 1] > up1 && c[i - 1] > up1 && l[i - 1] > up1 && h[i - 1] > up1;
                boolean buyRaw = readyB && c[i] > k.lo[i], sellRaw = readyS && c[i] < k.up[i];
                boolean matchB = buyRaw && t == 1, matchS = sellRaw && t == -1;
                boolean flipB = false, flipS = false;
                int prevArmed = st.armed;
                if (wait) {
                    flipB = prevArmed == 1 && t == 1 && tPrev != 1;
                    flipS = prevArmed == -1 && t == -1 && tPrev != -1;
                    int armNew = (buyRaw && !matchB) ? 1 : (sellRaw && !matchS) ? -1 : 0;
                    boolean sigB = matchB || flipB, sigS = matchS || flipS;
                    st.armed = armNew != 0 ? armNew : (sigB || sigS) ? 0 : prevArmed;
                }
                r.buy = (matchB || flipB) ? true : (matchS || flipS) ? false : buyRaw ? true : sellRaw ? false : t == 1;
                a = r.buy ? t == 1 : t == -1;
                b = r.buy ? (buyRaw || flipB) : (sellRaw || flipS);
                r.nm[0] = r.buy ? "Trend line is up (green)" : "Trend line is down (red)";
                r.dt[0] = "trend " + (t == 1 ? "UP" : t == -1 ? "DOWN" : "not known yet") + (wait ? (st.armed != 0 ? "  (signal waiting for the trend)" : "") : "");
                r.nm[1] = r.buy ? "Candle was fully below the lower band, now closed back above it" : "Candle was fully above the upper band, now closed back below it";
                r.dt[1] = "close " + f(c[i]) + "  lower " + f(k.lo[i]) + "  upper " + f(k.up[i]);
                double ext = r.buy ? Math.min(l[i], l[i - 1]) : Math.max(h[i], h[i - 1]);
                r.sl = r.buy ? ext - 0.5 * atr : ext + 0.5 * atr;
            }
            // never a stop closer than 0.3 x ATR
            double minD = 0.3 * atr;
            if (Math.abs(c[i] - r.sl) < minD) r.sl = r.buy ? c[i] - minD : c[i] + minD;
        }
        r.ok[0] = a;
        r.ok[1] = b;
        r.fire = i >= WARM && a && b && (!en[ADX] || adxOk) && extraOk;
        if (r.fire) {
            if (SB.equals(id)) { if (r.buy) st.bArm = false; else st.sArm = false; }
            if (SN.equals(id)) { if (r.buy) st.buyF = true; else st.sellF = true; }
            if (BO.equals(id)) st.lastSig = i;
            if (TP.equals(id)) st.tpN++;
            if (TD.equals(id)) st.obArm = false;      // one entry per order block
            if (SM.equals(id)) st.smDir = 0;          // one entry per SMC set-up
            if (TR.equals(id)) st.trArm = 0;          // one entry per signal candle
            if (IB.equals(id)) { if (r.buy) st.ibL = true; else st.ibS = true; }      // one entry per side per day
        }
        // Sniper: the swing is confirmed when the candle closes, after any touch during that candle
        if (SN.equals(id)) swings(k, i, (int) p.p3, st);
        return r;
    }

    /** Sniper: pivot swing found on closed candle i (pivot is R candles back). A new swing re-arms both triggers. */
    static void swings(Ctx k, int i, int R, St st) {
        int pi = i - R;
        if (pi - R < 0) return;
        double[] h = k.x.h, l = k.x.l;
        boolean isH = true;
        for (int a = i - R + 1; a <= i && isH; a++) if (h[a] >= h[pi]) isH = false;
        if (isH) for (int a = pi - 1; a >= pi - R; a--) if (h[a] >= h[pi]) { isH = false; break; }
        if (isH) { st.swH = h[pi]; st.sellF = false; st.buyF = false; }
        boolean isL = true;
        for (int a = i - R + 1; a <= i && isL; a++) if (l[a] <= l[pi]) isL = false;
        if (isL) for (int a = pi - 1; a >= pi - R; a--) if (l[a] <= l[pi]) { isL = false; break; }
        if (isL) { st.swL = l[pi]; st.sellF = false; st.buyF = false; }
    }

    /** Sniper stop: previous candle low or high, at least 4000 points away, plus 6000 points more on entry. Trailing uses 3 candles and no extra. */
    static double sniperSl(Ctx k, int i, boolean buy, boolean initial) {
        double[] h = k.x.h, l = k.x.l;
        double ref = k.x.c[i], minD = 4000 * PT, buf = initial ? 6000 * PT : 0;
        double lvl;
        if (initial) lvl = buy ? l[i - 1] : h[i - 1];
        else {
            lvl = buy ? l[i] : h[i];
            for (int a = i - 1; a >= i - 2; a--) lvl = buy ? Math.min(lvl, l[a]) : Math.max(lvl, h[a]);
        }
        double dist = buy ? ref - lvl : lvl - ref;
        double sl = dist < minD ? (buy ? ref - minD : ref + minD) : lvl;
        return buy ? sl - buf : sl + buf;
    }

    // ------------------------------------------------------------ open trades

    static class Tr {
        boolean buy;
        double entry, sl;
        int cnt, streak;
        boolean trOn;   // update 19: Trail + 3 Candle - the trailing stop has started (the trade has been in profit)
    }

    static double plAt(Tr t, double price, double stake, double mult) {
        return (t.buy ? 1 : -1) * (price - t.entry) * stake * mult / t.entry;
    }

    /**
     * A candle j has just closed and the trade was open before it. Returns the exit price,
     * or NaN to keep the trade. Updates t (stop, counters).
     */
    static double manage(String id, Tr t, Ctx k, int j, P p, double stake, double mult) {
        double[] o = k.x.o, h = k.x.h, l = k.x.l, c = k.x.c;
        boolean matches = t.buy ? c[j] > o[j] : c[j] < o[j];
        double pl = plAt(t, c[j], stake, mult);
        if (BB.equals(id)) {
            if (t.buy ? c[j] < t.sl : c[j] > t.sl) return c[j];
            if (matches) {
                t.cnt++;
                if (t.cnt >= (int) p.p3) {
                    if (pl > 0) return c[j];
                    t.cnt = 0;
                }
            }
            return Double.NaN;
        }
        if (t.buy ? l[j] <= t.sl : h[j] >= t.sl) return t.sl;
        if (SB.equals(id)) {
            double d = p.p4 * PT, nearest = t.buy ? c[j] - d : c[j] + d;
            if (t.buy ? nearest > t.sl : nearest < t.sl) t.sl = nearest;
            if (pl < 0) t.streak = 0; else t.streak = matches ? t.streak + 1 : 0;
            if (t.streak >= 3) return c[j];
            return Double.NaN;
        }
        // Sniper
        if (pl < 0) t.cnt = 0; else if (matches) t.cnt++;
        boolean three = j >= 2;
        for (int a = j; a >= j - 2 && three; a--) if (t.buy ? c[a] <= o[a] : c[a] >= o[a]) three = false;
        if (t.cnt >= 3 || three) return c[j];
        double ns = sniperSl(k, j, t.buy, false);
        if (t.buy ? ns > t.sl : ns < t.sl) t.sl = ns;
        return Double.NaN;
    }

    /** between candle closes: has the price already gone through the stop? (the EA stops are real broker stops, except BB_BuySell_EA_v2) */
    static boolean tickSl(String id, Tr t, double price) {
        if (BB.equals(id)) return false;
        return t.buy ? price <= t.sl : price >= t.sl;
    }

    /** the stop the Deriv server holds (money amount). Capped just under the stake. BB_BuySell_EA_v2 closes on a candle close, so Deriv only gets the cap. */
    static double safeUsd(String id, double stake, double mult, double entry, double vsl) {
        double cap = Math.round(stake * CAP * 100.0) / 100.0;
        if (BB.equals(id)) return cap;
        double raw = Math.round(stake * mult * Math.abs(entry - vsl) / entry * 100.0) / 100.0;
        return Math.min(cap, raw);
    }
}
