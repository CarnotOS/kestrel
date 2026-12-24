package org.carnot.settings;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * CarnotSettingsActivity (CarnotOS Kestrel v1.2):
 * Hyper-lean visual Settings hub replacing ~85 MB stock Material 3 Settings.
 * Single-activity sub-page architecture, full 8-theme A1..B4 support, RGB_565,
 * interactive Canvas sliders, zero AndroidX/Compose/GPU blur.
 */
public final class CarnotSettingsActivity extends Activity
        implements View.OnClickListener, View.OnTouchListener, View.OnApplyWindowInsetsListener,
        TextWatcher, AdapterView.OnItemClickListener {

    private static final String STYLE_KEY = "carnot_visual_style";
    private static final String DEFAULT_STYLE = "warm:color:waves";
    private static final String ACTION_THEME_CHANGED = "org.carnot.ACTION_THEME_CHANGED";

    private static final String[] THEME_NAMES = {
        "Obsidian Coral", "Warm Paper", "Carbon Monolith", "E-Ink Paper",
        "Midnight Silk", "Cloud Mint", "Graphite Studio", "Chalk Studio"
    };
    private static final String[] ART_MODES = { "waves", "contour", "horizon", "dots", "clean" };
    private static final String[] ART_LABELS = {
        "\u2728 Waves", "\u3030\uFE0F Isotherm", "\uD83C\uDF05 Horizon", "\u28FF Dots", "\u25FB\uFE0F Clean"
    };
    private static final String[] STATUS_PATHS = {
        "/data/misc/carnot/status.txt", "/data/local/tmp/carnot_memd_status.txt"
    };

    // Flat 8x16 theme palette (stride 16)
    private static final int[] PAL = {
        0xFF06070A, 0xFF101418, 0xFF181C20, 0xFF282C30, 0xFF282C30, 0xFF383C40, 0xFFF7F7F7, 0xFFA5A6A5,
        0xFFFF5918, 0xFFFFFFFF, 0xFF31D77B, 0xFF301810, 0xFF102818, 0xFF42B6FF, 0xFFFFBE31, 0xFFFF4942,
        0xFFF7F3EC, 0xFFEFEBE7, 0xFFFFFFFF, 0xFFE7E3DE, 0xFFD6D3CE, 0xFFFFFFFF, 0xFF181818, 0xFF525552,
        0xFFD94612, 0xFFFFFFFF, 0xFF0F8A47, 0xFFF7E3D6, 0xFFDEF3E7, 0xFF0869AD, 0xFF945500, 0xFFC62821,
        0xFF000000, 0xFF141416, 0xFF202024, 0xFF2E2E34, 0xFF2E2E34, 0xFF404048, 0xFFF5F5F5, 0xFFA1A1AA,
        0xFFF5F5F5, 0xFF0A0A0C, 0xFFFF5918, 0xFF26262A, 0xFF26262A, 0xFFD4D4D8, 0xFFA1A1AA, 0xFFF5F5F5,
        0xFFF4F1EA, 0xFFE8E4DC, 0xFFFFFEFA, 0xFFDBD6CC, 0xFFCFC9BD, 0xFFFFFFFF, 0xFF181818, 0xFF57534E,
        0xFF181818, 0xFFF4F1EA, 0xFF181818, 0xFFE2DDD3, 0xFFE2DDD3, 0xFF3F3F46, 0xFF57534E, 0xFF181818,
        0xFF0B1020, 0xFF141E34, 0xFF202E4C, 0xFF2C3E64, 0xFF2A3B5E, 0xFF3B507A, 0xFFF0F6FF, 0xFF94A3B8,
        0xFF2DD4BF, 0xFF06201D, 0xFF34D399, 0xFF102E34, 0xFF102E2A, 0xFF38BDF8, 0xFFFBBF24, 0xFFFB7185,
        0xFFF3F7F6, 0xFFE5EFEC, 0xFFFFFFFF, 0xFFD7E6E2, 0xFFC7DBD5, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
        0xFF0D9488, 0xFFFFFFFF, 0xFF059669, 0xFFCCFBF1, 0xFFD1FAE5, 0xFF0284C7, 0xFFB45309, 0xFFE11D48,
        0xFF121316, 0xFF1C1E23, 0xFF282B33, 0xFF363A44, 0xFF343842, 0xFF474C59, 0xFFF1F5F9, 0xFF94A3B8,
        0xFFE2E6EE, 0xFF121316, 0xFFCBD5E1, 0xFF2E323C, 0xFF2E323C, 0xFFCBD5E1, 0xFF94A3B8, 0xFFE2E6EE,
        0xFFF2F4F7, 0xFFE8ECF2, 0xFFFFFFFF, 0xFFDBE1EA, 0xFFCBD5E1, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
        0xFF0F172A, 0xFFFFFFFF, 0xFF334155, 0xFFDFE5EE, 0xFFDFE5EE, 0xFF334155, 0xFF475569, 0xFF0F172A
    };

    private static final int C_BG = 0, C_S1 = 1, C_S2 = 2, C_PRS = 3, C_LINE = 4, C_SPEC = 5;
    private static final int C_INK = 6, C_SEC = 7, C_ACC = 8, C_ACC_INK = 9, C_OK = 10;
    private static final int C_ACC_T = 11, C_OK_T = 12, C_SKY = 13, C_AMB = 14, C_ROSE = 15;

    // Pages
    private static final int PAGE_HUB = 0, PAGE_STYLE = 1, PAGE_NET = 2, PAGE_BT = 3;
    private static final int PAGE_SOUND = 4, PAGE_DISPLAY = 5, PAGE_BATT = 6, PAGE_APPS = 7, PAGE_ABOUT = 8;

    // Action tags
    private static final int ACT_BACK = 100, ACT_ADVANCED = 101;
    private static final int ACT_DARK = 110, ACT_LIGHT = 111, ACT_COLOR = 112, ACT_MONO = 113;
    private static final int ACT_WARM = 114, ACT_COOL = 115, ACT_ART_BASE = 120;
    private static final int ACT_WIFI = 130, ACT_MOBILE = 131, ACT_AIRPLANE = 132, ACT_BT_SYS = 133;
    private static final int ACT_RINGER_BASE = 140, ACT_SOUND_SYS = 145;
    private static final int ACT_TIMEOUT_BASE = 150, ACT_ROTATE = 156, ACT_WRITE_PERM = 157;
    private static final int ACT_BOOST = 160, ACT_MEMD_TOGGLE = 161;

    private static final int[] TIMEOUT_MS = { 30000, 60000, 120000, 300000, Integer.MAX_VALUE };
    private static final String[] TIMEOUT_LABELS = { "30s", "1m", "2m", "5m", "Never" };

    private static final class AppRow {
        final String label, labelLower, pkg, version;
        AppRow(String label, String pkg, String version) {
            this.label = label;
            this.labelLower = label.toLowerCase(Locale.ROOT);
            this.pkg = pkg;
            this.version = version;
        }
    }

    private boolean dark, isCool, isMono;
    private int themeIdx, palOff, artIdx;
    private int cSkyT, cAmbT, cRoseT;
    private Paint monoLayerPaint;
    private String appliedSig = "";

    private int currentPage = PAGE_HUB;
    private boolean resumed = false;
    private boolean memdExpanded = false;
    private boolean themeRxRegistered = false;
    private int cachedAppCount = -1;
    private final List<AppRow> allApps = new ArrayList<>();
    private final List<AppRow> visApps = new ArrayList<>();

    private TextView backBtn, topTitle, topBadge, boostBtn, memdDetailTv;
    private ScrollView scrollView;
    private LinearLayout scrollBody, appsPane;
    private EditText appSearch;
    private AppAdapter appAdapter;
    private AlertDialog activeDialog;

    private final BroadcastReceiver themeRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (!isFinishing() && !isDestroyed() && !currentStyleSig().equals(appliedSig)) recreate();
        }
    };

    private int col(int slot) { return PAL[palOff + slot]; }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);
        initPalette();
        if (savedInstanceState != null) {
            currentPage = savedInstanceState.getInt("page", PAGE_HUB);
            memdExpanded = savedInstanceState.getBoolean("memd", false);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(col(C_BG));
        root.setPadding(dp(16), dp(36), dp(16), dp(16));
        root.setOnApplyWindowInsetsListener(this);

        // Unified Top Bar
        LinearLayout topBar = makeRow();
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        backBtn = new TextView(this);
        backBtn.setText("\u2190");
        backBtn.setTextColor(col(C_INK));
        backBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        backBtn.setGravity(Gravity.CENTER);
        backBtn.setBackground(makeBg(col(C_S1), col(C_PRS), col(C_LINE), 19));
        backBtn.setTag(ACT_BACK);
        backBtn.setOnTouchListener(this);
        backBtn.setOnClickListener(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(38), dp(38));
        blp.rightMargin = dp(10);
        topBar.addView(backBtn, blp);

        topTitle = new TextView(this);
        topTitle.setTextColor(col(C_INK));
        topTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        topTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        topTitle.setSingleLine(true);
        topTitle.setEllipsize(TextUtils.TruncateAt.END);
        topBar.addView(topTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        topBadge = new TextView(this);
        topBadge.setTextColor(col(C_SEC));
        topBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        topBadge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        topBadge.setBackground(makeCard(col(C_S1), col(C_LINE), 14));
        topBadge.setPadding(dp(10), dp(5), dp(10), dp(5));
        topBar.addView(topBadge);
        root.addView(topBar, lpMatchWrap(dp(12)));

        // Main Scroll Container (Hub + sub-pages)
        scrollView = new ScrollView(this);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollBody = new LinearLayout(this);
        scrollBody.setOrientation(LinearLayout.VERTICAL);
        scrollView.addView(scrollBody, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Dedicated Apps List Container (shown only on PAGE_APPS)
        appsPane = new LinearLayout(this);
        appsPane.setOrientation(LinearLayout.VERTICAL);
        appsPane.setVisibility(View.GONE);

        appSearch = new EditText(this);
        appSearch.setHint("\uD83D\uDD0D Search apps...");
        appSearch.setHintTextColor(col(C_SEC));
        appSearch.setTextColor(col(C_INK));
        appSearch.setBackground(makeCard(col(C_S1), col(C_LINE), 22));
        appSearch.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        appSearch.setSingleLine(true);
        appSearch.setPadding(dp(14), dp(10), dp(14), dp(10));
        appSearch.addTextChangedListener(this);
        appsPane.addView(appSearch, lpMatchWrap(dp(10)));

        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setDividerHeight(0);
        lv.setCacheColorHint(col(C_BG));
        appAdapter = new AppAdapter();
        lv.setAdapter(appAdapter);
        lv.setOnItemClickListener(this);
        appsPane.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(appsPane, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        applySystemBars();

        IntentFilter tf = new IntentFilter(ACTION_THEME_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(themeRx, tf, Context.RECEIVER_EXPORTED);
        else registerReceiver(themeRx, tf);
        themeRxRegistered = true;

        showPage(currentPage);
    }

    private String readStyleRaw() {
        String raw = null;
        try { raw = Settings.System.getString(getContentResolver(), STYLE_KEY); } catch (Throwable ignored) {}
        if (raw == null || raw.trim().isEmpty()) {
            raw = getSharedPreferences("carnot_style", MODE_PRIVATE).getString(STYLE_KEY, DEFAULT_STYLE);
        }
        return (raw == null || raw.trim().isEmpty()) ? DEFAULT_STYLE : raw.trim();
    }

    private String currentStyleSig() {
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return ((night != Configuration.UI_MODE_NIGHT_NO) ? "d:" : "l:") + readStyleRaw();
    }

    private void initPalette() {
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        dark = (night != Configuration.UI_MODE_NIGHT_NO);
        String raw = readStyleRaw();
        appliedSig = (dark ? "d:" : "l:") + raw;
        String[] parts = raw.split(":");
        isCool = parts.length > 0 && "cool".equalsIgnoreCase(parts[0].trim());
        isMono = parts.length > 1 && "mono".equalsIgnoreCase(parts[1].trim());
        String art = parts.length > 2 ? parts[2].trim().toLowerCase(Locale.ROOT) : "waves";
        artIdx = 0;
        for (int i = 0; i < ART_MODES.length; i++) {
            if (ART_MODES[i].equals(art)) { artIdx = i; break; }
        }
        themeIdx = (isCool ? 4 : 0) + (isMono ? 2 : 0) + (dark ? 0 : 1);
        palOff = themeIdx * 16;
        if (isMono) {
            cSkyT = cAmbT = cRoseT = col(C_S1);
            ColorMatrix cm = new ColorMatrix();
            cm.setSaturation(0f);
            monoLayerPaint = new Paint();
            monoLayerPaint.setColorFilter(new ColorMatrixColorFilter(cm));
        } else if (dark) {
            cSkyT = isCool ? 0xFF10263C : 0xFF102030;
            cAmbT = isCool ? 0xFF2B2416 : 0xFF282010;
            cRoseT = isCool ? 0xFF321828 : 0xFF301418;
        } else {
            cSkyT = isCool ? 0xFFE0F2FE : 0xFFDCEEF7;
            cAmbT = isCool ? 0xFFFEF3C7 : 0xFFF7ECD6;
            cRoseT = isCool ? 0xFFFFE4E6 : 0xFFF7DFDE;
        }
    }

    @SuppressWarnings("deprecation")
    private void applySystemBars() {
        try {
            getWindow().getDecorView();
            getWindow().setStatusBarColor(col(C_BG));
            getWindow().setNavigationBarColor(col(C_BG));
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController ic = getWindow().getInsetsController();
                if (ic != null) {
                    int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    ic.setSystemBarsAppearance(dark ? 0 : flags, flags);
                }
            }
        } catch (Throwable ignored) {}
    }

    @Override
    @SuppressWarnings("deprecation")
    public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
        int padH = dp(16), top, bottom;
        if (Build.VERSION.SDK_INT >= 30) {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            top = Math.max(dp(12), bars.top + dp(10));
            bottom = Math.max(dp(12), bars.bottom + dp(10));
        } else {
            top = Math.max(dp(12), insets.getSystemWindowInsetTop() + dp(10));
            bottom = Math.max(dp(12), insets.getSystemWindowInsetBottom() + dp(10));
        }
        v.setPadding(padH, top, padH, bottom);
        return insets;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("page", currentPage);
        out.putBoolean("memd", memdExpanded);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!currentStyleSig().equals(appliedSig)) { recreate(); return; }
        resumed = true;
        showPage(currentPage);
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        releaseHiddenMemory();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        releaseHiddenMemory();
        if (themeRxRegistered) {
            themeRxRegistered = false;
            try { unregisterReceiver(themeRx); } catch (Throwable ignored) {}
        }
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN && !resumed) {
            releaseHiddenMemory();
        }
    }

    private void releaseHiddenMemory() {
        dismissDialog();
        clearAppCache();
        if (scrollBody != null) {
            for (int i = 0; i < scrollBody.getChildCount(); i++) {
                View child = scrollBody.getChildAt(i);
                if (child instanceof CanvasSliderView) {
                    ((CanvasSliderView) child).releaseCanvas();
                }
            }
            scrollBody.removeAllViews();
        }
        boostBtn = null;
        memdDetailTv = null;
    }

    private void clearAppCache() {
        if (!allApps.isEmpty() || !visApps.isEmpty()) {
            allApps.clear();
            visApps.clear();
            if (appAdapter != null) appAdapter.notifyDataSetChanged();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (currentPage != PAGE_HUB) {
            showPage(PAGE_HUB);
            return;
        }
        super.onBackPressed();
    }

    // --- Page Router ---

    private void showPage(int page) {
        currentPage = page;
        backBtn.setVisibility(page == PAGE_HUB ? View.GONE : View.VISIBLE);
        topBadge.setVisibility(page == PAGE_HUB ? View.VISIBLE : View.GONE);
        topBadge.setText(THEME_NAMES[themeIdx]);

        if (page == PAGE_APPS) {
            topTitle.setText("\uD83D\uDCF1 Apps");
            scrollView.setVisibility(View.GONE);
            appsPane.setVisibility(View.VISIBLE);
            loadInstalledApps();
            return;
        }
        appsPane.setVisibility(View.GONE);
        clearAppCache();
        scrollView.setVisibility(View.VISIBLE);
        scrollBody.removeAllViews();
        scrollView.scrollTo(0, 0);

        switch (page) {
            case PAGE_HUB: buildHub(); break;
            case PAGE_STYLE: topTitle.setText("\uD83C\uDFA8 Look & Style"); buildStylePage(); break;
            case PAGE_NET: topTitle.setText("\uD83D\uDCF6 Network & Wi-Fi"); buildNetPage(); break;
            case PAGE_BT: topTitle.setText("\uD83D\uDD35 Bluetooth & Devices"); buildBtPage(); break;
            case PAGE_SOUND: topTitle.setText("\uD83D\uDD0A Sound & Vibration"); buildSoundPage(); break;
            case PAGE_DISPLAY: topTitle.setText("\u2600\uFE0F Display"); buildDisplayPage(); break;
            case PAGE_BATT: topTitle.setText("\uD83D\uDD0B Battery & Storage"); buildBatteryPage(); break;
            case PAGE_ABOUT: topTitle.setText("\u2139\uFE0F About CarnotOS"); buildAboutPage(); break;
        }
    }

    private void buildHub() {
        topTitle.setText("Settings");
        String artShort = ART_LABELS[artIdx];
        int sp = artShort.indexOf(' ');
        if (sp >= 0) artShort = artShort.substring(sp + 1);

        addHubRow(PAGE_STYLE, "\uD83C\uDFA8", "Look & Style",
                THEME_NAMES[themeIdx] + " \u00B7 " + artShort, col(C_ACC_T), col(C_ACC));
        addHubRow(PAGE_NET, "\uD83D\uDCF6", "Network & Wi-Fi",
                readNetworkState() + (isAirplaneOn() ? " \u00B7 Airplane On" : ""), cSkyT, col(C_SKY));
        addHubRow(PAGE_BT, "\uD83D\uDD35", "Bluetooth & Devices",
                isBluetoothOn() ? "Bluetooth On" : "Bluetooth Off", cSkyT, col(C_SKY));
        addHubRow(PAGE_SOUND, "\uD83D\uDD0A", "Sound & Vibration",
                readRingerSummary(), cAmbT, col(C_AMB));
        addHubRow(PAGE_DISPLAY, "\u2600\uFE0F", "Display",
                "Brightness " + readBrightnessPct() + "% \u00B7 Sleep " + readTimeoutLabel(),
                col(C_ACC_T), col(C_ACC));
        addHubRow(PAGE_BATT, "\uD83D\uDD0B", "Battery & Storage",
                readBatteryPct() + "% \u00B7 " + readFreeRamPct() + "% RAM free", col(C_OK_T), col(C_OK));
        addHubRow(PAGE_APPS, "\uD83D\uDCF1", "Apps",
                cachedAppCount > 0 ? (cachedAppCount + " apps installed") : "Manage installed apps",
                cSkyT, col(C_SKY));
        addHubRow(PAGE_ABOUT, "\u2139\uFE0F", "About CarnotOS",
                "CarnotOS Kestrel \u00B7 Android " + Build.VERSION.RELEASE, col(C_S1), col(C_LINE));

        View rule = new View(this);
        rule.setBackgroundColor(col(C_LINE));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        rlp.topMargin = dp(4);
        rlp.bottomMargin = dp(10);
        scrollBody.addView(rule, rlp);

        addHubRow(ACT_ADVANCED, "\uD83D\uDD27", "Advanced System",
                "SIM, VPN, Developer & Treble", col(C_S1), col(C_LINE));
    }

    private void buildStylePage() {
        // Preview Header Card
        LinearLayout prev = makeCardBox(col(C_S1), col(C_LINE), 16, dp(14));
        TextView tName = new TextView(this);
        tName.setText(THEME_NAMES[themeIdx]);
        tName.setTextColor(col(C_INK));
        tName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        tName.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        prev.addView(tName);

        TextView tSub = new TextView(this);
        tSub.setText((dark ? "Dark" : "Light") + " \u00B7 " + (isCool ? "Cool" : "Warm")
                + " \u00B7 " + (isMono ? "Monochrome" : "Color") + " \u00B7 " + ART_LABELS[artIdx]);
        tSub.setTextColor(col(C_SEC));
        tSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        prev.addView(tSub);
        scrollBody.addView(prev, lpMatchWrap(dp(14)));

        addSectionLabel("APPEARANCE");
        LinearLayout rMode = makeRow();
        addWeighted(rMode, makeChoicePill(ACT_DARK, "\uD83C\uDF19 Dark", dark), false, dp(8));
        addWeighted(rMode, makeChoicePill(ACT_LIGHT, "\u2600\uFE0F Light", !dark), true, dp(8));
        scrollBody.addView(rMode, lpMatchWrap(dp(12)));

        addSectionLabel("COLOR MODE");
        LinearLayout rCol = makeRow();
        addWeighted(rCol, makeChoicePill(ACT_COLOR, "\uD83C\uDFA8 Color", !isMono), false, dp(8));
        addWeighted(rCol, makeChoicePill(ACT_MONO, "\u25D0 Mono", isMono), true, dp(8));
        scrollBody.addView(rCol, lpMatchWrap(dp(12)));

        addSectionLabel("TEMPERATURE");
        LinearLayout rTone = makeRow();
        addWeighted(rTone, makeChoicePill(ACT_WARM, "\uD83D\uDD25 Warm", !isCool), false, dp(8));
        addWeighted(rTone, makeChoicePill(ACT_COOL, "\u2744\uFE0F Cool", isCool), true, dp(8));
        scrollBody.addView(rTone, lpMatchWrap(dp(14)));

        addSectionLabel("64K PROCEDURAL BACKDROP (0 FPS)");
        LinearLayout aRow1 = makeRow();
        addWeighted(aRow1, makeChoicePill(ACT_ART_BASE, ART_LABELS[0], artIdx == 0), false, dp(8));
        addWeighted(aRow1, makeChoicePill(ACT_ART_BASE + 1, ART_LABELS[1], artIdx == 1), true, dp(8));
        addWeighted(aRow1, makeChoicePill(ACT_ART_BASE + 2, ART_LABELS[2], artIdx == 2), true, dp(8));
        scrollBody.addView(aRow1, lpMatchWrap(dp(8)));

        LinearLayout aRow2 = makeRow();
        addWeighted(aRow2, makeChoicePill(ACT_ART_BASE + 3, ART_LABELS[3], artIdx == 3), false, dp(8));
        addWeighted(aRow2, makeChoicePill(ACT_ART_BASE + 4, ART_LABELS[4], artIdx == 4), true, dp(8));
        scrollBody.addView(aRow2, lpMatchWrap(dp(8)));
    }

    private void buildNetPage() {
        String net = readNetworkState();
        addStatusCard("\uD83D\uDCF6 Active Connection", net, "Wi-Fi".equals(net) ? col(C_OK) : col(C_SEC));
        addStatusCard("\u2708\uFE0F Airplane Mode", isAirplaneOn() ? "On" : "Off",
                isAirplaneOn() ? col(C_AMB) : col(C_SEC));
        addHubRow(ACT_WIFI, "\uD83D\uDCF6", "Wi-Fi Networks", "Choose & connect Wi-Fi", cSkyT, col(C_SKY));
        addHubRow(ACT_MOBILE, "\uD83D\uDCE1", "Mobile Network & Data", "SIM, roaming & APN", col(C_OK_T), col(C_OK));
        addHubRow(ACT_AIRPLANE, "\u2708\uFE0F", "Airplane Mode", "Toggle wireless radios", cAmbT, col(C_AMB));
    }

    private void buildBtPage() {
        boolean on = isBluetoothOn();
        addStatusCard("\uD83D\uDD35 Bluetooth Status", on ? "Enabled" : "Off", on ? col(C_SKY) : col(C_SEC));
        addHubRow(ACT_BT_SYS, "\uD83D\uDD35", "Pair & Connected Devices",
                "Headphones, speakers & keyboards", cSkyT, col(C_SKY));
    }

    private void buildSoundPage() {
        addSectionLabel("RINGER MODE");
        int mode = readRingerMode();
        LinearLayout rRow = makeRow();
        addWeighted(rRow, makeChoicePill(ACT_RINGER_BASE, "\uD83D\uDD14 Ring",
                mode == AudioManager.RINGER_MODE_NORMAL), false, dp(8));
        addWeighted(rRow, makeChoicePill(ACT_RINGER_BASE + 1, "\uD83D\uDCF3 Vibrate",
                mode == AudioManager.RINGER_MODE_VIBRATE), true, dp(8));
        addWeighted(rRow, makeChoicePill(ACT_RINGER_BASE + 2, "\uD83D\uDD15 Mute",
                mode == AudioManager.RINGER_MODE_SILENT), true, dp(8));
        scrollBody.addView(rRow, lpMatchWrap(dp(16)));

        addSectionLabel("VOLUME LEVELS");
        addVolumeSlider("\uD83C\uDFB5 Media", AudioManager.STREAM_MUSIC);
        addVolumeSlider("\uD83D\uDD14 Ring", AudioManager.STREAM_RING);
        addVolumeSlider("\u23F0 Alarm", AudioManager.STREAM_ALARM);

        addHubRow(ACT_SOUND_SYS, "\uD83C\uDFB6", "Ringtones & Alerts", "System sound settings", cAmbT, col(C_AMB));
    }

    private void addVolumeSlider(String label, int stream) {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int max = (am != null) ? Math.max(1, am.getStreamMaxVolume(stream)) : 15;
        int cur = (am != null) ? am.getStreamVolume(stream) : 7;
        int pct = (cur * 100) / max;
        CanvasSliderView sv = new CanvasSliderView(this, label, pct, stream);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.bottomMargin = dp(10);
        scrollBody.addView(sv, lp);
    }

    private void buildDisplayPage() {
        if (!Settings.System.canWrite(this)) {
            TextView perm = makeChoicePill(ACT_WRITE_PERM, "\uD83D\uDD13 Tap to allow Display changes", false);
            scrollBody.addView(perm, lpMatchWrap(dp(12)));
        }

        addSectionLabel("BRIGHTNESS");
        CanvasSliderView bright = new CanvasSliderView(this, "\u2600\uFE0F Brightness", readBrightnessPct(), -1);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        lp.bottomMargin = dp(16);
        scrollBody.addView(bright, lp);

        addSectionLabel("SCREEN TIMEOUT");
        int curMs = readTimeoutMs();
        LinearLayout tRow = makeRow();
        for (int i = 0; i < TIMEOUT_MS.length; i++) {
            boolean sel = (i == 4) ? (curMs <= 0 || curMs >= 86400000) : (Math.abs(curMs - TIMEOUT_MS[i]) < 5000);
            addWeighted(tRow, makeChoicePill(ACT_TIMEOUT_BASE + i, TIMEOUT_LABELS[i], sel), i > 0, dp(6));
        }
        scrollBody.addView(tRow, lpMatchWrap(dp(16)));

        addSectionLabel("ORIENTATION");
        boolean rot = isAutoRotateOn();
        addHubRow(ACT_ROTATE, "\uD83D\uDD04", "Auto-Rotate Screen",
                rot ? "Enabled \u00B7 Tap to lock portrait" : "Off \u00B7 Tap to enable",
                rot ? col(C_OK_T) : col(C_S1), rot ? col(C_OK) : col(C_LINE));
    }

    private void buildBatteryPage() {
        int batt = readBatteryPct();
        boolean chg = isCharging();
        addBarCard("\uD83D\uDD0B Battery", batt + (chg ? "% \u00B7 Charging" : "%"), batt,
                batt >= 25 ? col(C_OK) : col(C_ROSE));

        StatFs sf = new StatFs(Environment.getDataDirectory().getPath());
        long totB = sf.getTotalBytes(), availB = sf.getAvailableBytes();
        int usedPct = (totB > 0) ? (int) (((totB - availB) * 100L) / totB) : 0;
        addBarCard("\uD83D\uDCBE Internal Storage",
                fmtGb(availB) + " free of " + fmtGb(totB), usedPct, col(C_SKY));

        long[] mem = readMemInfoKb();
        int freePct = (mem[0] > 0) ? (int) ((mem[1] * 100L) / mem[0]) : 50;
        String mood = (freePct >= 30) ? "Smooth" : (freePct >= 15 ? "Balanced" : "Busy");
        addBarCard("\u26A1 Memory", mood + " \u00B7 " + freePct + "% Free (" + (mem[1] / 1024) + "/"
                + (mem[0] / 1024) + " MB)", 100 - freePct, freePct >= 30 ? col(C_OK) : col(C_AMB));

        boostBtn = new TextView(this);
        boostBtn.setText("\u26A1 Boost Memory");
        boostBtn.setTextColor(col(C_ACC_INK));
        boostBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        boostBtn.setTypeface(Typeface.DEFAULT_BOLD);
        boostBtn.setGravity(Gravity.CENTER);
        boostBtn.setBackground(makeBg(col(C_ACC), col(C_PRS), col(C_ACC), 24));
        boostBtn.setPadding(dp(12), dp(14), dp(12), dp(14));
        boostBtn.setTag(ACT_BOOST);
        boostBtn.setOnTouchListener(this);
        boostBtn.setOnClickListener(this);
        scrollBody.addView(boostBtn, lpMatchWrap(dp(12)));

        LinearLayout memdCard = makeCardBox(col(C_S1), col(C_LINE), 14, dp(12));
        memdCard.setTag(ACT_MEMD_TOGGLE);
        memdCard.setOnTouchListener(this);
        memdCard.setOnClickListener(this);
        TextView hdr = new TextView(this);
        hdr.setText("\uD83D\uDCCA carnot-memd Engine Stats  " + (memdExpanded ? "\u2303" : "\u2304"));
        hdr.setTextColor(col(C_INK));
        hdr.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hdr.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        memdCard.addView(hdr);

        memdDetailTv = new TextView(this);
        memdDetailTv.setText(readMemdStats(mem));
        memdDetailTv.setTextColor(col(C_SEC));
        memdDetailTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        memdDetailTv.setTypeface(Typeface.MONOSPACE);
        memdDetailTv.setPadding(0, dp(8), 0, 0);
        memdDetailTv.setVisibility(memdExpanded ? View.VISIBLE : View.GONE);
        memdCard.addView(memdDetailTv);
        scrollBody.addView(memdCard, lpMatchWrap(dp(8)));
    }

    private void buildAboutPage() {
        LinearLayout hero = makeCardBox(col(C_ACC_T), isMono ? col(C_LINE) : col(C_ACC), 18, dp(16));
        TextView h1 = new TextView(this);
        h1.setText("CarnotOS Kestrel");
        h1.setTextColor(col(C_INK));
        h1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        h1.setTypeface(Typeface.DEFAULT_BOLD);
        hero.addView(h1);
        TextView h2 = new TextView(this);
        h2.setText("Bare-Metal Low-Memory Android 15 Suite \u00B7 v1.2");
        h2.setTextColor(col(C_SEC));
        h2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hero.addView(h2);
        scrollBody.addView(hero, lpMatchWrap(dp(12)));

        LinearLayout tbl = makeCardBox(col(C_S2), col(C_LINE), 16, dp(14));
        long[] mem = readMemInfoKb();
        addKvRow(tbl, "Android", "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")", false);
        addKvRow(tbl, "Device", Build.MANUFACTURER + " " + Build.MODEL, true);
        addKvRow(tbl, "Kernel", readKernelVersion(), true);
        addKvRow(tbl, "Memory", (mem[0] / 1024) + " MB total (" + (mem[1] / 1024) + " MB free)", true);
        addKvRow(tbl, "microG / GMS", checkMicroGStatus(), true);
        addKvRow(tbl, "Theme", THEME_NAMES[themeIdx] + " \u00B7 " + ART_LABELS[artIdx], true);
        scrollBody.addView(tbl, lpMatchWrap(dp(8)));
    }

    // --- Event Handling ---

    @Override
    public boolean onTouch(View v, MotionEvent ev) {
        if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        return false;
    }

    @Override
    public void onClick(View v) {
        Object tag = v.getTag();
        if (!(tag instanceof Integer)) return;
        int id = (Integer) tag;
        if (id >= PAGE_STYLE && id <= PAGE_ABOUT) { showPage(id); return; }
        if (id == ACT_BACK) { showPage(PAGE_HUB); return; }
        if (id == ACT_ADVANCED) { openStockSettings(); return; }
        if (id == ACT_DARK) { setNightMode(true); return; }
        if (id == ACT_LIGHT) { setNightMode(false); return; }
        if (id == ACT_COLOR) { saveStyle(isCool, false, artIdx); return; }
        if (id == ACT_MONO) { saveStyle(isCool, true, artIdx); return; }
        if (id == ACT_WARM) { saveStyle(false, isMono, artIdx); return; }
        if (id == ACT_COOL) { saveStyle(true, isMono, artIdx); return; }
        if (id >= ACT_ART_BASE && id < ACT_ART_BASE + ART_MODES.length) {
            saveStyle(isCool, isMono, id - ACT_ART_BASE);
            return;
        }
        if (id == ACT_WIFI) { openAction(Settings.ACTION_WIFI_SETTINGS); return; }
        if (id == ACT_MOBILE) { openActionFallback(Settings.ACTION_DATA_ROAMING_SETTINGS, Settings.ACTION_WIRELESS_SETTINGS); return; }
        if (id == ACT_AIRPLANE) { openAction(Settings.ACTION_AIRPLANE_MODE_SETTINGS); return; }
        if (id == ACT_BT_SYS) { openAction(Settings.ACTION_BLUETOOTH_SETTINGS); return; }
        if (id == ACT_SOUND_SYS) { openAction(Settings.ACTION_SOUND_SETTINGS); return; }
        if (id >= ACT_RINGER_BASE && id <= ACT_RINGER_BASE + 2) {
            int[] modes = { AudioManager.RINGER_MODE_NORMAL, AudioManager.RINGER_MODE_VIBRATE, AudioManager.RINGER_MODE_SILENT };
            setRingerMode(modes[id - ACT_RINGER_BASE]);
            showPage(PAGE_SOUND);
            return;
        }
        if (id >= ACT_TIMEOUT_BASE && id < ACT_TIMEOUT_BASE + TIMEOUT_MS.length) {
            writeSystemInt(Settings.System.SCREEN_OFF_TIMEOUT, TIMEOUT_MS[id - ACT_TIMEOUT_BASE]);
            showPage(PAGE_DISPLAY);
            return;
        }
        if (id == ACT_ROTATE) {
            writeSystemInt(Settings.System.ACCELEROMETER_ROTATION, isAutoRotateOn() ? 0 : 1);
            showPage(PAGE_DISPLAY);
            return;
        }
        if (id == ACT_WRITE_PERM) { openWriteSettingsGrant(); return; }
        if (id == ACT_BOOST) {
            if (Build.VERSION.SDK_INT >= 30 && boostBtn != null) {
                boostBtn.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            }
            Runtime.getRuntime().gc();
            if (boostBtn != null) boostBtn.setText("\u2728 Boosted!");
            if (memdDetailTv != null) memdDetailTv.setText(readMemdStats(readMemInfoKb()));
            return;
        }
        if (id == ACT_MEMD_TOGGLE) {
            memdExpanded = !memdExpanded;
            showPage(PAGE_BATT);
        }
    }

    @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
    @Override public void afterTextChanged(Editable s) {}
    @Override
    public void onTextChanged(CharSequence s, int a, int b, int c) {
        filterApps(s == null ? "" : s.toString());
    }

    @Override
    public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
        if (pos < 0 || pos >= visApps.size()) return;
        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        showAppDialog(visApps.get(pos));
    }

    // --- System Actions & Data Readers ---

    private void saveStyle(boolean cool, boolean mono, int nextArt) {
        String val = (cool ? "cool" : "warm") + ":" + (mono ? "mono" : "color") + ":" + ART_MODES[nextArt];
        try { Settings.System.putString(getContentResolver(), STYLE_KEY, val); } catch (Throwable ignored) {}
        getSharedPreferences("carnot_style", MODE_PRIVATE).edit().putString(STYLE_KEY, val).apply();
        try {
            Intent bi = new Intent(ACTION_THEME_CHANGED);
            bi.putExtra(STYLE_KEY, val);
            sendBroadcast(bi);
        } catch (Throwable ignored) {}
        recreate();
    }

    private void setNightMode(boolean toDark) {
        if (toDark == dark) return;
        int mode = toDark ? UiModeManager.MODE_NIGHT_YES : UiModeManager.MODE_NIGHT_NO;
        boolean ok = false;
        try {
            UiModeManager u = (UiModeManager) getSystemService(UI_MODE_SERVICE);
            if (u != null) { u.setNightMode(mode); ok = (u.getNightMode() == mode); }
        } catch (Throwable ignored) {}
        if (!ok) {
            try { Settings.Secure.putInt(getContentResolver(), "ui_night_mode", mode); ok = true; }
            catch (Throwable ignored) {}
        }
        if (!ok) {
            try { ok = Runtime.getRuntime().exec(new String[] { "cmd", "uimode", "night", toDark ? "yes" : "no" }).waitFor() == 0; }
            catch (Throwable ignored) {}
        }
        if (!ok) openAction(Settings.ACTION_DISPLAY_SETTINGS);
    }

    private void writeSystemInt(String key, int val) {
        if (!Settings.System.canWrite(this)) {
            openWriteSettingsGrant();
            return;
        }
        try { Settings.System.putInt(getContentResolver(), key, val); }
        catch (Throwable ignored) { openAction(Settings.ACTION_DISPLAY_SETTINGS); }
    }

    private void openWriteSettingsGrant() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.fromParts("package", getPackageName(), null));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) { openAction(Settings.ACTION_DISPLAY_SETTINGS); }
    }

    private void openStockSettings() {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.setComponent(new ComponentName("com.android.settings", "com.android.settings.Settings"));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) { openAction(Settings.ACTION_SETTINGS); }
    }

    private void openAction(String action) {
        try {
            Intent i = new Intent(action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {}
    }

    private void openActionFallback(String primary, String fallback) {
        try {
            Intent i = new Intent(primary);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) { openAction(fallback); }
    }

    private void setRingerMode(int mode) {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) am.setRingerMode(mode);
        } catch (SecurityException dnd) {
            Toast.makeText(this, "Mute blocked by Do Not Disturb", Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {}
    }

    private void applyBrightnessPct(int pct) {
        int clamped = Math.max(5, Math.min(100, pct));
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = clamped / 100f;
        getWindow().setAttributes(lp);
        try {
            if (Settings.System.canWrite(this)) {
                Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS,
                        Math.max(10, (clamped * 255) / 100));
            }
        } catch (Throwable ignored) {}
    }

    private void loadInstalledApps() {
        PackageManager pm = getPackageManager();
        if (pm == null) return;
        allApps.clear();
        try {
            List<ApplicationInfo> infos = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : infos) {
                if (ai == null) continue;
                boolean launchable = (pm.getLaunchIntentForPackage(ai.packageName) != null);
                boolean userApp = (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0;
                if (!launchable && !userApp) continue;
                CharSequence cs = pm.getApplicationLabel(ai);
                String lbl = (cs != null && cs.length() > 0) ? cs.toString() : ai.packageName;
                String ver = "";
                try {
                    PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                    if (pi != null && pi.versionName != null) ver = "v" + pi.versionName;
                } catch (Throwable ignored) {}
                allApps.add(new AppRow(lbl, ai.packageName, ver));
            }
        } catch (Throwable ignored) {}
        Collections.sort(allApps, (a, b) -> a.labelLower.compareTo(b.labelLower));
        cachedAppCount = allApps.size();
        filterApps(appSearch.getText() == null ? "" : appSearch.getText().toString());
    }

    private void filterApps(String raw) {
        String q = raw.trim().toLowerCase(Locale.ROOT);
        visApps.clear();
        for (AppRow r : allApps) {
            if (q.isEmpty() || r.labelLower.contains(q) || r.pkg.contains(q)) visApps.add(r);
        }
        if (appAdapter != null) appAdapter.notifyDataSetChanged();
    }

    private void showAppDialog(final AppRow row) {
        dismissDialog();
        int th = dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
        String[] opts = { "\u25B6 Open", "\u2139\uFE0F App Info", "\uD83D\uDDD1\uFE0F Uninstall" };
        activeDialog = new AlertDialog.Builder(this, th)
                .setTitle(row.label + (row.version.isEmpty() ? "" : ("  (" + row.version + ")")))
                .setItems(opts, (d, which) -> {
                    activeDialog = null;
                    if (which == 0) {
                        try {
                            Intent i = getPackageManager().getLaunchIntentForPackage(row.pkg);
                            if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }
                        } catch (Throwable ignored) {}
                    } else if (which == 1) {
                        try {
                            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", row.pkg, null));
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(i);
                        } catch (Throwable ignored) {}
                    } else if (which == 2) {
                        try {
                            Intent i = new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", row.pkg, null));
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(i);
                        } catch (Throwable ignored) {}
                    }
                })
                .show();
    }

    private void dismissDialog() {
        if (activeDialog != null) {
            try { if (activeDialog.isShowing()) activeDialog.dismiss(); } catch (Throwable ignored) {}
            activeDialog = null;
        }
    }

    private String readNetworkState() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network n = (cm != null) ? cm.getActiveNetwork() : null;
            NetworkCapabilities nc = (n != null) ? cm.getNetworkCapabilities(n) : null;
            if (nc == null) return "Offline";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "Mobile data";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Ethernet";
            return "Online";
        } catch (Throwable ignored) { return "Offline"; }
    }

    private boolean isAirplaneOn() {
        try { return Settings.Global.getInt(getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) != 0; }
        catch (Throwable ignored) { return false; }
    }

    private boolean isBluetoothOn() {
        try { return Settings.Global.getInt(getContentResolver(), Settings.Global.BLUETOOTH_ON, 0) != 0; }
        catch (Throwable ignored) { return false; }
    }

    private boolean isAutoRotateOn() {
        try { return Settings.System.getInt(getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) != 0; }
        catch (Throwable ignored) { return false; }
    }

    private int readBrightnessPct() {
        try {
            int raw = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 166);
            return Math.max(5, Math.min(100, (raw * 100 + 127) / 255));
        } catch (Throwable ignored) { return 65; }
    }

    private int readTimeoutMs() {
        try { return Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 60000); }
        catch (Throwable ignored) { return 60000; }
    }

    private String readTimeoutLabel() {
        int ms = readTimeoutMs();
        if (ms <= 0 || ms >= 86400000) return "Never";
        int sec = Math.max(15, ms / 1000);
        return (sec >= 60) ? ((sec / 60) + "m") : (sec + "s");
    }

    private int readRingerMode() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            return (am != null) ? am.getRingerMode() : AudioManager.RINGER_MODE_NORMAL;
        } catch (Throwable ignored) { return AudioManager.RINGER_MODE_NORMAL; }
    }

    private String readRingerSummary() {
        int m = readRingerMode();
        String lbl = (m == AudioManager.RINGER_MODE_VIBRATE) ? "Vibrate"
                : (m == AudioManager.RINGER_MODE_SILENT ? "Mute" : "Ring");
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) {
                int pct = (am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100)
                        / Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
                return lbl + " \u00B7 Media " + pct + "%";
            }
        } catch (Throwable ignored) {}
        return lbl;
    }

    private int readBatteryPct() {
        try {
            Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int lv = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (lv >= 0 && sc > 0) return (lv * 100) / sc;
            }
        } catch (Throwable ignored) {}
        return 100;
    }

    private boolean isCharging() {
        try {
            Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                return st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private long[] readMemInfoKb() {
        long[] out = new long[4]; // total, avail, swTot, swFree
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String l;
            while ((l = br.readLine()) != null) {
                if (l.startsWith("MemTotal:")) out[0] = parseColonKb(l);
                else if (l.startsWith("MemAvailable:")) out[1] = parseColonKb(l);
                else if (l.startsWith("SwapTotal:")) out[2] = parseColonKb(l);
                else if (l.startsWith("SwapFree:")) out[3] = parseColonKb(l);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private int readFreeRamPct() {
        long[] m = readMemInfoKb();
        return (m[0] > 0) ? (int) ((m[1] * 100L) / m[0]) : 50;
    }

    private String readMemdStats(long[] mem) {
        String psi = "--", recl = "--";
        for (String path : STATUS_PATHS) {
            try (BufferedReader br = new BufferedReader(new FileReader(path))) {
                String l;
                boolean any = false;
                while ((l = br.readLine()) != null) {
                    any = true;
                    if (l.startsWith("psi_some_avg10=")) psi = l.substring(15).trim();
                    else if (l.startsWith("reclaimed_phys_mb=")) recl = l.substring(18).trim();
                }
                if (any) break;
            } catch (Throwable ignored) {}
        }
        return "ZRAM used: " + Math.max(0L, (mem[2] - mem[3]) / 1024) + " MB | PSI: " + psi
                + "%\nReclaimed by carnot-memd: " + recl + " MB";
    }

    private String readKernelVersion() {
        String v = System.getProperty("os.version");
        if (v != null && !v.isEmpty()) return v;
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/version"))) {
            String l = br.readLine();
            if (l != null) return l.length() > 42 ? l.substring(0, 42) : l;
        } catch (Throwable ignored) {}
        return "Linux 6.6";
    }

    private String checkMicroGStatus() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo("com.google.android.gms", 0);
            if (pi != null) return "\u2705 Installed (" + (pi.versionName != null ? pi.versionName : "active") + ")";
        } catch (Throwable ignored) {}
        return "Not installed (Pure Vanilla)";
    }

    private static String fmtGb(long bytes) {
        return String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
    }

    private static long parseColonKb(String line) {
        int i = line.indexOf(':');
        if (i < 0) return 0L;
        int n = line.length();
        i++;
        while (i < n && line.charAt(i) <= ' ') i++;
        long v = 0;
        while (i < n) {
            char c = line.charAt(i++);
            if (c < '0' || c > '9') break;
            v = v * 10 + (c - '0');
        }
        return v;
    }

    // --- UI Builders ---

    private void addHubRow(int tagId, String emoji, String title, String sub, int badgeBg, int badgeStroke) {
        LinearLayout row = makeRow();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(makeBg(col(C_S2), col(C_PRS), col(C_LINE), 16));
        row.setPadding(dp(12), dp(11), dp(14), dp(11));
        row.setTag(tagId);
        row.setOnTouchListener(this);
        row.setOnClickListener(this);

        TextView badge = new TextView(this);
        badge.setText(emoji);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(makeCard(isMono ? col(C_S1) : badgeBg, isMono ? col(C_LINE) : badgeStroke, 12));
        if (isMono) badge.setLayerType(View.LAYER_TYPE_SOFTWARE, monoLayerPaint);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(40), dp(40));
        blp.rightMargin = dp(12);
        row.addView(badge, blp);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(col(C_INK));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        textCol.addView(t);

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(col(C_SEC));
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        s.setSingleLine(true);
        s.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(s);
        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView chev = new TextView(this);
        chev.setText("\u203A");
        chev.setTextColor(col(C_SEC));
        chev.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        row.addView(chev);

        scrollBody.addView(row, lpMatchWrap(dp(8)));
    }

    private void addSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(col(C_SEC));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setLetterSpacing(0.08f);
        tv.setPadding(dp(4), dp(2), 0, dp(6));
        scrollBody.addView(tv);
    }

    private TextView makeChoicePill(int tagId, String label, boolean selected) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(selected ? col(C_ACC_INK) : col(C_INK));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(8), dp(12), dp(8), dp(12));
        tv.setBackground(makeBg(selected ? col(C_ACC) : col(C_S2), col(C_PRS),
                selected ? col(C_ACC) : col(C_LINE), 16));
        tv.setTag(tagId);
        tv.setOnTouchListener(this);
        tv.setOnClickListener(this);
        return tv;
    }

    private void addStatusCard(String label, String val, int valColor) {
        LinearLayout card = makeRow();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setBackground(makeCard(col(C_S1), col(C_LINE), 14));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(col(C_INK));
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        card.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView v = new TextView(this);
        v.setText(val);
        v.setTextColor(valColor);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        v.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        card.addView(v);
        scrollBody.addView(card, lpMatchWrap(dp(10)));
    }

    private void addBarCard(String label, String sub, int pct, int barColor) {
        LinearLayout card = makeCardBox(col(C_S2), col(C_LINE), 16, dp(14));
        LinearLayout top = makeRow();
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextColor(col(C_INK));
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        l.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        top.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextColor(col(C_SEC));
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        s.setFontFeatureSettings("tnum");
        top.addView(s);
        card.addView(top, lpMatchWrap(dp(10)));

        LinearLayout track = makeRow();
        track.setBackground(makeCard(col(C_S1), col(C_LINE), 4));
        float f = Math.max(0.02f, Math.min(1f, pct / 100f));
        View fill = new View(this);
        fill.setBackground(makeCard(isMono ? col(C_ACC) : barColor, isMono ? col(C_ACC) : barColor, 4));
        track.addView(fill, new LinearLayout.LayoutParams(0, dp(7), f));
        track.addView(new View(this), new LinearLayout.LayoutParams(0, dp(7), 1f - f));
        card.addView(track, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(7)));
        scrollBody.addView(card, lpMatchWrap(dp(10)));
    }

    private void addKvRow(LinearLayout parent, String k, String v, boolean divider) {
        if (divider) {
            View d = new View(this);
            d.setBackgroundColor(col(C_LINE));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
            dlp.topMargin = dp(9);
            dlp.bottomMargin = dp(9);
            parent.addView(d, dlp);
        }
        LinearLayout row = makeRow();
        TextView kt = new TextView(this);
        kt.setText(k);
        kt.setTextColor(col(C_SEC));
        kt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        row.addView(kt, new LinearLayout.LayoutParams(dp(106), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView vt = new TextView(this);
        vt.setText(v);
        vt.setTextColor(col(C_INK));
        vt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        vt.setFontFeatureSettings("tnum");
        row.addView(vt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
    }

    private LinearLayout makeRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private LinearLayout makeCardBox(int fill, int stroke, int radDp, int padPx) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(makeCard(fill, stroke, radDp));
        box.setPadding(padPx, padPx, padPx, padPx);
        return box;
    }

    private LinearLayout.LayoutParams lpMatchWrap(int bm) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = bm;
        return lp;
    }

    private void addWeighted(LinearLayout row, View child, boolean leftGap, int gapPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (leftGap) lp.leftMargin = gapPx;
        row.addView(child, lp);
    }

    private Drawable makeCard(int fill, int stroke, int radDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radDp));
        d.setStroke(1, stroke);
        return d;
    }

    private Drawable makeBg(int fill, int pressed, int stroke, int radDp) {
        float r = dp(radDp);
        GradientDrawable norm = new GradientDrawable();
        norm.setColor(fill); norm.setCornerRadius(r); norm.setStroke(1, stroke);
        GradientDrawable prs = new GradientDrawable();
        prs.setColor(pressed); prs.setCornerRadius(r); prs.setStroke(1, col(C_SPEC));
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, prs);
        sld.addState(new int[0], norm);
        return sld;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** Reusable single-View interactive Canvas slider for Brightness (-1) & Audio streams. */
    private final class CanvasSliderView extends View {
        private final String label;
        private final int streamType; // -1 = brightness, else AudioManager.STREAM_*
        private int pct;
        private int lastBucket = -1;
        private Paint p;
        private RectF tr, fr;
        private Path clip;

        CanvasSliderView(Context ctx, String label, int initialPct, int streamType) {
            super(ctx);
            this.label = label;
            this.pct = Math.max(0, Math.min(100, initialPct));
            this.streamType = streamType;
        }

        void releaseCanvas() {
            p = null;
            tr = null;
            fr = null;
            clip = null;
        }

        private void ensureCanvas() {
            if (p != null) return;
            p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            tr = new RectF();
            fr = new RectF();
            clip = new Path();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            ensureCanvas();
            float rad = h * 0.5f;
            tr.set(1f, 1f, w - 1f, h - 1f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(col(C_S1));
            c.drawRoundRect(tr, rad, rad, p);

            clip.reset();
            clip.addRoundRect(tr, rad, rad, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            float frac = Math.max(0f, Math.min(1f, pct / 100f));
            float fillW = (pct == 0) ? 0f : Math.max(h * 0.85f, w * frac);
            if (fillW > 0f) {
                fr.set(0f, 0f, fillW, h);
                p.setColor(col(C_ACC));
                c.drawRoundRect(fr, rad, rad, p);
            }
            p.setColor(col(C_LINE));
            p.setStrokeWidth(1.5f);
            for (int i = 1; i < 10; i++) {
                float tx = (w * i) / 10f;
                if (tx > fillW + dp(8) && tx < w - dp(48)) c.drawLine(tx, h * 0.36f, tx, h * 0.64f, p);
            }
            c.restore();

            p.setStyle(Paint.Style.STROKE);
            p.setColor(col(C_LINE));
            c.drawRoundRect(tr, rad, rad, p);

            p.setStyle(Paint.Style.FILL);
            p.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, getResources().getDisplayMetrics()));
            Paint.FontMetrics fm = p.getFontMetrics();
            float cy = h * 0.5f - (fm.ascent + fm.descent) * 0.5f;

            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(frac > 0.25f ? col(C_ACC_INK) : col(C_INK));
            c.drawText(label, dp(16), cy, p);

            p.setTextAlign(Paint.Align.RIGHT);
            p.setColor(frac > 0.84f ? col(C_ACC_INK) : col(C_INK));
            c.drawText(pct + "%", w - dp(16), cy, p);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                int minPct = (streamType == -1) ? 5 : 0;
                int next = Math.max(minPct, Math.min(100, Math.round((ev.getX() / Math.max(1, getWidth())) * 100f)));
                int bucket = next / 5;
                if (act == MotionEvent.ACTION_DOWN || bucket != lastBucket) {
                    lastBucket = bucket;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                pct = next;
                if (streamType == -1) {
                    applyBrightnessPct(pct);
                } else {
                    try {
                        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                        if (am != null) {
                            int max = Math.max(1, am.getStreamMaxVolume(streamType));
                            am.setStreamVolume(streamType, Math.round((pct * max) / 100f), 0);
                        }
                    } catch (Throwable ignored) {}
                }
                invalidate();
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private final class AppAdapter extends BaseAdapter {
        @Override public int getCount() { return visApps.size(); }
        @Override public Object getItem(int pos) { return visApps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            LinearLayout outer;
            TextView initTv, nameTv, verTv;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView[]) {
                outer = (LinearLayout) convertView;
                TextView[] h = (TextView[]) convertView.getTag();
                initTv = h[0]; nameTv = h[1]; verTv = h[2];
            } else {
                outer = new LinearLayout(CarnotSettingsActivity.this);
                outer.setPadding(0, 0, 0, dp(6));
                LinearLayout row = makeRow();
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setBackground(makeBg(col(C_S2), col(C_PRS), col(C_LINE), 14));
                row.setPadding(dp(10), dp(10), dp(12), dp(10));

                initTv = new TextView(CarnotSettingsActivity.this);
                initTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                initTv.setTypeface(Typeface.DEFAULT_BOLD);
                initTv.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(36), dp(36));
                blp.rightMargin = dp(12);
                row.addView(initTv, blp);

                nameTv = new TextView(CarnotSettingsActivity.this);
                nameTv.setTextColor(col(C_INK));
                nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                nameTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                nameTv.setSingleLine(true);
                nameTv.setEllipsize(TextUtils.TruncateAt.END);
                row.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                verTv = new TextView(CarnotSettingsActivity.this);
                verTv.setTextColor(col(C_SEC));
                verTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
                verTv.setFontFeatureSettings("tnum");
                row.addView(verTv);

                outer.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                outer.setTag(new TextView[] { initTv, nameTv, verTv });
            }

            AppRow r = visApps.get(pos);
            String initial = r.label.isEmpty() ? "A" : r.label.substring(0, 1).toUpperCase(Locale.ROOT);
            initTv.setText(initial);
            initTv.setTextColor(isMono ? col(C_INK) : col(C_ACC));
            initTv.setBackground(makeCard(isMono ? col(C_S1) : col(C_ACC_T),
                    isMono ? col(C_LINE) : col(C_ACC), 10));
            nameTv.setText(r.label);
            verTv.setText(r.version);
            return outer;
        }
    }
}
