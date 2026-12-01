package io.github.magicbanana666.tn5250;

import java.util.ArrayList;

/** Display buffer + format table. Every access happens while holding the Screen's monitor. */
final class Screen {
    int rows = 24, cols = 80;
    byte[] buf = new byte[24 * 80];
    final ArrayList<Field> fields = new ArrayList<>();
    int cursor;
    int errorRow = -1;            // from the SOH header, 0-based
    final int[] keyMask = new int[3];

    boolean inError;
    private byte[] savedErrLine;
    private int savedErrRow, savedErrCursor;

    int size() { return rows * cols; }

    void clear(int r, int c) {
        rows = r;
        cols = c;
        buf = new byte[r * c];
        fields.clear();
        cursor = 0;
        errorRow = -1;
        keyMask[0] = keyMask[1] = keyMask[2] = 0;
        inError = false;
        savedErrLine = null;
    }

    int addr(int row1, int col1) {
        int a = (row1 - 1) * cols + (col1 - 1);
        if (a < 0) a = 0;
        if (a >= size()) a = size() - 1;
        return a;
    }

    int errRow() { return errorRow >= 0 && errorRow < rows ? errorRow : rows - 1; }

    Field fieldAt(int a) {
        for (Field f : fields) if (f.contains(a)) return f;
        return null;
    }

    Field inputAt(int a) {
        Field f = fieldAt(a);
        return f != null && !f.bypass() ? f : null;
    }

    Field firstInput() {
        for (Field f : fields) if (!f.bypass()) return f;
        return null;
    }

    Field nextInput(int a) {
        for (Field f : fields) if (!f.bypass() && f.start > a) return f;
        return firstInput();
    }

    Field prevInput(int a) {
        Field cur = fieldAt(a), best = null;
        for (Field f : fields) if (!f.bypass() && f.start < a && f != cur) best = f;
        if (best != null) return best;
        for (Field f : fields) if (!f.bypass()) best = f;
        return best;
    }

    void addField(Field nf) {
        for (int i = 0; i < fields.size(); i++) {
            Field f = fields.get(i);
            if (f.start == nf.start) { fields.set(i, nf); return; }
            if (f.start > nf.start) { fields.add(i, nf); return; }
        }
        fields.add(nf);
    }

    void nullField(Field f) {
        for (int a = f.start; a < f.end() && a < buf.length; a++) buf[a] = 0;
    }

    // ---- error line (Write Error Code) ----
    void beginError() {
        int r = errRow();
        if (!inError) {
            savedErrRow = r;
            savedErrCursor = cursor;
            savedErrLine = new byte[cols];
            System.arraycopy(buf, r * cols, savedErrLine, 0, cols);
        }
        java.util.Arrays.fill(buf, r * cols, r * cols + cols, (byte) 0);
        inError = true;
    }

    void endError() {
        if (!inError) return;
        if (savedErrLine != null && savedErrRow < rows)
            System.arraycopy(savedErrLine, 0, buf, savedErrRow * cols, cols);
        cursor = savedErrCursor;
        inError = false;
        savedErrLine = null;
    }

    // ---- save / restore ----
    static final class Snapshot {
        int rows, cols, cursor, errorRow;
        byte[] buf;
        ArrayList<Field> fields = new ArrayList<>();
        int[] mask = new int[3];
    }

    Snapshot snap() {
        Snapshot s = new Snapshot();
        s.rows = rows; s.cols = cols; s.cursor = cursor; s.errorRow = errorRow;
        s.buf = buf.clone();
        for (Field f : fields) s.fields.add(f.copy());
        System.arraycopy(keyMask, 0, s.mask, 0, 3);
        return s;
    }

    void restore(Snapshot s) {
        rows = s.rows; cols = s.cols; cursor = s.cursor; errorRow = s.errorRow;
        buf = s.buf.clone();
        fields.clear();
        for (Field f : s.fields) fields.add(f.copy());
        System.arraycopy(s.mask, 0, keyMask, 0, 3);
        inError = false;
        savedErrLine = null;
    }

    void roll(int ctl, int top1, int bot1) {
        int lines = ctl & 0x1F;
        boolean down = (ctl & 0x80) != 0;
        int top = Math.max(0, top1 - 1), bot = Math.min(rows - 1, bot1 - 1);
        if (lines == 0 || top > bot) return;
        int n = bot - top + 1;
        byte[] tmp = new byte[n * cols];
        System.arraycopy(buf, top * cols, tmp, 0, n * cols);
        java.util.Arrays.fill(buf, top * cols, (bot + 1) * cols, (byte) 0);
        for (int r = 0; r < n; r++) {
            int dst = down ? r + lines : r - lines;
            if (dst >= 0 && dst < n) System.arraycopy(tmp, r * cols, buf, (top + dst) * cols, cols);
        }
    }
}
