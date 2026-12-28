package com.salman.goldbot;
import java.util.*;

/** Port of Gold Bot Step 22 (Pine). Closed candles only. */
public class Gb {
    public static final String DEF =
        "EA on adx=30 exit=5 buf=1 atrmin=0 sl=3 tp=6\n" +
        "ST on adx=20 exit=5 buf=1 per=10 factor=3 sl=3 tp=6\n" +
        "BB on exit=2 buf=1 len=20 dev=1.5 sl=3 tp=6\n" +
        "TR on trend line adx=20 exit=5 buf=1 wait=3 sl=3 tp=6\n" +
        "LR on adx=20 exit=5 buf=0.5 n=15 rej brk ema200 tline sl=3 tp=6\n" +
        "SMC on trend adx=20 exit=5 keep htf=15 sweep choch swing=3 expiry=20 slbuf=0.2 fvgmin=0.3 sl=3 tp=6\n" +
        "ALL atrk=2 ber=1 pivot=5 ema=50 slope=5";
    static final String[] N = {"EA","ST","BB","TR","LR","SMC","ALL"};
    static Map<String,Map<String,Double>> cfg = new HashMap<>();
    static boolean is(String s, String k) { return cfg.get(s).containsKey(k); }
    static double v(String s, String k, double d) { Double x = cfg.get(s).get(k); return x == null ? d : x; }
    static void parse(String text) {
        cfg.clear(); for (String n : N) cfg.put(n, new HashMap<String,Double>());
        for (String line : text.split("\n")) {
            String[] w = line.trim().split("\\s+"); Map<String,Double> m = cfg.get(w[0]);
            if (m == null) continue;
            for (int i = 1; i < w.length; i++) { String[] p = w[i].split("=");
                try { m.put(p[0], p.length > 1 ? Double.parseDouble(p[1]) : 1); } catch (Exception e) { } }
        }
    }
    static double[] nan(int n) { double[] a = new double[n]; Arrays.fill(a, Double.NaN); return a; }
    static double[] smooth(double[] s, double k) { double[] r = new double[s.length];
        for (int i = 0; i < s.length; i++) r[i] = i == 0 ? s[0] : r[i-1] + k * (s[i] - r[i-1]); return r; }
    static boolean pivot(double[] a, int c, int len, int sign) {
        if (c - len < 0) return false;
        for (int j = 1; j <= len; j++) if ((a[c] - a[c-j]) * sign < 0 || (a[c] - a[c+j]) * sign <= 0) return false;
        return true; }

    static class Trade { int pos, start, moves; double sl, tp, entry, risk; String src;
        ArrayList<double[]> done = new ArrayList<>(); }

