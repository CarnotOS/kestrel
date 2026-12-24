package org.carnot.clock;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * CarnotClockActivity (CarnotOS Kestrel v1.2):
 * Visual bare-metal Chronometer adapting across all 8 CarnotOS themes.
 * Zero AndroidX/Compose/bitmaps, RGB_565, 0% background CPU.
 */
public final class CarnotClockActivity extends Activity {

    private static final String STYLE_KEY = "carnot_visual_style";
    private static final String DEFAULT_STYLE = "warm:color:waves";

    private static final int TAB_CLOCK = 0;
    private static final int TAB_TIMER = 1;
    private static final int TAB_LAP = 2;

    private static final int MSG_CLOCK_TICK = 1;
    private static final int MSG_TIMER_TICK = 2;
    private static final int MSG_SW_TICK = 3;
    private static final int MSG_ALERT_FLASH = 4;
    private static final long MAX_TIMER_MS = 99L * 3600L * 1000L;

    // 8 exact themes: idx = (cool ? 4 : 0) + (mono ? 2 : 0) + (dark ? 0 : 1)
    // 0:bg, 1:s1, 2:s2, 3:pressed, 4:hairline, 5:specular, 6:ink, 7:sec,
    // 8:accent, 9:accentInk, 10:ok, 11:accentTint, 12:amber, 13:amberTint, 14:rose, 15:roseTint
    private static final int[][] THEMES = {
        { 0xFF06070A, 0xFF101418, 0xFF181C20, 0xFF282C30, 0xFF282C30, 0xFF383C40, 0xFFF7F7F7, 0xFFA5A6A5,
          0xFFFF5918, 0xFFFFFFFF, 0xFF31D77B, 0xFF301810, 0xFFFFBE31, 0xFF282010, 0xFFFF4942, 0xFF301418 },
        { 0xFFF7F3EC, 0xFFEFEBE7, 0xFFFFFFFF, 0xFFE7E3DE, 0xFFD6D3CE, 0xFFFFFFFF, 0xFF181818, 0xFF525552,
          0xFFD94612, 0xFFFFFFFF, 0xFF0F8A47, 0xFFF7E3D6, 0xFF945500, 0xFFF7ECD6, 0xFFC62821, 0xFFF7DFDE },
        { 0xFF000000, 0xFF141416, 0xFF202024, 0xFF2E2E34, 0xFF2E2E34, 0xFF404048, 0xFFF5F5F5, 0xFFA1A1AA,
          0xFFF5F5F5, 0xFF0A0A0C, 0xFFFF5918, 0xFF26262A, 0xFFA1A1AA, 0xFF26262A, 0xFFF5F5F5, 0xFF2E2E34 },
        { 0xFFF4F1EA, 0xFFE8E4DC, 0xFFFFFEFA, 0xFFDBD6CC, 0xFFCFC9BD, 0xFFFFFFFF, 0xFF181818, 0xFF57534E,
          0xFF181818, 0xFFF4F1EA, 0xFF181818, 0xFFE2DDD3, 0xFF57534E, 0xFFE2DDD3, 0xFF181818, 0xFFDBD6CC },
        { 0xFF0B1020, 0xFF141E34, 0xFF202E4C, 0xFF2C3E64, 0xFF2A3B5E, 0xFF3B507A, 0xFFF0F6FF, 0xFF94A3B8,
          0xFF2DD4BF, 0xFF06201D, 0xFF34D399, 0xFF102E34, 0xFFFBBF24, 0xFF2B2416, 0xFFFB7185, 0xFF321828 },
        { 0xFFF3F7F6, 0xFFE5EFEC, 0xFFFFFFFF, 0xFFD7E6E2, 0xFFC7DBD5, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
          0xFF0D9488, 0xFFFFFFFF, 0xFF059669, 0xFFCCFBF1, 0xFFB45309, 0xFFFEF3C7, 0xFFE11D48, 0xFFFFE4E6 },
        { 0xFF121316, 0xFF1C1E23, 0xFF282B33, 0xFF363A44, 0xFF343842, 0xFF474C59, 0xFFF1F5F9, 0xFF94A3B8,
          0xFFE2E6EE, 0xFF121316, 0xFFCBD5E1, 0xFF2E323C, 0xFF94A3B8, 0xFF2E323C, 0xFFE2E6EE, 0xFF363A44 },
        { 0xFFF2F4F7, 0xFFE8ECF2, 0xFFFFFFFF, 0xFFDBE1EA, 0xFFCBD5E1, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
          0xFF0F172A, 0xFFFFFFFF, 0xFF334155, 0xFFDFE5EE, 0xFF475569, 0xFFDFE5EE, 0xFF0F172A, 0xFFDBE1EA }
    };

    private boolean dark, isMono;
    private String appliedSig = "";
    private int cCanvas, cSurf1, cSurf2, cPressed, cHairline, cSpecular;
    private int cInk, cSec, cAccent, cAccentInk, cOk, cAccentTint;
    private int cAmber, cAmberTint, cRose, cRoseTint;

    private static final class LapItem {
        final int number;
        final long deltaMs;
        final long totalMs;

