package io.github.magicbanana666.tn5250;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.InputType;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputMethodManager;

/** Draws the 5250 screen and turns touches / keys / IME input into session calls. */
public final class TerminalView extends View {
    private static final int GREEN = 0xFF3CFF3C, WHITE = 0xFFFFFFFF, RED = 0xFFFF5050, TURQ = 0xFF40FFFF,
            YELLOW = 0xFFFFFF40, PINK = 0xFFFF70FF, BLUE = 0xFF7FA8FF;
    // per attribute 0x20..0x3F: color, flags (1 reverse, 2 underline, 4 nondisplay)
    private static final int[] COLOR = {
            GREEN, GREEN, WHITE, WHITE, GREEN, GREEN, WHITE, GREEN,
            RED, RED, RED, RED, RED, RED, RED, RED,
            TURQ, TURQ, YELLOW, YELLOW, TURQ, TURQ, YELLOW, TURQ,
            PINK, PINK, BLUE, BLUE, PINK, PINK, BLUE, BLUE};
    private static final int[] FLAGS = {
            0, 1, 0, 1, 2, 3, 2, 4,
            0, 1, 0, 1, 2, 3, 2, 4,
            0, 1, 0, 1, 2, 3, 2, 4,
            0, 1, 0, 1, 2, 3, 2, 4};

    private final Session session = Session.get();
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint();
    private final float charWPer100;
    private float zoom = 1f, offX, offY, cellW, cellH, ascent;
    private final ScaleGestureDetector scale;
    private final GestureDetector gestures;
    private String composing = "";
    private int lastCursor = -1;
    private final char[] one = new char[1];
    /** Enter on a (hardware/scanner) keyboard: true = send Enter, false = Field Exit. */
    public boolean enterKeySendsEnter = true;

