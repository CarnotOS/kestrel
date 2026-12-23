package org.carnot.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.FileReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * CarnotLauncherActivity (CarnotOS Kestrel v0.6):
 * Calm, daily-driver minimalist OLED Home Shell (<= 20 KB APK).
 * Zero AndroidX, zero Compose, zero cached icon bitmaps, zero GPU EGL context.
 * Play-Store ready: live package BroadcastReceiver updates app drawer without
 * re-querying PackageManager on onResume(), plus onTrimMemory() state release.
 */
public final class CarnotLauncherActivity extends Activity {

    private static final String PREFS_NAME = "carnot_shell_prefs";
    private static final String KEY_PINS = "pinned_pkgs";
    private static final String[] STATUS_PATHS = {
        "/data/misc/carnot/status.txt",
        "/data/local/tmp/carnot_memd_status.txt"
    };
    private static final int MSG_TICK = 1;
    private static final int MSG_RELOAD = 2;

    private static final class AppEntry {
        final String label;
        final String labelLower;
        final String pkg;
        final String cls;

        AppEntry(String label, String pkg, String cls) {
            this.label = label;
            this.labelLower = label.toLowerCase(Locale.ROOT);
            this.pkg = pkg;
            this.cls = cls;
        }
    }

    private final List<AppEntry> allApps = new ArrayList<>();
    private final List<AppEntry> visibleApps = new ArrayList<>();
    private final Set<String> pinnedPkgs = new HashSet<>();

