package org.carnot.ime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.inputmethodservice.InputMethodService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;

/**
 * CarnotImeService (CarnotOS Kestrel v0.6):
 * Daily-driver Single-View CPU-Canvas Keyboard (<= 18 KB APK, ~12 MB PSS).
 *
 * Features built with zero external dependencies and zero PopupWindow allocations:
 *   - Dedicated top number row (1-0) + full QWERTY + two symbol layers (?123 / #+=)
 *   - Auto-capitalization after sentences + double-tap Shift for CAPS LOCK
 *   - Continuous long-press Backspace deletion
 *   - Spacebar horizontal swipe to move text cursor left/right
 *   - Android 15 bottom navigation bar inset clearance
 *   - Clean resource release on onWindowHidden() and onTrimMemory()
 */
public final class CarnotImeService extends InputMethodService {

    private KeyboardCanvasView keyboardView;

    @Override
    public View onCreateInputView() {
        keyboardView = new KeyboardCanvasView(this);
        return keyboardView;
    }

    @Override
    public void onStartInputView(EditorInfo info, boolean restarting) {
        super.onStartInputView(info, restarting);
        if (keyboardView != null) {
            keyboardView.updateAutoCap(info);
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
            ic.deleteSurroundingText(1, 0);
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
            {"123",",","SPACE",".","RET"}
        };
        private final String[][] SYM1_ROWS = {
            {"1","2","3","4","5","6","7","8","9","0"},
            {"@","#","$","_","&","-","+","(",")","/"},
            {"*","\"","'",":",";","!","?","%","=","\\"},
            {"MORE","~","`","|","^","[","]","{","}","DEL"},
            {"ABC",",","SPACE",".","RET"}
        };
        private final String[][] SYM2_ROWS = {
            {"!","@","#","$","%","^","&","*","(",")"},
            {"<",">","[","]","{","}","_","-","+","="},
            {":",";","'","\"","/", "\\","|","~","`"},
            {"123","?","!",",",".","@","#","$","DEL"},
            {"ABC",",","SPACE",".","RET"}
        };

        private Paint bgPaint;
        private Paint keyPaint;
        private Paint specialKeyPaint;
        private Paint activePaint;
        private Paint previewBgPaint;
        private Paint textPaint;
        private final RectF rect = new RectF();
        private final RectF previewRect = new RectF();
        private final Handler handler = new Handler(Looper.getMainLooper());

        private boolean shifted = false;
        private boolean capsLock = false;
        private int mode = 0; // 0=alpha, 1=sym1, 2=sym2
        private int activeRow = -1;
        private int activeCol = -1;
        private long lastShiftTapMs = 0L;
        private int navBottomInset = 0;

        // Spacebar cursor-swipe state
        private boolean spaceSliding = false;
        private float spaceAnchorX = 0f;

        // Continuous backspace repeat
        private final Runnable repeatDelete = new Runnable() {
            @Override
            public void run() {
                if (activeRow >= 0 && activeCol >= 0) {
                    String[][] rows = currentRows();
                    if (activeRow < rows.length && activeCol < rows[activeRow].length
                            && "DEL".equals(rows[activeRow][activeCol])) {
                        commitKey("DEL");
                        handler.postDelayed(this, 65);
                    }
                }
            }
        };

        KeyboardCanvasView(Context ctx) {
            super(ctx);
            ensurePaints();

            // Android 15 edge-to-edge IME navigation bar clearance (prevents bottom row overlap)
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

        private void ensurePaints() {
            if (bgPaint != null) return;
            bgPaint = new Paint();
            bgPaint.setColor(Color.rgb(10, 12, 14));
            keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            keyPaint.setColor(Color.rgb(34, 38, 44));
            specialKeyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            specialKeyPaint.setColor(Color.rgb(24, 28, 34));
            activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            activePaint.setColor(Color.rgb(68, 165, 122));
            previewBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            previewBgPaint.setColor(Color.rgb(52, 60, 70));
            textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            textPaint.setColor(Color.WHITE);
            textPaint.setTextAlign(Paint.Align.CENTER);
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
            activePaint = null;
            previewBgPaint = null;
            textPaint = null;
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
            int keyAreaH = (int) (264 * getResources().getDisplayMetrics().density + 0.5f);
            setMeasuredDimension(w, keyAreaH + navBottomInset);
        }

        private String[][] currentRows() {
            if (mode == 1) return SYM1_ROWS;
            if (mode == 2) return SYM2_ROWS;
            return ALPHA_ROWS;
        }

        private float keyWeight(String k) {
            if ("SPACE".equals(k)) return 4.2f;
            if ("SHIFT".equals(k) || "DEL".equals(k) || "RET".equals(k)
                    || "123".equals(k) || "ABC".equals(k) || "MORE".equals(k)) {
                return 1.5f;
            }
            return 1.0f;
        }

        private boolean isSpecialKey(String k) {
            return k.length() > 1 && !"SPACE".equals(k);
        }

        @Override
        protected void onDraw(Canvas c) {
            ensurePaints();
            int w = getWidth();
            int h = getHeight();
            c.drawRect(0, 0, w, h, bgPaint);

            String[][] rows = currentRows();
            float density = getResources().getDisplayMetrics().density;
            float topPad = 24 * density; // Compact headroom for inline key preview badge
            float bodyH = h - topPad - navBottomInset;
            float rowH = bodyH / rows.length;
            float gap = 3.5f * density;
            float radius = 6 * density;
            textPaint.setTextSize(16.5f * getResources().getDisplayMetrics().scaledDensity);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textOffset = -(fm.ascent + fm.descent) * 0.5f;

            String previewLabel = null;
            float previewCenterX = 0f;
            float previewBottomY = 0f;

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
                    rect.set(x + gap * 0.5f, yTop, x + kw - gap * 0.5f, yBot);
                    boolean pressed = (r == activeRow && col == activeCol);
                    boolean shiftLit = "SHIFT".equals(k) && (shifted || capsLock);
                    Paint p = (pressed || shiftLit) ? activePaint : (isSpecialKey(k) ? specialKeyPaint : keyPaint);
                    c.drawRoundRect(rect, radius, radius, p);

                    String label = displayLabel(k);
                    c.drawText(label, rect.centerX(), rect.centerY() + textOffset, textPaint);

                    if (pressed && k.length() == 1) {
                        previewLabel = label;
                        previewCenterX = rect.centerX();
                        previewBottomY = rect.top - gap;
                    }
                    x += kw;
                }
            }

            // Inline key preview badge (zero PopupWindow allocation)
            if (previewLabel != null) {
                float pw = 38 * density;
                float ph = 34 * density;
                float left = Math.max(gap, Math.min(w - gap - pw, previewCenterX - pw * 0.5f));
                float top = Math.max(2 * density, previewBottomY - ph);
                previewRect.set(left, top, left + pw, top + ph);
                c.drawRoundRect(previewRect, radius, radius, previewBgPaint);
                c.drawText(previewLabel, previewRect.centerX(), previewRect.centerY() + textOffset, textPaint);
            }
        }

        private String displayLabel(String k) {
            if ("SPACE".equals(k)) return "carnot";
            if ("SHIFT".equals(k)) return capsLock ? "CAPS" : (shifted ? "SHF*" : "SHF");
            if ("DEL".equals(k)) return "DEL";
            if ("RET".equals(k)) return "GO";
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
                        spaceAnchorX = ev.getX();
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
            } else if ("ABC".equals(k)) {
                mode = 0;
            } else {
                String out = (mode == 0 && (shifted || capsLock) && k.length() == 1 && Character.isLetter(k.charAt(0)))
                        ? k.toUpperCase() : k;
                commitKey(out);
                if (!capsLock && shifted && k.length() == 1) {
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
