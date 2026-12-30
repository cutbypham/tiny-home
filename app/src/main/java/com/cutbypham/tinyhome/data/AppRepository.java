package com.cutbypham.tinyhome.data;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.ShortcutInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public final class AppRepository {
    public static final class AppEntry {
        public final String packageName;
        public final String activityName;
        public final String label;
        public final Bitmap icon;
        public final UserHandle user;
        public int launchCount;
        public boolean isHidden;

        public AppEntry(String pkg, String act, String label, Bitmap icon, int count, boolean hidden, UserHandle user) {
            this.packageName = pkg;
            this.activityName = act;
            this.label = label;
            this.icon = icon;
            this.launchCount = count;
            this.isHidden = hidden;
            this.user = user;
        }
    }

    public static final class ShortcutItem {
        public final ShortcutInfo info;
        public final String label;
        public final Bitmap icon;

        public ShortcutItem(ShortcutInfo info, String label, Bitmap icon) {
            this.info = info;
            this.label = label;
            this.icon = icon;
        }
    }

    private final Context ctx;
    private final LauncherPreferences prefs;
    private final ConcurrentHashMap<String, Bitmap> icons = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<ShortcutItem>> shortcuts = new ConcurrentHashMap<>();

    public AppRepository(Context ctx, LauncherPreferences prefs) {
        this.ctx = ctx;
        this.prefs = prefs;
    }

    private static String key(String pkg, UserHandle u) {
        return u.hashCode() + ":" + pkg;
    }

    public void evict(String pkg, UserHandle u) {
        if (pkg == null) return;
        if (u != null) {
            String k = key(pkg, u);
            icons.remove(k);
            shortcuts.remove(k);
        } else {
            String suffix = ":" + pkg;
            icons.keySet().removeIf(k -> k.endsWith(suffix));
            shortcuts.keySet().removeIf(k -> k.endsWith(suffix));
        }
    }

    public void evictShortcuts(String pkg, UserHandle u) {
        if (pkg == null) return;
        if (u != null) shortcuts.remove(key(pkg, u));
        else {
            String suffix = ":" + pkg;
            shortcuts.keySet().removeIf(k -> k.endsWith(suffix));
        }
    }

    public List<AppEntry> loadApps() {
        LauncherApps la = (LauncherApps) ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE);
        UserManager um = (UserManager) ctx.getSystemService(Context.USER_SERVICE);
        String self = ctx.getPackageName();
        Set<String> hidden = prefs.getHiddenPackages();
        Map<String, Integer> counts = prefs.getLaunchCounts();

        List<AppEntry> out = new ArrayList<>(64);
        Set<String> seen = new HashSet<>(64);
        for (UserHandle u : um.getUserProfiles()) {
            for (LauncherActivityInfo info : la.getActivityList(null, u)) {
                String pkg = info.getComponentName().getPackageName();
                if (pkg.equals(self)) continue;
                String k = key(pkg, u);
                if (!seen.add(k)) continue;
                Bitmap bmp = icons.get(k);
                if (bmp == null) {
                    bmp = toBmp(info.getBadgedIcon(0), 96);
                    icons.put(k, bmp);
                }
                CharSequence lbl = info.getLabel();
                Integer cnt = counts.get(pkg);
                out.add(new AppEntry(pkg, info.getComponentName().getClassName(),
                    lbl != null ? lbl.toString() : pkg, bmp, cnt != null ? cnt : 0, hidden.contains(pkg), u));
            }
        }
        icons.keySet().retainAll(seen);
        shortcuts.keySet().retainAll(seen);
        sort(out);
        return out;
    }

    public static void sort(List<AppEntry> list) {
        Collections.sort(list, (a, b) -> {
            int c = Integer.compare(b.launchCount, a.launchCount);
            return c != 0 ? c : a.label.compareToIgnoreCase(b.label);
        });
    }

    private static Bitmap toBmp(Drawable d, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        d.setBounds(0, 0, size, size);
        d.draw(c);
        return b;
    }

    public boolean launch(AppEntry e) {
        try {
            LauncherApps la = (LauncherApps) ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE);
            Bundle opts = ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle();
            la.startMainActivity(new ComponentName(e.packageName, e.activityName), e.user, null, opts);
            prefs.incrementLaunchCount(e.packageName);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public List<ShortcutItem> getCachedShortcuts(AppEntry e) {
        return shortcuts.get(key(e.packageName, e.user));
    }

    public void preloadShortcuts(List<AppEntry> entries, String p1, String p2) {
        if (p1 == null && p2 == null) return;
        LauncherApps la = (LauncherApps) ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE);
        if (!la.hasShortcutHostPermission()) return;
        for (AppEntry e : entries) {
            if (e.packageName.equals(p1) || e.packageName.equals(p2)) {
                String k = key(e.packageName, e.user);
                if (!shortcuts.containsKey(k)) shortcuts.put(k, fetchShortcuts(la, e));
            }
        }
    }

    public List<ShortcutItem> getShortcuts(AppEntry e) {
        String k = key(e.packageName, e.user);
        List<ShortcutItem> cached = shortcuts.get(k);
        if (cached != null) return cached;
        try {
            LauncherApps la = (LauncherApps) ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE);
            if (!la.hasShortcutHostPermission()) return Collections.emptyList();
            List<ShortcutItem> list = fetchShortcuts(la, e);
            shortcuts.put(k, list);
            return list;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    private List<ShortcutItem> fetchShortcuts(LauncherApps la, AppEntry e) {
        try {
            LauncherApps.ShortcutQuery q = new LauncherApps.ShortcutQuery()
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                .setPackage(e.packageName);
            List<ShortcutInfo> raw = la.getShortcuts(q, e.user);
            if (raw == null) return Collections.emptyList();
            int dpi = ctx.getResources().getDisplayMetrics().densityDpi;
            List<ShortcutItem> out = new ArrayList<>();
            for (int i = 0; i < raw.size() && out.size() < 5; i++) {
                ShortcutInfo s = raw.get(i);
                CharSequence lbl = s.getShortLabel() != null ? s.getShortLabel() : s.getLongLabel();
                if (lbl == null) continue;
                Bitmap bmp = null;
                try {
                    Drawable d = la.getShortcutIconDrawable(s, dpi);
                    if (d != null) bmp = toBmp(d, 72);
                } catch (Throwable ignored) {}
                out.add(new ShortcutItem(s, lbl.toString(), bmp));
            }
            return out;
        } catch (Throwable ignored) {
            return Collections.emptyList();
        }
    }

    public boolean launchShortcut(ShortcutInfo s, String pkg) {
        try {
            LauncherApps la = (LauncherApps) ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE);
            Bundle opts = ActivityOptions.makeCustomAnimation(ctx, 0, 0).toBundle();
            la.startShortcut(s, null, opts);
            prefs.incrementLaunchCount(pkg);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean launchSwipe(LauncherPreferences.SwipeAction a, List<AppEntry> all) {
        for (AppEntry e : all) {
            if (!e.packageName.equals(a.packageName)) continue;
            if (a.shortcutId != null) {
                List<ShortcutItem> list = getShortcuts(e);
                for (ShortcutItem s : list) {
                    if (a.shortcutId.equals(s.info.getId())) return launchShortcut(s.info, e.packageName);
                }
            }
            return launch(e);
        }
        return false;
    }

    public void openAppInfo(AppEntry e) {
        try {
            ctx.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + e.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {}
    }

    public void uninstall(AppEntry e) {
        try {
            ctx.startActivity(new Intent(Intent.ACTION_DELETE,
                Uri.parse("package:" + e.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {}
    }

    public void hide(String pkg) { prefs.setHidden(pkg, true); }
    public void unhide(String pkg) { prefs.setHidden(pkg, false); }

    public LauncherApps registerCallback(LauncherApps.Callback cb) {
        LauncherApps la = (LauncherApps) ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE);
        la.registerCallback(cb);
        return la;
    }
}
