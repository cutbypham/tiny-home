package com.cutbypham.tinyhome;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.ShortcutInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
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
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Zero-dependency single-file launcher.
 * Data tuple indices (avoids 3 extra inner classes in classes.dex):
 * - app (Object[7]):    0:pkg(String), 1:act(String), 2:label(String), 3:icon(Bitmap), 4:count(int), 5:hidden(boolean), 6:user(UserHandle)
 * - swipe (String[3]):  0:pkg, 1:label, 2:shortcutId
 * - shortcut (Obj[3]):  0:ShortcutInfo, 1:label(String), 2:icon(Bitmap)
 */
public final class MainActivity extends Activity implements View.OnClickListener, View.OnLayoutChangeListener, View.OnApplyWindowInsetsListener, View.OnTouchListener {
    private static final int C_BLACK = 0xFF000000, C_WHITE = 0xFFFFFFFF, C_DIM = 0x99FFFFFF, C_SUBTLE = 0x66FFFFFF, C_SURFACE = 0xFF111113, C_GREEN = 0xFF4ADE80, C_RED = 0xFFF87171;
    private static final int STYLE_GRID = 0, STYLE_ICONS = 1, STYLE_TEXT = 2;
    private static final String KEY_HIDDEN = "hidden_packages", KEY_STYLE = "app_style", PREFIX_COUNT = "count_";

    private SharedPreferences prefs;
    private LauncherApps launcherApps;
    private final Map<String, Bitmap> icons = Collections.synchronizedMap(new HashMap<>());
    private final Map<String, List<Object[]>> shortcuts = Collections.synchronizedMap(new HashMap<>());
    private final Handler main = new Handler(Looper.getMainLooper());

    private List<Object[]> apps = Collections.emptyList();
    private int appStyle = STYLE_ICONS;
    private String[] swipeLeft, swipeRight;
    private String currentVersion = "0.5.10";

    private FrameLayout root, gridHost;
    private LinearLayout undoBar;
    private TextView undoLabel;
    private View overlay, activeCell;

    private Object[] lastHidden, activeMenuApp, pickingApp;
    private boolean showHidden, loadingShortcuts, rootSwipeFired, scrimDone, cellLongFired, cellMoved;
    private int pickingDir = -1, insetTop, insetBottom;
    private List<Object[]> pickedShortcuts = Collections.emptyList();

    private float dp = 1f, swipePx, dismissPx, slopPx, rootDownX, rootDownY, scrimY, cellDownX, cellDownY;

    private final Runnable rRootLong = new Task(1, null, null, 0);
    private final Runnable rUndoHide = new Task(2, null, null, 0);
    private final Runnable rCellLong = new Task(3, null, null, 0);

