package com.salman.goldbot;
import android.content.SharedPreferences;
import okhttp3.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Saved candles for the Test page (update 11). Candles come from Deriv's public chart feed and are saved
 * on the phone (one file per market and time frame), so later tests only add the newest candles.
 * The testing itself is in Tester.java. Nothing is traded here.
 */
public class Backtest {
    static final String URL = "wss://api.derivws.com/trading/v1/options/ws/public";
    static final String SYM = "frxXAUUSD";
    static final int MAX_PAGES = 12;
    static final int KEEP = 120000;           // most candles kept in one saved file
    static final int[] ALL_TF = {60, 300, 900, 1800, 3600};
    static volatile String progress = "";      // what the downloader is doing now (read by Tester)
    static volatile boolean cancel = false;    // set by the Test page Cancel button

    static void put(String status, String msg) { progress = msg == null ? "" : msg; }

    static double dd(String s, double def) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return def; }
    }

    // ------------------------------------------------------------ saved candles

    static File file(File dir, String sym, int tf) {
        return new File(dir, Ea.GOLD.equals(sym) ? "candles_" + tf + ".bin" : "candles_" + sym + "_" + tf + ".bin");
    }

    static TreeMap<Long, double[]> load(File dir, String sym, int tf) {
        TreeMap<Long, double[]> m = new TreeMap<Long, double[]>();
        File f = file(dir, sym, tf);
        if (!f.exists()) return m;
        DataInputStream in = null;
        try {
            in = new DataInputStream(new BufferedInputStream(new FileInputStream(f), 65536));
            int n = in.readInt();
            for (int i = 0; i < n; i++) {
                long e = in.readLong();
                m.put(e, new double[]{in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble()});
            }
        } catch (Exception e) { m.clear(); }
        finally { try { if (in != null) in.close(); } catch (Exception e) { } }
        return m;
    }

    static void save(File dir, String sym, int tf, TreeMap<Long, double[]> m) {
        while (m.size() > KEEP) m.remove(m.firstKey());
        DataOutputStream out = null;
        try {
            out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file(dir, sym, tf)), 65536));
            out.writeInt(m.size());
            for (Map.Entry<Long, double[]> e : m.entrySet()) {
                out.writeLong(e.getKey());
                double[] v = e.getValue();
                out.writeDouble(v[0]); out.writeDouble(v[1]); out.writeDouble(v[2]); out.writeDouble(v[3]);
            }
        } catch (Exception e) { }
        finally { try { if (out != null) out.close(); } catch (Exception e) { } }
    }

    /** update 15: saved candles with epoch from..to (newest max kept), as JSON [[epoch,open,high,low,close],...] for the test chart */
    static String range(File dir, String sym, int tf, long from, long to, int max) {
        if (!(Ea.GOLD.equals(sym) || Ea.BTC.equals(sym) || Ea.ETH.equals(sym))) return "[]";
        TreeMap<Long, double[]> m = load(dir, sym, tf);
        if (m.isEmpty() || from > to) return "[]";
        ArrayList<Long> keys = new ArrayList<Long>(m.subMap(from, true, to, true).keySet());
        int cap = Math.max(10, Math.min(5000, max));
        int start = Math.max(0, keys.size() - cap);
        StringBuilder b = new StringBuilder("[");
        for (int i = start; i < keys.size(); i++) {
            double[] v = m.get(keys.get(i));
            if (i > start) b.append(",");
            b.append("[").append(keys.get(i)).append(",").append(v[0]).append(",").append(v[1]).append(",").append(v[2]).append(",").append(v[3]).append("]");
        }
        return b.append("]").toString();
    }

    /** what is saved for one time frame, as JSON for the page. Reads only the first and last record (fast). */
    static String info(File dir, String sym, int tf) {
        RandomAccessFile r = null;
        try {
            JSONObject o = new JSONObject();
            File f = file(dir, sym, tf);
            if (!f.exists() || f.length() < 44) { o.put("count", 0); return o.toString(); }
            r = new RandomAccessFile(f, "r");
            int n = r.readInt();
            if (n <= 0 || f.length() < 4L + 40L * n) { o.put("count", 0); return o.toString(); }
            long first = r.readLong();
            r.seek(4L + 40L * (n - 1));
            long last = r.readLong();
            o.put("count", n);
            o.put("days", Math.round((last - first) / 86400.0 * 10.0) / 10.0);
            o.put("upd", f.lastModified());
            return o.toString();
        } catch (Exception e) { return "{\"count\":0}"; }
        finally { try { if (r != null) r.close(); } catch (Exception e) { } }
    }

    static void clear(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (int i = 0; i < fs.length; i++) if (fs[i].getName().startsWith("candles_")) fs[i].delete();
    }

    // ------------------------------------------------------------ download

    static class Feed {
        WebSocket ws;
        LinkedBlockingQueue<String> q = new LinkedBlockingQueue<String>();
        int page = 5000;
        String sym = SYM;

        Feed(String symbol) throws Exception {
            sym = symbol;
            final CountDownLatch up = new CountDownLatch(1);
            final LinkedBlockingQueue<String> qq = q;
            ws = new OkHttpClient().newWebSocket(new Request.Builder().url(URL).build(), new WebSocketListener() {
                public void onOpen(WebSocket x, Response r) { up.countDown(); }
                public void onMessage(WebSocket x, String m) { qq.offer(m); }
                public void onFailure(WebSocket x, Throwable e, Response r) { qq.offer("ERR " + e); up.countDown(); }
            });
            up.await(20, TimeUnit.SECONDS);
        }

        /** one page of candles ending at epoch end (0 = latest); null when Deriv has none */
        JSONArray get(int tf, long end) throws Exception {
            while (true) {
                String endS = end == 0 ? "\"latest\"" : String.valueOf(end);
                ws.send("{\"ticks_history\":\"" + sym + "\",\"adjust_start_time\":1,\"count\":" + page + ",\"end\":" + endS + ",\"granularity\":" + tf + ",\"style\":\"candles\"}");
                String m = q.poll(25, TimeUnit.SECONDS);
                if (m == null) throw new Exception("No answer from Deriv (timeout)");
                if (m.startsWith("ERR")) throw new Exception("Connection problem: " + m);
                JSONObject j = new JSONObject(m);
                if (j.has("error")) {
                    if (page > 1000) { page = 1000; continue; }
                    throw new Exception("Deriv said: " + j.getJSONObject("error").optString("message", m));
                }
                JSONArray a = j.optJSONArray("candles");
                return (a == null || a.length() == 0) ? null : a;
            }
        }

        void close() { try { ws.close(1000, null); } catch (Exception e) { } }
    }

    static void merge(TreeMap<Long, double[]> map, JSONArray a) throws Exception {
        for (int i = 0; i < a.length(); i++) {
            JSONObject k = a.getJSONObject(i);
            map.put(k.getLong("epoch"), new double[]{k.getDouble("open"), k.getDouble("high"), k.getDouble("low"), k.getDouble("close")});
        }
    }

    static long firstEpoch(JSONArray a) throws Exception {
        long first = Long.MAX_VALUE;
        for (int i = 0; i < a.length(); i++) {
            long e = a.getJSONObject(i).getLong("epoch");
            if (e < first) first = e;
        }
        return first;
    }

    /**
     * Saved candles plus whatever is missing: first the newest ones (so there is no gap),
     * then older ones until about `need` candles are saved.
     */
    static TreeMap<Long, double[]> candles(File dir, String sym, int tf, long need, boolean refresh) throws Exception {
        if (refresh) file(dir, sym, tf).delete();
        TreeMap<Long, double[]> map = load(dir, sym, tf);
        long now = System.currentTimeMillis() / 1000L;
        boolean haveAll = !map.isEmpty() && now - map.lastKey() <= 2L * tf && map.size() >= need;
        if (haveAll) { put("running", "Using the saved " + Strat.tfName(tf) + " candles (" + map.size() + ")..."); return map; }
        put("running", map.isEmpty() ? "Downloading " + Strat.tfName(tf) + " candles..." : "Saved " + map.size() + " " + Strat.tfName(tf) + " candles, adding new ones...");
        Feed fd = new Feed(sym);
        int pages = 0;
        try {
            long end = 0;
            long target = map.isEmpty() ? 0 : map.lastKey();
            if (map.isEmpty() || now - map.lastKey() > 2L * tf) {
                while (pages < MAX_PAGES) {
                    if (cancel) throw new Exception("Cancelled");
                    JSONArray a = fd.get(tf, end);
                    if (a == null) break;
                    merge(map, a);
                    pages++;
                    long first = firstEpoch(a);
                    put("running", "Downloaded " + map.size() + " " + Strat.tfName(tf) + " candles...");
                    if (target == 0 || first <= target) break;
                    end = first - 1;
                }
            }
            while (map.size() < need && pages < MAX_PAGES && !map.isEmpty()) {
                if (cancel) throw new Exception("Cancelled");
                int before = map.size();
                JSONArray a = fd.get(tf, map.firstKey() - 1);
                if (a == null) break;
                merge(map, a);
                pages++;
                put("running", "Downloaded " + map.size() + " of about " + need + " " + Strat.tfName(tf) + " candles...");
                if (map.size() == before) break;
            }
        } catch (Exception e) {
            if (map.isEmpty() || cancel) throw e;      // nothing to work with (or the person pressed Cancel)
        } finally { fd.close(); }
        // the candle that is still forming is not saved
        if (!map.isEmpty() && map.lastKey() + tf > System.currentTimeMillis() / 1000L) map.remove(map.lastKey());
        if (!map.isEmpty()) save(dir, sym, tf, map);
        return map;
    }
}
