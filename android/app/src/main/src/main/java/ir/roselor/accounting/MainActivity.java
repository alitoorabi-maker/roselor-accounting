package ir.roselor.accounting;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.Manifest;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.google.firebase.messaging.FirebaseMessaging;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

public class MainActivity extends Activity {
    private WebView webView;
    private View splash;
    private String pendingNotificationSection = "";
    private boolean updateDialogShowing = false;

    private static final int NOTIFICATION_PERMISSION_REQUEST = 4107;
    private static final String CHANNEL_ID = "roselor_general";
    private static final String UPDATE_MANIFEST_URL =
        "https://raw.githubusercontent.com/alitoorabi-maker/roselor-accounting/feature/management-accounting-fcm/management-update.json";
    private static final String PREFS = "roselor_management_update";
    private static final long UPDATE_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        pendingNotificationSection = getIntent() != null
            ? getIntent().getStringExtra("notification_section") : "";

        FrameLayout root = new FrameLayout(this);
        webView = new WebView(this);
        root.addView(webView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ));

        FrameLayout splashLayer = new FrameLayout(this);
        splashLayer.setBackgroundColor(0xFFFFFFFF);

        ImageView logo = new ImageView(this);
        logo.setImageResource(ir.roselor.accounting.R.mipmap.ic_launcher);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);

        int logoSize = (int) (180 * getResources().getDisplayMetrics().density);
        FrameLayout.LayoutParams logoParams = new FrameLayout.LayoutParams(
            logoSize, logoSize, Gravity.CENTER
        );
        splashLayer.addView(logo, logoParams);

        root.addView(splashLayer, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ));
        splash = splashLayer;
        setContentView(root);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setAllowFileAccess(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);

        createNotificationChannel();
        webView.addJavascriptInterface(new AndroidNotificationBridge(), "RoselorAndroid");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (splash != null) {
                    ((FrameLayout) splash.getParent()).removeView(splash);
                    splash = null;
                }
                dispatchPendingNotificationSection();
            }
        });
        webView.setWebChromeClient(new WebChromeClient());

        if (savedInstanceState == null) {
            webView.loadUrl("https://alitoorabi-maker.github.io/roselor-accounting/?v=21");
        } else {
            webView.restoreState(savedInstanceState);
        }

        mainHandler.postDelayed(() -> checkForUpdates(true), 2500L);
    }

    @Override
    protected void onResume() {
        super.onResume();
        checkForUpdates(false);
    }

    private void checkForUpdates(boolean force) {
        long now = System.currentTimeMillis();
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        long lastCheck = prefs.getLong("last_check_at", 0L);
        if (!force && now - lastCheck < UPDATE_CHECK_INTERVAL_MS) return;
        prefs.edit().putLong("last_check_at", now).apply();

        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(UPDATE_MANIFEST_URL).openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(8000);
                connection.setUseCaches(false);
                connection.setRequestProperty("Cache-Control", "no-cache");
                int status = connection.getResponseCode();
                if (status != HttpURLConnection.HTTP_OK) return;

                StringBuilder jsonText = new StringBuilder();
                try (InputStream input = connection.getInputStream();
                     BufferedReader reader = new BufferedReader(new InputStreamReader(input, "UTF-8"))) {
                    String line;
                    while ((line = reader.readLine()) != null) jsonText.append(line);
                }

                JSONObject update = new JSONObject(jsonText.toString());
                int latestVersionCode = update.optInt("versionCode", 0);
                int minVersionCode = update.optInt("minVersionCode", 0);
                String latestVersionName = update.optString("versionName", "");
                String downloadUrl = update.optString("downloadUrl", "");
                String releaseNotes = update.optString("releaseNotes", "بهبود عملکرد و رفع اشکالات برنامه");
                boolean mandatory = update.optBoolean("mandatory", false);

                int currentVersionCode = getPackageManager()
                    .getPackageInfo(getPackageName(), 0).versionCode;
                boolean required = mandatory || (minVersionCode > 0 && currentVersionCode < minVersionCode);
                int dismissedVersionCode = prefs.getInt("dismissed_version_code", 0);

                if (latestVersionCode <= currentVersionCode || latestVersionName.trim().isEmpty()) return;
                if (!required && dismissedVersionCode >= latestVersionCode) return;
                if (!downloadUrl.startsWith("https://github.com/")) return;

                final boolean mustUpdate = required;
                runOnUiThread(() -> showUpdateDialog(
                    latestVersionName, latestVersionCode, releaseNotes, downloadUrl, mustUpdate
                ));
            } catch (Exception error) {
                android.util.Log.w("RoselorUpdate", "Update check skipped: " + error.getMessage());
            } finally {
                if (connection != null) connection.disconnect();
            }
        }).start();
    }

    private void showUpdateDialog(
        String versionName, int versionCode, String releaseNotes, String downloadUrl, boolean mandatory
    ) {
        if (isFinishing() || updateDialogShowing) return;
        updateDialogShowing = true;
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
            .setTitle("به‌روزرسانی رز لر · نسخه " + versionName)
            .setMessage("نسخه جدید برنامه مدیریت آماده است.\n\n" + releaseNotes)
            .setPositiveButton("مشاهده و دریافت نسخه", (dialog, which) -> openReleasePage(downloadUrl));

        if (!mandatory) {
            builder.setNegativeButton("بعداً", (dialog, which) ->
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putInt("dismissed_version_code", versionCode).apply());
        } else {
            builder.setCancelable(false);
        }

        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(ignored -> updateDialogShowing = false);
        dialog.show();
    }

    private void openReleasePage(String downloadUrl) {
        try {
            Uri uri = Uri.parse(downloadUrl);
            if (!"https".equalsIgnoreCase(uri.getScheme()) ||
                !"github.com".equalsIgnoreCase(uri.getHost()) ||
                !uri.getPath().startsWith("/alitoorabi-maker/roselor-accounting/releases/")) {
                throw new IllegalArgumentException("نشانی انتشار نسخه معتبر نیست.");
            }
            Intent browser = new Intent(Intent.ACTION_VIEW, uri);
            startActivity(browser);
        } catch (Exception error) {
            android.widget.Toast.makeText(this,
                "باز کردن صفحه دریافت نسخه ناموفق بود: " + error.getMessage(),
                android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void dispatchPendingNotificationSection() {
        if (pendingNotificationSection == null || pendingNotificationSection.isEmpty() || webView == null) return;
        String safeSection = JSONObject.quote(pendingNotificationSection);
        webView.evaluateJavascript(
            "window.dispatchEvent(new CustomEvent('roselor-open-section',{detail:{section:" + safeSection + "}}));",
            null
        );
        pendingNotificationSection = "";
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        pendingNotificationSection = intent != null ? intent.getStringExtra("notification_section") : "";
        dispatchPendingNotificationSection();
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "اعلان‌های رز لر", NotificationManager.IMPORTANCE_DEFAULT
            );
            channel.setDescription("اعلان‌های برنامه رز لر");
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager != null) manager.createNotificationChannel(channel);
        }
    }

    private class AndroidNotificationBridge {
        @JavascriptInterface
        public void requestFcmToken() {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                if (!task.isSuccessful() || webView == null) return;
                String token = task.getResult();
                String safeToken = JSONObject.quote(token);
                runOnUiThread(() -> webView.evaluateJavascript(
                    "window.dispatchEvent(new CustomEvent('roselor-fcm-token',{detail:{token:" + safeToken + "}}));",
                    null
                ));
            });
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT < 33 ||
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                    dispatchNotificationPermission(true);
                    return;
                }
                requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    NOTIFICATION_PERMISSION_REQUEST
                );
            });
        }
    }

    private void dispatchNotificationPermission(boolean granted) {
        if (webView != null) {
            webView.evaluateJavascript(
                "window.dispatchEvent(new CustomEvent('roselor-notification-permission',{detail:{granted:" + granted + "}}));",
                null
            );
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            dispatchNotificationPermission(
                grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED
            );
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        if (webView != null) webView.saveState(outState);
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