        LapItem(int number, long deltaMs, long totalMs) {
            this.number = number;
            this.deltaMs = deltaMs;
            this.totalMs = totalMs;
        }
    }

    private int activeTab = TAB_CLOCK;
    private boolean resumed = false;

    private boolean timerRunning = false;
    private boolean timerFinished = false;
    private boolean alertPulse = false;
    private long timerInitialMs = 5L * 60_000L;
    private long timerRemainMs = 5L * 60_000L;
    private long timerEndRealtime = 0L;

    private boolean swRunning = false;
    private long swAccumMs = 0L;
    private long swStartRealtime = 0L;
    private long swLastLapTotalMs = 0L;
    private final List<LapItem> laps = new ArrayList<>();

    private SimpleDateFormat hmFmt, secFmt, dateFmt, utcFmt;

    private final LinearLayout[] tabWraps = new LinearLayout[3];
    private final TextView[] tabLabels = new TextView[3];
    private final View[] tabBars = new View[3];
    private final LinearLayout[] panels = new LinearLayout[3];

    private TextView clockHmView, clockSecView, clockDateView, clockLocalMeta, clockUtcMeta;
    private TimerRingView timerRing;
    private TextView timerDisplayView, timerStatusView, timerStartBtn, timerResetBtn;
    private final TextView[] presetBtns = new TextView[4];
    private final long[] presetValues = { 60_000L, 180_000L, 300_000L, 600_000L };
    private TextView swMainView, swMsView, swStatusView, swStartBtn, swLapBtn, swResetBtn;
    private LapAdapter lapAdapter;

