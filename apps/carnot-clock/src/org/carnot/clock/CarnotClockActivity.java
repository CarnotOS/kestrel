package org.carnot.clock;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.BaseAdapter;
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
 * CarnotClockActivity (CarnotOS Kestrel):
 * Bare-metal OLED Clock + Stopwatch + Timer replacing 38 MB DeskClock.
 * Zero AndroidX, zero Compose, zero cached bitmaps, RGB_565 CPU rendering,
 * and 0% background CPU (all handler ticks stop cleanly on pause/background).
 */
public final class CarnotClockActivity extends Activity {

    private static final int TAB_CLOCK = 0;
    private static final int TAB_STOPWATCH = 1;
    private static final int TAB_TIMER = 2;

    private static final int MSG_CLOCK_TICK = 1;
    private static final int MSG_SW_TICK = 2;
    private static final int MSG_TIMER_TICK = 3;
    private static final int MSG_ALERT_FLASH = 4;

    private static final long MAX_TIMER_MS = 99L * 3600L * 1000L;

    private static final int BG_SURFACE = Color.rgb(18, 22, 26);
    private static final int BG_BTN = Color.rgb(26, 31, 38);
    private static final int BG_MINT_DARK = Color.rgb(18, 44, 34);
    private static final int BG_AMBER_DARK = Color.rgb(50, 36, 14);
    private static final int BG_CORAL_DARK = Color.rgb(52, 20, 22);
    private static final int BG_ALERT_A = Color.rgb(88, 22, 24);
    private static final int BG_ALERT_B = Color.rgb(40, 12, 14);

    private static final int TXT_PRIMARY = Color.rgb(240, 244, 248);
    private static final int TXT_MUTED = Color.rgb(142, 154, 166);
    private static final int TXT_DIM = Color.rgb(78, 86, 94);
    private static final int TXT_MINT = Color.rgb(120, 224, 172);
    private static final int TXT_AMBER = Color.rgb(245, 198, 110);
    private static final int TXT_CORAL = Color.rgb(248, 128, 124);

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

    // Stopwatch state (monotonic elapsedRealtime; ticks pause in background -> 0% BG CPU)
    private boolean swRunning = false;
    private long swAccumMs = 0L;
    private long swStartRealtime = 0L;
    private long swLastLapTotalMs = 0L;
    private final List<LapItem> laps = new ArrayList<>();

    // Timer state
    private boolean timerRunning = false;
    private boolean timerFinished = false;
    private boolean alertPulse = false;
    private long timerInitialMs = 5L * 60L * 1000L;
    private long timerRemainMs = 5L * 60L * 1000L;
    private long timerEndRealtime = 0L;

    // Cached formatters (released in onTrimMemory)
    private SimpleDateFormat clockFmt;
    private SimpleDateFormat dateFmt;
    private SimpleDateFormat utcFmt;

    // UI references
    private final TextView[] tabBtns = new TextView[3];
    private final LinearLayout[] panels = new LinearLayout[3];

    private TextView clockTimeView;
    private TextView clockDateView;
    private TextView clockTzView;
    private TextView clockUtcView;

    private TextView swDisplayView;
    private TextView swStatusView;
    private TextView swStartBtn;
    private TextView swLapBtn;
    private TextView swResetBtn;
    private LinearLayout swLapHeader;
    private TextView swLapCountTv;
    private LapAdapter lapAdapter;

