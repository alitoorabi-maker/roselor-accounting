package ir.roselor.accounting;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.Manifest;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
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
        "https://roselor.ir/management-update.json";
    private static final String PREFS = "roselor_management_update";
    private volatile boolean updateCheckInProgress = false;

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
        logo.setImageResource(ir.roselor.accounting.R.drawable.roselor_brand_icon);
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
            webView.loadUrl("https://roselor.ir/?app=management&v=" + BuildConfig.VERSION_CODE);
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
        if (updateCheckInProgress || isFinishing()) return;
        updateCheckInProgress = true;
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                URL manifestUrl = new URL(UPDATE_MANIFEST_URL + "?check=" + System.currentTimeMillis());
                connection = (HttpURLConnection) manifestUrl.openConnection();
                connection.setRequestMethod("GET");
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(12000);
                connection.setUseCaches(false);
                connection.setRequestProperty("Cache-Control", "no-cache, no-store, must-revalidate");
                connection.setRequestProperty("Pragma", "no-cache");
                connection.setRequestProperty("Accept", "application/json");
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
                updateCheckInProgress = false;
            }
        }).start();
    }

    private void showUpdateDialog(
        String versionName, int versionCode, String releaseNotes, String downloadUrl, boolean mandatory
    ) {
        if (isFinishing() || updateDialogShowing) return;
        updateDialogShowing = true;

        final int deepGreen = Color.rgb(7, 43, 34);
        final int cardGreen = Color.rgb(12, 58, 45);
        final int gold = Color.rgb(211, 177, 91);
        final int ivory = Color.rgb(247, 243, 230);
        final int muted = Color.rgb(195, 205, 194);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(22), dp(24), dp(22), dp(20));
        card.setBackground(roundedBackground(deepGreen, 24, gold, 1));
        card.setElevation(dp(8));

        ImageView logo = new ImageView(this);
        logo.setImageResource(ir.roselor.accounting.R.drawable.roselor_brand_icon);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(dp(68), dp(68));
        logoParams.gravity = Gravity.CENTER_HORIZONTAL;
        logoParams.bottomMargin = dp(12);
        card.addView(logo, logoParams);

        TextView brand = makeUpdateText("ROSE LOR", 13, gold, Typeface.BOLD, Gravity.CENTER);
        brand.setLetterSpacing(0.12f);
        card.addView(brand, matchWrap());

        TextView title = makeUpdateText("نسخه جدید آماده است", 21, ivory, Typeface.BOLD, Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = matchWrap();
        titleParams.topMargin = dp(8);
        card.addView(title, titleParams);

        TextView subtitle = makeUpdateText("به‌روزرسانی برنامه مدیریت رز لر", 13, muted, Typeface.NORMAL, Gravity.CENTER);
        LinearLayout.LayoutParams subtitleParams = matchWrap();
        subtitleParams.topMargin = dp(6);
        card.addView(subtitle, subtitleParams);

        TextView version = makeUpdateText("نسخه  " + versionName, 14, deepGreen, Typeface.BOLD, Gravity.CENTER);
        version.setPadding(dp(18), dp(8), dp(18), dp(8));
        version.setBackground(roundedBackground(gold, 30, gold, 0));
        LinearLayout.LayoutParams versionParams = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        versionParams.gravity = Gravity.CENTER_HORIZONTAL;
        versionParams.topMargin = dp(18);
        versionParams.bottomMargin = dp(18);
        card.addView(version, versionParams);

        LinearLayout notesPanel = new LinearLayout(this);
        notesPanel.setOrientation(LinearLayout.VERTICAL);
        notesPanel.setPadding(dp(15), dp(13), dp(15), dp(13));
        notesPanel.setBackground(roundedBackground(cardGreen, 14, 0, 0));

        TextView notesTitle = makeUpdateText("تغییرات این نسخه", 13, gold, Typeface.BOLD, Gravity.RIGHT);
        notesPanel.addView(notesTitle, matchWrap());

        TextView notes = makeUpdateText(
            (releaseNotes == null || releaseNotes.trim().isEmpty())
                ? "بهبود عملکرد و رفع اشکالات برنامه" : releaseNotes,
            14, ivory, Typeface.NORMAL, Gravity.RIGHT
        );
        notes.setLineSpacing(dp(3), 1.0f);
        LinearLayout.LayoutParams notesParams = matchWrap();
        notesParams.topMargin = dp(7);
        notesPanel.addView(notes, notesParams);
        LinearLayout.LayoutParams panelParams = matchWrap();
        card.addView(notesPanel, panelParams);

        TextView updateButton = makeUpdateText("مشاهده و دریافت به‌روزرسانی", 15, deepGreen, Typeface.BOLD, Gravity.CENTER);
        updateButton.setPadding(dp(12), dp(14), dp(12), dp(14));
        updateButton.setBackground(roundedBackground(gold, 14, gold, 0));
        updateButton.setClickable(true);
        updateButton.setFocusable(true);
        LinearLayout.LayoutParams buttonParams = matchWrap();
        buttonParams.topMargin = dp(20);
        card.addView(updateButton, buttonParams);

        AlertDialog dialog = new AlertDialog.Builder(this)
            .setView(card)
            .setCancelable(!mandatory)
            .create();
        dialog.setOnDismissListener(ignored -> updateDialogShowing = false);

        updateButton.setOnClickListener(view -> {
            dialog.dismiss();
            openReleasePage(downloadUrl);
        });

        if (!mandatory) {
            TextView laterButton = makeUpdateText("فعلاً نه، بعداً یادآوری کن", 13, muted, Typeface.NORMAL, Gravity.CENTER);
            laterButton.setPadding(dp(12), dp(13), dp(12), dp(5));
            laterButton.setClickable(true);
            laterButton.setFocusable(true);
            card.addView(laterButton, matchWrap());
            laterButton.setOnClickListener(view -> {
                getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putInt("dismissed_version_code", versionCode).apply();
                dialog.dismiss();
            });
        }

        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            int width = getResources().getDisplayMetrics().widthPixels - dp(36);
            dialog.getWindow().setLayout(width, android.view.WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
    }

    private TextView makeUpdateText(String text, float sizeSp, int color, int style, int gravity) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setTypeface(Typeface.create("sans-serif", style));
        view.setGravity(gravity);
        view.setTextDirection(View.TEXT_DIRECTION_RTL);
        view.setIncludeFontPadding(true);
        return view;
    }

    private GradientDrawable roundedBackground(int color, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) drawable.setStroke(dp(strokeDp), strokeColor);
        return drawable;
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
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
