package com.litedrop.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.ForegroundServiceStartNotAllowedException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements LiteDropService.UiCallback {

    private static final String TAG = "MainActivity";
    private static final String PREFS_UI = "litedrop_ui_prefs";
    private static final String KEY_DARK_MODE = "dark_mode";
    private static final String FILE_PROVIDER_AUTH = "com.litedrop.app.fileprovider";

    private static final int REQ_PICK_MEDIA = 1001;
    private static final int REQ_PICK_FILES = 1002;
    private static final int REQ_RUNTIME_PERMS = 1003;

    private WebView webView;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int safeTopPx = 0;
    private int safeBottomPx = 0;
    private boolean webReady = false;
    private boolean isDarkMode = false;
    private boolean isLandscapeFullscreen = false;
    private boolean pendingOpenRemote = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences uiPrefs = getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE);
        isDarkMode = uiPrefs.getBoolean(KEY_DARK_MODE, false);

        setupEdgeToEdge();
        requestRuntimePermissionsIfNeeded();
        ensureBackgroundService();

        webView = new WebView(this);
        setContentView(webView);

        webView.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                android.graphics.Insets sys = insets.getInsets(WindowInsets.Type.systemBars());
                safeTopPx = sys.top;
                safeBottomPx = sys.bottom;
            } else {
                safeTopPx = insets.getSystemWindowInsetTop();
                safeBottomPx = insets.getSystemWindowInsetBottom();
            }
            pushSafeInsets();
            return insets;
        });

        WebSettings ws = webView.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setAllowUniversalAccessFromFileURLs(true);
        ws.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        ws.setMediaPlaybackRequiresUserGesture(false);
        webView.setBackgroundColor(Color.TRANSPARENT);

        LiteDropBridge bridge = new LiteDropBridge();
        webView.addJavascriptInterface(bridge, "LiteDropBridge");
        webView.addJavascriptInterface(bridge, "AndroidBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                webReady = true;
                pushSafeInsets();
                pushState();
                if (pendingOpenRemote) {
                    pendingOpenRemote = false;
                    mainHandler.postDelayed(() -> {
                        if (webView != null) {
                            webView.evaluateJavascript("window.__openRemoteView && window.__openRemoteView();", null);
                        }
                    }, 120);
                }
            }
        });
        webView.loadUrl("file:///android_asset/index.html");

        LiteDropService.setUiCallback(this);
        handleIncomingIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isLandscapeFullscreen) {
            applyLandscapeFullscreen(true);
        } else {
            applySystemBarsAppearance(isDarkMode);
            applyPreferredHighRefreshRate();
        }
        ensureBackgroundService();
        if (LiteDropNotifService.isNotificationAccessEnabled(this)
                && LiteDropNotifService.isMirrorEnabled(this)
                && !LiteDropNotifService.isListenerConnected()) {
            LiteDropNotifService.ensureListenerBound(this, false);
            mainHandler.postDelayed(this::pushState, 800L);
        }
        LiteDropService.setUiCallback(this);
        pushState();
        if (webReady && webView != null) {
            mainHandler.post(() -> {
                if (webView != null) {
                    webView.evaluateJavascript("window.__onAppResume && window.__onAppResume();", null);
                }
            });
        }
    }

    @Override
    protected void onPause() {
        if (webReady && webView != null) {
            webView.evaluateJavascript("window.__onAppPause && window.__onAppPause();", null);
        }
        super.onPause();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        ensureBackgroundService();
        handleIncomingIntent(intent);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Keep LiteDropService alive in background so large uploads never drop
        LiteDropService.setUiCallback(null);
    }

    @Override
    public void onBackPressed() {
        if (isLandscapeFullscreen) {
            applyLandscapeFullscreen(false);
            if (webView != null && webReady) {
                webView.evaluateJavascript("window.__onExitLandscapeFullscreen && window.__onExitLandscapeFullscreen()", null);
            }
            return;
        }
        super.onBackPressed();
    }

    private void applyLandscapeFullscreen(boolean enable) {
        isLandscapeFullscreen = enable;
        setRequestedOrientation(enable
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        Window w = getWindow();
        if (w == null) return;
        if (enable) {
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
        applyPreferredHighRefreshRate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController ctrl = w.getInsetsController();
            if (ctrl != null) {
                if (enable) {
                    ctrl.hide(WindowInsets.Type.systemBars());
                    ctrl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                } else {
                    ctrl.show(WindowInsets.Type.systemBars());
                }
            }
        } else {
            View decor = w.getDecorView();
            if (enable) {
                decor.setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | View.SYSTEM_UI_FLAG_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            } else {
                decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            }
        }
        if (!enable) {
            applySystemBarsAppearance(isDarkMode);
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (isLandscapeFullscreen) {
            applyLandscapeFullscreen(true);
        } else {
            setupEdgeToEdge();
        }
    }

    private void requestRuntimePermissionsIfNeeded() {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS);
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_IMAGES);
            }
            if (checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_VIDEO);
            }
        } else {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            }
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), REQ_RUNTIME_PERMS);
        }
    }

    private void ensureBackgroundService() {
        startServiceSafely(new Intent(this, LiteDropService.class));
    }

    private void startServiceSafely(Intent svcIntent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (LiteDropService.getInstance() != null) {
                    startService(svcIntent);
                } else {
                    startForegroundService(svcIntent);
                }
            } else {
                startService(svcIntent);
            }
        } catch (Exception e) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && e instanceof ForegroundServiceStartNotAllowedException) {
                Log.w(TAG, "ForegroundServiceStartNotAllowedException caught: " + e.getMessage());
            } else {
                Log.w(TAG, "startServiceSafely failed: " + e.getMessage(), e);
            }
            try {
                startService(svcIntent);
            } catch (Exception fallbackErr) {
                Log.w(TAG, "startService fallback failed: " + fallbackErr.getMessage());
            }
        }
    }

    private void setupEdgeToEdge() {
        Window window = getWindow();
        if (window == null) return;
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        applySystemBarsAppearance(isDarkMode);
        applyPreferredHighRefreshRate();
    }

    private void applyPreferredHighRefreshRate() {
        Window window = getWindow();
        if (window == null) return;
        try {
            Display display = null;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                display = getDisplay();
            }
            if (display == null && getWindowManager() != null) {
                display = getWindowManager().getDefaultDisplay();
            }
            if (display == null) return;

            Display.Mode current = display.getMode();
            Display.Mode[] modes = display.getSupportedModes();
            float bestRate = Math.max(60f, display.getRefreshRate());
            int bestModeId = current != null ? current.getModeId() : 0;

            if (modes != null && modes.length > 0 && current != null) {
                int curW = current.getPhysicalWidth();
                int curH = current.getPhysicalHeight();
                for (Display.Mode m : modes) {
                    if (m.getPhysicalWidth() == curW && m.getPhysicalHeight() == curH) {
                        float r = m.getRefreshRate();
                        if (r >= 60f && r > bestRate) {
                            bestRate = r;
                            bestModeId = m.getModeId();
                        }
                    }
                }
            }

            WindowManager.LayoutParams lp = window.getAttributes();
            boolean changed = false;
            if (lp.preferredRefreshRate != bestRate) {
                lp.preferredRefreshRate = bestRate;
                changed = true;
            }
            if (bestModeId > 0 && lp.preferredDisplayModeId != bestModeId) {
                lp.preferredDisplayModeId = bestModeId;
                changed = true;
            }
            if (changed) {
                window.setAttributes(lp);
            }
        } catch (Exception e) {
            Log.d(TAG, "applyPreferredHighRefreshRate skipped: " + e.getMessage());
        }
    }

    private void applySystemBarsAppearance(boolean dark) {
        Window window = getWindow();
        if (window == null) return;
        View decor = window.getDecorView();
        decor.setBackgroundColor(dark ? Color.BLACK : 0xFFF2F2F7);

        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        if (!dark) {
            flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        decor.setSystemUiVisibility(flags);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int lightMask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(dark ? 0 : lightMask, lightMask);
            }
        }
    }

    private void pushSafeInsets() {
        if (!webReady || webView == null) return;
        float density = getResources().getDisplayMetrics().density;
        int topDp = Math.round(safeTopPx / Math.max(1f, density));
        int botDp = Math.round(safeBottomPx / Math.max(1f, density));
        String js = "window.__setSafeInsets && window.__setSafeInsets(" + topDp + "," + botDp + ");";
        mainHandler.post(() -> webView.evaluateJavascript(js, null));
    }

    private JSONObject buildFallbackStateJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("pcOnline", false);
            obj.put("pcIp", "");
            obj.put("pcName", "");
            obj.put("pcBaseUrl", "");
            obj.put("token", LiteDropServer.TOKEN);
            obj.put("manualPcIp", "");
            obj.put("lastPcIp", "");
            obj.put("localIps", new JSONArray(LiteDropServer.getLocalIps()));
            obj.put("dropPort", LiteDropServer.DROP_PORT);
            obj.put("hasAllFilesPerm", LiteDropMediaFs.hasAllFilesPermission());
            obj.put("notifAccessGranted", LiteDropNotifService.isNotificationAccessEnabled(this));
            obj.put("notifMirrorEnabled", LiteDropNotifService.isMirrorEnabled(this));
            obj.put("notifListenerConnected", LiteDropNotifService.isListenerConnected());
            obj.put("version", LiteDropServer.VERSION);
            obj.put("history", new JSONArray());
            obj.put("uploadTasks", new JSONArray());
            obj.put("downloadTasks", new JSONArray());
        } catch (Exception ignored) {}
        return obj;
    }

    private JSONObject getActiveStateJson() {
        LiteDropService svc = LiteDropService.getInstance();
        return svc != null ? svc.buildStateJson() : buildFallbackStateJson();
    }

    private void pushState() {
        if (!webReady || webView == null) return;
        String payload = getActiveStateJson().toString();
        mainHandler.post(() -> webView.evaluateJavascript("window.__onState && window.__onState(" + payload + ");", null));
    }

    private void pushUploadProgress(JSONObject progressObj) {
        if (!webReady || webView == null || progressObj == null) return;
        String json = progressObj.toString();
        mainHandler.post(() -> webView.evaluateJavascript("window.__onUploadProgress && window.__onUploadProgress(" + json + ");", null));
    }

    private void pushDownloadProgress(JSONObject progressObj) {
        if (!webReady || webView == null || progressObj == null) return;
        String json = progressObj.toString();
        String js = "if(window.__onDownloadProgress)window.__onDownloadProgress(" + json + ");"
                + "if(window.onDownloadProgress)window.onDownloadProgress(" + json + ");";
        mainHandler.post(() -> webView.evaluateJavascript(js, null));
    }

    private void pushToast(String msg) {
        if (!webReady || webView == null) return;
        String q = JSONObject.quote(msg);
        mainHandler.post(() -> webView.evaluateJavascript("window.__onToast && window.__onToast(" + q + ");", null));
    }

    private void handleIncomingIntent(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra("open_remote", false)) {
            if (webReady && webView != null) {
                mainHandler.post(() -> webView.evaluateJavascript("window.__openRemoteView && window.__openRemoteView();", null));
            } else {
                pendingOpenRemote = true;
            }
            return;
        }
        String action = intent.getAction();
        if (Intent.ACTION_VIEW.equals(action) && intent.getData() != null) {
            String raw = intent.getData().toString();
            if (raw.startsWith("litedrop://pair")) {
                mainHandler.postDelayed(() -> {
                    LiteDropService svc = LiteDropService.getInstance();
                    if (svc != null) {
                        svc.applyPairPayload(raw);
                    }
                }, 300);
                return;
            }
        }
        if (Intent.ACTION_SEND.equals(action)) {
            Uri stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (stream != null) {
                ArrayList<Uri> list = new ArrayList<>();
                list.add(stream);
                dispatchUrisToService(list);
            } else if (sharedText != null && !sharedText.trim().isEmpty()) {
                dispatchTextToService(sharedText, false, true);
            }
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> uris = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            if (uris != null && !uris.isEmpty()) {
                ArrayList<Uri> cleaned = new ArrayList<>();
                for (Uri u : uris) {
                    if (u != null) cleaned.add(u);
                }
                if (!cleaned.isEmpty()) {
                    dispatchUrisToService(cleaned);
                }
            }
        }
    }

    private void dispatchUrisToService(ArrayList<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        for (Uri u : uris) {
            try {
                getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (Exception ignored) {}
        }

        Intent svcIntent = new Intent(this, LiteDropService.class);
        svcIntent.setAction(LiteDropService.ACTION_ENQUEUE_URIS);
        svcIntent.putParcelableArrayListExtra(LiteDropService.EXTRA_URIS, uris);
        svcIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);

        ClipData clip = ClipData.newRawUri("litedrop_upload", uris.get(0));
        for (int i = 1; i < uris.size(); i++) {
            clip.addItem(new ClipData.Item(uris.get(i)));
        }
        svcIntent.setClipData(clip);
        startServiceSafely(svcIntent);
    }

    private void dispatchTextToService(String text, boolean openUrl, boolean fromShare) {
        if (text == null || text.trim().isEmpty()) return;
        LiteDropService svc = LiteDropService.getInstance();
        if (svc != null) {
            if (fromShare) {
                svc.enqueueSharedText(text);
            } else {
                svc.sendTextAsync(text, openUrl);
            }
            return;
        }
        Intent svcIntent = new Intent(this, LiteDropService.class);
        svcIntent.setAction(LiteDropService.ACTION_ENQUEUE_TEXT);
        svcIntent.putExtra(LiteDropService.EXTRA_TEXT, text);
        svcIntent.putExtra(LiteDropService.EXTRA_OPEN_URL, openUrl);
        svcIntent.putExtra(LiteDropService.EXTRA_FROM_SHARE, fromShare);
        startServiceSafely(svcIntent);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null) return;
        if (requestCode == REQ_PICK_MEDIA || requestCode == REQ_PICK_FILES) {
            ArrayList<Uri> picked = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) picked.add(u);
                }
            } else if (data.getData() != null) {
                picked.add(data.getData());
            }
            if (!picked.isEmpty()) {
                dispatchUrisToService(picked);
            }
        }
    }

    // ---- LiteDropService.UiCallback ----
    @Override
    public void onStateChanged() {
        pushState();
    }

    @Override
    public void onToast(String msg) {
        pushToast(msg);
    }

    @Override
    public void onUploadProgress(JSONObject progress) {
        pushUploadProgress(progress);
    }

    @Override
    public void onDownloadProgress(JSONObject progress) {
        pushDownloadProgress(progress);
    }

    public class LiteDropBridge {
        @JavascriptInterface
        public String getState() {
            return getActiveStateJson().toString();
        }

        @JavascriptInterface
        public String getPcBaseUrl() {
            LiteDropService svc = LiteDropService.getInstance();
            return svc != null ? svc.getPcBaseUrl() : "";
        }

        @JavascriptInterface
        public String getToken() {
            return LiteDropServer.TOKEN;
        }

        @JavascriptInterface
        public String getPcInfo() {
            JSONObject o = new JSONObject();
            try {
                LiteDropService svc = LiteDropService.getInstance();
                boolean online = svc != null && svc.isPcOnline();
                String ip = svc != null ? svc.getPcIp() : "";
                o.put("online", online);
                o.put("ip", ip);
                o.put("name", svc != null ? svc.getPcName() : "");
                o.put("baseUrl", svc != null ? svc.getPcBaseUrl() : "");
                o.put("token", LiteDropServer.TOKEN);
                o.put("port", LiteDropServer.DROP_PORT);
                o.put("udpPort", LiteDropServer.UDP_INPUT_PORT);
            } catch (Exception ignored) {}
            return o.toString();
        }

        @JavascriptInterface
        public boolean hasAllFilesPermission() {
            return LiteDropMediaFs.hasAllFilesPermission();
        }

        @JavascriptInterface
        public boolean isNotifAccessGranted() {
            return LiteDropNotifService.isNotificationAccessEnabled(MainActivity.this);
        }

        @JavascriptInterface
        public void openNotifAccessSettings() {
            mainHandler.post(() -> {
                try {
                    Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
                    startActivity(i);
                } catch (Exception e) {
                    pushToast("无法打开通知使用权设置页面");
                }
            });
        }

        @JavascriptInterface
        public boolean isNotifMirrorEnabled() {
            return LiteDropNotifService.isMirrorEnabled(MainActivity.this);
        }

        @JavascriptInterface
        public boolean isNotifListenerConnected() {
            return LiteDropNotifService.isListenerConnected();
        }

        @JavascriptInterface
        public void rebindNotifListener() {
            new Thread(() -> {
                if (!LiteDropNotifService.isNotificationAccessEnabled(MainActivity.this)) {
                    pushToast("请先在系统设置中开启通知使用权");
                    return;
                }
                LiteDropNotifService.ensureListenerBound(MainActivity.this, true);
                try { Thread.sleep(850L); } catch (InterruptedException ignored) {}
                pushState();
                if (LiteDropNotifService.isListenerConnected()) {
                    pushToast("通知监听已重新连接");
                } else {
                    pushToast("已请求系统重连，若仍未恢复请开关一次通知使用权");
                }
            }).start();
        }

        @JavascriptInterface
        public void sendTestNotifToPc() {
            new Thread(() -> {
                JSONObject res = LiteDropNotifService.sendTestNotification(MainActivity.this);
                boolean ok = res.optBoolean("ok", false);
                if (ok) {
                    pushToast("测试通知已发送到电脑，请看右上角弹窗");
                } else {
                    String err = res.optString("error", "发送失败");
                    pushToast("测试通知未弹出：" + err);
                }
                pushState();
            }).start();
        }

        @JavascriptInterface
        public void setNotifMirrorEnabled(boolean enabled) {
            LiteDropNotifService.setMirrorEnabled(MainActivity.this, enabled);
            if (enabled && LiteDropNotifService.isNotificationAccessEnabled(MainActivity.this)
                    && !LiteDropNotifService.isListenerConnected()) {
                LiteDropNotifService.ensureListenerBound(MainActivity.this, false);
                mainHandler.postDelayed(MainActivity.this::pushState, 800L);
            }
            pushState();
        }

        @JavascriptInterface
        public void requestAllFilesPermission() {
            mainHandler.post(() -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
                        i.setData(Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                        return;
                    } catch (Exception ignored) {}
                    try {
                        Intent i = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                        startActivity(i);
                    } catch (Exception e) {
                        pushToast("无法打开文件权限设置页面");
                    }
                } else {
                    pushToast("当前系统已具备全盘访问权限");
                }
            });
        }

        @JavascriptInterface
        public boolean openUrl(String url) {
            if (url == null) return false;
            String trimmed = url.trim();
            if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false;
            mainHandler.post(() -> {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(trimmed));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                } catch (Exception e) {
                    pushToast("无法打开链接：" + e.getMessage());
                }
            });
            return true;
        }

        @JavascriptInterface
        public void setDarkMode(boolean dark) {
            isDarkMode = dark;
            getSharedPreferences(PREFS_UI, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_DARK_MODE, dark)
                    .apply();
            mainHandler.post(() -> applySystemBarsAppearance(dark));
        }

        @JavascriptInterface
        public void setLandscapeFullscreen(boolean enable) {
            mainHandler.post(() -> applyLandscapeFullscreen(enable));
        }

        @JavascriptInterface
        public void scanNow() {
            LiteDropService svc = LiteDropService.getInstance();
            if (svc != null) svc.scanNow();
            pushToast("正在搜索电脑...");
        }

        @JavascriptInterface
        public boolean setManualPcIp(String ip) {
            LiteDropService svc = LiteDropService.getInstance();
            boolean ok = svc != null && svc.setManualPcIp(ip);
            pushState();
            return ok;
        }

        @JavascriptInterface
        public String applyPairPayload(String raw) {
            LiteDropService svc = LiteDropService.getInstance();
            if (svc == null) {
                return "{\"ok\":false,\"message\":\"后台服务未就绪\"}";
            }
            return svc.applyPairPayload(raw).toString();
        }

        @JavascriptInterface
        public void pickMedia() {
            mainHandler.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(i, REQ_PICK_MEDIA);
            });
        }

        @JavascriptInterface
        public void pickFiles() {
            mainHandler.post(() -> {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(i, REQ_PICK_FILES);
            });
        }

        @JavascriptInterface
        public boolean cancelUpload(String taskId) {
            LiteDropService svc = LiteDropService.getInstance();
            return svc != null && svc.cancelUpload(taskId);
        }

        @JavascriptInterface
        public void clearCompletedUploads() {
            LiteDropService svc = LiteDropService.getInstance();
            if (svc != null) svc.clearCompletedUploads();
        }

        @JavascriptInterface
        public void sendText(String text) {
            dispatchTextToService(text, false, false);
        }

        @JavascriptInterface
        public void sendTextWithOpen(String text, boolean openUrl) {
            dispatchTextToService(text, openUrl, false);
        }

        @JavascriptInterface
        public String downloadPcFile(String url, String name, String kind) {
            LiteDropService svc = LiteDropService.getInstance();
            if (svc == null) {
                pushToast("后台服务未就绪");
                return "";
            }
            return svc.downloadPcFile(url, name, kind);
        }

        @JavascriptInterface
        public boolean cancelDownload(String taskId) {
            LiteDropService svc = LiteDropService.getInstance();
            return svc != null && svc.cancelDownload(taskId);
        }

        @JavascriptInterface
        public boolean openLocalFile(String path, String mime) {
            if (path == null || path.trim().isEmpty()) {
                pushToast("文件路径无效");
                return false;
            }
            File f = new File(path);
            if (!f.exists()) {
                pushToast("文件不存在");
                return false;
            }
            final String resolvedMime = (mime != null && !mime.trim().isEmpty())
                    ? mime.trim()
                    : LiteDropServer.inferMimeStatic(f.getName());
            final boolean isApk = f.getName().toLowerCase(Locale.ROOT).endsWith(".apk")
                    || "application/vnd.android.package-archive".equals(resolvedMime);

            if (isApk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && !getPackageManager().canRequestPackageInstalls()) {
                mainHandler.post(() -> {
                    pushToast("请先开启「允许安装未知应用」权限");
                    try {
                        Intent permIntent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(permIntent);
                    } catch (Exception ignored) {}
                });
                return false;
            }

            mainHandler.post(() -> {
                try {
                    Uri contentUri = FileProvider.getUriForFile(MainActivity.this, FILE_PROVIDER_AUTH, f);
                    Intent viewIntent = new Intent(Intent.ACTION_VIEW);
                    viewIntent.setDataAndType(contentUri, isApk ? "application/vnd.android.package-archive" : resolvedMime);
                    viewIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(viewIntent);
                } catch (Exception e) {
                    Log.w(TAG, "openLocalFile failed: " + e.getMessage());
                    pushToast("找不到可打开此文件的应用");
                }
            });
            return true;
        }

        @JavascriptInterface
        public boolean sendUdpInput(String jsonPayload) {
            LiteDropService svc = LiteDropService.getInstance();
            return svc != null && svc.sendUdpInput(jsonPayload);
        }

        @JavascriptInterface
        public void haptic(int durationMs) {
            try {
                int ms = Math.max(8, Math.min(80, durationMs));
                Vibrator vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
                if (vib != null && vib.hasVibrator()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE));
                    } else {
                        vib.vibrate(ms);
                    }
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public String openArtemis(String ip) {
            JSONObject resp = new JSONObject();
            try {
                PackageManager pm = getPackageManager();
                List<String> preferred = Arrays.asList(
                        "com.classicoldsong.artemis",
                        "com.limelight.noir",
                        "com.limelight",
                        "com.limelight.root"
                );
                String foundPkg = "";
                for (String pkg : preferred) {
                    if (pm.getLaunchIntentForPackage(pkg) != null) {
                        foundPkg = pkg;
                        break;
                    }
                }
                if (foundPkg.isEmpty()) {
                    Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
                    mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
                    List<ResolveInfo> apps = pm.queryIntentActivities(mainIntent, 0);
                    for (ResolveInfo ri : apps) {
                        if (ri.activityInfo == null) continue;
                        String p = ri.activityInfo.packageName;
                        String low = p.toLowerCase(Locale.ROOT);
                        if (low.contains("artemis") || low.contains("moonlight") || low.contains("limelight")) {
                            foundPkg = p;
                            break;
                        }
                    }
                }

                if (!foundPkg.isEmpty()) {
                    final String launchPkg = foundPkg;
                    mainHandler.post(() -> {
                        try {
                            Intent launch = pm.getLaunchIntentForPackage(launchPkg);
                            if (launch != null) {
                                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                startActivity(launch);
                            }
                        } catch (Exception e) {
                            pushToast("启动 Artemis 失败：" + e.getMessage());
                        }
                    });
                    resp.put("ok", true);
                    resp.put("found", true);
                    resp.put("package", foundPkg);
                } else {
                    pushToast("未安装 Artemis 串流客户端，请先在手机「下载」目录安装");
                    resp.put("ok", false);
                    resp.put("found", false);
                    resp.put("package", "");
                }
            } catch (Exception e) {
                try {
                    resp.put("ok", false);
                    resp.put("found", false);
                    resp.put("error", e.getMessage());
                } catch (Exception ignored) {}
            }
            return resp.toString();
        }

        @JavascriptInterface
        public String getClipboard() {
            final String[] holder = {""};
            final Object lock = new Object();
            mainHandler.post(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                        CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(MainActivity.this);
                        if (cs != null) holder[0] = cs.toString();
                    }
                } catch (Exception ignored) {}
                synchronized (lock) { lock.notifyAll(); }
            });
            synchronized (lock) {
                try { lock.wait(800); } catch (InterruptedException ignored) {}
            }
            return holder[0];
        }

        @JavascriptInterface
        public void copyText(String text) {
            mainHandler.post(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("LiteDrop", text));
                    pushToast("已复制");
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void clearHistory() {
            LiteDropService svc = LiteDropService.getInstance();
            if (svc != null) svc.clearHistory();
        }
    }
}
