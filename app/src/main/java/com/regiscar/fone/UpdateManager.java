package com.regiscar.fone;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

public class UpdateManager {
    public static final String REPO = "regisba-ops/regiscar-fone";

    public static class ReleaseInfo {
        public String tagName;
        public String name;
        public String notes;
        public String apkName;
        public String apkUrl;
        public long apkSize;
        public int compareToInstalled;
    }

    private final Context ctx;
    private String lastError = "";

    public UpdateManager(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public String getLastError() { return lastError; }

    public String getInstalledVersion() {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "1.0.0";
        } catch (Exception e) {
            return "1.0.0";
        }
    }

    public List<ReleaseInfo> fetchReleases() {
        lastError = "";
        List<ReleaseInfo> list = new ArrayList<ReleaseInfo>();
        HttpURLConnection conn = null;
        try {
            URL url = new URL("https://api.github.com/repos/" + REPO + "/releases?per_page=10");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(12000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "RegisCarFone");
            if (conn.getResponseCode() != 200) {
                lastError = "GitHub HTTP " + conn.getResponseCode();
                return list;
            }
            BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
            br.close();

            String installed = getInstalledVersion();
            JSONArray arr = new JSONArray(sb.toString());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || o.optBoolean("draft", false)) continue;
                JSONArray assets = o.optJSONArray("assets");
                if (assets == null) continue;
                for (int a = 0; a < assets.length(); a++) {
                    JSONObject as = assets.optJSONObject(a);
                    if (as == null) continue;
                    String an = as.optString("name", "");
                    if (an.toLowerCase().endsWith(".apk")) {
                        ReleaseInfo r = new ReleaseInfo();
                        r.tagName = o.optString("tag_name", "");
                        r.name = o.optString("name", r.tagName);
                        r.notes = o.optString("body", "");
                        r.apkName = an;
                        r.apkUrl = as.optString("browser_download_url", "");
                        r.apkSize = as.optLong("size", 0);
                        r.compareToInstalled = compareSemver(r.tagName, installed);
                        list.add(r);
                        break;
                    }
                }
            }
        } catch (Exception e) {
            lastError = "Sem internet ou erro ao consultar GitHub.";
        } finally {
            if (conn != null) conn.disconnect();
        }
        return list;
    }

    public File downloadApk(ReleaseInfo rel) {
        lastError = "";
        HttpURLConnection conn = null;
        try {
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!dir.exists()) dir.mkdirs();
            File out = new File(dir, rel.apkName);
            URL url = new URL(rel.apkUrl);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "RegisCarFone");
            if (conn.getResponseCode() != 200) {
                lastError = "Download HTTP " + conn.getResponseCode();
                return null;
            }
            InputStream is = conn.getInputStream();
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) != -1) fos.write(buf, 0, n);
            fos.flush();
            fos.close();
            is.close();
            return out;
        } catch (Exception e) {
            lastError = "Erro ao baixar APK.";
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public boolean launchInstaller(Context activityCtx, File apk) {
        try {
            if (Build.VERSION.SDK_INT >= 26 && !activityCtx.getPackageManager().canRequestPackageInstalls()) {
                Intent perm = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activityCtx.getPackageName()));
                perm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activityCtx.startActivity(perm);
                return false;
            }
            Intent i = new Intent(Intent.ACTION_VIEW);
            Uri uri = (Build.VERSION.SDK_INT >= 24) ? ApkContentProvider.getUriForApkFile(apk) : Uri.fromFile(apk);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activityCtx.startActivity(i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static int compareSemver(String a, String b) {
        int[] pa = parseVer(a), pb = parseVer(b);
        for (int i = 0; i < 3; i++) {
            if (pa[i] != pb[i]) return pa[i] - pb[i];
        }
        return 0;
    }

    private static int[] parseVer(String s) {
        int[] r = new int[]{0, 0, 0};
        if (s == null) return r;
        String[] parts = s.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            try { r[i] = Integer.parseInt(parts[i]); } catch (Exception ignored) {}
        }
        return r;
    }
}
