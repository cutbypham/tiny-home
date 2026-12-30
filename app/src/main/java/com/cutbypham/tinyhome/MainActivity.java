package com.cutbypham.tinyhome;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.ShortcutInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.os.UserManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int C_BLACK = 0xFF000000;
    private static final int C_WHITE = 0xFFFFFFFF;
    private static final int C_DIM = 0x99FFFFFF;
    private static final int C_SUBTLE = 0x66FFFFFF;
    private static final int C_SURFACE = 0xFF111113;
    private static final int C_GREEN = 0xFF4ADE80;
    private static final int C_RED = 0xFFF87171;

    private static final int STYLE_GRID = 0;
    private static final int STYLE_ICONS = 1;
    private static final int STYLE_TEXT = 2;
    private static final String KEY_HIDDEN = "hidden_packages";
    private static final String KEY_STYLE = "app_style";
    private static final String PREFIX_COUNT = "count_";

    private static final class SwipeAction {
        final String pkg, label, shortcutId;
        SwipeAction(String pkg, String label, String shortcutId) {
            this.pkg = pkg; this.label = label; this.shortcutId = shortcutId;
        }
    }

    private static final class AppEntry {
        final String pkg, act, label;
        final Bitmap icon;
        final UserHandle user;
        int count;
        boolean hidden;
        AppEntry(String pkg, String act, String label, Bitmap icon, int count, boolean hidden, UserHandle user) {
            this.pkg = pkg; this.act = act; this.label = label; this.icon = icon;
            this.count = count; this.hidden = hidden; this.user = user;
        }
    }

    private static final class ShortcutItem {
        final ShortcutInfo info;
        final String label;
        final Bitmap icon;
        ShortcutItem(ShortcutInfo info, String label, Bitmap icon) {
            this.info = info; this.label = label; this.icon = icon;
        }
    }

    private SharedPreferences prefs;
    private LauncherApps launcherApps;
    private final ConcurrentHashMap<String, Bitmap> icons = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<ShortcutItem>> shortcuts = new ConcurrentHashMap<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private List<AppEntry> apps = Collections.emptyList();
    private int appStyle = STYLE_ICONS;
    private SwipeAction swipeLeft, swipeRight;
    private String currentVersion = "0.5.3";

    private FrameLayout root, gridHost;
    private LinearLayout undoBar;
    private TextView undoLabel;
    private View overlay;

    private AppEntry lastHidden, activeMenuApp, pickingApp;
    private boolean showHidden, loadingShortcuts, rootSwipeFired;
    private int pickingDir = -1, insetTop, insetBottom;
    private List<ShortcutItem> pickedShortcuts = Collections.emptyList();

    private float dp = 1f, swipePx, dismissPx, slopPx, rootDownX, rootDownY;

    private final Runnable rootLongRunnable = () -> {
        if (!rootSwipeFired && overlay == null) {
            root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            openSettings();
        }
    };
    private final Runnable hideUndoRunnable = this::dismissUndo;

    private final LauncherApps.Callback pkgCb = new LauncherApps.Callback() {
        @Override public void onPackageRemoved(String pkg, UserHandle u) { evict(pkg, u); refreshApps(); }
        @Override public void onPackageAdded(String pkg, UserHandle u) { refreshApps(); }
        @Override public void onPackageChanged(String pkg, UserHandle u) { evict(pkg, u); refreshApps(); }
        @Override public void onPackagesAvailable(String[] p, UserHandle u, boolean r) { refreshApps(); }
        @Override public void onPackagesUnavailable(String[] p, UserHandle u, boolean r) { refreshApps(); }
        @Override public void onShortcutsChanged(String pkg, List<ShortcutInfo> sc, UserHandle u) { evictShortcuts(pkg, u); }
    };

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;
        swipePx = 42f * dp;
        dismissPx = 36f * dp;
        slopPx = 16f * dp;

        getWindow().setStatusBarColor(C_BLACK);
        getWindow().setNavigationBarColor(C_BLACK);
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);

        prefs = getSharedPreferences("tinyhome_prefs", MODE_PRIVATE);
        launcherApps = (LauncherApps) getSystemService(LAUNCHER_APPS_SERVICE);
        appStyle = readStyle();
        swipeLeft = readSwipe(0);
        swipeRight = readSwipe(1);
        try { currentVersion = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; }
        catch (Throwable ignored) {}

        root = new FrameLayout(this) {
            @Override public boolean dispatchTouchEvent(MotionEvent ev) {
                if (overlay == null) handleRootTouch(ev);
                return super.dispatchTouchEvent(ev);
            }
        };
        root.setBackgroundColor(C_BLACK);
        root.setClickable(true);

        gridHost = new FrameLayout(this);
        gridHost.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        gridHost.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) renderGrid();
        });
        root.addView(gridHost);
        undoBar = buildUndoBar();
        root.addView(undoBar);

        root.setOnApplyWindowInsetsListener((v, in) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                insetTop = in.getInsets(WindowInsets.Type.statusBars()).top;
                insetBottom = in.getInsets(WindowInsets.Type.navigationBars()).bottom;
            } else {
                insetTop = in.getSystemWindowInsetTop();
                insetBottom = in.getSystemWindowInsetBottom();
            }
            int ph = px(12), pv = px(10);
            gridHost.setPadding(ph, insetTop + pv, ph, insetBottom + pv);
            ((FrameLayout.LayoutParams) undoBar.getLayoutParams()).bottomMargin = insetBottom + px(14);
            if (overlay != null) {
                View body = overlay.findViewWithTag("body");
                if (body != null) body.setPadding(body.getPaddingLeft(), body.getPaddingTop(), body.getPaddingRight(), insetBottom + px(18));
            }
            return in;
        });

        setContentView(root);
        launcherApps.registerCallback(pkgCb);
        refreshApps();
    }

    private static String pKey(String pkg, UserHandle u) { return u.hashCode() + ":" + pkg; }
    private static String dirPfx(int d) { return d == 0 ? "swipe_left" : "swipe_right"; }

    private int readStyle() {
        String s = prefs.getString(KEY_STYLE, "ICONS");
        return "GRID".equals(s) ? STYLE_GRID : ("TEXT".equals(s) ? STYLE_TEXT : STYLE_ICONS);
    }

    private void writeStyle(int s) {
        prefs.edit().putString(KEY_STYLE, s == STYLE_GRID ? "GRID" : (s == STYLE_TEXT ? "TEXT" : "ICONS")).apply();
    }

    private Set<String> readHidden() {
        Set<String> s = prefs.getStringSet(KEY_HIDDEN, null);
        return s == null ? new HashSet<>() : new HashSet<>(s);
    }

    private void writeHidden(String pkg, boolean hide) {
        Set<String> s = readHidden();
        if (hide) s.add(pkg); else s.remove(pkg);
        prefs.edit().putStringSet(KEY_HIDDEN, s).apply();
    }

    private SwipeAction readSwipe(int d) {
        String p = dirPfx(d);
        String pkg = prefs.getString(p + "_pkg", null);
        return pkg == null ? null : new SwipeAction(pkg, prefs.getString(p + "_label", pkg), prefs.getString(p + "_shortcut", null));
    }

    private void writeSwipe(int d, SwipeAction a) {
        String p = dirPfx(d);
        SharedPreferences.Editor ed = prefs.edit();
        if (a == null) ed.remove(p + "_pkg").remove(p + "_label").remove(p + "_shortcut");
        else {
            ed.putString(p + "_pkg", a.pkg).putString(p + "_label", a.label);
            if (a.shortcutId != null) ed.putString(p + "_shortcut", a.shortcutId);
            else ed.remove(p + "_shortcut");
        }
        ed.apply();
    }

    private void evict(String pkg, UserHandle u) {
        if (pkg == null) return;
        if (u != null) { String k = pKey(pkg, u); icons.remove(k); shortcuts.remove(k); }
        else { String sf = ":" + pkg; icons.keySet().removeIf(k -> k.endsWith(sf)); shortcuts.keySet().removeIf(k -> k.endsWith(sf)); }
    }

    private void evictShortcuts(String pkg, UserHandle u) {
        if (pkg == null) return;
        if (u != null) shortcuts.remove(pKey(pkg, u));
        else { String sf = ":" + pkg; shortcuts.keySet().removeIf(k -> k.endsWith(sf)); }
    }

    private static void sortApps(List<AppEntry> l) {
        Collections.sort(l, (a, b) -> {
            int c = Integer.compare(b.count, a.count);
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

    private List<AppEntry> loadApps() {
        UserManager um = (UserManager) getSystemService(USER_SERVICE);
        String self = getPackageName();
        Set<String> hidden = readHidden();
        Map<String, Integer> counts = new HashMap<>();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (e.getKey().startsWith(PREFIX_COUNT) && e.getValue() instanceof Integer) {
                counts.put(e.getKey().substring(PREFIX_COUNT.length()), (Integer) e.getValue());
            }
        }
        List<AppEntry> out = new ArrayList<>(64);
        Set<String> seen = new HashSet<>(64);
        for (UserHandle u : um.getUserProfiles()) {
            for (LauncherActivityInfo info : launcherApps.getActivityList(null, u)) {
                String pkg = info.getComponentName().getPackageName();
                if (pkg.equals(self)) continue;
                String k = pKey(pkg, u);
                if (!seen.add(k)) continue;
                Bitmap bmp = icons.get(k);
                if (bmp == null) { bmp = toBmp(info.getBadgedIcon(0), 96); icons.put(k, bmp); }
                CharSequence lbl = info.getLabel();
                Integer cnt = counts.get(pkg);
                out.add(new AppEntry(pkg, info.getComponentName().getClassName(),
                    lbl != null ? lbl.toString() : pkg, bmp, cnt != null ? cnt : 0, hidden.contains(pkg), u));
            }
        }
        icons.keySet().retainAll(seen);
        shortcuts.keySet().retainAll(seen);
        sortApps(out);
        return out;
    }

    private boolean launch(AppEntry e) {
        try {
            launcherApps.startMainActivity(new ComponentName(e.pkg, e.act), e.user, null,
                ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
            String k = PREFIX_COUNT + e.pkg;
            prefs.edit().putInt(k, prefs.getInt(k, 0) + 1).apply();
            return true;
        } catch (Throwable ignored) { return false; }
    }

    private List<ShortcutItem> fetchShortcuts(AppEntry e) {
        try {
            List<ShortcutInfo> raw = launcherApps.getShortcuts(new LauncherApps.ShortcutQuery()
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                .setPackage(e.pkg), e.user);
            if (raw == null) return Collections.emptyList();
            int dpi = getResources().getDisplayMetrics().densityDpi;
            List<ShortcutItem> out = new ArrayList<>();
            for (int i = 0; i < raw.size() && out.size() < 5; i++) {
                ShortcutInfo s = raw.get(i);
                CharSequence lbl = s.getShortLabel() != null ? s.getShortLabel() : s.getLongLabel();
                if (lbl == null) continue;
                Bitmap bmp = null;
                try { Drawable d = launcherApps.getShortcutIconDrawable(s, dpi); if (d != null) bmp = toBmp(d, 72); }
                catch (Throwable ignored) {}
                out.add(new ShortcutItem(s, lbl.toString(), bmp));
            }
            return out;
        } catch (Throwable ignored) { return Collections.emptyList(); }
    }

    private List<ShortcutItem> getShortcuts(AppEntry e) {
        String k = pKey(e.pkg, e.user);
        List<ShortcutItem> c = shortcuts.get(k);
        if (c != null) return c;
        if (!launcherApps.hasShortcutHostPermission()) return Collections.emptyList();
        List<ShortcutItem> l = fetchShortcuts(e);
        shortcuts.put(k, l);
        return l;
    }

    private boolean launchShortcut(ShortcutInfo s, String pkg) {
        try {
            launcherApps.startShortcut(s, null, ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
            String k = PREFIX_COUNT + pkg;
            prefs.edit().putInt(k, prefs.getInt(k, 0) + 1).apply();
            return true;
        } catch (Throwable ignored) { return false; }
    }

    private boolean launchSwipe(SwipeAction a) {
        for (AppEntry e : apps) {
            if (!e.pkg.equals(a.pkg)) continue;
            if (a.shortcutId != null) {
                for (ShortcutItem s : getShortcuts(e)) {
                    if (a.shortcutId.equals(s.info.getId())) return launchShortcut(s.info, e.pkg);
                }
            }
            return launch(e);
        }
        return false;
    }

    private void handleRootTouch(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            rootDownX = ev.getRawX();
            rootDownY = ev.getRawY();
            rootSwipeFired = false;
            main.removeCallbacks(rootLongRunnable);
            main.postDelayed(rootLongRunnable, 420L);
        } else if (act == MotionEvent.ACTION_MOVE && !rootSwipeFired) {
            float dx = ev.getRawX() - rootDownX, dy = ev.getRawY() - rootDownY;
            float ax = Math.abs(dx), ay = Math.abs(dy);
            if (ax > slopPx || ay > slopPx) main.removeCallbacks(rootLongRunnable);
            if (ay > swipePx && ay >= ax) {
                rootSwipeFired = true; buzz(); dismissUndo();
                if (dy < 0f) openSettings(); else expandShade();
            } else if (ax > swipePx && ax > ay) {
                SwipeAction a = dx < 0f ? swipeLeft : swipeRight;
                if (a != null) {
                    rootSwipeFired = true; buzz(); dismissUndo();
                    if (launchSwipe(a)) bumpCount(a.pkg);
                }
            }
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            main.removeCallbacks(rootLongRunnable);
        }
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); closeOverlay(); }
    @SuppressWarnings("deprecation") @Override public void onBackPressed() { if (overlay != null) closeOverlay(); }

    @Override protected void onDestroy() {
        main.removeCallbacks(hideUndoRunnable);
        main.removeCallbacks(rootLongRunnable);
        launcherApps.unregisterCallback(pkgCb);
        io.shutdownNow();
        super.onDestroy();
    }

    private void refreshApps() {
        io.execute(() -> {
            List<AppEntry> loaded = loadApps();
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                apps = loaded;
                renderGrid();
                String p1 = swipeLeft != null ? swipeLeft.pkg : null;
                String p2 = swipeRight != null ? swipeRight.pkg : null;
                if ((p1 != null || p2 != null) && launcherApps.hasShortcutHostPermission()) {
                    io.execute(() -> {
                        for (AppEntry e : loaded) {
                            if (e.pkg.equals(p1) || e.pkg.equals(p2)) {
                                String k = pKey(e.pkg, e.user);
                                if (!shortcuts.containsKey(k)) shortcuts.put(k, fetchShortcuts(e));
                            }
                        }
                    });
                }
            });
        });
    }

    private void bumpCount(String pkg) {
        for (AppEntry e : apps) if (e.pkg.equals(pkg)) e.count++;
        sortApps(apps);
        renderGrid();
    }

    private void setHiddenMem(String pkg, boolean h) {
        for (AppEntry e : apps) if (e.pkg.equals(pkg)) e.hidden = h;
        sortApps(apps);
        renderGrid();
    }

    private void renderGrid() {
        List<AppEntry> vis = new ArrayList<>();
        for (AppEntry e : apps) if (!e.hidden) vis.add(e);
        int aw = gridHost.getWidth() - gridHost.getPaddingLeft() - gridHost.getPaddingRight();
        int ah = gridHost.getHeight() - gridHost.getPaddingTop() - gridHost.getPaddingBottom();
        gridHost.removeAllViews();
        if (vis.isEmpty() || aw <= 0 || ah <= 0) return;

        int n = vis.size();
        int cols = appStyle == STYLE_TEXT ? (n <= 48 ? 3 : 4) : (n <= 32 ? 4 : n <= 45 ? 5 : n <= 66 ? 6 : 7);
        int rows = (n + cols - 1) / cols;
        AppEntry[][] grid = new AppEntry[rows][cols];
        List<int[]> slots = new ArrayList<>(rows * cols);
        for (int r = 0; r < rows; r++) for (int c = 0; c < cols; c++) slots.add(new int[]{r, c});
        final int tr = rows - 1, tc = cols - 1;
        Collections.sort(slots, (a, b) -> {
            double da = (tr - a[0]) * (tr - a[0]) * 1.15 + (tc - a[1]) * (tc - a[1]);
            double db = (tr - b[0]) * (tr - b[0]) * 1.15 + (tc - b[1]) * (tc - b[1]);
            int cmp = Double.compare(da, db);
            return cmp != 0 ? cmp : ((cmp = Integer.compare(b[0], a[0])) != 0 ? cmp : Integer.compare(b[1], a[1]));
        });
        for (int i = 0; i < n; i++) { int[] s = slots.get(i); grid[s[0]][s[1]] = vis.get(i); }

        int rGap = px(appStyle == STYLE_TEXT ? 6 : 8), cGap = px(appStyle == STYLE_TEXT ? 6 : 4);
        int cellW = (aw - cGap * (cols - 1)) / cols;
        int cellH = clamp((ah - rGap * (rows - 1)) / rows, px(18), px(appStyle == STYLE_TEXT ? 48 : 88));
        int iconSize = clamp(Math.min((int) (cellW * 0.78f), Math.max(cellH - (appStyle == STYLE_GRID ? px(16) : 0), px(24))), px(26), px(56));
        float iconR = iconSize * 0.28f;

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.BOTTOM);
        col.setLayoutParams(new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, cellH);
            if (r > 0) rlp.topMargin = rGap;
            row.setLayoutParams(rlp);
            for (int c = 0; c < cols; c++) {
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, cellH, 1f);
                if (c > 0) clp.leftMargin = cGap;
                AppEntry e = grid[r][c];
                if (e == null) { View sp = new View(this); sp.setLayoutParams(clp); row.addView(sp); }
                else row.addView(buildCell(e, iconSize, iconR, clp));
            }
            col.addView(row);
        }
        gridHost.addView(col);
    }

    @SuppressLint("ClickableViewAccessibility")
    private View buildCell(AppEntry app, int iconSize, float iconR, LinearLayout.LayoutParams lp) {
        View cell;
        if (appStyle == STYLE_TEXT) {
            FrameLayout f = new FrameLayout(this);
            f.setLayoutParams(lp);
            f.setPadding(px(4), 0, px(4), 0);
            TextView tv = text(app.label, 13f, app.count > 0 ? C_WHITE : C_DIM, app.count > 0);
            tv.setGravity(Gravity.END);
            tv.setLayoutParams(new FrameLayout.LayoutParams(-1, -2, Gravity.END | Gravity.CENTER_VERTICAL));
            f.addView(tv);
            cell = f;
        } else {
            LinearLayout l = new LinearLayout(this);
            l.setOrientation(LinearLayout.VERTICAL);
            l.setGravity(Gravity.CENTER);
            l.setLayoutParams(lp);
            l.addView(iconView(app.icon, iconSize, iconR));
            if (appStyle == STYLE_GRID) {
                TextView tv = text(app.label, 10f, app.count > 0 ? C_WHITE : C_DIM, false);
                tv.setGravity(Gravity.CENTER);
                tv.setPadding(px(2), 0, px(2), 0);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
                tlp.topMargin = px(3);
                tv.setLayoutParams(tlp);
                l.addView(tv);
            }
            cell = l;
        }

        final float[] d = new float[2];
        final boolean[] f = new boolean[2];
        final Runnable lr = () -> {
            if (!f[1]) { f[0] = true; cell.setScaleX(1f); cell.setScaleY(1f); cell.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); dismissUndo(); openAppMenu(app); }
        };
        cell.setOnTouchListener((v, ev) -> {
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                main.removeCallbacks(rootLongRunnable); d[0] = ev.getRawX(); d[1] = ev.getRawY(); f[0] = false; f[1] = false;
                v.setScaleX(0.92f); v.setScaleY(0.92f); main.postDelayed(lr, 160L); return true;
            } else if (a == MotionEvent.ACTION_MOVE) {
                if (!f[1] && !f[0] && (Math.pow(ev.getRawX() - d[0], 2) + Math.pow(ev.getRawY() - d[1], 2) > slopPx * slopPx)) {
                    f[1] = true; main.removeCallbacks(lr); v.setScaleX(1f); v.setScaleY(1f);
                }
                return true;
            } else if (a == MotionEvent.ACTION_UP) {
                main.removeCallbacks(lr); v.setScaleX(1f); v.setScaleY(1f);
                if (!f[1] && !f[0] && !rootSwipeFired) { buzz(); dismissUndo(); if (launch(app)) bumpCount(app.pkg); }
                return true;
            } else if (a == MotionEvent.ACTION_CANCEL) {
                f[1] = true; main.removeCallbacks(lr); v.setScaleX(1f); v.setScaleY(1f); return true;
            }
            return false;
        });
        return cell;
    }

    private LinearLayout buildUndoBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(bg(C_SURFACE, 12f * dp, 0));
        bar.setPadding(px(14), px(10), px(14), px(10));
        bar.setVisibility(View.GONE);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        blp.bottomMargin = px(14); blp.leftMargin = px(16); blp.rightMargin = px(16);
        bar.setLayoutParams(blp);
        undoLabel = text("", 13f, C_WHITE, false);
        undoLabel.setLayoutParams(new LinearLayout.LayoutParams(-2, -2, 1f));
        TextView undo = text("Undo", 13f, C_GREEN, true);
        undo.setPadding(px(16), 0, 0, 0);
        undo.setOnClickListener(v -> { if (lastHidden != null) { writeHidden(lastHidden.pkg, false); setHiddenMem(lastHidden.pkg, false); dismissUndo(); } });
        bar.addView(undoLabel); bar.addView(undo);
        return bar;
    }

    private void showUndo(AppEntry app) {
        lastHidden = app;
        undoLabel.setText("Hidden " + app.label);
        undoBar.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideUndoRunnable);
        main.postDelayed(hideUndoRunnable, 3000L);
    }

    private void dismissUndo() { main.removeCallbacks(hideUndoRunnable); lastHidden = null; undoBar.setVisibility(View.GONE); }

    private void openAppMenu(AppEntry app) {
        closeOverlay(); activeMenuApp = app;
        List<ShortcutItem> c = shortcuts.get(pKey(app.pkg, app.user));
        renderAppMenu(app, c != null ? c : Collections.emptyList());
        if (c == null) io.execute(() -> { List<ShortcutItem> l = getShortcuts(app); main.post(() -> { if (activeMenuApp == app && overlay != null) renderAppMenu(app, l); }); });
    }

    private void renderAppMenu(AppEntry app, List<ShortcutItem> sc) {
        if (overlay != null) root.removeView(overlay);
        FrameLayout scrim = makeScrim(); LinearLayout body = makeSheetBody(); scrim.addView(body);
        LinearLayout hdr = new LinearLayout(this); hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2); hlp.bottomMargin = px(14); hdr.setLayoutParams(hlp);
        if (app.icon != null) { ImageView iv = iconView(app.icon, px(36), 10f * dp); ((LinearLayout.LayoutParams) iv.getLayoutParams()).rightMargin = px(12); hdr.addView(iv); }
        TextView title = text(app.label, 16f, C_WHITE, true); title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        hdr.addView(title); hdr.addView(text(app.count + " opens", 11f, C_SUBTLE, false)); body.addView(hdr);

        if (!sc.isEmpty()) {
            for (ShortcutItem s : sc) body.addView(menuRow(s.label, C_WHITE, s.icon, v -> { closeOverlay(); if (launchShortcut(s.info, app.pkg)) bumpCount(app.pkg); }));
            View div = new View(this); div.setBackgroundColor(0x14FFFFFF);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, px(1))); dlp.topMargin = px(4); dlp.bottomMargin = px(8);
            div.setLayoutParams(dlp); body.addView(div);
        }
        body.addView(menuRow("App info", C_DIM, null, v -> { closeOverlay(); try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {} }));
        body.addView(menuRow("Hide app", C_WHITE, null, v -> { closeOverlay(); writeHidden(app.pkg, true); setHiddenMem(app.pkg, true); showUndo(app); }));
        body.addView(menuRow("Uninstall", C_RED, null, v -> { closeOverlay(); try { startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) {} }));
        root.addView(scrim); overlay = scrim;
    }

    private void openSettings() { closeOverlay(); renderSettings(); }

    private void renderSettings() {
        if (overlay != null) root.removeView(overlay);
        FrameLayout scrim = makeScrim(); LinearLayout body = makeSheetBody(); scrim.addView(body);

        LinearLayout hdr = new LinearLayout(this); hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2); hlp.bottomMargin = px(14); hdr.setLayoutParams(hlp);
        TextView t = text("Settings", 15f, C_WHITE, true); t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f)); hdr.addView(t);
        TextView done = text("Done", 13f, C_WHITE, true); done.setBackground(bg(0x1AFFFFFF, 8f * dp, 0));
        done.setPadding(px(12), px(6), px(12), px(6)); done.setOnClickListener(v -> closeOverlay()); hdr.addView(done); body.addView(hdr);

        body.addView(secLabel("Display Style"));
        LinearLayout styles = new LinearLayout(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2); slp.bottomMargin = px(16); styles.setLayoutParams(slp);
        String[] sNames = {"Icons + Text", "Icons", "Text"};
        for (int i = 0; i < 3; i++) {
            final int val = i; boolean sel = appStyle == val;
            TextView pill = text(sNames[i], 12f, sel ? C_BLACK : C_WHITE, true);
            pill.setGravity(Gravity.CENTER);
            pill.setBackground(bg(sel ? C_WHITE : 0x14FFFFFF, 10f * dp, sel ? C_WHITE : 0x1FFFFFFF));
            pill.setPadding(0, px(10), 0, px(10));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, -2, 1f); if (i > 0) plp.leftMargin = px(8);
            pill.setLayoutParams(plp);
            pill.setOnClickListener(v -> { writeStyle(val); appStyle = val; renderGrid(); renderSettings(); });
            styles.addView(pill);
        }
        body.addView(styles);

        body.addView(secLabel("Swipe Shortcuts"));
        LinearLayout sw = new LinearLayout(this);
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(-1, -2); swlp.bottomMargin = px(8); sw.setLayoutParams(swlp);
        for (int i = 0; i < 2; i++) {
            final int dir = i; SwipeAction cur = i == 0 ? swipeLeft : swipeRight; boolean act = pickingDir == dir;
            LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(bg(act ? 0x26FFFFFF : 0x0DFFFFFF, 10f * dp, act ? C_WHITE : 0x14FFFFFF));
            box.setPadding(px(10), px(8), px(10), px(8));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -2, 1f); if (i > 0) blp.leftMargin = px(8);
            box.setLayoutParams(blp);
            box.addView(text(dir == 0 ? "Swipe Left" : "Swipe Right", 10f, C_SUBTLE, false));
            box.addView(text(cur != null ? cur.label : "None", 12f, C_WHITE, true));
            box.setOnClickListener(v -> { pickingApp = null; pickedShortcuts = Collections.emptyList(); loadingShortcuts = false; pickingDir = act ? -1 : dir; renderSettings(); });
            sw.addView(box);
        }
        body.addView(sw);
        if (pickingDir >= 0) body.addView(buildSwipePicker(pickingDir));

        List<AppEntry> hidden = new ArrayList<>();
        for (AppEntry e : apps) if (e.hidden) hidden.add(e);
        LinearLayout hRow = new LinearLayout(this); hRow.setGravity(Gravity.CENTER_VERTICAL);
        hRow.setBackground(bg(0x0DFFFFFF, 12f * dp, 0)); hRow.setPadding(px(12), px(10), px(12), px(10));
        LinearLayout.LayoutParams hrlp = new LinearLayout.LayoutParams(-1, -2); hrlp.topMargin = px(8); hrlp.bottomMargin = px(8);
        hRow.setLayoutParams(hrlp);
        TextView hLbl = text("Hidden Apps (" + hidden.size() + ")", 12f, C_WHITE, true); hLbl.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        hRow.addView(hLbl); hRow.addView(text(showHidden ? "▲" : "▼", 11f, C_DIM, false));
        hRow.setOnClickListener(v -> { showHidden = !showHidden; renderSettings(); });
        body.addView(hRow);

        if (showHidden) {
            if (hidden.isEmpty()) {
                TextView em = text("No hidden apps", 12f, C_SUBTLE, false); em.setGravity(Gravity.CENTER); em.setPadding(0, px(8), 0, px(12)); body.addView(em);
            } else {
                LinearLayout list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
                for (AppEntry e : hidden) {
                    LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL);
                    r.setBackground(bg(0x0DFFFFFF, 12f * dp, 0)); r.setPadding(px(12), px(10), px(12), px(10));
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2); rlp.bottomMargin = px(6); r.setLayoutParams(rlp);
                    if (e.icon != null) { ImageView iv = iconView(e.icon, px(28), 8f * dp); ((LinearLayout.LayoutParams) iv.getLayoutParams()).rightMargin = px(12); r.addView(iv); }
                    TextView l = text(e.label, 14f, C_WHITE, false); l.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f)); r.addView(l);
                    TextView sh = text("Show", 12f, C_GREEN, true); sh.setBackground(bg(0x1A4ADE80, 8f * dp, 0));
                    sh.setPadding(px(10), px(5), px(10), px(5));
                    sh.setOnClickListener(v -> { writeHidden(e.pkg, false); setHiddenMem(e.pkg, false); renderSettings(); });
                    r.addView(sh); list.addView(r);
                }
                body.addView(maxScroll(list, px(220)));
            }
        }

        TextView ver = text("tiny-home v" + currentVersion + "  ·  Releases ↗", 11f, C_SUBTLE, false);
        ver.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2); vlp.topMargin = px(8); ver.setLayoutParams(vlp);
        ver.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/cutbypham/tiny-home/releases/latest")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
            catch (Throwable ignored) {}
        });
        body.addView(ver);

        root.addView(scrim); overlay = scrim;
    }

    private View buildSwipePicker(int dir) {
        LinearLayout list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); list.setPadding(px(6), px(6), px(6), px(6));
        if (pickingApp != null) {
            AppEntry sel = pickingApp;
            list.addView(pickerRow("← Back to apps", C_SUBTLE, null, v -> { pickingApp = null; pickedShortcuts = Collections.emptyList(); loadingShortcuts = false; renderSettings(); }));
            if (loadingShortcuts) list.addView(pickerRow("Loading shortcuts...", C_DIM, null, v -> {}));
            else {
                list.addView(pickerRow("Open " + sel.label, C_WHITE, sel.icon, v -> applySwipe(dir, new SwipeAction(sel.pkg, sel.label, null))));
                for (ShortcutItem s : pickedShortcuts) list.addView(pickerRow(s.label, C_WHITE, s.icon, v -> applySwipe(dir, new SwipeAction(sel.pkg, sel.label + ": " + s.label, s.info.getId()))));
            }
        } else {
            list.addView(pickerRow("None (disabled)", C_DIM, null, v -> applySwipe(dir, null)));
            for (AppEntry e : apps) list.addView(pickerRow(e.label, C_WHITE, e.icon, v -> {
                List<ShortcutItem> c = shortcuts.get(pKey(e.pkg, e.user));
                if (c != null) {
                    if (!c.isEmpty()) { pickedShortcuts = c; pickingApp = e; renderSettings(); }
                    else applySwipe(dir, new SwipeAction(e.pkg, e.label, null));
                } else {
                    pickingApp = e; pickedShortcuts = Collections.emptyList(); loadingShortcuts = true; renderSettings();
                    io.execute(() -> {
                        List<ShortcutItem> l = getShortcuts(e);
                        main.post(() -> {
                            if (pickingApp == e && pickingDir == dir) {
                                loadingShortcuts = false;
                                if (!l.isEmpty()) { pickedShortcuts = l; renderSettings(); }
                                else applySwipe(dir, new SwipeAction(e.pkg, e.label, null));
                            }
                        });
                    });
                }
            }));
        }
        ScrollView sv = maxScroll(list, px(210)); sv.setBackground(bg(0x0AFFFFFF, 12f * dp, 0));
        return sv;
    }

    private void applySwipe(int dir, SwipeAction a) {
        writeSwipe(dir, a);
        if (dir == 0) swipeLeft = a; else swipeRight = a;
        pickingDir = -1; pickingApp = null; pickedShortcuts = Collections.emptyList(); loadingShortcuts = false;
        renderSettings();
    }

    private void closeOverlay() {
        if (overlay != null) { root.removeView(overlay); overlay = null; }
        activeMenuApp = null; pickingDir = -1; pickingApp = null; pickedShortcuts = Collections.emptyList(); loadingShortcuts = false;
    }

    @SuppressLint("ClickableViewAccessibility")
    private FrameLayout makeScrim() {
        final float[] sy = new float[1]; final boolean[] done = new boolean[1];
        FrameLayout scrim = new FrameLayout(this); scrim.setBackgroundColor(0x99000000);
        scrim.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        scrim.setOnClickListener(v -> closeOverlay());
        scrim.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) { sy[0] = ev.getRawY(); done[0] = false; }
            else if (ev.getActionMasked() == MotionEvent.ACTION_MOVE && !done[0] && ev.getRawY() - sy[0] > dismissPx) { done[0] = true; closeOverlay(); return true; }
            return false;
        });
        return scrim;
    }

    private LinearLayout makeSheetBody() {
        LinearLayout body = new LinearLayout(this); body.setTag("body"); body.setOrientation(LinearLayout.VERTICAL); body.setClickable(true);
        GradientDrawable d = new GradientDrawable(); d.setColor(C_SURFACE); float r = 20f * dp;
        d.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0}); body.setBackground(d);
        body.setPadding(px(20), px(18), px(20), insetBottom + px(18));
        body.setLayoutParams(new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        return body;
    }

    private LinearLayout menuRow(String lbl, int c, Bitmap ic, View.OnClickListener cl) {
        LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setBackground(bg(0x0DFFFFFF, 12f * dp, 0)); r.setPadding(px(14), px(12), px(14), px(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = px(6); r.setLayoutParams(lp);
        if (ic != null) { ImageView iv = iconView(ic, px(22), 6f * dp); ((LinearLayout.LayoutParams) iv.getLayoutParams()).rightMargin = px(12); r.addView(iv); }
        r.addView(text(lbl, 14f, c, true)); r.setOnClickListener(cl); return r;
    }

    private LinearLayout pickerRow(String lbl, int c, Bitmap ic, View.OnClickListener cl) {
        LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(px(10), px(7), px(10), px(7)); r.setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
        if (ic != null) { ImageView iv = iconView(ic, px(22), 6f * dp); ((LinearLayout.LayoutParams) iv.getLayoutParams()).rightMargin = px(10); r.addView(iv); }
        r.addView(text(lbl, 13f, c, false)); r.setOnClickListener(cl); return r;
    }

    private TextView secLabel(String s) {
        TextView t = text(s, 12f, C_DIM, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = px(8); t.setLayoutParams(lp); return t;
    }

    private TextView text(String s, float sp, int c, boolean med) {
        TextView tv = new TextView(this); tv.setText(s); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); tv.setTextColor(c);
        if (med) tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setMaxLines(1); tv.setEllipsize(TextUtils.TruncateAt.END); return tv;
    }

    private ScrollView maxScroll(View ch, int maxH) {
        ScrollView sv = new ScrollView(this) {
            @Override protected void onMeasure(int w, int h) { super.onMeasure(w, MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)); }
        };
        sv.setVerticalScrollBarEnabled(false); sv.setLayoutParams(new LinearLayout.LayoutParams(-1, -2)); sv.addView(ch); return sv;
    }

    private ImageView iconView(Bitmap b, int sz, float r) {
        ImageView iv = new ImageView(this); iv.setImageBitmap(b); iv.setScaleType(ImageView.ScaleType.FIT_CENTER); iv.setClipToOutline(true);
        iv.setOutlineProvider(new ViewOutlineProvider() { @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), r); } });
        iv.setLayoutParams(new LinearLayout.LayoutParams(sz, sz)); return iv;
    }

    private GradientDrawable bg(int c, float r, int st) {
        GradientDrawable d = new GradientDrawable(); d.setColor(c); d.setCornerRadius(r);
        if (st != 0) d.setStroke(Math.max(1, px(1)), st); return d;
    }

    private int px(int v) { return (int) (v * dp); }
    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : Math.min(v, hi); }

    @SuppressWarnings("deprecation")
    private void buzz() {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE); if (v == null) return;
            if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE));
            else v.vibrate(45L);
        } catch (Throwable ignored) {}
    }

    @SuppressLint({"WrongConstant", "PrivateApi"})
    private void expandShade() {
        try { Object s = getSystemService("statusbar"); if (s != null) Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(s); }
        catch (Throwable ignored) {}
    }
}
