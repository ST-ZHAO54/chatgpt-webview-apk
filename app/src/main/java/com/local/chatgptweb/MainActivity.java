package com.local.chatgptweb;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.MimeTypeMap;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Clean, zero-dependency WebView shell for https://chatgpt.com.
 *
 * Key hardening:
 * 1. Strips "; wv" and "Version/x.x" from the real WebView User-Agent (keeping exact
 *    Chromium version intact for Cloudflare fingerprint consistency & Google OAuth).
 * 2. Full OAuth popup window support (setSupportMultipleWindows + Dialog child WebView)
 *    with external non-auth links routed to the system browser.
 * 3. Persistent JS, DOM storage, 1st + 3rd party cookies with aggressive flush().
 * 4. Complete file upload (gallery/files + direct camera capture), WebRTC mic/camera
 *    runtime permission bridge, and HTTPS + blob:/data: download handling.
 * 5. Edge-to-edge safe-area & IME keyboard inset handling for modern Android / HarmonyOS containers.
 */
public class MainActivity extends Activity {

    private static final String HOME_URL = "https://chatgpt.com/";
    private static final int REQ_FILE_CHOOSER = 1001;
    private static final int REQ_WEB_PERMISSIONS = 1002;
    private static final int REQ_CAMERA_FOR_CAPTURE = 1003;
    private static final long BACK_EXIT_INTERVAL_MS = 2000L;

    private static final String[] IN_APP_HOST_SUFFIXES = {
            "chatgpt.com",
            "openai.com",
            "oaistatic.com",
            "oaiusercontent.com",
            "accounts.google.com",
            "accounts.youtube.com",
            "myaccount.google.com",
            "gds.google.com",
            "appleid.apple.com",
            "idmsa.apple.com",
            "login.microsoftonline.com",
            "login.live.com",
            "account.live.com",
            "challenges.cloudflare.com",
            "cloudflare.com",
            "hcaptcha.com",
            "arkoselabs.com",
            "funcaptcha.com",
            "stripe.com"
    };

    private FrameLayout rootLayout;
    private WebView webView;
    private ProgressBar progressBar;
    private LinearLayout errorOverlay;
    private TextView errorDetailText;

    private ValueCallback<Uri[]> filePathCallback;
    private Uri pendingCameraUri;
    private File pendingCameraFile;
    private WebChromeClient.FileChooserParams pendingCaptureParams;

    private PermissionRequest pendingWebPermissionRequest;
    private Dialog popupDialog;
    private WebView popupWebView;

    private String cleanUserAgent;
    private long lastBackPressTime = 0L;

    private String lastFailedUrl = HOME_URL;
    private boolean mainFrameHasError = false;
    private boolean autoRetryInFlight = false;
    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback networkCallback;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            buildLayout();
            configureSystemBars();
            configureWebView(webView, false);

