package org.carnot.launcher;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * CarnotLauncherActivity (CarnotOS 0.1 "Kestrel"):
 * Zero-AndroidX, zero-Compose, zero-GPU-context bare-metal Android Home Shell.
 * Measured footprint: ~17 MB total PSS, ~1.5 MB Java Heap, 16 KB APK.
 */
public final class CarnotLauncherActivity extends Activity {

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
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView hudView;
    private AppListAdapter adapter;
    private boolean resumed = false;

    private final Runnable hudTicker = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            updateTelemetryHud();
            handler.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        int pad = dp(14);
        root.setPadding(pad, dp(36), pad, pad);

        TextView title = new TextView(this);
        title.setText("CARNOT OS 0.1 // KESTREL");
        title.setTextColor(Color.rgb(120, 230, 175));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        root.addView(title);

        hudView = new TextView(this);
        hudView.setTextColor(Color.rgb(190, 200, 205));
        hudView.setBackgroundColor(Color.rgb(18, 22, 24));
        hudView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hudView.setTypeface(Typeface.MONOSPACE);
        hudView.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams hudLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hudLp.topMargin = dp(8);
        hudLp.bottomMargin = dp(10);
        root.addView(hudView, hudLp);

        EditText filter = new EditText(this);
        filter.setHint("Filter apps...");
        filter.setHintTextColor(Color.rgb(110, 118, 124));
        filter.setTextColor(Color.WHITE);
        filter.setBackgroundColor(Color.rgb(24, 28, 32));
        filter.setPadding(dp(12), dp(10), dp(12), dp(10));
        filter.setSingleLine(true);
        filter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams filterLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        filterLp.bottomMargin = dp(10);
        root.addView(filter, filterLp);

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
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f);
        root.addView(listView, listLp);

        filter.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                applyFilter(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        setContentView(root);
        loadApps();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        updateTelemetryHud();
        handler.removeCallbacks(hudTicker);
        handler.postDelayed(hudTicker, 3000);
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(hudTicker);
        super.onPause();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        // Home launcher absorbs Back press
    }

    private void loadApps() {
        PackageManager pm = getPackageManager();
        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(query, 0);

        allApps.clear();
        String selfPkg = getPackageName();
        for (ResolveInfo ri : infos) {
            if (ri.activityInfo == null) continue;
            if (selfPkg.equals(ri.activityInfo.packageName)) continue;
            CharSequence cs = ri.loadLabel(pm);
            String label = (cs != null && cs.length() > 0) ? cs.toString() : ri.activityInfo.packageName;
            allApps.add(new AppEntry(label, ri.activityInfo.packageName, ri.activityInfo.name));
        }
        Collections.sort(allApps, Comparator.comparing(a -> a.labelLower));
        applyFilter("");
    }

    private void applyFilter(String raw) {
        String q = raw.trim().toLowerCase(Locale.ROOT);
        visibleApps.clear();
        for (AppEntry e : allApps) {
            if (q.isEmpty() || e.labelLower.contains(q) || e.pkg.contains(q)) {
                visibleApps.add(e);
            }
        }
        adapter.notifyDataSetChanged();
    }

    private void launchApp(AppEntry entry) {
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            intent.setComponent(new ComponentName(entry.pkg, entry.cls));
            intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(intent);
        } catch (Throwable ignored) {
        }
    }

    private void updateTelemetryHud() {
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

        String reclaimed = "0", coldOps = "0", psiSome = "0.00", memdRss = "?";
        try (BufferedReader br = new BufferedReader(new FileReader("/data/local/tmp/carnot_memd_status.txt"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("reclaimed_phys_mb=")) reclaimed = line.substring(18).trim();
                else if (line.startsWith("stage1_cold_ops=")) coldOps = line.substring(16).trim();
                else if (line.startsWith("psi_some_avg10=")) psiSome = line.substring(15).trim();
                else if (line.startsWith("self_rss_kb=")) memdRss = line.substring(12).trim();
            }
        } catch (Throwable ignored) {}

        long totalMb = totalKb / 1024;
        long availMb = availKb / 1024;
        long swapUsedMb = (swapTotalKb - swapFreeKb) / 1024;
        hudView.setText(String.format(Locale.US,
                "RAM Avail: %d / %d MB   ZRAM: %d MB   PSI: %s%%\n" +
                "carnot-memd: %s KB | Cool: %s | Reclaimed: %s MB",
                availMb, totalMb, swapUsedMb, psiSome, memdRss, coldOps, reclaimed));
    }

    private static long parseKb(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length >= 2) {
            try { return Long.parseLong(parts[1]); } catch (NumberFormatException ignored) {}
        }
        return 0;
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
                tv.setTextColor(Color.rgb(235, 240, 244));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setPadding(dp(8), dp(13), dp(8), dp(13));
            }
            tv.setText(visibleApps.get(pos).label);
            return tv;
        }
    }
}
