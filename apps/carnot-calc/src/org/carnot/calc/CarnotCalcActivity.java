package org.carnot.calc;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * CarnotCalcActivity (CarnotOS Kestrel v1.2):
 * Braun ET66 inspired bare-metal visual calculator (<= 28 KB APK).
 * Adapts across all 8 CarnotOS themes (Dark/Light x Warm/Cool x Color/Mono).
 * Pure Java recursive-descent Evaluator, zero AndroidX/Compose/reflection, RGB_565.
 */
public final class CarnotCalcActivity extends Activity {

    private static final String STYLE_KEY = "carnot_visual_style";
    private static final String DEFAULT_STYLE = "warm:color:waves";

    // 8 exact themes: idx = (cool ? 4 : 0) + (mono ? 2 : 0) + (dark ? 0 : 1)
    // 0:bg, 1:s1, 2:s2, 3:pressed, 4:hairline, 5:specular, 6:ink, 7:sec,
    // 8:accent, 9:accentInk, 10:accentTint, 11:rose
    private static final int[][] THEMES = {
        { 0xFF06070A, 0xFF101418, 0xFF181C20, 0xFF282C30, 0xFF282C30, 0xFF383C40, 0xFFF7F7F7, 0xFFA5A6A5,
          0xFFFF5918, 0xFFFFFFFF, 0xFF301810, 0xFFFF4942 },
        { 0xFFF7F3EC, 0xFFEFEBE7, 0xFFFFFFFF, 0xFFE7E3DE, 0xFFD6D3CE, 0xFFFFFFFF, 0xFF181818, 0xFF525552,
          0xFFD94612, 0xFFFFFFFF, 0xFFF7E3D6, 0xFFC62821 },
        { 0xFF000000, 0xFF141416, 0xFF202024, 0xFF2E2E34, 0xFF2E2E34, 0xFF404048, 0xFFF5F5F5, 0xFFA1A1AA,
          0xFFF5F5F5, 0xFF0A0A0C, 0xFF26262A, 0xFFF5F5F5 },
        { 0xFFF4F1EA, 0xFFE8E4DC, 0xFFFFFEFA, 0xFFDBD6CC, 0xFFCFC9BD, 0xFFFFFFFF, 0xFF181818, 0xFF57534E,
          0xFF181818, 0xFFF4F1EA, 0xFFE2DDD3, 0xFF181818 },
        { 0xFF0B1020, 0xFF141E34, 0xFF202E4C, 0xFF2C3E64, 0xFF2A3B5E, 0xFF3B507A, 0xFFF0F6FF, 0xFF94A3B8,
          0xFF2DD4BF, 0xFF06201D, 0xFF102E34, 0xFFFB7185 },
        { 0xFFF3F7F6, 0xFFE5EFEC, 0xFFFFFFFF, 0xFFD7E6E2, 0xFFC7DBD5, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
          0xFF0D9488, 0xFFFFFFFF, 0xFFCCFBF1, 0xFFE11D48 },
        { 0xFF121316, 0xFF1C1E23, 0xFF282B33, 0xFF363A44, 0xFF343842, 0xFF474C59, 0xFFF1F5F9, 0xFF94A3B8,
          0xFFE2E6EE, 0xFF121316, 0xFF2E323C, 0xFFE2E6EE },
        { 0xFFF2F4F7, 0xFFE8ECF2, 0xFFFFFFFF, 0xFFDBE1EA, 0xFFCBD5E1, 0xFFFFFFFF, 0xFF0F172A, 0xFF475569,
          0xFF0F172A, 0xFFFFFFFF, 0xFFDFE5EE, 0xFF0F172A }
    };

    private boolean dark, isMono;
    private String appliedSig = "";
    private int cCanvas, cSurf1, cSurf2, cPressed, cHairline, cSpecular;
    private int cInk, cSec, cAccent, cAccentInk, cAccentTint, cRose;