    private final Handler handler = new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            if (!resumed) return;
            switch (msg.what) {
                case MSG_CLOCK_TICK:
                    if (activeTab == TAB_CLOCK) {
                        updateClockDisplay();
                        long delay = 1000L - (System.currentTimeMillis() % 1000L);
                        sendEmptyMessageDelayed(MSG_CLOCK_TICK, Math.max(50L, delay));
                    }
                    break;
                case MSG_TIMER_TICK:
                    if (timerRunning) {
                        syncTimerRemaining();
                        updateTimerDisplay();
                        if (timerRunning && activeTab == TAB_TIMER) {
                            sendEmptyMessageDelayed(MSG_TIMER_TICK, 80L);
                        }
                    }
                    break;
                case MSG_SW_TICK:
                    if (activeTab == TAB_LAP && swRunning) {
                        updateStopwatchDisplay();
                        sendEmptyMessageDelayed(MSG_SW_TICK, 33L);
                    }
                    break;
                case MSG_ALERT_FLASH:
                    if (timerFinished && activeTab == TAB_TIMER) {
                        alertPulse = !alertPulse;
                        updateTimerDisplay();
                        sendEmptyMessageDelayed(MSG_ALERT_FLASH, 450L);
                    }
                    break;
            }
        }
    };

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);
        initPalette();

        if (savedInstanceState != null) {
            activeTab = savedInstanceState.getInt("tab", TAB_CLOCK);
            timerRunning = savedInstanceState.getBoolean("tr", false);
            timerFinished = savedInstanceState.getBoolean("tf", false);
            timerInitialMs = savedInstanceState.getLong("ti", 5L * 60_000L);
            timerRemainMs = savedInstanceState.getLong("tm", 5L * 60_000L);
            timerEndRealtime = savedInstanceState.getLong("te", 0L);
            swRunning = savedInstanceState.getBoolean("sr", false);
            swAccumMs = savedInstanceState.getLong("sa", 0L);
            swStartRealtime = savedInstanceState.getLong("ss", 0L);
            swLastLapTotalMs = savedInstanceState.getLong("sl", 0L);
        }

        final int padH = dp(16);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cCanvas);
        root.setPadding(padH, dp(36), padH, dp(16));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = dp(36);
            int bottom = dp(16);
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
        });

        LinearLayout tabTray = new LinearLayout(this);
        tabTray.setOrientation(LinearLayout.HORIZONTAL);
        tabTray.setBackground(makeCard(cSurf1, cHairline, 16));
        tabTray.setPadding(dp(4), dp(4), dp(4), dp(4));

        String[] names = { "\uD83D\uDD52 Clock", "\u23F1\uFE0F Timer", "\u23F3 Lap" };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout wrap = new LinearLayout(this);
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setGravity(Gravity.CENTER);
            wrap.setPadding(dp(4), dp(10), dp(4), dp(7));
            attachHaptic(wrap, HapticFeedbackConstants.CLOCK_TICK);
            wrap.setOnClickListener(v -> selectTab(idx));

            TextView tv = new TextView(this);
            tv.setText(names[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            wrap.addView(tv);

            View bar = new View(this);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(24), dp(3));
            blp.topMargin = dp(5);
            wrap.addView(bar, blp);

            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) wlp.leftMargin = dp(4);
            tabTray.addView(wrap, wlp);

            tabWraps[i] = wrap;
            tabLabels[i] = tv;
            tabBars[i] = bar;
        }
        LinearLayout.LayoutParams trayLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trayLp.bottomMargin = dp(16);
        root.addView(tabTray, trayLp);

        panels[TAB_CLOCK] = buildClockPanel();
        panels[TAB_TIMER] = buildTimerPanel();
        panels[TAB_LAP] = buildStopwatchPanel();
        for (int i = 0; i < 3; i++) {
            root.addView(panels[i], new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        setContentView(root);
        applySystemBars();
        selectTab(activeTab);
    }

    private String readStyleRaw() {
        try {
            String raw = Settings.System.getString(getContentResolver(), STYLE_KEY);
            if (raw != null && !raw.trim().isEmpty()) return raw.trim();
        } catch (Throwable ignored) {}
        return DEFAULT_STYLE;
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
        boolean isCool = parts.length > 0 && "cool".equalsIgnoreCase(parts[0].trim());
        isMono = parts.length > 1 && "mono".equalsIgnoreCase(parts[1].trim());

        int[] t = THEMES[(isCool ? 4 : 0) + (isMono ? 2 : 0) + (dark ? 0 : 1)];
        cCanvas = t[0]; cSurf1 = t[1]; cSurf2 = t[2]; cPressed = t[3];
        cHairline = t[4]; cSpecular = t[5]; cInk = t[6]; cSec = t[7];
        cAccent = t[8]; cAccentInk = t[9]; cOk = t[10]; cAccentTint = t[11];
        cAmber = t[12]; cAmberTint = t[13]; cRose = t[14]; cRoseTint = t[15];
    }

    @SuppressWarnings("deprecation")
    private void applySystemBars() {
        try {
            getWindow().getDecorView();
            getWindow().setStatusBarColor(cCanvas);
            getWindow().setNavigationBarColor(cCanvas);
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

    private LinearLayout buildClockPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setGravity(Gravity.CENTER);
        p.setPadding(dp(4), dp(8), dp(4), dp(28));

        LinearLayout timeRow = new LinearLayout(this);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        timeRow.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);

        clockHmView = new TextView(this);
        clockHmView.setTextColor(cInk);
        clockHmView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 66);
        clockHmView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clockHmView.setFontFeatureSettings("tnum");
        clockHmView.setLetterSpacing(-0.03f);
        timeRow.addView(clockHmView);

        clockSecView = new TextView(this);
        clockSecView.setTextColor(cSec);
        clockSecView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        clockSecView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clockSecView.setFontFeatureSettings("tnum");
        clockSecView.setPadding(dp(3), 0, 0, dp(10));
        timeRow.addView(clockSecView);
        p.addView(timeRow);

        clockDateView = new TextView(this);
        clockDateView.setTextColor(cInk);
        clockDateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        clockDateView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        clockDateView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(8);
        dlp.bottomMargin = dp(28);
        p.addView(clockDateView, dlp);

        LinearLayout infoCard = new LinearLayout(this);
        infoCard.setOrientation(LinearLayout.VERTICAL);
        infoCard.setBackground(makeCard(cSurf1, cHairline, 16));
        infoCard.setPadding(dp(16), dp(14), dp(16), dp(14));

        clockLocalMeta = new TextView(this);
        clockLocalMeta.setTextColor(cInk);
        clockLocalMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        clockLocalMeta.setFontFeatureSettings("tnum");
        infoCard.addView(clockLocalMeta);

        View div = new View(this);
        div.setBackgroundColor(cHairline);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        divLp.topMargin = dp(10);
        divLp.bottomMargin = dp(10);
        infoCard.addView(div, divLp);

        clockUtcMeta = new TextView(this);
        clockUtcMeta.setTextColor(cSec);
        clockUtcMeta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clockUtcMeta.setFontFeatureSettings("tnum");
        infoCard.addView(clockUtcMeta);

        p.addView(infoCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return p;
    }

    private LinearLayout buildTimerPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setGravity(Gravity.CENTER_HORIZONTAL);

        FrameLayout ringWrap = new FrameLayout(this);
        timerRing = new TimerRingView(this);
        ringWrap.addView(timerRing, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout centerBox = new LinearLayout(this);
        centerBox.setOrientation(LinearLayout.VERTICAL);
        centerBox.setGravity(Gravity.CENTER);

        timerDisplayView = new TextView(this);
        timerDisplayView.setTextColor(cInk);
        timerDisplayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 44);
        timerDisplayView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        timerDisplayView.setFontFeatureSettings("tnum");
        timerDisplayView.setLetterSpacing(-0.02f);
        timerDisplayView.setGravity(Gravity.CENTER);
        centerBox.addView(timerDisplayView);

        timerStatusView = new TextView(this);
        timerStatusView.setTextColor(cSec);
        timerStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        timerStatusView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        timerStatusView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(4);
        centerBox.addView(timerStatusView, slp);

        ringWrap.addView(centerBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(226), dp(226));
        rlp.topMargin = dp(6);
        rlp.bottomMargin = dp(18);
        p.addView(ringWrap, rlp);

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] pLabels = { "1m", "3m", "5m", "10m" };
        for (int i = 0; i < 4; i++) {
            final long ms = presetValues[i];
            TextView chip = makePillBtn(pLabels[i], cSurf2, cPressed, cHairline, cInk, 14, 20, false,
                    HapticFeedbackConstants.CLOCK_TICK, v -> setTimerPreset(ms));
            presetBtns[i] = chip;
            addWeighted(presetRow, chip, i > 0, dp(8));
        }
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.bottomMargin = dp(10);
        p.addView(presetRow, prLp);

        LinearLayout stepRow = new LinearLayout(this);
        stepRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView minus1 = makePillBtn("-1m", cSurf1, cPressed, cHairline, cSec, 14, 18, false,
                HapticFeedbackConstants.CLOCK_TICK, v -> adjustTimer(-60_000L));
        TextView plus1 = makePillBtn("+1m", cSurf1, cPressed, cHairline, cInk, 14, 18, false,
                HapticFeedbackConstants.CLOCK_TICK, v -> adjustTimer(60_000L));
        addWeighted(stepRow, minus1, false, dp(8));
        addWeighted(stepRow, plus1, true, dp(8));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.bottomMargin = dp(16);
        p.addView(stepRow, stLp);

        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        int confirmHaptic = Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.CLOCK_TICK;
        timerStartBtn = makePillBtn("\u25B6 Start", cAccent, cPressed, cAccent, cAccentInk, 16, 26, true,
                confirmHaptic, v -> toggleTimer());
        timerStartBtn.setPadding(dp(12), dp(15), dp(12), dp(15));
        timerResetBtn = makePillBtn("\u21BA Reset", cSurf2, cPressed, cHairline, cInk, 15, 26, false,
                HapticFeedbackConstants.CLOCK_TICK, v -> resetTimer());
        timerResetBtn.setPadding(dp(12), dp(15), dp(12), dp(15));
        addWeighted(ctrlRow, timerStartBtn, false, dp(10));
        addWeighted(ctrlRow, timerResetBtn, true, dp(10));
        p.addView(ctrlRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return p;
    }

    private LinearLayout buildStopwatchPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackground(makeCard(cSurf1, cHairline, 20));
        card.setPadding(dp(16), dp(26), dp(16), dp(20));

        LinearLayout readRow = new LinearLayout(this);
        readRow.setOrientation(LinearLayout.HORIZONTAL);
        readRow.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);

        swMainView = new TextView(this);
        swMainView.setTextColor(cInk);
        swMainView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 52);
        swMainView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        swMainView.setFontFeatureSettings("tnum");
        swMainView.setLetterSpacing(-0.02f);
        readRow.addView(swMainView);

        swMsView = new TextView(this);
        swMsView.setTextColor(isMono ? cSec : cAccent);
        swMsView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        swMsView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        swMsView.setFontFeatureSettings("tnum");
        swMsView.setPadding(dp(2), 0, 0, dp(7));
        readRow.addView(swMsView);
        card.addView(readRow);

        swStatusView = new TextView(this);
        swStatusView.setTextColor(cSec);
        swStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        swStatusView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        swStatusView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(6);
        card.addView(swStatusView, stLp);

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = dp(14);
        p.addView(card, cLp);

        LinearLayout ctrls = new LinearLayout(this);
        ctrls.setOrientation(LinearLayout.HORIZONTAL);
        int confirmHaptic = Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.CLOCK_TICK;
        swStartBtn = makePillBtn("\u25B6 Start", cAccent, cPressed, cAccent, cAccentInk, 15, 24, true,
                confirmHaptic, v -> toggleStopwatch());
        swStartBtn.setPadding(dp(8), dp(14), dp(8), dp(14));
        swLapBtn = makePillBtn("\uD83C\uDFC1 Lap", cSurf2, cPressed, cHairline, cInk, 14, 24, false,
                HapticFeedbackConstants.CLOCK_TICK, v -> recordLap());
        swLapBtn.setPadding(dp(8), dp(14), dp(8), dp(14));
        swResetBtn = makePillBtn("\u21BA Reset", cSurf2, cPressed, cHairline, cSec, 14, 24, false,
                HapticFeedbackConstants.CLOCK_TICK, v -> resetStopwatch());
        swResetBtn.setPadding(dp(8), dp(14), dp(8), dp(14));
        addWeighted(ctrls, swStartBtn, false, dp(8));
        addWeighted(ctrls, swLapBtn, true, dp(8));
        addWeighted(ctrls, swResetBtn, true, dp(8));

        LinearLayout.LayoutParams ctrlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctrlLp.bottomMargin = dp(12);
        p.addView(ctrls, ctrlLp);

        ListView lapList = new ListView(this);
        lapList.setDivider(null);
        lapList.setDividerHeight(0);
        lapList.setCacheColorHint(cCanvas);
        lapAdapter = new LapAdapter();
        lapList.setAdapter(lapAdapter);
        p.addView(lapList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return p;
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("tab", activeTab);
        out.putBoolean("tr", timerRunning);
        out.putBoolean("tf", timerFinished);
        out.putLong("ti", timerInitialMs);
        out.putLong("tm", timerRemainMs);
        out.putLong("te", timerEndRealtime);
        out.putBoolean("sr", swRunning);
        out.putLong("sa", swAccumMs);
        out.putLong("ss", swStartRealtime);
        out.putLong("sl", swLastLapTotalMs);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!currentStyleSig().equals(appliedSig)) {
            recreate();
            return;
        }
        resumed = true;
        if (timerRunning) syncTimerRemaining();
        refreshActiveTabAndSchedule();
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacksAndMessages(null);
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
        releaseHiddenMemory();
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
        hmFmt = null;
        secFmt = null;
        dateFmt = null;
        utcFmt = null;
        if (!resumed) {
            handler.removeCallbacksAndMessages(null);
            if (timerRing != null) timerRing.releaseCanvas();
        }
    }

    private void selectTab(int idx) {
        activeTab = idx;
        for (int i = 0; i < 3; i++) {
            boolean sel = (i == idx);
            tabWraps[i].setBackground(sel ? makeCard(cSurf2, cHairline, 12) : null);
            tabLabels[i].setTextColor(sel ? cInk : cSec);
            tabLabels[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            tabBars[i].setBackground(sel ? makeCard(cAccent, cAccent, 2) : null);
            panels[i].setVisibility(sel ? View.VISIBLE : View.GONE);
        }
        refreshActiveTabAndSchedule();
    }

    private void refreshActiveTabAndSchedule() {
        handler.removeCallbacksAndMessages(null);
        if (activeTab == TAB_CLOCK) {
            updateClockDisplay();
            if (resumed) {
                long delay = 1000L - (System.currentTimeMillis() % 1000L);
                handler.sendEmptyMessageDelayed(MSG_CLOCK_TICK, Math.max(50L, delay));
            }
        } else if (activeTab == TAB_TIMER) {
            if (timerRunning) syncTimerRemaining();
            updateTimerDisplay();
            if (resumed) {
                if (timerRunning) handler.sendEmptyMessageDelayed(MSG_TIMER_TICK, 80L);
                else if (timerFinished) handler.sendEmptyMessageDelayed(MSG_ALERT_FLASH, 450L);
            }
        } else {
            updateStopwatchDisplay();
            if (resumed && swRunning) handler.sendEmptyMessageDelayed(MSG_SW_TICK, 33L);
        }
    }

    private void updateClockDisplay() {
        if (hmFmt == null) hmFmt = new SimpleDateFormat("HH:mm", Locale.US);
        if (secFmt == null) secFmt = new SimpleDateFormat(":ss", Locale.US);
        if (dateFmt == null) dateFmt = new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault());
        if (utcFmt == null) {
            utcFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
            utcFmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        }

        Date now = new Date();
        TimeZone tz = TimeZone.getDefault();
        hmFmt.setTimeZone(tz); secFmt.setTimeZone(tz); dateFmt.setTimeZone(tz);

        clockHmView.setText(hmFmt.format(now));
        clockSecView.setText(secFmt.format(now));
        clockDateView.setText(dateFmt.format(now));

        int offsetMs = tz.getOffset(now.getTime());
        int sign = offsetMs >= 0 ? 1 : -1;
        int absMin = Math.abs(offsetMs) / 60000;
        String off = String.format(Locale.US, "UTC%s%02d:%02d",
                sign >= 0 ? "+" : "-", absMin / 60, absMin % 60);
        String shortName = tz.getDisplayName(tz.inDaylightTime(now), TimeZone.SHORT, Locale.getDefault());
        clockLocalMeta.setText("\uD83C\uDF0D  " + shortName + " \u00B7 " + off + " \u00B7 " + tz.getID());
        clockUtcMeta.setText("\uD83C\uDF10  UTC  " + utcFmt.format(now));
    }

    private void syncTimerRemaining() {
        if (!timerRunning) return;
        long rem = timerEndRealtime - SystemClock.elapsedRealtime();
        if (rem <= 0L) {
            timerRemainMs = 0L;
            timerRunning = false;
            timerFinished = true;
            alertPulse = true;
            handler.removeMessages(MSG_TIMER_TICK);
            if (resumed && activeTab == TAB_TIMER) {
                handler.removeMessages(MSG_ALERT_FLASH);
                handler.sendEmptyMessageDelayed(MSG_ALERT_FLASH, 450L);
            }
        } else {
            timerRemainMs = rem;
        }
    }

    private void setTimerPreset(long ms) {
        timerRunning = false;
        timerFinished = false;
        alertPulse = false;
        timerInitialMs = ms;
        timerRemainMs = ms;
        handler.removeMessages(MSG_TIMER_TICK);
        handler.removeMessages(MSG_ALERT_FLASH);
        updateTimerDisplay();
    }

    private void adjustTimer(long deltaMs) {
        if (timerFinished) {
            timerFinished = false;
            alertPulse = false;
            handler.removeMessages(MSG_ALERT_FLASH);
        }
        if (timerRunning) {
            syncTimerRemaining();
            if (!timerRunning) return;
            long next = Math.max(0L, Math.min(MAX_TIMER_MS, timerRemainMs + deltaMs));
            timerRemainMs = next;
            if (next > timerInitialMs) timerInitialMs = next;
            if (next == 0L) {
                timerRunning = false;
                timerFinished = true;
                alertPulse = true;
                handler.removeMessages(MSG_TIMER_TICK);
                if (resumed && activeTab == TAB_TIMER) handler.sendEmptyMessageDelayed(MSG_ALERT_FLASH, 450L);
            } else {
                timerEndRealtime = SystemClock.elapsedRealtime() + next;
            }
        } else {
            boolean wasIdle = (timerRemainMs == timerInitialMs);
            long next = Math.max(0L, Math.min(MAX_TIMER_MS, timerRemainMs + deltaMs));
            timerRemainMs = next;
            if (wasIdle || next > timerInitialMs) timerInitialMs = next;
        }
        updateTimerDisplay();
    }

    private void toggleTimer() {
        if (timerFinished) { resetTimer(); return; }
        if (timerRunning) {
            syncTimerRemaining();
            timerRunning = false;
            handler.removeMessages(MSG_TIMER_TICK);
        } else {
            if (timerRemainMs <= 0L) return;
            if (timerInitialMs < timerRemainMs) timerInitialMs = timerRemainMs;
            timerEndRealtime = SystemClock.elapsedRealtime() + timerRemainMs;
            timerRunning = true;
            if (resumed && activeTab == TAB_TIMER) {
                handler.removeMessages(MSG_TIMER_TICK);
                handler.sendEmptyMessageDelayed(MSG_TIMER_TICK, 80L);
            }
        }
        updateTimerDisplay();
    }

    private void resetTimer() {
        timerRunning = false;
        timerFinished = false;
        alertPulse = false;
        if (timerInitialMs <= 0L) timerInitialMs = 5L * 60_000L;
        timerRemainMs = timerInitialMs;
        handler.removeMessages(MSG_TIMER_TICK);
        handler.removeMessages(MSG_ALERT_FLASH);
        updateTimerDisplay();
    }

    private void updateTimerDisplay() {
        timerDisplayView.setText(formatTimer(timerRemainMs));
        for (int i = 0; i < presetBtns.length; i++) {
            boolean active = (!timerRunning && !timerFinished
                    && timerInitialMs == presetValues[i] && timerRemainMs == presetValues[i]);
            presetBtns[i].setBackground(makePillBg(
                    active ? cAccentTint : cSurf2, cPressed, active ? cAccent : cHairline, 20));
            presetBtns[i].setTextColor(active ? (isMono ? cInk : cAccent) : cInk);
        }
        if (timerFinished) {
            timerStatusView.setText("\u23F0 Time's up!");
            timerStatusView.setTextColor(cRose);
            timerStartBtn.setText("\u2715 Dismiss");
            timerStartBtn.setBackground(makeMachinedBg(cRose, cRoseTint, cRose, cRose, 26));
            timerStartBtn.setTextColor(isMono ? cAccentInk : Color.WHITE);
        } else if (timerRunning) {
            timerStatusView.setText("Running");
            timerStatusView.setTextColor(cOk);
            timerStartBtn.setText("\u23F8 Pause");
            if (isMono) {
                timerStartBtn.setBackground(makeMachinedBg(cSurf2, cPressed, cAccent, cSpecular, 26));
                timerStartBtn.setTextColor(cInk);
            } else {
                timerStartBtn.setBackground(makeMachinedBg(cAmber, cAmberTint, cAmber, cAmber, 26));
                timerStartBtn.setTextColor(dark ? 0xFF080808 : Color.WHITE);
            }
        } else {
            boolean paused = (timerRemainMs < timerInitialMs && timerRemainMs > 0L);
            timerStatusView.setText(paused ? "Paused" : "Ready");
            timerStatusView.setTextColor(paused ? cAmber : cSec);
            timerStartBtn.setText(paused ? "\u25B6 Resume" : "\u25B6 Start");
            int fill = timerRemainMs > 0L ? cAccent : cSurf1;
            timerStartBtn.setBackground(makeMachinedBg(fill, cPressed, fill, fill, 26));
            timerStartBtn.setTextColor(timerRemainMs > 0L ? cAccentInk : cSec);
        }
        timerRing.invalidate();
    }

    private static String formatTimer(long ms) {
        if (ms <= 0L) return "00:00";
        long totalSec = (ms + 999L) / 1000L;
        long hrs = totalSec / 3600L, mins = (totalSec % 3600L) / 60L, secs = totalSec % 60L;
        return (hrs > 0L)
                ? String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
                : String.format(Locale.US, "%02d:%02d", mins, secs);
    }

    private long getStopwatchElapsedMs() {
        return swRunning ? (swAccumMs + Math.max(0L, SystemClock.elapsedRealtime() - swStartRealtime)) : swAccumMs;
    }

    private void toggleStopwatch() {
        if (swRunning) {
            swAccumMs = getStopwatchElapsedMs();
            swRunning = false;
            handler.removeMessages(MSG_SW_TICK);
        } else {
            swStartRealtime = SystemClock.elapsedRealtime();
            swRunning = true;
            if (resumed && activeTab == TAB_LAP) {
                handler.removeMessages(MSG_SW_TICK);
                handler.sendEmptyMessageDelayed(MSG_SW_TICK, 33L);
            }
        }
        updateStopwatchDisplay();
    }

    private void recordLap() {
        long total = getStopwatchElapsedMs();
        if (total <= 0L) return;
        long delta = Math.max(0L, total - swLastLapTotalMs);
        swLastLapTotalMs = total;
        laps.add(0, new LapItem(laps.size() + 1, delta, total));
        lapAdapter.notifyDataSetChanged();
        updateStopwatchDisplay();
    }

    private void resetStopwatch() {
        swRunning = false; swAccumMs = 0L; swStartRealtime = 0L; swLastLapTotalMs = 0L;
        handler.removeMessages(MSG_SW_TICK);
        if (!laps.isEmpty()) { laps.clear(); lapAdapter.notifyDataSetChanged(); }
        updateStopwatchDisplay();
    }

    private void updateStopwatchDisplay() {
        long elapsed = getStopwatchElapsedMs();
        long totalSec = elapsed / 1000L, remMs = elapsed % 1000L;
        long hrs = totalSec / 3600L, mins = (totalSec % 3600L) / 60L, secs = totalSec % 60L;

        swMainView.setText(hrs > 0L
                ? String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
                : String.format(Locale.US, "%02d:%02d", mins, secs));
        swMsView.setText(String.format(Locale.US, ".%03d", remMs));

        if (swRunning) {
            swStatusView.setText("\u25CF Running");
            swStatusView.setTextColor(cOk);
            swStartBtn.setText("\u23F8 Pause");
            if (isMono) {
                swStartBtn.setBackground(makeMachinedBg(cSurf2, cPressed, cAccent, cSpecular, 24));
                swStartBtn.setTextColor(cInk);
            } else {
                swStartBtn.setBackground(makeMachinedBg(cAmber, cAmberTint, cAmber, cAmber, 24));
                swStartBtn.setTextColor(dark ? 0xFF080808 : Color.WHITE);
            }
        } else if (elapsed > 0L) {
            swStatusView.setText("\u25CF Paused");
            swStatusView.setTextColor(cAmber);
            swStartBtn.setText("\u25B6 Resume");
            swStartBtn.setBackground(makeMachinedBg(cAccent, cAccentTint, cAccent, cAccent, 24));
            swStartBtn.setTextColor(cAccentInk);
        } else {
            swStatusView.setText("Ready");
            swStatusView.setTextColor(cSec);
            swStartBtn.setText("\u25B6 Start");
            swStartBtn.setBackground(makeMachinedBg(cAccent, cAccentTint, cAccent, cAccent, 24));
            swStartBtn.setTextColor(cAccentInk);
        }

        boolean hasTime = elapsed > 0L;
        swLapBtn.setTextColor(hasTime ? cInk : cSec);
        swResetBtn.setTextColor((hasTime || !laps.isEmpty()) ? cRose : cSec);
    }

    private static String formatMillis(long ms) {
        if (ms < 0L) ms = 0L;
        long totalSec = ms / 1000L, remMs = ms % 1000L;
        long hrs = totalSec / 3600L, mins = (totalSec % 3600L) / 60L, secs = totalSec % 60L;
        return (hrs > 0L)
                ? String.format(Locale.US, "%d:%02d:%02d.%03d", hrs, mins, secs, remMs)
                : String.format(Locale.US, "%02d:%02d.%03d", mins, secs, remMs);
    }

    private TextView makePillBtn(String text, int fill, int press, int stroke, int fg,
            int sp, int radDp, boolean bold, int haptic, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(12), dp(8), dp(12));
        tv.setBackground(makePillBg(fill, press, stroke, radDp));
        attachHaptic(tv, haptic);
        tv.setOnClickListener(click);
        return tv;
    }

    private void addWeighted(LinearLayout row, View child, boolean leftGap, int gapPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (leftGap) lp.leftMargin = gapPx;
        row.addView(child, lp);
    }

    private void attachHaptic(View v, final int feedback) {
        v.setOnTouchListener((view, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) view.performHapticFeedback(feedback);
            return false;
        });
    }

    private Drawable makeCard(int fill, int stroke, int radDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radDp));
        d.setStroke(1, stroke);
        return d;
    }

    private Drawable makePillBg(int fill, int pressed, int stroke, int radDp) {
        float r = dp(radDp);
        GradientDrawable norm = new GradientDrawable();
        norm.setColor(fill); norm.setCornerRadius(r); norm.setStroke(1, stroke);
        GradientDrawable prs = new GradientDrawable();
        prs.setColor(pressed); prs.setCornerRadius(r); prs.setStroke(1, cSpecular);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, prs);
        sld.addState(new int[0], norm);
        return sld;
    }

    private Drawable makeMachinedBg(int fill, int pressed, int stroke, int specular, int radDp) {
        float r = dp(radDp);
        GradientDrawable rim = new GradientDrawable();
        rim.setColor(specular); rim.setCornerRadius(r);
        GradientDrawable body = new GradientDrawable();
        body.setColor(fill); body.setCornerRadius(r); body.setStroke(1, stroke);
        LayerDrawable norm = new LayerDrawable(new Drawable[] { rim, body });
        norm.setLayerInset(1, 0, 1, 0, 0);
        GradientDrawable prs = new GradientDrawable();
        prs.setColor(pressed); prs.setCornerRadius(r); prs.setStroke(1, specular);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, prs);
        sld.addState(new int[0], norm);
        return sld;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class TimerRingView extends View {
        private Paint bgPaint, trackPaint, arcPaint, tickPaint;
        private RectF arcBounds;

        TimerRingView(Context ctx) {
            super(ctx);
        }

        void releaseCanvas() {
            bgPaint = null;
            trackPaint = null;
            arcPaint = null;
            tickPaint = null;
            arcBounds = null;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            if (bgPaint == null) {
                bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                trackPaint.setStyle(Paint.Style.STROKE);
                arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                arcPaint.setStyle(Paint.Style.STROKE);
                arcPaint.setStrokeCap(Paint.Cap.ROUND);
                tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                tickPaint.setStyle(Paint.Style.STROKE);
                tickPaint.setStrokeWidth(1.5f);
                arcBounds = new RectF();
            }

            float cx = w * 0.5f, cy = h * 0.5f;
            float stroke = dp(7);
            float radius = Math.min(cx, cy) - dp(14);

            bgPaint.setColor(timerFinished ? (alertPulse ? cRoseTint : cSurf1) : cSurf1);
            c.drawCircle(cx, cy, radius - dp(8), bgPaint);

            tickPaint.setColor(cHairline);
            float outerR = radius + dp(10), innerR = radius + dp(6);
            for (int i = 0; i < 36; i++) {
                double ang = (i * Math.PI * 2.0) / 36.0;
                float cos = (float) Math.cos(ang), sin = (float) Math.sin(ang);
                float lenIn = (i % 9 == 0) ? (innerR - dp(2)) : innerR;
                c.drawLine(cx + cos * lenIn, cy + sin * lenIn, cx + cos * outerR, cy + sin * outerR, tickPaint);
            }

            arcBounds.set(cx - radius, cy - radius, cx + radius, cy + radius);
            trackPaint.setColor(cSurf2);
            trackPaint.setStrokeWidth(stroke);
            c.drawArc(arcBounds, 0f, 360f, false, trackPaint);

            float frac = (timerInitialMs > 0L)
                    ? Math.max(0f, Math.min(1f, (float) timerRemainMs / (float) timerInitialMs)) : 0f;
            if (timerFinished) {
                arcPaint.setColor(alertPulse ? cRose : cHairline);
                arcPaint.setStrokeWidth(stroke);
                c.drawArc(arcBounds, -90f, 360f, false, arcPaint);
            } else if (frac > 0f) {
                boolean paused = (!timerRunning && timerRemainMs < timerInitialMs);
                arcPaint.setColor(paused ? cAmber : cAccent);
                arcPaint.setStrokeWidth(stroke);
                c.drawArc(arcBounds, -90f, 360f * frac, false, arcPaint);
            }
        }
    }

    private final class LapAdapter extends BaseAdapter {
        @Override public int getCount() { return laps.size(); }
        @Override public Object getItem(int pos) { return laps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            LinearLayout outer;
            TextView numTv, deltaTv, totalTv;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof TextView[]) {
                outer = (LinearLayout) convertView;
                TextView[] h = (TextView[]) convertView.getTag();
                numTv = h[0]; deltaTv = h[1]; totalTv = h[2];
            } else {
                outer = new LinearLayout(CarnotClockActivity.this);
                outer.setPadding(0, 0, 0, dp(6));
                LinearLayout row = new LinearLayout(CarnotClockActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setBackground(makeCard(cSurf2, cHairline, 12));
                row.setPadding(dp(14), dp(11), dp(14), dp(11));

                numTv = new TextView(CarnotClockActivity.this);
                numTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                numTv.setFontFeatureSettings("tnum");
                numTv.setTextColor(cSec);
                row.addView(numTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));

                deltaTv = new TextView(CarnotClockActivity.this);
                deltaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                deltaTv.setFontFeatureSettings("tnum");
                deltaTv.setGravity(Gravity.CENTER);
                row.addView(deltaTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f));

                totalTv = new TextView(CarnotClockActivity.this);
                totalTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                totalTv.setFontFeatureSettings("tnum");
                totalTv.setTextColor(cInk);
                totalTv.setGravity(Gravity.END);
                row.addView(totalTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f));

                outer.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                outer.setTag(new TextView[] { numTv, deltaTv, totalTv });
            }

            long minD = Long.MAX_VALUE, maxD = Long.MIN_VALUE;
            if (laps.size() >= 2) {
                for (LapItem l : laps) {
                    if (l.deltaMs < minD) minD = l.deltaMs;
                    if (l.deltaMs > maxD) maxD = l.deltaMs;
                }
            }
            LapItem item = laps.get(pos);
            numTv.setText(String.format(Locale.US, "#%02d", item.number));
            deltaTv.setText("+" + formatMillis(item.deltaMs));
            if (laps.size() >= 2 && item.deltaMs == minD) deltaTv.setTextColor(cOk);
            else if (laps.size() >= 2 && item.deltaMs == maxD) deltaTv.setTextColor(cAmber);
            else deltaTv.setTextColor(cSec);
            totalTv.setText(formatMillis(item.totalMs));
            return outer;
        }
    }
}
