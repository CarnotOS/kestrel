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
import android.graphics.drawable.AdaptiveIconDrawable;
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
import android.text.TextPaint;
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
import java.util.Map;
import java.util.Set;

/**
 * CarnotLauncherActivity (CarnotOS Kestrel v1.4):
 * Ultra-lean 8-theme visual-first Home Shell (~28 total Views, <= 34 KiB APK).
 * Single-View Canvas AppTileView grid cells + single-View DockBarView + single-View
 * StatusPillView + 0-FPS 64K procedural CarnotArtView backdrop + 64x64 bounded icon
 * cache (< 450 KiB max, RGB_565 for opaque icons) with aggressive onStop/onTrimMemory
 * bitmap recycling and Shader/Path release.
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
    private static final int ICON_PX = 64;
    private static final int MAX_CACHED_ICONS = 28; // <= 28 * 8-16 KiB = < 450 KiB max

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

    private int colBg, colS1, colS2, colPressed, colHairline, colSpecular;
    private int colInk, colSecondary, colAccent, colAccentInk, colOk, colSky, colAmber, colRose;
    private final int[] colArt = new int[3];
    private ColorMatrixColorFilter monoFilter;
    private Paint monoLayerPaint;

    // Shared Paints for single-View Canvas tiles (zero per-cell Paint/Drawable allocations)
    private final Paint tileFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tileStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tileSpecPaint = new Paint();
    private final Paint tileBmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint tileEmojiPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tileLabelPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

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
                recycleIconCache();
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

    private CarnotArtView artView;
    private TextView clockView;
    private TextView dateView;
    private TextView battPill;
    private StatusPillView statusPill;
    private EditText filterInput;
    private TextView clearSearchBtn;
    private GridView gridView;
    private AppGridAdapter adapter;
    private AlertDialog activeDialog;

    private boolean resumed = false;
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
        initSharedTilePaints();
        loadPins();

        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(colBg);

        // 0-FPS 64K-style procedural Canvas art backdrop
        artView = new CarnotArtView(this);
        frame.addView(artView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFocusableInTouchMode(true);
        final int padH = dp(18);
        root.setPadding(padH, dp(36), padH, dp(14));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                int top = insets.getInsets(WindowInsets.Type.statusBars()).top;
                int bot = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                v.setPadding(padH, Math.max(dp(14), top + dp(10)), padH, Math.max(dp(10), bot + dp(6)));
            }
            return insets;
        });

        int s1Glass = withAlpha(colS1, 0xE6);
        int s2Glass = withAlpha(colS2, 0xEE);

        // 1. Clean Airy Header (flat row without extra rightCluster wrapper)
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

        battPill = new TextView(this);
        battPill.setTextColor(colInk);
        battPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        battPill.setFontFeatureSettings("tnum");
        battPill.setGravity(Gravity.CENTER);
        battPill.setPadding(dp(9), dp(7), dp(9), dp(7));
        battPill.setBackground(new SurfaceDrawable(s1Glass, colPressed, colHairline, colSpecular, dp(18)));
        applyMonoLayer(battPill);
        headerRow.addView(battPill);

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
        headerRow.addView(styleBtn, sbLp);

        SlidersButton panelBtn = new SlidersButton(this);
        panelBtn.setContentDescription("Controls");
        panelBtn.setBackground(new SurfaceDrawable(s2Glass, colPressed, colHairline, colSpecular, dp(20)));
        attachPressFeedback(panelBtn);
        panelBtn.setOnClickListener(v -> openQuickPanel());
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        pbLp.leftMargin = dp(6);
        headerRow.addView(panelBtn, pbLp);

        LinearLayout.LayoutParams hrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hrLp.bottomMargin = dp(14);
        root.addView(headerRow, hrLp);

        // 2. Single-View Canvas Calm Status Pill (1 View replacing 8 nested Views!)
        statusPill = new StatusPillView(this);
        LinearLayout.LayoutParams spCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spCardLp.bottomMargin = dp(12);
        root.addView(statusPill, spCardLp);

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

        // 4. 4-Column Visual App Icon Grid (1 single-View AppTileView per cell = 4x fewer Views!)
        gridView = new GridView(this);
        gridView.setNumColumns(4);
        gridView.setHorizontalSpacing(dp(6));
        gridView.setVerticalSpacing(dp(10));
        gridView.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        gridView.setSelector(android.R.color.transparent);
        gridView.setCacheColorHint(Color.TRANSPARENT);
        gridView.setVerticalScrollBarEnabled(false);
        gridView.setClipToPadding(false);
        gridView.setPadding(0, dp(4), 0, dp(8));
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

        // 5. Single-View Canvas Bottom Visual Dock (1 View replacing 14 Views!)
        DockBarView dockBar = new DockBarView(this);
        root.addView(dockBar, new LinearLayout.LayoutParams(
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

    private void initSharedTilePaints() {
        float d = getResources().getDisplayMetrics().density;
        tileStrokePaint.setStyle(Paint.Style.STROKE);
        tileStrokePaint.setStrokeWidth(1f);
        tileSpecPaint.setStrokeWidth(1f);
        tileSpecPaint.setColor(colSpecular);
        tileBmpPaint.setColorFilter(monoMode ? monoFilter : null);
        tileEmojiPaint.setTextAlign(Paint.Align.CENTER);
        tileEmojiPaint.setTextSize(25f * d);
        tileLabelPaint.setTextAlign(Paint.Align.CENTER);
        tileLabelPaint.setTextSize(12f * d);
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

    private static final String[] THEME_NAMES = {
        "Obsidian Coral", "Warm Paper", "Carbon Monolith", "E-Ink Paper",
        "Midnight Silk", "Cloud Mint", "Graphite Studio", "Chalk Studio"
    };
    // Columns: bg, s1, s2, pressed, hairline, specular, ink, secondary, accent, accentInk, ok, sky, amber, rose, art0, art1, art2
    private static final int[][] THEMES = {
        {0xFF06070A, 0xFF101418, 0xFF181C20, 0xFF282C30, 0xFF282C30, 0xFF383C40, 0xFFF7F7F7, 0xFFA5A6A5, 0xFFFF5918, 0xFFFFFFFF, 0xFF31D77B, 0xFF42B6FF, 0xFFFFBE31, 0xFFFF4942, 0xFFFF5918, 0xFF31D77B, 0xFF42B6FF},
        {0xFFF7F3EC, 0xFFEFEBE7, 0xFFFFFFFF, 0xFFE5DFD7, 0xFFD6D3CE, 0xFFFFFFFF, 0xFF181818, 0xFF525552, 0xFFD94612, 0xFFFFFFFF, 0xFF0F8A47, 0xFF0869AD, 0xFF945500, 0xFFC62821, 0xFFF59E0B, 0xFFFB7185, 0xFF38BDF8},
        {0xFF000000, 0xFF141416, 0xFF202024, 0xFF2C2C32, 0xFF2C2C30, 0xFF3E3E44, 0xFFF5F5F5, 0xFFA1A1AA, 0xFFF5F5F5, 0xFF0A0A0C, 0xFFFF5918, 0xFFA1A1AA, 0xFFD4D4D8, 0xFFA1A1AA, 0xFFFFFFFF, 0xFFA1A1AA, 0xFF52525B},
        {0xFFF4F1EA, 0xFFE8E4DC, 0xFFFFFEFA, 0xFFDDD8CE, 0xFFCCC7BC, 0xFFFFFFFF, 0xFF181818, 0xFF57534E, 0xFF181818, 0xFFF4F1EA, 0xFF181818, 0xFF57534E, 0xFF57534E, 0xFF57534E, 0xFF181818, 0xFF71717A, 0xFFA1A1AA},
        {0xFF0B1020, 0xFF141E34, 0xFF202E4C, 0xFF2B3D63, 0xFF2A3B5E, 0xFF3C5280, 0xFFF1F5F9, 0xFF94A3B8, 0xFF2DD4BF, 0xFF06201D, 0xFF34D399, 0xFF38BDF8, 0xFF818CF8, 0xFFFB7185, 0xFF38BDF8, 0xFF2DD4BF, 0xFF818CF8},
        {0xFFF3F7F6, 0xFFE5EFEC, 0xFFFFFFFF, 0xFFD7E5E1, 0xFFC8DCD6, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569, 0xFF0D9488, 0xFFFFFFFF, 0xFF059669, 0xFF0284C7, 0xFF7C3AED, 0xFFE11D48, 0xFF14B8A6, 0xFF38BDF8, 0xFFA78BFA},
        {0xFF121316, 0xFF1C1E23, 0xFF282B33, 0xFF343842, 0xFF323640, 0xFF454A57, 0xFFF1F5F9, 0xFF94A3B8, 0xFFE2E6EE, 0xFF121316, 0xFFCBD5E1, 0xFF94A3B8, 0xFFCBD5E1, 0xFF94A3B8, 0xFFE2E8F0, 0xFF94A3B8, 0xFF475569},
        {0xFFF2F4F7, 0xFFE8ECF2, 0xFFFFFFFF, 0xFFDCE2EC, 0xFFCBD5E1, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569, 0xFF0F172A, 0xFFFFFFFF, 0xFF334155, 0xFF475569, 0xFF475569, 0xFF475569, 0xFF0F172A, 0xFF64748B, 0xFF94A3B8}
    };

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

        int idx = (coolTone ? 4 : 0) + (monoMode ? 2 : 0) + (darkMode ? 0 : 1);
        themeName = THEME_NAMES[idx];
        int[] t = THEMES[idx];
        colBg = t[0]; colS1 = t[1]; colS2 = t[2]; colPressed = t[3];
        colHairline = t[4]; colSpecular = t[5]; colInk = t[6]; colSecondary = t[7];
        colAccent = t[8]; colAccentInk = t[9]; colOk = t[10]; colSky = t[11];
        colAmber = t[12]; colRose = t[13];
        colArt[0] = t[14]; colArt[1] = t[15]; colArt[2] = t[16];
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
                    saveStyleKey(nextTone + ":" + nextColor + ":" + nextArt);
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
            } else if (adapter != null) {
                // Rebind icons lazily after onStop() eviction (< 5 ms)
                adapter.notifyDataSetChanged();
            }
        }
        if (artView != null) artView.invalidate();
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
    protected void onStop() {
        resumed = false;
        handler.removeMessages(MSG_TICK);
        releaseHiddenResources();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        dismissDialog();
        recycleIconCache();
        if (artView != null) artView.releaseTransient();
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
            releaseHiddenResources();
            if (!resumed && !visibleApps.isEmpty()) {
                visibleApps.clear();
                if (adapter != null) adapter.notifyDataSetChanged();
            }
        }
    }

    private void releaseHiddenResources() {
        if (statusPill != null) statusPill.collapse();
        dismissDialog();
        timeFmt = null;
        dateFmt = null;
        if (artView != null) artView.releaseTransient();
        recycleIconCache();
    }

    private void recycleIconCache() {
        // Detach bitmap references from visible tiles first so onDraw never sees a recycled bitmap
        if (gridView != null) {
            int count = gridView.getChildCount();
            for (int i = 0; i < count; i++) {
                View child = gridView.getChildAt(i);
                if (child instanceof AppTileView) {
                    ((AppTileView) child).clearBitmapRef();
                }
            }
        }
        Map<String, Bitmap> snap = iconCache.snapshot();
        iconCache.evictAll();
        for (Bitmap bmp : snap.values()) {
            if (bmp != null && !bmp.isRecycled()) {
                bmp.recycle();
            }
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
        } else if (statusPill != null && statusPill.isExpanded()) {
            statusPill.collapse();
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
                if (hasFiles && ("com.android.documentsui".equals(pkg) || "com.google.android.documentsui".equals(pkg))) continue;
                if (hasSettings && "com.android.settings".equals(pkg)) continue;
                if (hasGallery && ("com.android.gallery3d".equals(pkg) || "com.google.android.apps.photosgo".equals(pkg))) continue;
                if (hasMsgs && ("com.android.messaging".equals(pkg) || "com.android.mms".equals(pkg))) continue;
                if (hasPhone && ("com.android.dialer".equals(pkg) || "com.android.contacts".equals(pkg))) continue;
                if ("com.android.quicksearchbox".equals(pkg) || "com.android.stk".equals(pkg)) continue;
                CharSequence cs = ri.loadLabel(pm);
                String label = (cs != null && cs.length() > 0) ? cs.toString().trim() : pkg;
                allApps.add(new AppEntry(label, shortenLabel(pkg, label), pkg, ri.activityInfo.name));
            }
        }
        sortAndRefresh();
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
        String mood = (freePct >= 35) ? "Smooth" : (freePct >= 20 ? "Steady" : "Busy");
        int dotColor = (freePct >= 35) ? colOk : (freePct >= 20 ? colAmber : colRose);
        float usedFrac = (totalKb > 0) ? Math.max(0.05f, Math.min(1f, 1f - ((float) availKb / totalKb))) : 0.4f;
        String details = String.format(Locale.US,
                "%.1f GB free of %.1f GB  \u00B7  Hold for diagnostics",
                availKb / 1048576f, totalKb / 1048576f);
        statusPill.update(dotColor, "\u26A1 " + mood + " \u00B7 " + freePct + "% Free", usedFrac, details);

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

    @SuppressWarnings("deprecation")
    private Bitmap loadAppIcon(String pkg) {
        Bitmap cached = iconCache.get(pkg);
        if (cached != null && !cached.isRecycled()) return cached;
        try {
            Drawable d = getPackageManager().getApplicationIcon(pkg);
            if (d == null) return null;
            boolean opaque = (d.getOpacity() == PixelFormat.OPAQUE) || (d instanceof AdaptiveIconDrawable);
            Bitmap bmp = Bitmap.createBitmap(ICON_PX, ICON_PX,
                    opaque ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            if (opaque) c.drawColor(colS2);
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

    private void drawMachinedRect(Canvas c, RectF rf, float r, int fill, int stroke) {
        tileFillPaint.setColor(fill);
        c.drawRoundRect(rf, r, r, tileFillPaint);
        tileStrokePaint.setColor(stroke);
        c.drawRoundRect(rf, r, r, tileStrokePaint);
        if (rf.right - r > rf.left + r + 2f) {
            c.drawLine(rf.left + r, rf.top + 1f, rf.right - r, rf.top + 1f, tileSpecPaint);
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class AppGridAdapter extends BaseAdapter {
        @Override public int getCount() { return visibleApps.size(); }
        @Override public Object getItem(int pos) { return visibleApps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            AppTileView tile = (convertView instanceof AppTileView)
                    ? (AppTileView) convertView : new AppTileView(CarnotLauncherActivity.this);
            tile.bind(visibleApps.get(pos));
            return tile;
        }
    }

    /**
     * Single-View Canvas Grid Cell (1 View replacing 4 nested Views + Drawables).
     * Draws squircle badge, 1 px hairline + top specular rim, clipped 64x64 icon or
     * emoji glyph (100% pure monochrome in mono mode via transient saveLayer), and label.
     */
    private final class AppTileView extends View {
        private final RectF boxRf = new RectF();
        private final RectF iconRf = new RectF();
        private AppEntry entry;
        private String emoji;
        private Bitmap iconBmp;
        private int bgCol;
        private int strokeCol;
        private boolean pinned;

        AppTileView(Context ctx) {
            super(ctx);
        }

        void bind(AppEntry e) {
            this.entry = e;
            this.pinned = pinnedPkgs.contains(e.pkg);
            this.emoji = builtinEmojiFor(e.pkg);
            if (emoji != null) {
                this.iconBmp = null;
                if (monoMode) {
                    this.bgCol = withAlpha(colS2, 0xEE);
                    this.strokeCol = colHairline;
                } else {
                    int tone = builtinToneFor(e.pkg);
                    this.bgCol = tintSurface(tone);
                    this.strokeCol = tintStroke(tone);
                }
            } else {
                this.iconBmp = loadAppIcon(e.pkg);
                this.bgCol = withAlpha(colS2, 0xEE);
                this.strokeCol = colHairline;
            }
            invalidate();
        }

        void clearBitmapRef() {
            this.iconBmp = null;
        }

        @Override
        protected void drawableStateChanged() {
            super.drawableStateChanged();
            invalidate();
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            setMeasuredDimension(w, dp(84));
        }

        @Override
        protected void onDraw(Canvas c) {
            if (entry == null) return;
            int w = getWidth();
            float boxSz = dp(56);
            float top = dp(4);
            float left = (w - boxSz) * 0.5f;
            float r = dp(18);

            boxRf.set(left + 0.5f, top + 0.5f, left + boxSz - 0.5f, top + boxSz - 0.5f);
            drawMachinedRect(c, boxRf, r, isPressed() ? colPressed : bgCol, strokeCol);

            if (emoji != null) {
                int save = (monoMode && monoLayerPaint != null) ? c.saveLayer(boxRf, monoLayerPaint) : -1;
                Paint.FontMetrics fm = tileEmojiPaint.getFontMetrics();
                float cy = boxRf.centerY() - (fm.ascent + fm.descent) * 0.5f;
                c.drawText(emoji, boxRf.centerX(), cy, tileEmojiPaint);
                if (save >= 0) c.restoreToCount(save);
            } else {
                if (iconBmp == null || iconBmp.isRecycled()) {
                    iconBmp = loadAppIcon(entry.pkg);
                }
                if (iconBmp != null && !iconBmp.isRecycled()) {
                    float pad = dp(6);
                    iconRf.set(left + pad, top + pad, left + boxSz - pad, top + boxSz - pad);
                    c.drawBitmap(iconBmp, null, iconRf, tileBmpPaint);
                } else {
                    String ch = entry.shortLabel.isEmpty() ? "?" : entry.shortLabel.substring(0, 1).toUpperCase(Locale.ROOT);
                    tileLabelPaint.setColor(colInk);
                    Paint.FontMetrics fm = tileLabelPaint.getFontMetrics();
                    c.drawText(ch, boxRf.centerX(), boxRf.centerY() - (fm.ascent + fm.descent) * 0.5f, tileLabelPaint);
                }
            }

            String rawLbl = pinned ? ("\u2B50 " + entry.shortLabel) : entry.shortLabel;
            CharSequence fitted = TextUtils.ellipsize(rawLbl, tileLabelPaint, Math.max(1f, w - dp(4)), TextUtils.TruncateAt.END);
            tileLabelPaint.setColor(pinned ? colAccent : colInk);
            Paint.FontMetrics lfm = tileLabelPaint.getFontMetrics();
            float ly = top + boxSz + dp(5) - lfm.ascent;
            c.drawText(fitted, 0, fitted.length(), w * 0.5f, ly, tileLabelPaint);
        }
    }

    /** Single-View Canvas Calm Status Pill (replaces 8 nested Views). */
    private final class StatusPillView extends View {
        private final Paint dotP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint subP = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private final RectF barRf = new RectF();
        private final RectF txtBounds = new RectF();
        private boolean expanded = false;
        private boolean pressed = false;
        private int dotColor = 0xFF31D77B;
        private float usedFrac = 0.4f;
        private String primary = "\u26A1 Smooth";
        private String details = "";

        StatusPillView(Context ctx) {
            super(ctx);
            float d = getResources().getDisplayMetrics().density;
            textP.setColor(colInk);
            textP.setTextSize(13f * d);
            textP.setFontFeatureSettings("tnum");
            subP.setColor(colSecondary);
            subP.setTextSize(12f * d);
            subP.setFontFeatureSettings("tnum");

            setClickable(true);
            setLongClickable(true);
            setOnClickListener(v -> {
                expanded = !expanded;
                requestLayout();
                invalidate();
                updateHeaderAndStatus();
            });
            setOnLongClickListener(v -> {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                showDiagnosticsDialog();
                return true;
            });
        }

        boolean isExpanded() { return expanded; }

        void collapse() {
            if (expanded) {
                expanded = false;
                requestLayout();
                invalidate();
            }
        }

        void update(int dotCol, String label, float frac, String detailLine) {
            this.dotColor = dotCol;
            this.primary = label;
            this.usedFrac = frac;
            this.details = detailLine;
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                pressed = true;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                invalidate();
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                pressed = false;
                invalidate();
            }
            return super.onTouchEvent(ev);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            setMeasuredDimension(w, expanded ? dp(78) : dp(40));
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            float r = dp(18);
            rf.set(0.5f, 0.5f, w - 0.5f, h - 0.5f);
            drawMachinedRect(c, rf, r, pressed ? colPressed : withAlpha(colS1, 0xE6), colHairline);

            float padH = dp(14);
            float rowCy = dp(20);
            float dotR = dp(4);
            dotP.setColor(dotColor);
            c.drawCircle(padH + dotR, rowCy, dotR, dotP);

            Paint.FontMetrics fm = textP.getFontMetrics();
            float textY = rowCy - (fm.ascent + fm.descent) * 0.5f;
            float textX = padH + dotR * 2 + dp(8);
            if (monoMode && monoLayerPaint != null) {
                txtBounds.set(textX, dp(4), w - dp(32), dp(36));
                int save = c.saveLayer(txtBounds, monoLayerPaint);
                c.drawText(primary, textX, textY, textP);
                c.restoreToCount(save);
            } else {
                c.drawText(primary, textX, textY, textP);
            }

            subP.setTextAlign(Paint.Align.RIGHT);
            c.drawText(expanded ? "\u25B4" : "\u25BE", w - padH, textY, subP);
            subP.setTextAlign(Paint.Align.LEFT);

            if (expanded) {
                float barY = dp(40);
                float barH = dp(6);
                float barW = w - padH * 2;
                barRf.set(padH, barY, padH + barW, barY + barH);
                dotP.setColor(colHairline);
                c.drawRoundRect(barRf, barH * 0.5f, barH * 0.5f, dotP);
                barRf.set(padH, barY, padH + Math.max(barH, barW * usedFrac), barY + barH);
                dotP.setColor(dotColor);
                c.drawRoundRect(barRf, barH * 0.5f, barH * 0.5f, dotP);

                Paint.FontMetrics sfm = subP.getFontMetrics();
                c.drawText(details, padH, barY + barH + dp(6) - sfm.ascent, subP);
            }
        }
    }

    /** Single-View Canvas Bottom Visual Dock (1 View replacing 14 nested Views). */
    private final class DockBarView extends View {
        private final String[] emojis = {"\uD83D\uDCDE", "\uD83D\uDCAC", "\uD83D\uDCF7", "\u2699\uFE0F"};
        private final String[] labels = {"Call", "Chat", "Camera", "Settings"};
        private final Paint lblPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint emPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private int pressedIdx = -1;

        DockBarView(Context ctx) {
            super(ctx);
            float d = getResources().getDisplayMetrics().density;
            lblPaint.setTextAlign(Paint.Align.CENTER);
            lblPaint.setTextSize(11f * d);
            lblPaint.setColor(colSecondary);
            emPaint.setTextAlign(Paint.Align.CENTER);
            emPaint.setTextSize(23f * d);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            setMeasuredDimension(w, dp(84));
        }

        private int toneFor(int idx) {
            if (idx == 0) return colOk;
            if (idx == 1) return colSky;
            if (idx == 2) return colAccent;
            return colSecondary;
        }

        private void triggerSlot(int idx) {
            if (idx == 0) {
                launchDockMatch(new String[]{"org.carnot.phone", "dialer", "telecom", "phone"},
                        new Intent(Intent.ACTION_DIAL));
            } else if (idx == 1) {
                launchDockMatch(new String[]{"org.carnot.messages", "messaging", "mms", "messages", "sms", "whatsapp"},
                        new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING));
            } else if (idx == 2) {
                launchDockMatch(new String[]{"camera", "aperture"},
                        new Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA));
            } else if (idx == 3) {
                launchDockMatch(new String[]{"org.carnot.settings", "com.android.settings"},
                        new Intent(Settings.ACTION_SETTINGS));
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int w = getWidth();
            if (w <= 0) return false;
            int idx = Math.max(0, Math.min(3, (int) (ev.getX() * 4f / w)));
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                pressedIdx = idx;
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                invalidate();
                return true;
            } else if (act == MotionEvent.ACTION_MOVE) {
                if (ev.getY() < 0 || ev.getY() > getHeight()) {
                    if (pressedIdx != -1) { pressedIdx = -1; invalidate(); }
                } else if (pressedIdx != idx) {
                    pressedIdx = idx;
                    invalidate();
                }
                return true;
            } else if (act == MotionEvent.ACTION_UP) {
                int hit = pressedIdx;
                pressedIdx = -1;
                invalidate();
                if (hit >= 0) triggerSlot(hit);
                return true;
            } else if (act == MotionEvent.ACTION_CANCEL) {
                pressedIdx = -1;
                invalidate();
                return true;
            }
            return super.onTouchEvent(ev);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            if (w <= 0) return;

            // Subtle 1 px top divider hairline
            tileStrokePaint.setColor(colHairline);
            c.drawLine(0, 0.5f, w, 0.5f, tileStrokePaint);

            float slotW = w * 0.25f;
            float boxSz = dp(52);
            float top = dp(10);
            float r = dp(16);
            Paint.FontMetrics efm = emPaint.getFontMetrics();
            Paint.FontMetrics lfm = lblPaint.getFontMetrics();

            for (int i = 0; i < 4; i++) {
                float cx = slotW * (i + 0.5f);
                float left = cx - boxSz * 0.5f;
                rf.set(left + 0.5f, top + 0.5f, left + boxSz - 0.5f, top + boxSz - 0.5f);

                int tone = toneFor(i);
                int bg = (i == pressedIdx) ? colPressed : (monoMode ? withAlpha(colS2, 0xEC) : tintSurface(tone));
                int border = monoMode ? colHairline : tintStroke(tone);
                drawMachinedRect(c, rf, r, bg, border);

                int save = (monoMode && monoLayerPaint != null) ? c.saveLayer(rf, monoLayerPaint) : -1;
                c.drawText(emojis[i], cx, rf.centerY() - (efm.ascent + efm.descent) * 0.5f, emPaint);
                if (save >= 0) c.restoreToCount(save);

                c.drawText(labels[i], cx, top + boxSz + dp(4) - lfm.ascent, lblPaint);
            }
        }
    }

    /**
     * 0-FPS 64K-style procedural Canvas backdrop (Waves, Isotherm, Horizon, Dots, Clean).
     * Releases Path and Shader objects cleanly when hidden (onStop / onTrimMemory).
     */
    private final class CarnotArtView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
        private final Path path = new Path();

        CarnotArtView(Context ctx) {
            super(ctx);
        }

        void releaseTransient() {
            path.rewind();
            paint.setShader(null);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;

            c.drawColor(colBg);
            if ("clean".equals(artMode)) return;

            float d = getResources().getDisplayMetrics().density;
            if ("waves".equals(artMode)) drawWaves(c, w, h, d);
            else if ("contour".equals(artMode)) drawIsotherm(c, w, h, d);
            else if ("horizon".equals(artMode)) drawHorizon(c, w, h, d);
            else if ("dots".equals(artMode)) drawDots(c, w, h, d);
            paint.setShader(null);
        }

        private void drawWaves(Canvas c, int w, int h, float d) {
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
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1.25f * d);
                paint.setShader(null);
                paint.setColor(withAlpha(colArt[k], lineA[k]));
                c.drawPath(path, paint);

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
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new RadialGradient(w * 0.85f, h * 0.14f, w * 0.85f,
                    withAlpha(colArt[0], darkMode ? 0x1E : 0x16),
                    withAlpha(colArt[0], 0), Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(null);

            paint.setStyle(Paint.Style.STROKE);
            int steps = 40;
            for (int n = 0; n < 10; n++) {
                float cVal = 0.045f + n * 0.055f;
                float yShift = -0.06f + n * 0.032f;
                int alpha = darkMode ? (0x54 - n * 3) : (0x46 - n * 3);
                paint.setColor(withAlpha(colArt[n % 3], Math.max(0x18, alpha)));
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
            float cx = w * 0.84f, cy = h * 0.16f;
            paint.setStyle(Paint.Style.FILL);
            int[] stops = {
                withAlpha(colArt[0], darkMode ? 0x42 : 0x36),
                withAlpha(colArt[1], darkMode ? 0x24 : 0x1E),
                withAlpha(colArt[2], darkMode ? 0x12 : 0x0E),
                withAlpha(colArt[2], 0)
            };
            paint.setShader(new RadialGradient(cx, cy, w * 1.05f, stops,
                    new float[]{0f, 0.34f, 0.68f, 1f}, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, paint);
            paint.setShader(null);

            paint.setStyle(Paint.Style.STROKE);
            float[] radii = {0.16f, 0.28f, 0.42f, 0.58f, 0.76f, 0.96f};
            for (int i = 0; i < radii.length; i++) {
                int alpha = darkMode ? (0x52 - i * 6) : (0x44 - i * 5);
                paint.setColor(withAlpha(colArt[i % 3], Math.max(0x16, alpha)));
                paint.setStrokeWidth((i == 0 ? 1.4f : 0.95f) * d);
                c.drawCircle(cx, cy, w * radii[i], paint);
            }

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

        @Override public boolean isStateful() { return normalCol != pressedCol; }

        @Override
        protected boolean onStateChange(int[] state) {
            boolean p = false;
            for (int s : state) if (s == android.R.attr.state_pressed) { p = true; break; }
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
            if (rf.right - r > rf.left + r + 2f) {
                c.drawLine(rf.left + r, rf.top + 1f, rf.right - r, rf.top + 1f, specPaint);
            }
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override @SuppressWarnings("deprecation") public int getOpacity() { return PixelFormat.TRANSLUCENT; }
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
