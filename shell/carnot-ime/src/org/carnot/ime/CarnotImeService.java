package org.carnot.ime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.lang.ref.WeakReference;
import java.util.Locale;

/**
 * CarnotImeService (CarnotOS Kestrel v1.4):
 * Visual-first Single-View CPU-Canvas Keyboard (<= 18 KB APK) supporting all
 * 8 CarnotOS themes (Dark/Light x Warm/Cool x Color/Mono via carnot_visual_style),
 * RGB_565 surface format, machined rounded keycaps, procedural vector control icons,
 * spacebar swipe dots, built-in 40-emoji visual page, and aggressive hidden-state
 * buffer/view detachment on onWindowHidden / onFinishInputView / TRIM_MEMORY_UI_HIDDEN.
 */
public final class CarnotImeService extends InputMethodService {

    private static final String KEY_STYLE = "carnot_visual_style";
    private static final String ACTION_THEME_CHANGED = "org.carnot.ACTION_THEME_CHANGED";

    // 8 themes x 12 colors: tray, special, key, pressed, hairline, specular, lip, ink, secondary, accent, accentPressed, accentInk
    private static final int[] THEMES = {
        0xFF06070A, 0xFF101418, 0xFF181C20, 0xFF282C30, 0xFF282C30, 0xFF383C40, 0xFF000000, 0xFFF7F7F7, 0xFFA5A6A5, 0xFFFF5918, 0xFFD04410, 0xFFFFFFFF,
        0xFFEFEBE7, 0xFFE5DFD7, 0xFFFFFFFF, 0xFFD6D3CE, 0xFFD6D3CE, 0xFFFFFFFF, 0xFFC6C3BE, 0xFF181818, 0xFF525552, 0xFFD94612, 0xFFA8330B, 0xFFFFFFFF,
        0xFF000000, 0xFF141416, 0xFF202024, 0xFF2C2C32, 0xFF2C2C30, 0xFF3E3E44, 0xFF000000, 0xFFF5F5F5, 0xFFA1A1AA, 0xFFF5F5F5, 0xFFD4D4D8, 0xFF0A0A0C,
        0xFFE8E4DC, 0xFFDDD8CE, 0xFFFFFEFA, 0xFFCCC7BC, 0xFFCCC7BC, 0xFFFFFFFF, 0xFFBEB8AC, 0xFF181818, 0xFF57534E, 0xFF181818, 0xFF3F3F46, 0xFFF4F1EA,
        0xFF0B1020, 0xFF141E34, 0xFF202E4C, 0xFF2B3D63, 0xFF2A3B5E, 0xFF3C5280, 0xFF060914, 0xFFF1F5F9, 0xFF94A3B8, 0xFF2DD4BF, 0xFF14B8A6, 0xFF06201D,
        0xFFE5EFEC, 0xFFD7E5E1, 0xFFFFFFFF, 0xFFC8DCD6, 0xFFC8DCD6, 0xFFFFFFFF, 0xFFB4CCC5, 0xFF0F172A, 0xFF475569, 0xFF0D9488, 0xFF0F766E, 0xFFFFFFFF,
        0xFF121316, 0xFF1C1E23, 0xFF282B33, 0xFF343842, 0xFF323640, 0xFF454A57, 0xFF0A0B0D, 0xFFF1F5F9, 0xFF94A3B8, 0xFFE2E6EE, 0xFFCBD5E1, 0xFF121316,
        0xFFE8ECF2, 0xFFDCE2EC, 0xFFFFFFFF, 0xFFCBD5E1, 0xFFCBD5E1, 0xFFFFFFFF, 0xFFB8C4D4, 0xFF0F172A, 0xFF475569, 0xFF0F172A, 0xFF334155, 0xFFFFFFFF
    };

    private KeyboardCanvasView keyboardView;
    private StyleObserver styleObserver;
    private boolean themeReceiverRegistered = false;
    private int cachedNavBottomInset = 0;

