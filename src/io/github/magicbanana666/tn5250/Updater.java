package io.github.magicbanana666.tn5250;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.app.ProgressDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Checks the latest GitHub release and installs its APK via PackageInstaller. */
final class Updater {
    static final String REPO = "magicbanana666/tn5250-scan";
    private static final String API = "https://api.github.com/repos/" + REPO + "/releases/latest";

    private final Activity act;
    private final Handler ui = new Handler(Looper.getMainLooper());

    Updater(Activity act) { this.act = act; }

    static String currentVersion(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName;
        } catch (Exception e) { return "?"; }
    }

    void check() {
        ProgressDialog pd = ProgressDialog.show(act, null, "Zoeken naar update...", true, false);
        new Thread(() -> {
            try {
                JSONObject rel = new JSONObject(new String(get(API), "UTF-8"));
                String tag = rel.optString("tag_name", "");
                String apkUrl = null;
                JSONArray assets = rel.optJSONArray("assets");
                if (assets != null) for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if (a.optString("name").toLowerCase().endsWith(".apk")) { apkUrl = a.optString("browser_download_url"); break; }
                }
                String cur = currentVersion(act);
                final String fUrl = apkUrl;
                ui.post(() -> {
                    pd.dismiss();
                    if (fUrl == null) { msg("Geen APK gevonden in de laatste release (" + tag + ")."); return; }
                    if (compare(tag, cur) <= 0) { msg("Je hebt de laatste versie (" + cur + ")."); return; }
                    new AlertDialog.Builder(act)
                            .setTitle("Update beschikbaar")
                            .setMessage("Nieuwe versie " + strip(tag) + " (nu " + cur + ").\nNu downloaden en installeren?")
                            .setPositiveButton("Installeren", (d, w) -> download(fUrl))
                            .setNegativeButton("Later", null)
                            .show();
                });
            } catch (Exception e) {
                ui.post(() -> { pd.dismiss(); msg("Update zoeken mislukt: " + e.getMessage()); });
            }
        }).start();
    }

    private void download(String url) {
        if (!act.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(act)
                    .setMessage("Sta eerst toe dat 5250 Scan apps mag installeren, en druk daarna opnieuw op 'Zoek update'.")
                    .setPositiveButton("Instellingen", (d, w) -> act.startActivity(
                            new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.getPackageName()))))
                    .setNegativeButton("Annuleer", null)
                    .show();
            return;
        }
        ProgressDialog pd = ProgressDialog.show(act, null, "Downloaden...", true, false);
        new Thread(() -> {
            try {
                byte[] apk = get(url);
                PackageInstaller pi = act.getPackageManager().getPackageInstaller();
                PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                p.setAppPackageName(act.getPackageName());
                int id = pi.createSession(p);
                try (PackageInstaller.Session s = pi.openSession(id)) {
                    try (OutputStream o = s.openWrite("app.apk", 0, apk.length)) {
                        o.write(apk);
                        s.fsync(o);
                    }
                    Intent cb = new Intent(act, InstallReceiver.class);
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT | (android.os.Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                    s.commit(PendingIntent.getBroadcast(act, id, cb, flags).getIntentSender());
                }
                ui.post(pd::dismiss);
            } catch (Exception e) {
                ui.post(() -> { pd.dismiss(); msg("Download/installatie mislukt: " + e.getMessage()); });
            }
        }).start();
    }

    private void msg(String m) {
        new AlertDialog.Builder(act).setMessage(m).setPositiveButton("OK", null).show();
    }

    private static byte[] get(String url) throws Exception {
        for (int hop = 0; hop < 5; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "5250Scan-updater");
            c.setRequestProperty("Accept", url.startsWith("https://api.github.com") ? "application/vnd.github+json" : "application/octet-stream");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) { url = c.getHeaderField("Location"); c.disconnect(); continue; }
            if (code != 200) throw new Exception("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
                return b.toByteArray();
            } finally { c.disconnect(); }
        }
        throw new Exception("te veel redirects");
    }

    private static String strip(String v) { return v.startsWith("v") || v.startsWith("V") ? v.substring(1) : v; }

    /** Compares dotted version strings like "v1.2" and "1.1.3". */
    static int compare(String a, String b) {
        String[] x = strip(a).split("\\."), y = strip(b).split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? num(x[i]) : 0, q = i < y.length ? num(y[i]) : 0;
            if (p != q) return Integer.compare(p, q);
        }
        return 0;
    }

    private static int num(String s) {
        String d = s.replaceAll("[^0-9].*$", "");
        try { return d.isEmpty() ? 0 : Integer.parseInt(d); } catch (NumberFormatException e) { return 0; }
    }

    /** Receives PackageInstaller status; asks the user to confirm the install when needed. */
    public static final class InstallReceiver extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int st = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) { confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); c.startActivity(confirm); }
            } else if (st != PackageInstaller.STATUS_SUCCESS) {
                Toast.makeText(c, "Installatie mislukt: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), Toast.LENGTH_LONG).show();
            }
        }
    }
}
