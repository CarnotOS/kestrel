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
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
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
 * CarnotLauncherActivity (CarnotOS Kestrel v1.2):
 * 8-theme visual-first Home Shell with 0-FPS 64K-style procedural Canvas art
 * (Waves, Isotherm, Horizon, Dots, Clean), true zero-RAM monochrome icon mode,
 * 72x72 bounded app icon cache (< 700 KB), ergonomic 4-tile bottom dock,
 * live BroadcastReceiver app updates, and <= 34 KB signed APK.
 */
public final class CarnotLauncherActivity extends Activity {

    private static final String PREFS_NAME = "carnot_shell_prefs";
    private static final String KEY_PINS = "pinned_pkgs";
    private static final String KEY_STYLE = "carnot_visual_style";
    private static final String DEFAULT_STYLE = "warm:color:waves";
    private static final String ACTION_THEME_CHANGED = "org.carnot.ACTION_THEME_CHANGED";
    private static final String[] STATUS_PATHS = {
        "/data/misc/carnot/status.txt",
        "/data/local/tmp/carnot_memd_status.txt"
    };
    private static final int MSG_TICK = 1;
    private static final int MSG_RELOAD = 2;
    private static final int ICON_PX = 72;
    private static final int MAX_CACHED_ICONS = 32; // <= 32 * 20.7 KB = 663 KB max

    private static final class AppEntry {
        final String label;
        final String shortLabel;
        final String labelLower;
        final String pkg;
        final String cls;

        AppEntry(String label, String shortLabel, String pkg, String cls) {
            this.label = label;
            this.shortLabel = shortLabel;
            this.labelLower = (label + " " + shortLabel).toLowerCase(Locale.ROOT);
            this.pkg = pkg;
            this.cls = cls;
        }
    }

    // Active 8-theme state (Dark/Light x Warm/Cool x Color/Mono + 5 procedural art modes)
    private String activeStyleKey = DEFAULT_STYLE;
    private boolean darkMode;
    private boolean coolTone;
    private boolean monoMode;
    private String artMode = "waves";
    private String themeName = "Obsidian Coral";

    private int colBg;
    private int colS1;
    private int colS2;
    private int colPressed;
    private int colHairline;
    private int colSpecular;
    private int colInk;
    private int colSecondary;
    private int colAccent;
    private int colAccentInk;
    private int colOk;
    private int colSky;
    private int colAmber;
    private int colRose;
    private final int[] colArt = new int[3];
    private ColorMatrixColorFilter monoFilter;
    private Paint monoLayerPaint;

    private final List<AppEntry> allApps = new ArrayList<>();
    private final List<AppEntry> visibleApps = new ArrayList<>();
    private final Set<String> pinnedPkgs = new HashSet<>();
    private final LruCache<String, Bitmap> iconCache = new LruCache<>(MAX_CACHED_ICONS);