    private final Handler handler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            if (msg.what == MSG_TICK) {
                if (!resumed) return;
                updateClockAndHud();
                sendEmptyMessageDelayed(MSG_TICK, 5000);
            } else if (msg.what == MSG_RELOAD) {
                if (!isFinishing() && !isDestroyed()) {
                    loadApps();
                }
            }
        }
    };

    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String act = intent.getAction();
            if (Intent.ACTION_PACKAGE_ADDED.equals(act)
                    || Intent.ACTION_PACKAGE_REMOVED.equals(act)
                    || Intent.ACTION_PACKAGE_CHANGED.equals(act)) {
                handler.removeMessages(MSG_RELOAD);
                handler.sendEmptyMessageDelayed(MSG_RELOAD, 120);
            }
        }
    };

    private SimpleDateFormat timeFmt;
    private SimpleDateFormat dateFmt;
    private TextView clockView;
    private TextView dateBattView;
    private TextView hudView;
    private LinearLayout dockRow;
    private EditText filterInput;
    private AppListAdapter adapter;
    private AlertDialog activeDialog;
    private boolean resumed = false;
    private boolean hudExpanded = false;
    private boolean pkgReceiverRegistered = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // RGB_565 halves window surface buffer RAM (2.3 MB vs 4.6 MB per buffer on 720x1600)
        getWindow().setFormat(PixelFormat.RGB_565);
        loadPins();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        int pad = dp(18);
        root.setPadding(pad, dp(40), pad, dp(14));

        // 1. Calm Hero Clock + Date/Battery Header
        clockView = new TextView(this);
        clockView.setTextColor(Color.WHITE);
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 44);
        clockView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        root.addView(clockView);

        dateBattView = new TextView(this);
        dateBattView.setTextColor(Color.rgb(160, 170, 178));
        dateBattView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        dateBattView.setPadding(0, dp(3), 0, dp(3));
        dateBattView.setOnClickListener(v -> openQuickPanel());
        LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dbLp.bottomMargin = dp(12);
        root.addView(dateBattView, dbLp);

        // 2. Compact Tappable Carnot Telemetry Pill (calm 1-line default, tap to expand)
        hudView = new TextView(this);
        hudView.setTextColor(Color.rgb(120, 224, 172));
        hudView.setBackgroundColor(Color.rgb(16, 22, 20));
        hudView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hudView.setTypeface(Typeface.MONOSPACE);
        hudView.setPadding(dp(10), dp(7), dp(10), dp(7));
        hudView.setOnClickListener(v -> {
            hudExpanded = !hudExpanded;
            updateClockAndHud();
        });
        LinearLayout.LayoutParams hudLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hudLp.bottomMargin = dp(14);
        root.addView(hudView, hudLp);

        // 3. One-Tap Quick Dock (Phone, Messages, Contacts, Settings)
        dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams dockLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dockLp.bottomMargin = dp(14);
        root.addView(dockRow, dockLp);

        // 4. Instant Filter Bar
        filterInput = new EditText(this);
        filterInput.setHint("Search apps...");
        filterInput.setHintTextColor(Color.rgb(105, 114, 122));
        filterInput.setTextColor(Color.WHITE);
        filterInput.setBackgroundColor(Color.rgb(22, 26, 30));
        filterInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        filterInput.setSingleLine(true);
        filterInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams filterLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        filterLp.bottomMargin = dp(10);
        root.addView(filterInput, filterLp);

        // 5. Flat Zero-Bitmap App Drawer (Pinned apps float to top)
        ListView listView = new ListView(this);
        listView.setDividerHeight(1);
        listView.setCacheColorHint(Color.BLACK);
        adapter = new AppListAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < visibleApps.size()) {
                launchApp(visibleApps.get(pos));
            }
        });
        listView.setOnItemLongClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < visibleApps.size()) {
                showAppMenu(visibleApps.get(pos));
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f);
        root.addView(listView, listLp);

        filterInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                applyFilter(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        setContentView(root);
        loadApps();

        IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pkgFilter.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(pkgReceiver, pkgFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(pkgReceiver, pkgFilter);
        }
        pkgReceiverRegistered = true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        // Avoid redundant PackageManager IPC on Home press; pkgReceiver keeps allApps live
        if (allApps.isEmpty()) {
            loadApps();
        } else {
            if (visibleApps.isEmpty()) {
                String q = (filterInput != null && filterInput.getText() != null)
                        ? filterInput.getText().toString() : "";
                applyFilter(q);
            }
            if (dockRow != null && dockRow.getChildCount() == 0) {
                rebuildDock();
            }
        }
        updateClockAndHud();
        handler.removeMessages(MSG_TICK);
        handler.sendEmptyMessageDelayed(MSG_TICK, 5000);
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeMessages(MSG_TICK);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        dismissDialog();
        if (pkgReceiverRegistered) {
            pkgReceiverRegistered = false;
            try {
                unregisterReceiver(pkgReceiver);
            } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            hudExpanded = false;
            dismissDialog();
            timeFmt = null;
            dateFmt = null;
            if (!resumed) {
                handler.removeMessages(MSG_TICK);
                if (!visibleApps.isEmpty()) {
                    visibleApps.clear();
                    if (adapter != null) adapter.notifyDataSetChanged();
                }
            }
        }
        if (level >= TRIM_MEMORY_MODERATE && !resumed && dockRow != null) {
            dockRow.removeAllViews();
        }
    }

    private void dismissDialog() {
        if (activeDialog != null) {
            try {
                if (activeDialog.isShowing()) activeDialog.dismiss();
            } catch (Throwable ignored) {}
            activeDialog = null;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (filterInput != null && filterInput.getText().length() > 0) {
            filterInput.setText("");
        }
    }

    private void loadPins() {
        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        Set<String> saved = sp.getStringSet(KEY_PINS, null);
        pinnedPkgs.clear();
        if (saved != null) pinnedPkgs.addAll(saved);
    }

    private void togglePin(String pkg) {
        if (pinnedPkgs.contains(pkg)) pinnedPkgs.remove(pkg);
        else pinnedPkgs.add(pkg);
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putStringSet(KEY_PINS, new HashSet<>(pinnedPkgs))
                .apply();
        sortAndRefresh();
    }

    private void showAppMenu(AppEntry entry) {
        dismissDialog();
        boolean isPinned = pinnedPkgs.contains(entry.pkg);
        String[] items = new String[] {
            isPinned ? "Unpin from top" : "Pin to top",
            "App info"
        };
        activeDialog = new AlertDialog.Builder(this)
                .setTitle(entry.label)
                .setItems(items, (d, which) -> {
                    activeDialog = null;
                    if (which == 0) {
                        togglePin(entry.pkg);
                    } else if (which == 1) {
                        Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", entry.pkg, null));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                    }
                })
                .show();
    }

    private void loadApps() {
        PackageManager pm = getPackageManager();
        if (pm == null) return;
        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(query, 0);

        allApps.clear();
        String selfPkg = getPackageName();
        if (infos != null) {
            for (ResolveInfo ri : infos) {
                if (ri == null || ri.activityInfo == null) continue;
                if (selfPkg.equals(ri.activityInfo.packageName)) continue;
                CharSequence cs = ri.loadLabel(pm);
                String label = (cs != null && cs.length() > 0) ? cs.toString() : ri.activityInfo.packageName;
                allApps.add(new AppEntry(label, ri.activityInfo.packageName, ri.activityInfo.name));
            }
        }
        sortAndRefresh();
        rebuildDock();
        if (resumed) updateClockAndHud();
    }

    private void sortAndRefresh() {
        Collections.sort(allApps, (a, b) -> {
            boolean ap = pinnedPkgs.contains(a.pkg);
            boolean bp = pinnedPkgs.contains(b.pkg);
            return (ap != bp) ? (ap ? -1 : 1) : a.labelLower.compareTo(b.labelLower);
        });
        String q = (filterInput != null && filterInput.getText() != null)
                ? filterInput.getText().toString() : "";
        applyFilter(q);
    }

    private void rebuildDock() {
        if (dockRow == null) return;
        dockRow.removeAllViews();
        String[][] defaults = {
            {"Phone", "dialer"},
            {"Messages", "messaging"},
            {"Contacts", "contacts"},
            {"Settings", "com.android.settings"}
        };
        int added = 0;
        for (String[] slot : defaults) {
            AppEntry match = findByKeyword(slot[1]);
            if (match == null) continue;
            TextView btn = new TextView(this);
            btn.setText(slot[0]);
            btn.setTextColor(Color.rgb(230, 238, 244));
            btn.setBackgroundColor(Color.rgb(26, 30, 36));
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(dp(6), dp(11), dp(6), dp(11));
            final AppEntry target = match;
            btn.setOnClickListener(v -> launchApp(target));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f);
            if (added > 0) lp.leftMargin = dp(6);
            dockRow.addView(btn, lp);
            added++;
        }
    }

    private AppEntry findByKeyword(String kw) {
        for (AppEntry e : allApps) {
            if (e.pkg.contains(kw)) return e;
        }
        return null;
    }

    private void applyFilter(String raw) {
        String q = raw.trim().toLowerCase(Locale.ROOT);
        visibleApps.clear();
        for (AppEntry e : allApps) {
            if (q.isEmpty() || e.labelLower.contains(q) || e.pkg.contains(q)) {
                visibleApps.add(e);
            }
        }
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void launchApp(AppEntry entry) {
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            intent.setComponent(new ComponentName(entry.pkg, entry.cls));
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(intent);
        } catch (Throwable ignored) {}
    }

    private void openQuickPanel() {
        AppEntry panel = findByKeyword("org.carnot.sysui");
        if (panel != null) launchApp(panel);
    }

    private void updateClockAndHud() {
        if (timeFmt == null) timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        if (dateFmt == null) dateFmt = new SimpleDateFormat("EEE, d MMM", Locale.getDefault());

        Date now = new Date();
        clockView.setText(timeFmt.format(now));

        int battPct = -1;
        try {
            BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
            if (bm != null) battPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        } catch (Throwable ignored) {}

        String battStr = (battPct >= 0) ? ("  |  " + battPct + "%") : "";
        String suffix = (findByKeyword("org.carnot.sysui") != null)
                ? "  |  Kestrel  [Panel]" : "  |  CarnotOS Kestrel";
        dateBattView.setText(dateFmt.format(now) + battStr + suffix);

        long totalKb = 0, availKb = 0, swapTotalKb = 0, swapFreeKb = 0;
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("MemTotal:")) totalKb = parseKb(line);
                else if (line.startsWith("MemAvailable:")) availKb = parseKb(line);
                else if (line.startsWith("SwapTotal:")) swapTotalKb = parseKb(line);
                else if (line.startsWith("SwapFree:")) swapFreeKb = parseKb(line);
            }
        } catch (Throwable ignored) {}

        String reclaimed = "0", coldOps = "0", psiSome = "0.00", memdRss = "?", frozen = "0";
        long sysuiDramKb = -1L, gmsDramKb = -1L;
        String fgBoosted = "--";
        for (String path : STATUS_PATHS) {
            try (BufferedReader br = new BufferedReader(new FileReader(path))) {
                String line;
                boolean any = false;
                while ((line = br.readLine()) != null) {
                    any = true;
                    if (line.startsWith("reclaimed_phys_mb=")) reclaimed = line.substring(18).trim();
                    else if (line.startsWith("stage1_cold_ops=")) coldOps = line.substring(16).trim();
                    else if (line.startsWith("psi_some_avg10=")) psiSome = line.substring(15).trim();
                    else if (line.startsWith("self_rss_kb=")) memdRss = line.substring(12).trim();
                    else if (line.startsWith("frozen_active=")) frozen = line.substring(14).trim();
                    else if (line.startsWith("sysui_dram_kb=")) sysuiDramKb = parseLongSafe(line.substring(14), -1L);
                    else if (line.startsWith("gms_dram_kb=")) gmsDramKb = parseLongSafe(line.substring(12), -1L);
                    else if (line.startsWith("fg_boosted_threads=")) {
                        String s = line.substring(19).trim();
                        if (!s.isEmpty()) fgBoosted = s;
                    }
                }
                if (any) break;
            } catch (Throwable ignored) {}
        }

        long totalMb = totalKb / 1024;
        long availMb = availKb / 1024;
        long swapUsedMb = Math.max(0L, (swapTotalKb - swapFreeKb) / 1024);

        if (!hudExpanded) {
            hudView.setText(String.format(Locale.US,
                    "RAM %d/%d MB free | ZRAM %dM | PSI %s%%",
                    availMb, totalMb, swapUsedMb, psiSome));
        } else {
            hudView.setText(String.format(Locale.US,
                    "RAM %d/%d MB free | ZRAM %dM | PSI %s%%\n" +
                    "memd %sK | Frz %s | Cool %s | Recl %sM\n" +
                    "DRAM SysUI %s | GMS %s | FG boost %s",
                    availMb, totalMb, swapUsedMb, psiSome,
                    memdRss, frozen, coldOps, reclaimed,
                    fmtKb(sysuiDramKb), fmtKb(gmsDramKb), fgBoosted));
        }
    }

    private static String fmtKb(long kb) {
        if (kb < 0) return "--";
        return (kb >= 1024) ? ((kb / 1024) + "M") : (kb + "K");
    }

    private static long parseLongSafe(String raw, long fallback) {
        int i = 0, len = raw.length();
        while (i < len && raw.charAt(i) <= ' ') i++;
        long v = 0;
        boolean any = false;
        while (i < len) {
            char c = raw.charAt(i++);
            if (c < '0' || c > '9') break;
            v = v * 10 + (c - '0');
            any = true;
        }
        return any ? v : fallback;
    }

    private static long parseKb(String line) {
        int i = line.indexOf(':');
        return (i < 0) ? 0L : parseLongSafe(line.substring(i + 1), 0L);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class AppListAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleApps.size(); }
        @Override public Object getItem(int pos) { return visibleApps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            TextView tv = (convertView instanceof TextView) ? (TextView) convertView : new TextView(CarnotLauncherActivity.this);
            if (convertView == null) {
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setPadding(dp(8), dp(13), dp(8), dp(13));
            }
            AppEntry e = visibleApps.get(pos);
            boolean pinned = pinnedPkgs.contains(e.pkg);
            tv.setText(pinned ? ("* " + e.label) : e.label);
            tv.setTextColor(pinned ? Color.rgb(120, 230, 175) : Color.rgb(235, 240, 244));
            return tv;
        }
    }
}
