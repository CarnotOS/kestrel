package org.carnot.calc;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;

/**
 * CarnotCalcActivity (CarnotOS Kestrel):
 * Bare-metal OLED scientific-ready calculator replacing 30+ MB Google Calculator.
 * Zero AndroidX, zero Compose, zero reflection, zero external libs, RGB_565 CPU rendering.
 * Uses a pure Java recursive-descent expression parser/evaluator.
 */
public final class CarnotCalcActivity extends Activity {

    private static final int BG_KEY_NUM = Color.rgb(22, 26, 31);
    private static final int BG_KEY_OP = Color.rgb(31, 38, 46);
    private static final int BG_KEY_FN = Color.rgb(18, 30, 30);
    private static final int BG_KEY_CLR = Color.rgb(48, 22, 24);
    private static final int BG_KEY_EQ = Color.rgb(28, 98, 68);
    private static final int BG_TOGGLE_ON = Color.rgb(18, 44, 34);
    private static final int BG_TOGGLE_OFF = Color.rgb(20, 24, 29);

    private static final int TXT_PRIMARY = Color.rgb(242, 246, 250);
    private static final int TXT_MUTED = Color.rgb(140, 152, 164);
    private static final int TXT_MINT = Color.rgb(122, 226, 174);
    private static final int TXT_CORAL = Color.rgb(248, 128, 124);

    private final StringBuilder expr = new StringBuilder();
    private String lastHistory = "";
    private boolean justEvaluated = false;
    private boolean sciVisible = true;

    private TextView historyView;
    private TextView exprView;
    private TextView previewView;
    private HorizontalScrollView exprScroll;
    private TextView sciToggleBtn;
    private LinearLayout sciRow;

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFormat(PixelFormat.RGB_565);
        try {
            getWindow().setStatusBarColor(Color.BLACK);
            getWindow().setNavigationBarColor(Color.BLACK);
        } catch (Throwable ignored) {}

