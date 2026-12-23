package dev.sage.rtxmirror;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * Zero-server OTA updater backed by GitHub Releases (VeNn-Tesh/RTX-BuckBeak).
 * Checks once every 12 h automatically on launch, or anytime from Settings.
 * Downloads the release APK into cache/updates/ and hands it to Android's native installer
 * via FileProvider so updates install over existing data without losing rides or settings.
 */
final class OtaUpdater {
    private OtaUpdater() {}

    private static final String LATEST_URL = "https://api.github.com/repos/VeNn-Tesh/RTX-BuckBeak/releases/latest";
    private static final long CHECK_INTERVAL_MS = 12L * 3600_000L;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build();
    private static volatile boolean checking;

    static String currentVersion(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return pi.versionName == null ? "0" : pi.versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    static void checkAsync(Activity a, boolean manual) {
        if (checking || a == null || a.isFinishing()) return;
        SharedPreferences sp = a.getSharedPreferences("p", Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        if (!manual && now - sp.getLong("ota_last_check", 0) < CHECK_INTERVAL_MS) return;
        checking = true;
        sp.edit().putLong("ota_last_check", now).apply();
        if (manual) Toast.makeText(a, "Checking GitHub for updates...", Toast.LENGTH_SHORT).show();

        new Thread(() -> {
            try {
                Request req = new Request.Builder()
                        .url(LATEST_URL)
                        .header("Accept", "application/vnd.github+json")
                        .header("User-Agent", "RTX-BuckBeak/" + currentVersion(a))
                        .build();
                try (Response res = client.newCall(req).execute()) {
                    if (!res.isSuccessful() || res.body() == null) {
                        if (manual) postToast(a, "Update check failed (HTTP " + res.code() + ")");
                        return;
                    }
                    JSONObject obj = new JSONObject(res.body().string());
                    String tag = obj.optString("tag_name", "").trim();
                    String notes = obj.optString("body", "").trim();
                    JSONArray assets = obj.optJSONArray("assets");
                    String apkUrl = null;
                    String apkName = "RTX-BuckBeak.apk";
                    long apkSize = 0;
                    if (assets != null) {
                        for (int i = 0; i < assets.length(); i++) {
                            JSONObject as = assets.getJSONObject(i);
                            String nm = as.optString("name", "");
                            if (nm.toLowerCase(Locale.US).endsWith(".apk")) {
                                apkUrl = as.optString("browser_download_url", "");
                                apkName = nm;
                                apkSize = as.optLong("size", 0);
                                break;
                            }
                        }
                    }
                    String cur = currentVersion(a);
                    if (tag.isEmpty() || apkUrl == null || apkUrl.isEmpty()) {
                        if (manual) postToast(a, "No APK found in latest release.");
                        return;
                    }
                    boolean newer = isNewer(tag, cur);
                    if (!newer) {
                        if (manual) postToast(a, "You're up to date (v" + cur + ").");
                        return;
                    }
                    final String fUrl = apkUrl, fName = apkName;
                    final long fSize = apkSize;
                    final String fNotes = notes;
                    main.post(() -> {
                        if (!a.isFinishing() && !a.isDestroyed()) {
                            showPrompt(a, cur, tag, fNotes, fUrl, fName, fSize);
                        }
                    });
                }
            } catch (Exception e) {
                L.i("OTA check error: " + e.getMessage());
                if (manual) postToast(a, "Couldn't check for updates: " + e.getMessage());
            } finally {
                checking = false;
            }
        }).start();
    }

    /**
     * Compares release tags like "v1.0-beta" < "v1.0-beta2" < "v1.0" < "v1.0.1" < "v1.1".
     */
    static boolean isNewer(String remoteRaw, String localRaw) {
        int[] r = parseVer(remoteRaw);
        int[] l = parseVer(localRaw);
        for (int i = 0; i < r.length; i++) {
            if (r[i] != l[i]) return r[i] > l[i];
        }
        return false;
    }

    // Returns {major, minor, patch, stage(0=alpha,1=beta,2=rc,3=final), stageNum}
    private static int[] parseVer(String s) {
        if (s == null) return new int[]{0, 0, 0, 3, 0};
        String clean = s.trim().toLowerCase(Locale.US);
        if (clean.startsWith("v")) clean = clean.substring(1);
        int stage = 3, stageNum = 0;
        Matcher sm = Pattern.compile("-(alpha|beta|rc)(\\d*)").matcher(clean);
        if (sm.find()) {
            String k = sm.group(1);
            stage = "alpha".equals(k) ? 0 : ("beta".equals(k) ? 1 : 2);
            String n = sm.group(2);
            stageNum = (n == null || n.isEmpty()) ? 1 : parseIntSafe(n);
            clean = clean.substring(0, sm.start());
        }
        String[] parts = clean.split("\\.");
        int maj = parts.length > 0 ? parseIntSafe(parts[0]) : 0;
        int min = parts.length > 1 ? parseIntSafe(parts[1]) : 0;
        int pat = parts.length > 2 ? parseIntSafe(parts[2]) : 0;
        return new int[]{maj, min, pat, stage, stageNum};
    }

    private static int parseIntSafe(String s) {
        try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; }
    }

    private static void showPrompt(Activity a, String cur, String tag, String notes,
                                   String url, String name, long sizeBytes) {
        String sizeStr = sizeBytes > 0 ? String.format(Locale.US, " (%.1f MB)", sizeBytes / (1024.0 * 1024.0)) : "";
        StringBuilder msg = new StringBuilder();
        msg.append("Installed: v").append(cur).append("\nNew version: ").append(tag).append(sizeStr);
        if (!notes.isEmpty()) msg.append("\n\n").append(notes);
        msg.append("\n\nYour rides, refuels, and settings stay intact.");

        new AlertDialog.Builder(a)
                .setTitle("Update available")
                .setMessage(msg.toString())
                .setPositiveButton("Download & Install", (d, w) -> downloadAndInstall(a, tag, url, name, sizeBytes))
                .setNegativeButton("Later", null)
                .show();
    }

    private static void downloadAndInstall(Activity a, String tag, String url, String name, long expectedSize) {
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(a)
                    .setTitle("Allow app installs")
                    .setMessage("Android needs permission once so RTX BuckBeak can install updates from GitHub. Turn on \"Allow from this source\", then tap Check for updates again.")
                    .setPositiveButton("Open setting", (d, w) -> {
                        try {
                            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + a.getPackageName()));
                            a.startActivity(i);
                        } catch (Exception e) {
                            postToast(a, "Open App info → Install unknown apps");
                        }
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }

        float dp = a.getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * dp);
        box.setPadding(pad, Math.round(14 * dp), pad, Math.round(8 * dp));
        TextView statusTv = new TextView(a);
        statusTv.setText("Starting download...");
        statusTv.setTextSize(14);
        box.addView(statusTv);
        ProgressBar pb = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        pb.setProgress(0);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(-1, -2);
        pblp.topMargin = Math.round(12 * dp);
        box.addView(pb, pblp);

