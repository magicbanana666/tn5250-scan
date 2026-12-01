package io.github.magicbanana666.tn5250;

/** One 5250 input field from the format table. start = address of the first data position. */
final class Field {
    final int start, len, ffw2, attr;
    int ffw1;

    Field(int start, int len, int ffw1, int ffw2, int attr) {
        this.start = start;
        this.len = len;
        this.ffw1 = ffw1;
        this.ffw2 = ffw2;
        this.attr = attr;
    }

    Field copy() {
        return new Field(start, len, ffw1, ffw2, attr);
    }

    int end() { return start + len; }                       // exclusive
    boolean contains(int a) { return a >= start && a < start + len; }
    boolean bypass() { return (ffw1 & 0x20) != 0; }
    boolean mdt() { return (ffw1 & 0x08) != 0; }
    void setMdt(boolean on) { ffw1 = on ? (ffw1 | 0x08) : (ffw1 & ~0x08); }
    int shift() { return ffw1 & 0x07; }                       // 3 numeric only, 5 digits only, 7 signed numeric
    boolean numericOnly() { int s = shift(); return s == 3 || s == 5 || s == 7; }
    boolean signed() { return shift() == 7; }
    boolean autoEnter() { return (ffw2 & 0x80) != 0; }
    boolean monocase() { return (ffw2 & 0x20) != 0; }
    int adjust() { return ffw2 & 0x07; }                      // 5 right zero fill, 6 right blank fill
    /** Last address the user can type in (signed numeric keeps the last position for the sign). */
    int dataEnd() { return signed() ? end() - 1 : end(); }
}
