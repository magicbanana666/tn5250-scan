package io.github.magicbanana666.tn5250;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** TN5250 client session (RFC 1205 / 2877 / 4777). One per app process. */
public final class Session {
    public interface Listener {
        void onUpdate();
        void onStatus();
        void onBell();
    }

    public static final class Config {
        public String host, dev, cp;
        public int port;
        public boolean ssl, wide;
    }

    private static Session instance;

    public static synchronized Session get() {
        if (instance == null) instance = new Session();
        return instance;
    }

    // AID codes
    public static final int AID_ENTER = 0xF1, AID_HELP = 0xF3, AID_ROLLDOWN = 0xF4, AID_ROLLUP = 0xF5,
            AID_PRINT = 0xF6, AID_RECBS = 0xF8, AID_CLEAR = 0xBD;

    public static int aidF(int n) { return n <= 12 ? 0x30 + n : 0xB0 + (n - 12); }

    private static final int IAC = 255, DONT = 254, DO = 253, WONT = 252, WILL = 251, SB = 250, SE = 240,
            EOR = 239, NOP = 241;
    private static final int OPT_BINARY = 0, OPT_TTYPE = 24, OPT_EOR = 25, OPT_ENVIRON = 39;

    final Screen screen = new Screen();
    volatile Ebcdic ebc = new Ebcdic("500");
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private final Object outLock = new Object();
    private Listener listener;
    private ScheduledExecutorService keep;
    private Socket sock;
    private OutputStream out;
    private volatile int generation;
    private Config cfg;

    public volatile String status = "Niet verbonden";
    public volatile boolean connected, connecting;

    // guarded by screen
    int pendingRead;
    boolean keyboardLocked = true;
    boolean insertMode;
    private int lastIc = -1;
    private final HashMap<Integer, Screen.Snapshot> saved = new HashMap<>();
    private int nextSave = 1;

    public void setListener(Listener l) { listener = l; }

    private void postUpdate() { ui.post(() -> { if (listener != null) listener.onUpdate(); }); }

    private void postStatus(String s) {
        status = s;
        ui.post(() -> { if (listener != null) listener.onStatus(); });
    }

    private void bell() { ui.post(() -> { if (listener != null) listener.onBell(); }); }

    // ------------------------------------------------------------------ connection

    public synchronized void connect(Config c) {
        disconnect();
        cfg = c;
        ebc = new Ebcdic(c.cp);
        final int gen = ++generation;
        connecting = true;
        synchronized (screen) {
            screen.clear(24, 80);
            pendingRead = 0;
            keyboardLocked = true;
            saved.clear();
        }
        postStatus("Verbinden met " + c.host + ":" + c.port + " ...");
        postUpdate();
        new Thread(() -> run(gen, c), "tn5250").start();
    }

    public synchronized void disconnect() {
        generation++;
        connected = false;
        connecting = false;
        if (keep != null) { keep.shutdownNow(); keep = null; }
        Socket s = sock;
        sock = null;
        synchronized (outLock) { out = null; }
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }

    public void userDisconnect() {
        disconnect();
        synchronized (screen) { pendingRead = 0; keyboardLocked = true; }
        postStatus("Niet verbonden");
        postUpdate();
    }