    private final BroadcastReceiver themeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (keyboardView != null) {
                keyboardView.refreshTheme();
                keyboardView.invalidate();
            }
        }
    };

    private static final class StyleObserver extends ContentObserver {
        private final WeakReference<CarnotImeService> ref;

        StyleObserver(Handler h, CarnotImeService svc) {
            super(h);
            this.ref = new WeakReference<>(svc);
        }

        @Override
        public void onChange(boolean selfChange) {
            CarnotImeService svc = ref.get();
            if (svc != null && svc.keyboardView != null) {
                svc.keyboardView.refreshTheme();
                svc.keyboardView.invalidate();
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        IntentFilter f = new IntentFilter(ACTION_THEME_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(themeReceiver, f, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(themeReceiver, f);
        }
        themeReceiverRegistered = true;
        try {
            styleObserver = new StyleObserver(new Handler(Looper.getMainLooper()), this);
            getContentResolver().registerContentObserver(
                    Settings.System.getUriFor(KEY_STYLE), false, styleObserver);
        } catch (Throwable ignored) {}
    }

    private void configureWindowFormat() {
        try {
            if (getWindow() != null) {
                Window w = getWindow().getWindow();
                if (w != null) w.setFormat(PixelFormat.RGB_565);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public boolean onEvaluateFullscreenMode() {
        return false;
    }

    @Override
    public View onCreateInputView() {
        configureWindowFormat();
        keyboardView = new KeyboardCanvasView(this);
        return keyboardView;
    }

    private void ensureInputViewAttached() {
        configureWindowFormat();
        if (keyboardView == null) {
            keyboardView = new KeyboardCanvasView(this);
            setInputView(keyboardView);
        }
    }

    private void detachInputViewIfHidden() {
        if (keyboardView != null) {
            keyboardView.releaseTransientResources();
            keyboardView.setOnApplyWindowInsetsListener(null);
            if (keyboardView.getParent() instanceof ViewGroup) {
                ((ViewGroup) keyboardView.getParent()).removeView(keyboardView);
            }
            keyboardView = null;
        }
    }

    @Override
    public void onWindowShown() {
        super.onWindowShown();
        ensureInputViewAttached();
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        ensureInputViewAttached();
        keyboardView.refreshTheme();
        keyboardView.updateAutoCap(info);
        keyboardView.invalidate();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (keyboardView != null) {
            keyboardView.refreshTheme();
            keyboardView.invalidate();
        }
    }

    @Override
    public void onFinishInputView(boolean finishingInput) {
        super.onFinishInputView(finishingInput);
        if (keyboardView != null) {
            keyboardView.resetInteractionState();
            if (finishingInput && !isInputViewShown()) {
                detachInputViewIfHidden();
            }
        }
    }

    @Override
    public void onWindowHidden() {
        super.onWindowHidden();
        detachInputViewIfHidden();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN || !isInputViewShown()) {
            if (!isInputViewShown()) {
                detachInputViewIfHidden();
            } else if (keyboardView != null) {
                keyboardView.releaseTransientResources();
            }
        }
    }

    @Override
    public void onDestroy() {
        if (themeReceiverRegistered) {
            themeReceiverRegistered = false;
            try { unregisterReceiver(themeReceiver); } catch (Throwable ignored) {}
        }
        if (styleObserver != null) {
            try { getContentResolver().unregisterContentObserver(styleObserver); } catch (Throwable ignored) {}
            styleObserver = null;
        }
        detachInputViewIfHidden();
        super.onDestroy();
    }

    private void commitKey(String key) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        if ("DEL".equals(key)) {
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL));
        } else if ("RET".equals(key)) {
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
            ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
        } else if ("SPACE".equals(key)) {
            ic.commitText(" ", 1);
        } else {
            ic.commitText(key, 1);
        }
    }

    private void moveCursor(int direction) {
        InputConnection ic = getCurrentInputConnection();
        if (ic == null) return;
        int code = direction < 0 ? KeyEvent.KEYCODE_DPAD_LEFT : KeyEvent.KEYCODE_DPAD_RIGHT;
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, code));
        ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, code));
    }

    private final class KeyboardCanvasView extends View {
        private final String[][] ALPHA_ROWS = {
            {"1","2","3","4","5","6","7","8","9","0"},
            {"q","w","e","r","t","y","u","i","o","p"},
            {"a","s","d","f","g","h","j","k","l"},
            {"SHIFT","z","x","c","v","b","n","m","DEL"},
            {"123","EMOJI",",","SPACE",".","RET"}
        };
        private final String[][] SYM1_ROWS = {
            {"1","2","3","4","5","6","7","8","9","0"},
            {"@","#","$","_","&","-","+","(",")","/"},
            {"*","\"","'",":",";","!","?","%","=","\\"},
            {"MORE","~","`","|","^","[","]","{","}","DEL"},
            {"ABC","EMOJI",",","SPACE",".","RET"}
        };
        private final String[][] SYM2_ROWS = {
            {"!","@","#","$","%","^","&","*","(",")"},
            {"<",">","[","]","{","}","_","-","+","="},
            {":",";","'","\"","/","\\","|","~","`"},
            {"123","?","!",",",".","@","#","$","DEL"},
            {"ABC","EMOJI",",","SPACE",".","RET"}
        };
        private final String[][] EMOJI_ROWS = {
            {"\uD83D\uDE02","\u2764\uFE0F","\uD83D\uDE4F","\uD83D\uDC4D","\uD83D\uDD25","\uD83D\uDE0A","\uD83C\uDF89","\uD83D\uDC4C","\uD83D\uDE0D","\uD83D\uDE2D"},
            {"\uD83E\uDD70","\u2728","\uD83D\uDCAF","\uD83E\uDD1D","\uD83D\uDE4C","\uD83C\uDF82","\uD83E\uDD73","\uD83D\uDC90","\u2615","\uD83C\uDDEE\uD83C\uDDF3"},
            {"\uD83D\uDE2E","\uD83E\uDD14","\uD83D\uDE05","\uD83D\uDE0E","\uD83E\uDEE1","\uD83D\uDC4F","\uD83D\uDCAA","\uD83D\uDE4F\uD83C\uDFFD","\u2764\uFE0F\u200D\uD83D\uDD25","\uD83D\uDE80"},
            {"\uD83C\uDF1F","\uD83D\uDCA1","\uD83D\uDCF1","\uD83C\uDFB5","\uD83D\uDCF7","\uD83D\uDCDE","\u2705","\u274C","\u26A0\uFE0F","\u23F0"},
            {"ABC","123","SPACE","DEL","RET"}
        };

        // 8-theme resolved palette tokens
        private int colTray;
        private int colKey;
        private int colSpecial;
        private int colPressed;
        private int colHairline;
        private int colSpecular;
        private int colLip;
        private int colInk;
        private int colSecondary;
        private int colAccent;
        private int colAccentPressed;
        private int colAccentInk;

        private Paint bgPaint;
        private Paint keyPaint;
        private Paint specialKeyPaint;
        private Paint pressedPaint;
        private Paint accentPaint;
        private Paint accentPressedPaint;
        private Paint strokePaint;
        private Paint specPaint;
        private Paint lipPaint;
        private Paint textPaint;
        private Paint iconPaint;
        private final RectF rect = new RectF();
        private final RectF lipRect = new RectF();
        private final RectF previewRect = new RectF();
        private final Path iconPath = new Path();
        private final Handler handler = new Handler(Looper.getMainLooper());

        private boolean shifted = false;
        private boolean capsLock = false;
        private int mode = 0; // 0=alpha, 1=sym1, 2=sym2, 3=emoji
        private int activeRow = -1;
        private int activeCol = -1;
        private long lastShiftTapMs = 0L;
        private int navBottomInset = 0;

        private boolean spaceSliding = false;
        private float spaceAnchorX = 0f;

        private final Runnable repeatDelete = new Runnable() {
            @Override
            public void run() {
                if (activeRow >= 0 && activeCol >= 0) {
                    String[][] rows = currentRows();
                    if (activeRow < rows.length && activeCol < rows[activeRow].length
                            && "DEL".equals(rows[activeRow][activeCol])) {
                        commitKey("DEL");
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        handler.postDelayed(this, 65);
                    }
                }
            }
        };

        KeyboardCanvasView(Context ctx) {
            super(ctx);
            refreshTheme();

            navBottomInset = (cachedNavBottomInset > 0)
                    ? cachedNavBottomInset
                    : (int) (44 * getResources().getDisplayMetrics().density + 0.5f);
            setOnApplyWindowInsetsListener((v, insets) -> {
                if (Build.VERSION.SDK_INT >= 30) {
                    int b = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                    if (b > 0 && b != navBottomInset) {
                        navBottomInset = b;
                        cachedNavBottomInset = b;
                        requestLayout();
                        invalidate();
                    }
                }
                return insets;
            });
        }

        void refreshTheme() {
            int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            boolean dark = (night != Configuration.UI_MODE_NIGHT_NO);
            String raw = null;
            try {
                raw = Settings.System.getString(getContentResolver(), KEY_STYLE);
            } catch (Throwable ignored) {}
            if (raw == null || raw.trim().isEmpty()) raw = "warm:color:waves";
            String[] p = raw.trim().toLowerCase(Locale.ROOT).split(":");
            boolean cool = p.length > 0 && "cool".equals(p[0]);
            boolean mono = p.length > 1 && "mono".equals(p[1]);

            int o = ((cool ? 4 : 0) + (mono ? 2 : 0) + (dark ? 0 : 1)) * 12;
            colTray = THEMES[o]; colSpecial = THEMES[o + 1]; colKey = THEMES[o + 2]; colPressed = THEMES[o + 3];
            colHairline = THEMES[o + 4]; colSpecular = THEMES[o + 5]; colLip = THEMES[o + 6]; colInk = THEMES[o + 7];
            colSecondary = THEMES[o + 8]; colAccent = THEMES[o + 9]; colAccentPressed = THEMES[o + 10]; colAccentInk = THEMES[o + 11];
            if (bgPaint != null) applyPaintColors();
        }

        private void applyPaintColors() {
            bgPaint.setColor(colTray);
            keyPaint.setColor(colKey);
            specialKeyPaint.setColor(colSpecial);
            pressedPaint.setColor(colPressed);
            accentPaint.setColor(colAccent);
            accentPressedPaint.setColor(colAccentPressed);
            strokePaint.setColor(colHairline);
            specPaint.setColor(colSpecular);
            lipPaint.setColor(colLip);
            textPaint.setColor(colInk);
        }

        private void ensurePaints() {
            if (bgPaint != null) return;
            bgPaint = new Paint();
            keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            specialKeyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            pressedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            accentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            accentPressedPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(1f);
            specPaint = new Paint();
            specPaint.setStrokeWidth(1f);
            lipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setTextAlign(Paint.Align.CENTER);
            iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            iconPaint.setStrokeCap(Paint.Cap.ROUND);
            iconPaint.setStrokeJoin(Paint.Join.ROUND);
            applyPaintColors();
        }

        void resetInteractionState() {
            handler.removeCallbacks(repeatDelete);
            activeRow = -1;
            activeCol = -1;
            spaceSliding = false;
            spaceAnchorX = 0f;
            lastShiftTapMs = 0L;
        }

        void releaseTransientResources() {
            resetInteractionState();
            handler.removeCallbacksAndMessages(null);
            iconPath.rewind();
            shifted = false;
            capsLock = false;
            mode = 0;
            bgPaint = null;
            keyPaint = null;
            specialKeyPaint = null;
            pressedPaint = null;
            accentPaint = null;
            accentPressedPaint = null;
            strokePaint = null;
            specPaint = null;
            lipPaint = null;
            textPaint = null;
            iconPaint = null;
        }

        @Override
        protected void onDetachedFromWindow() {
            releaseTransientResources();
            super.onDetachedFromWindow();
        }

        void updateAutoCap(EditorInfo info) {
            if (capsLock || mode != 0) return;
            InputConnection ic = getCurrentInputConnection();
            if (ic != null && info != null) {
                int caps = ic.getCursorCapsMode(info.inputType & InputType.TYPE_MASK_FLAGS);
                shifted = (caps != 0);
                invalidate();
            }
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int keyAreaH = (int) (272 * getResources().getDisplayMetrics().density + 0.5f);
            setMeasuredDimension(w, keyAreaH + navBottomInset);
        }

        private String[][] currentRows() {
            if (mode == 1) return SYM1_ROWS;
            if (mode == 2) return SYM2_ROWS;
            if (mode == 3) return EMOJI_ROWS;
            return ALPHA_ROWS;
        }

        private boolean isControlKey(String k) {
            return "SHIFT".equals(k) || "DEL".equals(k) || "RET".equals(k)
                    || "123".equals(k) || "ABC".equals(k) || "MORE".equals(k)
                    || "EMOJI".equals(k) || "SPACE".equals(k);
        }

        private float keyWeight(String k) {
            if ("SPACE".equals(k)) return (mode == 3) ? 3.2f : 3.7f;
            if ("RET".equals(k)) return 1.55f;
            if ("SHIFT".equals(k) || "DEL".equals(k) || "MORE".equals(k)) return 1.45f;
            if ("123".equals(k) || "ABC".equals(k)) return 1.35f;
            if ("EMOJI".equals(k)) return 1.15f;
            if (",".equals(k) || ".".equals(k)) return 0.85f;
            return 1.0f;
        }

        @Override
        protected void onDraw(Canvas c) {
            ensurePaints();
            int w = getWidth();
            int h = getHeight();
            c.drawRect(0, 0, w, h, bgPaint);

            float density = getResources().getDisplayMetrics().density;
            c.drawLine(0, 0.5f, w, 0.5f, strokePaint);

            String[][] rows = currentRows();
            float topPad = 24 * density;
            float bodyH = h - topPad - navBottomInset;
            float rowH = bodyH / rows.length;
            float gap = 3.2f * density;
            float radius = 8f * density;
            float textSz = 16.5f * density;
            float emojiSz = 20.5f * density;

            String previewLabel = null;
            float previewCenterX = 0f;
            float previewBottomY = 0f;
            boolean previewEmoji = false;

            for (int r = 0; r < rows.length; r++) {
                float totalWeight = 0f;
                for (String k : rows[r]) totalWeight += keyWeight(k);
                float x = gap;
                float usableW = w - gap * 2;
                float yTop = topPad + r * rowH + gap;
                float yBot = topPad + (r + 1) * rowH - gap;

                for (int col = 0; col < rows[r].length; col++) {
                    String k = rows[r][col];
                    float kw = (keyWeight(k) / totalWeight) * usableW;
                    rect.set(x + gap * 0.45f, yTop, x + kw - gap * 0.45f, yBot);
                    boolean pressed = (r == activeRow && col == activeCol);
                    boolean isRet = "RET".equals(k);
                    boolean isCtrl = isControlKey(k) && !"SPACE".equals(k);

                    lipRect.set(rect.left, rect.top + 1.5f, rect.right, rect.bottom + 1.5f);
                    c.drawRoundRect(lipRect, radius, radius, lipPaint);

                    Paint fill = isRet ? (pressed ? accentPressedPaint : accentPaint)
                            : (pressed ? pressedPaint : (isCtrl ? specialKeyPaint : keyPaint));
                    c.drawRoundRect(rect, radius, radius, fill);

                    if (!isRet) {
                        c.drawRoundRect(rect, radius, radius, strokePaint);
                        float sx0 = rect.left + radius;
                        float sx1 = rect.right - radius;
                        if (sx1 > sx0 + 2f) {
                            c.drawLine(sx0, rect.top + 1f, sx1, rect.top + 1f, specPaint);
                        }
                    }

                    float cx = rect.centerX();
                    float cy = rect.centerY();
                    if ("SHIFT".equals(k)) {
                        drawShiftIcon(c, cx, cy, density);
                    } else if ("DEL".equals(k)) {
                        drawBackspaceIcon(c, cx, cy, density);
                    } else if (isRet) {
                        drawReturnIcon(c, cx, cy, density);
                    } else if ("SPACE".equals(k)) {
                        drawSpaceDots(c, cx, cy, density, pressed || spaceSliding);
                    } else {
                        boolean isEmojiCell = (mode == 3 && r < 4) || "EMOJI".equals(k);
                        textPaint.setTextSize(isEmojiCell ? emojiSz : (isCtrl ? 13f * density : textSz));
                        textPaint.setColor(isCtrl ? colSecondary : colInk);
                        Paint.FontMetrics fm = textPaint.getFontMetrics();
                        float offset = -(fm.ascent + fm.descent) * 0.5f;
                        String label = displayLabel(k);
                        c.drawText(label, cx, cy + offset, textPaint);

                        if (pressed && !isControlKey(k)) {
                            previewLabel = label;
                            previewCenterX = cx;
                            previewBottomY = rect.top - gap;
                            previewEmoji = isEmojiCell;
                        }
                    }
                    x += kw;
                }
            }

            if (previewLabel != null) {
                float pw = 42 * density;
                float ph = 38 * density;
                float left = Math.max(gap, Math.min(w - gap - pw, previewCenterX - pw * 0.5f));
                float top = Math.max(2 * density, previewBottomY - ph);
                previewRect.set(left, top, left + pw, top + ph);
                c.drawRoundRect(previewRect, radius, radius, pressedPaint);
                c.drawRoundRect(previewRect, radius, radius, strokePaint);
                textPaint.setTextSize((previewEmoji ? 24f : 20f) * density);
                textPaint.setColor(colInk);
                Paint.FontMetrics pfm = textPaint.getFontMetrics();
                float pOff = -(pfm.ascent + pfm.descent) * 0.5f;
                c.drawText(previewLabel, previewRect.centerX(), previewRect.centerY() + pOff, textPaint);
            }
        }

        private void drawShiftIcon(Canvas c, float cx, float cy, float d) {
            float s = 8.5f * d;
            boolean active = shifted || capsLock;
            iconPath.reset();
            iconPath.moveTo(cx, cy - s * 0.95f);
            iconPath.lineTo(cx + s, cy + s * 0.08f);
            iconPath.lineTo(cx + s * 0.45f, cy + s * 0.08f);
            iconPath.lineTo(cx + s * 0.45f, cy + s * 0.72f);
            iconPath.lineTo(cx - s * 0.45f, cy + s * 0.72f);
            iconPath.lineTo(cx - s * 0.45f, cy + s * 0.08f);
            iconPath.lineTo(cx - s, cy + s * 0.08f);
            iconPath.close();

            iconPaint.setColor(active ? colAccent : colInk);
            iconPaint.setStyle(active ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
            iconPaint.setStrokeWidth(1.6f * d);
            c.drawPath(iconPath, iconPaint);
            if (capsLock) {
                iconPaint.setStyle(Paint.Style.FILL);
                c.drawCircle(cx, cy + s * 1.15f, 2.0f * d, iconPaint);
            }
        }

        private void drawBackspaceIcon(Canvas c, float cx, float cy, float d) {
            float w = 9.5f * d;
            float h = 6.5f * d;
            iconPath.reset();
            iconPath.moveTo(cx - w, cy);
            iconPath.lineTo(cx - w * 0.35f, cy - h);
            iconPath.lineTo(cx + w, cy - h);
            iconPath.lineTo(cx + w, cy + h);
            iconPath.lineTo(cx - w * 0.35f, cy + h);
            iconPath.close();

            iconPaint.setColor(colInk);
            iconPaint.setStyle(Paint.Style.STROKE);
            iconPaint.setStrokeWidth(1.6f * d);
            c.drawPath(iconPath, iconPaint);

            float xMid = cx + w * 0.25f;
            float cr = 2.8f * d;
            c.drawLine(xMid - cr, cy - cr, xMid + cr, cy + cr, iconPaint);
            c.drawLine(xMid + cr, cy - cr, xMid - cr, cy + cr, iconPaint);
        }

        private void drawReturnIcon(Canvas c, float cx, float cy, float d) {
            float w = 7.5f * d;
            float h = 5.0f * d;
            iconPaint.setColor(colAccentInk);
            iconPaint.setStyle(Paint.Style.STROKE);
            iconPaint.setStrokeWidth(2.0f * d);

            iconPath.reset();
            iconPath.moveTo(cx + w, cy - h);
            iconPath.lineTo(cx + w, cy + h * 0.35f);
            iconPath.lineTo(cx - w * 0.8f, cy + h * 0.35f);
            c.drawPath(iconPath, iconPaint);

            float ax = cx - w * 0.8f;
            float ay = cy + h * 0.35f;
            float ah = 3.8f * d;
            c.drawLine(ax + ah, ay - ah, ax, ay, iconPaint);
            c.drawLine(ax + ah, ay + ah, ax, ay, iconPaint);
        }

        private void drawSpaceDots(Canvas c, float cx, float cy, float d, boolean active) {
            iconPaint.setStyle(Paint.Style.FILL);
            iconPaint.setColor(active ? colAccent : colSecondary);
            float r = (active ? 2.4f : 1.9f) * d;
            float gap = 9.0f * d;
            c.drawCircle(cx - gap, cy, r, iconPaint);
            c.drawCircle(cx, cy, r, iconPaint);
            c.drawCircle(cx + gap, cy, r, iconPaint);
        }

        private String displayLabel(String k) {
            if ("EMOJI".equals(k)) return "\uD83D\uDE0A";
            if ("MORE".equals(k)) return "#+=";
            if (mode == 0 && (shifted || capsLock) && k.length() == 1 && Character.isLetter(k.charAt(0))) {
                return k.toUpperCase();
            }
            return k;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            float density = getResources().getDisplayMetrics().density;

            if (action == MotionEvent.ACTION_DOWN) {
                handler.removeCallbacks(repeatDelete);
                spaceSliding = false;
                hitTest(ev.getX(), ev.getY());
                String k = activeKey();
                if (k != null) {
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                    if ("DEL".equals(k)) {
                        handler.postDelayed(repeatDelete, 350);
                    } else if ("SPACE".equals(k)) {
                        spaceAnchorX = ev.getX();
                    }
                }
                invalidate();
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                if ("SPACE".equals(activeKey())) {
                    float dx = ev.getX() - spaceAnchorX;
                    float step = 18 * density;
                    if (Math.abs(dx) >= step) {
                        spaceSliding = true;
                        moveCursor(dx > 0 ? 1 : -1);
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        spaceAnchorX = ev.getX();
                        invalidate();
                    }
                    return true;
                }
                int prevR = activeRow, prevC = activeCol;
                hitTest(ev.getX(), ev.getY());
                if (prevR != activeRow || prevC != activeCol) {
                    handler.removeCallbacks(repeatDelete);
                    invalidate();
                }
                return true;
            } else if (action == MotionEvent.ACTION_UP) {
                handler.removeCallbacks(repeatDelete);
                String k = activeKey();
                if (k != null && !spaceSliding) {
                    handleKeyRelease(k);
                }
                activeRow = -1;
                activeCol = -1;
                spaceSliding = false;
                invalidate();
                return true;
            } else if (action == MotionEvent.ACTION_CANCEL) {
                handler.removeCallbacks(repeatDelete);
                activeRow = -1;
                activeCol = -1;
                spaceSliding = false;
                invalidate();
                return true;
            }
            return super.onTouchEvent(ev);
        }

        private String activeKey() {
            String[][] rows = currentRows();
            if (activeRow >= 0 && activeRow < rows.length && activeCol >= 0 && activeCol < rows[activeRow].length) {
                return rows[activeRow][activeCol];
            }
            return null;
        }

        private void handleKeyRelease(String k) {
            if ("SHIFT".equals(k)) {
                long now = System.currentTimeMillis();
                if (capsLock) {
                    capsLock = false;
                    shifted = false;
                } else if (shifted && (now - lastShiftTapMs) < 350) {
                    capsLock = true;
                } else {
                    shifted = !shifted;
                }
                lastShiftTapMs = now;
            } else if ("123".equals(k)) {
                mode = 1;
            } else if ("MORE".equals(k)) {
                mode = 2;
            } else if ("EMOJI".equals(k)) {
                mode = 3;
            } else if ("ABC".equals(k)) {
                mode = 0;
            } else {
                String out = (mode == 0 && (shifted || capsLock) && k.length() == 1 && Character.isLetter(k.charAt(0)))
                        ? k.toUpperCase() : k;
                commitKey(out);
                if (!capsLock && shifted && mode == 0 && !isControlKey(k)) {
                    shifted = false;
                }
                if (".".equals(k) && mode == 0 && !capsLock) {
                    shifted = true;
                }
            }
        }

        private void hitTest(float tx, float ty) {
            String[][] rows = currentRows();
            float density = getResources().getDisplayMetrics().density;
            float topPad = 24 * density;
            float bodyH = Math.max(1f, getHeight() - topPad - navBottomInset);
            if (ty > topPad + bodyH) {
                activeRow = -1;
                activeCol = -1;
                return;
            }
            int r = (int) ((ty - topPad) / (bodyH / rows.length));
            if (r < 0) r = 0;
            if (r >= rows.length) r = rows.length - 1;

            float totalWeight = 0f;
            for (String k : rows[r]) totalWeight += keyWeight(k);
            float x = 0f;
            float w = getWidth();
            int matched = -1;
            for (int col = 0; col < rows[r].length; col++) {
                float kw = (keyWeight(rows[r][col]) / totalWeight) * w;
                if (tx >= x && tx <= x + kw) {
                    matched = col;
                    break;
                }
                x += kw;
            }
            activeRow = r;
            activeCol = matched;
        }
    }
}