        final boolean[] cancelled = {false};
        AlertDialog dlg = new AlertDialog.Builder(a)
                .setTitle("Downloading " + tag)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton("Cancel", (d, w) -> cancelled[0] = true)
                .create();
        dlg.show();

        new Thread(() -> {
            File dir = new File(a.getCacheDir(), "updates");
            if (!dir.exists()) //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            // Clear older downloaded APKs
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                f.delete();
            File out = new File(dir, name.replaceAll("[^a-zA-Z0-9._-]", "_"));
            try {
                Request req = new Request.Builder()
                        .url(url)
                        .header("User-Agent", "RTX-BuckBeak/" + currentVersion(a))
                        .build();
                try (Response res = client.newCall(req).execute()) {
                    if (!res.isSuccessful() || res.body() == null) {
                        throw new Exception("HTTP " + res.code());
                    }
                    long total = res.body().contentLength() > 0 ? res.body().contentLength() : expectedSize;
                    long got = 0;
                    int lastPct = -1;
                    byte[] buf = new byte[16 * 1024];
                    try (InputStream in = res.body().byteStream(); FileOutputStream fos = new FileOutputStream(out)) {
                        int n;
                        while ((n = in.read(buf)) != -1) {
                            if (cancelled[0]) {
                                fos.close();
                                //noinspection ResultOfMethodCallIgnored
                                out.delete();
                                main.post(dlg::dismiss);
                                return;
                            }
                            fos.write(buf, 0, n);
                            got += n;
                            int pct = total > 0 ? (int) Math.min(100, (got * 100L) / total) : 0;
                            if (pct != lastPct) {
                                lastPct = pct;
                                final int fp = pct;
                                final long fg = got, ft = total;
                                main.post(() -> {
                                    pb.setProgress(fp);
                                    if (ft > 0) statusTv.setText(String.format(Locale.US, "%d%%  ·  %.1f / %.1f MB",
                                            fp, fg / (1024.0 * 1024.0), ft / (1024.0 * 1024.0)));
                                    else statusTv.setText(String.format(Locale.US, "%.1f MB downloaded", fg / (1024.0 * 1024.0)));
                                });
                            }
                        }
                    }
                }
                main.post(() -> {
                    dlg.dismiss();
                    launchInstaller(a, out);
                });
            } catch (Exception e) {
                L.i("OTA download error: " + e.getMessage());
                //noinspection ResultOfMethodCallIgnored
                out.delete();
                main.post(() -> {
                    dlg.dismiss();
                    postToast(a, "Download failed: " + e.getMessage());
                });
            }
        }).start();
    }

    private static void launchInstaller(Activity a, File apkFile) {
        try {
            Uri uri = FileProvider.getUriForFile(a, a.getPackageName() + ".fileprovider", apkFile);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            a.startActivity(i);
        } catch (Exception e) {
            L.i("OTA install error: " + e.getMessage());
            postToast(a, "Couldn't open installer: " + e.getMessage());
        }
    }

    private static void postToast(Activity a, String msg) {
        main.post(() -> Toast.makeText(a, msg, Toast.LENGTH_LONG).show());
    }
}