    private final StringBuilder expr = new StringBuilder();
    private String lastHistory = "";
    private String lastResult = "";
    private boolean justEvaluated = false;
    private boolean sciVisible = true;
    private boolean resumed = false;

    private TextView historyView, exprView, previewView, sciToggleBtn;
    private HorizontalScrollView exprScroll;
    private LinearLayout sciRow;

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);
        initPalette();

        if (savedInstanceState != null) {
            expr.append(savedInstanceState.getString("expr", ""));
            lastHistory = savedInstanceState.getString("hist", "");
            lastResult = savedInstanceState.getString("res", "");
            justEvaluated = savedInstanceState.getBoolean("eval", false);
            sciVisible = savedInstanceState.getBoolean("sci", true);
        }

        final int padH = dp(14);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(cCanvas);
        root.setPadding(padH, dp(36), padH, dp(16));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = dp(36);
            int bottom = dp(16);
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = Math.max(dp(12), bars.top + dp(8));
                bottom = Math.max(dp(12), bars.bottom + dp(10));
            } else {
                top = Math.max(dp(12), insets.getSystemWindowInsetTop() + dp(8));
                bottom = Math.max(dp(12), insets.getSystemWindowInsetBottom() + dp(10));
            }
            v.setPadding(padH, top, padH, bottom);
            return insets;
        });

        // 1. Minimal Top Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Calc");
        title.setTextColor(cSec);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        sciToggleBtn = new TextView(this);
        sciToggleBtn.setText("( ) ^ \u221A");
        sciToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sciToggleBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        sciToggleBtn.setPadding(dp(13), dp(7), dp(13), dp(7));
        attachHaptic(sciToggleBtn, HapticFeedbackConstants.CLOCK_TICK);
        sciToggleBtn.setOnClickListener(v -> {
            sciVisible = !sciVisible;
            updateSciToggle();
        });
        topBar.addView(sciToggleBtn);
        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Display Area
        LinearLayout display = new LinearLayout(this);
        display.setOrientation(LinearLayout.VERTICAL);
        display.setGravity(Gravity.BOTTOM | Gravity.END);
        display.setPadding(dp(4), dp(8), dp(4), dp(12));

        historyView = new TextView(this);
        historyView.setTextColor(cSec);
        historyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        historyView.setFontFeatureSettings("tnum");
        historyView.setGravity(Gravity.END);
        historyView.setSingleLine(true);
        historyView.setPadding(dp(6), dp(4), 0, dp(4));
        attachHaptic(historyView, HapticFeedbackConstants.CLOCK_TICK);
        historyView.setOnClickListener(v -> recallHistory());
        display.addView(historyView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        exprScroll = new HorizontalScrollView(this);
        exprScroll.setHorizontalScrollBarEnabled(false);
        exprScroll.setFillViewport(true);
        exprView = new TextView(this);
        exprView.setTextColor(cInk);
        exprView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 44);
        exprView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        exprView.setFontFeatureSettings("tnum");
        exprView.setLetterSpacing(-0.02f);
        exprView.setGravity(Gravity.END | Gravity.BOTTOM);
        exprView.setSingleLine(true);
        exprView.setPadding(0, dp(4), 0, dp(4));
        exprScroll.addView(exprView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        display.addView(exprScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        previewView = new TextView(this);
        previewView.setTextColor(cSec);
        previewView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        previewView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        previewView.setFontFeatureSettings("tnum");
        previewView.setGravity(Gravity.END);
        previewView.setSingleLine(true);
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pvLp.topMargin = dp(2);
        display.addView(previewView, pvLp);

        root.addView(display, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.33f));

        View rule = new View(this);
        rule.setBackgroundColor(cHairline);
        LinearLayout.LayoutParams ruleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 1);
        ruleLp.bottomMargin = dp(10);
        root.addView(rule, ruleLp);

        // 3. Toggleable extra row
        sciRow = new LinearLayout(this);
        sciRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] sciLabels = { "(", ")", "^", "\u221A" };
        String[] sciTokens = { "(", ")", "^", "sqrt" };
        for (int i = 0; i < sciLabels.length; i++) {
            TextView key = makeKey(sciLabels[i], sciTokens[i], cSurf1, cPressed, cHairline, cSec, 17, 12, false);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            if (i > 0) klp.leftMargin = dp(8);
            sciRow.addView(key, klp);
        }
        LinearLayout.LayoutParams sciLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sciLp.bottomMargin = dp(8);
        root.addView(sciRow, sciLp);

        // 4. Braun ET66 Rounded Squircle 5x4 Keypad
        LinearLayout keypad = new LinearLayout(this);
        keypad.setOrientation(LinearLayout.VERTICAL);

        String[][] labels = {
            { "C",      "\u232B", "%", "\u00F7" },
            { "7",      "8",      "9", "\u00D7" },
            { "4",      "5",      "6", "\u2212" },
            { "1",      "2",      "3", "+"      },
            { "\u00B1", "0",      ".", "="      }
        };
        String[][] tokens = {
            { "C",   "DEL", "%", "/" },
            { "7",   "8",   "9", "*" },
            { "4",   "5",   "6", "-" },
            { "1",   "2",   "3", "+" },
            { "+/-", "0",   ".", "=" }
        };

        int opFill = dark ? cPressed : cSurf1;
        int opPress = dark ? cSpecular : cPressed;

        for (int r = 0; r < labels.length; r++) {
            LinearLayout rowLayout = new LinearLayout(this);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 4; c++) {
                String lbl = labels[r][c];
                String tok = tokens[r][c];
                int fill = cSurf2;
                int press = cPressed;
                int stroke = cHairline;
                int fg = cInk;
                int sp = 23;
                boolean bold = false;

                if ("C".equals(tok)) {
                    fill = cSurf1;
                    fg = cRose;
                    sp = 20;
                    bold = true;
                } else if ("DEL".equals(tok) || "%".equals(tok)) {
                    fill = cSurf1;
                    fg = cInk;
                    sp = 20;
                } else if ("=".equals(tok)) {
                    fill = cAccent;
                    press = cPressed;
                    stroke = cAccent;
                    fg = cAccentInk;
                    sp = 27;
                    bold = true;
                } else if ("/".equals(tok) || "*".equals(tok) || "-".equals(tok) || "+".equals(tok)) {
                    fill = opFill;
                    press = opPress;
                    fg = isMono ? cInk : cAccent;
                    sp = 25;
                } else if ("+/-".equals(tok)) {
                    sp = 20;
                }

                TextView key = makeKey(lbl, tok, fill, press, stroke, fg, sp, 14, bold);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c > 0) klp.leftMargin = dp(8);
                rowLayout.addView(key, klp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (r > 0) rlp.topMargin = dp(8);
            keypad.addView(rowLayout, rlp);
        }

        root.addView(keypad, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.67f));

        setContentView(root);
        applySystemBars();
        updateSciToggle();
        updateDisplay(null, false);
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
        cAccent = t[8]; cAccentInk = t[9]; cAccentTint = t[10]; cRose = t[11];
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

    @Override
    protected void onResume() {
        super.onResume();
        if (!currentStyleSig().equals(appliedSig)) {
            recreate();
            return;
        }
        resumed = true;
        updateDisplay(null, false);
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        releaseHiddenMemory(false);
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("expr", expr.toString());
        out.putString("hist", lastHistory);
        out.putString("res", lastResult);
        out.putBoolean("eval", justEvaluated);
        out.putBoolean("sci", sciVisible);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            releaseHiddenMemory(level >= TRIM_MEMORY_BACKGROUND);
        }
    }

    private void releaseHiddenMemory(boolean dropHistory) {
        if (!resumed && previewView != null) {
            previewView.setText("");
        }
        if (dropHistory) {
            lastHistory = "";
            lastResult = "";
            if (historyView != null) historyView.setText("");
        }
    }

    private TextView makeKey(String label, final String token, int fill, int press,
            int stroke, int fg, int sp, int radDp, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setGravity(Gravity.CENTER);
        tv.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setBackground(makeMachinedBg(fill, press, stroke, "=".equals(token) ? fill : cSpecular, radDp));
        int haptic = "=".equals(token) && Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.KEYBOARD_TAP;
        attachHaptic(tv, haptic);
        tv.setOnClickListener(v -> onKeyPressed(token));
        return tv;
    }

    private void updateSciToggle() {
        sciRow.setVisibility(sciVisible ? View.VISIBLE : View.GONE);
        int fill = sciVisible ? cAccentTint : cSurf1;
        int stroke = sciVisible ? cAccent : cHairline;
        sciToggleBtn.setBackground(makePillBg(fill, cPressed, stroke, 16));
        sciToggleBtn.setTextColor(sciVisible ? (isMono ? cInk : cAccent) : cSec);
    }

    private void recallHistory() {
        if (lastResult.isEmpty()) return;
        expr.setLength(0);
        expr.append(lastResult);
        justEvaluated = false;
        updateDisplay(null, false);
    }

    private void onKeyPressed(String key) {
        switch (key) {
            case "C":
                expr.setLength(0);
                justEvaluated = false;
                updateDisplay(null, false);
                return;
            case "DEL":
                justEvaluated = false;
                if (expr.length() >= 5 && expr.substring(expr.length() - 5).equals("sqrt(")) {
                    expr.setLength(expr.length() - 5);
                } else if (expr.length() > 0) {
                    expr.setLength(expr.length() - 1);
                }
                updateDisplay(null, false);
                return;
            case "=":
                commitEvaluate();
                return;
            case "+/-":
                justEvaluated = false;
                toggleSign();
                updateDisplay(null, false);
                return;
            case "sqrt":
                if (justEvaluated) {
                    String prev = expr.toString();
                    expr.setLength(0);
                    expr.append("sqrt(").append(prev).append(')');
                    justEvaluated = false;
                } else {
                    expr.append("sqrt(");
                }
                updateDisplay(null, false);
                return;
            case "(":
            case ")":
                if (justEvaluated && "(".equals(key)) expr.setLength(0);
                justEvaluated = false;
                expr.append(key);
                updateDisplay(null, false);
                return;
            case "+": case "-": case "*": case "/": case "^":
                appendBinaryOp(key.charAt(0));
                updateDisplay(null, false);
                return;
            case "%":
                justEvaluated = false;
                if (expr.length() > 0) {
                    char last = expr.charAt(expr.length() - 1);
                    if (isDigit(last) || last == ')' || last == '%') expr.append('%');
                }
                updateDisplay(null, false);
                return;
            case ".":
                if (justEvaluated) {
                    expr.setLength(0);
                    justEvaluated = false;
                }
                appendDecimalPoint();
                updateDisplay(null, false);
                return;
            default:
                if (justEvaluated) {
                    expr.setLength(0);
                    justEvaluated = false;
                }
                expr.append(key);
                updateDisplay(null, false);
        }
    }

    private void appendBinaryOp(char op) {
        justEvaluated = false;
        int len = expr.length();
        if (len == 0) {
            if (op == '-') expr.append('-');
            return;
        }
        char last = expr.charAt(len - 1);
        if (last == '(') {
            if (op == '-') expr.append('-');
            return;
        }
        if (isBinaryOp(last)) {
            if (op == '-' && (last == '*' || last == '/' || last == '^')) {
                expr.append('-');
            } else {
                while (expr.length() > 0 && isBinaryOp(expr.charAt(expr.length() - 1))) {
                    expr.setLength(expr.length() - 1);
                }
                if (expr.length() > 0 || op == '-') expr.append(op);
            }
            return;
        }
        expr.append(op);
    }

    private void appendDecimalPoint() {
        int i = expr.length() - 1;
        while (i >= 0 && (isDigit(expr.charAt(i)) || expr.charAt(i) == '.')) {
            if (expr.charAt(i) == '.') return;
            i--;
        }
        if (expr.length() == 0 || !isDigit(expr.charAt(expr.length() - 1))) expr.append("0.");
        else expr.append('.');
    }

    private void toggleSign() {
        int len = expr.length();
        if (len == 0) { expr.append('-'); return; }
        if (len == 1 && expr.charAt(0) == '-') { expr.setLength(0); return; }
        int end = len, start = end;
        while (start > 0) {
            char c = expr.charAt(start - 1);
            if (isDigit(c) || c == '.') start--;
            else if ((c == '+' || c == '-') && start >= 2
                    && (expr.charAt(start - 2) == 'E' || expr.charAt(start - 2) == 'e')) start -= 2;
            else if ((c == 'E' || c == 'e') && start >= 2 && isDigit(expr.charAt(start - 2))) start--;
            else break;
        }
        if (start == end) {
            if (expr.charAt(len - 1) == '-') expr.setLength(len - 1);
            else expr.append('-');
            return;
        }
        if (start == 1 && expr.charAt(0) == '-') expr.deleteCharAt(0);
        else if (start >= 2 && expr.charAt(start - 1) == '-' && expr.charAt(start - 2) == '(') expr.delete(start - 2, start);
        else if (start >= 2 && expr.charAt(start - 1) == '-' && isBinaryOp(expr.charAt(start - 2))) expr.deleteCharAt(start - 1);
        else if (start == 0) expr.insert(0, '-');
        else if (expr.charAt(start - 1) == '(') expr.insert(start, '-');
        else expr.insert(start, "(-");
    }

    private void commitEvaluate() {
        if (expr.length() == 0) return;
        String raw = autoCloseParens(expr.toString());
        try {
            double val = Evaluator.evaluate(raw);
            String formatted = Evaluator.formatResult(val);
            lastResult = formatted;
            lastHistory = prettify(raw) + " = " + formatted;
            expr.setLength(0);
            expr.append(formatted);
            justEvaluated = true;
            updateDisplay(null, false);
        } catch (CalcException e) {
            if (Build.VERSION.SDK_INT >= 30 && exprView != null) {
                exprView.performHapticFeedback(HapticFeedbackConstants.REJECT);
            }
            updateDisplay(e.getMessage(), true);
        }
    }

    private static String prettify(String raw) {
        return raw.replace("sqrt", "\u221A").replace('*', '\u00D7').replace('/', '\u00F7').replace('-', '\u2212');
    }

    private void updateDisplay(String explicitMsg, boolean isError) {
        historyView.setText(lastHistory);
        String text = expr.length() == 0 ? "0" : prettify(expr.toString());
        exprView.setText(text);

        int len = text.length();
        float sizeSp = (len <= 10) ? 44f : (len <= 16 ? 33f : 25f);
        exprView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        exprScroll.post(() -> exprScroll.fullScroll(View.FOCUS_RIGHT));

        if (explicitMsg != null) {
            previewView.setText(explicitMsg);
            previewView.setTextColor(isError ? cRose : cSec);
            return;
        }
        if (expr.length() == 0 || justEvaluated) {
            previewView.setText("");
            return;
        }
        String candidate = autoCloseParens(expr.toString());
        if (!hasOperatorOrFunc(candidate)) {
            previewView.setText("");
            return;
        }
        try {
            double val = Evaluator.evaluate(candidate);
            previewView.setText("= " + Evaluator.formatResult(val));
            previewView.setTextColor(cSec);
        } catch (CalcException e) {
            if ("Cannot divide by 0".equals(e.getMessage()) || "Domain error".equals(e.getMessage())) {
                previewView.setText(e.getMessage());
                previewView.setTextColor(cRose);
            } else {
                previewView.setText("");
            }
        }
    }

    private static String autoCloseParens(String s) {
        int balance = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') balance++;
            else if (c == ')') balance--;
        }
        if (balance <= 0) return s;
        StringBuilder sb = new StringBuilder(s.length() + balance);
        sb.append(s);
        for (int i = 0; i < balance; i++) sb.append(')');
        return sb.toString();
    }

    private static boolean hasOperatorOrFunc(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (i > 0 && (c == '+' || c == '-' || c == '*' || c == '/' || c == '^')) return true;
            if (c == '%' || c == 's' || c == '(') return true;
        }
        return false;
    }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
    private static boolean isBinaryOp(char c) { return c == '+' || c == '-' || c == '*' || c == '/' || c == '^'; }

    private void attachHaptic(View v, final int feedback) {
        v.setOnTouchListener((view, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) view.performHapticFeedback(feedback);
            return false;
        });
    }

    private Drawable makePillBg(int fill, int pressed, int stroke, int radDp) {
        float r = dp(radDp);
        GradientDrawable norm = new GradientDrawable();
        norm.setColor(fill);
        norm.setCornerRadius(r);
        norm.setStroke(1, stroke);

        GradientDrawable prs = new GradientDrawable();
        prs.setColor(pressed);
        prs.setCornerRadius(r);
        prs.setStroke(1, cSpecular);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, prs);
        sld.addState(new int[0], norm);
        return sld;
    }

    private Drawable makeMachinedBg(int fill, int pressed, int stroke, int specular, int radDp) {
        float r = dp(radDp);
        GradientDrawable rim = new GradientDrawable();
        rim.setColor(specular);
        rim.setCornerRadius(r);

        GradientDrawable body = new GradientDrawable();
        body.setColor(fill);
        body.setCornerRadius(r);
        body.setStroke(1, stroke);

        LayerDrawable norm = new LayerDrawable(new Drawable[] { rim, body });
        norm.setLayerInset(1, 0, 1, 0, 0);

        GradientDrawable prs = new GradientDrawable();
        prs.setColor(pressed);
        prs.setCornerRadius(r);
        prs.setStroke(1, specular);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[] { android.R.attr.state_pressed }, prs);
        sld.addState(new int[0], norm);
        return sld;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    public static final class CalcException extends Exception {
        public CalcException(String msg) { super(msg); }
    }

    /** Pure Java recursive-descent mathematical expression evaluator. */
    public static final class Evaluator {
        private static final MathContext MC = new MathContext(12, RoundingMode.HALF_UP);
        private final String src;
        private final int len;
        private int pos;

        private Evaluator(String src) {
            this.src = src;
            this.len = src.length();
            this.pos = 0;
        }

        public static double evaluate(String input) throws CalcException {
            if (input == null) throw new CalcException("Syntax error");
            Evaluator ev = new Evaluator(input);
            double v = ev.parseExpr();
            ev.skipSpaces();
            if (ev.pos < ev.len) throw new CalcException("Syntax error");
            if (Double.isNaN(v)) throw new CalcException("Domain error");
            if (Double.isInfinite(v)) throw new CalcException("Overflow");
            return (v == 0.0) ? 0.0 : v;
        }

        public static String formatResult(double val) {
            if (val == 0.0) return "0";
            BigDecimal bd = BigDecimal.valueOf(val).round(MC).stripTrailingZeros();
            double abs = Math.abs(val);
            return (abs >= 1e12 || abs < 1e-7) ? bd.toString() : bd.toPlainString();
        }

        private void skipSpaces() {
            while (pos < len && src.charAt(pos) <= ' ') pos++;
        }

        private int sqrtPrefixLen() {
            if (pos < len && src.charAt(pos) == '\u221A') return 1;
            if (pos + 4 <= len && src.regionMatches(true, pos, "sqrt", 0, 4)) return 4;
            return 0;
        }

        private boolean peekStartsImplicitMul() {
            if (pos >= len) return false;
            char c = src.charAt(pos);
            return c == '(' || c == '.' || (c >= '0' && c <= '9') || sqrtPrefixLen() > 0;
        }

        private double parseExpr() throws CalcException {
            double left = parseTerm();
            while (true) {
                skipSpaces();
                if (pos >= len) break;
                char c = src.charAt(pos);
                if (c == '+') { pos++; left += parseTerm(); }
                else if (c == '-' || c == '\u2212') { pos++; left -= parseTerm(); }
                else break;
            }
            return left;
        }

        private double parseTerm() throws CalcException {
            double left = parseUnary();
            while (true) {
                skipSpaces();
                if (pos >= len) break;
                char c = src.charAt(pos);
                if (c == '*' || c == '\u00D7') { pos++; left *= parseUnary(); }
                else if (c == '/' || c == '\u00F7') {
                    pos++;
                    double right = parseUnary();
                    if (right == 0.0) throw new CalcException("Cannot divide by 0");
                    left /= right;
                } else if (peekStartsImplicitMul()) {
                    left *= parseUnary();
                } else break;
            }
            return left;
        }

        private double parseUnary() throws CalcException {
            skipSpaces();
            if (pos >= len) throw new CalcException("Syntax error");
            char c = src.charAt(pos);
            if (c == '+') { pos++; return parseUnary(); }
            if (c == '-' || c == '\u2212') { pos++; return -parseUnary(); }
            return parsePower();
        }

        private double parsePower() throws CalcException {
            double base = parsePostfix();
            skipSpaces();
            if (pos < len && src.charAt(pos) == '^') {
                pos++;
                double exp = parseUnary();
                if (base == 0.0 && exp < 0.0) throw new CalcException("Cannot divide by 0");
                if (base < 0.0 && exp != Math.rint(exp)) throw new CalcException("Domain error");
                double res = Math.pow(base, exp);
                if (Double.isNaN(res)) throw new CalcException("Domain error");
                if (Double.isInfinite(res)) throw new CalcException("Overflow");
                return res;
            }
            return base;
        }

        private double parsePostfix() throws CalcException {
            double val = parsePrimary();
            while (true) {
                skipSpaces();
                if (pos < len && src.charAt(pos) == '%') { pos++; val /= 100.0; }
                else break;
            }
            return val;
        }

        private double parsePrimary() throws CalcException {
            skipSpaces();
            if (pos >= len) throw new CalcException("Syntax error");
            char c = src.charAt(pos);
            if (c == '(') {
                pos++;
                double inner = parseExpr();
                skipSpaces();
                if (pos >= len || src.charAt(pos) != ')') throw new CalcException("Missing ')'");
                pos++;
                return inner;
            }
            int sq = sqrtPrefixLen();
            if (sq > 0) {
                pos += sq;
                skipSpaces();
                double arg;
                if (pos < len && src.charAt(pos) == '(') {
                    pos++;
                    arg = parseExpr();
                    skipSpaces();
                    if (pos >= len || src.charAt(pos) != ')') throw new CalcException("Missing ')'");
                    pos++;
                } else {
                    arg = parseUnary();
                }
                if (arg < 0.0) throw new CalcException("Domain error");
                return Math.sqrt(arg);
            }
            return parseNumber();
        }

        private double parseNumber() throws CalcException {
            int start = pos;
            boolean hasDigits = false, hasDot = false;
            while (pos < len) {
                char c = src.charAt(pos);
                if (c >= '0' && c <= '9') { hasDigits = true; pos++; }
                else if (c == '.' && !hasDot) { hasDot = true; pos++; }
                else break;
            }
            if (!hasDigits) throw new CalcException("Syntax error");
            if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                int expMark = pos++;
                if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
                int expDigits = 0;
                while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') { pos++; expDigits++; }
                if (expDigits == 0) pos = expMark;
            }
            try { return Double.parseDouble(src.substring(start, pos)); }
            catch (NumberFormatException e) { throw new CalcException("Syntax error"); }
        }
    }
}
