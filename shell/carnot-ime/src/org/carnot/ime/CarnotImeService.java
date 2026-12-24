package org.carnot.ime;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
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
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

import java.util.Locale;

/**
 * CarnotImeService (CarnotOS Kestrel v1.2):
 * Visual-first Single-View CPU-Canvas Keyboard (<= 24 KB APK) supporting all
 * 8 CarnotOS themes (Dark/Light x Warm/Cool x Color/Mono via carnot_visual_style),
 * machined rounded keycaps, procedural vector control icons, spacebar swipe dots,
 * and built-in 40-emoji visual page with zero extra Views.
 */
public final class CarnotImeService extends InputMethodService {

    private static final String KEY_STYLE = "carnot_visual_style";
    private static final String ACTION_THEME_CHANGED = "org.carnot.ACTION_THEME_CHANGED";

    private KeyboardCanvasView keyboardView;
    private ContentObserver styleObserver;
    private boolean themeReceiverRegistered = false;

    private final BroadcastReceiver themeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (keyboardView != null) {
                keyboardView.refreshTheme();
                keyboardView.invalidate();
            }
        }
    };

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
            styleObserver = new ContentObserver(new Handler(Looper.getMainLooper())) {
                @Override
                public void onChange(boolean selfChange) {
                    if (keyboardView != null) {
                        keyboardView.refreshTheme();
                        keyboardView.invalidate();
                    }
                }
            };
            getContentResolver().registerContentObserver(
                    Settings.System.getUriFor(KEY_STYLE), false, styleObserver);
        } catch (Throwable ignored) {}
    }

    @Override
    public View onCreateInputView() {
        keyboardView = new KeyboardCanvasView(this);
        return keyboardView;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        if (keyboardView != null) {
            keyboardView.refreshTheme();
            keyboardView.updateAutoCap(info);
            keyboardView.invalidate();
        }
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
        }
    }

    @Override
    public void onWindowHidden() {
        super.onWindowHidden();
        if (keyboardView != null) {
            keyboardView.releaseTransientResources();
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (keyboardView == null) return;
        if (level >= TRIM_MEMORY_UI_HIDDEN || (!isInputViewShown() && level >= TRIM_MEMORY_RUNNING_LOW)) {
            keyboardView.releaseTransientResources();
        } else if (level >= TRIM_MEMORY_RUNNING_CRITICAL) {
            keyboardView.resetInteractionState();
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
        if (keyboardView != null) {
            keyboardView.releaseTransientResources();
            keyboardView = null;
        }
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

            navBottomInset = (int) (44 * getResources().getDisplayMetrics().density + 0.5f);
            setOnApplyWindowInsetsListener((v, insets) -> {
                if (Build.VERSION.SDK_INT >= 30) {
                    int b = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
                    if (b > 0) {
                        navBottomInset = b;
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

            if (!cool && !mono && dark) {
                // A1 Obsidian Coral
                colTray = 0xFF06070A; colSpecial = 0xFF101418; colKey = 0xFF181C20;
                colPressed = 0xFF282C30; colHairline = 0xFF282C30; colSpecular = 0xFF383C40; colLip = 0xFF000000;
                colInk = 0xFFF7F7F7; colSecondary = 0xFFA5A6A5;
                colAccent = 0xFFFF5918; colAccentPressed = 0xFFD04410; colAccentInk = 0xFFFFFFFF;
            } else if (!cool && !mono) {
                // A2 Warm Paper
                colTray = 0xFFEFEBE7; colSpecial = 0xFFE5DFD7; colKey = 0xFFFFFFFF;
                colPressed = 0xFFD6D3CE; colHairline = 0xFFD6D3CE; colSpecular = 0xFFFFFFFF; colLip = 0xFFC6C3BE;
                colInk = 0xFF181818; colSecondary = 0xFF525552;
                colAccent = 0xFFD94612; colAccentPressed = 0xFFA8330B; colAccentInk = 0xFFFFFFFF;
            } else if (!cool && dark) {
                // A3 Carbon Monolith
                colTray = 0xFF000000; colSpecial = 0xFF141416; colKey = 0xFF202024;
                colPressed = 0xFF2C2C32; colHairline = 0xFF2C2C30; colSpecular = 0xFF3E3E44; colLip = 0xFF000000;
                colInk = 0xFFF5F5F5; colSecondary = 0xFFA1A1AA;
                colAccent = 0xFFF5F5F5; colAccentPressed = 0xFFD4D4D8; colAccentInk = 0xFF0A0A0C;
            } else if (!cool) {
                // A4 E-Ink Paper
                colTray = 0xFFE8E4DC; colSpecial = 0xFFDDD8CE; colKey = 0xFFFFFEFA;
                colPressed = 0xFFCCC7BC; colHairline = 0xFFCCC7BC; colSpecular = 0xFFFFFFFF; colLip = 0xFFBEB8AC;
                colInk = 0xFF181818; colSecondary = 0xFF57534E;
                colAccent = 0xFF181818; colAccentPressed = 0xFF3F3F46; colAccentInk = 0xFFF4F1EA;
            } else if (!mono && dark) {
                // B1 Midnight Silk
                colTray = 0xFF0B1020; colSpecial = 0xFF141E34; colKey = 0xFF202E4C;
                colPressed = 0xFF2B3D63; colHairline = 0xFF2A3B5E; colSpecular = 0xFF3C5280; colLip = 0xFF060914;
                colInk = 0xFFF1F5F9; colSecondary = 0xFF94A3B8;
                colAccent = 0xFF2DD4BF; colAccentPressed = 0xFF14B8A6; colAccentInk = 0xFF06201D;
            } else if (!mono) {
                // B2 Cloud Mint
                colTray = 0xFFE5EFEC; colSpecial = 0xFFD7E5E1; colKey = 0xFFFFFFFF;
                colPressed = 0xFFC8DCD6; colHairline = 0xFFC8DCD6; colSpecular = 0xFFFFFFFF; colLip = 0xFFB4CCC5;
                colInk = 0xFF0F172A; colSecondary = 0xFF475569;
                colAccent = 0xFF0D9488; colAccentPressed = 0xFF0F766E; colAccentInk = 0xFFFFFFFF;
            } else if (dark) {
                // B3 Graphite Studio
                colTray = 0xFF121316; colSpecial = 0xFF1C1E23; colKey = 0xFF282B33;
                colPressed = 0xFF343842; colHairline = 0xFF323640; colSpecular = 0xFF454A57; colLip = 0xFF0A0B0D;
                colInk = 0xFFF1F5F9; colSecondary = 0xFF94A3B8;
                colAccent = 0xFFE2E6EE; colAccentPressed = 0xFFCBD5E1; colAccentInk = 0xFF121316;
            } else {
                // B4 Chalk Studio
                colTray = 0xFFE8ECF2; colSpecial = 0xFFDCE2EC; colKey = 0xFFFFFFFF;
                colPressed = 0xFFCBD5E1; colHairline = 0xFFCBD5E1; colSpecular = 0xFFFFFFFF; colLip = 0xFFB8C4D4;
                colInk = 0xFF0F172A; colSecondary = 0xFF475569;
                colAccent = 0xFF0F172A; colAccentPressed = 0xFF334155; colAccentInk = 0xFFFFFFFF;
            }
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