    public TerminalView(Context ctx) {
        super(ctx);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(100);
        charWPer100 = text.measureText("W");
        setFocusable(true);
        setFocusableInTouchMode(true);
        setBackgroundColor(Color.BLACK);
        scale = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                float old = zoom;
                zoom = Math.max(1f, Math.min(4f, zoom * d.getScaleFactor()));
                float f = zoom / old;
                offX = (offX + d.getFocusX()) * f - d.getFocusX();
                offY = (offY + d.getFocusY()) * f - d.getFocusY();
                clampOffsets();
                invalidate();
                return true;
            }
        });
        gestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                offX += dx;
                offY += dy;
                clampOffsets();
                invalidate();
                return true;
            }

            @Override public boolean onSingleTapUp(MotionEvent e) {
                int col = (int) ((e.getX() + offX) / cellW), row = (int) ((e.getY() + offY) / cellH);
                session.setCursor(row, col);
                showKeyboard();
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                zoom = zoom > 1.2f ? 1f : 2f;
                layoutCells();
                ensureCursorVisible(true);
                invalidate();
                return true;
            }
        });
    }

    public void showKeyboard() {
        requestFocus();
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.showSoftInput(this, 0);
    }

    public void toggleKeyboard() {
        requestFocus();
        InputMethodManager imm = (InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (!imm.hideSoftInputFromWindow(getWindowToken(), 0)) imm.showSoftInput(this, 0);
    }

    private void layoutCells() {
        int cols = session.screen.cols;
        float fit = getWidth() / (float) cols / (charWPer100 / 100f);
        text.setTextSize(fit * zoom);
        cellW = getWidth() / (float) cols * zoom;
        Paint.FontMetrics fm = text.getFontMetrics();
        cellH = (fm.descent - fm.ascent) * 1.05f;
        ascent = -fm.ascent;
        clampOffsets();
    }

    private void clampOffsets() {
        float maxX = Math.max(0, cellW * session.screen.cols - getWidth());
        float maxY = Math.max(0, cellH * session.screen.rows - getHeight());
        offX = Math.max(0, Math.min(maxX, offX));
        offY = Math.max(0, Math.min(maxY, offY));
    }

    private void ensureCursorVisible(boolean force) {
        Screen s = session.screen;
        int cur = s.cursor;
        if (!force && cur == lastCursor) return;
        lastCursor = cur;
        float x = (cur % s.cols) * cellW, y = (cur / s.cols) * cellH;
        if (x < offX) offX = x - cellW * 4;
        else if (x + cellW > offX + getWidth()) offX = x + cellW * 5 - getWidth();
        if (y < offY) offY = y - cellH;
        else if (y + cellH > offY + getHeight()) offY = y + cellH * 2 - getHeight();
        clampOffsets();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (ow == 0 || (w > h) != (ow > oh)) {
            // portrait: zoom in so the screen uses the height (cursor-follow pans sideways); landscape: fit width
            zoom = 1f;
            layoutCells();
            if (h > w && cellH > 0) zoom = Math.max(1f, Math.min(2.2f, h / (cellH * session.screen.rows)));
        }
        layoutCells();
        ensureCursorVisible(true);
    }

    @Override protected void onDraw(Canvas c) {
        Screen s = session.screen;
        Ebcdic ebc = session.ebc;
        synchronized (s) {
            if (Math.abs(cellW * s.cols - getWidth() * zoom) > 1) layoutCells();
            ensureCursorVisible(false);
            c.save();
            c.translate(-offX, -offY);
            int attr = 0x20;
            int firstRow = Math.max(0, (int) (offY / cellH)), lastRow = Math.min(s.rows - 1, (int) ((offY + getHeight()) / cellH) + 1);
            for (int r = 0; r < s.rows; r++) {
                boolean visible = r >= firstRow && r <= lastRow;
                float y = r * cellH;
                for (int col = 0; col < s.cols; col++) {
                    int a = r * s.cols + col;
                    int b = s.buf[a] & 0xFF;
                    if (b >= 0x20 && b <= 0x3F) { attr = b; continue; }
                    if (!visible) continue;
                    int color = COLOR[attr - 0x20], fl = FLAGS[attr - 0x20];
                    float x = col * cellW;
                    if ((fl & 4) != 0) continue;
                    int fg = color;
                    if ((fl & 1) != 0) {
                        fill.setColor(color);
                        c.drawRect(x, y, x + cellW + 0.5f, y + cellH, fill);
                        fg = Color.BLACK;
                    }
                    char ch = ebc.toChar(b);
                    if (ch != ' ') {
                        text.setColor(fg);
                        one[0] = ch;
                        c.drawText(one, 0, 1, x + (cellW - text.measureText(one, 0, 1)) / 2f, y + ascent, text);
                    }
                    if ((fl & 2) != 0) {
                        fill.setColor(fg);
                        c.drawRect(x, y + cellH - Math.max(1.5f, cellH / 14), x + cellW + 0.5f, y + cellH, fill);
                    }
                }
            }
            // cursor
            int cr = s.cursor / s.cols, cc = s.cursor % s.cols;
            fill.setColor(session.insertMode ? 0xA0FF8000 : 0xA0FFFFFF);
            float x = cc * cellW, y = cr * cellH;
            c.drawRect(x, y + cellH * 0.72f, x + cellW, y + cellH, fill);
            c.restore();
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        scale.onTouchEvent(e);
        if (!scale.isInProgress()) gestures.onTouchEvent(e);
        return true;
    }

    // ---------------------------------------------------------------- keys (hardware keyboard, scanner wedge)

    @Override public boolean onKeyDown(int code, KeyEvent ev) {
        switch (code) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (enterKeySendsEnter) session.sendAid(Session.AID_ENTER); else session.fieldExit(false);
                return true;
            case KeyEvent.KEYCODE_TAB:
                if (ev.isShiftPressed()) session.backTab(); else session.tab();
                return true;
            case KeyEvent.KEYCODE_DEL: session.backspace(); return true;
            case KeyEvent.KEYCODE_FORWARD_DEL: session.delete(); return true;
            case KeyEvent.KEYCODE_DPAD_UP: session.moveCursor(-1, 0); return true;
            case KeyEvent.KEYCODE_DPAD_DOWN: session.moveCursor(1, 0); return true;
            case KeyEvent.KEYCODE_DPAD_LEFT: session.moveCursor(0, -1); return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT: session.moveCursor(0, 1); return true;
            case KeyEvent.KEYCODE_PAGE_UP: session.sendAid(Session.AID_ROLLDOWN); return true;
            case KeyEvent.KEYCODE_PAGE_DOWN: session.sendAid(Session.AID_ROLLUP); return true;
            case KeyEvent.KEYCODE_ESCAPE: session.reset(); return true;
            case KeyEvent.KEYCODE_INSERT: session.toggleInsert(); return true;
            case KeyEvent.KEYCODE_MOVE_HOME: session.home(); return true;
        }
        if (code >= KeyEvent.KEYCODE_F1 && code <= KeyEvent.KEYCODE_F12) {
            int n = code - KeyEvent.KEYCODE_F1 + 1 + (ev.isShiftPressed() ? 12 : 0);
            session.sendAid(Session.aidF(n));
            return true;
        }
        int uc = ev.getUnicodeChar();
        if (uc > 0 && !Character.isISOControl(uc)) {
            session.type(String.valueOf((char) uc));
            return true;
        }
        return super.onKeyDown(code, ev);
    }

    @Override public boolean onKeyMultiple(int code, int count, KeyEvent ev) {
        if (code == KeyEvent.KEYCODE_UNKNOWN && ev.getCharacters() != null) {
            typeText(ev.getCharacters());
            return true;
        }
        return super.onKeyMultiple(code, count, ev);
    }

    /** Text from the IME or a keyboard-wedge scanner: CR/LF act as the Enter key, TAB as Tab. */
    private void typeText(CharSequence t) {
        int from = 0;
        for (int k = 0; k < t.length(); k++) {
            char ch = t.charAt(k);
            if (ch != '\n' && ch != '\r' && ch != '\t') continue;
            if (k > from) session.type(t.subSequence(from, k));
            from = k + 1;
            if (ch == '\t') session.tab();
            else if (ch == '\r' && k + 1 < t.length() && t.charAt(k + 1) == '\n') continue; // CRLF = one Enter
            else if (enterKeySendsEnter) session.sendAid(Session.AID_ENTER);
            else session.fieldExit(false);
        }
        if (from < t.length()) session.type(t.subSequence(from, t.length()));
    }

    // ---------------------------------------------------------------- soft keyboard

    @Override public boolean onCheckIsTextEditor() { return true; }

    @Override public InputConnection onCreateInputConnection(EditorInfo out) {
        out.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN | EditorInfo.IME_ACTION_GO;
        composing = "";
        return new BaseInputConnection(this, false) {
            private void dropComposing() {
                for (int k = 0; k < composing.length(); k++) session.backspace();
                composing = "";
            }

            @Override public boolean commitText(CharSequence t, int pos) {
                dropComposing();
                if (t.length() > 0) typeText(t);
                return true;
            }

            @Override public boolean setComposingText(CharSequence t, int pos) {
                dropComposing();
                if (t.length() > 0) typeText(t);
                composing = t.toString();
                return true;
            }

            @Override public boolean finishComposingText() {
                composing = "";
                return true;
            }

            @Override public boolean deleteSurroundingText(int before, int after) {
                for (int k = 0; k < before; k++) session.backspace();
                for (int k = 0; k < after; k++) session.delete();
                return true;
            }

            @Override public boolean sendKeyEvent(KeyEvent ev) {
                if (ev.getAction() == KeyEvent.ACTION_DOWN) TerminalView.this.onKeyDown(ev.getKeyCode(), ev);
                return true;
            }

            @Override public boolean performEditorAction(int action) {
                session.sendAid(Session.AID_ENTER);
                return true;
            }
        };
    }
}