    private void run(int gen, Config c) {
        Socket s = null;
        try {
            s = new Socket();
            s.connect(new InetSocketAddress(c.host, c.port), 15000);
            s.setKeepAlive(true);
            s.setTcpNoDelay(true);
            if (c.ssl) {
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, new TrustManager[]{TRUST_ALL}, null);
                SSLSocket ss = (SSLSocket) ctx.getSocketFactory().createSocket(s, c.host, c.port, true);
                ss.startHandshake();
                s = ss;
            }
            synchronized (this) {
                if (gen != generation) { s.close(); return; }
                sock = s;
                synchronized (outLock) { out = new BufferedOutputStream(s.getOutputStream()); }
                connected = true;
                connecting = false;
                keep = Executors.newSingleThreadScheduledExecutor();
                keep.scheduleAtFixedRate(() -> sender.execute(() -> sendRaw(new byte[]{(byte) IAC, (byte) NOP})),
                        60, 60, TimeUnit.SECONDS);
            }
            postStatus("Verbonden met " + c.host);
            readLoop(s.getInputStream(), gen);
            fail(gen, "Verbinding gesloten door de AS/400");
        } catch (Exception e) {
            if (s != null) try { s.close(); } catch (IOException ignored) { }
            String m = e.getMessage();
            fail(gen, "Verbinding mislukt: " + (m != null ? m : e.getClass().getSimpleName()));
        }
    }

    private void fail(int gen, String msg) {
        synchronized (this) {
            if (gen != generation) return;
            disconnect();
        }
        synchronized (screen) { pendingRead = 0; keyboardLocked = true; }
        postStatus(msg);
        postUpdate();
    }

    private void sendRaw(byte[] b) {
        synchronized (outLock) {
            if (out == null) return;
            try {
                out.write(b);
                out.flush();
            } catch (IOException ignored) {
                // the reader thread notices the broken socket
            }
        }
    }

    private void sendRecord(int opcode, int flags, byte[] data) {
        int len = 10 + data.length;
        ByteArrayOutputStream e = new ByteArrayOutputStream(len + 16);
        byte[] hdr = {(byte) (len >> 8), (byte) len, 0x12, (byte) 0xA0, 0, 0, 4, (byte) flags, 0, (byte) opcode};
        for (byte x : hdr) { e.write(x); if ((x & 0xFF) == IAC) e.write(IAC); }
        for (byte x : data) { e.write(x); if ((x & 0xFF) == IAC) e.write(IAC); }
        e.write(IAC);
        e.write(EOR);
        byte[] fin = e.toByteArray();
        sender.execute(() -> sendRaw(fin));
    }

    private void telnet(int cmd, int opt) {
        byte[] b = {(byte) IAC, (byte) cmd, (byte) opt};
        sender.execute(() -> sendRaw(b));
    }

    // ------------------------------------------------------------------ telnet layer

    private void readLoop(InputStream in, int gen) throws IOException {
        ByteArrayOutputStream rec = new ByteArrayOutputStream(4096);
        ByteArrayOutputStream sb = new ByteArrayOutputStream(64);
        byte[] rb = new byte[8192];
        int st = 0, n;
        while ((n = in.read(rb)) > 0) {
            if (gen != generation) return;
            for (int k = 0; k < n; k++) {
                int b = rb[k] & 0xFF;
                switch (st) {
                    case 0:
                        if (b == IAC) st = 1; else rec.write(b);
                        break;
                    case 1:
                        st = 0;
                        if (b == IAC) rec.write(IAC);
                        else if (b == WILL) st = 2;
                        else if (b == WONT) st = 3;
                        else if (b == DO) st = 4;
                        else if (b == DONT) st = 5;
                        else if (b == SB) { sb.reset(); st = 6; }
                        else if (b == EOR) { processRecord(rec.toByteArray()); rec.reset(); }
                        break;
                    case 2: // WILL
                        telnet(b == OPT_BINARY || b == OPT_EOR ? DO : DONT, b);
                        st = 0;
                        break;
                    case 4: // DO
                        telnet(b == OPT_BINARY || b == OPT_EOR || b == OPT_TTYPE || b == OPT_ENVIRON ? WILL : WONT, b);
                        st = 0;
                        break;
                    case 3:
                    case 5:
                        st = 0;
                        break;
                    case 6:
                        if (b == IAC) st = 7; else sb.write(b);
                        break;
                    case 7:
                        if (b == SE) { handleSb(sb.toByteArray()); st = 0; }
                        else { sb.write(b); st = 6; }
                        break;
                }
            }
        }
    }

    private void handleSb(byte[] s) {
        if (s.length < 2 || s[1] != 1) return; // only SEND
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.write(IAC);
        b.write(SB);
        if (s[0] == OPT_TTYPE) {
            b.write(OPT_TTYPE);
            b.write(0);
            String tt = cfg.wide ? "IBM-3477-FC" : "IBM-3179-2";
            b.write(tt.getBytes(StandardCharsets.US_ASCII), 0, tt.length());
        } else if (s[0] == OPT_ENVIRON) {
            b.write(OPT_ENVIRON);
            b.write(0); // IS
            if (cfg.dev != null && !cfg.dev.isEmpty()) userVar(b, "DEVNAME", cfg.dev.toUpperCase());
            userVar(b, "KBDTYPE", Ebcdic.kbdType(cfg.cp));
            userVar(b, "CODEPAGE", String.valueOf(Integer.parseInt(cfg.cp)));
            userVar(b, "CHARSET", "697");
        } else return;
        b.write(IAC);
        b.write(SE);
        byte[] fin = b.toByteArray();
        sender.execute(() -> sendRaw(fin));
    }

    private static void userVar(ByteArrayOutputStream b, String name, String value) {
        b.write(3); // USERVAR
        byte[] n = name.getBytes(StandardCharsets.US_ASCII);
        b.write(n, 0, n.length);
        b.write(1); // VALUE
        byte[] v = value.getBytes(StandardCharsets.US_ASCII);
        b.write(v, 0, v.length);
    }

    // ------------------------------------------------------------------ 5250 data stream

    private void processRecord(byte[] r) {
        if (r.length < 10) return;
        int hdr = 6 + (r[6] & 0xFF);
        int opcode = r[9] & 0xFF;
        byte[] d = hdr < r.length ? java.util.Arrays.copyOfRange(r, hdr, r.length) : new byte[0];
        synchronized (screen) {
            lastIc = -1;
            switch (opcode) {
                case 0x04: // save screen
                    if (d.length == 0) saveScreen(); else parse(d);
                    break;
                case 0x06: // read immediate
                    if (d.length == 0) readImmediate(); else parse(d);
                    break;
                case 0x08: // read screen
                    if (d.length == 0) readScreen(); else parse(d);
                    break;
                case 0x0A: // cancel invite
                    sendRecord(0x0A, 0, new byte[0]);
                    break;
                case 0x0B: case 0x0C: // message light on / off
                    break;
                default:
                    parse(d);
            }
        }
        postUpdate();
    }

    private static int u(byte[] d, int i) { return i < d.length ? d[i] & 0xFF : 0; }

    private void parse(byte[] d) {
        Screen s = screen;
        int i = 0, n = d.length;
        while (i < n) {
            if (u(d, i) != 0x04) { i++; continue; }
            int cmd = u(d, i + 1);
            i += 2;
            switch (cmd) {
                case 0x40: // clear unit
                    s.clear(24, 80);
                    pendingRead = 0;
                    break;
                case 0x20: // clear unit alternate
                    if (u(d, i) == 0x00) s.clear(27, 132); else s.clear(24, 80);
                    i++;
                    pendingRead = 0;
                    break;
                case 0x50: // clear format table
                    s.fields.clear();
                    break;
                case 0x11: { // write to display
                    int cc1 = u(d, i), cc2 = u(d, i + 1);
                    i += 2;
                    keyboardLocked = true;
                    applyCc1(cc1);
                    i = writeOrders(d, i);
                    if (lastIc >= 0) s.cursor = lastIc;
                    if ((cc2 & 0x08) != 0) keyboardLocked = false;
                    if ((cc2 & 0x04) != 0) bell();
                    break;
                }
                case 0x21: // write error code
                    i = writeError(d, i);
                    break;
                case 0x22: // write error code to window
                    i = writeError(d, i + 2);
                    break;
                case 0x42: case 0x52: case 0x82: case 0x83: // read input / MDT fields
                    i += 2;
                    pendingRead = cmd;
                    keyboardLocked = false;
                    if (lastIc < 0 && s.inputAt(s.cursor) == null) {
                        Field f = s.firstInput();
                        if (f != null) s.cursor = f.start;
                    }
                    break;
                case 0x72: // read immediate
                    readImmediate();
                    break;
                case 0x62: case 0x64: // read screen
                    readScreen();
                    break;
                case 0x02: // save screen
                    saveScreen();
                    break;
                case 0x12: { // restore screen
                    Screen.Snapshot sn = saved.remove(u(d, i));
                    i++;
                    if (sn != null) s.restore(sn);
                    break;
                }
                case 0x23: // roll
                    s.roll(u(d, i), u(d, i + 1), u(d, i + 2));
                    i += 3;
                    break;
                case 0xF3: { // write structured field
                    int len = (u(d, i) << 8) | u(d, i + 1);
                    if (u(d, i + 2) == 0xD9 && u(d, i + 3) == 0x70) sendQueryReply();
                    i += Math.max(len, 2);
                    break;
                }
                default:
                    return; // unknown command: ignore the rest of the record
            }
        }
    }

    private void applyCc1(int cc1) {
        for (Field f : screen.fields) {
            boolean nb = !f.bypass();
            switch (cc1 & 0xE0) {
                case 0x40: if (nb) f.setMdt(false); break;
                case 0x60: f.setMdt(false); break;
                case 0x80: if (nb && f.mdt()) screen.nullField(f); break;
                case 0xA0: if (nb && f.mdt()) screen.nullField(f); if (nb) f.setMdt(false); break;
                case 0xC0: if (nb && f.mdt()) screen.nullField(f); f.setMdt(false); break;
                case 0xE0: if (nb) screen.nullField(f); f.setMdt(false); break;
            }
        }
    }

    private int writeOrders(byte[] d, int i) {
        Screen s = screen;
        int n = d.length, size = s.size();
        int cur = s.cursor;
        while (i < n) {
            int c = u(d, i);
            if (c == 0x04) break;
            i++;
            switch (c) {
                case 0x01: { // start of header
                    int l = u(d, i);
                    s.fields.clear();
                    if (l >= 4 && u(d, i + 4) > 0) s.errorRow = u(d, i + 4) - 1;
                    for (int k = 0; k < 3; k++) s.keyMask[k] = l >= 5 + k ? u(d, i + 5 + k) : 0;
                    i += 1 + l;
                    break;
                }
                case 0x11: // set buffer address
                    cur = s.addr(u(d, i), u(d, i + 1));
                    i += 2;
                    break;
                case 0x13: // insert cursor
                    lastIc = s.addr(u(d, i), u(d, i + 1));
                    i += 2;
                    break;
                case 0x14: // move cursor
                    lastIc = s.addr(u(d, i), u(d, i + 1));
                    s.cursor = lastIc;
                    i += 2;
                    break;
                case 0x02: { // repeat to address
                    int end = s.addr(u(d, i), u(d, i + 1));
                    byte ch = (byte) u(d, i + 2);
                    i += 3;
                    while (cur <= end && cur < size) s.buf[cur++] = ch;
                    break;
                }
                case 0x03: { // erase to address
                    int end = s.addr(u(d, i), u(d, i + 1));
                    int l = u(d, i + 2);
                    i += 2 + Math.max(l, 1);
                    while (cur <= end && cur < size) s.buf[cur++] = 0;
                    break;
                }
                case 0x10: { // transparent data
                    int l = (u(d, i) << 8) | u(d, i + 1);
                    i += 2;
                    for (int k = 0; k < l && i < n; k++, i++) {
                        if (cur < size) s.buf[cur] = d[i];
                        cur = (cur + 1) % size;
                    }
                    break;
                }
                case 0x12: // write extended attribute
                    i += 2;
                    break;
                case 0x15: { // write to display structured field
                    int l = (u(d, i) << 8) | u(d, i + 1);
                    i += Math.max(l, 2);
                    break;
                }
                case 0x1D: { // start field
                    int a = u(d, i++);
                    int ffw1 = 0, ffw2 = 0;
                    boolean input = false;
                    if ((a & 0xE0) != 0x20) {
                        input = true;
                        ffw1 = a;
                        ffw2 = u(d, i++);
                        a = u(d, i++);
                        while ((a & 0xE0) != 0x20 && i < n) { i++; a = u(d, i++); } // skip FCWs
                    }
                    int len = (u(d, i) << 8) | u(d, i + 1);
                    i += 2;
                    if (cur < size) s.buf[cur] = (byte) a;
                    cur = (cur + 1) % size;
                    if (input) s.addField(new Field(cur, len, ffw1, ffw2, a));
                    // the display puts a normal ending attribute right after the field
                    int endPos = cur + len;
                    if (len > 0 && endPos < size) {
                        int e = s.buf[endPos] & 0xFF;
                        if (e < 0x20 || e > 0x3F) s.buf[endPos] = 0x20;
                    }
                    break;
                }
                default:
                    if (cur < size) s.buf[cur] = (byte) c;
                    cur = (cur + 1) % size;
            }
        }
        if (lastIc < 0) {
            Field f = s.inputAt(s.cursor) != null ? null : s.firstInput();
            if (f != null) s.cursor = f.start;
        }
        return i;
    }

    private int writeError(byte[] d, int i) {
        Screen s = screen;
        s.beginError();
        int row = s.errRow();
        int cur = row * s.cols, end = cur + s.cols;
        while (i < d.length && u(d, i) != 0x04) {
            int c = u(d, i++);
            if (c == 0x13 || c == 0x11) {
                if (c == 0x13) s.cursor = s.addr(u(d, i), u(d, i + 1));
                i += 2;
            } else if (cur < end) {
                s.buf[cur++] = (byte) c;
            }
        }
        keyboardLocked = true;
        bell();
        return i;
    }

    private void saveScreen() {
        int id = nextSave;
        nextSave = nextSave % 250 + 1;
        saved.put(id, screen.snap());
        sendRecord(0x04, 0, new byte[]{0x04, 0x12, (byte) id});
    }

    private void readImmediate() {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        int r = screen.cursor / screen.cols + 1, c = screen.cursor % screen.cols + 1;
        b.write(r);
        b.write(c);
        b.write(0);
        writeFields(b, 0x52);
        sendRecord(0x03, 0, b.toByteArray());
    }

    private void readScreen() {
        sendRecord(0x00, 0, screen.buf.clone());
    }

    private void sendQueryReply() {
        byte[] t = new byte[61];
        t[2] = (byte) 0x88;
        t[3] = 0x00; t[4] = 0x3A;
        t[5] = (byte) 0xD9; t[6] = 0x70; t[7] = (byte) 0x80;
        t[8] = 0x06; t[9] = 0x00;
        t[10] = 0x01; t[11] = 0x01; t[12] = 0x00;
        t[29] = 0x01;
        byte[] dev = cfg.wide ? new byte[]{(byte) 0xF3, (byte) 0xF4, (byte) 0xF7, (byte) 0xF7, (byte) 0xF0, (byte) 0xC6, (byte) 0xC3}
                : new byte[]{(byte) 0xF3, (byte) 0xF1, (byte) 0xF7, (byte) 0xF9, (byte) 0xF0, (byte) 0xF0, (byte) 0xF2};
        System.arraycopy(dev, 0, t, 30, 7);
        t[37] = 0x02;
        t[41] = 0x61; t[42] = 0x50;
        t[44] = 0x01; t[45] = 0x00;
        t[49] = (byte) (cfg.wide ? 0x33 : 0x23);
        t[50] = 0x31;
        sendRecord(0x00, 0, t);
    }

    /** Appends the input fields for an AID response. Caller holds the screen lock. */
    private void writeFields(ByteArrayOutputStream b, int readOp) {
        Screen s = screen;
        if (readOp == 0x42 || readOp == 0x83) {
            boolean any = false;
            for (Field f : s.fields) if (!f.bypass() && f.mdt()) any = true;
            if (!any) return;
            for (Field f : s.fields) {
                if (f.bypass()) continue;
                for (int a = f.start; a < f.dataEnd() && a < s.buf.length; a++) {
                    int c = s.buf[a] & 0xFF;
                    b.write(c == 0 ? 0x40 : c);
                }
            }
            return;
        }
        for (Field f : s.fields) {
            if (f.bypass() || !f.mdt()) continue;
            b.write(0x11); // SBA
            b.write(f.start / s.cols + 1);
            b.write(f.start % s.cols + 1);
            int last = Math.min(f.dataEnd(), s.buf.length) - 1;
            while (last >= f.start && s.buf[last] == 0) last--;
            for (int a = f.start; a <= last; a++) {
                int c = s.buf[a] & 0xFF;
                b.write(c == 0 ? 0x40 : c);
            }
        }
    }

    // ------------------------------------------------------------------ keyboard (UI thread)

    public boolean canType() {
        return connected && !keyboardLocked;
    }

    public void sendAid(int aid) {
        byte[] payload;
        synchronized (screen) {
            if (!connected) { bell(); return; }
            if (screen.inError) screen.endError();
            if (pendingRead == 0) { bell(); return; }
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            b.write(screen.cursor / screen.cols + 1);
            b.write(screen.cursor % screen.cols + 1);
            b.write(aid);
            if (aidHasData(aid)) writeFields(b, pendingRead);
            pendingRead = 0;
            keyboardLocked = true;
            payload = b.toByteArray();
        }
        sendRecord(0x03, 0, payload);
        postUpdate();
    }

    private boolean aidHasData(int aid) {
        if (aid == AID_ENTER || aid == AID_ROLLUP || aid == AID_ROLLDOWN) return true;
        int fn = -1;
        if (aid >= 0x31 && aid <= 0x3C) fn = aid - 0x30;
        else if (aid >= 0xB1 && aid <= 0xBC) fn = aid - 0xB0 + 12;
        if (fn < 0) return false;
        int idx = fn - 1;
        return ((screen.keyMask[2 - idx / 8] >> (idx % 8)) & 1) == 0;
    }

    public void attention() {
        if (connected) sendRecord(0x00, 0x40, new byte[0]);
    }

    public void sysReq() {
        if (connected) sendRecord(0x00, 0x04, new byte[0]);
    }

    public void reset() {
        synchronized (screen) {
            screen.endError();
            if (pendingRead != 0) keyboardLocked = false;
        }
        postUpdate();
    }

    private static boolean numericChar(char c) {
        return (c >= '0' && c <= '9') || c == '+' || c == '-' || c == ',' || c == '.' || c == ' ';
    }

    public void type(CharSequence text) {
        boolean enter = false;
        synchronized (screen) {
            for (int k = 0; k < text.length() && !enter; k++) enter = typeChar(text.charAt(k));
        }
        if (enter) sendAid(AID_ENTER);
        postUpdate();
    }

    /** Returns true when an auto-enter field was filled. Caller holds the lock. */
    private boolean typeChar(char ch) {
        Screen s = screen;
        if (s.inError) { s.endError(); if (pendingRead != 0) keyboardLocked = false; }
        if (!canType()) { bell(); return false; }
        Field f = s.inputAt(s.cursor);
        if (f == null || s.cursor >= f.dataEnd()) {
            f = s.nextInput(s.cursor);
            if (f == null) { bell(); return false; }
            s.cursor = f.start;
        }
        if (f.monocase()) ch = Character.toUpperCase(ch);
        if (f.numericOnly() && !numericChar(ch)) { bell(); return false; }
        int e = ebc.toEbcdic(ch);
        if (e < 0x40) e = 0x6F; // '?'
        int end = f.dataEnd();
        if (insertMode) {
            if (s.buf[end - 1] != 0 && s.buf[end - 1] != 0x40) { bell(); return false; }
            System.arraycopy(s.buf, s.cursor, s.buf, s.cursor + 1, end - 1 - s.cursor);
        }
        s.buf[s.cursor] = (byte) e;
        f.setMdt(true);
        s.cursor++;
        if (s.cursor >= end) {
            if (f.autoEnter()) return true;
            Field nf = s.nextInput(s.cursor - 1);
            s.cursor = nf != null ? nf.start : end - 1;
        }
        return false;
    }

    public void backspace() {
        synchronized (screen) {
            Screen s = screen;
            Field f = s.inputAt(s.cursor);
            if (f == null) { if (s.cursor > 0) s.cursor--; }
            else if (s.cursor > f.start && canType()) {
                s.cursor--;
                deleteAt(f, s.cursor);
            } else bell();
        }
        postUpdate();
    }

    public void delete() {
        synchronized (screen) {
            Field f = screen.inputAt(screen.cursor);
            if (f != null && canType()) deleteAt(f, screen.cursor); else bell();
        }
        postUpdate();
    }

    private void deleteAt(Field f, int a) {
        int end = f.dataEnd();
        System.arraycopy(screen.buf, a + 1, screen.buf, a, end - a - 1);
        screen.buf[end - 1] = 0;
        f.setMdt(true);
    }

    public void fieldExit(boolean minus) {
        boolean enter = false;
        synchronized (screen) {
            Screen s = screen;
            Field f = s.inputAt(s.cursor);
            if (f == null) { tabLocked(); }
            else if (!canType()) { bell(); }
            else {
                int end = f.dataEnd();
                for (int a = s.cursor; a < end; a++) s.buf[a] = 0;
                int adj = f.adjust();
                if (adj == 5 || adj == 6 || f.signed()) {
                    ByteArrayOutputStream keep = new ByteArrayOutputStream();
                    for (int a = f.start; a < end; a++) if (s.buf[a] != 0) keep.write(s.buf[a]);
                    byte[] v = keep.toByteArray();
                    int from = 0, to = v.length;
                    while (from < to && v[from] == 0x40) from++;
                    while (to > from && v[to - 1] == 0x40) to--;
                    int vl = to - from;
                    byte fill = (byte) (adj == 5 ? 0xF0 : 0x40);
                    int pad = (end - f.start) - vl;
                    for (int k = 0; k < end - f.start; k++)
                        s.buf[f.start + k] = k < pad ? fill : v[from + k - pad];
                }
                if (f.signed()) s.buf[f.end() - 1] = (byte) (minus ? 0x60 : 0x00);
                f.setMdt(true);
                if (f.autoEnter()) enter = true;
                else {
                    Field nf = s.nextInput(f.start);
                    if (nf != null) s.cursor = nf.start;
                }
            }
        }
        if (enter) sendAid(AID_ENTER);
        postUpdate();
    }

    private void tabLocked() {
        Field nf = screen.nextInput(screen.cursor);
        if (nf != null) screen.cursor = nf.start;
    }

    public void tab() {
        synchronized (screen) { tabLocked(); }
        postUpdate();
    }

    public void backTab() {
        synchronized (screen) {
            Screen s = screen;
            Field f = s.inputAt(s.cursor);
            if (f != null && s.cursor > f.start) s.cursor = f.start;
            else {
                Field p = s.prevInput(s.cursor);
                if (p != null) s.cursor = p.start;
            }
        }
        postUpdate();
    }

    public void home() {
        synchronized (screen) {
            Field f = screen.firstInput();
            screen.cursor = f != null ? f.start : 0;
        }
        postUpdate();
    }

    public void eraseInput() {
        synchronized (screen) {
            if (!canType()) { bell(); return; }
            for (Field f : screen.fields) if (!f.bypass()) { screen.nullField(f); f.setMdt(true); }
            Field f = screen.firstInput();
            if (f != null) screen.cursor = f.start;
        }
        postUpdate();
    }

    public void moveCursor(int dRow, int dCol) {
        synchronized (screen) {
            Screen s = screen;
            int r = s.cursor / s.cols + dRow, c = s.cursor % s.cols + dCol;
            r = (r + s.rows) % s.rows;
            c = (c + s.cols) % s.cols;
            s.cursor = r * s.cols + c;
        }
        postUpdate();
    }

    public void setCursor(int row, int col) {
        synchronized (screen) {
            Screen s = screen;
            if (row < 0 || col < 0 || row >= s.rows || col >= s.cols) return;
            s.cursor = row * s.cols + col;
        }
        postUpdate();
    }

    public void toggleInsert() {
        synchronized (screen) { insertMode = !insertMode; }
        postUpdate();
    }

    /** Puts a scanned code into the field under (or after) the cursor. action: 0 nothing, 1 next field, 2 Enter. */
    public void scanned(String code, int action) {
        boolean enter = false;
        synchronized (screen) {
            Screen s = screen;
            if (s.inError) { s.endError(); if (pendingRead != 0) keyboardLocked = false; }
            if (!canType()) { bell(); postUpdate(); return; }
            Field f = s.inputAt(s.cursor);
            if (f == null) f = s.nextInput(s.cursor);
            if (f == null) { bell(); postUpdate(); return; }
            s.nullField(f);
            int a = f.start, end = f.dataEnd();
            for (int k = 0; k < code.length() && a < end; k++) {
                char ch = code.charAt(k);
                if (f.monocase()) ch = Character.toUpperCase(ch);
                int e = ebc.toEbcdic(ch);
                s.buf[a++] = (byte) (e < 0x40 ? 0x6F : e);
            }
            f.setMdt(true);
            s.cursor = Math.min(a, end - 1);
            if (action == 2 || f.autoEnter()) enter = true;
            else if (action == 1) {
                Field nf = s.nextInput(f.start);
                if (nf != null) s.cursor = nf.start;
            }
        }
        if (enter) sendAid(AID_ENTER);
        postUpdate();
    }

    private static final X509TrustManager TRUST_ALL = new X509TrustManager() {
        public void checkClientTrusted(X509Certificate[] c, String a) { }
        public void checkServerTrusted(X509Certificate[] c, String a) { }
        public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
    };
}
