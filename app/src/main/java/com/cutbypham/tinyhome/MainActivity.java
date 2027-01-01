package com.cutbypham.tinyhome;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ActivityOptions;
import android.app.role.RoleManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.ShortcutInfo;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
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

/**
 * Zero-dependency single-file launcher.
 * Data tuple indices (avoids extra inner classes in classes.dex):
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

    private List<Object[]> apps, pickedShortcuts;
    private int appStyle = STYLE_ICONS, pickingDir = -1, insetTop, insetBottom;
    private String[] swipeLeft, swipeRight;
    private String currentVersion = "";

    private FrameLayout root, gridHost;
    private LinearLayout undoBar, sheetBody;
    private TextView undoLabel, settingsCue;
    private View overlay, activeCell;
    private ScrollView sheetScroll;

    private Object[] lastHidden, activeMenuApp, pickingApp;
    private boolean showHidden, loadingShortcuts, rootSwipeFired, scrimDone, cellLongFired, cellMoved;

    private float dp = 1f, rootDownX, rootDownY;

    private final Runnable rRootLong = new Task(1, null, null);
    private final Runnable rUndoHide = new Task(2, null, null);
    private final Runnable rCellLong = new Task(3, null, null);

    private final class Task implements Runnable {
        final int mode;
        final Object a, b;
        Task(int mode, Object a, Object b) { this.mode = mode; this.a = a; this.b = b; }
        @Override @SuppressWarnings("unchecked") public void run() {
            switch (mode) {
                case 1:
                    if (!rootSwipeFired && overlay == null) { root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); openSettings(); }
                    break;
                case 2:
                    dismissUndo();
                    break;
                case 3:
                    if (!cellMoved && !rootSwipeFired && activeCell != null) {
                        cellLongFired = true; activeCell.setScaleX(1f); activeCell.setScaleY(1f);
                        activeCell.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                        dismissUndo(); openAppMenu((Object[]) activeCell.getTag());
                    }
                    break;
                case 4:
                    main.post(new Task(5, loadApps(), null));
                    break;
                case 5: {
                    if (isFinishing() || isDestroyed()) return;
                    List<Object[]> loaded = (List<Object[]>) a;
                    apps = loaded; renderGrid();
                    if ((swipeLeft != null || swipeRight != null) && isDefaultHome()) {
                        new Thread(new Task(6, loaded, null)).start();
                    }
                    break;
                }
                case 6: {
                    String p1 = swipeLeft != null ? swipeLeft[0] : null;
                    String p2 = swipeRight != null ? swipeRight[0] : null;
                    for (Object[] e : (List<Object[]>) a) {
                        String pkg = (String) e[0];
                        if (pkg.equals(p1) || pkg.equals(p2)) getShortcuts(e);
                    }
                    break;
                }
                case 7:
                    main.post(new Task(8, a, getShortcuts((Object[]) a)));
                    break;
                case 8:
                    if (activeMenuApp == a && overlay != null) renderAppMenu((Object[]) a, (List<Object[]>) b);
                    break;
                case 9:
                    main.post(new Task(10, a, getShortcuts((Object[]) a)));
                    break;
                case 10: {
                    if (pickingApp == a && pickingDir >= 0) {
                        loadingShortcuts = false;
                        List<Object[]> l = (List<Object[]>) b;
                        Object[] e = (Object[]) a;
                        if (l != null && !l.isEmpty()) { pickedShortcuts = l; renderSettings(); }
                        else applySwipe(pickingDir, new String[]{(String) e[0], (String) e[2], null});
                    }
                    break;
                }
            }
        }
    }

    private final LauncherApps.Callback pkgCb = new LauncherApps.Callback() {
        @Override public void onPackageRemoved(String pkg, UserHandle u) { evict(pkg, u, true); refreshApps(); }
        @Override public void onPackageAdded(String pkg, UserHandle u) { refreshApps(); }
        @Override public void onPackageChanged(String pkg, UserHandle u) { evict(pkg, u, true); refreshApps(); }
        @Override public void onPackagesAvailable(String[] p, UserHandle u, boolean r) { refreshApps(); }
        @Override public void onPackagesUnavailable(String[] p, UserHandle u, boolean r) { refreshApps(); }
        @Override public void onShortcutsChanged(String pkg, List<ShortcutInfo> sc, UserHandle u) { evict(pkg, u, false); }
    };

    @SuppressWarnings("deprecation")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dp = getResources().getDisplayMetrics().density;

        Window w = getWindow();
        w.setBackgroundDrawable(bg(C_BLACK, 0f, 0));
        w.setStatusBarColor(C_BLACK);
        w.setNavigationBarColor(C_BLACK);
        if (Build.VERSION.SDK_INT >= 30) w.setDecorFitsSystemWindows(false);

        prefs = getSharedPreferences("tinyhome_prefs", MODE_PRIVATE);
        launcherApps = (LauncherApps) getSystemService(LAUNCHER_APPS_SERVICE);
        String st = prefs.getString(KEY_STYLE, "ICONS");
        appStyle = "GRID".equals(st) ? STYLE_GRID : ("TEXT".equals(st) ? STYLE_TEXT : STYLE_ICONS);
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

        settingsCue = text("—", 18f, 0x40FFFFFF, true);
        settingsCue.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        settingsCue.setLayoutParams(new FrameLayout.LayoutParams(px(96), px(48), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        settingsCue.setContentDescription("Settings");
        settingsCue.setId(8);
        settingsCue.setOnClickListener(this);
        root.addView(settingsCue);

        undoBar = box(0, C_SURFACE, 0x22FFFFFF, 14, 6, null, 0);
        undoBar.setVisibility(View.GONE);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        blp.bottomMargin = px(16); blp.leftMargin = px(16); blp.rightMargin = px(16);
        undoBar.setLayoutParams(blp);
        undoLabel = text("", 13f, C_WHITE, false);
        undoLabel.setLayoutParams(lp(-2, 1f, 0, 0, 0));
        undoBar.addView(undoLabel);
        undoBar.addView(chip("Undo", C_GREEN, 0x1A4ADE80, 0, 10, lp(-2, 0f, 12, 0, 0), 1));
        root.addView(undoBar);
        root.setOnApplyWindowInsetsListener(this);

        setContentView(root);
        launcherApps.registerCallback(pkgCb);
        refreshApps();
    }

    @Override protected void onResume() {
        super.onResume();
        if (overlay != null) {
            if (activeMenuApp != null) openAppMenu(activeMenuApp);
            else renderSettings();
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        if (overlay == null) {
            handleRootTouch(ev);
        } else {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                rootDownX = ev.getRawX(); rootDownY = ev.getRawY();
                scrimDone = sheetScroll != null && sheetScroll.canScrollVertically(-1);
            } else if (act == MotionEvent.ACTION_MOVE && !scrimDone) {
                float dy = ev.getRawY() - rootDownY;
                if (dy < -px(16) || (sheetScroll != null && sheetScroll.canScrollVertically(-1))) scrimDone = true;
                else if (dy > px(36) && dy > Math.abs(ev.getRawX() - rootDownX)) { scrimDone = true; rootSwipeFired = true; closeOverlay(); return true; }
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
        if ((r - l) != (or - ol) || (b - t) != (ob - ot)) renderGrid();
    }

    @SuppressWarnings("deprecation")
    @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
        insetTop = in.getSystemWindowInsetTop();
        insetBottom = in.getSystemWindowInsetBottom();
        int ph = px(12);
        gridHost.setPadding(ph, insetTop + px(10), ph, insetBottom + px(24));
        ((FrameLayout.LayoutParams) settingsCue.getLayoutParams()).bottomMargin = insetBottom;
        ((FrameLayout.LayoutParams) undoBar.getLayoutParams()).bottomMargin = insetBottom + px(16);
        if (sheetBody != null) sheetBody.setPadding(px(20), px(12), px(20), insetBottom + px(24));
        return in;
    }

    private static String pKey(String pkg, UserHandle u) { return u.hashCode() + ":" + pkg; }
    private static String dirPfx(int d) { return d == 0 ? "swipe_left_" : "swipe_right_"; }

    private Set<String> readHidden() {
        Set<String> s = prefs.getStringSet(KEY_HIDDEN, null);
        return s == null ? new HashSet<>() : new HashSet<>(s);
    }

    private void setHidden(String pkg, boolean hide) {
        Set<String> s = readHidden();
        if (hide) s.add(pkg); else s.remove(pkg);
        prefs.edit().putStringSet(KEY_HIDDEN, s).apply();
        if (apps != null) {
            for (Object[] e : apps) if (e[0].equals(pkg)) e[5] = hide;
            sortApps(apps); renderGrid();
        }
    }

    private String[] readSwipe(int d) {
        String p = dirPfx(d), pkg = prefs.getString(p + "pkg", null);
        return pkg == null ? null : new String[]{pkg, prefs.getString(p + "label", pkg), prefs.getString(p + "shortcut", null)};
    }

    private void writeSwipe(int d, String[] a) {
        String p = dirPfx(d), ks = p + "shortcut";
        SharedPreferences.Editor ed = prefs.edit();
        if (a == null) ed.remove(p + "pkg").remove(p + "label").remove(ks);
        else {
            ed.putString(p + "pkg", a[0]).putString(p + "label", a[1]);
            if (a[2] != null) ed.putString(ks, a[2]); else ed.remove(ks);
        }
        ed.apply();
    }

    private void evict(String pkg, UserHandle u, boolean withIcon) {
        if (pkg == null || u == null) return;
        String k = pKey(pkg, u);
        if (withIcon) icons.remove(k);
        shortcuts.remove(k);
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
        int iconBmpPx = clamp(px(56), 96, 192);
        List<Object[]> out = new ArrayList<>(64);
        Set<String> seen = new HashSet<>(64);
        for (UserHandle u : um.getUserProfiles()) {
            for (LauncherActivityInfo info : launcherApps.getActivityList(null, u)) {
                String pkg = info.getComponentName().getPackageName();
                if (pkg.equals(self)) continue;
                String k = pKey(pkg, u);
                if (!seen.add(k)) continue;
                Bitmap bmp = icons.get(k);
                if (bmp == null) { bmp = toBmp(info.getBadgedIcon(0), iconBmpPx); icons.put(k, bmp); }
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

    private Bundle noAnim() { return ActivityOptions.makeCustomAnimation(this, 0, 0).toBundle(); }

    private boolean launch(Object[] e) {
        try {
            launcherApps.startMainActivity(new ComponentName((String) e[0], (String) e[1]), (UserHandle) e[6], null, noAnim());
            return true;
        } catch (Throwable ignored) { return false; }
    }

    private List<Object[]> fetchShortcuts(Object[] e) {
        List<Object[]> out = new ArrayList<>();
        try {
            List<ShortcutInfo> raw = launcherApps.getShortcuts(new LauncherApps.ShortcutQuery()
                .setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED)
                .setPackage((String) e[0]), (UserHandle) e[6]);
            if (raw != null) {
                int dpi = getResources().getDisplayMetrics().densityDpi;
                for (int i = 0; i < raw.size() && out.size() < 5; i++) {
                    ShortcutInfo s = raw.get(i);
                    if (!s.isEnabled()) continue;
                    CharSequence lbl = s.getShortLabel() != null ? s.getShortLabel() : s.getLongLabel();
                    if (lbl == null) continue;
                    Bitmap bmp = null;
                    try { Drawable d = launcherApps.getShortcutIconDrawable(s, dpi); if (d != null) bmp = toBmp(d, 72); }
                    catch (Throwable ignored) {}
                    out.add(new Object[]{s, lbl.toString(), bmp});
                }
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private List<Object[]> getShortcuts(Object[] e) {
        String k = pKey((String) e[0], (UserHandle) e[6]);
        List<Object[]> c = shortcuts.get(k);
        if (c != null) return c;
        if (!isDefaultHome()) return Collections.emptyList();
        List<Object[]> l = fetchShortcuts(e);
        shortcuts.put(k, l);
        return l;
    }

    private boolean launchShortcut(ShortcutInfo s) {
        try {
            launcherApps.startShortcut(s, null, noAnim());
            return true;
        } catch (Throwable ignored) { return false; }
    }

    private boolean launchSwipe(String[] a) {
        if (apps == null) return false;
        for (Object[] e : apps) {
            if (!e[0].equals(a[0])) continue;
            if (a[2] != null) {
                for (Object[] s : getShortcuts(e)) {
                    ShortcutInfo si = (ShortcutInfo) s[0];
                    if (a[2].equals(si.getId())) return launchShortcut(si);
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
            float ax = Math.abs(dx), ay = Math.abs(dy), sp = px(42);
            if (ax > px(16) || ay > px(16)) main.removeCallbacks(rRootLong);
            if (ay > sp && ay >= ax) {
                cancelCell(); rootSwipeFired = true; tick(); dismissUndo();
                if (dy < 0f) openSettings(); else expandShade();
            } else if (ax > sp && ax > ay) {
                String[] a = dx < 0f ? swipeLeft : swipeRight;
                if (a != null) { cancelCell(); rootSwipeFired = true; tick(); dismissUndo(); if (launchSwipe(a)) bumpCount(a[0]); }
            }
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
            main.removeCallbacks(rRootLong);
        }
    }

    private void cancelCell() {
        main.removeCallbacks(rCellLong);
        if (activeCell != null) { activeCell.setScaleX(1f); activeCell.setScaleY(1f); }
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); closeOverlay(); }
    @SuppressWarnings("deprecation") @Override public void onBackPressed() { if (overlay != null) closeOverlay(); }

    @Override protected void onDestroy() {
        main.removeCallbacks(rRootLong); main.removeCallbacks(rUndoHide); main.removeCallbacks(rCellLong);
        launcherApps.unregisterCallback(pkgCb);
        super.onDestroy();
    }

    private void refreshApps() { new Thread(new Task(4, null, null)).start(); }

    private void bumpCount(String pkg) {
        String k = PREFIX_COUNT + pkg;
        prefs.edit().putInt(k, prefs.getInt(k, 0) + 1).apply();
        if (apps != null) {
            for (Object[] e : apps) if (e[0].equals(pkg)) e[4] = (Integer) e[4] + 1;
            sortApps(apps); renderGrid();
        }
    }

    private boolean isDefaultHome() { return launcherApps.hasShortcutHostPermission(); }

    @SuppressWarnings("deprecation")
    private void requestDefaultHome() {
        try {
            if (Build.VERSION.SDK_INT >= 29 && !isDefaultHome()) {
                RoleManager rm = (RoleManager) getSystemService(ROLE_SERVICE);
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), 1);
                    return;
                }
            }
        } catch (Throwable ignored) {}
        openUri(Settings.ACTION_HOME_SETTINGS, null);
    }

    private void renderGrid() {
        if (apps == null) return;
        List<Object[]> vis = new ArrayList<>();
        for (Object[] e : apps) if (!(Boolean) e[5]) vis.add(e);
        int aw = gridHost.getWidth() - gridHost.getPaddingLeft() - gridHost.getPaddingRight();
        int ah = gridHost.getHeight() - gridHost.getPaddingTop() - gridHost.getPaddingBottom();
        gridHost.removeAllViews();
        if (aw <= 0 || ah <= 0) return;
        if (vis.isEmpty()) {
            TextView empty = text("Swipe up for settings", 14f, C_SUBTLE, false);
            empty.setLayoutParams(new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
            empty.setId(8); empty.setOnClickListener(this);
            gridHost.addView(empty);
            return;
        }

        int n = vis.size();
        int cols = appStyle == STYLE_TEXT ? (n <= 48 ? 3 : 4) : (n <= 32 ? 4 : n <= 45 ? 5 : n <= 66 ? 6 : 7);
        int rows = (n + cols - 1) / cols;
        int total = rows * cols;
        int[] pos = new int[total];
        for (int i = 0; i < total; i++) pos[i] = i;
        int tr = rows - 1, tc = cols - 1;
        for (int i = 1; i < total; i++) {
            int p = pos[i], cr = p / cols, cc = p % cols, j = i - 1;
            double dc = (tr - cr) * (tr - cr) * 1.15 + (tc - cc) * (tc - cc);
            while (j >= 0) {
                int pj = pos[j], jr = pj / cols, jc = pj % cols;
                double dp2 = (tr - jr) * (tr - jr) * 1.15 + (tc - jc) * (tc - jc);
                if (dc < dp2 || (dc == dp2 && pj < p)) { pos[j + 1] = pj; j--; }
                else break;
            }
            pos[j + 1] = p;
        }
        Object[][] grid = new Object[total][];
        for (int i = 0; i < n; i++) grid[pos[i]] = vis.get(i);

        int rGap = px(appStyle == STYLE_TEXT ? 6 : 8), cGap = px(appStyle == STYLE_TEXT ? 6 : 4);
        int cellW = (aw - cGap * (cols - 1)) / cols;
        int cellH = clamp((ah - rGap * (rows - 1)) / rows, px(appStyle == STYLE_TEXT ? 30 : 24), px(appStyle == STYLE_TEXT ? 48 : 88));
        int iconSize = clamp(Math.min((int) (cellW * 0.78f), Math.max(cellH - (appStyle == STYLE_GRID ? px(18) : 0), px(24))), px(26), px(56));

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
                Object[] e = grid[r * cols + c];
                if (e == null) { View sp = new View(this); sp.setLayoutParams(clp); row.addView(sp); }
                else row.addView(buildCell(e, iconSize, clp));
            }
            col.addView(row);
        }
        gridHost.addView(col);
    }

    @SuppressLint("ClickableViewAccessibility")
    private View buildCell(Object[] app, int iconSize, LinearLayout.LayoutParams lp) {
        View cell;
        boolean used = (Integer) app[4] > 0;
        String lbl = (String) app[2];
        if (appStyle == STYLE_TEXT) {
            TextView tv = text(lbl, 13f, used ? C_WHITE : C_DIM, used);
            tv.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            tv.setPadding(px(6), 0, px(6), 0);
            tv.setLayoutParams(lp);
            cell = tv;
        } else {
            LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setGravity(Gravity.CENTER); l.setLayoutParams(lp);
            l.addView(iconView((Bitmap) app[3], iconSize));
            if (appStyle == STYLE_GRID) {
                TextView tv = text(lbl, 11f, used ? C_WHITE : C_DIM, false); tv.setGravity(Gravity.CENTER); tv.setPadding(px(2), 0, px(2), 0);
                tv.setLayoutParams(lp(-1, 0f, 0, 3, 0));
                l.addView(tv);
            }
            cell = l;
        }
        cell.setContentDescription(lbl);
        cell.setTag(app); cell.setOnTouchListener(this);
        return cell;
    }

    private void showUndo(Object[] app) {
        lastHidden = app; undoLabel.setText("Hidden " + app[2]); undoBar.setVisibility(View.VISIBLE);
        main.removeCallbacks(rUndoHide); main.postDelayed(rUndoHide, 4000L);
    }

    private void dismissUndo() { main.removeCallbacks(rUndoHide); lastHidden = null; undoBar.setVisibility(View.GONE); }

    private void openAppMenu(Object[] app) {
        closeOverlay(); activeMenuApp = app;
        List<Object[]> c = shortcuts.get(pKey((String) app[0], (UserHandle) app[6]));
        renderAppMenu(app, c);
        if (c == null && isDefaultHome()) new Thread(new Task(7, app, null)).start();
    }

    private void renderAppMenu(Object[] app, List<Object[]> sc) {
        LinearLayout body = openSheet();
        LinearLayout hdr = box(0, 0, 0, 0, 0, lp(-1, 0f, 0, 0, 16), 0);
        addIc(hdr, (Bitmap) app[3], 40, 12);
        TextView title = text((String) app[2], 17f, C_WHITE, true); title.setLayoutParams(lp(0, 1f, 0, 0, 0));
        int cnt = (Integer) app[4];
        hdr.addView(title); hdr.addView(text(cnt + (cnt == 1 ? " open" : " opens"), 12f, C_SUBTLE, false)); body.addView(hdr);

        if (sc != null && !sc.isEmpty()) {
            for (Object[] s : sc) { View r = row((String) s[1], C_WHITE, (Bitmap) s[2], 0x0DFFFFFF, 10); r.setTag(s); body.addView(r); }
            View div = new View(this); div.setBackgroundColor(0x14FFFFFF);
            LinearLayout.LayoutParams dlp = lp(-1, 0f, 0, 4, 12); dlp.height = Math.max(1, px(1));
            div.setLayoutParams(dlp); body.addView(div);
        } else if (!isDefaultHome()) {
            body.addView(row("Set default home for quick actions →", C_DIM, null, 0x0DFFFFFF, 9));
        }
        LinearLayout pair = box(0, 0, 0, 0, 0, lp(-1, 0f, 0, 0, 8), 0);
        pair.addView(chip("App info", C_DIM, 0x0DFFFFFF, 0, 14, lp(0, 1f, 0, 0, 0), 11));
        pair.addView(chip("Hide app", C_WHITE, 0x0DFFFFFF, 0, 14, lp(0, 1f, 8, 0, 0), 12));
        body.addView(pair);
        body.addView(chip("Uninstall", C_RED, 0x1AF87171, 0, 14, lp(-1, 0f, 0, 0, 0), 13));
    }

    private void openSettings() { closeOverlay(); renderSettings(); }

    private void renderSettings() {
        LinearLayout body = openSheet();
        LinearLayout hdr = box(0, 0, 0, 0, 0, lp(-1, 0f, 0, 0, 16), 0);
        TextView t = text("Settings", 17f, C_WHITE, true); t.setLayoutParams(lp(0, 1f, 0, 0, 0)); hdr.addView(t);
        hdr.addView(chip("Done", C_WHITE, 0x1AFFFFFF, 0, 10, null, 2)); body.addView(hdr);

        boolean def = isDefaultHome();
        LinearLayout defRow = box(0, def ? 0x0DFFFFFF : C_WHITE, 0, 14, 13, lp(-1, 0f, 0, 0, 16), 9);
        TextView dLbl = text(def ? "Default Home" : "Set as Default Home", 13.5f, def ? C_WHITE : C_BLACK, true);
        dLbl.setLayoutParams(lp(0, 1f, 0, 0, 0));
        defRow.addView(dLbl);
        defRow.addView(text(def ? "Active" : "→", 12f, def ? C_GREEN : C_BLACK, true));
        body.addView(defRow);

        body.addView(secLabel("Display Style"));
        LinearLayout styles = box(0, 0, 0, 0, 0, lp(-1, 0f, 0, 0, 16), 0);
        String[] sNames = {"Icons + Text", "Icons", "Text"};
        for (int i = 0; i < 3; i++) {
            boolean sel = appStyle == i;
            TextView c = chip(sNames[i], sel ? C_BLACK : C_WHITE, sel ? C_WHITE : 0x14FFFFFF, sel ? C_WHITE : 0x1FFFFFFF, 13, lp(0, 1f, i > 0 ? 8 : 0, 0, 0), 3);
            c.setTag(i); styles.addView(c);
        }
        body.addView(styles);

        body.addView(secLabel("Swipe Shortcuts"));
        LinearLayout sw = box(0, 0, 0, 0, 0, lp(-1, 0f, 0, 0, 10), 0);
        for (int i = 0; i < 2; i++) {
            String[] cur = i == 0 ? swipeLeft : swipeRight; boolean act = pickingDir == i;
            LinearLayout b = box(1, act ? 0x26FFFFFF : 0x0DFFFFFF, act ? C_WHITE : 0x14FFFFFF, 12, 12, lp(0, 1f, i > 0 ? 8 : 0, 0, 0), 4);
            b.setTag(i);
            b.addView(text(i == 0 ? "← Swipe Left" : "Swipe Right →", 11f, C_SUBTLE, false));
            b.addView(text(cur != null ? cur[1] : "None", 13f, C_WHITE, true));
            sw.addView(b);
        }
        body.addView(sw);
        if (pickingDir >= 0) body.addView(buildSwipePicker());

        List<Object[]> hidden = new ArrayList<>();
        if (apps != null) for (Object[] e : apps) if ((Boolean) e[5]) hidden.add(e);
        LinearLayout hRow = box(0, 0x0DFFFFFF, 0, 14, 14, lp(-1, 0f, 0, 10, 10), 5);
        TextView hLbl = text("Hidden Apps (" + hidden.size() + ")", 13f, C_WHITE, true); hLbl.setLayoutParams(lp(0, 1f, 0, 0, 0));
        hRow.addView(hLbl); hRow.addView(text(showHidden ? "▲" : "▼", 12f, C_DIM, false));
        body.addView(hRow);

        if (showHidden) {
            if (hidden.isEmpty()) {
                TextView em = text("No hidden apps", 13f, C_SUBTLE, false); em.setGravity(Gravity.CENTER); em.setPadding(0, px(10), 0, px(14)); body.addView(em);
            } else {
                LinearLayout list = box(1, 0, 0, 0, 0, null, 0);
                for (Object[] e : hidden) {
                    LinearLayout r = box(0, 0x0DFFFFFF, 0, 14, 10, lp(-1, 0f, 0, 0, 8), 6);
                    r.setTag(e[0]);
                    addIc(r, (Bitmap) e[3], 30, 12);
                    TextView l = text((String) e[2], 15f, C_WHITE, false); l.setLayoutParams(lp(0, 1f, 0, 0, 0)); r.addView(l);
                    TextView sh = text("Show", 13f, C_GREEN, true); sh.setBackground(bg(0x1A4ADE80, 8f * dp, 0)); sh.setPadding(px(12), px(6), px(12), px(6));
                    r.addView(sh);
                    list.addView(r);
                }
                body.addView(maxScroll(list));
            }
        }

        TextView ver = text("tiny-home v" + currentVersion + "  ·  Releases ↗", 12f, C_SUBTLE, false);
        ver.setGravity(Gravity.CENTER); ver.setPadding(0, px(10), 0, px(4));
        ver.setLayoutParams(lp(-1, 0f, 0, 4, 0));
        ver.setId(7); ver.setOnClickListener(this); body.addView(ver);
    }

    private View buildSwipePicker() {
        LinearLayout list = box(1, 0, 0, 6, 6, null, 0);
        if (pickingApp != null) {
            list.addView(row("← Back to apps", C_SUBTLE, null, 0, 20));
            if (loadingShortcuts) list.addView(row("Loading shortcuts...", C_DIM, null, 0, 0));
            else {
                list.addView(row("Open " + pickingApp[2], C_WHITE, (Bitmap) pickingApp[3], 0, 21));
                if (pickedShortcuts != null) for (Object[] s : pickedShortcuts) { View r = row((String) s[1], C_WHITE, (Bitmap) s[2], 0, 22); r.setTag(s); list.addView(r); }
            }
        } else {
            list.addView(row("None (disabled)", C_DIM, null, 0, 23));
            if (apps != null) for (Object[] e : apps) { View r = row((String) e[2], C_WHITE, (Bitmap) e[3], 0, 24); r.setTag(e); list.addView(r); }
        }
        ScrollView sv = maxScroll(list); sv.setBackground(bg(0x0AFFFFFF, 12f * dp, 0));
        return sv;
    }

    private void resetPick(int dir) { pickingDir = dir; pickingApp = null; pickedShortcuts = null; loadingShortcuts = false; }

    @Override public void onClick(View v) {
        switch (v.getId()) {
            case 1: if (lastHidden != null) { setHidden((String) lastHidden[0], false); dismissUndo(); } break;
            case 2: closeOverlay(); break;
            case 3: int st = (Integer) v.getTag(); prefs.edit().putString(KEY_STYLE, st == STYLE_GRID ? "GRID" : (st == STYLE_TEXT ? "TEXT" : "ICONS")).apply(); appStyle = st; renderGrid(); renderSettings(); break;
            case 4: int d = (Integer) v.getTag(); resetPick(pickingDir == d ? -1 : d); if (pickingDir >= 0) showHidden = false; renderSettings(); break;
            case 5: showHidden = !showHidden; if (showHidden) resetPick(-1); renderSettings(); break;
            case 6: setHidden((String) v.getTag(), false); renderSettings(); break;
            case 7: openUri(Intent.ACTION_VIEW, "https://github.com/cutbypham/tiny-home/releases/latest"); break;
            case 8: tick(); openSettings(); break;
            case 9: requestDefaultHome(); break;
            case 10: if (activeMenuApp != null) { Object[] s = (Object[]) v.getTag(); String p = (String) activeMenuApp[0]; closeOverlay(); if (launchShortcut((ShortcutInfo) s[0])) bumpCount(p); } break;
            case 11: if (activeMenuApp != null) openUri(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:" + activeMenuApp[0]); break;
            case 12: if (activeMenuApp != null) { Object[] a = activeMenuApp; closeOverlay(); setHidden((String) a[0], true); showUndo(a); } break;
            case 13: if (activeMenuApp != null) openUri(Intent.ACTION_DELETE, "package:" + activeMenuApp[0]); break;
            case 20: resetPick(pickingDir); renderSettings(); break;
            case 21: if (pickingApp != null) applySwipe(pickingDir, new String[]{(String) pickingApp[0], (String) pickingApp[2], null}); break;
            case 22: if (pickingApp != null) { Object[] s = (Object[]) v.getTag(); applySwipe(pickingDir, new String[]{(String) pickingApp[0], pickingApp[2] + ": " + s[1], ((ShortcutInfo) s[0]).getId()}); } break;
            case 23: applySwipe(pickingDir, null); break;
            case 24: {
                Object[] e = (Object[]) v.getTag();
                int dir = pickingDir;
                if (!isDefaultHome()) { applySwipe(dir, new String[]{(String) e[0], (String) e[2], null}); break; }
                List<Object[]> c = shortcuts.get(pKey((String) e[0], (UserHandle) e[6]));
                if (c != null) {
                    if (!c.isEmpty()) { pickedShortcuts = c; pickingApp = e; renderSettings(); }
                    else applySwipe(dir, new String[]{(String) e[0], (String) e[2], null});
                } else {
                    pickingApp = e; pickedShortcuts = null; loadingShortcuts = true; renderSettings();
                    new Thread(new Task(9, e, null)).start();
                }
                break;
            }
        }
    }

    private void applySwipe(int dir, String[] a) {
        writeSwipe(dir, a);
        if (dir == 0) swipeLeft = a; else swipeRight = a;
        resetPick(-1);
        renderSettings();
    }

    private void closeOverlay() {
        if (overlay != null) { root.removeView(overlay); overlay = null; }
        sheetBody = null; sheetScroll = null; activeMenuApp = null; resetPick(-1);
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouch(View v, MotionEvent ev) {
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            main.removeCallbacks(rRootLong); activeCell = v;
            cellLongFired = false; cellMoved = false; v.setScaleX(0.92f); v.setScaleY(0.92f);
            main.postDelayed(rCellLong, 200L); return true;
        } else if (a == MotionEvent.ACTION_MOVE) {
            float dx = ev.getRawX() - rootDownX, dy = ev.getRawY() - rootDownY, sl = px(16);
            if (!cellMoved && !cellLongFired && (dx * dx + dy * dy > sl * sl)) {
                cellMoved = true; cancelCell();
            }
            return true;
        } else if (a == MotionEvent.ACTION_UP) {
            cancelCell();
            if (!cellMoved && !cellLongFired && !rootSwipeFired) {
                Object[] app = (Object[]) v.getTag(); tick(); dismissUndo(); if (launch(app)) bumpCount((String) app[0]);
            }
            activeCell = null; return true;
        } else if (a == MotionEvent.ACTION_CANCEL) {
            cellMoved = true; cancelCell(); activeCell = null; return true;
        }
        return false;
    }

    private LinearLayout openSheet() {
        sheetScroll = null;
        if (overlay != null) root.removeView(overlay);
        FrameLayout scrim = new FrameLayout(this); scrim.setBackgroundColor(0x99000000);
        scrim.setLayoutParams(new FrameLayout.LayoutParams(-1, -1));
        scrim.setId(2); scrim.setOnClickListener(this);

        LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setClickable(true);
        GradientDrawable d = new GradientDrawable(); d.setColor(C_SURFACE); float r = 24f * dp;
        d.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0}); d.setStroke(Math.max(1, px(1)), 0x1AFFFFFF); body.setBackground(d);
        body.setPadding(px(20), px(12), px(20), insetBottom + px(24));
        body.setLayoutParams(new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        View handle = new View(this);
        handle.setBackground(bg(0x38FFFFFF, 2f * dp, 0));
        LinearLayout.LayoutParams hlp = lp(px(36), 0f, 0, 0, 14); hlp.height = px(4); hlp.gravity = Gravity.CENTER_HORIZONTAL;
        handle.setLayoutParams(hlp); body.addView(handle);

        scrim.addView(body);
        root.addView(scrim); overlay = scrim; sheetBody = body;
        return body;
    }

    private void openUri(String action, String uri) {
        closeOverlay();
        try { startActivity(new Intent(action, uri != null ? Uri.parse(uri) : null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Throwable ignored) {}
    }

    private void addIc(LinearLayout r, Bitmap b, int sz, int mr) {
        if (b == null) return;
        ImageView iv = iconView(b, px(sz));
        ((LinearLayout.LayoutParams) iv.getLayoutParams()).rightMargin = px(mr);
        r.addView(iv);
    }

    private LinearLayout.LayoutParams lp(int w, float wt, int lm, int tm, int bm) {
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(w, -2, wt);
        if (lm > 0) l.leftMargin = px(lm);
        if (tm > 0) l.topMargin = px(tm);
        if (bm > 0) l.bottomMargin = px(bm);
        return l;
    }

    private LinearLayout box(int orient, int bgc, int st, int ph, int pv, LinearLayout.LayoutParams lp, int id) {
        LinearLayout l = new LinearLayout(this);
        if (orient != 0) l.setOrientation(orient);
        else l.setGravity(Gravity.CENTER_VERTICAL);
        if (id != 0) l.setBackground(ripple(bgc, st));
        else if (bgc != 0) l.setBackground(bg(bgc, 12f * dp, st));
        if (ph != 0 || pv != 0) l.setPadding(px(ph), px(pv), px(ph), px(pv));
        if (lp != null) l.setLayoutParams(lp);
        if (id != 0) { l.setId(id); l.setOnClickListener(this); }
        return l;
    }

    private TextView chip(String s, int c, int bgc, int st, int pv, LinearLayout.LayoutParams lp, int id) {
        TextView t = text(s, 13.5f, c, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(ripple(bgc, st));
        t.setPadding(px(pv == 10 ? 16 : 12), px(pv), px(pv == 10 ? 16 : 12), px(pv));
        if (lp != null) t.setLayoutParams(lp);
        t.setId(id); t.setOnClickListener(this);
        return t;
    }

    private LinearLayout row(String lbl, int c, Bitmap ic, int bgc, int id) {
        boolean card = bgc != 0;
        LinearLayout r = box(0, bgc, 0, card ? 16 : 12, card ? 14 : 12, lp(-1, 0f, 0, 0, card ? 8 : 0), id);
        addIc(r, ic, 22, card ? 12 : 10);
        r.addView(text(lbl, card ? 15f : 14f, c, card));
        return r;
    }

    private TextView secLabel(String s) {
        TextView t = text(s, 12f, C_DIM, false);
        t.setLayoutParams(lp(-1, 0f, 0, 0, 8)); return t;
    }

    private TextView text(String s, float sp, int c, boolean med) {
        TextView tv = new TextView(this); tv.setText(s); tv.setTextSize(sp); tv.setTextColor(c);
        if (med) tv.setTypeface(Typeface.DEFAULT_BOLD); tv.setMaxLines(1); tv.setEllipsize(TextUtils.TruncateAt.END); return tv;
    }

    private ScrollView maxScroll(LinearLayout ch) {
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        sv.setLayoutParams(new LinearLayout.LayoutParams(-1, ch.getChildCount() > 4 ? px(240) : -2));
        sv.addView(ch);
        sheetScroll = sv;
        return sv;
    }

    private ImageView iconView(Bitmap b, int sz) {
        ImageView iv = new ImageView(this); iv.setImageBitmap(b);
        iv.setBackground(bg(0x01000000, sz * 0.27f, 0));
        iv.setClipToOutline(true);
        iv.setLayoutParams(new LinearLayout.LayoutParams(sz, sz)); return iv;
    }

    private Drawable ripple(int c, int st) {
        GradientDrawable d = bg(c != 0 ? c : C_BLACK, 12f * dp, st);
        return new RippleDrawable(ColorStateList.valueOf(0x33888888), c != 0 ? d : null, d);
    }

    private GradientDrawable bg(int c, float r, int st) {
        GradientDrawable d = new GradientDrawable(); d.setColor(c); d.setCornerRadius(r);
        if (st != 0) d.setStroke(Math.max(1, px(1)), st); return d;
    }

    private int px(int v) { return (int) (v * dp); }
    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : Math.min(v, hi); }
    private void tick() { root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); }

    @SuppressLint({"WrongConstant", "PrivateApi"})
    private void expandShade() {
        try { Object s = getSystemService("statusbar"); if (s != null) Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(s); }
        catch (Throwable ignored) {}
    }
}
