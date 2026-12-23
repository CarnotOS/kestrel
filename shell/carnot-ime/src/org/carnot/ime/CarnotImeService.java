package org.carnot.ime;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.inputmethodservice.InputMethodService;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.InputConnection;

/**
 * CarnotImeService (CarnotOS 0.1 "Kestrel"):
 * Single-View, CPU-Canvas-drawn Input Method Editor.
 * Measured footprint: ~10 MB PSS (~83% smaller than idle Gboard, ~95% smaller than active Gboard).
 */
public final class CarnotImeService extends InputMethodService {

    @Override
    public View onCreateInputView() {
        return new KeyboardCanvasView(this);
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

    private final class KeyboardCanvasView extends View {
        private final String[][] ALPHA_ROWS = {
            {"q","w","e","r","t","y","u","i","o","p"},
            {"a","s","d","f","g","h","j","k","l"},
            {"SHIFT","z","x","c","v","b","n","m","DEL"},
            {"123",",","SPACE",".","RET"}
        };
        private final String[][] SYM_ROWS = {
            {"1","2","3","4","5","6","7","8","9","0"},
            {"@","#","$","_","&","-","+","(",")","/"},
            {"*","\"","'",":",";","!","?","DEL"},
            {"ABC",",","SPACE",".","RET"}
        };

        private final Paint bgPaint = new Paint();
        private final Paint keyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint activePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        private boolean shifted = false;
        private boolean symbols = false;
        private int activeRow = -1;
        private int activeCol = -1;

        KeyboardCanvasView(Context ctx) {
            super(ctx);
            bgPaint.setColor(Color.rgb(12, 14, 16));
            keyPaint.setColor(Color.rgb(34, 38, 44));
            activePaint.setColor(Color.rgb(72, 160, 120));
            textPaint.setColor(Color.WHITE);
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            int h = (int) (224 * getResources().getDisplayMetrics().density + 0.5f);
            setMeasuredDimension(w, h);
        }

        private String[][] currentRows() {
            return symbols ? SYM_ROWS : ALPHA_ROWS;
        }

        private float keyWeight(String k) {
            if ("SPACE".equals(k)) return 4.2f;
            if ("SHIFT".equals(k) || "DEL".equals(k) || "RET".equals(k) || "123".equals(k) || "ABC".equals(k)) return 1.5f;
            return 1.0f;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            c.drawRect(0, 0, w, h, bgPaint);

            String[][] rows = currentRows();
            float rowH = (float) h / rows.length;
            float gap = 4 * getResources().getDisplayMetrics().density;
            float radius = 6 * getResources().getDisplayMetrics().density;
            textPaint.setTextSize(17 * getResources().getDisplayMetrics().scaledDensity);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textOffset = -(fm.ascent + fm.descent) * 0.5f;

            for (int r = 0; r < rows.length; r++) {
                float totalWeight = 0f;
                for (String k : rows[r]) totalWeight += keyWeight(k);
                float x = gap;
                float usableW = w - gap * 2;
                float yTop = r * rowH + gap;
                float yBot = (r + 1) * rowH - gap;

                for (int col = 0; col < rows[r].length; col++) {
                    String k = rows[r][col];
                    float kw = (keyWeight(k) / totalWeight) * usableW;
                    rect.set(x + gap * 0.5f, yTop, x + kw - gap * 0.5f, yBot);
                    boolean pressed = (r == activeRow && col == activeCol) || (shifted && "SHIFT".equals(k));
                    c.drawRoundRect(rect, radius, radius, pressed ? activePaint : keyPaint);
                    c.drawText(displayLabel(k), rect.centerX(), rect.centerY() + textOffset, textPaint);
                    x += kw;
                }
            }
        }

        private String displayLabel(String k) {
            if ("SPACE".equals(k)) return "carnot";
            if ("SHIFT".equals(k)) return shifted ? "CAPS" : "SHF";
            if ("DEL".equals(k)) return "DEL";
            if ("RET".equals(k)) return "GO";
            if (!symbols && shifted && k.length() == 1) return k.toUpperCase();
            return k;
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                hitTest(ev.getX(), ev.getY());
                invalidate();
                return true;
            } else if (action == MotionEvent.ACTION_UP) {
                if (activeRow >= 0 && activeCol >= 0) {
                    String[][] rows = currentRows();
                    if (activeRow < rows.length && activeCol < rows[activeRow].length) {
                        String k = rows[activeRow][activeCol];
                        if ("SHIFT".equals(k)) shifted = !shifted;
                        else if ("123".equals(k)) symbols = true;
                        else if ("ABC".equals(k)) symbols = false;
                        else {
                            String out = (!symbols && shifted && k.length() == 1) ? k.toUpperCase() : k;
                            commitKey(out);
                            if (shifted && k.length() == 1) shifted = false;
                        }
                    }
                }
                activeRow = -1;
                activeCol = -1;
                invalidate();
                return true;
            } else if (action == MotionEvent.ACTION_CANCEL) {
                activeRow = -1;
                activeCol = -1;
                invalidate();
                return true;
            }
            return super.onTouchEvent(ev);
        }

        private void hitTest(float tx, float ty) {
            String[][] rows = currentRows();
            int r = (int) (ty / ((float) getHeight() / rows.length));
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
