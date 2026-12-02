package com.salman.goldbot;
import android.content.SharedPreferences;
import java.util.*;

/** Read-only view of the saved settings with test-only changes on top. Nothing is ever written to the real settings (update 13). */
public class Ovr implements SharedPreferences {
    final SharedPreferences base;
    final HashMap<String, Object> m = new HashMap<String, Object>();

    public Ovr(SharedPreferences base) { this.base = base; }

    public Map<String, ?> getAll() { return base.getAll(); }
    public String getString(String k, String d) { return m.containsKey(k) ? String.valueOf(m.get(k)) : base.getString(k, d); }
    public Set<String> getStringSet(String k, Set<String> d) { return base.getStringSet(k, d); }
    public int getInt(String k, int d) { return m.containsKey(k) ? ((Number) m.get(k)).intValue() : base.getInt(k, d); }
    public long getLong(String k, long d) { return m.containsKey(k) ? ((Number) m.get(k)).longValue() : base.getLong(k, d); }
    public float getFloat(String k, float d) { return m.containsKey(k) ? ((Number) m.get(k)).floatValue() : base.getFloat(k, d); }
    public boolean getBoolean(String k, boolean d) { return m.containsKey(k) ? (Boolean) m.get(k) : base.getBoolean(k, d); }
    public boolean contains(String k) { return m.containsKey(k) || base.contains(k); }
    public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }
    public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) { }

    public Editor edit() {
        return new Editor() {
            public Editor putString(String k, String v) { m.put(k, v); return this; }
            public Editor putStringSet(String k, Set<String> v) { return this; }
            public Editor putInt(String k, int v) { m.put(k, v); return this; }
            public Editor putLong(String k, long v) { m.put(k, v); return this; }
            public Editor putFloat(String k, float v) { m.put(k, v); return this; }
            public Editor putBoolean(String k, boolean v) { m.put(k, v); return this; }
            public Editor remove(String k) { m.remove(k); return this; }
            public Editor clear() { m.clear(); return this; }
            public boolean commit() { return true; }
            public void apply() { }
        };
    }
}