            if (savedInstanceState != null) {
                webView.restoreState(savedInstanceState);
            } else {
                webView.loadUrl(HOME_URL);
            }
        } catch (Throwable t) {
            showStartupErrorScreen(t);
        }
    }

    private void showStartupErrorScreen(Throwable t) {
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setBackgroundColor(surfaceColor());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(24);
        box.setPadding(pad, pad * 2, pad, pad);

        TextView title = new TextView(this);
        title.setText("启动时发生错误");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTextColor(isDarkTheme() ? Color.WHITE : Color.parseColor("#111111"));
        box.addView(title);

        final String detail = android.util.Log.getStackTraceString(t);
        TextView msg = new TextView(this);
        msg.setText(detail);
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        msg.setTextColor(isDarkTheme() ? Color.parseColor("#CCCCCC") : Color.parseColor("#444444"));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(12);
        mlp.bottomMargin = dp(20);
        msg.setLayoutParams(mlp);
        box.addView(msg);

        Button copyBtn = new Button(this);
        copyBtn.setText("复制错误信息");
        copyBtn.setAllCaps(false);
        copyBtn.setOnClickListener(v -> {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ChatGPTWeb Error", detail));
                Toast.makeText(this, "已复制错误信息", Toast.LENGTH_SHORT).show();
            }
        });
        box.addView(copyBtn);

        scroll.addView(box);
        setContentView(scroll);
    }

    private boolean isDarkTheme() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    private int surfaceColor() {
        return isDarkTheme() ? Color.parseColor("#212121") : Color.WHITE;
    }

    private void configureSystemBars() {
        Window window = getWindow();
        if (window == null) {
            return;
        }
        int bg = surfaceColor();
        if (Build.VERSION.SDK_INT < 35) {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.setStatusBarColor(bg);
            window.setNavigationBarColor(bg);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
            View decor = window.getDecorView();
            if (decor != null) {
                WindowInsetsController controller = decor.getWindowInsetsController();
                if (controller != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    controller.setSystemBarsAppearance(isDarkTheme() ? 0 : mask, mask);
                }
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            if (!isDarkTheme()) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            window.getDecorView().setSystemUiVisibility(flags);
        }
    }

    private void buildLayout() {
        int bg = surfaceColor();
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(bg);
        rootLayout.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Handle status bar, gesture bar, display cutout, and IME keyboard insets cleanly.
        rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars()
                                | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            } else {
                v.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
                return insets.consumeSystemWindowInsets();
            }
        });

        webView = new WebView(this);
        webView.setBackgroundColor(bg);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        rootLayout.addView(webView);

        // Slim top progress indicator
        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setVisibility(View.GONE);
        int barHeight = dp(2.5f);
        FrameLayout.LayoutParams pbParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, barHeight, Gravity.TOP);
        progressBar.setLayoutParams(pbParams);
        rootLayout.addView(progressBar);

        // Clean offline / proxy error overlay
        errorOverlay = buildErrorOverlay();
        errorOverlay.setVisibility(View.GONE);
        rootLayout.addView(errorOverlay);

        setContentView(rootLayout);
        rootLayout.requestApplyInsets();
    }

    private LinearLayout buildErrorOverlay() {
        boolean dark = isDarkTheme();
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setGravity(Gravity.CENTER);
        container.setBackgroundColor(surfaceColor());
        int pad = dp(32);
        container.setPadding(pad, pad, pad, pad);
        container.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        TextView title = new TextView(this);
        title.setText("无法连接到 ChatGPT");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTextColor(dark ? Color.WHITE : Color.parseColor("#111111"));
        title.setGravity(Gravity.CENTER);
        container.addView(title);

        errorDetailText = new TextView(this);
        errorDetailText.setText("请确认网络及容器内代理已开启后重试");
        errorDetailText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        errorDetailText.setTextColor(dark ? Color.parseColor("#B4B4B4") : Color.parseColor("#666666"));
        errorDetailText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        detailLp.topMargin = dp(10);
        detailLp.bottomMargin = dp(24);
        errorDetailText.setLayoutParams(detailLp);
        container.addView(errorDetailText);

        Button retryBtn = new Button(this);
        retryBtn.setText("重新加载");
        retryBtn.setAllCaps(false);
        retryBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        retryBtn.setTextColor(dark ? Color.parseColor("#111111") : Color.WHITE);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(dark ? Color.WHITE : Color.parseColor("#111111"));
        btnBg.setCornerRadius(dp(22));
        retryBtn.setBackground(btnBg);
        retryBtn.setPadding(dp(28), dp(10), dp(28), dp(10));
        retryBtn.setOnClickListener(v -> reloadFromError());
        container.addView(retryBtn);

        return container;
    }

    private boolean isErrorOrBlankUrl(String url) {
        if (TextUtils.isEmpty(url)) {
            return true;
        }
        String lower = url.toLowerCase(Locale.US);
        return "about:blank".equals(lower)
                || lower.startsWith("chrome-error://")
                || (!lower.startsWith("http://") && !lower.startsWith("https://"));
    }

    private boolean hasActiveNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            Network active = cm.getActiveNetwork();
            if (active == null) {
                return false;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null
                    && (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN));
        } catch (Exception e) {
            return false;
        }
    }

    private void reloadFromError() {
        if (webView == null) {
            return;
        }
        mainFrameHasError = false;
        autoRetryInFlight = true;
        if (errorOverlay != null) {
            errorOverlay.setVisibility(View.GONE);
        }
        if (progressBar != null) {
            progressBar.setVisibility(View.VISIBLE);
        }
        String targetUrl = !isErrorOrBlankUrl(lastFailedUrl) ? lastFailedUrl : HOME_URL;
        String currentUrl = webView.getUrl();
        if (isErrorOrBlankUrl(currentUrl)) {
            webView.loadUrl(targetUrl);
        } else {
            webView.loadUrl(currentUrl);
        }
    }

    private void registerNetworkCallback() {
        if (networkCallback != null) {
            return;
        }
        try {
            connectivityManager = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            if (connectivityManager == null) {
                return;
            }
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    runOnUiThread(() -> {
                        if (webView != null && (mainFrameHasError || isErrorOrBlankUrl(webView.getUrl()))) {
                            reloadFromError();
                        }
                    });
                }
            };
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (Exception e) {
            networkCallback = null;
        }
    }

    private void unregisterNetworkCallback() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {
            }
            networkCallback = null;
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWebView(WebView target, boolean isPopup) {
        WebSettings settings = target.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        if (cleanUserAgent == null) {
            cleanUserAgent = sanitizeUserAgent(settings.getUserAgentString());
        }
        settings.setUserAgentString(cleanUserAgent);

        // Enable persistent 1st & 3rd-party cookies
        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(target, true);

        if (!isPopup) {
            target.addJavascriptInterface(new BlobDownloadBridge(), "AndroidBlobBridge");
            target.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                    handleDownload(url, contentDisposition, mimeType));
        }

        target.setWebViewClient(new ChatWebViewClient(isPopup));
        target.setWebChromeClient(new ChatWebChromeClient(isPopup));
    }

    /**
     * Strips WebView markers ("; wv" and "Version/x.x ") while preserving the real
     * Chromium version so Google OAuth and Cloudflare fingerprint checks both succeed.
     */
    private static String sanitizeUserAgent(String rawUa) {
        if (TextUtils.isEmpty(rawUa)) {
            return "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36";
        }
        String cleaned = rawUa
                .replace("; wv)", ")")
                .replace("; wv;", ";")
                .replaceAll("\\s*Version/\\d+\\.\\d+\\s*", " ")
                .replaceAll("\\s{2,}", " ")
                .trim();
        return cleaned;
    }

    private static boolean shouldStayInApp(Uri uri) {
        if (uri == null) {
            return true;
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            return true;
        }
        if ("about".equalsIgnoreCase(scheme)
                || "blob".equalsIgnoreCase(scheme)
                || "data".equalsIgnoreCase(scheme)
                || "javascript".equalsIgnoreCase(scheme)) {
            return true;
        }
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return false;
        }
        String host = uri.getHost();
        if (TextUtils.isEmpty(host)) {
            return true;
        }
        String lower = host.toLowerCase(Locale.US);
        for (String suffix : IN_APP_HOST_SUFFIXES) {
            if (lower.equals(suffix) || lower.endsWith("." + suffix)) {
                return true;
            }
        }
        return false;
    }

    private void openExternally(Uri uri) {
        if (uri == null) {
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "未找到可打开该链接的应用", Toast.LENGTH_SHORT).show();
        }
    }

    private final class ChatWebViewClient extends WebViewClient {
        private final boolean isPopup;

        ChatWebViewClient(boolean isPopup) {
            this.isPopup = isPopup;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri == null) {
                return false;
            }
            if (shouldStayInApp(uri)) {
                return false;
            }
            openExternally(uri);
            if (isPopup) {
                closePopupDialog();
            }
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            if (!isPopup) {
                if (!isErrorOrBlankUrl(url)) {
                    mainFrameHasError = false;
                    errorOverlay.setVisibility(View.GONE);
                    progressBar.setVisibility(View.VISIBLE);
                }
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            CookieManager.getInstance().flush();
            if (!isPopup) {
                progressBar.setVisibility(View.GONE);
                autoRetryInFlight = false;
                if (mainFrameHasError || isErrorOrBlankUrl(url)) {
                    errorOverlay.setVisibility(View.VISIBLE);
                } else {
                    lastFailedUrl = url;
                    errorOverlay.setVisibility(View.GONE);
                }
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (!isPopup && request != null && request.isForMainFrame()) {
                mainFrameHasError = true;
                autoRetryInFlight = false;
                Uri failingUri = request.getUrl();
                if (failingUri != null && !isErrorOrBlankUrl(failingUri.toString())) {
                    lastFailedUrl = failingUri.toString();
                }
                String desc = (error != null && error.getDescription() != null)
                        ? error.getDescription().toString()
                        : "网络连接失败";
                errorDetailText.setText("请确认网络及容器内代理已开启后重试\n(" + desc + ")");
                errorOverlay.setVisibility(View.VISIBLE);
                progressBar.setVisibility(View.GONE);
            }
        }
    }

    private final class ChatWebChromeClient extends WebChromeClient {
        private final boolean isPopup;

        ChatWebChromeClient(boolean isPopup) {
            this.isPopup = isPopup;
        }

        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            if (!isPopup) {
                progressBar.setProgress(newProgress);
                progressBar.setVisibility(newProgress < 100 ? View.VISIBLE : View.GONE);
            }
        }

        @Override
        public boolean onShowFileChooser(
                WebView webView,
                ValueCallback<Uri[]> callback,
                FileChooserParams fileChooserParams) {
            cancelPendingFileCallback();
            filePathCallback = callback;

            boolean captureOnly = fileChooserParams != null && fileChooserParams.isCaptureEnabled();
            if (captureOnly && !hasPermission(Manifest.permission.CAMERA)) {
                pendingCaptureParams = fileChooserParams;
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA_FOR_CAPTURE);
                return true;
            }

            launchFileChooser(fileChooserParams);
            return true;
        }

        @Override
        public void onPermissionRequest(PermissionRequest request) {
            runOnUiThread(() -> handleWebPermissionRequest(request));
        }

        @Override
        public void onPermissionRequestCanceled(PermissionRequest request) {
            if (pendingWebPermissionRequest == request) {
                pendingWebPermissionRequest = null;
            }
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
            if (resultMsg == null || !(resultMsg.obj instanceof WebView.WebViewTransport)) {
                return false;
            }
            closePopupDialog();

            popupWebView = new WebView(MainActivity.this);
            configureWebView(popupWebView, true);

            popupDialog = new Dialog(MainActivity.this, android.R.style.Theme_DeviceDefault_NoActionBar);
            popupDialog.setContentView(popupWebView, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            popupDialog.setOnDismissListener(d -> destroyPopupWebView());
            popupDialog.show();

            WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(popupWebView);
            resultMsg.sendToTarget();
            return true;
        }

        @Override
        public void onCloseWindow(WebView window) {
            if (window == popupWebView) {
                closePopupDialog();
            }
        }
    }

    private void closePopupDialog() {
        if (popupDialog != null) {
            Dialog d = popupDialog;
            popupDialog = null;
            if (d.isShowing()) {
                d.dismiss();
            }
        }
        destroyPopupWebView();
    }

    private void destroyPopupWebView() {
        if (popupWebView != null) {
            WebView w = popupWebView;
            popupWebView = null;
            ViewGroup parent = (ViewGroup) w.getParent();
            if (parent != null) {
                parent.removeView(w);
            }
            w.stopLoading();
            w.destroy();
        }
    }

    private void handleWebPermissionRequest(PermissionRequest request) {
        if (request == null) {
            return;
        }
        String[] resources = request.getResources();
        List<String> missingAndroidPerms = new ArrayList<>();
        for (String res : resources) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)
                    && !hasPermission(Manifest.permission.RECORD_AUDIO)) {
                missingAndroidPerms.add(Manifest.permission.RECORD_AUDIO);
            } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)
                    && !hasPermission(Manifest.permission.CAMERA)) {
                missingAndroidPerms.add(Manifest.permission.CAMERA);
            }
        }

        if (missingAndroidPerms.isEmpty()) {
            grantAllowedWebResources(request);
        } else {
            if (pendingWebPermissionRequest != null) {
                pendingWebPermissionRequest.deny();
            }
            pendingWebPermissionRequest = request;
            requestPermissions(missingAndroidPerms.toArray(new String[0]), REQ_WEB_PERMISSIONS);
        }
    }

    private void grantAllowedWebResources(PermissionRequest request) {
        List<String> allowed = new ArrayList<>();
        for (String res : request.getResources()) {
            if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                if (hasPermission(Manifest.permission.RECORD_AUDIO)) {
                    allowed.add(res);
                }
            } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) {
                if (hasPermission(Manifest.permission.CAMERA)) {
                    allowed.add(res);
                }
            } else if (PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID.equals(res)) {
                allowed.add(res);
            }
        }
        if (allowed.isEmpty()) {
            request.deny();
        } else {
            request.grant(allowed.toArray(new String[0]));
        }
    }

    private void launchFileChooser(WebChromeClient.FileChooserParams params) {
        boolean allowMultiple = params != null
                && params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE;
        String[] acceptTypes = (params != null) ? params.getAcceptTypes() : null;
        boolean acceptsImage = acceptsImages(acceptTypes);

        Intent contentIntent = new Intent(Intent.ACTION_GET_CONTENT);
        contentIntent.addCategory(Intent.CATEGORY_OPENABLE);
        contentIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, allowMultiple);

        List<String> validMimes = normalizeMimeTypes(acceptTypes);
        if (validMimes.size() == 1) {
            contentIntent.setType(validMimes.get(0));
        } else {
            contentIntent.setType("*/*");
            if (validMimes.size() > 1) {
                contentIntent.putExtra(Intent.EXTRA_MIME_TYPES, validMimes.toArray(new String[0]));
            }
        }

        Intent cameraIntent = null;
        if (acceptsImage && hasPermission(Manifest.permission.CAMERA)) {
            cameraIntent = createCameraCaptureIntent();
        }

        try {
            if (params != null && params.isCaptureEnabled() && cameraIntent != null) {
                startActivityForResult(cameraIntent, REQ_FILE_CHOOSER);
                return;
            }

            Intent chooser = Intent.createChooser(contentIntent, "选择文件或图片");
            if (cameraIntent != null) {
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{cameraIntent});
            }
            startActivityForResult(chooser, REQ_FILE_CHOOSER);
        } catch (ActivityNotFoundException e) {
            cancelPendingFileCallback();
            Toast.makeText(this, "未找到文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private Intent createCameraCaptureIntent() {
        Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        if (intent.resolveActivity(getPackageManager()) == null) {
            return null;
        }
        try {
            File dir = CacheFileProvider.getCaptureDirectory(this);
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            pendingCameraFile = File.createTempFile("IMG_" + stamp + "_", ".jpg", dir);
            pendingCameraUri = CacheFileProvider.getUriForCaptureFile(this, pendingCameraFile);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, pendingCameraUri);
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            return intent;
        } catch (IOException e) {
            pendingCameraFile = null;
            pendingCameraUri = null;
            return null;
        }
    }

    private static boolean acceptsImages(String[] acceptTypes) {
        if (acceptTypes == null || acceptTypes.length == 0) {
            return true;
        }
        for (String raw : acceptTypes) {
            if (TextUtils.isEmpty(raw)) {
                return true;
            }
            for (String token : raw.split(",")) {
                String t = token.trim().toLowerCase(Locale.US);
                if (t.isEmpty() || "*/*".equals(t) || t.startsWith("image/")
                        || ".jpg".equals(t) || ".jpeg".equals(t) || ".png".equals(t) || ".webp".equals(t)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<String> normalizeMimeTypes(String[] acceptTypes) {
        List<String> out = new ArrayList<>();
        if (acceptTypes == null) {
            return out;
        }
        MimeTypeMap map = MimeTypeMap.getSingleton();
        for (String raw : acceptTypes) {
            if (TextUtils.isEmpty(raw)) {
                continue;
            }
            for (String token : raw.split(",")) {
                String t = token.trim().toLowerCase(Locale.US);
                if (t.isEmpty() || "*/*".equals(t)) {
                    continue;
                }
                if (t.contains("/")) {
                    if (!out.contains(t)) {
                        out.add(t);
                    }
                } else if (t.startsWith(".")) {
                    String mime = map.getMimeTypeFromExtension(t.substring(1));
                    if (mime != null && !out.contains(mime)) {
                        out.add(mime);
                    }
                }
            }
        }
        return out;
    }

    private void cancelPendingFileCallback() {
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        pendingCameraUri = null;
        pendingCameraFile = null;
    }

    private boolean hasPermission(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_WEB_PERMISSIONS && pendingWebPermissionRequest != null) {
            PermissionRequest req = pendingWebPermissionRequest;
            pendingWebPermissionRequest = null;
            grantAllowedWebResources(req);
        } else if (requestCode == REQ_CAMERA_FOR_CAPTURE) {
            WebChromeClient.FileChooserParams params = pendingCaptureParams;
            pendingCaptureParams = null;
            if (filePathCallback != null) {
                launchFileChooser(params);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE_CHOOSER) {
            return;
        }
        ValueCallback<Uri[]> callback = filePathCallback;
        filePathCallback = null;
        if (callback == null) {
            return;
        }

        Uri[] results = null;
        if (resultCode == RESULT_OK) {
            if (data != null && (data.getData() != null || data.getClipData() != null)) {
                ClipData clipData = data.getClipData();
                if (clipData != null && clipData.getItemCount() > 0) {
                    results = new Uri[clipData.getItemCount()];
                    for (int i = 0; i < clipData.getItemCount(); i++) {
                        results[i] = clipData.getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            } else if (pendingCameraUri != null && pendingCameraFile != null && pendingCameraFile.length() > 0) {
                results = new Uri[]{pendingCameraUri};
            }
        }

        pendingCameraUri = null;
        pendingCameraFile = null;
        callback.onReceiveValue(results);
    }

    private void handleDownload(String url, String contentDisposition, String mimeType) {
        if (TextUtils.isEmpty(url)) {
            return;
        }
        if (url.startsWith("blob:") || url.startsWith("data:")) {
            String filename = URLUtil.guessFileName(url, contentDisposition, mimeType);
            String js = "(function(){"
                    + "fetch(" + quoteJs(url) + ")"
                    + ".then(function(r){return r.blob();})"
                    + ".then(function(b){"
                    + "var fr=new FileReader();"
                    + "fr.onloadend=function(){"
                    + "AndroidBlobBridge.saveBase64(fr.result," + quoteJs(filename) + "," + quoteJs(mimeType == null ? "" : mimeType) + ");"
                    + "};"
                    + "fr.readAsDataURL(b);"
                    + "}).catch(function(){});"
                    + "})();";
            webView.evaluateJavascript(js, null);
            return;
        }

        try {
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            String cookies = CookieManager.getInstance().getCookie(url);
            if (!TextUtils.isEmpty(cookies)) {
                request.addRequestHeader("Cookie", cookies);
            }
            if (!TextUtils.isEmpty(cleanUserAgent)) {
                request.addRequestHeader("User-Agent", cleanUserAgent);
            }
            String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
            request.setTitle(fileName);
            request.setDescription("正在下载文件");
            request.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName);

            DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (dm != null) {
                dm.enqueue(request);
                Toast.makeText(this, "开始下载: " + fileName, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "下载失败，已改用浏览器打开", Toast.LENGTH_SHORT).show();
            openExternally(Uri.parse(url));
        }
    }

    private static String quoteJs(String value) {
        if (value == null) {
            return "''";
        }
        String escaped = value
                .replace("\\", "\\\\")
                .replace("'", "\\'")
                .replace("\n", "\\n")
                .replace("\r", "\\r");
        return "'" + escaped + "'";
    }

    private final class BlobDownloadBridge {
        @JavascriptInterface
        public void saveBase64(String dataUrl, String suggestedName, String fallbackMime) {
            if (TextUtils.isEmpty(dataUrl)) {
                return;
            }
            int comma = dataUrl.indexOf(',');
            if (comma < 0) {
                return;
            }
            String meta = dataUrl.substring(0, comma);
            String base64 = dataUrl.substring(comma + 1);
            String mime = fallbackMime;
            if (meta.startsWith("data:") && meta.contains(";")) {
                mime = meta.substring(5, meta.indexOf(';'));
            }
            if (TextUtils.isEmpty(mime)) {
                mime = "application/octet-stream";
            }
            String fileName = TextUtils.isEmpty(suggestedName) ? "chatgpt_download" : suggestedName;

            try {
                byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                writeToDownloads(fileName, mime, bytes);
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "已保存到下载目录: " + fileName, Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "保存文件失败", Toast.LENGTH_SHORT).show());
            }
        }
    }

    private void writeToDownloads(String fileName, String mimeType, byte[] data) throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
            values.put(MediaStore.Downloads.MIME_TYPE, mimeType);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            ContentResolver resolver = getContentResolver();
            Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new IOException("MediaStore insert returned null");
            }
            try (OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) {
                    throw new IOException("Unable to open output stream");
                }
                out.write(data);
            }
        } else {
            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!dir.exists()) {
                //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            }
            File outFile = new File(dir, fileName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(data);
            }
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (popupWebView != null) {
                if (popupWebView.canGoBack()) {
                    popupWebView.goBack();
                } else {
                    closePopupDialog();
                }
                return true;
            }
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
                return true;
            }
            long now = SystemClock.uptimeMillis();
            if (now - lastBackPressTime > BACK_EXIT_INTERVAL_MS) {
                lastBackPressTime = now;
                Toast.makeText(this, "再按一次返回键退出", Toast.LENGTH_SHORT).show();
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        configureSystemBars();
        int bg = surfaceColor();
        if (rootLayout != null) {
            rootLayout.setBackgroundColor(bg);
        }
        if (webView != null) {
            webView.setBackgroundColor(bg);
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) {
            webView.saveState(outState);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            if (!autoRetryInFlight
                    && (mainFrameHasError || isErrorOrBlankUrl(webView.getUrl()))
                    && hasActiveNetwork()) {
                reloadFromError();
            }
        }
        registerNetworkCallback();
    }

    @Override
    protected void onPause() {
        unregisterNetworkCallback();
        CookieManager.getInstance().flush();
        if (webView != null) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        CookieManager.getInstance().flush();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        CookieManager.getInstance().flush();
        cancelPendingFileCallback();
        closePopupDialog();
        if (webView != null) {
            ViewGroup parent = (ViewGroup) webView.getParent();
            if (parent != null) {
                parent.removeView(webView);
            }
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