        final int padH = dp(12);
        final LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(padH, dp(36), padH, dp(14));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = dp(36);
            int bottom = dp(14);
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = Math.max(dp(10), bars.top + dp(6));
                bottom = Math.max(dp(10), bars.bottom + dp(8));
            } else {
                top = Math.max(dp(10), insets.getSystemWindowInsetTop() + dp(6));
                bottom = Math.max(dp(10), insets.getSystemWindowInsetBottom() + dp(8));
            }
            v.setPadding(padH, top, padH, bottom);
            return insets;
        });

        // 1. Header with parentheses/power toggle
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("Carnot Calc");
        title.setTextColor(TXT_MUTED);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        topBar.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        sciToggleBtn = new TextView(this);
        sciToggleBtn.setText("( ) ^ sqrt");
        sciToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        sciToggleBtn.setTypeface(Typeface.MONOSPACE);
        sciToggleBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        sciToggleBtn.setOnClickListener(v -> {
            sciVisible = !sciVisible;
            updateSciToggle();
        });
        topBar.addView(sciToggleBtn);
        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 2. Display region (history + scrollable expression + live preview)
        LinearLayout display = new LinearLayout(this);
        display.setOrientation(LinearLayout.VERTICAL);
        display.setGravity(Gravity.BOTTOM | Gravity.END);
        display.setPadding(dp(4), dp(8), dp(4), dp(12));

        historyView = new TextView(this);
        historyView.setTextColor(TXT_MUTED);
        historyView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        historyView.setTypeface(Typeface.MONOSPACE);
        historyView.setGravity(Gravity.END);
        historyView.setSingleLine(true);
        display.addView(historyView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        exprScroll = new HorizontalScrollView(this);
        exprScroll.setHorizontalScrollBarEnabled(false);
        exprScroll.setFillViewport(true);
        exprView = new TextView(this);
        exprView.setTextColor(Color.WHITE);
        exprView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
        exprView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        exprView.setFontFeatureSettings("tnum");
        exprView.setGravity(Gravity.END | Gravity.BOTTOM);
        exprView.setSingleLine(true);
        exprView.setPadding(0, dp(6), 0, dp(4));
        exprScroll.addView(exprView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        display.addView(exprScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        previewView = new TextView(this);
        previewView.setTextColor(TXT_MINT);
        previewView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        previewView.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        previewView.setFontFeatureSettings("tnum");
        previewView.setGravity(Gravity.END);
        previewView.setSingleLine(true);
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pvLp.topMargin = dp(4);
        display.addView(previewView, pvLp);

        root.addView(display, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.34f));

        // 3. Toggleable extra row: (  )  ^  sqrt
        sciRow = new LinearLayout(this);
        sciRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] sciKeys = new String[] { "(", ")", "^", "sqrt" };
        for (int i = 0; i < sciKeys.length; i++) {
            TextView key = makeKey(sciKeys[i], BG_KEY_FN, TXT_MINT, 17);
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                    0, dp(46), 1f);
            if (i > 0) klp.leftMargin = dp(6);
            sciRow.addView(key, klp);
        }
        LinearLayout.LayoutParams sciLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sciLp.bottomMargin = dp(6);
        root.addView(sciRow, sciLp);

        // 4. Main 5x4 calculator grid
        LinearLayout keypad = new LinearLayout(this);
        keypad.setOrientation(LinearLayout.VERTICAL);

        String[][] rows = new String[][] {
            { "C",   "DEL", "%", "/" },
            { "7",   "8",   "9", "*" },
            { "4",   "5",   "6", "-" },
            { "1",   "2",   "3", "+" },
            { "+/-", "0",   ".", "=" }
        };

        for (int r = 0; r < rows.length; r++) {
            LinearLayout rowLayout = new LinearLayout(this);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 4; c++) {
                String label = rows[r][c];
                int bg = BG_KEY_NUM;
                int fg = TXT_PRIMARY;
                int sp = 22;
                if ("C".equals(label)) {
                    bg = BG_KEY_CLR;
                    fg = TXT_CORAL;
                    sp = 20;
                } else if ("DEL".equals(label)) {
                    bg = BG_KEY_OP;
                    fg = TXT_PRIMARY;
                    sp = 17;
                } else if ("=".equals(label)) {
                    bg = BG_KEY_EQ;
                    fg = Color.WHITE;
                    sp = 26;
                } else if ("/".equals(label) || "*".equals(label) || "-".equals(label)
                        || "+".equals(label) || "%".equals(label)) {
                    bg = BG_KEY_OP;
                    fg = TXT_MINT;
                    sp = 22;
                } else if ("+/-".equals(label)) {
                    sp = 18;
                }
                TextView key = makeKey(label, bg, fg, sp);
                LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c > 0) klp.leftMargin = dp(6);
                rowLayout.addView(key, klp);
            }
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (r > 0) rlp.topMargin = dp(6);
            keypad.addView(rowLayout, rlp);
        }

        root.addView(keypad, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 0.66f));

        setContentView(root);
        updateSciToggle();
        updateDisplay(null, false);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_BACKGROUND) {
            lastHistory = "";
            if (historyView != null) historyView.setText("");
        }
    }

    private TextView makeKey(final String token, int bg, int fg, int sp) {
        TextView tv = new TextView(this);
        tv.setText(token);
        tv.setBackgroundColor(bg);
        tv.setTextColor(fg);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setGravity(Gravity.CENTER);
        if ("=".equals(token) || "C".equals(token)) {
            tv.setTypeface(Typeface.DEFAULT_BOLD);
        }
        tv.setOnClickListener(v -> onKeyPressed(token));
        return tv;
    }

    private void updateSciToggle() {
        sciRow.setVisibility(sciVisible ? View.VISIBLE : View.GONE);
        sciToggleBtn.setBackgroundColor(sciVisible ? BG_TOGGLE_ON : BG_TOGGLE_OFF);
        sciToggleBtn.setTextColor(sciVisible ? TXT_MINT : TXT_MUTED);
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
                if (justEvaluated && "(".equals(key)) {
                    expr.setLength(0);
                }
                justEvaluated = false;
                expr.append(key);
                updateDisplay(null, false);
                return;
            case "+":
            case "-":
            case "*":
            case "/":
            case "^":
                appendBinaryOp(key.charAt(0));
                updateDisplay(null, false);
                return;
            case "%":
                justEvaluated = false;
                if (expr.length() > 0) {
                    char last = expr.charAt(expr.length() - 1);
                    if (isDigit(last) || last == ')' || last == '%') {
                        expr.append('%');
                    }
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
                // Digit 0-9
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
            // Allow negative exponent or negative rhs after *, /, ^ (e.g. 2^-3, 5*-2)
            if (op == '-' && (last == '*' || last == '/' || last == '^')) {
                expr.append('-');
            } else {
                // Replace trailing operator(s)
                while (expr.length() > 0 && isBinaryOp(expr.charAt(expr.length() - 1))) {
                    expr.setLength(expr.length() - 1);
                }
                if (expr.length() > 0 || op == '-') {
                    expr.append(op);
                }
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
        if (expr.length() == 0 || !isDigit(expr.charAt(expr.length() - 1))) {
            expr.append("0.");
        } else {
            expr.append('.');
        }
    }

    private void toggleSign() {
        int len = expr.length();
        if (len == 0) {
            expr.append('-');
            return;
        }
        if (len == 1 && expr.charAt(0) == '-') {
            expr.setLength(0);
            return;
        }
        // Find start of trailing numeric literal (supports scientific notation like 1.5E+12)
        int end = len;
        int start = end;
        while (start > 0) {
            char c = expr.charAt(start - 1);
            if (isDigit(c) || c == '.') {
                start--;
            } else if ((c == '+' || c == '-') && start >= 2
                    && (expr.charAt(start - 2) == 'E' || expr.charAt(start - 2) == 'e')) {
                start -= 2;
            } else if ((c == 'E' || c == 'e') && start >= 2 && isDigit(expr.charAt(start - 2))) {
                start--;
            } else {
                break;
            }
        }
        if (start == end) {
            char last = expr.charAt(len - 1);
            if (last == '-') expr.setLength(len - 1);
            else expr.append('-');
            return;
        }
        if (start == 1 && expr.charAt(0) == '-') {
            expr.deleteCharAt(0);
        } else if (start >= 2 && expr.charAt(start - 1) == '-' && expr.charAt(start - 2) == '(') {
            expr.delete(start - 2, start);
        } else if (start >= 2 && expr.charAt(start - 1) == '-' && isBinaryOp(expr.charAt(start - 2))) {
            expr.deleteCharAt(start - 1);
        } else if (start == 0) {
            expr.insert(0, '-');
        } else if (expr.charAt(start - 1) == '(') {
            expr.insert(start, '-');
        } else {
            expr.insert(start, "(-");
        }
    }

    private void commitEvaluate() {
        if (expr.length() == 0) return;
        String raw = autoCloseParens(expr.toString());
        try {
            double val = Evaluator.evaluate(raw);
            String formatted = Evaluator.formatResult(val);
            lastHistory = raw + " = " + formatted;
            expr.setLength(0);
            expr.append(formatted);
            justEvaluated = true;
            updateDisplay(null, false);
        } catch (CalcException e) {
            updateDisplay(e.getMessage(), true);
        }
    }

    private void updateDisplay(String explicitMsg, boolean isError) {
        historyView.setText(lastHistory);
        String text = expr.length() == 0 ? "0" : expr.toString();
        exprView.setText(text);

        int len = text.length();
        float sizeSp = (len <= 11) ? 40f : (len <= 17 ? 31f : 24f);
        exprView.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        exprScroll.post(() -> exprScroll.fullScroll(View.FOCUS_RIGHT));

        if (explicitMsg != null) {
            previewView.setText(explicitMsg);
            previewView.setTextColor(isError ? TXT_CORAL : TXT_MINT);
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
            previewView.setTextColor(TXT_MINT);
        } catch (CalcException e) {
            if ("Cannot divide by 0".equals(e.getMessage()) || "Domain error".equals(e.getMessage())) {
                previewView.setText(e.getMessage());
                previewView.setTextColor(TXT_CORAL);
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

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isBinaryOp(char c) {
        return c == '+' || c == '-' || c == '*' || c == '/' || c == '^';
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** Dedicated exception for clean calculator error presentation. */
    public static final class CalcException extends Exception {
        public CalcException(String msg) {
            super(msg);
        }
    }

    /**
     * Pure Java recursive-descent mathematical expression evaluator.
     * Grammar:
     *   expr    := term ( ('+' | '-') term )*
     *   term    := unary ( ('*' | '/' | implicit-mul) unary )*
     *   unary   := ('+' | '-') unary | power
     *   power   := postfix ( '^' unary )?
     *   postfix := primary ( '%' )*
     *   primary := NUMBER | '(' expr ')' | 'sqrt' '(' expr ')' | 'sqrt' unary
     */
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
            if (ev.pos < ev.len) {
                throw new CalcException("Syntax error");
            }
            if (Double.isNaN(v)) throw new CalcException("Domain error");
            if (Double.isInfinite(v)) throw new CalcException("Overflow");
            return (v == 0.0) ? 0.0 : v;
        }

        public static String formatResult(double val) {
            if (val == 0.0) return "0";
            BigDecimal bd = BigDecimal.valueOf(val).round(MC).stripTrailingZeros();
            double abs = Math.abs(val);
            if (abs >= 1e12 || abs < 1e-7) {
                return bd.toString();
            }
            return bd.toPlainString();
        }

        private void skipSpaces() {
            while (pos < len && src.charAt(pos) <= ' ') pos++;
        }

        private boolean startsWithSqrt() {
            return pos + 4 <= len
                    && src.regionMatches(true, pos, "sqrt", 0, 4);
        }

        private boolean peekStartsImplicitMul() {
            if (pos >= len) return false;
            char c = src.charAt(pos);
            return c == '(' || c == '.' || (c >= '0' && c <= '9') || startsWithSqrt();
        }

        private double parseExpr() throws CalcException {
            double left = parseTerm();
            while (true) {
                skipSpaces();
                if (pos >= len) break;
                char c = src.charAt(pos);
                if (c == '+') {
                    pos++;
                    left += parseTerm();
                } else if (c == '-') {
                    pos++;
                    left -= parseTerm();
                } else {
                    break;
                }
            }
            return left;
        }

        private double parseTerm() throws CalcException {
            double left = parseUnary();
            while (true) {
                skipSpaces();
                if (pos >= len) break;
                char c = src.charAt(pos);
                if (c == '*') {
                    pos++;
                    left *= parseUnary();
                } else if (c == '/') {
                    pos++;
                    double right = parseUnary();
                    if (right == 0.0) {
                        throw new CalcException("Cannot divide by 0");
                    }
                    left /= right;
                } else if (peekStartsImplicitMul()) {
                    left *= parseUnary();
                } else {
                    break;
                }
            }
            return left;
        }

        private double parseUnary() throws CalcException {
            skipSpaces();
            if (pos >= len) throw new CalcException("Syntax error");
            char c = src.charAt(pos);
            if (c == '+') {
                pos++;
                return parseUnary();
            }
            if (c == '-') {
                pos++;
                return -parseUnary();
            }
            return parsePower();
        }

        private double parsePower() throws CalcException {
            double base = parsePostfix();
            skipSpaces();
            if (pos < len && src.charAt(pos) == '^') {
                pos++;
                double exp = parseUnary();
                if (base == 0.0 && exp < 0.0) {
                    throw new CalcException("Cannot divide by 0");
                }
                if (base < 0.0 && exp != Math.rint(exp)) {
                    throw new CalcException("Domain error");
                }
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
                if (pos < len && src.charAt(pos) == '%') {
                    pos++;
                    val /= 100.0;
                } else {
                    break;
                }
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
                if (pos >= len || src.charAt(pos) != ')') {
                    throw new CalcException("Missing ')'");
                }
                pos++;
                return inner;
            }
            if (startsWithSqrt()) {
                pos += 4;
                skipSpaces();
                double arg;
                if (pos < len && src.charAt(pos) == '(') {
                    pos++;
                    arg = parseExpr();
                    skipSpaces();
                    if (pos >= len || src.charAt(pos) != ')') {
                        throw new CalcException("Missing ')'");
                    }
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
            boolean hasDigits = false;
            boolean hasDot = false;
            while (pos < len) {
                char c = src.charAt(pos);
                if (c >= '0' && c <= '9') {
                    hasDigits = true;
                    pos++;
                } else if (c == '.' && !hasDot) {
                    hasDot = true;
                    pos++;
                } else {
                    break;
                }
            }
            if (!hasDigits) {
                throw new CalcException("Syntax error");
            }
            // Optional scientific exponent (e.g. 1.5E+12 from prior result)
            if (pos < len && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                int expMark = pos;
                pos++;
                if (pos < len && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) {
                    pos++;
                }
                int expDigits = 0;
                while (pos < len && src.charAt(pos) >= '0' && src.charAt(pos) <= '9') {
                    pos++;
                    expDigits++;
                }
                if (expDigits == 0) {
                    pos = expMark;
                }
            }
            try {
                return Double.parseDouble(src.substring(start, pos));
            } catch (NumberFormatException e) {
                throw new CalcException("Syntax error");
            }
        }
    }
}
