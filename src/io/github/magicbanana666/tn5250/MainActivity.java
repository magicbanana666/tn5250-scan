package io.github.magicbanana666.tn5250;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

public final class MainActivity extends Activity implements Session.Listener {
    private static final int REQ_SCAN = 1;
    private static final String[] CP_IDS = {"500", "037", "297"};
    private static final String[] CP_NAMES = {"500 - Belgie / internationaal", "037 - US / Engels", "297 - Frans"};
    private static final String[] SCAN_ACTIONS = {"Niets (blijven staan)", "Naar volgend veld", "Enter versturen"};

    private final Session session = Session.get();
    private SharedPreferences prefs;
    private TerminalView term;
    private TextView status, info;
    private Button connectBtn;
    private View fkeys;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("cfg", MODE_PRIVATE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(0xFF202020);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF202020);

        // top bar
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(6), dp(2), dp(2), dp(2));
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(12);
        status.setMaxLines(2);
        top.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button scan = smallButton("SCAN", v -> startActivityForResult(new Intent(this, ScanActivity.class), REQ_SCAN));
        scan.setBackgroundColor(0xFF1E6FD9);
        scan.setTextColor(Color.WHITE);
        top.addView(scan);
        connectBtn = smallButton("Verbind", v -> {
            if (session.connected || session.connecting) session.userDisconnect(); else connect();
        });
        top.addView(connectBtn);
        top.addView(smallButton("⚙", v -> showSettings()));
        root.addView(top);

        term = new TerminalView(this);
        root.addView(term, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        info = new TextView(this);
        info.setTextColor(0xFFB0B0B0);
        info.setTextSize(11);
        info.setPadding(dp(6), 0, dp(6), 0);
        root.addView(info);

        // function key grid (hidden by default)
        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(6);
        for (int n = 1; n <= 24; n++) {
            final int fn = n;
            grid.addView(gridButton("F" + n, v -> session.sendAid(Session.aidF(fn))));
        }
        grid.addView(gridButton("Help", v -> session.sendAid(Session.AID_HELP)));
        grid.addView(gridButton("Clear", v -> session.sendAid(Session.AID_CLEAR)));
        grid.addView(gridButton("Print", v -> session.sendAid(Session.AID_PRINT)));
        grid.addView(gridButton("Attn", v -> session.attention()));
        grid.addView(gridButton("SysRq", v -> session.sysReq()));
        grid.addView(gridButton("Ins", v -> session.toggleInsert()));
        grid.addView(gridButton("Veld-", v -> session.fieldExit(true)));
        grid.addView(gridButton("Home", v -> session.home()));
        grid.addView(gridButton("Wis inv.", v -> session.eraseInput()));
        grid.addView(gridButton("←", v -> session.moveCursor(0, -1)));
        grid.addView(gridButton("→", v -> session.moveCursor(0, 1)));
        grid.addView(gridButton("RecBS", v -> session.sendAid(Session.AID_RECBS)));
        fkeys = grid;
        fkeys.setVisibility(View.GONE);
        root.addView(grid);

        // main key bar
        HorizontalScrollView hs = new HorizontalScrollView(this);
        LinearLayout keys = new LinearLayout(this);
        Button enter = keyButton("Enter", v -> session.sendAid(Session.AID_ENTER));
        enter.setBackgroundColor(0xFF2E7D32);
        keys.addView(enter);
        keys.addView(keyButton("Veld⇥", v -> session.fieldExit(false)));
        keys.addView(keyButton("F2", v -> session.sendAid(Session.aidF(2))));
        keys.addView(keyButton("F3", v -> session.sendAid(Session.aidF(3))));
        keys.addView(keyButton("Tab", v -> session.tab()));
        keys.addView(keyButton("⇤", v -> session.backTab()));
        keys.addView(keyButton("F12", v -> session.sendAid(Session.aidF(12))));
        keys.addView(keyButton("F4", v -> session.sendAid(Session.aidF(4))));
        keys.addView(keyButton("F5", v -> session.sendAid(Session.aidF(5))));
        keys.addView(keyButton("PgUp", v -> session.sendAid(Session.AID_ROLLDOWN)));
        keys.addView(keyButton("PgDn", v -> session.sendAid(Session.AID_ROLLUP)));
        Button reset = keyButton("Reset", v -> session.reset());
        reset.setBackgroundColor(0xFF8A5A00);
        keys.addView(reset);
        keys.addView(keyButton("Del", v -> session.delete()));
        keys.addView(keyButton("F1-24", v -> fkeys.setVisibility(fkeys.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE)));
        keys.addView(keyButton("⌨", v -> term.toggleKeyboard()));
        hs.addView(keys);
        root.addView(hs);

        setContentView(root);
        applyPrefs();
        if (prefs.getString("host", "").isEmpty()) {
            session.status = "Stel eerst het AS/400-adres in (⚙)";
            showSettings();
        } else if (!session.connected && !session.connecting) connect();
    }

    @Override protected void onResume() {
        super.onResume();
        session.setListener(this);
        onStatus();
        onUpdate();
        term.requestFocus();
    }

    @Override protected void onPause() {
        super.onPause();
        session.setListener(null);
    }

    @Override public void onBackPressed() {
        new AlertDialog.Builder(this)
                .setMessage("Sessie met de AS/400 sluiten?")
                .setPositiveButton("Sluiten", (d, w) -> { session.userDisconnect(); finish(); })
                .setNegativeButton("Annuleer", null)
                .show();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_SCAN && res == RESULT_OK && data != null) {
            String code = data.getStringExtra("code");
            if (code != null) session.scanned(code, prefs.getInt("scanAction", 0));
        }
    }

    private void connect() {
        Session.Config c = new Session.Config();
        c.host = prefs.getString("host", "");
        c.port = prefs.getInt("port", 23);
        c.ssl = prefs.getBoolean("ssl", false);
        c.wide = prefs.getBoolean("wide", false);
        c.dev = prefs.getString("dev", "");
        c.cp = prefs.getString("cp", "500");
        session.connect(c);
    }

    private void applyPrefs() {
        term.enterKeySendsEnter = prefs.getBoolean("hwEnter", true);
    }

    // ---------------------------------------------------------------- Session.Listener

    @Override public void onUpdate() {
        term.invalidate();
        Screen s = session.screen;
        String state;
        synchronized (s) {
            if (!session.connected) state = "";
            else if (s.inError) state = "FOUT - druk Reset";
            else if (session.keyboardLocked) state = "X SYSTEM";
            else state = "Klaar";
            state += String.format("   %02d/%03d", s.cursor / s.cols + 1, s.cursor % s.cols + 1);
            if (session.insertMode) state += "  INS";
        }
        info.setText(state);
    }

    @Override public void onStatus() {
        status.setText(session.status);
        connectBtn.setText(session.connected || session.connecting ? "Verbreek" : "Verbind");
    }

    @Override public void onBell() {
        Vibrator v = getSystemService(Vibrator.class);
        if (v != null) v.vibrate(VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE));
    }

    // ---------------------------------------------------------------- settings

    private void showSettings() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(20), dp(8), dp(20), 0);
        EditText host = field(l, "AS/400 adres", prefs.getString("host", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        EditText port = field(l, "Poort (23 = gewoon, 992 = SSL)", String.valueOf(prefs.getInt("port", 23)), InputType.TYPE_CLASS_NUMBER);
        CheckBox ssl = check(l, "SSL/TLS", prefs.getBoolean("ssl", false));
        CheckBox wide = check(l, "Breed scherm 27x132", prefs.getBoolean("wide", false));
        EditText dev = field(l, "Device name (leeg = automatisch)", prefs.getString("dev", ""), InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        Spinner cp = spinner(l, "Codepagina", CP_NAMES, java.util.Arrays.asList(CP_IDS).indexOf(prefs.getString("cp", "500")));
        Spinner act = spinner(l, "Na een camerascan", SCAN_ACTIONS, prefs.getInt("scanAction", 0));
        CheckBox hwEnter = check(l, "Enter van scanner/toetsenbord = Enter (anders Veld⇥)", prefs.getBoolean("hwEnter", true));
        TextView ver = new TextView(this);
        ver.setText("Versie " + Updater.currentVersion(this));
        ver.setPadding(0, dp(12), 0, 0);
        l.addView(ver);
        Button upd = new Button(this);
        upd.setText("Zoek update (GitHub)");
        upd.setAllCaps(false);
        l.addView(upd);
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Instellingen")
                .setView(sv)
                .setPositiveButton("Opslaan + verbinden", (d, w) -> {
                    int p;
                    try { p = Integer.parseInt(port.getText().toString().trim()); } catch (NumberFormatException e) { p = 23; }
                    prefs.edit()
                            .putString("host", host.getText().toString().trim())
                            .putInt("port", p)
                            .putBoolean("ssl", ssl.isChecked())
                            .putBoolean("wide", wide.isChecked())
                            .putString("dev", dev.getText().toString().trim())
                            .putString("cp", CP_IDS[Math.max(0, cp.getSelectedItemPosition())])
                            .putInt("scanAction", act.getSelectedItemPosition())
                            .putBoolean("hwEnter", hwEnter.isChecked())
                            .apply();
                    applyPrefs();
                    connect();
                })
                .setNeutralButton("Opslaan", (d, w) -> {
                    prefs.edit()
                            .putInt("scanAction", act.getSelectedItemPosition())
                            .putBoolean("hwEnter", hwEnter.isChecked())
                            .apply();
                    applyPrefs();
                })
                .setNegativeButton("Annuleer", null)
                .show();
        upd.setOnClickListener(v -> { dlg.dismiss(); new Updater(this).check(); });
    }

    private EditText field(LinearLayout l, String label, String value, int type) {
        TextView t = new TextView(this);
        t.setText(label);
        l.addView(t);
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(type);
        e.setSingleLine(true);
        l.addView(e);
        return e;
    }

    private CheckBox check(LinearLayout l, String label, boolean on) {
        CheckBox c = new CheckBox(this);
        c.setText(label);
        c.setChecked(on);
        l.addView(c);
        return c;
    }

    private Spinner spinner(LinearLayout l, String label, String[] items, int sel) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setPadding(0, dp(8), 0, 0);
        l.addView(t);
        Spinner s = new Spinner(this);
        s.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, items));
        s.setSelection(Math.max(0, sel));
        l.addView(s);
        return s;
    }

    // ---------------------------------------------------------------- widgets

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private Button smallButton(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setMinWidth(0);
        b.setMinimumWidth(dp(48));
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        lp.setMargins(dp(3), 0, 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    private Button keyButton(String label, View.OnClickListener l) {
        Button b = smallButton(label, v -> { l.onClick(v); term.requestFocus(); });
        b.setFocusable(false);
        b.setBackgroundColor(0xFF424242);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        lp.setMargins(dp(2), dp(3), dp(2), dp(3));
        b.setLayoutParams(lp);
        return b;
    }

    private Button gridButton(String label, View.OnClickListener l) {
        Button b = keyButton(label, l);
        GridLayout.LayoutParams lp = new GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f));
        lp.width = 0;
        lp.height = dp(42);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2));
        b.setLayoutParams(lp);
        b.setTextSize(13);
        return b;
    }
}
