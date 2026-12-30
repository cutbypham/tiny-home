package com.cutbypham.tinyhome.data;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class LauncherPreferences {
    public static final int STYLE_GRID = 0;
    public static final int STYLE_ICONS = 1;
    public static final int STYLE_TEXT = 2;

    public static final int DIR_LEFT = 0;
    public static final int DIR_RIGHT = 1;

    private static final String KEY_HIDDEN = "hidden_packages";
    private static final String KEY_STYLE = "app_style";
    private static final String PREFIX_COUNT = "count_";

    public static final class SwipeAction {
        public final String packageName;
        public final String label;
        public final String shortcutId;

        public SwipeAction(String packageName, String label, String shortcutId) {
            this.packageName = packageName;
            this.label = label;
            this.shortcutId = shortcutId;
        }
    }

    private final SharedPreferences prefs;

    public LauncherPreferences(Context context) {
        prefs = context.getSharedPreferences("tinyhome_prefs", Context.MODE_PRIVATE);
    }

    public Set<String> getHiddenPackages() {
        Set<String> s = prefs.getStringSet(KEY_HIDDEN, null);
        return s == null ? new HashSet<>() : new HashSet<>(s);
    }

    public void setHidden(String pkg, boolean hidden) {
        Set<String> updated = getHiddenPackages();
        if (hidden) updated.add(pkg); else updated.remove(pkg);
        prefs.edit().putStringSet(KEY_HIDDEN, updated).apply();
    }

    public Map<String, Integer> getLaunchCounts() {
        Map<String, Integer> map = new HashMap<>();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (k.startsWith(PREFIX_COUNT) && v instanceof Integer) {
                map.put(k.substring(PREFIX_COUNT.length()), (Integer) v);
            }
        }
        return map;
    }

    public int incrementLaunchCount(String pkg) {
        String k = PREFIX_COUNT + pkg;
        int next = prefs.getInt(k, 0) + 1;
        prefs.edit().putInt(k, next).apply();
        return next;
    }

    public int getAppStyle() {
        String s = prefs.getString(KEY_STYLE, "ICONS");
        if ("GRID".equals(s)) return STYLE_GRID;
        if ("TEXT".equals(s)) return STYLE_TEXT;
        return STYLE_ICONS;
    }

    public void setAppStyle(int style) {
        String name = style == STYLE_GRID ? "GRID" : (style == STYLE_TEXT ? "TEXT" : "ICONS");
        prefs.edit().putString(KEY_STYLE, name).apply();
    }

    private static String dirPrefix(int dir) {
        return dir == DIR_LEFT ? "swipe_left" : "swipe_right";
    }

    public SwipeAction getSwipeAction(int dir) {
        String p = dirPrefix(dir);
        String pkg = prefs.getString(p + "_pkg", null);
        if (pkg == null) return null;
        String label = prefs.getString(p + "_label", pkg);
        String sc = prefs.getString(p + "_shortcut", null);
        return new SwipeAction(pkg, label, sc);
    }

    public void setSwipeAction(int dir, SwipeAction a) {
        String p = dirPrefix(dir);
        SharedPreferences.Editor ed = prefs.edit();
        if (a == null) {
            ed.remove(p + "_pkg").remove(p + "_label").remove(p + "_shortcut");
        } else {
            ed.putString(p + "_pkg", a.packageName).putString(p + "_label", a.label);
            if (a.shortcutId != null) ed.putString(p + "_shortcut", a.shortcutId);
            else ed.remove(p + "_shortcut");
        }
        ed.apply();
    }
}
