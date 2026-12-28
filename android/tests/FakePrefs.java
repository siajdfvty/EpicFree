package com.epicfree.app;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 测试用内存 SharedPreferences：完整模拟 apply/commit 与 remove/clear 行为。 */
final class FakePrefs implements SharedPreferences {
    private final Map<String, Object> data = new LinkedHashMap<>();

    @Override public Map<String, ?> getAll() { return new LinkedHashMap<>(data); }

    @Override public String getString(String key, String defValue) {
        Object v = data.get(key);
        return v instanceof String ? (String) v : defValue;
    }

    @SuppressWarnings("unchecked")
    @Override public Set<String> getStringSet(String key, Set<String> defValues) {
        Object v = data.get(key);
        return v instanceof Set ? new HashSet<>((Set<String>) v) : defValues;
    }

    @Override public int getInt(String key, int defValue) {
        Object v = data.get(key);
        return v instanceof Integer ? (Integer) v : defValue;
    }

    @Override public long getLong(String key, long defValue) {
        Object v = data.get(key);
        return v instanceof Long ? (Long) v : defValue;
    }

    @Override public float getFloat(String key, float defValue) {
        Object v = data.get(key);
        return v instanceof Float ? (Float) v : defValue;
    }

    @Override public boolean getBoolean(String key, boolean defValue) {
        Object v = data.get(key);
        return v instanceof Boolean ? (Boolean) v : defValue;
    }

    @Override public boolean contains(String key) { return data.containsKey(key); }

    // 测试预置数据便捷方法
    void putString(String key, String value) { edit().putString(key, value).apply(); }
    void putInt(String key, int value) { edit().putInt(key, value).apply(); }
    void putLong(String key, long value) { edit().putLong(key, value).apply(); }
    void putBoolean(String key, boolean value) { edit().putBoolean(key, value).apply(); }

    @Override public Editor edit() { return new FakeEditor(); }

    @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
    @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}

    private final class FakeEditor implements Editor {
        private final Map<String, Object> puts = new HashMap<>();
        private final List<String> removes = new ArrayList<>();
        private boolean clearAll = false;

        @Override public Editor putString(String key, String value) { puts.put(key, value); return this; }
        @Override public Editor putStringSet(String key, Set<String> values) {
            puts.put(key, values == null ? null : new HashSet<>(values));
            return this;
        }
        @Override public Editor putInt(String key, int value) { puts.put(key, value); return this; }
        @Override public Editor putLong(String key, long value) { puts.put(key, value); return this; }
        @Override public Editor putFloat(String key, float value) { puts.put(key, value); return this; }
        @Override public Editor putBoolean(String key, boolean value) { puts.put(key, value); return this; }
        @Override public Editor remove(String key) { removes.add(key); return this; }
        @Override public Editor clear() { clearAll = true; return this; }

        @Override public boolean commit() {
            if (clearAll) data.clear();
            for (String k : removes) data.remove(k);
            for (Map.Entry<String, Object> e : puts.entrySet()) {
                if (e.getValue() == null) data.remove(e.getKey());
                else data.put(e.getKey(), e.getValue());
            }
            return true;
        }

        @Override public void apply() { commit(); }
    }
}