    private final class Task implements Runnable {
        final int mode, dir;
        final Object a, b;
        Task(int mode, Object a, Object b, int dir) { this.mode = mode; this.a = a; this.b = b; this.dir = dir; }
        @Override @SuppressWarnings("unchecked") public void run() {
            switch (mode) {
                case 1:
                    if (!rootSwipeFired && overlay == null) { root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); openSettings(); }
                    break;
                case 2:
                    dismissUndo();
                    break;
                case 3:
                    if (!cellMoved && activeCell != null) {
                        cellLongFired = true; activeCell.setScaleX(1f); activeCell.setScaleY(1f);
                        activeCell.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        dismissUndo(); openAppMenu((Object[]) activeCell.getTag());
                    }
                    break;
                case 4: { // bg loadApps
                    List<Object[]> loaded = loadApps();
                    main.post(new Task(5, loaded, null, 0));
                    break;
                }
                case 5: { // main applyApps
                    if (isFinishing() || isDestroyed()) return;
                    List<Object[]> loaded = (List<Object[]>) a;
                    apps = loaded; renderGrid();
                    String p1 = swipeLeft != null ? swipeLeft[0] : null;
                    String p2 = swipeRight != null ? swipeRight[0] : null;
                    if ((p1 != null || p2 != null) && launcherApps.hasShortcutHostPermission()) {
                        new Thread(new Task(6, loaded, new String[]{p1, p2}, 0)).start();
                    }
                    break;
                }
                case 6: { // bg prefetch swipe shortcuts
                    String[] ps = (String[]) b;
                    for (Object[] e : (List<Object[]>) a) {
                        String pkg = (String) e[0];
                        if (pkg.equals(ps[0]) || pkg.equals(ps[1])) {
                            String k = pKey(pkg, (UserHandle) e[6]);
                            if (!shortcuts.containsKey(k)) shortcuts.put(k, fetchShortcuts(e));
                        }
                    }
                    break;
                }
                case 7: { // bg load app menu shortcuts
                    Object[] app = (Object[]) a;
                    main.post(new Task(8, app, getShortcuts(app), 0));
                    break;
                }
                case 8: { // main render app menu shortcuts
                    if (activeMenuApp == a && overlay != null) renderAppMenu((Object[]) a, (List<Object[]>) b);
                    break;
                }
                case 9: { // bg load picker shortcuts
                    Object[] e = (Object[]) a;
                    main.post(new Task(10, e, getShortcuts(e), dir));
                    break;
                }
                case 10: { // main apply picker shortcuts
                    if (pickingApp == a && pickingDir == dir) {
                        loadingShortcuts = false;
                        List<Object[]> l = (List<Object[]>) b;
                        Object[] e = (Object[]) a;
                        if (!l.isEmpty()) { pickedShortcuts = l; renderSettings(); }
                        else applySwipe(dir, new String[]{(String) e[0], (String) e[2], null});
                    }
                    break;
                }
            }
        }
    }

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
        swipePx = 42f * dp; dismissPx = 36f * dp; slopPx = 16f * dp;

        getWindow().setBackgroundDrawable(new ColorDrawable(C_BLACK));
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

        root = new FrameLayout(this);
        root.setBackgroundColor(C_BLACK);
        root.setClickable(true);

        gridHost = new FrameLayout(this);
        gridHost.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        gridHost.addOnLayoutChangeListener(this);
        root.addView(gridHost);
        undoBar = buildUndoBar();
        root.addView(undoBar);
        root.setOnApplyWindowInsetsListener(this);

        setContentView(root);
        launcherApps.registerCallback(pkgCb);
        refreshApps();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        if (overlay == null) handleRootTouch(ev);
        return super.dispatchTouchEvent(ev);
    }

    @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
        if ((r - l) != (or - ol) || (b - t) != (ob - ot)) renderGrid();
    }

    @SuppressWarnings("deprecation")
    @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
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
            if (body != null) body.setPadding(body.getPaddingLeft(), body.getPaddingTop(), body.getPaddingRight(), insetBottom + px(24));
        }
        return in;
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

    private String[] readSwipe(int d) {
        String p = dirPfx(d), pkg = prefs.getString(p + "_pkg", null);
        return pkg == null ? null : new String[]{pkg, prefs.getString(p + "_label", pkg), prefs.getString(p + "_shortcut", null)};
    }

    private void writeSwipe(int d, String[] a) {
        String p = dirPfx(d);
        SharedPreferences.Editor ed = prefs.edit();
        if (a == null) ed.remove(p + "_pkg").remove(p + "_label").remove(p + "_shortcut");
        else {
            ed.putString(p + "_pkg", a[0]).putString(p + "_label", a[1]);
            if (a[2] != null) ed.putString(p + "_shortcut", a[2]);
            else ed.remove(p + "_shortcut");
        }
        ed.apply();
    }

    private void evict(String pkg, UserHandle u) {
        if (pkg == null) return;
        if (u != null) { String k = pKey(pkg, u); icons.remove(k); shortcuts.remove(k); }
        else { dropSuffix(icons, pkg); dropSuffix(shortcuts, pkg); }
    }

    private void evictShortcuts(String pkg, UserHandle u) {
        if (pkg == null) return;
        if (u != null) shortcuts.remove(pKey(pkg, u));
        else dropSuffix(shortcuts, pkg);
    }

    private static void dropSuffix(Map<String, ?> m, String pkg) {
        String sf = ":" + pkg;
        synchronized (m) {
            Iterator<String> it = m.keySet().iterator();
            while (it.hasNext()) if (it.next().endsWith(sf)) it.remove();
        }
    }

    private static void sortApps(List<Object[]> l) {
        for (int i = 1; i < l.size(); i++) {
            Object[] cur = l.get(i);
            int cc = (Integer) cur[4], j = i - 1;
            String cl = (String) cur[2];
            while (j >= 0) {
                Object[] p = l.get(j);
                int c = Integer.compare(cc, (Integer) p[4]);
                if (c > 0 || (c == 0 && cl.compareToIgnoreCase((String) p[2]) < 0)) { l.set(j + 1, p); j--; }
                else break;
            }
            l.set(j + 1, cur);
        }
    }

    private static Bitmap toBmp(Drawable d, int size) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b); d.setBounds(0, 0, size, size); d.draw(c); return b;
    }

    private List<Object[]> loadApps() {
        UserManager um = (UserManager) getSystemService(USER_SERVICE);
        String self = getPackageName();
        Set<String> hidden = readHidden();
        Map<String, Integer> counts = new HashMap<>();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (e.getKey().startsWith(PREFIX_COUNT) && e.getValue() instanceof Integer)
                counts.put(e.getKey().substring(PREFIX_COUNT.length()), (Integer) e.getValue());
        }
        List<Object[]> out = new ArrayList<>(64);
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
                out.add(new Object[]{pkg, info.getComponentName().getClassName(),
                    lbl != null ? lbl.toString() : pkg, bmp, cnt != null ? cnt : 0, hidden.contains(pkg), u});
            }
        }
        synchronized (icons) { icons.keySet().retainAll(seen); }
        synchronized (shortcuts) { shortcuts.keySet().retainAll(seen); }
        sortApps(out);
        return out;
    }

    private boolean launch(Object[] e) {
        try {
            launcherApps.startMainActivity(new ComponentName((String) e[0], (String) e[1]), (UserHandle) e[6], null,
                ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle());
            String k = PREFIX_COUNT + e[0];
            prefs.edit().putInt(k, prefs.getInt(k, 0) + 1).apply();
            return true;
        } catch (Throwable ignored) { return false; }
    }

    private List<Object[]> fetchShortcuts(Object[] e) {
        try {
            List<ShortcutInfo> raw = launcherApps.getShortcuts(new LauncherApps.ShortcutQuery()
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                .setPackage((String) e[0]), (UserHandle) e[6]);
            if (raw == null) return Collections.emptyList();
            int dpi = getResources().getDisplayMetrics().densityDpi;
            List<Object[]> out = new ArrayList<>();
            for (int i = 0; i < raw.size() && out.size() < 5; i++) {
                ShortcutInfo s = raw.get(i);
                CharSequence lbl = s.getShortLabel() != null ? s.getShortLabel() : s.getLongLabel();
                if (lbl == null) continue;
                Bitmap bmp = null;
                try { Drawable d = launcherApps.getShortcutIconDrawable(s, dpi); if (d != null) bmp = toBmp(d, 72); }
                catch (Throwable ignored) {}
                out.add(new Object[]{s, lbl.toString(), bmp});
            }
            return out;
        } catch (Throwable ignored) { return Collections.emptyList(); }
    }

    private List<Object[]> getShortcuts(Object[] e) {
        String k = pKey((String) e[0], (UserHandle) e[6]);
        List<Object[]> c = shortcuts.get(k);
        if (c != null) return c;
        if (!launcherApps.hasShortcutHostPermission()) return Collections.emptyList();
        List<Object[]> l = fetchShortcuts(e);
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

    private boolean launchSwipe(String[] a) {
        for (Object[] e : apps) {
            if (!e[0].equals(a[0])) continue;
            if (a[2] != null) {
                for (Object[] s : getShortcuts(e)) {
                    ShortcutInfo si = (ShortcutInfo) s[0];
                    if (a[2].equals(si.getId())) return launchShortcut(si, (String) e[0]);
                }
            }
            return launch(e);
        }
        return false;
    }

    private void handleRootTouch(MotionEvent ev) {
        int act = ev.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) {
            rootDownX = ev.getRawX(); rootDownY = ev.getRawY(); rootSwipeFired = false;
            main.removeCallbacks(rRootLong); main.postDelayed(rRootLong, 420L);
        } else if (act == MotionEvent.ACTION_MOVE && !rootSwipeFired) {
            float dx = ev.getRawX() - rootDownX, dy = ev.getRawY() - rootDownY;
            float ax = Math.abs(dx), ay = Math.abs(dy);
            if (ax > slopPx || ay > slopPx) main.removeCallbacks(rRootLong);
            if (ay > swipePx && ay >= ax) {
                rootSwipeFired = true; buzz(); dismissUndo();
                if (dy < 0f) openSettings(); else expandShade();
            } else if (ax > swipePx && ax > ay) {
                String[] a = dx < 0f ? swipeLeft : swipeRight;
                if (a != null) { rootSwipeFired = true; buzz(); dismissUndo(); if (launchSwipe(a)) bumpCount(a[0]); }
            }
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            main.removeCallbacks(rRootLong);
        }
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); closeOverlay(); }
    @SuppressWarnings("deprecation") @Override public void onBackPressed() { if (overlay != null) closeOverlay(); }

    @Override protected void onDestroy() {
        main.removeCallbacks(rRootLong); main.removeCallbacks(rUndoHide); main.removeCallbacks(rCellLong);
        launcherApps.unregisterCallback(pkgCb);
        super.onDestroy();
    }

    private void refreshApps() { new Thread(new Task(4, null, null, 0)).start(); }

    private void bumpCount(String pkg) {
        for (Object[] e : apps) if (e[0].equals(pkg)) e[4] = (Integer) e[4] + 1;
        sortApps(apps); renderGrid();
    }

    private void setHiddenMem(String pkg, boolean h) {
        for (Object[] e : apps) if (e[0].equals(pkg)) e[5] = h;
        sortApps(apps); renderGrid();
    }

    private void renderGrid() {
        List<Object[]> vis = new ArrayList<>();
        for (Object[] e : apps) if (!(Boolean) e[5]) vis.add(e);
        int aw = gridHost.getWidth() - gridHost.getPaddingLeft() - gridHost.getPaddingRight();
        int ah = gridHost.getHeight() - gridHost.getPaddingTop() - gridHost.getPaddingBottom();
        gridHost.removeAllViews();
        if (vis.isEmpty() || aw <= 0 || ah <= 0) return;

        int n = vis.size();
        int cols = appStyle == STYLE_TEXT ? (n <= 48 ? 3 : 4) : (n <= 32 ? 4 : n <= 45 ? 5 : n <= 66 ? 6 : 7);
        int rows = (n + cols - 1) / cols;
        int total = rows * cols;
        int[] sr = new int[total], sc = new int[total];
        int idx = 0;
        for (int r = 0; r < rows; r++) for (int c = 0; c < cols; c++) { sr[idx] = r; sc[idx] = c; idx++; }
        int tr = rows - 1, tc = cols - 1;
        for (int i = 1; i < total; i++) {
            int cr = sr[i], cc = sc[i], j = i - 1;
            double dc = (tr - cr) * (tr - cr) * 1.15 + (tc - cc) * (tc - cc);
            while (j >= 0) {
                double dp2 = (tr - sr[j]) * (tr - sr[j]) * 1.15 + (tc - sc[j]) * (tc - sc[j]);
                if (dc < dp2 || (dc == dp2 && (cr > sr[j] || (cr == sr[j] && cc > sc[j])))) { sr[j + 1] = sr[j]; sc[j + 1] = sc[j]; j--; }
                else break;
            }
            sr[j + 1] = cr; sc[j + 1] = cc;
        }
        Object[][][] grid = new Object[rows][cols][];
        for (int i = 0; i < n; i++) grid[sr[i]][sc[i]] = vis.get(i);

        int rGap = px(appStyle == STYLE_TEXT ? 6 : 8), cGap = px(appStyle == STYLE_TEXT ? 6 : 4);
        int cellW = (aw - cGap * (cols - 1)) / cols;
        int cellH = clamp((ah - rGap * (rows - 1)) / rows, px(18), px(appStyle == STYLE_TEXT ? 48 : 88));
        int iconSize = clamp(Math.min((int) (cellW * 0.78f), Math.max(cellH - (appStyle == STYLE_GRID ? px(16) : 0), px(24))), px(26), px(56));
        float iconR = iconSize * 0.28f;

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL); col.setGravity(Gravity.BOTTOM);
        col.setLayoutParams(new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(this);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, cellH);
            if (r > 0) rlp.topMargin = rGap;
            row.setLayoutParams(rlp);
            for (int c = 0; c < cols; c++) {
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, cellH, 1f);
                if (c > 0) clp.leftMargin = cGap;
                Object[] e = grid[r][c];
                if (e == null) { View sp = new View(this); sp.setLayoutParams(clp); row.addView(sp); }
                else row.addView(buildCell(e, iconSize, iconR, clp));
            }
            col.addView(row);
        }
        gridHost.addView(col);
    }

    @SuppressLint("ClickableViewAccessibility")
    private View buildCell(Object[] app, int iconSize, float iconR, LinearLayout.LayoutParams lp) {
        View cell;
        boolean used = (Integer) app[4] > 0;
        if (appStyle == STYLE_TEXT) {
            FrameLayout f = new FrameLayout(this); f.setLayoutParams(lp); f.setPadding(px(4), 0, px(4), 0);
            TextView tv = text((String) app[2], 13f, used ? C_WHITE : C_DIM, used); tv.setGravity(Gravity.END);
            tv.setLayoutParams(new FrameLayout.LayoutParams(-1, -2, Gravity.END | Gravity.CENTER_VERTICAL));
            f.addView(tv); cell = f;
        } else {
            LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setGravity(Gravity.CENTER); l.setLayoutParams(lp);
            l.addView(iconView((Bitmap) app[3], iconSize, iconR));
            if (appStyle == STYLE_GRID) {
                TextView tv = text((String) app[2], 10f, used ? C_WHITE : C_DIM, false); tv.setGravity(Gravity.CENTER); tv.setPadding(px(2), 0, px(2), 0);
                LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2); tlp.topMargin = px(3); tv.setLayoutParams(tlp);
                l.addView(tv);
            }
            cell = l;
        }
        cell.setId(99); cell.setTag(app); cell.setOnTouchListener(this);
        return cell;
    }

    private LinearLayout buildUndoBar() {
        LinearLayout bar = new LinearLayout(this); bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackground(bg(C_SURFACE, 12f * dp, 0)); bar.setPadding(px(14), px(10), px(14), px(10)); bar.setVisibility(View.GONE);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        blp.bottomMargin = px(14); blp.leftMargin = px(16); blp.rightMargin = px(16); bar.setLayoutParams(blp);
        undoLabel = text("", 13f, C_WHITE, false); undoLabel.setLayoutParams(new LinearLayout.LayoutParams(-2, -2, 1f));
        TextView undo = text("Undo", 13f, C_GREEN, true); undo.setPadding(px(16), 0, 0, 0);
        undo.setId(1); undo.setOnClickListener(this);
        bar.addView(undoLabel); bar.addView(undo); return bar;
    }

    private void showUndo(Object[] app) {
        lastHidden = app; undoLabel.setText("Hidden " + app[2]); undoBar.setVisibility(View.VISIBLE);
        main.removeCallbacks(rUndoHide); main.postDelayed(rUndoHide, 3000L);
    }

    private void dismissUndo() { main.removeCallbacks(rUndoHide); lastHidden = null; undoBar.setVisibility(View.GONE); }

    private void openAppMenu(Object[] app) {
        closeOverlay(); activeMenuApp = app;
        List<Object[]> c = shortcuts.get(pKey((String) app[0], (UserHandle) app[6]));
        renderAppMenu(app, c != null ? c : Collections.emptyList());
        if (c == null) new Thread(new Task(7, app, null, 0)).start();
    }

    private void renderAppMenu(Object[] app, List<Object[]> sc) {
        if (overlay != null) root.removeView(overlay);
        FrameLayout scrim = makeScrim(); LinearLayout body = makeSheetBody(); scrim.addView(body);
        LinearLayout hdr = new LinearLayout(this); hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2); hlp.bottomMargin = px(16); hdr.setLayoutParams(hlp);
        if (app[3] != null) { ImageView iv = iconView((Bitmap) app[3], px(40), 10f * dp); ((LinearLayout.LayoutParams) iv.getLayoutParams()).rightMargin = px(12); hdr.addView(iv); }
        TextView title = text((String) app[2], 17f, C_WHITE, true); title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        hdr.addView(title); hdr.addView(text(app[4] + " opens", 12f, C_SUBTLE, false)); body.addView(hdr);

        if (!sc.isEmpty()) {
            for (Object[] s : sc) { View r = row((String) s[1], C_WHITE, (Bitmap) s[2], 15f, 16, 15, 8, 0x0DFFFFFF, true, 10); r.setTag(s); body.addView(r); }
            View div = new View(this); div.setBackgroundColor(0x14FFFFFF);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, Math.max(1, px(1))); dlp.topMargin = px(4); dlp.bottomMargin = px(10);
            div.setLayoutParams(dlp); body.addView(div);
        }
        body.addView(row("App info", C_DIM, null, 15f, 16, 15, 8, 0x0DFFFFFF, true, 11));
        body.addView(row("Hide app", C_WHITE, null, 15f, 16, 15, 8, 0x0DFFFFFF, true, 12));
        body.addView(row("Uninstall", C_RED, null, 15f, 16, 15, 8, 0x0DFFFFFF, true, 13));
        root.addView(scrim); overlay = scrim;
    }

    private void openSettings() { closeOverlay(); renderSettings(); }

    private void renderSettings() {
        if (overlay != null) root.removeView(overlay);
        FrameLayout scrim = makeScrim(); LinearLayout body = makeSheetBody(); scrim.addView(body);

        LinearLayout hdr = new LinearLayout(this); hdr.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-1, -2); hlp.bottomMargin = px(16); hdr.setLayoutParams(hlp);
        TextView t = text("Settings", 17f, C_WHITE, true); t.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f)); hdr.addView(t);
        TextView done = text("Done", 14f, C_WHITE, true); done.setBackground(bg(0x1AFFFFFF, 10f * dp, 0));
        done.setPadding(px(14), px(8), px(14), px(8)); done.setId(2); done.setOnClickListener(this); hdr.addView(done); body.addView(hdr);

        body.addView(secLabel("Display Style"));
        LinearLayout styles = new LinearLayout(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, -2); slp.bottomMargin = px(18); styles.setLayoutParams(slp);
        String[] sNames = {"Icons + Text", "Icons", "Text"};
        for (int i = 0; i < 3; i++) {
            boolean sel = appStyle == i;
            TextView pill = text(sNames[i], 13f, sel ? C_BLACK : C_WHITE, true); pill.setGravity(Gravity.CENTER);
            pill.setBackground(bg(sel ? C_WHITE : 0x14FFFFFF, 12f * dp, sel ? C_WHITE : 0x1FFFFFFF));
            pill.setPadding(0, px(13), 0, px(13));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, -2, 1f); if (i > 0) plp.leftMargin = px(8);
            pill.setLayoutParams(plp); pill.setId(3); pill.setTag(i); pill.setOnClickListener(this); styles.addView(pill);
        }
        body.addView(styles);

        body.addView(secLabel("Swipe Shortcuts"));
        LinearLayout sw = new LinearLayout(this);
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(-1, -2); swlp.bottomMargin = px(10); sw.setLayoutParams(swlp);
        for (int i = 0; i < 2; i++) {
            String[] cur = i == 0 ? swipeLeft : swipeRight; boolean act = pickingDir == i;
            LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
            box.setBackground(bg(act ? 0x26FFFFFF : 0x0DFFFFFF, 12f * dp, act ? C_WHITE : 0x14FFFFFF));
            box.setPadding(px(12), px(11), px(12), px(11));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, -2, 1f); if (i > 0) blp.leftMargin = px(8);
            box.setLayoutParams(blp);
            box.addView(text(i == 0 ? "Swipe Left" : "Swipe Right", 11f, C_SUBTLE, false));
            box.addView(text(cur != null ? cur[1] : "None", 13f, C_WHITE, true));
            box.setId(4); box.setTag(i); box.setOnClickListener(this); sw.addView(box);
        }
        body.addView(sw);
        if (pickingDir >= 0) body.addView(buildSwipePicker());

        List<Object[]> hidden = new ArrayList<>();
        for (Object[] e : apps) if ((Boolean) e[5]) hidden.add(e);
        LinearLayout hRow = new LinearLayout(this); hRow.setGravity(Gravity.CENTER_VERTICAL);
        hRow.setBackground(bg(0x0DFFFFFF, 12f * dp, 0)); hRow.setPadding(px(14), px(13), px(14), px(13));
        LinearLayout.LayoutParams hrlp = new LinearLayout.LayoutParams(-1, -2); hrlp.topMargin = px(10); hrlp.bottomMargin = px(10);
        hRow.setLayoutParams(hrlp);
        TextView hLbl = text("Hidden Apps (" + hidden.size() + ")", 13f, C_WHITE, true); hLbl.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        hRow.addView(hLbl); hRow.addView(text(showHidden ? "▲" : "▼", 12f, C_DIM, false));
        hRow.setId(5); hRow.setOnClickListener(this); body.addView(hRow);

        if (showHidden) {
            if (hidden.isEmpty()) {
                TextView em = text("No hidden apps", 13f, C_SUBTLE, false); em.setGravity(Gravity.CENTER); em.setPadding(0, px(10), 0, px(14)); body.addView(em);
            } else {
                LinearLayout list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
                for (Object[] e : hidden) {
                    LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL);
                    r.setBackground(bg(0x0DFFFFFF, 12f * dp, 0)); r.setPadding(px(14), px(12), px(14), px(12));
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2); rlp.bottomMargin = px(8); r.setLayoutParams(rlp);
                    if (e[3] != null) { ImageView iv = iconView((Bitmap) e[3], px(30), 8f * dp); ((LinearLayout.LayoutParams) iv.getLayoutParams()).rightMargin = px(12); r.addView(iv); }
                    TextView l = text((String) e[2], 15f, C_WHITE, false); l.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f)); r.addView(l);
                    TextView sh = text("Show", 13f, C_GREEN, true); sh.setBackground(bg(0x1A4ADE80, 8f * dp, 0));
                    sh.setPadding(px(12), px(6), px(12), px(6)); sh.setId(6); sh.setTag(e[0]); sh.setOnClickListener(this);
                    r.addView(sh); list.addView(r);
                }
                body.addView(maxScroll(list, px(240)));
            }
        }

        TextView ver = text("tiny-home v" + currentVersion + "  ·  Releases ↗", 12f, C_SUBTLE, false);
        ver.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2); vlp.topMargin = px(12); ver.setLayoutParams(vlp);
        ver.setId(7); ver.setOnClickListener(this); body.addView(ver);

        root.addView(scrim); overlay = scrim;
    }

    private View buildSwipePicker() {
        LinearLayout list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); list.setPadding(px(6), px(6), px(6), px(6));
        if (pickingApp != null) {
            list.addView(row("← Back to apps", C_SUBTLE, null, 14f, 12, 10, 0, 0, false, 20));
            if (loadingShortcuts) list.addView(row("Loading shortcuts...", C_DIM, null, 14f, 12, 10, 0, 0, false, 0));
            else {
                list.addView(row("Open " + pickingApp[2], C_WHITE, (Bitmap) pickingApp[3], 14f, 12, 10, 0, 0, false, 21));
                for (Object[] s : pickedShortcuts) { View r = row((String) s[1], C_WHITE, (Bitmap) s[2], 14f, 12, 10, 0, 0, false, 22); r.setTag(s); list.addView(r); }
            }
        } else {
            list.addView(row("None (disabled)", C_DIM, null, 14f, 12, 10, 0, 0, false, 23));
            for (Object[] e : apps) { View r = row((String) e[2], C_WHITE, (Bitmap) e[3], 14f, 12, 10, 0, 0, false, 24); r.setTag(e); list.addView(r); }
        }
        ScrollView sv = maxScroll(list, px(240)); sv.setBackground(bg(0x0AFFFFFF, 12f * dp, 0));
        return sv;
    }

    @Override public void onClick(View v) {
        switch (v.getId()) {
            case 1: if (lastHidden != null) { writeHidden((String) lastHidden[0], false); setHiddenMem((String) lastHidden[0], false); dismissUndo(); } break;
            case 2: closeOverlay(); break;
            case 3: int st = (Integer) v.getTag(); writeStyle(st); appStyle = st; renderGrid(); renderSettings(); break;
            case 4: int d = (Integer) v.getTag(); pickingApp = null; pickedShortcuts = Collections.emptyList(); loadingShortcuts = false; pickingDir = pickingDir == d ? -1 : d; renderSettings(); break;
            case 5: showHidden = !showHidden; renderSettings(); break;
            case 6: String hp = (String) v.getTag(); writeHidden(hp, false); setHiddenMem(hp, false); renderSettings(); break;
            case 7: openUri(Intent.ACTION_VIEW, "https://github.com/cutbypham/tiny-home/releases/latest"); break;
            case 10: if (activeMenuApp != null) { Object[] s = (Object[]) v.getTag(); String p = (String) activeMenuApp[0]; closeOverlay(); if (launchShortcut((ShortcutInfo) s[0], p)) bumpCount(p); } break;
            case 11: if (activeMenuApp != null) openUri(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:" + activeMenuApp[0]); break;
            case 12: if (activeMenuApp != null) { Object[] a = activeMenuApp; closeOverlay(); writeHidden((String) a[0], true); setHiddenMem((String) a[0], true); showUndo(a); } break;
            case 13: if (activeMenuApp != null) openUri(Intent.ACTION_DELETE, "package:" + activeMenuApp[0]); break;
            case 20: pickingApp = null; pickedShortcuts = Collections.emptyList(); loadingShortcuts = false; renderSettings(); break;
            case 21: if (pickingApp != null) applySwipe(pickingDir, new String[]{(String) pickingApp[0], (String) pickingApp[2], null}); break;
            case 22: if (pickingApp != null) { Object[] s = (Object[]) v.getTag(); applySwipe(pickingDir, new String[]{(String) pickingApp[0], pickingApp[2] + ": " + s[1], ((ShortcutInfo) s[0]).getId()}); } break;
            case 23: applySwipe(pickingDir, null); break;
            case 24: {
                Object[] e = (Object[]) v.getTag();
                int dir = pickingDir;
                List<Object[]> c = shortcuts.get(pKey((String) e[0], (UserHandle) e[6]));
                if (c != null) {
                    if (!c.isEmpty()) { pickedShortcuts = c; pickingApp = e; renderSettings(); }
                    else applySwipe(dir, new String[]{(String) e[0], (String) e[2], null});
                } else {
                    pickingApp = e; pickedShortcuts = Collections.emptyList(); loadingShortcuts = true; renderSettings();
                    new Thread(new Task(9, e, null, dir)).start();
                }
                break;
            }
        }
    }

    private void applySwipe(int dir, String[] a) {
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
        FrameLayout scrim = new FrameLayout(this); scrim.setBackgroundColor(0x99000000);
        scrim.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        scrim.setId(2); scrim.setOnClickListener(this); scrim.setOnTouchListener(this);
        return scrim;
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouch(View v, MotionEvent ev) {
        int a = ev.getActionMasked();
        if (v.getId() == 99) {
            if (a == MotionEvent.ACTION_DOWN) {
                main.removeCallbacks(rRootLong); activeCell = v; cellDownX = ev.getRawX(); cellDownY = ev.getRawY();
                cellLongFired = false; cellMoved = false; v.setScaleX(0.92f); v.setScaleY(0.92f);
                main.postDelayed(rCellLong, 160L); return true;
            } else if (a == MotionEvent.ACTION_MOVE) {
                float dx = ev.getRawX() - cellDownX, dy = ev.getRawY() - cellDownY;
                if (!cellMoved && !cellLongFired && (dx * dx + dy * dy > slopPx * slopPx)) {
                    cellMoved = true; main.removeCallbacks(rCellLong); v.setScaleX(1f); v.setScaleY(1f);
                }
                return true;
            } else if (a == MotionEvent.ACTION_UP) {
                main.removeCallbacks(rCellLong); v.setScaleX(1f); v.setScaleY(1f);
                if (!cellMoved && !cellLongFired && !rootSwipeFired) {
                    Object[] app = (Object[]) v.getTag(); buzz(); dismissUndo(); if (launch(app)) bumpCount((String) app[0]);
                }
                activeCell = null; return true;
            } else if (a == MotionEvent.ACTION_CANCEL) {
                cellMoved = true; main.removeCallbacks(rCellLong); v.setScaleX(1f); v.setScaleY(1f); activeCell = null; return true;
            }
            return false;
        }
        if (a == MotionEvent.ACTION_DOWN) { scrimY = ev.getRawY(); scrimDone = false; }
        else if (a == MotionEvent.ACTION_MOVE && !scrimDone && ev.getRawY() - scrimY > dismissPx) { scrimDone = true; closeOverlay(); return true; }
        return false;
    }

    private LinearLayout makeSheetBody() {
        LinearLayout body = new LinearLayout(this); body.setTag("body"); body.setOrientation(LinearLayout.VERTICAL); body.setClickable(true);
        GradientDrawable d = new GradientDrawable(); d.setColor(C_SURFACE); float r = 24f * dp;
        d.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0}); body.setBackground(d);
        body.setPadding(px(20), px(22), px(20), insetBottom + px(24));
        body.setLayoutParams(new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        return body;
    }

    private void openUri(String action, String uri) {
        closeOverlay();
        try { startActivity(new Intent(action, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Throwable ignored) {}
    }

    private LinearLayout row(String lbl, int c, Bitmap ic, float sp, int ph, int pv, int mb, int bgc, boolean med, int id) {
        LinearLayout r = new LinearLayout(this); r.setGravity(Gravity.CENTER_VERTICAL);
        if (bgc != 0) r.setBackground(bg(bgc, 12f * dp, 0));
        r.setPadding(px(ph), px(pv), px(ph), px(pv));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); if (mb > 0) lp.bottomMargin = px(mb); r.setLayoutParams(lp);
        if (ic != null) { ImageView iv = iconView(ic, px(22), 6f * dp); ((LinearLayout.LayoutParams) iv.getLayoutParams()).rightMargin = px(bgc != 0 ? 12 : 10); r.addView(iv); }
        r.addView(text(lbl, sp, c, med)); if (id != 0) { r.setId(id); r.setOnClickListener(this); } return r;
    }

    private TextView secLabel(String s) {
        TextView t = text(s, 12f, C_DIM, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = px(8); t.setLayoutParams(lp); return t;
    }

    private TextView text(String s, float sp, int c, boolean med) {
        TextView tv = new TextView(this); tv.setText(s); tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); tv.setTextColor(c);
        if (med) tv.setTypeface(Typeface.DEFAULT_BOLD); tv.setMaxLines(1); tv.setEllipsize(TextUtils.TruncateAt.END); return tv;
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

    private void buzz() {
        try {
            Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
            if (v != null) v.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Throwable ignored) {}
    }

    @SuppressLint({"WrongConstant", "PrivateApi"})
    private void expandShade() {
        try { Object s = getSystemService("statusbar"); if (s != null) Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(s); }
        catch (Throwable ignored) {}
    }
}