    private LinearLayout timerCard;
    private TextView timerDisplayView;
    private TextView timerStatusView;
    private View timerBarFill;
    private View timerBarEmpty;
    private TextView timerStartBtn;
    private TextView timerResetBtn;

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
                case MSG_SW_TICK:
                    if (activeTab == TAB_STOPWATCH && swRunning) {
                        updateStopwatchDisplay();
                        sendEmptyMessageDelayed(MSG_SW_TICK, 33L);
                    }
                    break;
                case MSG_TIMER_TICK:
                    if (timerRunning) {
                        syncTimerRemaining();
                        updateTimerDisplay();
                        if (timerRunning && activeTab == TAB_TIMER) {
                            sendEmptyMessageDelayed(MSG_TIMER_TICK, 100L);
                        }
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
        try {
            getWindow().setStatusBarColor(Color.BLACK);
            getWindow().setNavigationBarColor(Color.BLACK);
        } catch (Throwable ignored) {}

        final int padH = dp(16);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(padH, dp(36), padH, dp(16));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = dp(36);
            int bottom = dp(16);
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = Math.max(dp(10), bars.top + dp(8));
                bottom = Math.max(dp(10), bars.bottom + dp(8));
            } else {
                top = Math.max(dp(10), insets.getSystemWindowInsetTop() + dp(8));
                bottom = Math.max(dp(10), insets.getSystemWindowInsetBottom() + dp(8));
            }
            v.setPadding(padH, top, padH, bottom);
            return insets;
        });

        // 1. Crisp 3-tab bar: Clock | Stopwatch | Timer
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        String[] tabNames = new String[] { "Clock", "Stopwatch", "Timer" };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView tv = new TextView(this);
            tv.setText(tabNames[i]);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(6), dp(12), dp(6), dp(12));
            tv.setOnClickListener(v -> selectTab(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = dp(6);
            tabBar.addView(tv, lp);
            tabBtns[i] = tv;
        }
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tbLp.bottomMargin = dp(16);
        root.addView(tabBar, tbLp);

        // 2. Three lightweight content panels
        panels[TAB_CLOCK] = buildClockPanel();
        panels[TAB_STOPWATCH] = buildStopwatchPanel();
        panels[TAB_TIMER] = buildTimerPanel();

        for (int i = 0; i < 3; i++) {
            root.addView(panels[i], new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }

        setContentView(root);
        selectTab(TAB_CLOCK);
    }

    private LinearLayout buildClockPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);
        p.setGravity(Gravity.CENTER);
        p.setPadding(dp(8), dp(12), dp(8), dp(24));

        clockTimeView = new TextView(this);
        clockTimeView.setTextColor(Color.WHITE);
        clockTimeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 58);
        clockTimeView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clockTimeView.setFontFeatureSettings("tnum");
        clockTimeView.setGravity(Gravity.CENTER);
        p.addView(clockTimeView);

        clockDateView = new TextView(this);
        clockDateView.setTextColor(TXT_PRIMARY);
        clockDateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        clockDateView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dateLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dateLp.topMargin = dp(10);
        dateLp.bottomMargin = dp(22);
        p.addView(clockDateView, dateLp);

        clockTzView = new TextView(this);
        clockTzView.setTextColor(TXT_MINT);
        clockTzView.setBackgroundColor(BG_SURFACE);
        clockTzView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clockTzView.setTypeface(Typeface.MONOSPACE);
        clockTzView.setGravity(Gravity.CENTER);
        clockTzView.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams tzLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tzLp.bottomMargin = dp(10);
        p.addView(clockTzView, tzLp);

        clockUtcView = new TextView(this);
        clockUtcView.setTextColor(TXT_MUTED);
        clockUtcView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        clockUtcView.setTypeface(Typeface.MONOSPACE);
        clockUtcView.setGravity(Gravity.CENTER);
        p.addView(clockUtcView);

        return p;
    }

    private LinearLayout buildStopwatchPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);

        swDisplayView = new TextView(this);
        swDisplayView.setTextColor(Color.WHITE);
        swDisplayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 48);
        swDisplayView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        swDisplayView.setFontFeatureSettings("tnum");
        swDisplayView.setGravity(Gravity.CENTER);
        swDisplayView.setPadding(0, dp(22), 0, dp(4));
        p.addView(swDisplayView);

        swStatusView = new TextView(this);
        swStatusView.setTextColor(TXT_MUTED);
        swStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        swStatusView.setTypeface(Typeface.MONOSPACE);
        swStatusView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.bottomMargin = dp(18);
        p.addView(swStatusView, stLp);

        LinearLayout ctrls = new LinearLayout(this);
        ctrls.setOrientation(LinearLayout.HORIZONTAL);
        swStartBtn = makeButton("Start", BG_MINT_DARK, TXT_MINT, v -> toggleStopwatch());
        swLapBtn = makeButton("Lap", BG_BTN, TXT_PRIMARY, v -> recordLap());
        swResetBtn = makeButton("Reset", BG_BTN, TXT_MUTED, v -> resetStopwatch());
        addWeighted(ctrls, swStartBtn, false);
        addWeighted(ctrls, swLapBtn, true);
        addWeighted(ctrls, swResetBtn, true);
        LinearLayout.LayoutParams ctrlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctrlLp.bottomMargin = dp(14);
        p.addView(ctrls, ctrlLp);

        swLapHeader = new LinearLayout(this);
        swLapHeader.setOrientation(LinearLayout.HORIZONTAL);
        swLapHeader.setPadding(dp(4), dp(4), dp(4), dp(6));
        swLapHeader.setVisibility(View.GONE);

        swLapCountTv = new TextView(this);
        swLapCountTv.setTextColor(TXT_MUTED);
        swLapCountTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        swLapCountTv.setTypeface(Typeface.MONOSPACE);
        swLapHeader.addView(swLapCountTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));

        TextView hDelta = new TextView(this);
        hDelta.setText("LAP DELTA");
        hDelta.setTextColor(TXT_MUTED);
        hDelta.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hDelta.setTypeface(Typeface.MONOSPACE);
        hDelta.setGravity(Gravity.CENTER);
        swLapHeader.addView(hDelta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f));

        TextView hSplit = new TextView(this);
        hSplit.setText("TOTAL");
        hSplit.setTextColor(TXT_MUTED);
        hSplit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hSplit.setTypeface(Typeface.MONOSPACE);
        hSplit.setGravity(Gravity.END);
        swLapHeader.addView(hSplit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f));

        p.addView(swLapHeader);

        ListView lapList = new ListView(this);
        lapList.setDividerHeight(1);
        lapList.setCacheColorHint(Color.BLACK);
        lapAdapter = new LapAdapter();
        lapList.setAdapter(lapAdapter);
        p.addView(lapList, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return p;
    }

    private LinearLayout buildTimerPanel() {
        LinearLayout p = new LinearLayout(this);
        p.setOrientation(LinearLayout.VERTICAL);

        timerCard = new LinearLayout(this);
        timerCard.setOrientation(LinearLayout.VERTICAL);
        timerCard.setGravity(Gravity.CENTER);
        timerCard.setBackgroundColor(BG_SURFACE);
        timerCard.setPadding(dp(14), dp(24), dp(14), dp(18));

        timerDisplayView = new TextView(this);
        timerDisplayView.setTextColor(Color.WHITE);
        timerDisplayView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 56);
        timerDisplayView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        timerDisplayView.setFontFeatureSettings("tnum");
        timerDisplayView.setGravity(Gravity.CENTER);
        timerCard.addView(timerDisplayView);

        timerStatusView = new TextView(this);
        timerStatusView.setTextColor(TXT_MUTED);
        timerStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        timerStatusView.setTypeface(Typeface.MONOSPACE);
        timerStatusView.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tsLp.topMargin = dp(6);
        tsLp.bottomMargin = dp(14);
        timerCard.addView(timerStatusView, tsLp);

        // Flat zero-bitmap progress bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(Color.rgb(32, 38, 44));
        timerBarFill = new View(this);
        timerBarFill.setBackgroundColor(TXT_MINT);
        timerBarEmpty = new View(this);
        bar.addView(timerBarFill, new LinearLayout.LayoutParams(0, dp(4), 1f));
        bar.addView(timerBarEmpty, new LinearLayout.LayoutParams(0, dp(4), 0f));
        timerCard.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.bottomMargin = dp(14);
        p.addView(timerCard, cardLp);

        // Quick presets: 1m, 3m, 5m, 10m
        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        int[] presetMins = new int[] { 1, 3, 5, 10 };
        for (int i = 0; i < presetMins.length; i++) {
            final long ms = presetMins[i] * 60_000L;
            TextView b = makeButton(presetMins[i] + "m", BG_BTN, TXT_PRIMARY, v -> setTimerPreset(ms));
            addWeighted(presetRow, b, i > 0);
        }
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.bottomMargin = dp(8);
        p.addView(presetRow, prLp);

        // Stepper row: -1m, +1m
        LinearLayout stepRow = new LinearLayout(this);
        stepRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView minus1 = makeButton("-1m", BG_SURFACE, TXT_MUTED, v -> adjustTimer(-60_000L));
        TextView plus1 = makeButton("+1m", BG_SURFACE, TXT_MINT, v -> adjustTimer(60_000L));
        addWeighted(stepRow, minus1, false);
        addWeighted(stepRow, plus1, true);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srLp.bottomMargin = dp(14);
        p.addView(stepRow, srLp);

        // Controls row: Start/Pause/Dismiss, Reset
        LinearLayout ctrlRow = new LinearLayout(this);
        ctrlRow.setOrientation(LinearLayout.HORIZONTAL);
        timerStartBtn = makeButton("Start", BG_MINT_DARK, TXT_MINT, v -> toggleTimer());
        timerResetBtn = makeButton("Reset", BG_BTN, TXT_PRIMARY, v -> resetTimer());
        addWeighted(ctrlRow, timerStartBtn, false);
        addWeighted(ctrlRow, timerResetBtn, true);
        p.addView(ctrlRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        return p;
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (timerRunning) {
            syncTimerRemaining();
        }
        refreshActiveTabAndSchedule();
    }

    @Override
    protected void onPause() {
        resumed = false;
        // Stop all UI tick handlers immediately -> 0% background CPU
        handler.removeCallbacksAndMessages(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            clockFmt = null;
            dateFmt = null;
            utcFmt = null;
            if (!resumed) {
                handler.removeCallbacksAndMessages(null);
            }
        }
    }

    private void selectTab(int idx) {
        activeTab = idx;
        for (int i = 0; i < 3; i++) {
            boolean sel = (i == idx);
            tabBtns[i].setBackgroundColor(sel ? BG_MINT_DARK : BG_SURFACE);
            tabBtns[i].setTextColor(sel ? TXT_MINT : TXT_MUTED);
            tabBtns[i].setTypeface(sel ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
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
        } else if (activeTab == TAB_STOPWATCH) {
            updateStopwatchDisplay();
            if (resumed && swRunning) {
                handler.sendEmptyMessageDelayed(MSG_SW_TICK, 33L);
            }
        } else {
            if (timerRunning) syncTimerRemaining();
            updateTimerDisplay();
            if (resumed) {
                if (timerRunning) {
                    handler.sendEmptyMessageDelayed(MSG_TIMER_TICK, 100L);
                } else if (timerFinished) {
                    handler.sendEmptyMessageDelayed(MSG_ALERT_FLASH, 450L);
                }
            }
        }
    }

    // --- Clock logic ---

    private void updateClockDisplay() {
        if (clockFmt == null) {
            clockFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
        }
        if (dateFmt == null) {
            dateFmt = new SimpleDateFormat("EEEE, d MMMM yyyy", Locale.getDefault());
        }
        if (utcFmt == null) {
            utcFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);
            utcFmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        }

        Date now = new Date();
        TimeZone tz = TimeZone.getDefault();
        clockFmt.setTimeZone(tz);
        dateFmt.setTimeZone(tz);

        clockTimeView.setText(clockFmt.format(now));
        clockDateView.setText(dateFmt.format(now));

        int offsetMs = tz.getOffset(now.getTime());
        int sign = offsetMs >= 0 ? 1 : -1;
        int absMin = Math.abs(offsetMs) / 60000;
        String offsetStr = String.format(Locale.US, "UTC%s%02d:%02d",
                sign >= 0 ? "+" : "-", absMin / 60, absMin % 60);
        String tzName = tz.getDisplayName(tz.inDaylightTime(now), TimeZone.LONG, Locale.getDefault());
        clockTzView.setText(offsetStr + "  |  " + tz.getID() + "\n" + tzName);
        clockUtcView.setText("UTC  " + utcFmt.format(now));
    }

    // --- Stopwatch logic ---

    private long getStopwatchElapsedMs() {
        if (swRunning) {
            return swAccumMs + Math.max(0L, SystemClock.elapsedRealtime() - swStartRealtime);
        }
        return swAccumMs;
    }

    private void toggleStopwatch() {
        if (swRunning) {
            swAccumMs = getStopwatchElapsedMs();
            swRunning = false;
            handler.removeMessages(MSG_SW_TICK);
        } else {
            swStartRealtime = SystemClock.elapsedRealtime();
            swRunning = true;
            if (resumed && activeTab == TAB_STOPWATCH) {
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
        swRunning = false;
        swAccumMs = 0L;
        swStartRealtime = 0L;
        swLastLapTotalMs = 0L;
        handler.removeMessages(MSG_SW_TICK);
        if (!laps.isEmpty()) {
            laps.clear();
            lapAdapter.notifyDataSetChanged();
        }
        updateStopwatchDisplay();
    }

    private void updateStopwatchDisplay() {
        long elapsed = getStopwatchElapsedMs();
        swDisplayView.setText(formatMillis(elapsed));

        if (swRunning) {
            swStatusView.setText("RUNNING");
            swStatusView.setTextColor(TXT_MINT);
            swStartBtn.setText("Pause");
            swStartBtn.setBackgroundColor(BG_AMBER_DARK);
            swStartBtn.setTextColor(TXT_AMBER);
        } else if (elapsed > 0L) {
            swStatusView.setText("PAUSED");
            swStatusView.setTextColor(TXT_AMBER);
            swStartBtn.setText("Resume");
            swStartBtn.setBackgroundColor(BG_MINT_DARK);
            swStartBtn.setTextColor(TXT_MINT);
        } else {
            swStatusView.setText("READY");
            swStatusView.setTextColor(TXT_MUTED);
            swStartBtn.setText("Start");
            swStartBtn.setBackgroundColor(BG_MINT_DARK);
            swStartBtn.setTextColor(TXT_MINT);
        }

        boolean hasTime = elapsed > 0L;
        swLapBtn.setTextColor(hasTime ? TXT_PRIMARY : TXT_DIM);
        swResetBtn.setTextColor((hasTime || !laps.isEmpty()) ? TXT_CORAL : TXT_DIM);
        swResetBtn.setBackgroundColor((hasTime || !laps.isEmpty()) ? BG_CORAL_DARK : BG_BTN);

        if (laps.isEmpty()) {
            swLapHeader.setVisibility(View.GONE);
        } else {
            swLapHeader.setVisibility(View.VISIBLE);
            swLapCountTv.setText("LAP (" + laps.size() + ")");
        }
    }

    private static String formatMillis(long ms) {
        if (ms < 0L) ms = 0L;
        long totalSec = ms / 1000L;
        long remMs = ms % 1000L;
        long hrs = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hrs > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d.%03d", hrs, mins, secs, remMs);
        }
        return String.format(Locale.US, "%02d:%02d.%03d", mins, secs, remMs);
    }

    // --- Timer logic ---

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
                if (resumed && activeTab == TAB_TIMER) {
                    handler.sendEmptyMessageDelayed(MSG_ALERT_FLASH, 450L);
                }
            } else {
                timerEndRealtime = SystemClock.elapsedRealtime() + next;
            }
        } else {
            boolean wasIdle = (timerRemainMs == timerInitialMs);
            long next = Math.max(0L, Math.min(MAX_TIMER_MS, timerRemainMs + deltaMs));
            timerRemainMs = next;
            if (wasIdle || next > timerInitialMs) {
                timerInitialMs = next;
            }
        }
        updateTimerDisplay();
    }

    private void toggleTimer() {
        if (timerFinished) {
            resetTimer();
            return;
        }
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
                handler.sendEmptyMessageDelayed(MSG_TIMER_TICK, 100L);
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

        if (timerFinished) {
            timerCard.setBackgroundColor(alertPulse ? BG_ALERT_A : BG_ALERT_B);
            timerDisplayView.setTextColor(Color.WHITE);
            timerStatusView.setText("TIME'S UP  -  TIMER COMPLETE");
            timerStatusView.setTextColor(TXT_CORAL);
            timerStartBtn.setText("Dismiss");
            timerStartBtn.setBackgroundColor(BG_CORAL_DARK);
            timerStartBtn.setTextColor(TXT_CORAL);
        } else if (timerRunning) {
            timerCard.setBackgroundColor(BG_SURFACE);
            timerDisplayView.setTextColor(Color.WHITE);
            timerStatusView.setText("COUNTING DOWN");
            timerStatusView.setTextColor(TXT_MINT);
            timerStartBtn.setText("Pause");
            timerStartBtn.setBackgroundColor(BG_AMBER_DARK);
            timerStartBtn.setTextColor(TXT_AMBER);
        } else {
            timerCard.setBackgroundColor(BG_SURFACE);
            timerDisplayView.setTextColor(timerRemainMs > 0L ? Color.WHITE : TXT_MUTED);
            timerStatusView.setText(timerRemainMs == timerInitialMs ? "READY" : "PAUSED");
            timerStatusView.setTextColor(timerRemainMs == timerInitialMs ? TXT_MUTED : TXT_AMBER);
            timerStartBtn.setText(timerRemainMs < timerInitialMs && timerRemainMs > 0L ? "Resume" : "Start");
            timerStartBtn.setBackgroundColor(timerRemainMs > 0L ? BG_MINT_DARK : BG_BTN);
            timerStartBtn.setTextColor(timerRemainMs > 0L ? TXT_MINT : TXT_DIM);
        }

        float frac = (timerInitialMs > 0L)
                ? Math.max(0f, Math.min(1f, (float) timerRemainMs / (float) timerInitialMs))
                : 0f;
        timerBarFill.setBackgroundColor(timerFinished ? TXT_CORAL : TXT_MINT);
        LinearLayout.LayoutParams fillLp = (LinearLayout.LayoutParams) timerBarFill.getLayoutParams();
        LinearLayout.LayoutParams emptyLp = (LinearLayout.LayoutParams) timerBarEmpty.getLayoutParams();
        fillLp.weight = frac;
        emptyLp.weight = 1f - frac;
        timerBarFill.setLayoutParams(fillLp);
        timerBarEmpty.setLayoutParams(emptyLp);
    }

    private static String formatTimer(long ms) {
        if (ms <= 0L) return "00:00";
        long totalSec = (ms + 999L) / 1000L;
        long hrs = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hrs > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs);
        }
        return String.format(Locale.US, "%02d:%02d", mins, secs);
    }

    // --- UI helpers ---

    private TextView makeButton(String label, int bg, int fg, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setBackgroundColor(bg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(8), dp(14), dp(8), dp(14));
        tv.setOnClickListener(l);
        return tv;
    }

    private void addWeighted(LinearLayout row, View child, boolean leftGap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (leftGap) lp.leftMargin = dp(8);
        row.addView(child, lp);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private final class LapAdapter extends BaseAdapter {
        @Override public int getCount() { return laps.size(); }
        @Override public Object getItem(int pos) { return laps.get(pos); }
        @Override public long getItemId(int pos) { return pos; }

        @Override
        public View getView(int pos, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView numTv, deltaTv, totalTv;
            if (convertView instanceof LinearLayout && ((LinearLayout) convertView).getChildCount() == 3) {
                row = (LinearLayout) convertView;
                numTv = (TextView) row.getChildAt(0);
                deltaTv = (TextView) row.getChildAt(1);
                totalTv = (TextView) row.getChildAt(2);
            } else {
                row = new LinearLayout(CarnotClockActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(dp(4), dp(10), dp(4), dp(10));

                numTv = new TextView(CarnotClockActivity.this);
                numTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                numTv.setTypeface(Typeface.MONOSPACE);
                numTv.setTextColor(TXT_MUTED);
                row.addView(numTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f));

                deltaTv = new TextView(CarnotClockActivity.this);
                deltaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                deltaTv.setTypeface(Typeface.MONOSPACE);
                deltaTv.setTextColor(TXT_MINT);
                deltaTv.setGravity(Gravity.CENTER);
                row.addView(deltaTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f));

                totalTv = new TextView(CarnotClockActivity.this);
                totalTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                totalTv.setTypeface(Typeface.MONOSPACE);
                totalTv.setTextColor(TXT_PRIMARY);
                totalTv.setGravity(Gravity.END);
                row.addView(totalTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f));
            }
            LapItem item = laps.get(pos);
            numTv.setText(String.format(Locale.US, "#%02d", item.number));
            deltaTv.setText("+" + formatMillis(item.deltaMs));
            totalTv.setText(formatMillis(item.totalMs));
            return row;
        }
    }
}