    private final Handler handler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            if (msg.what == MSG_TICK) {
                if (!resumed) return;
                updateHeaderAndStatus();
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
                iconCache.evictAll();
                handler.removeMessages(MSG_RELOAD);
                handler.sendEmptyMessageDelayed(MSG_RELOAD, 120);
            }
        }
    };

    private final BroadcastReceiver themeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            checkStyleAndRecreateIfChanged();
        }
    };

    private ContentObserver styleObserver;

    private SimpleDateFormat timeFmt;
    private SimpleDateFormat dateFmt;
    private TextView clockView;
    private TextView dateView;
    private TextView battPill;
    private DotView statusDot;
    private TextView statusLabel;
    private TextView statusChevron;
    private LinearLayout statusDetailsBox;
    private MemoryBarView memBarView;
    private TextView statusDetailsText;
    private EditText filterInput;
    private TextView clearSearchBtn;
    private LinearLayout dockRow;
    private AppGridAdapter adapter;
    private AlertDialog activeDialog;
    private boolean resumed = false;
    private boolean statusExpanded = false;
    private boolean pkgReceiverRegistered = false;
    private boolean themeReceiverRegistered = false;
    private String lastDiagSummary = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // RGB_565 halves window surface buffer RAM (2.3 MB vs 4.6 MB on 720x1600)
        getWindow().setFormat(PixelFormat.RGB_565);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        initTheme();
        loadPins();

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(colBg);

        // 0-FPS 64K-style procedural Canvas art backdrop (draws once, 0% idle CPU)
        CarnotArtView artView = new CarnotArtView(this);
        frame.addView(artView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFocusableInTouchMode(true);
        final int padH = dp(18);
        root.setPadding(padH, dp(36), padH, dp(16));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                int top = insets.getInsets(WindowInsets.Type.statusBars()).top;
                int bot = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                v.setPadding(padH, Math.max(dp(14), top + dp(10)), padH, Math.max(dp(12), bot + dp(8)));
            }
            return insets;
        });

        // 1. Clean Airy Header: Light tabular clock + date on left, battery + Style + Controls on right
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout clockCol = new LinearLayout(this);
        clockCol.setOrientation(LinearLayout.VERTICAL);
        clockView = new TextView(this);
        clockView.setTextColor(colInk);
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 52);
        clockView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clockView.setLetterSpacing(-0.03f);
        clockView.setFontFeatureSettings("tnum");
        clockView.setIncludeFontPadding(false);
        clockCol.addView(clockView);

        dateView = new TextView(this);
        dateView.setTextColor(colSecondary);
        dateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = dp(2);
        clockCol.addView(dateView, dLp);
        headerRow.addView(clockCol, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        LinearLayout rightCluster = new LinearLayout(this);
        rightCluster.setOrientation(LinearLayout.HORIZONTAL);
        rightCluster.setGravity(Gravity.CENTER_VERTICAL);

        int s1Glass = withAlpha(colS1, 0xE6);
        int s2Glass = withAlpha(colS2, 0xEE);

        battPill = new TextView(this);
        battPill.setTextColor(colInk);
        battPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        battPill.setFontFeatureSettings("tnum");
        battPill.setGravity(Gravity.CENTER);
        battPill.setPadding(dp(9), dp(7), dp(9), dp(7));
        battPill.setBackground(new SurfaceDrawable(s1Glass, colPressed, colHairline, colSpecular, dp(18)));
        applyMonoLayer(battPill);
        rightCluster.addView(battPill);

        TextView styleBtn = new TextView(this);
        styleBtn.setText("\uD83C\uDFA8");
        styleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        styleBtn.setGravity(Gravity.CENTER);
        styleBtn.setContentDescription("Style");
        styleBtn.setBackground(new SurfaceDrawable(s2Glass, colPressed, colHairline, colSpecular, dp(20)));
        applyMonoLayer(styleBtn);
        attachPressFeedback(styleBtn);
        styleBtn.setOnClickListener(v -> showStylePicker());
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        sbLp.leftMargin = dp(6);
        rightCluster.addView(styleBtn, sbLp);

        SlidersButton panelBtn = new SlidersButton(this);
        panelBtn.setContentDescription("Controls");
        panelBtn.setBackground(new SurfaceDrawable(s2Glass, colPressed, colHairline, colSpecular, dp(20)));
        attachPressFeedback(panelBtn);
        panelBtn.setOnClickListener(v -> openQuickPanel());
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        pbLp.leftMargin = dp(6);
        rightCluster.addView(panelBtn, pbLp);

        headerRow.addView(rightCluster);
        LinearLayout.LayoutParams hrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hrLp.bottomMargin = dp(14);
        root.addView(headerRow, hrLp);

        // 2. Calm Visual Status Pill (tap for visual bar, long-press for raw carnot-memd diagnostics)
        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackground(new SurfaceDrawable(s1Glass, colPressed, colHairline, colSpecular, dp(18)));
        statusCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        attachPressFeedback(statusCard);
        statusCard.setOnClickListener(v -> {
            statusExpanded = !statusExpanded;
            statusDetailsBox.setVisibility(statusExpanded ? View.VISIBLE : View.GONE);
            statusChevron.setText(statusExpanded ? "\u25B4" : "\u25BE");
            updateHeaderAndStatus();
        });
        statusCard.setOnLongClickListener(v -> {
            showDiagnosticsDialog();
            return true;
        });

        LinearLayout statusTop = new LinearLayout(this);
        statusTop.setOrientation(LinearLayout.HORIZONTAL);
        statusTop.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new DotView(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.rightMargin = dp(8);
        statusTop.addView(statusDot, dotLp);

        statusLabel = new TextView(this);
        statusLabel.setTextColor(colInk);
        statusLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusLabel.setFontFeatureSettings("tnum");
        applyMonoLayer(statusLabel);
        statusTop.addView(statusLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        statusChevron = new TextView(this);
        statusChevron.setText("\u25BE");
        statusChevron.setTextColor(colSecondary);
        statusChevron.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusTop.addView(statusChevron);
        statusCard.addView(statusTop);

        statusDetailsBox = new LinearLayout(this);
        statusDetailsBox.setOrientation(LinearLayout.VERTICAL);
        statusDetailsBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sdLp.topMargin = dp(8);

        memBarView = new MemoryBarView(this);
        statusDetailsBox.addView(memBarView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6)));

        statusDetailsText = new TextView(this);
        statusDetailsText.setTextColor(colSecondary);
        statusDetailsText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusDetailsText.setFontFeatureSettings("tnum");
        LinearLayout.LayoutParams sdtLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sdtLp.topMargin = dp(6);
        statusDetailsBox.addView(statusDetailsText, sdtLp);
        statusCard.addView(statusDetailsBox, sdLp);

        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scLp.bottomMargin = dp(12);
        root.addView(statusCard, scLp);

        // 3. Friendly Rounded Search Pill
        LinearLayout searchPill = new LinearLayout(this);
        searchPill.setOrientation(LinearLayout.HORIZONTAL);
        searchPill.setGravity(Gravity.CENTER_VERTICAL);
        searchPill.setBackground(new SurfaceDrawable(s1Glass, s1Glass, colHairline, colSpecular, dp(24)));
        searchPill.setPadding(dp(14), dp(2), dp(10), dp(2));

        filterInput = new EditText(this);
        filterInput.setHint("\uD83D\uDD0D Search");
        filterInput.setHintTextColor(colSecondary);
        filterInput.setTextColor(colInk);
        filterInput.setBackground(null);
        filterInput.setPadding(0, dp(9), dp(6), dp(9));
        filterInput.setSingleLine(true);
        filterInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        searchPill.addView(filterInput, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));

        clearSearchBtn = new TextView(this);
        clearSearchBtn.setText("\u2715");
        clearSearchBtn.setTextColor(colSecondary);
        clearSearchBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        clearSearchBtn.setPadding(dp(8), dp(6), dp(8), dp(6));
        clearSearchBtn.setVisibility(View.GONE);
        clearSearchBtn.setOnClickListener(v -> filterInput.setText(""));
        searchPill.addView(clearSearchBtn);

        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.bottomMargin = dp(12);
        root.addView(searchPill, spLp);

        // 4. 4-Column Visual App Icon Grid
        GridView gridView = new GridView(this);
        gridView.setNumColumns(4);
        gridView.setHorizontalSpacing(dp(6));
        gridView.setVerticalSpacing(dp(12));
        gridView.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        gridView.setSelector(android.R.color.transparent);
        gridView.setCacheColorHint(Color.TRANSPARENT);
        gridView.setVerticalScrollBarEnabled(false);
        gridView.setClipToPadding(false);
        gridView.setPadding(0, dp(4), 0, dp(10));
        adapter = new AppGridAdapter();
        gridView.setAdapter(adapter);
        gridView.setOnItemClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < visibleApps.size()) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                launchApp(visibleApps.get(pos));
            }
        });
        gridView.setOnItemLongClickListener((parent, view, pos, id) -> {
            if (pos >= 0 && pos < visibleApps.size()) {
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                showAppMenu(visibleApps.get(pos));
                return true;
            }
            return false;
        });
        root.addView(gridView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.0f));

        // 5. Subtle 1 px Hairline Divider + Ergonomic 4-Tile Bottom Visual Dock
        View divider = new View(this);
        divider.setBackgroundColor(colHairline);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        divLp.topMargin = dp(4);
        divLp.bottomMargin = dp(10);
        root.addView(divider, divLp);

        dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        dockRow.setGravity(Gravity.CENTER);
        root.addView(dockRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        filterInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                String q = (s == null) ? "" : s.toString();
                clearSearchBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                applyFilter(q);
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        frame.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(frame);
        applySystemBarAppearance();
        loadApps();

        registerReceivers();
    }

    private void registerReceivers() {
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

        IntentFilter themeFilter = new IntentFilter(ACTION_THEME_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(themeReceiver, themeFilter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(themeReceiver, themeFilter);
        }
        themeReceiverRegistered = true;

        try {
            styleObserver = new ContentObserver(handler) {
                @Override
                public void onChange(boolean selfChange) {
                    checkStyleAndRecreateIfChanged();
                }
            };
            getContentResolver().registerContentObserver(
                    Settings.System.getUriFor(KEY_STYLE), false, styleObserver);
        } catch (Throwable ignored) {}
    }

    private String readStyleKey() {
        String s = null;
        try {
            s = Settings.System.getString(getContentResolver(), KEY_STYLE);
        } catch (Throwable ignored) {}
        if (s == null || s.trim().isEmpty()) {
            s = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).getString(KEY_STYLE, DEFAULT_STYLE);
        }
        return (s == null || s.trim().isEmpty()) ? DEFAULT_STYLE : s.trim().toLowerCase(Locale.ROOT);
    }

    private void saveStyleKey(String style) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(KEY_STYLE, style).apply();
        try {
            Settings.System.putString(getContentResolver(), KEY_STYLE, style);
        } catch (Throwable ignored) {}
        try {
            sendBroadcast(new Intent(ACTION_THEME_CHANGED));
        } catch (Throwable ignored) {}
    }

    private void checkStyleAndRecreateIfChanged() {
        String latest = readStyleKey();
        if (!latest.equals(activeStyleKey) && !isFinishing() && !isDestroyed()) {
            recreate();
        }
    }

    private void initTheme() {
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        darkMode = (night != Configuration.UI_MODE_NIGHT_NO);
        activeStyleKey = readStyleKey();
        String[] parts = activeStyleKey.split(":");
        coolTone = parts.length > 0 && "cool".equals(parts[0]);
        monoMode = parts.length > 1 && "mono".equals(parts[1]);
        artMode = (parts.length > 2 && isValidArt(parts[2])) ? parts[2] : "waves";

        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(0f);
        monoFilter = new ColorMatrixColorFilter(cm);
        if (monoMode) {
            monoLayerPaint = new Paint();
            monoLayerPaint.setColorFilter(monoFilter);
        } else {
            monoLayerPaint = null;
        }

        if (!coolTone && !monoMode && darkMode) {
            // A1 Obsidian Coral
            themeName = "Obsidian Coral";
            colBg = 0xFF06070A; colS1 = 0xFF101418; colS2 = 0xFF181C20;
            colPressed = 0xFF282C30; colHairline = 0xFF282C30; colSpecular = 0xFF383C40;
            colInk = 0xFFF7F7F7; colSecondary = 0xFFA5A6A5;
            colAccent = 0xFFFF5918; colAccentInk = 0xFFFFFFFF; colOk = 0xFF31D77B;
            colSky = 0xFF42B6FF; colAmber = 0xFFFFBE31; colRose = 0xFFFF4942;
            colArt[0] = 0xFFFF5918; colArt[1] = 0xFF31D77B; colArt[2] = 0xFF42B6FF;
        } else if (!coolTone && !monoMode) {
            // A2 Warm Paper
            themeName = "Warm Paper";
            colBg = 0xFFF7F3EC; colS1 = 0xFFEFEBE7; colS2 = 0xFFFFFFFF;
            colPressed = 0xFFE5DFD7; colHairline = 0xFFD6D3CE; colSpecular = 0xFFFFFFFF;
            colInk = 0xFF181818; colSecondary = 0xFF525552;
            colAccent = 0xFFD94612; colAccentInk = 0xFFFFFFFF; colOk = 0xFF0F8A47;
            colSky = 0xFF0869AD; colAmber = 0xFF945500; colRose = 0xFFC62821;
            colArt[0] = 0xFFF59E0B; colArt[1] = 0xFFFB7185; colArt[2] = 0xFF38BDF8;
        } else if (!coolTone && darkMode) {
            // A3 Carbon Monolith
            themeName = "Carbon Monolith";
            colBg = 0xFF000000; colS1 = 0xFF141416; colS2 = 0xFF202024;
            colPressed = 0xFF2C2C32; colHairline = 0xFF2C2C30; colSpecular = 0xFF3E3E44;
            colInk = 0xFFF5F5F5; colSecondary = 0xFFA1A1AA;
            colAccent = 0xFFF5F5F5; colAccentInk = 0xFF0A0A0C; colOk = 0xFFFF5918;
            colSky = 0xFFA1A1AA; colAmber = 0xFFD4D4D8; colRose = 0xFFA1A1AA;
            colArt[0] = 0xFFFFFFFF; colArt[1] = 0xFFA1A1AA; colArt[2] = 0xFF52525B;
        } else if (!coolTone) {
            // A4 E-Ink Paper
            themeName = "E-Ink Paper";
            colBg = 0xFFF4F1EA; colS1 = 0xFFE8E4DC; colS2 = 0xFFFFFEFA;
            colPressed = 0xFFDDD8CE; colHairline = 0xFFCCC7BC; colSpecular = 0xFFFFFFFF;
            colInk = 0xFF181818; colSecondary = 0xFF57534E;
            colAccent = 0xFF181818; colAccentInk = 0xFFF4F1EA; colOk = 0xFF181818;
            colSky = 0xFF57534E; colAmber = 0xFF57534E; colRose = 0xFF57534E;
            colArt[0] = 0xFF181818; colArt[1] = 0xFF71717A; colArt[2] = 0xFFA1A1AA;
        } else if (!monoMode && darkMode) {
            // B1 Midnight Silk
            themeName = "Midnight Silk";
            colBg = 0xFF0B1020; colS1 = 0xFF141E34; colS2 = 0xFF202E4C;
            colPressed = 0xFF2B3D63; colHairline = 0xFF2A3B5E; colSpecular = 0xFF3C5280;
            colInk = 0xFFF1F5F9; colSecondary = 0xFF94A3B8;
            colAccent = 0xFF2DD4BF; colAccentInk = 0xFF06201D; colOk = 0xFF34D399;
            colSky = 0xFF38BDF8; colAmber = 0xFF818CF8; colRose = 0xFFFB7185;
            colArt[0] = 0xFF38BDF8; colArt[1] = 0xFF2DD4BF; colArt[2] = 0xFF818CF8;
        } else if (!monoMode) {
            // B2 Cloud Mint
            themeName = "Cloud Mint";
            colBg = 0xFFF3F7F6; colS1 = 0xFFE5EFEC; colS2 = 0xFFFFFFFF;
            colPressed = 0xFFD7E5E1; colHairline = 0xFFC8DCD6; colSpecular = 0xFFFFFFFF;
            colInk = 0xFF0F172A; colSecondary = 0xFF475569;
            colAccent = 0xFF0D9488; colAccentInk = 0xFFFFFFFF; colOk = 0xFF059669;
            colSky = 0xFF0284C7; colAmber = 0xFF7C3AED; colRose = 0xFFE11D48;
            colArt[0] = 0xFF14B8A6; colArt[1] = 0xFF38BDF8; colArt[2] = 0xFFA78BFA;
        } else if (darkMode) {
            // B3 Graphite Studio
            themeName = "Graphite Studio";
            colBg = 0xFF121316; colS1 = 0xFF1C1E23; colS2 = 0xFF282B33;
            colPressed = 0xFF343842; colHairline = 0xFF323640; colSpecular = 0xFF454A57;
            colInk = 0xFFF1F5F9; colSecondary = 0xFF94A3B8;
            colAccent = 0xFFE2E6EE; colAccentInk = 0xFF121316; colOk = 0xFFCBD5E1;
            colSky = 0xFF94A3B8; colAmber = 0xFFCBD5E1; colRose = 0xFF94A3B8;
            colArt[0] = 0xFFE2E8F0; colArt[1] = 0xFF94A3B8; colArt[2] = 0xFF475569;
        } else {
            // B4 Chalk Studio
            themeName = "Chalk Studio";
            colBg = 0xFFF2F4F7; colS1 = 0xFFE8ECF2; colS2 = 0xFFFFFFFF;
            colPressed = 0xFFDCE2EC; colHairline = 0xFFCBD5E1; colSpecular = 0xFFFFFFFF;
            colInk = 0xFF0F172A; colSecondary = 0xFF475569;
            colAccent = 0xFF0F172A; colAccentInk = 0xFFFFFFFF; colOk = 0xFF334155;
            colSky = 0xFF475569; colAmber = 0xFF475569; colRose = 0xFF475569;
            colArt[0] = 0xFF0F172A; colArt[1] = 0xFF64748B; colArt[2] = 0xFF94A3B8;
        }
    }

    private static boolean isValidArt(String a) {
        return "waves".equals(a) || "contour".equals(a) || "horizon".equals(a)
                || "dots".equals(a) || "clean".equals(a);
    }

    @SuppressWarnings("deprecation")
    private void applySystemBarAppearance() {
        Window w = getWindow();
        if (w == null) return;
        try {
            w.getDecorView();
            w.setStatusBarColor(colBg);
            w.setNavigationBarColor(colBg);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    c.setSystemBarsAppearance(darkMode ? 0 : mask, mask);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void showStylePicker() {
        dismissDialog();
        String toneStr = coolTone ? "cool" : "warm";
        String colorStr = monoMode ? "mono" : "color";
        String[] items = new String[] {
            (monoMode ? "\uD83C\uDFA8 Switch to Color" : "\u25D0 Switch to Monochrome"),
            (coolTone ? "\uD83D\uDD25 Switch to Warm Tone" : "\u2744\uFE0F Switch to Cool Tone"),
            (artMark("waves") + "\u2728 Backdrop: Waves"),
            (artMark("contour") + "\u3030\uFE0F Backdrop: Isotherm"),
            (artMark("horizon") + "\uD83C\uDF05 Backdrop: Horizon"),
            (artMark("dots") + "\u28FF Backdrop: Dots"),
            (artMark("clean") + "\u25FB\uFE0F Backdrop: Clean")
        };
        activeDialog = new AlertDialog.Builder(this)
                .setTitle(themeName + " \u00B7 " + artLabel(artMode))
                .setItems(items, (d, which) -> {
                    activeDialog = null;
                    String nextTone = toneStr;
                    String nextColor = colorStr;
                    String nextArt = artMode;
                    if (which == 0) nextColor = monoMode ? "color" : "mono";
                    else if (which == 1) nextTone = coolTone ? "warm" : "cool";
                    else if (which == 2) nextArt = "waves";
                    else if (which == 3) nextArt = "contour";
                    else if (which == 4) nextArt = "horizon";
                    else if (which == 5) nextArt = "dots";
                    else if (which == 6) nextArt = "clean";
                    String next = nextTone + ":" + nextColor + ":" + nextArt;
                    saveStyleKey(next);
                    recreate();
                })
                .show();
    }

    private String artMark(String mode) {
        return mode.equals(artMode) ? "\u2713 " : "   ";
    }

    private static String artLabel(String mode) {
        if ("contour".equals(mode)) return "Isotherm";
        if ("horizon".equals(mode)) return "Horizon";
        if ("dots".equals(mode)) return "Dots";
        if ("clean".equals(mode)) return "Clean";
        return "Waves";
    }

    private void attachPressFeedback(View v) {
        v.setOnTouchListener((view, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
            return false;
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!readStyleKey().equals(activeStyleKey)) {
            recreate();
            return;
        }
        resumed = true;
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
        updateHeaderAndStatus();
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
        iconCache.evictAll();
        if (pkgReceiverRegistered) {
            pkgReceiverRegistered = false;
            try { unregisterReceiver(pkgReceiver); } catch (Throwable ignored) {}
        }
        if (themeReceiverRegistered) {
            themeReceiverRegistered = false;
            try { unregisterReceiver(themeReceiver); } catch (Throwable ignored) {}
        }
        if (styleObserver != null) {
            try { getContentResolver().unregisterContentObserver(styleObserver); } catch (Throwable ignored) {}
            styleObserver = null;
        }
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            statusExpanded = false;
            if (statusDetailsBox != null) statusDetailsBox.setVisibility(View.GONE);
            if (statusChevron != null) statusChevron.setText("\u25BE");
            dismissDialog();
            timeFmt = null;
            dateFmt = null;
            iconCache.evictAll();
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
        } else if (statusExpanded) {
            statusExpanded = false;
            statusDetailsBox.setVisibility(View.GONE);
            statusChevron.setText("\u25BE");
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
            isPinned ? "Unpin from top" : "\u2B50 Pin to top",
            "App info"
        };
        activeDialog = new AlertDialog.Builder(this)
                .setTitle(entry.shortLabel)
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

    private void showDiagnosticsDialog() {
        dismissDialog();
        updateHeaderAndStatus();
        activeDialog = new AlertDialog.Builder(this)
                .setTitle("CarnotOS Diagnostics")
                .setMessage(lastDiagSummary)
                .setPositiveButton("Close", null)
                .show();
    }

    private void loadApps() {
        PackageManager pm = getPackageManager();
        if (pm == null) return;
        Intent query = new Intent(Intent.ACTION_MAIN);
        query.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(query, 0);

        boolean hasFiles = false, hasSettings = false, hasGallery = false, hasMsgs = false, hasPhone = false;
        if (infos != null) {
            for (ResolveInfo ri : infos) {
                if (ri == null || ri.activityInfo == null) continue;
                String p = ri.activityInfo.packageName;
                if ("org.carnot.files".equals(p)) hasFiles = true;
                else if ("org.carnot.settings".equals(p)) hasSettings = true;
                else if ("org.carnot.gallery".equals(p)) hasGallery = true;
                else if ("org.carnot.messages".equals(p)) hasMsgs = true;
                else if ("org.carnot.phone".equals(p)) hasPhone = true;
            }
        }

        allApps.clear();
        String selfPkg = getPackageName();
        if (infos != null) {
            for (ResolveInfo ri : infos) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (selfPkg.equals(pkg)) continue;
                // Hide redundant stock Material 3 twins when Carnot equivalent is installed
                if (hasFiles && ("com.android.documentsui".equals(pkg) || "com.google.android.documentsui".equals(pkg))) continue;
                if (hasSettings && "com.android.settings".equals(pkg)) continue;
                if (hasGallery && ("com.android.gallery3d".equals(pkg) || "com.google.android.apps.photosgo".equals(pkg))) continue;
                if (hasMsgs && ("com.android.messaging".equals(pkg) || "com.android.mms".equals(pkg))) continue;
                if (hasPhone && ("com.android.dialer".equals(pkg) || "com.android.contacts".equals(pkg))) continue;
                if ("com.android.quicksearchbox".equals(pkg) || "com.android.stk".equals(pkg)) continue;
                CharSequence cs = ri.loadLabel(pm);
                String label = (cs != null && cs.length() > 0) ? cs.toString().trim() : pkg;
                String shortLbl = shortenLabel(pkg, label);
                allApps.add(new AppEntry(label, shortLbl, pkg, ri.activityInfo.name));
            }
        }
        sortAndRefresh();
        rebuildDock();
        if (resumed) updateHeaderAndStatus();
    }

    private static String shortenLabel(String pkg, String label) {
        if ("org.carnot.sysui".equals(pkg)) return "Controls";
        if ("org.carnot.calc".equals(pkg)) return "Calc";
        if ("org.carnot.clock".equals(pkg)) return "Clock";
        if ("org.carnot.files".equals(pkg)) return "Files";
        if ("org.carnot.settings".equals(pkg)) return "Settings";
        if ("org.carnot.gallery".equals(pkg)) return "Photos";
        if ("org.carnot.messages".equals(pkg)) return "Messages";
        if ("org.carnot.phone".equals(pkg)) return "Phone";
        if ("org.carnot.nativeshell".equals(pkg)) return "Native";
        if (label.startsWith("Carnot ") && label.length() > 7) {
            return label.substring(7).trim();
        }
        return label;
    }

    private void sortAndRefresh() {
        Collections.sort(allApps, (a, b) -> {
            boolean ap = pinnedPkgs.contains(a.pkg);
            boolean bp = pinnedPkgs.contains(b.pkg);
            if (ap != bp) return ap ? -1 : 1;
            return a.shortLabel.compareToIgnoreCase(b.shortLabel);
        });
        String q = (filterInput != null && filterInput.getText() != null)
                ? filterInput.getText().toString() : "";
        applyFilter(q);
    }

    private void rebuildDock() {
        if (dockRow == null) return;
        dockRow.removeAllViews();

        addDockTile("\uD83D\uDCDE", "Call", colOk, () -> launchDockMatch(
                new String[]{"org.carnot.phone", "dialer", "telecom", "phone"}, new Intent(Intent.ACTION_DIAL)));
        addDockTile("\uD83D\uDCAC", "Chat", colSky, () -> launchDockMatch(
                new String[]{"org.carnot.messages", "messaging", "mms", "messages", "sms", "whatsapp"},
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING)));
        addDockTile("\uD83D\uDCF7", "Camera", colAccent, () -> launchDockMatch(
                new String[]{"camera", "aperture"}, new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)));
        addDockTile("\u2699\uFE0F", "Settings", colSecondary, () -> launchDockMatch(
                new String[]{"org.carnot.settings", "com.android.settings"}, new Intent(Settings.ACTION_SETTINGS)));
    }

    private void addDockTile(String emoji, String label, int toneColor, Runnable action) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        tile.setPadding(dp(4), dp(2), dp(4), dp(2));

        int bg = monoMode ? withAlpha(colS2, 0xEC) : tintSurface(toneColor);
        int border = monoMode ? colHairline : tintStroke(toneColor);
        TextView badge = new TextView(this);
        badge.setText(emoji);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 23);
        badge.setGravity(Gravity.CENTER);
        badge.setDuplicateParentStateEnabled(true);
        badge.setBackground(new SurfaceDrawable(bg, colPressed, border, colSpecular, dp(16)));
        applyMonoLayer(badge);
        tile.addView(badge, new LinearLayout.LayoutParams(dp(52), dp(52)));

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(colSecondary);
        lbl.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        lbl.setGravity(Gravity.CENTER);
        lbl.setSingleLine(true);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lLp.topMargin = dp(4);
        tile.addView(lbl, lLp);

        attachPressFeedback(tile);
        tile.setOnClickListener(v -> action.run());
        dockRow.addView(tile, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.0f));
    }

    private void launchDockMatch(String[] keywords, Intent fallback) {
        for (String kw : keywords) {
            AppEntry match = findByKeyword(kw);
            if (match != null) {
                launchApp(match);
                return;
            }
        }
        try {
            fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(fallback);
        } catch (Throwable ignored) {}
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
        if (panel != null) {
            launchApp(panel);
            return;
        }
        try {
            Intent i = new Intent(Settings.ACTION_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {}
    }

    private void updateHeaderAndStatus() {
        if (timeFmt == null) timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        if (dateFmt == null) dateFmt = new SimpleDateFormat("EEE, d MMM", Locale.getDefault());

        Date now = new Date();
        clockView.setText(timeFmt.format(now));
        dateView.setText(dateFmt.format(now));

        int battPct = -1;
        try {
            BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
            if (bm != null) battPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        } catch (Throwable ignored) {}
        battPill.setText("\uD83D\uDD0B " + (battPct >= 0 ? (battPct + "%") : "--"));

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

        int freePct = (totalKb > 0) ? (int) Math.max(0, Math.min(100, (availKb * 100L) / totalKb)) : 50;
        String mood;
        int dotColor;
        if (freePct >= 35) {
            mood = "Smooth";
            dotColor = colOk;
        } else if (freePct >= 20) {
            mood = "Steady";
            dotColor = colAmber;
        } else {
            mood = "Busy";
            dotColor = colRose;
        }
        statusDot.setDotColor(dotColor);
        statusLabel.setText("\u26A1 " + mood + " \u00B7 " + freePct + "% Free");

        float usedFrac = (totalKb > 0) ? Math.max(0.05f, Math.min(1f, 1f - ((float) availKb / totalKb))) : 0.4f;
        memBarView.setProgress(usedFrac, dotColor);
        statusDetailsText.setText(String.format(Locale.US,
                "%.1f GB free of %.1f GB  \u00B7  Hold for diagnostics",
                availKb / 1048576f, totalKb / 1048576f));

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
        long swapUsedMb = Math.max(0L, (swapTotalKb - swapFreeKb) / 1024);
        lastDiagSummary = String.format(Locale.US,
                "Theme: %s (%s)\n" +
                "RAM Free: %d / %d MB (%d%%)\n" +
                "ZRAM Used: %d MB  |  PSI: %s%%\n" +
                "carnot-memd: %s KB  |  Frozen: %s\n" +
                "Cool ops: %s  |  Reclaimed: %s MB\n" +
                "SysUI DRAM: %s  |  GMS: %s  |  FG Boost: %s",
                themeName, activeStyleKey,
                availKb / 1024, totalKb / 1024, freePct,
                swapUsedMb, psiSome, memdRss, frozen, coldOps, reclaimed,
                fmtKb(sysuiDramKb), fmtKb(gmsDramKb), fgBoosted);
    }

    private Bitmap loadAppIcon(String pkg) {
        Bitmap cached = iconCache.get(pkg);
        if (cached != null && !cached.isRecycled()) return cached;
        try {
            Drawable d = getPackageManager().getApplicationIcon(pkg);
            if (d == null) return null;
            Bitmap bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            Path clip = new Path();
            float r = ICON_PX * 0.24f;
            clip.addRoundRect(new RectF(0, 0, ICON_PX, ICON_PX), r, r, Path.Direction.CW);
            c.clipPath(clip);
            d.setBounds(0, 0, ICON_PX, ICON_PX);
            d.draw(c);
            iconCache.put(pkg, bmp);
            return bmp;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String builtinEmojiFor(String pkg) {
        if ("org.carnot.calc".equals(pkg)) return "\uD83E\uDDEE";
        if ("org.carnot.clock".equals(pkg)) return "\uD83D\uDD52";
        if ("org.carnot.files".equals(pkg)) return "\uD83D\uDCC1";
        if ("org.carnot.sysui".equals(pkg)) return "\uD83C\uDF9B\uFE0F";
        if ("org.carnot.settings".equals(pkg)) return "\u2699\uFE0F";
        if ("org.carnot.gallery".equals(pkg)) return "\uD83D\uDDBC\uFE0F";
        if ("org.carnot.messages".equals(pkg)) return "\uD83D\uDCAC";
        if ("org.carnot.phone".equals(pkg)) return "\uD83D\uDCDE";
        if ("org.carnot.nativeshell".equals(pkg)) return "\u26A1";
        return null;
    }

    private int builtinToneFor(String pkg) {
        if ("org.carnot.calc".equals(pkg)) return colAccent;
        if ("org.carnot.clock".equals(pkg)) return colAmber;
        if ("org.carnot.files".equals(pkg)) return colSky;
        if ("org.carnot.sysui".equals(pkg)) return colOk;
        if ("org.carnot.settings".equals(pkg)) return colSecondary;
        if ("org.carnot.gallery".equals(pkg)) return colRose;
        if ("org.carnot.messages".equals(pkg)) return colSky;
        if ("org.carnot.phone".equals(pkg)) return colOk;
        return colOk;
    }

    private void applyMonoLayer(View v) {
        if (monoMode && monoLayerPaint != null) {
            v.setLayerType(View.LAYER_TYPE_SOFTWARE, monoLayerPaint);
        }
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private int tintSurface(int tone) {
        int base = colS2;
        int w = darkMode ? 24 : 14;
        int r = (Color.red(tone) * w + Color.red(base) * (100 - w)) / 100;
        int g = (Color.green(tone) * w + Color.green(base) * (100 - w)) / 100;
        int b = (Color.blue(tone) * w + Color.blue(base) * (100 - w)) / 100;
        return Color.argb(0xEE, r & 0xF8, g & 0xFC, b & 0xF8);
    }

    private int tintStroke(int tone) {
        int base = colHairline;
        int w = darkMode ? 42 : 30;
        int r = (Color.red(tone) * w + Color.red(base) * (100 - w)) / 100;
        int g = (Color.green(tone) * w + Color.green(base) * (100 - w)) / 100;
        int b = (Color.blue(tone) * w + Color.blue(base) * (100 - w)) / 100;
        return Color.rgb(r & 0xF8, g & 0xFC, b & 0xF8);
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

    private static final class CellHolder {
        final ImageView iconImg;
        final TextView emojiBadge;
        final TextView label;

        CellHolder(ImageView iconImg, TextView emojiBadge, TextView label) {
            this.iconImg = iconImg;
            this.emojiBadge = emojiBadge;
            this.label = label;
        }
    }

    private final class AppGridAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleApps.size(); }
        @Override public Object getItem(int pos) { return visibleApps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            LinearLayout cell;
            CellHolder h;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof CellHolder) {
                cell = (LinearLayout) convertView;
                h = (CellHolder) cell.getTag();
            } else {
                cell = new LinearLayout(CarnotLauncherActivity.this);
                cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER_HORIZONTAL);
                cell.setPadding(dp(2), dp(4), dp(2), dp(4));

                int boxSz = dp(56);
                ImageView img = new ImageView(CarnotLauncherActivity.this);
                img.setScaleType(ImageView.ScaleType.FIT_CENTER);
                img.setPadding(dp(6), dp(6), dp(6), dp(6));
                img.setDuplicateParentStateEnabled(true);
                img.setBackground(new SurfaceDrawable(withAlpha(colS2, 0xEE), colPressed, colHairline, colSpecular, dp(18)));
                img.setColorFilter(monoMode ? monoFilter : null);
                cell.addView(img, new LinearLayout.LayoutParams(boxSz, boxSz));

                TextView emoji = new TextView(CarnotLauncherActivity.this);
                emoji.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
                emoji.setGravity(Gravity.CENTER);
                emoji.setDuplicateParentStateEnabled(true);
                applyMonoLayer(emoji);
                cell.addView(emoji, new LinearLayout.LayoutParams(boxSz, boxSz));

                TextView tv = new TextView(CarnotLauncherActivity.this);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                tv.setGravity(Gravity.CENTER);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                tLp.topMargin = dp(5);
                cell.addView(tv, tLp);

                h = new CellHolder(img, emoji, tv);
                cell.setTag(h);
            }

            AppEntry e = visibleApps.get(pos);
            String builtinEmoji = builtinEmojiFor(e.pkg);
            if (builtinEmoji != null) {
                h.iconImg.setVisibility(View.GONE);
                h.emojiBadge.setVisibility(View.VISIBLE);
                h.emojiBadge.setText(builtinEmoji);
                if (monoMode) {
                    h.emojiBadge.setBackground(new SurfaceDrawable(
                            withAlpha(colS2, 0xEE), colPressed, colHairline, colSpecular, dp(18)));
                } else {
                    int tone = builtinToneFor(e.pkg);
                    h.emojiBadge.setBackground(new SurfaceDrawable(
                            tintSurface(tone), colPressed, tintStroke(tone), colSpecular, dp(18)));
                }
            } else {
                Bitmap bmp = loadAppIcon(e.pkg);
                if (bmp != null) {
                    h.emojiBadge.setVisibility(View.GONE);
                    h.iconImg.setVisibility(View.VISIBLE);
                    h.iconImg.setImageBitmap(bmp);
                } else {
                    h.iconImg.setVisibility(View.GONE);
                    h.emojiBadge.setVisibility(View.VISIBLE);
                    h.emojiBadge.setText(e.shortLabel.isEmpty() ? "?" : e.shortLabel.substring(0, 1).toUpperCase(Locale.ROOT));
                    h.emojiBadge.setTextColor(colInk);
                    h.emojiBadge.setBackground(new SurfaceDrawable(
                            withAlpha(colS2, 0xEE), colPressed, colHairline, colSpecular, dp(18)));
                }
            }

            boolean pinned = pinnedPkgs.contains(e.pkg);
            h.label.setText(pinned ? ("\u2B50 " + e.shortLabel) : e.shortLabel);
            h.label.setTextColor(pinned ? colAccent : colInk);
            return cell;
        }
    }

    /**
     * 0-FPS 64K-style procedural Canvas backdrop (Waves, Isotherm, Horizon, Dots, Clean).
     * Renders once inside onDraw() using Paint.DITHER_FLAG with zero timers, zero retained
     * bitmaps, and 0.0% idle CPU.
     */
    private final class CarnotArtView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Path path = new Path();

        CarnotArtView(Context ctx) {
            super(ctx);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            c.drawColor(colBg);
            if ("clean".equals(artMode)) return;

            float d = getResources().getDisplayMetrics().density;
            if ("waves".equals(artMode)) {
                drawWaves(c, w, h, d);
            } else if ("contour".equals(artMode)) {
                drawIsotherm(c, w, h, d);
            } else if ("horizon".equals(artMode)) {
                drawHorizon(c, w, h, d);
            } else if ("dots".equals(artMode)) {
                drawDots(c, w, h, d);
            }
        }

        private void drawWaves(Canvas c, int w, int h, float d) {
            // Subtle upper atmospheric wash
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0, 0, w * 0.7f, h * 0.45f,
                    withAlpha(colArt[0], darkMode ? 0x22 : 0x1A),
                    withAlpha(colArt[0], 0), Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h * 0.5f, paint);
            paint.setShader(null);

            float[] yBase = {0.56f, 0.68f, 0.79f};
            float[] amp = {0.048f, 0.042f, 0.036f};
            float[] freq = {2.1f, 2.7f, 1.8f};
            float[] phase = {0.4f, 1.8f, 3.3f};
            int[] fillA = darkMode ? new int[]{0x2C, 0x24, 0x20} : new int[]{0x26, 0x20, 0x1C};
            int[] lineA = darkMode ? new int[]{0x78, 0x62, 0x54} : new int[]{0x66, 0x54, 0x48};

            int steps = 36;
            for (int k = 0; k < 3; k++) {
                float yb = h * yBase[k];
                float am = h * amp[k];
                path.reset();
                for (int i = 0; i <= steps; i++) {
                    float t = (float) i / steps;
                    float x = t * w;
                    float y = yb + (float) (Math.sin(t * Math.PI * freq[k] + phase[k]) * am
                            + Math.cos(t * Math.PI * (freq[k] * 1.7f) - phase[k]) * (am * 0.35f));
                    if (i == 0) path.moveTo(x, y);
                    else path.lineTo(x, y);
                }
                // Crest line
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.25f * d);
                paint.setShader(null);
                paint.setColor(withAlpha(colArt[k], lineA[k]));
                c.drawPath(path, paint);

                // Downward silk ribbon gradient fill
                path.lineTo(w, h);
                path.lineTo(0, h);
                path.close();
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(new LinearGradient(0, yb - am, 0, h,
                        withAlpha(colArt[k], fillA[k]),
                        withAlpha(colArt[k], 0), Shader.TileMode.CLAMP));
                c.drawPath(path, paint);
                paint.setShader(null);
            }
        }

        private void drawIsotherm(Canvas c, int w, int h, float d) {
            // Subtle upper-right thermodynamic glow
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new RadialGradient(w * 0.85f, h * 0.14f, w * 0.85f,
                    withAlpha(colArt[0], darkMode ? 0x1E : 0x16),
                    withAlpha(colArt[0], 0), Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(null);

            // Carnot P-V hyperbolic isotherms: y = h * (offset + C / (x/w + k))
            paint.setStyle(Paint.Style.STROKE);
            int steps = 40;
            for (int n = 0; n < 10; n++) {
                float cVal = 0.045f + n * 0.055f;
                float yShift = -0.06f + n * 0.032f;
                int col = colArt[n % 3];
                int alpha = darkMode ? (0x54 - n * 3) : (0x46 - n * 3);
                paint.setColor(withAlpha(col, Math.max(0x18, alpha)));
                paint.setStrokeWidth((n % 3 == 0 ? 1.35f : 0.9f) * d);

                path.reset();
                for (int i = 0; i <= steps; i++) {
                    float u = (float) i / steps;
                    float x = u * w;
                    float y = h * (yShift + cVal / (u + 0.22f));
                    if (i == 0) path.moveTo(x, y);
                    else path.lineTo(x, y);
                }
                c.drawPath(path, paint);
            }

            // 2 steep Carnot adiabatic cross-curves (P * V^gamma = const)
            paint.setStrokeWidth(1.1f * d);
            for (int m = 0; m < 2; m++) {
                float cAd = 0.09f + m * 0.14f;
                paint.setColor(withAlpha(colArt[1], darkMode ? 0x3C : 0x32));
                path.reset();
                for (int i = 0; i <= steps; i++) {
                    float u = (float) i / steps;
                    float x = u * w;
                    float y = h * (0.12f + cAd / (float) Math.pow(u + 0.28f, 1.45));
                    if (i == 0) path.moveTo(x, y);
                    else path.lineTo(x, y);
                }
                c.drawPath(path, paint);
            }
        }

        private void drawHorizon(Canvas c, int w, int h, float d) {
            float cx = w * 0.84f;
            float cy = h * 0.16f;
            float maxR = w * 1.05f;

            // Layered atmospheric radial glow
            paint.setStyle(Paint.Style.FILL);
            int[] stops = {
                withAlpha(colArt[0], darkMode ? 0x42 : 0x36),
                withAlpha(colArt[1], darkMode ? 0x24 : 0x1E),
                withAlpha(colArt[2], darkMode ? 0x12 : 0x0E),
                withAlpha(colArt[2], 0)
            };
            float[] pos = {0f, 0.34f, 0.68f, 1f};
            paint.setShader(new RadialGradient(cx, cy, maxR, stops, pos, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(null);

            // Thin concentric orbital arcs
            paint.setStyle(Paint.Style.STROKE);
            float[] radii = {0.16f, 0.28f, 0.42f, 0.58f, 0.76f, 0.96f};
            for (int i = 0; i < radii.length; i++) {
                int alpha = darkMode ? (0x52 - i * 6) : (0x44 - i * 5);
                paint.setColor(withAlpha(colArt[i % 3], Math.max(0x16, alpha)));
                paint.setStrokeWidth((i == 0 ? 1.4f : 0.95f) * d);
                c.drawCircle(cx, cy, w * radii[i], paint);
            }

            // Soft lower horizon rule + mist wash
            float hy = h * 0.72f;
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(0, hy, 0, h,
                    withAlpha(colArt[2], darkMode ? 0x1E : 0x16),
                    withAlpha(colArt[2], 0), Shader.TileMode.CLAMP));
            c.drawRect(0, hy, w, h, paint);
            paint.setShader(null);

            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1f * d);
            paint.setColor(withAlpha(colArt[1], darkMode ? 0x44 : 0x36));
            c.drawLine(0, hy, w, hy, paint);
        }

        private void drawDots(Canvas c, int w, int h, float d) {
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            float step = 18f * d;
            float f1x = w * 0.80f, f1y = h * 0.18f;
            float f2x = w * 0.18f, f2y = h * 0.78f;
            float invDiag = 1f / (float) Math.hypot(w, h);

            for (float y = step * 0.5f; y < h; y += step) {
                for (float x = step * 0.5f; x < w; x += step) {
                    float d1 = (float) Math.hypot(x - f1x, y - f1y) * invDiag;
                    float d2 = (float) Math.hypot(x - f2x, y - f2y) * invDiag;
                    float wave = 0.5f + 0.5f * (float) Math.cos(d1 * 14f);
                    float field = (float) Math.exp(-d1 * 2.1f) * (0.55f + 0.45f * wave)
                            + 0.75f * (float) Math.exp(-d2 * 2.5f);
                    if (field < 0.08f) continue;
                    float clamped = Math.min(1f, field);
                    float r = (0.7f + 1.8f * clamped) * d;
                    int idx = (d1 < d2) ? (wave > 0.55f ? 0 : 1) : 2;
                    int maxA = darkMode ? 0x62 : 0x54;
                    int alpha = (int) (0x14 + clamped * (maxA - 0x14));
                    paint.setColor(withAlpha(colArt[idx], alpha));
                    c.drawCircle(x, y, r, paint);
                }
            }
        }
    }

    /** Crisp 1 px hairline + 1 px top specular rounded surface with 0 ms pressed state. */
    private static final class SurfaceDrawable extends Drawable {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint specPaint = new Paint();
        private final RectF rf = new RectF();
        private final int normalCol;
        private final int pressedCol;
        private final float radius;
        private boolean pressed = false;

        SurfaceDrawable(int normalCol, int pressedCol, int hairlineCol, int specCol, float radius) {
            this.normalCol = normalCol;
            this.pressedCol = pressedCol;
            this.radius = radius;
            fillPaint.setColor(normalCol);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1f);
            strokePaint.setColor(hairlineCol);
            specPaint.setStrokeWidth(1f);
            specPaint.setColor(specCol);
        }

        @Override
        public boolean isStateful() {
            return normalCol != pressedCol;
        }

        @Override
        protected boolean onStateChange(int[] state) {
            boolean p = false;
            for (int s : state) {
                if (s == android.R.attr.state_pressed) {
                    p = true;
                    break;
                }
            }
            if (p != pressed) {
                pressed = p;
                fillPaint.setColor(pressed ? pressedCol : normalCol);
                invalidateSelf();
                return true;
            }
            return false;
        }

        @Override
        public void draw(Canvas c) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            rf.set(b.left + 0.5f, b.top + 0.5f, b.right - 0.5f, b.bottom - 0.5f);
            float r = Math.min(radius, Math.min(rf.width(), rf.height()) * 0.5f);
            c.drawRoundRect(rf, r, r, fillPaint);
            c.drawRoundRect(rf, r, r, strokePaint);
            float sx0 = rf.left + r;
            float sx1 = rf.right - r;
            if (sx1 > sx0 + 2f) {
                c.drawLine(sx0, rf.top + 1f, sx1, rf.top + 1f, specPaint);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    private static final class DotView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DotView(Context ctx) {
            super(ctx);
            paint.setColor(0xFF31D77B);
        }

        void setDotColor(int c) {
            paint.setColor(c);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            float r = Math.min(getWidth(), getHeight()) * 0.5f;
            c.drawCircle(getWidth() * 0.5f, getHeight() * 0.5f, r, paint);
        }
    }

    private final class MemoryBarView extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private float frac = 0.4f;

        MemoryBarView(Context ctx) {
            super(ctx);
            trackPaint.setColor(colHairline);
            fillPaint.setColor(colOk);
        }

        void setProgress(float usedFrac, int color) {
            frac = usedFrac;
            fillPaint.setColor(color);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float r = h * 0.5f;
            rf.set(0, 0, w, h);
            c.drawRoundRect(rf, r, r, trackPaint);
            rf.set(0, 0, Math.max(h, w * frac), h);
            c.drawRoundRect(rf, r, r, fillPaint);
        }
    }

    /** Procedural vector Control Center sliders icon (0 B bitmap RAM). */
    private final class SlidersButton extends View {
        private final Paint railPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SlidersButton(Context ctx) {
            super(ctx);
            railPaint.setColor(colInk);
            railPaint.setStrokeWidth(dp(2));
            railPaint.setStrokeCap(Paint.Cap.ROUND);
            knobPaint.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float x0 = w * 0.26f, x1 = w * 0.74f;
            float y1 = h * 0.34f, y2 = h * 0.50f, y3 = h * 0.66f;
            float kr = w * 0.078f;
            c.drawLine(x0, y1, x1, y1, railPaint);
            c.drawLine(x0, y2, x1, y2, railPaint);
            c.drawLine(x0, y3, x1, y3, railPaint);
            knobPaint.setColor(colInk);
            c.drawCircle(x0 + (x1 - x0) * 0.28f, y1, kr, knobPaint);
            knobPaint.setColor(colAccent);
            c.drawCircle(x0 + (x1 - x0) * 0.72f, y2, kr * 1.15f, knobPaint);
            knobPaint.setColor(colInk);
            c.drawCircle(x0 + (x1 - x0) * 0.42f, y3, kr, knobPaint);
        }
    }
}
