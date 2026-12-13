package com.yaman.quranslides;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.view.View;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String CURRENT_VERSION = "1.1.1";
    private static final String RELEASES_API =
            "https://api.github.com/repos/qzayed58-crypto/quran-slides-book/releases/latest";
    private static final String DOWNLOAD_BASE =
            "https://github.com/qzayed58-crypto/quran-slides-book/releases/download/";
    private static final String EXPECTED_APK = "aya-android.apk";
    private static final String PREFS = "update_state";
    private static final String PREF_DOWNLOAD_ID = "download_id";
    private static final String PREF_PENDING_INSTALL = "pending_install";
    private static final String PREF_PERMISSION_REQUESTED = "install_permission_requested";
    private static final int UNKNOWN_SOURCES_REQUEST = 4101;
    private static final String PROVIDER_AUTHORITY = "com.yaman.quranslides.updateprovider";

    private WebView webView;
    private DownloadManager downloadManager;
    private BroadcastReceiver downloadReceiver;
    private boolean receiverRegistered;
    private boolean installActivityLaunched;
    private final ExecutorService updateExecutor = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        downloadManager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);

        webView = new WebView(this);
        webView.setBackgroundColor(0xFFFAFAF9);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setLoadsImagesAutomatically(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        WebViewAssetLoader assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public android.webkit.WebResourceResponse shouldInterceptRequest(
                    WebView view, WebResourceRequest request) {
                return assetLoader.shouldInterceptRequest(request.getUrl());
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
        setContentView(webView);
        webView.loadUrl("https://appassets.androidplatform.net/assets/index.html");

        downloadReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) {
                    long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L);
                    if (id == getSavedDownloadId()) {
                        handleDownloadResult(id);
                    }
                }
            }
        };
        checkForUpdate();
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(downloadReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(downloadReceiver, filter);
        }
        receiverRegistered = true;
        checkDownloadState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (getPreferences(Context.MODE_PRIVATE).getBoolean(PREF_PENDING_INSTALL, false)) {
            if (canInstallPackages() && !installActivityLaunched) {
                installDownloadedApk();
            }
        }
        checkDownloadState();
    }

    @Override
    protected void onStop() {
        if (receiverRegistered) {
            unregisterReceiver(downloadReceiver);
            receiverRegistered = false;
        }
        super.onStop();
    }

    private void checkForUpdate() {
        updateExecutor.execute(() -> {
            ReleaseInfo release = fetchLatestRelease();
            if (release == null || !isNewerVersion(release.version, CURRENT_VERSION)) {
                return;
            }
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) showUpdateDialog(release);
            });
        });
    }

    private ReleaseInfo fetchLatestRelease() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(RELEASES_API).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(7000);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            connection.setRequestProperty("User-Agent", "QuranSlidesAndroid/1.1.1");
            if (connection.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            try (InputStream stream = connection.getInputStream();
                 BufferedReader reader = new BufferedReader(new InputStreamReader(stream))) {
                StringBuilder body = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) body.append(line);
                JSONObject json = new JSONObject(body.toString());
                String tag = json.optString("tag_name", "");
                String version = normalizeVersion(tag);
                String apkUrl = expectedApkUrl(tag, json.optJSONArray("assets"));
                return version == null || apkUrl == null ? null : new ReleaseInfo(version, apkUrl);
            }
        } catch (Exception ignored) {
            return null;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private String expectedApkUrl(String tag, JSONArray assets) {
        if (tag == null || !tag.matches("^v?[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?$")) return null;
        try {
            String encodedTag = URLEncoder.encode(tag, "UTF-8").replace("+", "%20");
            String expected = DOWNLOAD_BASE + encodedTag + "/" + EXPECTED_APK;
            if (assets == null) return expected;
            for (int i = 0; i < assets.length(); i++) {
                JSONObject asset = assets.optJSONObject(i);
                if (asset != null && EXPECTED_APK.equals(asset.optString("name"))
                        && expected.equals(asset.optString("browser_download_url"))) return expected;
            }
            return null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void showUpdateDialog(ReleaseInfo release) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this)
                .setTitle("يتوفر تحديث جديد")
                .setMessage(String.format(Locale.ROOT, "الإصدار %s متاح الآن. هل تريد تنزيله وتثبيته؟", release.version))
                .setNegativeButton("لاحقًا", null)
                .setPositiveButton("تحديث", (dialog, which) -> startDownload(release.apkUrl))
                .show();
    }

    private void startDownload(String apkUrl) {
        if (downloadManager == null || apkUrl == null || !apkUrl.startsWith(DOWNLOAD_BASE)) {
            showError("تعذر بدء تنزيل التحديث.");
            return;
        }
        File apk = apkFile();
        if (apk == null) {
            showError("تعذر الوصول إلى مساحة التطبيق.");
            return;
        }
        cancelAndForgetDownload();
        if (apk.exists() && !apk.delete()) {
            showError("تعذر إزالة ملف تحديث قديم.");
            return;
        }
        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(apkUrl));
            request.setTitle("تحديث آية");
            request.setDescription("جارٍ تنزيل تحديث التطبيق");
            request.setMimeType("application/vnd.android.package-archive");
            request.setAllowedOverMetered(true);
            request.setAllowedOverRoaming(false);
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, EXPECTED_APK);
            long id = downloadManager.enqueue(request);
            getPreferences(Context.MODE_PRIVATE).edit()
                    .putLong(PREF_DOWNLOAD_ID, id).putBoolean(PREF_PENDING_INSTALL, false).apply();
        } catch (Exception e) {
            showError("تعذر بدء تنزيل التحديث.");
        }
    }

    private void checkDownloadState() {
        long id = getSavedDownloadId();
        if (id != -1L) {
            handleDownloadResult(id);
        }
    }

    private void handleDownloadResult(long id) {
        if (downloadManager == null) return;
        try (Cursor cursor = downloadManager.query(new DownloadManager.Query().setFilterById(id))) {
            if (cursor == null || !cursor.moveToFirst()) return;
            int status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                if (isExpectedApkFile()) {
                    boolean pending = getPreferences(Context.MODE_PRIVATE)
                            .getBoolean(PREF_PENDING_INSTALL, false);
                    if (!pending) {
                        getPreferences(Context.MODE_PRIVATE).edit()
                                .putBoolean(PREF_PENDING_INSTALL, true)
                                .putBoolean(PREF_PERMISSION_REQUESTED, false)
                                .apply();
                    }
                    if (canInstallPackages()) {
                        if (!installActivityLaunched) installDownloadedApk();
                    } else if (!getPreferences(Context.MODE_PRIVATE)
                            .getBoolean(PREF_PERMISSION_REQUESTED, false)) {
                        requestInstallPermission();
                    }
                } else {
                    forgetDownload();
                    showError("ملف التحديث غير صالح أو مفقود.");
                }
            } else if (status == DownloadManager.STATUS_FAILED) {
                forgetDownload();
                showError("فشل تنزيل التحديث.");
            }
        } catch (Exception e) {
            forgetDownload();
            showError("تعذر التحقق من تنزيل التحديث.");
        }
    }

    private void installDownloadedApk() {
        if (!isExpectedApkFile()) {
            forgetDownload();
            showError("ملف التحديث غير صالح أو مفقود.");
            return;
        }
        Uri apkUri = Uri.parse("content://" + PROVIDER_AUTHORITY + "/apk/" + EXPECTED_APK);
        Intent intent = new Intent(Intent.ACTION_VIEW).setDataAndType(apkUri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (installActivityLaunched) return;
            installActivityLaunched = true;
            startActivity(intent);
            forgetDownload();
        } catch (Exception e) {
            installActivityLaunched = false;
            showError("لا يوجد مثبت تطبيقات متاح.");
        }
    }

    private boolean canInstallPackages() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.O || getPackageManager().canRequestPackageInstalls();
    }

    private void requestInstallPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !canInstallPackages()) {
            getPreferences(Context.MODE_PRIVATE).edit().putBoolean(PREF_PERMISSION_REQUESTED, true).apply();
            try {
                startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())), UNKNOWN_SOURCES_REQUEST);
            } catch (Exception e) {
                getPreferences(Context.MODE_PRIVATE).edit().putBoolean(PREF_PERMISSION_REQUESTED, false).apply();
                showError("تعذر فتح إعداد السماح بالتثبيت.");
            }
        }
    }

    private File apkFile() {
        File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        return dir == null ? null : new File(dir, EXPECTED_APK);
    }

    private boolean isExpectedApkFile() {
        File file = apkFile();
        return file != null && file.isFile() && file.canRead() && file.length() > 0
                && isInsideAppDownloads(file);
    }

    private boolean isInsideAppDownloads(File file) {
        try {
            File root = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            return root != null && file.getCanonicalPath().startsWith(root.getCanonicalPath() + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    private long getSavedDownloadId() {
        return getPreferences(Context.MODE_PRIVATE).getLong(PREF_DOWNLOAD_ID, -1L);
    }

    private void forgetDownload() {
        getPreferences(Context.MODE_PRIVATE).edit().remove(PREF_DOWNLOAD_ID)
                .putBoolean(PREF_PENDING_INSTALL, false)
                .putBoolean(PREF_PERMISSION_REQUESTED, false)
                .apply();
    }

    private void cancelAndForgetDownload() {
        long id = getSavedDownloadId();
        if (downloadManager != null && id != -1L) downloadManager.remove(id);
        forgetDownload();
    }

    private void showError(String message) {
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) new AlertDialog.Builder(this).setTitle("تحديث التطبيق")
                    .setMessage(message).setPositiveButton("حسنًا", null).show();
        });
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == UNKNOWN_SOURCES_REQUEST) {
            if (canInstallPackages()) installDownloadedApk();
            else {
                forgetDownload();
                showError("يلزم السماح لهذا المصدر بتثبيت التطبيقات لإكمال التحديث.");
            }
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (webView == null) { super.onBackPressed(); return; }
        webView.evaluateJavascript("(function(){var t=document.getElementById('tafsir-modal');if(t&&!t.classList.contains('hidden'))return 'tafsir';var m=document.getElementById('control-panel-modal');if(m&&!m.classList.contains('hidden'))return 'panel';return 'none';})()", result -> {
            if ("\"tafsir\"".equals(result)) webView.evaluateJavascript("typeof closeTafsirModal==='function'?closeTafsirModal():document.getElementById('tafsir-modal').classList.add('hidden')", null);
            else if ("\"panel\"".equals(result)) webView.evaluateJavascript("closeControlPanel()", null);
            else finish();
        });
    }

    @Override
    protected void onDestroy() {
        updateExecutor.shutdownNow();
        if (webView != null) { webView.destroy(); webView = null; }
        super.onDestroy();
    }

    private static String normalizeVersion(String tag) {
        if (tag == null || !tag.matches("^v?[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9A-Za-z.-]+)?(?:\\+[0-9A-Za-z.-]+)?$")) return null;
        return tag.startsWith("v") ? tag.substring(1) : tag;
    }

    private static boolean isNewerVersion(String candidate, String current) {
        String[] left = candidate.split("[.+-]"), right = current.split("[.+-]");
        for (int i = 0; i < 3; i++) { int a = Integer.parseInt(left[i]), b = Integer.parseInt(right[i]); if (a != b) return a > b; }
        return current.contains("-") && !candidate.contains("-");
    }

    private static final class ReleaseInfo {
        final String version; final String apkUrl;
        ReleaseInfo(String version, String apkUrl) { this.version = version; this.apkUrl = apkUrl; }
    }

    public static class ApkContentProvider extends ContentProvider {
        private static final String[] COLUMNS = {"_display_name", "_size"};
        private File file() {
            File dir = getContext().getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            return dir == null ? null : new File(dir, EXPECTED_APK);
        }
        private boolean valid(Uri uri) {
            return uri != null && uri.getPathSegments().size() == 2 && "apk".equals(uri.getPathSegments().get(0))
                    && EXPECTED_APK.equals(uri.getPathSegments().get(1)) && file() != null && file().isFile();
        }
        @Override public boolean onCreate() { return true; }
        @Override public String getType(Uri uri) { return valid(uri) ? "application/vnd.android.package-archive" : null; }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            if (!valid(uri) || !"r".equals(mode)) throw new FileNotFoundException("APK unavailable");
            return ParcelFileDescriptor.open(file(), ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
            if (!valid(uri)) return null;
            MatrixCursor cursor = new MatrixCursor(COLUMNS);
            cursor.addRow(new Object[]{EXPECTED_APK, file().length()});
            return cursor;
        }
        @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    }
}
