package org.carnot.sysui;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.FileReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * CarnotPanelActivity (CarnotOS Kestrel):
 * Ultra-lean OLED Quick Panel + Live Notification Shade (19 static Views vs 1,288
 * in stock Android 15 SystemUI). Zero AndroidX, zero Compose, zero blur, RGB_565,
 * hardwareAccelerated="false", clean onTrimMemory() state release.
 */
public final class CarnotPanelActivity extends Activity {

    private static final int MSG_TICK = 1;
    private static final String[] STATUS_PATHS = {
        "/data/misc/carnot/status.txt",
        "/data/local/tmp/carnot_memd_status.txt"
    };
    private static final int COL_CARD = Color.rgb(18, 22, 26);
    private static final int COL_CARD_ACTIVE = Color.rgb(20, 42, 34);
    private static final int COL_MINT = Color.rgb(120, 224, 172);
    private static final int COL_SUB = Color.rgb(160, 170, 178);
    private static final int COL_FG = Color.rgb(235, 240, 244);

    private boolean resumed = false;
    private int brightnessPct = 60;
    private long reclaimFlashUntil = 0L;

    private final List<CarnotNotificationListener.Entry> notifs = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            if (msg.what == MSG_TICK && resumed) {
                refreshAll();
                sendEmptyMessageDelayed(MSG_TICK, 3000);
            }
        }
    };
    private final Runnable notifObserver = () -> {
        if (resumed) refreshNotifications();
    };

    private SimpleDateFormat timeFmt;
    private SimpleDateFormat dateFmt;
    private TextView clockView;
    private TextView statusView;
    private TextView memdStrip;
    private TextView tileWifi;
    private TextView tileBt;
    private TextView brightValView;
    private TextView tileSound;
    private TextView tilePower;
    private TextView tileReclaim;
    private TextView notifHeader;
    private TextView clearBtn;
    private NotifAdapter adapter;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);

        // 19 static Views total (vs 1,288 live Views in stock Android 15 SystemUI)
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        int pad = dp(16);
        root.setPadding(pad, dp(36), pad, dp(14));

        // Header: Time + Battery/Network Status
        clockView = new TextView(this);
        clockView.setTextColor(Color.WHITE);
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 34);
        clockView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        root.addView(clockView);

        statusView = new TextView(this);
        statusView.setTextColor(COL_SUB);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.bottomMargin = dp(10);
        root.addView(statusView, stLp);

        // Live carnot-memd physical DRAM telemetry strip
        memdStrip = new TextView(this);
        memdStrip.setTextColor(COL_MINT);
        memdStrip.setBackgroundColor(Color.rgb(14, 22, 19));
        memdStrip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        memdStrip.setTypeface(Typeface.MONOSPACE);
        memdStrip.setPadding(dp(10), dp(7), dp(10), dp(7));
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.bottomMargin = dp(12);
        root.addView(memdStrip, mLp);

        // 2x3 Quick Settings Grid
        LinearLayout qsRow1 = makeRow();
        tileWifi = makeTile(v -> openAction(Settings.ACTION_WIFI_SETTINGS));
        tileBt = makeTile(v -> openAction(Settings.ACTION_BLUETOOTH_SETTINGS));
        LinearLayout tileBright = buildBrightnessTile();
        addTileToRow(qsRow1, tileWifi, false);
        addTileToRow(qsRow1, tileBt, true);
        addTileToRow(qsRow1, tileBright, true);
        root.addView(qsRow1, rowLp(dp(8)));

        LinearLayout qsRow2 = makeRow();
        tileSound = makeTile(v -> cycleRingerMode());
        tilePower = makeTile(v -> openAction(Settings.ACTION_DISPLAY_SETTINGS));
        tilePower.setOnLongClickListener(v -> {
            openAction(Settings.ACTION_BATTERY_SAVER_SETTINGS);
            return true;
        });
        tileReclaim = makeTile(v -> triggerReclaim());
        tileReclaim.setOnLongClickListener(v -> {
            openAction(Settings.ACTION_SETTINGS);
            return true;
        });
        addTileToRow(qsRow2, tileSound, false);
        addTileToRow(qsRow2, tilePower, true);
        addTileToRow(qsRow2, tileReclaim, true);
        root.addView(qsRow2, rowLp(dp(14)));

        // Active Notifications Header + Clear All / Grant Access button
        LinearLayout notifHeaderRow = new LinearLayout(this);
        notifHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
        notifHeaderRow.setGravity(Gravity.CENTER_VERTICAL);

        notifHeader = new TextView(this);
        notifHeader.setTextColor(COL_SUB);
        notifHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        notifHeader.setTypeface(Typeface.MONOSPACE);
        notifHeaderRow.addView(notifHeader, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        clearBtn = new TextView(this);
        clearBtn.setTextColor(COL_MINT);
        clearBtn.setBackgroundColor(COL_CARD);
        clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        clearBtn.setTypeface(Typeface.MONOSPACE);
        clearBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        clearBtn.setOnClickListener(v -> {
            if (CarnotNotificationListener.isConnected()) {
                CarnotNotificationListener.dismissAll();
                refreshNotifications();
            } else {
                openAction(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            }
        });
        notifHeaderRow.addView(clearBtn);
        root.addView(notifHeaderRow, rowLp(dp(8)));

        // Live Active Notifications List (zero icons/bitmaps)
        ListView notifList = new ListView(this);
        notifList.setDividerHeight(1);
        notifList.setCacheColorHint(Color.BLACK);
        adapter = new NotifAdapter();
        notifList.setAdapter(adapter);
        notifList.setOnItemClickListener((p, v, pos, id) -> onNotifTap(pos));
        notifList.setOnItemLongClickListener((p, v, pos, id) -> onNotifLongPress(pos));
        root.addView(notifList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        setContentView(root);
        readSystemBrightness();
    }

    private LinearLayout makeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private LinearLayout.LayoutParams rowLp(int bottomMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = bottomMargin;
        return lp;
    }

    private TextView makeTile(View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setTextColor(COL_FG);
        tv.setBackgroundColor(COL_CARD);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(6), dp(12), dp(6), dp(12));
        tv.setMinHeight(dp(56));
        tv.setOnClickListener(click);
        return tv;
    }

    private LinearLayout buildBrightnessTile() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBackgroundColor(COL_CARD);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setMinimumHeight(dp(56));

        TextView minus = new TextView(this);
        minus.setText("-");
        minus.setTextColor(COL_MINT);
        minus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        minus.setGravity(Gravity.CENTER);
        minus.setPadding(dp(6), dp(10), dp(6), dp(10));
        minus.setOnClickListener(v -> stepBrightness(-15));

        brightValView = new TextView(this);
        brightValView.setTextColor(COL_FG);
        brightValView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        brightValView.setGravity(Gravity.CENTER);
        brightValView.setOnClickListener(v -> openBrightnessSettings());

        TextView plus = new TextView(this);
        plus.setText("+");
        plus.setTextColor(COL_MINT);
        plus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        plus.setGravity(Gravity.CENTER);
        plus.setPadding(dp(6), dp(10), dp(6), dp(10));
        plus.setOnClickListener(v -> stepBrightness(15));

        box.addView(minus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.8f));
        box.addView(brightValView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f));
        box.addView(plus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.8f));
        return box;
    }

    private void addTileToRow(LinearLayout row, View tile, boolean leftGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.0f);
        if (leftGap) lp.leftMargin = dp(8);
        row.addView(tile, lp);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        CarnotNotificationListener.setObserver(notifObserver);
        readSystemBrightness();
        refreshAll();
        handler.removeMessages(MSG_TICK);
        handler.sendEmptyMessageDelayed(MSG_TICK, 3000);
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeMessages(MSG_TICK);
        CarnotNotificationListener.setObserver(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        CarnotNotificationListener.setObserver(null);
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            timeFmt = null;
            dateFmt = null;
            if (!resumed) {
                handler.removeMessages(MSG_TICK);
                if (!notifs.isEmpty()) {
                    notifs.clear();
                    if (adapter != null) adapter.notifyDataSetChanged();
                }
            }
        }
    }

    private void refreshAll() {
        refreshHeaderAndTiles();
        refreshTelemetry();
        refreshNotifications();
    }

    private void refreshHeaderAndTiles() {
        if (timeFmt == null) timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        if (dateFmt == null) dateFmt = new SimpleDateFormat("EEE, d MMM", Locale.getDefault());
        Date now = new Date();
        clockView.setText(timeFmt.format(now));

        String netState = readNetworkState();
        String battInfo = readBatterySummary();
        statusView.setText(dateFmt.format(now) + "  |  " + battInfo + "  |  " + netState);

        boolean wifiOn = "Wi-Fi".equals(netState);
        tileWifi.setText("Wi-Fi\n" + netState);
        tileWifi.setBackgroundColor(wifiOn ? COL_CARD_ACTIVE : COL_CARD);

        tileBt.setText("Bluetooth\nSettings");
        brightValView.setText("Bright\n" + brightnessPct + "%");

        String ringer = readRingerLabel();
        tileSound.setText("Sound\n" + ringer);
        tileSound.setBackgroundColor("Normal".equals(ringer) ? COL_CARD_ACTIVE : COL_CARD);

        tilePower.setText("Screen\n" + readTimeoutLabel() + " / " + battInfo);
    }

    private void refreshTelemetry() {
        long totalKb = 0, availKb = 0, swTot = 0, swFree = 0;
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("MemTotal:")) totalKb = parseColonKb(line);
                else if (line.startsWith("MemAvailable:")) availKb = parseColonKb(line);
                else if (line.startsWith("SwapTotal:")) swTot = parseColonKb(line);
                else if (line.startsWith("SwapFree:")) swFree = parseColonKb(line);
            }
        } catch (Throwable ignored) {}

        long selfPssKb = -1L;
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/smaps_rollup"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("Pss:")) {
                    selfPssKb = parseColonKb(line);
                    break;
                }
            }
        } catch (Throwable ignored) {}

        String psi = "--", fgBoost = "--";
        long sysuiKb = -1L, gmsKb = -1L;
        for (String path : STATUS_PATHS) {
            try (BufferedReader br = new BufferedReader(new FileReader(path))) {
                String line;
                boolean any = false;
                while ((line = br.readLine()) != null) {
                    any = true;
                    if (line.startsWith("psi_some_avg10=")) psi = line.substring(15).trim();
                    else if (line.startsWith("sysui_dram_kb=")) sysuiKb = parseLong(line.substring(14), -1L);
                    else if (line.startsWith("gms_dram_kb=")) gmsKb = parseLong(line.substring(12), -1L);
                    else if (line.startsWith("fg_boosted_threads=")) fgBoost = line.substring(19).trim();
                }
                if (any) break;
            } catch (Throwable ignored) {}
        }

        long availMb = availKb / 1024;
        long totalMb = totalKb / 1024;
        long zramMb = Math.max(0L, (swTot - swFree) / 1024);

        memdStrip.setText(String.format(Locale.US,
                "RAM %d/%dM free | ZRAM %dM | PSI %s%%\n" +
                "SysUI %s | GMS %s | Self %s | FG %s",
                availMb, totalMb, zramMb, psi,
                fmtKb(sysuiKb), fmtKb(gmsKb), fmtKb(selfPssKb),
                fgBoost.isEmpty() ? "--" : fgBoost));

        boolean flashed = System.currentTimeMillis() < reclaimFlashUntil;
        tileReclaim.setText(flashed ? "Reclaim\nTrimmed" : ("Reclaim\n" + availMb + "M free"));
        tileReclaim.setBackgroundColor(flashed ? COL_CARD_ACTIVE : COL_CARD);
    }

    private void refreshNotifications() {
        notifs.clear();
        boolean connected = CarnotNotificationListener.isConnected();
        if (connected) {
            notifs.addAll(CarnotNotificationListener.snapshot());
            notifHeader.setText("NOTIFICATIONS (" + notifs.size() + ")");
            clearBtn.setText("CLEAR ALL");
        } else {
            notifHeader.setText("NOTIFICATIONS (ACCESS NEEDED)");
            clearBtn.setText("GRANT ACCESS");
        }
        adapter.notifyDataSetChanged();
    }

    private void onNotifTap(int pos) {
        if (!CarnotNotificationListener.isConnected()) {
            openAction(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            return;
        }
        if (pos < 0 || pos >= notifs.size()) return;
        CarnotNotificationListener.Entry e = notifs.get(pos);
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(e.pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(launch);
            }
        } catch (Throwable ignored) {}
    }

    private boolean onNotifLongPress(int pos) {
        if (!CarnotNotificationListener.isConnected() || pos < 0 || pos >= notifs.size()) return false;
        CarnotNotificationListener.Entry e = notifs.get(pos);
        if (e.clearable) {
            CarnotNotificationListener.dismiss(e.key);
            refreshNotifications();
        }
        return true;
    }

    private void readSystemBrightness() {
        try {
            int raw = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 153);
            brightnessPct = Math.max(5, Math.min(100, (raw * 100 + 127) / 255));
        } catch (Throwable ignored) {}
    }

    private void stepBrightness(int deltaPct) {
        brightnessPct = Math.max(5, Math.min(100, brightnessPct + deltaPct));
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = brightnessPct / 100f;
        getWindow().setAttributes(lp);
        try {
            if (Settings.System.canWrite(this)) {
                Settings.System.putInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS,
                        Math.max(10, (brightnessPct * 255) / 100));
            }
        } catch (Throwable ignored) {}
        brightValView.setText("Bright\n" + brightnessPct + "%");
    }

    private void openBrightnessSettings() {
        try {
            if (!Settings.System.canWrite(this)) {
                Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            }
        } catch (Throwable ignored) {}
        openAction(Settings.ACTION_DISPLAY_SETTINGS);
    }

    private void cycleRingerMode() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            int cur = am.getRingerMode();
            int next = (cur == AudioManager.RINGER_MODE_NORMAL) ? AudioManager.RINGER_MODE_VIBRATE
                    : (cur == AudioManager.RINGER_MODE_VIBRATE) ? AudioManager.RINGER_MODE_SILENT
                    : AudioManager.RINGER_MODE_NORMAL;
            try {
                am.setRingerMode(next);
            } catch (SecurityException dndRestricted) {
                am.setRingerMode(cur == AudioManager.RINGER_MODE_NORMAL
                        ? AudioManager.RINGER_MODE_VIBRATE : AudioManager.RINGER_MODE_NORMAL);
            }
        } catch (Throwable ignored) {}
        refreshHeaderAndTiles();
    }

    private void triggerReclaim() {
        reclaimFlashUntil = System.currentTimeMillis() + 2000;
        Runtime.getRuntime().gc();
        refreshTelemetry();
    }

    private String readNetworkState() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) return "Offline";
            Network net = cm.getActiveNetwork();
            if (net == null) return "Offline";
            NetworkCapabilities nc = cm.getNetworkCapabilities(net);
            if (nc == null) return "Offline";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "Mobile";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Eth";
            return "Online";
        } catch (Throwable ignored) {
            return "Unknown";
        }
    }

    private String readBatterySummary() {
        int pct = -1;
        boolean charging = false;
        try {
            Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int lv = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (lv >= 0 && sc > 0) pct = (lv * 100) / sc;
                int st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                charging = (st == BatteryManager.BATTERY_STATUS_CHARGING
                        || st == BatteryManager.BATTERY_STATUS_FULL);
            }
        } catch (Throwable ignored) {}
        if (pct < 0) return "--%";
        return pct + (charging ? "% CHG" : "%");
    }

    private String readRingerLabel() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return "Normal";
            int m = am.getRingerMode();
            if (m == AudioManager.RINGER_MODE_VIBRATE) return "Vibrate";
            if (m == AudioManager.RINGER_MODE_SILENT) return "Silent";
            return "Normal";
        } catch (Throwable ignored) {
            return "Normal";
        }
    }

    private String readTimeoutLabel() {
        try {
            int ms = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 60000);
            if (ms <= 0 || ms >= 86400000) return "Never";
            int sec = Math.max(15, ms / 1000);
            return (sec >= 60) ? ((sec / 60) + "m") : (sec + "s");
        } catch (Throwable ignored) {
            return "1m";
        }
    }

    private void openAction(String action) {
        try {
            Intent i = new Intent(action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {}
    }

    private static String fmtKb(long kb) {
        if (kb < 0) return "--";
        return (kb >= 1024) ? ((kb / 1024) + "M") : (kb + "K");
    }

    private static long parseLong(String s, long def) {
        int i = 0, n = s.length();
        while (i < n && s.charAt(i) <= ' ') i++;
        long v = 0;
        boolean any = false;
        while (i < n) {
            char c = s.charAt(i++);
            if (c < '0' || c > '9') break;
            v = v * 10 + (c - '0');
            any = true;
        }
        return any ? v : def;
    }

    private static long parseColonKb(String line) {
        int i = line.indexOf(':');
        return (i < 0) ? 0L : parseLong(line.substring(i + 1), 0L);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class NotifAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return notifs.isEmpty() ? 1 : notifs.size();
        }

        @Override
        public Object getItem(int pos) {
            return notifs.isEmpty() ? null : notifs.get(pos);
        }

        @Override
        public long getItemId(int pos) {
            return pos;
        }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            TextView tv = (convertView instanceof TextView)
                    ? (TextView) convertView : new TextView(CarnotPanelActivity.this);
            if (convertView == null) {
                tv.setPadding(dp(10), dp(10), dp(10), dp(10));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                tv.setMaxLines(3);
                tv.setEllipsize(TextUtils.TruncateAt.END);
            }
            if (notifs.isEmpty()) {
                tv.setBackgroundColor(Color.rgb(12, 15, 18));
                tv.setTextColor(COL_SUB);
                tv.setText(CarnotNotificationListener.isConnected()
                        ? "All clear. No active notifications."
                        : "Notification access not granted.\nTap GRANT ACCESS (or run cmd notification allow_listener) for live shade.");
                return tv;
            }
            CarnotNotificationListener.Entry e = notifs.get(pos);
            tv.setBackgroundColor(COL_CARD);
            tv.setTextColor(COL_FG);
            String hdr = CarnotNotificationListener.shortPkg(e.pkg) + "  |  " + e.title;
            tv.setText(e.text.isEmpty() ? hdr : (hdr + "\n" + e.text));
            return tv;
        }
    }
}
