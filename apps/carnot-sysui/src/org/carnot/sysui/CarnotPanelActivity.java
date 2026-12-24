package org.carnot.sysui;

import android.app.Activity;
import android.app.UiModeManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.provider.Settings;
import android.text.TextUtils;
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
import android.widget.FrameLayout;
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
 * CarnotPanelActivity (CarnotOS Kestrel v1.2):
 * Visual-first bare-metal Control Center + 8-Theme Studio & 64K Art Controls.
 * Supports all 8 themes (Dark/Light x Warm/Cool x Color/Mono) via
 * Settings.System "carnot_visual_style" + UI_MODE_NIGHT_MASK.
 */
public final class CarnotPanelActivity extends Activity
        implements View.OnClickListener, View.OnLongClickListener, View.OnTouchListener,
        View.OnApplyWindowInsetsListener, Handler.Callback, Runnable,
        AdapterView.OnItemClickListener, AdapterView.OnItemLongClickListener {

    private static final int MSG_TICK = 1;
    private static final String STYLE_KEY = "carnot_visual_style";
    private static final String DEFAULT_STYLE = "warm:color:waves";
    private static final String ACTION_THEME_CHANGED = "org.carnot.ACTION_THEME_CHANGED";
    private static final String[] ART_MODES = { "waves", "contour", "horizon", "dots", "clean" };
    private static final String[] ART_LABELS = {
        "\u2728 Waves", "\u3030\uFE0F Isotherm", "\uD83C\uDF05 Horizon", "\u28FF Dots", "\u25FB\uFE0F Clean"
    };
    private static final String[] STATUS_PATHS = {
        "/data/misc/carnot/status.txt",
        "/data/local/tmp/carnot_memd_status.txt"
    };

    // Flat 8x16 theme table (1 array -> minimal DEX); stride = 16
    // 0:bg 1:s1 2:s2 3:prs 4:line 5:spec 6:ink 7:sec 8:acc 9:accInk 10:ok 11:accT 12:okT 13:sky 14:amb 15:rose
    private static final int[] PAL = {
        // 0: A1 Obsidian Coral (dark warm color)
        0xFF06070A, 0xFF101418, 0xFF181C20, 0xFF282C30, 0xFF282C30, 0xFF383C40, 0xFFF7F7F7, 0xFFA5A6A5,
        0xFFFF5918, 0xFFFFFFFF, 0xFF31D77B, 0xFF301810, 0xFF102818, 0xFF42B6FF, 0xFFFFBE31, 0xFFFF4942,
        // 1: A2 Warm Paper (light warm color)
        0xFFF7F3EC, 0xFFEFEBE7, 0xFFFFFFFF, 0xFFE7E3DE, 0xFFD6D3CE, 0xFFFFFFFF, 0xFF181818, 0xFF525552,
        0xFFD94612, 0xFFFFFFFF, 0xFF0F8A47, 0xFFF7E3D6, 0xFFDEF3E7, 0xFF0869AD, 0xFF945500, 0xFFC62821,
        // 2: A3 Carbon Monolith (dark warm mono)
        0xFF000000, 0xFF141416, 0xFF202024, 0xFF2E2E34, 0xFF2E2E34, 0xFF404048, 0xFFF5F5F5, 0xFFA1A1AA,
        0xFFF5F5F5, 0xFF0A0A0C, 0xFFFF5918, 0xFF26262A, 0xFF26262A, 0xFFD4D4D8, 0xFFA1A1AA, 0xFFF5F5F5,
        // 3: A4 E-Ink Paper (light warm mono)
        0xFFF4F1EA, 0xFFE8E4DC, 0xFFFFFEFA, 0xFFDBD6CC, 0xFFCFC9BD, 0xFFFFFFFF, 0xFF181818, 0xFF57534E,
        0xFF181818, 0xFFF4F1EA, 0xFF181818, 0xFFE2DDD3, 0xFFE2DDD3, 0xFF3F3F46, 0xFF57534E, 0xFF181818,
        // 4: B1 Midnight Silk (dark cool color)
        0xFF0B1020, 0xFF141E34, 0xFF202E4C, 0xFF2C3E64, 0xFF2A3B5E, 0xFF3B507A, 0xFFF0F6FF, 0xFF94A3B8,
        0xFF2DD4BF, 0xFF06201D, 0xFF34D399, 0xFF102E34, 0xFF102E2A, 0xFF38BDF8, 0xFFFBBF24, 0xFFFB7185,
        // 5: B2 Cloud Mint (light cool color)
        0xFFF3F7F6, 0xFFE5EFEC, 0xFFFFFFFF, 0xFFD7E6E2, 0xFFC7DBD5, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
        0xFF0D9488, 0xFFFFFFFF, 0xFF059669, 0xFFCCFBF1, 0xFFD1FAE5, 0xFF0284C7, 0xFFB45309, 0xFFE11D48,
        // 6: B3 Graphite Studio (dark cool mono)
        0xFF121316, 0xFF1C1E23, 0xFF282B33, 0xFF363A44, 0xFF343842, 0xFF474C59, 0xFFF1F5F9, 0xFF94A3B8,
        0xFFE2E6EE, 0xFF121316, 0xFFCBD5E1, 0xFF2E323C, 0xFF2E323C, 0xFFCBD5E1, 0xFF94A3B8, 0xFFE2E6EE,
        // 7: B4 Chalk Studio (light cool mono)
        0xFFF2F4F7, 0xFFE8ECF2, 0xFFFFFFFF, 0xFFDBE1EA, 0xFFCBD5E1, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
        0xFF0F172A, 0xFFFFFFFF, 0xFF334155, 0xFFDFE5EE, 0xFFDFE5EE, 0xFF334155, 0xFF475569, 0xFF0F172A
    };

    private static final int C_BG = 0, C_S1 = 1, C_S2 = 2, C_PRS = 3, C_LINE = 4, C_SPEC = 5;
    private static final int C_INK = 6, C_SEC = 7, C_ACC = 8, C_ACC_INK = 9, C_OK = 10;
    private static final int C_ACC_T = 11, C_OK_T = 12, C_SKY = 13, C_AMB = 14, C_ROSE = 15;

    private static final int ACT_BATT = 1, ACT_CLOSE = 2, ACT_HEALTH = 3, ACT_WIFI = 4;
    private static final int ACT_BT = 5, ACT_SOUND = 6, ACT_THEME = 7, ACT_SCREEN = 8;
    private static final int ACT_BOOST = 9, ACT_CLEAR = 10, ACT_COLOR = 11, ACT_TONE = 12, ACT_ART = 13;

    private boolean dark, isCool, isMono;
    private int palOff, artIdx;
    private int cSkyT, cAmbT, cRoseT;
    private String appliedSig = "";

    private boolean resumed, healthExpanded, themeRxRegistered;
    private int brightnessPct = 65;
    private long boostFlashUntil;

    private final List<CarnotNotificationListener.Entry> notifs = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper(), this);
    private final BroadcastReceiver themeRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (!isFinishing() && !isDestroyed() && !currentStyleSig().equals(appliedSig)) recreate();
        }
    };

    private SimpleDateFormat timeFmt, dateFmt;
    private TextView clockView, dateView, battPill, healthText, healthChevron, healthDetails;
    private TextView pillColor, pillTone, pillArt, notifTitle, clearPill;
    private View healthDot;
    private final FrameLayout[] tileBoxes = new FrameLayout[6];
    private BrightnessSliderView brightnessSlider;
    private NotifAdapter adapter;

    private int col(int slot) { return PAL[palOff + slot]; }

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);
        initPalette();

        final int padH = dp(16);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(col(C_BG));
        root.setPadding(padH, dp(36), padH, dp(16));
        root.setOnApplyWindowInsetsListener(this);

        // 1. Clean Top Header
        LinearLayout header = makeRow();
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout timeCol = new LinearLayout(this);
        timeCol.setOrientation(LinearLayout.VERTICAL);

        clockView = new TextView(this);
        clockView.setTextColor(col(C_INK));
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 36);
        clockView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clockView.setFontFeatureSettings("tnum");
        clockView.setLetterSpacing(-0.03f);
        timeCol.addView(clockView);

        dateView = new TextView(this);
        dateView.setTextColor(col(C_SEC));
        dateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        timeCol.addView(dateView);
        header.addView(timeCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        battPill = makeActionPill(ACT_BATT, col(C_S1), col(C_LINE), col(C_INK), 13, 18);
        battPill.setFontFeatureSettings("tnum");
        battPill.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.rightMargin = dp(8);
        header.addView(battPill, bLp);

        TextView closeBtn = makeActionPill(ACT_CLOSE, col(C_S1), col(C_LINE), col(C_SEC), 15, 19);
        closeBtn.setText("\u2715");
        closeBtn.setGravity(Gravity.CENTER);
        header.addView(closeBtn, new LinearLayout.LayoutParams(dp(38), dp(38)));
        root.addView(header, rowLp(dp(10)));

        // 2. Calm Visual Health Pill
        LinearLayout healthCard = new LinearLayout(this);
        healthCard.setOrientation(LinearLayout.VERTICAL);
        healthCard.setBackground(makeBg(col(C_S1), col(C_PRS), col(C_LINE), 16, false));
        healthCard.setPadding(dp(14), dp(10), dp(14), dp(10));
        healthCard.setTag(ACT_HEALTH);
        healthCard.setOnTouchListener(this);
        healthCard.setOnClickListener(this);

        LinearLayout healthRow = makeRow();
        healthRow.setGravity(Gravity.CENTER_VERTICAL);
        healthDot = new View(this);
        healthDot.setBackground(makeCircle(col(C_OK)));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.rightMargin = dp(10);
        healthRow.addView(healthDot, dotLp);

        healthText = new TextView(this);
        healthText.setTextColor(col(C_INK));
        healthText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        healthText.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        healthText.setFontFeatureSettings("tnum");
        healthRow.addView(healthText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        healthChevron = new TextView(this);
        healthChevron.setText("\u2304");
        healthChevron.setTextColor(col(C_SEC));
        healthChevron.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        healthRow.addView(healthChevron);
        healthCard.addView(healthRow);

        healthDetails = new TextView(this);
        healthDetails.setTextColor(col(C_SEC));
        healthDetails.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        healthDetails.setTypeface(Typeface.MONOSPACE);
        healthDetails.setPadding(dp(18), dp(6), 0, 0);
        healthDetails.setVisibility(View.GONE);
        healthCard.addView(healthDetails);
        root.addView(healthCard, rowLp(dp(12)));

        // 3. 2x3 Big Rounded Squircle Quick Tiles
        int[] tileActs = { ACT_WIFI, ACT_BT, ACT_SOUND, ACT_THEME, ACT_SCREEN, ACT_BOOST };
        LinearLayout row1 = makeRow();
        LinearLayout row2 = makeRow();
        for (int i = 0; i < 6; i++) {
            tileBoxes[i] = makeTile(tileActs[i], i >= 3);
            addWeighted(i < 3 ? row1 : row2, tileBoxes[i], (i % 3) > 0, dp(10));
        }
        root.addView(row1, rowLp(dp(10)));
        root.addView(row2, rowLp(dp(12)));

        // 4. Full-Width Interactive Brightness Slider
        brightnessSlider = new BrightnessSliderView(this);
        brightnessSlider.setTag(ACT_BATT);
        brightnessSlider.setOnLongClickListener(this);
        LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        slLp.bottomMargin = dp(10);
        root.addView(brightnessSlider, slLp);

        // 5. 1-Tap Style & 64K Art Pill Strip
        LinearLayout styleRow = makeRow();
        pillColor = makeStylePill(ACT_COLOR);
        pillTone = makeStylePill(ACT_TONE);
        pillArt = makeStylePill(ACT_ART);
        addWeighted(styleRow, pillColor, false, dp(8));
        addWeighted(styleRow, pillTone, true, dp(8));
        addWeighted(styleRow, pillArt, true, dp(8));
        root.addView(styleRow, rowLp(dp(14)));

        // 6. Visual Notification Cards
        LinearLayout notifHeaderRow = makeRow();
        notifHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
        notifTitle = new TextView(this);
        notifTitle.setTextColor(col(C_INK));
        notifTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        notifTitle.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        notifHeaderRow.addView(notifTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        clearPill = makeActionPill(ACT_CLEAR, col(C_S1), col(C_LINE), col(C_SEC), 12, 16);
        clearPill.setPadding(dp(12), dp(6), dp(12), dp(6));
        notifHeaderRow.addView(clearPill);
        root.addView(notifHeaderRow, rowLp(dp(8)));

        ListView notifList = new ListView(this);
        notifList.setDivider(null);
        notifList.setDividerHeight(0);
        notifList.setCacheColorHint(col(C_BG));
        adapter = new NotifAdapter();
        notifList.setAdapter(adapter);
        notifList.setOnItemClickListener(this);
        notifList.setOnItemLongClickListener(this);
        root.addView(notifList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        applySystemBars();
        readSystemBrightness();

        IntentFilter tf = new IntentFilter(ACTION_THEME_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(themeRx, tf, Context.RECEIVER_EXPORTED);
        else registerReceiver(themeRx, tf);
        themeRxRegistered = true;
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
        palOff = ((isCool ? 4 : 0) + (isMono ? 2 : 0) + (dark ? 0 : 1)) * 16;
        if (isMono) {
            cSkyT = cAmbT = cRoseT = col(C_S1);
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

    @Override
    @SuppressWarnings("deprecation")
    public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
        int padH = dp(16);
        int top, bottom;
        if (Build.VERSION.SDK_INT >= 30) {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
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
    public boolean handleMessage(Message msg) {
        if (msg.what == MSG_TICK && resumed) {
            refreshAll();
            handler.sendEmptyMessageDelayed(MSG_TICK, 3000);
        }
        return true;
    }

    @Override
    public void run() {
        if (resumed) refreshNotifications();
    }

    @Override
    public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
        onNotifTap(pos);
    }

    @Override
    public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
        return onNotifLongPress(pos);
    }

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
        switch ((Integer) tag) {
            case ACT_BATT: openAction(Settings.ACTION_BATTERY_SAVER_SETTINGS); break;
            case ACT_CLOSE: finish(); break;
            case ACT_HEALTH:
                healthExpanded = !healthExpanded;
                healthDetails.setVisibility(healthExpanded ? View.VISIBLE : View.GONE);
                healthChevron.setText(healthExpanded ? "\u2303" : "\u2304");
                break;
            case ACT_WIFI: openAction(Settings.ACTION_WIFI_SETTINGS); break;
            case ACT_BT: openAction(Settings.ACTION_BLUETOOTH_SETTINGS); break;
            case ACT_SOUND: cycleRingerMode(); break;
            case ACT_THEME: toggleSystemTheme(); break;
            case ACT_SCREEN: openAction(Settings.ACTION_DISPLAY_SETTINGS); break;
            case ACT_BOOST: triggerBoost(); break;
            case ACT_COLOR: saveStyle(isCool, !isMono, artIdx); break;
            case ACT_TONE: saveStyle(!isCool, isMono, artIdx); break;
            case ACT_ART: saveStyle(isCool, isMono, (artIdx + 1) % ART_MODES.length); break;
            case ACT_CLEAR:
                if (CarnotNotificationListener.isConnected()) {
                    CarnotNotificationListener.dismissAll();
                    refreshNotifications();
                } else {
                    openAction(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
                }
                break;
        }
    }

    @Override
    public boolean onLongClick(View v) {
        Object tag = v.getTag();
        if (!(tag instanceof Integer)) return false;
        switch ((Integer) tag) {
            case ACT_BATT: openBrightnessSettings(); return true;
            case ACT_THEME: openAction(Settings.ACTION_DISPLAY_SETTINGS); return true;
            case ACT_SCREEN: openAction(Settings.ACTION_BATTERY_SAVER_SETTINGS); return true;
            case ACT_BOOST: openAction(Settings.ACTION_SETTINGS); return true;
            default: return false;
        }
    }

    private LinearLayout makeRow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private LinearLayout.LayoutParams rowLp(int bm) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = bm;
        return lp;
    }

    private TextView makeActionPill(int actId, int fill, int stroke, int fg, int sp, int radDp) {
        TextView tv = new TextView(this);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setBackground(makeBg(fill, col(C_PRS), stroke, radDp, false));
        tv.setTag(actId);
        tv.setOnTouchListener(this);
        tv.setOnClickListener(this);
        return tv;
    }

    private TextView makeStylePill(int actId) {
        TextView tv = new TextView(this);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setPadding(dp(6), dp(9), dp(6), dp(9));
        tv.setTag(actId);
        tv.setOnTouchListener(this);
        tv.setOnClickListener(this);
        return tv;
    }

    private FrameLayout makeTile(int actId, boolean hasLong) {
        FrameLayout box = new FrameLayout(this);
        box.setMinimumHeight(dp(74));
        box.setClickable(true);
        box.setTag(actId);
        box.setOnTouchListener(this);
        box.setOnClickListener(this);
        if (hasLong) box.setOnLongClickListener(this);

        View dot = new View(this);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(7), dp(7), Gravity.TOP | Gravity.END);
        dlp.topMargin = dp(9);
        dlp.rightMargin = dp(9);
        box.addView(dot, dlp);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setGravity(Gravity.CENTER);
        inner.setPadding(dp(6), dp(10), dp(6), dp(9));

        TextView icon = new TextView(this);
        icon.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        icon.setGravity(Gravity.CENTER);
        inner.addView(icon);

        TextView label = new TextView(this);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setGravity(Gravity.CENTER);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = dp(4);
        inner.addView(label, llp);

        box.addView(inner, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return box;
    }

    private void styleTile(int idx, String emoji, String label, boolean active, int activeTint, int dotColor) {
        FrameLayout box = tileBoxes[idx];
        View dot = box.getChildAt(0);
        LinearLayout inner = (LinearLayout) box.getChildAt(1);
        ((TextView) inner.getChildAt(0)).setText(emoji);
        TextView lbl = (TextView) inner.getChildAt(1);
        lbl.setText(label);
        lbl.setTextColor(active ? col(C_INK) : col(C_SEC));
        int fill = active ? (isMono ? col(C_ACC_T) : activeTint) : col(C_S2);
        int stroke = active ? (isMono ? col(C_ACC) : dotColor) : col(C_LINE);
        box.setBackground(makeBg(fill, col(C_PRS), stroke, 16, true));
        dot.setBackground(makeCircle(active ? (isMono ? col(C_ACC) : dotColor) : col(C_LINE)));
    }

    private void addWeighted(LinearLayout row, View child, boolean leftGap, int gapPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (leftGap) lp.leftMargin = gapPx;
        row.addView(child, lp);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!currentStyleSig().equals(appliedSig)) { recreate(); return; }
        resumed = true;
        CarnotNotificationListener.setObserver(this);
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
    protected void onStop() {
        releaseHiddenMemory();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        CarnotNotificationListener.setObserver(null);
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
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            releaseHiddenMemory();
        }
    }

    private void releaseHiddenMemory() {
        timeFmt = null;
        dateFmt = null;
        if (!resumed) {
            handler.removeMessages(MSG_TICK);
            if (brightnessSlider != null) brightnessSlider.releaseCanvas();
            if (!notifs.isEmpty()) {
                notifs.clear();
                if (adapter != null) adapter.notifyDataSetChanged();
            }
        }
    }

    private void refreshAll() {
        refreshHeaderAndTiles();
        refreshHealth();
        refreshNotifications();
    }

    private void refreshHeaderAndTiles() {
        if (timeFmt == null) timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());
        if (dateFmt == null) dateFmt = new SimpleDateFormat("EEE, d MMM", Locale.getDefault());
        Date now = new Date();
        clockView.setText(timeFmt.format(now));
        dateView.setText(dateFmt.format(now));
        battPill.setText(readBatteryPill());

        String netState = readNetworkState();
        styleTile(0, "\uD83D\uDCF6", netState, "Wi-Fi".equals(netState), cSkyT, col(C_SKY));
        styleTile(1, "\uD83D\uDD35", "Bluetooth", isBluetoothOn(), cSkyT, col(C_SKY));

        int ringer = readRingerMode();
        if (ringer == AudioManager.RINGER_MODE_VIBRATE) {
            styleTile(2, "\uD83D\uDCF3", "Vibrate", true, cAmbT, col(C_AMB));
        } else if (ringer == AudioManager.RINGER_MODE_SILENT) {
            styleTile(2, "\uD83D\uDD15", "Mute", false, col(C_S2), col(C_SEC));
        } else {
            styleTile(2, "\uD83D\uDD14", "Ring", true, col(C_OK_T), col(C_OK));
        }

        styleTile(3, dark ? "\uD83C\uDF19" : "\u2600\uFE0F", dark ? "Dark" : "Light",
                true, dark ? col(C_ACC_T) : cAmbT, col(C_ACC));
        styleTile(4, "\uD83D\uDCF1", "Screen \u00B7 " + readTimeoutLabel(), false, col(C_S2), col(C_SKY));

        boolean boosted = System.currentTimeMillis() < boostFlashUntil;
        styleTile(5, boosted ? "\u2728" : "\u26A1", boosted ? "Boosted!" : "Boost",
                boosted, col(C_OK_T), col(C_OK));

        pillColor.setText(isMono ? "\u25D0 Mono" : "\uD83C\uDFA8 Color");
        pillColor.setBackground(makeBg(isMono ? col(C_ACC) : col(C_S2), col(C_PRS),
                isMono ? col(C_ACC) : col(C_LINE), 16, false));
        pillColor.setTextColor(isMono ? col(C_ACC_INK) : col(C_INK));

        pillTone.setText(isCool ? "\u2744\uFE0F Cool" : "\uD83D\uDD25 Warm");
        pillTone.setBackground(makeBg(col(C_S2), col(C_PRS), col(C_LINE), 16, false));
        pillTone.setTextColor(col(C_INK));

        pillArt.setText(ART_LABELS[artIdx]);
        pillArt.setBackground(makeBg(col(C_ACC_T), col(C_PRS),
                isMono ? col(C_LINE) : col(C_ACC), 16, false));
        pillArt.setTextColor(isMono ? col(C_INK) : col(C_ACC));

        brightnessSlider.invalidate();
    }

    private void refreshHealth() {
        long totalKb = 0, availKb = 0, swTot = 0, swFree = 0;
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String l;
            while ((l = br.readLine()) != null) {
                if (l.startsWith("MemTotal:")) totalKb = parseColonKb(l);
                else if (l.startsWith("MemAvailable:")) availKb = parseColonKb(l);
                else if (l.startsWith("SwapTotal:")) swTot = parseColonKb(l);
                else if (l.startsWith("SwapFree:")) swFree = parseColonKb(l);
            }
        } catch (Throwable ignored) {}

        int freePct = (totalKb > 0) ? (int) Math.max(0, Math.min(100, (availKb * 100L) / totalKb)) : 50;
        String mood = (freePct >= 30) ? "Smooth" : (freePct >= 15 ? "Balanced" : "Busy");
        healthDot.setBackground(makeCircle((freePct >= 30) ? col(C_OK) : (freePct >= 15 ? col(C_AMB) : col(C_ROSE))));
        healthText.setText("\u26A1 " + mood + " \u00B7 " + freePct + "% Free");

        long selfPssKb = -1L, sysuiKb = -1L, gmsKb = -1L;
        String psi = "--";
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/smaps_rollup"))) {
            String l;
            while ((l = br.readLine()) != null) {
                if (l.startsWith("Pss:")) { selfPssKb = parseColonKb(l); break; }
            }
        } catch (Throwable ignored) {}
        for (String path : STATUS_PATHS) {
            try (BufferedReader br = new BufferedReader(new FileReader(path))) {
                String l;
                boolean any = false;
                while ((l = br.readLine()) != null) {
                    any = true;
                    if (l.startsWith("psi_some_avg10=")) psi = l.substring(15).trim();
                    else if (l.startsWith("sysui_dram_kb=")) sysuiKb = parseLong(l.substring(14), -1L);
                    else if (l.startsWith("gms_dram_kb=")) gmsKb = parseLong(l.substring(12), -1L);
                }
                if (any) break;
            } catch (Throwable ignored) {}
        }
        healthDetails.setText("RAM " + (availKb / 1024) + "/" + (totalKb / 1024) + "M free | ZRAM "
                + Math.max(0L, (swTot - swFree) / 1024) + "M | PSI " + psi + "%\nSysUI "
                + fmtKb(sysuiKb) + " | GMS " + fmtKb(gmsKb) + " | Panel " + fmtKb(selfPssKb));
    }

    private void refreshNotifications() {
        notifs.clear();
        boolean connected = CarnotNotificationListener.isConnected();
        if (connected) {
            notifs.addAll(CarnotNotificationListener.snapshot());
            notifTitle.setText(notifs.isEmpty() ? "Notifications" : ("Notifications (" + notifs.size() + ")"));
            clearPill.setText("\uD83D\uDDD1\uFE0F Clear");
            clearPill.setVisibility(notifs.isEmpty() ? View.GONE : View.VISIBLE);
        } else {
            notifTitle.setText("Notifications");
            clearPill.setText("\uD83D\uDD13 Enable");
            clearPill.setVisibility(View.VISIBLE);
        }
        adapter.notifyDataSetChanged();
    }

    private void onNotifTap(int pos) {
        if (!CarnotNotificationListener.isConnected()) {
            openAction(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
            return;
        }
        if (pos < 0 || pos >= notifs.size()) return;
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(notifs.get(pos).pkg);
            if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }
        } catch (Throwable ignored) {}
    }

    private boolean onNotifLongPress(int pos) {
        if (!CarnotNotificationListener.isConnected() || pos < 0 || pos >= notifs.size()) return false;
        CarnotNotificationListener.Entry e = notifs.get(pos);
        if (e.clearable) { CarnotNotificationListener.dismiss(e.key); refreshNotifications(); }
        return true;
    }

    private void toggleSystemTheme() {
        boolean toDark = !dark;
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
            try {
                ok = Runtime.getRuntime().exec(new String[] { "cmd", "uimode", "night", toDark ? "yes" : "no" })
                        .waitFor() == 0;
            } catch (Throwable ignored) {}
        }
        if (!ok) openAction(Settings.ACTION_DISPLAY_SETTINGS);
    }

    private void readSystemBrightness() {
        try {
            int raw = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 166);
            brightnessPct = Math.max(5, Math.min(100, (raw * 100 + 127) / 255));
        } catch (Throwable ignored) {}
    }

    private void applyBrightnessPct(int pct) {
        brightnessPct = Math.max(5, Math.min(100, pct));
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = brightnessPct / 100f;
        getWindow().setAttributes(lp);
        try {
            if (Settings.System.canWrite(this)) {
                Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                        Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(getContentResolver(), Settings.System.SCREEN_BRIGHTNESS,
                        Math.max(10, (brightnessPct * 255) / 100));
            }
        } catch (Throwable ignored) {}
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
            try { am.setRingerMode(next); }
            catch (SecurityException e) {
                am.setRingerMode(cur == AudioManager.RINGER_MODE_NORMAL
                        ? AudioManager.RINGER_MODE_VIBRATE : AudioManager.RINGER_MODE_NORMAL);
            }
        } catch (Throwable ignored) {}
        refreshHeaderAndTiles();
    }

    private void triggerBoost() {
        boostFlashUntil = System.currentTimeMillis() + 2500L;
        if (Build.VERSION.SDK_INT >= 30 && tileBoxes[5] != null) {
            tileBoxes[5].performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        }
        Runtime.getRuntime().gc();
        refreshHeaderAndTiles();
        refreshHealth();
    }

    private boolean isBluetoothOn() {
        try { return Settings.Global.getInt(getContentResolver(), Settings.Global.BLUETOOTH_ON, 0) != 0; }
        catch (Throwable ignored) { return false; }
    }

    private String readNetworkState() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network net = (cm != null) ? cm.getActiveNetwork() : null;
            NetworkCapabilities nc = (net != null) ? cm.getNetworkCapabilities(net) : null;
            if (nc == null) return "Offline";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "Wi-Fi";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "Mobile";
            if (nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "Eth";
            return "Online";
        } catch (Throwable ignored) { return "Wi-Fi"; }
    }

    private String readBatteryPill() {
        int pct = -1;
        boolean chg = false;
        try {
            Intent bi = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int lv = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (lv >= 0 && sc > 0) pct = (lv * 100) / sc;
                int st = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                chg = (st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL);
            }
        } catch (Throwable ignored) {}
        return (pct < 0) ? "\uD83D\uDD0B --%" : ((chg ? "\u26A1 " : "\uD83D\uDD0B ") + pct + "%");
    }

    private int readRingerMode() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            return (am != null) ? am.getRingerMode() : AudioManager.RINGER_MODE_NORMAL;
        } catch (Throwable ignored) { return AudioManager.RINGER_MODE_NORMAL; }
    }

    private String readTimeoutLabel() {
        try {
            int ms = Settings.System.getInt(getContentResolver(), Settings.System.SCREEN_OFF_TIMEOUT, 60000);
            if (ms <= 0 || ms >= 86400000) return "Never";
            int sec = Math.max(15, ms / 1000);
            return (sec >= 60) ? ((sec / 60) + "m") : (sec + "s");
        } catch (Throwable ignored) { return "1m"; }
    }

    private void openAction(String action) {
        try {
            Intent i = new Intent(action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {}
    }

    private static String fmtKb(long kb) {
        return (kb < 0) ? "--" : ((kb >= 1024) ? ((kb / 1024) + "M") : (kb + "K"));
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

    private Drawable makeCircle(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private Drawable makeBg(int fill, int pressed, int stroke, int radDp, boolean beveled) {
        float r = dp(radDp);
        GradientDrawable body = new GradientDrawable();
        body.setColor(fill);
        body.setCornerRadius(r);
        body.setStroke(1, stroke);

        Drawable norm = body;
        if (beveled) {
            GradientDrawable rim = new GradientDrawable();
            rim.setColor(col(C_SPEC));
            rim.setCornerRadius(r);
            LayerDrawable ld = new LayerDrawable(new Drawable[] { rim, body });
            ld.setLayerInset(1, 0, 1, 0, 0);
            norm = ld;
        }
        GradientDrawable prs = new GradientDrawable();
        prs.setColor(pressed);
        prs.setCornerRadius(r);
        prs.setStroke(1, col(C_SPEC));

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, prs);
        sld.addState(new int[0], norm);
        return sld;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** Full-width interactive Canvas brightness pill slider adapting to all 8 themes. */
    private final class BrightnessSliderView extends View {
        private Paint p;
        private RectF tr, fr;
        private Path clip;
        private int lastBucket = -1;

        BrightnessSliderView(Context ctx) {
            super(ctx);
        }

        void releaseCanvas() {
            p = null;
            tr = null;
            fr = null;
            clip = null;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (p == null) {
                p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                tr = new RectF();
                fr = new RectF();
                clip = new Path();
            }
            float rad = h * 0.5f;
            tr.set(1f, 1f, w - 1f, h - 1f);
            p.setStyle(Paint.Style.FILL);
            p.setColor(col(C_S1));
            c.drawRoundRect(tr, rad, rad, p);

            clip.reset();
            clip.addRoundRect(tr, rad, rad, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            float frac = Math.max(0.05f, Math.min(1f, brightnessPct / 100f));
            float fillW = Math.max(h, w * frac);
            fr.set(0f, 0f, fillW, h);
            p.setColor(col(C_ACC));
            c.drawRoundRect(fr, rad, rad, p);

            p.setColor(col(C_LINE));
            p.setStrokeWidth(1.5f);
            for (int i = 1; i < 10; i++) {
                float tx = (w * i) / 10f;
                if (tx > fillW + dp(6) && tx < w - dp(46)) c.drawLine(tx, h * 0.36f, tx, h * 0.64f, p);
            }
            c.restore();

            p.setStyle(Paint.Style.STROKE);
            p.setColor(col(C_LINE));
            c.drawRoundRect(tr, rad, rad, p);

            p.setStyle(Paint.Style.FILL);
            p.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, getResources().getDisplayMetrics()));
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(col(C_ACC_INK));
            Paint.FontMetrics fm = p.getFontMetrics();
            c.drawText("\u2600\uFE0F", dp(15), h * 0.5f - (fm.ascent + fm.descent) * 0.5f, p);

            p.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f, getResources().getDisplayMetrics()));
            p.setTextAlign(Paint.Align.RIGHT);
            p.setColor(frac > 0.84f ? col(C_ACC_INK) : col(C_INK));
            fm = p.getFontMetrics();
            c.drawText(brightnessPct + "%", w - dp(16), h * 0.5f - (fm.ascent + fm.descent) * 0.5f, p);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int act = ev.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                int pct = Math.max(5, Math.min(100, Math.round((ev.getX() / Math.max(1, getWidth())) * 100f)));
                int bucket = pct / 5;
                if (act == MotionEvent.ACTION_DOWN || bucket != lastBucket) {
                    lastBucket = bucket;
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                }
                applyBrightnessPct(pct);
                invalidate();
                return true;
            }
            return super.onTouchEvent(ev);
        }
    }

    private final class NotifAdapter extends BaseAdapter {
        @Override public int getCount() { return notifs.isEmpty() ? 1 : notifs.size(); }
        @Override public Object getItem(int pos) { return notifs.isEmpty() ? null : notifs.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            if (notifs.isEmpty()) {
                LinearLayout wrap = new LinearLayout(CarnotPanelActivity.this);
                wrap.setPadding(0, 0, 0, dp(8));
                TextView tv = new TextView(CarnotPanelActivity.this);
                tv.setBackground(makeBg(col(C_S1), col(C_PRS), col(C_LINE), 14, false));
                tv.setTextColor(col(C_SEC));
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                tv.setGravity(Gravity.CENTER);
                tv.setPadding(dp(16), dp(16), dp(16), dp(16));
                tv.setText(CarnotNotificationListener.isConnected()
                        ? "\u2728 All caught up"
                        : "\uD83D\uDD14 Tap to enable live notifications");
                wrap.addView(tv, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                return wrap;
            }

            LinearLayout outer;
            TextView badge, titleTv, bodyTv;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView[]) {
                outer = (LinearLayout) convertView;
                TextView[] h = (TextView[]) convertView.getTag();
                badge = h[0]; titleTv = h[1]; bodyTv = h[2];
            } else {
                outer = new LinearLayout(CarnotPanelActivity.this);
                outer.setPadding(0, 0, 0, dp(8));
                LinearLayout card = makeRow();
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setBackground(makeBg(col(C_S2), col(C_PRS), col(C_LINE), 14, false));
                card.setPadding(dp(12), dp(10), dp(12), dp(10));

                badge = new TextView(CarnotPanelActivity.this);
                badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                badge.setTypeface(Typeface.DEFAULT_BOLD);
                badge.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(36), dp(36));
                blp.rightMargin = dp(12);
                card.addView(badge, blp);

                LinearLayout colBox = new LinearLayout(CarnotPanelActivity.this);
                colBox.setOrientation(LinearLayout.VERTICAL);

                titleTv = new TextView(CarnotPanelActivity.this);
                titleTv.setTextColor(col(C_INK));
                titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
                titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
                titleTv.setSingleLine(true);
                titleTv.setEllipsize(TextUtils.TruncateAt.END);
                colBox.addView(titleTv);

                bodyTv = new TextView(CarnotPanelActivity.this);
                bodyTv.setTextColor(col(C_SEC));
                bodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                bodyTv.setMaxLines(2);
                bodyTv.setEllipsize(TextUtils.TruncateAt.END);
                colBox.addView(bodyTv);

                card.addView(colBox, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                outer.addView(card, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                outer.setTag(new TextView[] { badge, titleTv, bodyTv });
            }

            CarnotNotificationListener.Entry e = notifs.get(pos);
            String appShort = CarnotNotificationListener.shortPkg(e.pkg);
            badge.setText(appShort.isEmpty() ? "N" : appShort.substring(0, 1).toUpperCase(Locale.ROOT));
            if (isMono) {
                badge.setTextColor(col(C_INK));
                badge.setBackground(makeCircle(col(C_S1)));
            } else {
                int[] tints = { col(C_ACC_T), cSkyT, col(C_OK_T), cAmbT, cRoseT };
                int[] fgs = { col(C_ACC), col(C_SKY), col(C_OK), col(C_AMB), col(C_ROSE) };
                int idx = Math.abs(e.pkg.hashCode()) % 5;
                badge.setTextColor(fgs[idx]);
                badge.setBackground(makeCircle(tints[idx]));
            }
            titleTv.setText(e.title.isEmpty() ? appShort : e.title);
            bodyTv.setText(e.text.isEmpty() ? appShort : e.text);
            return outer;
        }
    }
}