    /** rows: "t,o,h,l,c;..." returns lines for the chart page */
    public static synchronized String run(String rows, String text) {
        parse(text);
        String[] r = rows.split(";"); int n = r.length;
        long[] t = new long[n]; double[] o = new double[n], h = new double[n], l = new double[n], c = new double[n];
        for (int i = 0; i < n; i++) { String[] p = r[i].split(",");
            t[i] = Long.parseLong(p[0]); o[i] = Double.parseDouble(p[1]); h[i] = Double.parseDouble(p[2]); l[i] = Double.parseDouble(p[3]); c[i] = Double.parseDouble(p[4]); }
        double[] tr = new double[n], up = new double[n], dn = new double[n], hl = new double[n];
        for (int i = 0; i < n; i++) { hl[i] = (h[i] + l[i]) / 2;
            tr[i] = i == 0 ? h[i] - l[i] : Math.max(h[i] - l[i], Math.max(Math.abs(h[i] - c[i-1]), Math.abs(l[i] - c[i-1])));
            if (i > 0) { double a = h[i] - h[i-1], b = l[i-1] - l[i]; up[i] = a > b && a > 0 ? a : 0; dn[i] = b > a && b > 0 ? b : 0; } }
        double[] atr = smooth(tr, 1/14.0), pu = smooth(up, 1/14.0), mu = smooth(dn, 1/14.0), dx = new double[n];
        for (int i = 0; i < n; i++) dx[i] = pu[i] + mu[i] == 0 ? 0 : 100 * Math.abs(pu[i] - mu[i]) / (pu[i] + mu[i]);
        double[] adx = smooth(dx, 1/14.0);
        int emaLen = (int) v("ALL","ema",50), piv = (int) v("ALL","pivot",5), slope = (int) v("ALL","slope",5);
        double[] e20 = smooth(c, 2/21.0), e50 = smooth(c, 2/51.0), e200 = smooth(c, 2/201.0), te = smooth(c, 2.0/(emaLen+1));
        // trend line
        int[] trend = new int[n]; int held = 0; double lh = Double.NaN, ph = lh, ll = lh, pl = lh;
        for (int i = 0; i < n; i++) { int k = i - piv;
            if (k >= 0 && pivot(h, k, piv, 1)) { ph = lh; lh = h[k]; }
            if (k >= 0 && pivot(l, k, piv, -1)) { pl = ll; ll = l[k]; }
            boolean u = lh > ph && ll > pl && c[i] > ll && c[i] > te[i] && i >= slope && te[i] > te[i-slope];
            boolean d = lh < ph && ll < pl && c[i] < lh && c[i] < te[i] && i >= slope && te[i] < te[i-slope];
            int raw = u ? 1 : d ? -1 : 0;
            held = raw != 0 ? raw : held != 0 ? held : c[i] >= te[i] ? 1 : -1;
            trend[i] = is("ALL","smooth") ? held : raw; }
        int[][] sig = new int[6][n];
        // EA
        for (int i = 1; i < n; i++) {
            if (atr[i] <= v("EA","atrmin",0)) continue;
            if (e50[i] > e200[i] && pu[i] > mu[i] && c[i-1] <= e20[i-1] && c[i] > e20[i] && c[i] > o[i]) sig[0][i] = 1;
            if (e50[i] < e200[i] && mu[i] > pu[i] && c[i-1] >= e20[i-1] && c[i] < e20[i] && c[i] < o[i]) sig[0][i] = -1; }
        // ST (settings) and the fixed 10,3 line used by TR
        int[] st = dir(h, l, c, tr, (int) v("ST","per",10), v("ST","factor",3)), st2 = dir(h, l, c, tr, 10, 3);
        for (int i = 1; i < n; i++) { if (st[i] == 1 && st[i-1] == -1 && c[i] > e200[i]) sig[1][i] = 1;
            if (st[i] == -1 && st[i-1] == 1 && c[i] < e200[i]) sig[1][i] = -1; }
        // BB
        int len = (int) v("BB","len",20); double dev = v("BB","dev",1.5); double[] bu = nan(n), bl = nan(n);
        for (int i = len - 1; i < n; i++) { double s = 0, q = 0; for (int j = i-len+1; j <= i; j++) s += c[j]; s /= len;
            for (int j = i-len+1; j <= i; j++) q += (c[j]-s)*(c[j]-s); q = Math.sqrt(q/len); bu[i] = s + dev*q; bl[i] = s - dev*q; }
        for (int i = 1; i < n; i++) { if (h[i-1] < bl[i-1] && c[i] > bl[i]) sig[2][i] = 1; if (l[i-1] > bu[i-1] && c[i] < bu[i]) sig[2][i] = -1; }
        // TR
        double fv = 0, ahi = 0, alo = 0; double[] f = new double[n]; int arm = 0, abar = 0, wait = (int) v("TR","wait",3); boolean[] turn = new boolean[n];
        for (int i = 0; i < n; i++) {
            double hi = hl[i], lo = hl[i]; for (int j = Math.max(0, i-8); j <= i; j++) { hi = Math.max(hi, hl[j]); lo = Math.min(lo, hl[j]); }
            fv = 0.66 * ((hl[i]-lo) / Math.max(hi-lo, 0.001) - 0.5) + 0.67 * fv; fv = fv > 0.99 ? 0.999 : fv < -0.99 ? -0.999 : fv;
            f[i] = 0.5 * Math.log((1+fv)/(1-fv)) + (i > 0 ? 0.5 * f[i-1] : 0);
            if (i < 2) continue;
            turn[i] = (f[i]-f[i-1] > 0) != (f[i-1]-f[i-2] > 0);
            int turns = 0; for (int j = Math.max(0, i-8); j <= i; j++) if (turn[j]) turns++;
            if (arm != 0 && (i - abar > wait || arm != st2[i])) arm = 0;
            if (arm != 0 && i > abar && (arm == 1 ? c[i] > ahi : c[i] < alo)) { sig[3][i] = arm; arm = 0; continue; }
            boolean buy = f[i] > f[i-1] && f[i] > 0 && (f[i-1] <= f[i-2] || f[i-1] <= 0);
            boolean sell = f[i] < f[i-1] && f[i] < 0 && (f[i-1] >= f[i-2] || f[i-1] >= 0);
            if (turns <= 3 && adx[i] > adx[i-1] && (st2[i] == 1 ? buy : sell)) { arm = st2[i]; ahi = h[i]; alo = l[i]; abar = i; } }
        lr(o, h, l, c, e200, te, sig[4]);
        smc(t, o, h, l, c, atr, sig[5]);
        // filters, trades and output
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < n; i++) out.append("C,").append(e200[i]).append(',').append(te[i]).append(',').append(trend[i]).append('\n');
        double atrk = v("ALL","atrk",2), ber = v("ALL","ber",1);
        for (int s = 0; s < 6; s++) { String k = N[s]; if (!is(k,"on")) continue;
            Trade x = new Trade(); int mode = (int) v(k,"exit",1); double gl = Double.NaN, rh = Double.NaN;
            for (int i = 1; i < n; i++) {
                if (c[i-1] > o[i-1]) gl = l[i-1]; if (c[i-1] < o[i-1]) rh = h[i-1];
                int p = x.pos; boolean closed = false;
                if (p != 0) {
                    boolean sh = p == 1 ? l[i] <= x.sl : h[i] >= x.sl;
                    boolean th = !sh && mode == 1 && (p == 1 ? h[i] >= x.tp : l[i] <= x.tp);
                    boolean cd = !sh && mode == 3 && i - x.start >= 3 && (c[i]-o[i])*p > 0 && (c[i-1]-o[i-1])*p > 0 && (c[i-2]-o[i-2])*p > 0;
                    if (sh || th || cd) {
                        double ex = sh ? (p == 1 ? Math.min(o[i], x.sl) : Math.max(o[i], x.sl)) : th ? x.tp : c[i];
                        String why = sh ? (x.src.equals("T") ? (x.sl == x.entry ? "BE" : "T" + x.moves) : x.src) : th ? "TP" : "3C";
                        double res = (ex - x.entry) * p / x.risk;
                        x.done.add(new double[]{res, (ex - x.entry) * p});
                        out.append("X,").append(i).append(',').append(k).append(',').append(res > 0 ? 1 : 0).append(',').append(ex).append(',').append(why).append('\n');
                        x.pos = 0; closed = true;
                    } else if (mode != 1 && (!is(k,"keep") || (c[i]-x.entry)*p > 0)) {
                        double nx = x.sl;
                        if (mode < 4) { if (p == 1 && c[i] > o[i] && gl < c[i]) nx = Math.max(nx, gl); if (p == -1 && c[i] < o[i] && rh > c[i]) nx = Math.min(nx, rh); }
                        else {
                            double lvl = p == 1 ? h[i] - atrk*atr[i] : l[i] + atrk*atr[i];
                            double as = (c[i]-lvl)*p > 0 ? (p == 1 ? Math.max(x.sl, lvl) : Math.min(x.sl, lvl)) : x.sl;
                            boolean hit = ((p == 1 ? h[i] : l[i]) - x.entry)*p >= ber*x.risk && (c[i]-x.entry)*p > 0;
                            nx = mode == 4 || (x.sl-x.entry)*p >= 0 ? as : hit ? (p == 1 ? Math.max(as, x.entry) : Math.min(as, x.entry)) : x.sl; }
                        if (nx != x.sl) { x.sl = nx; x.moves++; x.src = "T"; out.append("N,").append(i).append(',').append(k).append(',').append(nx).append(',').append(x.moves).append('\n'); }
                    }
                }
                int d = sig[s][i];
                if (x.pos == 0 && !closed && d != 0
                        && (!(is(k,"trend") || is("ALL","smooth")) || trend[i]*d >= 0) && (!is(k,"line") || (e50[i]-e200[i])*d > 0)
                        && (!is(k,"adx") || adx[i] > v(k,"adx",20)) && (!is(k,"rising") || (i >= 2 && adx[i] > adx[i-2]))) {
                    x.pos = d; x.entry = c[i]; x.start = i; x.moves = 0;
                    double buf = v(k,"buf",0);
                    if (mode == 1) { x.sl = c[i] - d*v(k,"sl",3); x.tp = c[i] + d*v(k,"tp",6); x.src = "F"; }
                    else if (s == 5) { x.sl = smcSl[i] - d*(v(k,"slbuf",0.2) + buf)*atr[i]; x.src = "I"; }
                    else {
                        double sw = d == 1 ? Math.min(Double.isNaN(gl) ? l[i] : gl, Math.min(l[i-1], l[i])) : Math.max(Double.isNaN(rh) ? h[i] : rh, Math.max(h[i-1], h[i]));
                        boolean ok = (c[i]-sw)*d > 0;
                        x.sl = (ok ? sw : c[i] - d*atr[i]) - d*buf*atr[i]; x.src = ok ? "I" : "A"; }
                    x.risk = Math.abs(c[i] - x.sl);
                    out.append("E,").append(i).append(',').append(k).append(',').append(d).append(',').append(c[i]).append('\n');
                }
                if (x.pos != 0) out.append("S,").append(i).append(',').append(k).append(',').append(x.sl).append('\n');
            }
            int keep = s == 5 ? 50 : 20, w = 0, m = x.done.size(), from = Math.max(0, m - keep); double net = 0, pts = 0;
            for (int q = from; q < m; q++) { double[] a = x.done.get(q); if (a[0] > 0) w++; net += a[0]; pts += a[1]; }
            out.append("R,").append(k).append(',').append(w).append(',').append(m-from-w).append(',').append(Math.round(net*10)/10.0).append(',').append(Math.round(pts*100)/100.0).append('\n');
        }
        return out.toString();
    }

    /** supertrend direction: 1 up, -1 down */
    static int[] dir(double[] h, double[] l, double[] c, double[] tr, int per, double fac) {
        double[] a = smooth(tr, 1.0/per); int[] d = new int[c.length]; double U = 0, L = 0;
        for (int i = 0; i < c.length; i++) { double m = (h[i]+l[i])/2, u = m + fac*a[i], w = m - fac*a[i];
            if (i == 0) { U = u; L = w; d[i] = -1; continue; }
            double pU = U, pL = L;
            U = u < pU || c[i-1] > pU ? u : pU; L = w > pL || c[i-1] < pL ? w : pL;
            d[i] = d[i-1] == -1 ? (c[i] > U ? 1 : -1) : (c[i] < L ? -1 : 1); }
        return d;
    }

    static void lr(double[] o, double[] h, double[] l, double[] c, double[] e200, double[] te, int[] sig) {
        int n = c.length, need = (int) v("LR","n",15); double[][] line = {e200, te};
        boolean[] use = {is("LR","ema200"), is("LR","tline")}; boolean rej = is("LR","rej"), brk = is("LR","brk");
        int[] clr = new int[2], bel = new int[2], abv = new int[2];
        boolean[][] U = new boolean[2][n], D = new boolean[2][n], WU = new boolean[2][n], WD = new boolean[2][n];
        for (int i = 0; i < n; i++) {
            int[] pc = clr.clone();
            for (int q = 0; q < 2; q++) clr[q] = l[i] <= line[q][i] && h[i] >= line[q][i] ? 0 : clr[q] + 1;
            boolean buy = false, sell = false;
            for (int q = 0; q < 2; q++) { double L = line[q][i]; int z = 1 - q;
                boolean ok = !is("LR","block") || !use[z] || pc[z] >= need;
                U[q][i] = h[i] >= L && bel[q] >= need && ok; D[q][i] = l[i] <= L && abv[q] >= need && ok;
                bel[q] = h[i] < L ? bel[q]+1 : 0; abv[q] = l[i] > L ? abv[q]+1 : 0;
                if (i == 0) continue;
                boolean g = c[i] > o[i], rd = c[i] < o[i], u1 = U[q][i-1], d1 = D[q][i-1];
                WU[q][i] = u1 && g && l[i] < L && c[i] > L; WD[q][i] = d1 && rd && h[i] > L && c[i] < L;
                boolean sR = rej && (u1 || WU[q][i-1]) && rd && l[i] < L, bR = rej && (d1 || WD[q][i-1]) && g && h[i] > L;
                boolean bB = brk && ((u1 && l[i] >= L) || WU[q][i-1]) && g && c[i] > L, sB = brk && ((d1 && h[i] <= L) || WD[q][i-1]) && rd && c[i] < L;
                if (use[q]) { buy |= bR || bB; sell |= sR || sB; } }
            sig[i] = buy && !sell ? 1 : sell && !buy ? -1 : 0;
        }
    }

    static double[] smcSl;
    static void smc(long[] t, double[] o, double[] h, double[] l, double[] c, double[] atr, int[] sig) {
        int n = c.length, sw = (int) v("SMC","swing",3), exp = (int) v("SMC","expiry",20); long htf = (long) (v("SMC","htf",15)*60);
        smcSl = new double[n];
        // higher timeframe bars built from the chart candles
        ArrayList<double[]> big = new ArrayList<>(); double[] cur = null; long bucket = -1; int hDir = 0; double hh = Double.NaN, hl = Double.NaN;
        double sh = Double.NaN, sl = Double.NaN, usedH = 0, usedL = 0; int dir = 0;
        double[] swp = {Double.NaN, Double.NaN}; int[] swpBar = new int[2];
        boolean[] arm = new boolean[2], tap = new boolean[2], obOk = new boolean[2];
        int[] armBar = new int[2], leg = new int[2]; double[] base = new double[2], ext = new double[2];
        double[][] ob = new double[2][2], fvg = {{Double.NaN, Double.NaN}, {Double.NaN, Double.NaN}}; int[] fBar = new int[2];
        double[][] red = new double[2][2]; // [0] last red (hi,lo), [1] last green
        for (int i = 0; i < n; i++) {
            if (t[i]/htf != bucket) {
                if (cur != null) { big.add(cur); int m = big.size(), k = m - 4;
                    if (k >= 3) { double[] a = new double[m], b = new double[m]; for (int j = k-3; j < m; j++) { a[j] = big.get(j)[0]; b[j] = big.get(j)[1]; }
                        if (pivot(a, k, 3, 1)) hh = a[k]; if (pivot(b, k, 3, -1)) hl = b[k]; }
                    hDir = cur[2] > hh ? 1 : cur[2] < hl ? -1 : hDir; }
                bucket = t[i]/htf; cur = new double[]{h[i], l[i], c[i]};
            } else { cur[0] = Math.max(cur[0], h[i]); cur[1] = Math.min(cur[1], l[i]); cur[2] = c[i]; }
            int k = i - sw;
            if (k >= 0 && pivot(h, k, sw, 1)) sh = h[k];
            if (k >= 0 && pivot(l, k, sw, -1)) sl = l[k];
            boolean up = c[i] > sh && sh != usedH, dn = c[i] < sl && sl != usedL;
            boolean chUp = up && dir != 1, chDn = dn && dir != -1;
            dir = up ? 1 : dn ? -1 : dir; if (up) usedH = sh; if (dn) usedL = sl;
            if (l[i] < sl && c[i] > sl) { swp[0] = l[i]; swpBar[0] = i; } else if (c[i] < swp[0]) swp[0] = Double.NaN;
            if (h[i] > sh && c[i] < sh) { swp[1] = h[i]; swpBar[1] = i; } else if (c[i] > swp[1]) swp[1] = Double.NaN;
            double[][] prevF = {fvg[0].clone(), fvg[1].clone()}; int[] pfb = fBar.clone();
            double min = v("SMC","fvgmin",0.3)*atr[i];
            if (i >= 2 && l[i] > h[i-2] && l[i]-h[i-2] >= min) { fvg[0][0] = l[i]; fvg[0][1] = h[i-2]; fBar[0] = i; }
            if (i >= 2 && h[i] < l[i-2] && l[i-2]-h[i] >= min) { fvg[1][0] = l[i-2]; fvg[1][1] = h[i]; fBar[1] = i; }
            for (int z = 0; z < 2; z++) { int d = z == 0 ? 1 : -1; boolean br = z == 0 ? up : dn;
                double level = z == 0 ? sl : sh;
                boolean fresh = br && (!is("SMC","choch") || (z == 0 ? chUp : chDn))
                        && (is("SMC","sweep") ? (c[i]-swp[z])*d >= 0 && i - swpBar[z] <= exp : (c[i]-level)*d > 0);
                if (fresh) { arm[z] = true; armBar[z] = i; leg[z] = is("SMC","sweep") ? swpBar[z] : i - exp;
                    base[z] = is("SMC","sweep") ? swp[z] : level; ext[z] = z == 0 ? h[i] : l[i];
                    ob[z] = red[z].clone(); obOk[z] = true; tap[z] = false; }
                else { if (arm[z] && ((c[i]-base[z])*d < 0 || i - armBar[z] > exp || (z == 0 ? dn : up))) arm[z] = false;
                    ext[z] = z == 0 ? Math.max(ext[z], h[i]) : Math.min(ext[z], l[i]);
                    obOk[z] &= (c[i] - ob[z][z == 0 ? 1 : 0])*d >= 0; }
                boolean in = arm[z] && i > armBar[z];
                boolean obT = is("SMC","ob") && obOk[z] && (z == 0 ? l[i] <= ob[z][0] : h[i] >= ob[z][1]);
                boolean fvT = is("SMC","fvg") && pfb[z] >= leg[z] && (z == 0 ? l[i] <= prevF[z][0] && c[i] >= prevF[z][1] : h[i] >= prevF[z][1] && c[i] <= prevF[z][0]);
                double mid = (base[z]+ext[z])/2;
                if (in && (obT || fvT || (!is("SMC","ob") && !is("SMC","fvg"))) && (!is("SMC","disc") || (z == 0 ? l[i] <= mid : h[i] >= mid))) tap[z] = true;
                if (in && tap[z] && (c[i]-o[i])*d > 0 && (!is("SMC","htf") || hDir == d)) { sig[i] = d; smcSl[i] = base[z]; arm[z] = false; } }
            if (c[i] < o[i]) red[0] = new double[]{h[i], l[i]};
            if (c[i] > o[i]) red[1] = new double[]{h[i], l[i]};
        }
    }
}
