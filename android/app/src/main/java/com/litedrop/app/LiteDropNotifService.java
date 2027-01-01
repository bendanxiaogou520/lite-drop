package com.litedrop.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * LiteDrop 2.1 Smart Phone Notification Mirror Service.
 * Captures important notifications (WeChat/QQ/SMS/Office/System), filters out
 * ongoing media players, download progress bars, foreground services and low-priority ads,
 * extracts 4~8 digit SMS verification codes, and forwards to PC /api/notify/push.
 */
public class LiteDropNotifService extends NotificationListenerService {

    private static final String TAG = "LiteDropNotifService";
    private static final String PREFS_NOTIF = "litedrop_notif_prefs";
    private static final String KEY_MIRROR_ENABLED = "notif_mirror_enabled";

    private static final Set<String> SKIP_PACKAGES = new HashSet<>(Arrays.asList(
            "com.litedrop.app",
            "com.android.systemui",
            "com.android.providers.downloads",
            "com.android.providers.downloads.ui",
            "com.android.vending",
            "com.netease.cloudmusic",
            "com.tencent.qqmusic",
            "com.kugou.android",
            "com.kuwo.player",
            "com.spotify.music",
            "com.apple.android.music",
            "com.miui.player",
            "com.android.bbkmusic"
    ));

    private static final Set<String> PRIORITY_SOCIAL_SMS_PACKAGES = new HashSet<>(Arrays.asList(
            "com.tencent.mm",
            "com.tencent.mobileqq",
            "com.tencent.tim",
            "com.tencent.wework",
            "com.alibaba.android.rimet",
            "com.ss.android.lark",
            "com.android.mms",
            "com.vivo.message",
            "com.google.android.apps.messaging",
            "com.android.messaging",
            "com.android.dialer",
            "com.android.incallui",
            "com.eg.android.AlipayGphone",
            "com.taobao.taobao",
            "com.jingdong.app.mall",
            "com.sankuai.meituan",
            "me.ele",
            "com.netease.mail",
            "com.tencent.androidqqmail",
            "com.microsoft.office.outlook",
            "com.google.android.gm"
    ));

    private static final Pattern CODE_CONTEXT_PATTERN = Pattern.compile(
            "(验证码|校验码|动态码|安全码|确认码|动态密码|登录码|认证码|随机码|口令|verification|verify|passcode|otp|code|pin)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CODE_NEAR_PATTERN = Pattern.compile(
            "(?:验证码|校验码|动态码|安全码|确认码|动态密码|登录码|认证码|随机码|code|otp|pin)[\\s:：为是\\-\\[【(（]*([0-9]{4,8})(?!\\d)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern CODE_ANY_PATTERN = Pattern.compile("(?<!\\d)(\\d{4,8})(?!\\d)");

    private static final Pattern AD_KEYWORD_PATTERN = Pattern.compile(
            "(限时特惠|满减|领券|立减|秒杀|特价|折起|优惠券|免费领|签到领|新人专享|猜你喜欢|为你推荐|火爆开抢|大促)"
    );

    private static volatile boolean listenerConnected = false;
    private static volatile long lastConnectedAt = 0L;
    private static volatile long lastRebindAttemptAt = 0L;
    private static volatile LiteDropNotifService activeInstance = null;

    private final ExecutorService pushExecutor = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0L, java.util.concurrent.TimeUnit.MILLISECONDS,
            new java.util.concurrent.ArrayBlockingQueue<>(32),
            new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy()
    );
    private final Object dedupLock = new Object();
    private String lastDedupKey = "";
    private long lastDedupTs = 0L;
    private final Map<String, Long> lastNonSummaryTsByPkg = new HashMap<>();

    public static boolean isListenerConnected() {
        return listenerConnected && activeInstance != null;
    }

    public static long getLastConnectedAt() {
        return lastConnectedAt;
    }

    public static boolean ensureListenerBound(Context ctx, boolean forceToggleFallback) {
        if (ctx == null) return false;
        Context appCtx = ctx.getApplicationContext();
        if (!isNotificationAccessEnabled(appCtx)) return false;
        if (isListenerConnected()) return true;

        long now = System.currentTimeMillis();
        long minInterval = forceToggleFallback ? 2500L : 15000L;
        if ((now - lastRebindAttemptAt) < minInterval) {
            return false;
        }
        lastRebindAttemptAt = now;

        ComponentName cn = new ComponentName(appCtx, LiteDropNotifService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                NotificationListenerService.requestRebind(cn);
                Log.i(TAG, "requestRebind sent for LiteDropNotifService");
            }
        } catch (Exception e) {
            Log.w(TAG, "requestRebind failed: " + e.getMessage());
        }

        if (forceToggleFallback) {
            try {
                PackageManager pm = appCtx.getPackageManager();
                pm.setComponentEnabledSetting(
                        cn,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                );
                pm.setComponentEnabledSetting(
                        cn,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                );
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    NotificationListenerService.requestRebind(cn);
                }
                Log.i(TAG, "component toggle + requestRebind fallback executed");
            } catch (Exception e) {
                Log.w(TAG, "component toggle fallback failed: " + e.getMessage());
            }
        }
        return true;
    }

    public static boolean isNotificationAccessEnabled(Context ctx) {
        if (ctx == null) return false;
        try {
            String flat = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
            if (TextUtils.isEmpty(flat)) return false;
            String myPkg = ctx.getPackageName();
            String myCls = LiteDropNotifService.class.getName();
            for (String item : flat.split(":")) {
                ComponentName cn = ComponentName.unflattenFromString(item);
                if (cn != null && myPkg.equals(cn.getPackageName()) && myCls.equals(cn.getClassName())) {
                    return true;
                }
                if (item.contains(myPkg)) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    public static boolean isMirrorEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getSharedPreferences(PREFS_NOTIF, Context.MODE_PRIVATE)
                .getBoolean(KEY_MIRROR_ENABLED, true);
    }

    public static void setMirrorEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        ctx.getSharedPreferences(PREFS_NOTIF, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_MIRROR_ENABLED, enabled)
                .apply();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "LiteDropNotifService onCreate — ensuring LiteDropEngine if seamless bg enabled");
        LiteDropEngine.getInstance(this).ensureRunningIfEnabled();
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        activeInstance = this;
        listenerConnected = true;
        lastConnectedAt = System.currentTimeMillis();
        Log.i(TAG, "LiteDropNotifService connected to system NotificationManager");
        LiteDropEngine.getInstance(this).ensureRunningIfEnabled();
        LiteDropService.notifyStateChangedFromNotifService();
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        listenerConnected = false;
        if (activeInstance == this) {
            activeInstance = null;
        }
        Log.w(TAG, "LiteDropNotifService disconnected from system NotificationManager");
        LiteDropService.notifyStateChangedFromNotifService();
        if (isNotificationAccessEnabled(this) && isMirrorEnabled(this)) {
            ensureListenerBound(this, false);
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        activeInstance = this;
        if (!listenerConnected) {
            listenerConnected = true;
            lastConnectedAt = System.currentTimeMillis();
            LiteDropService.notifyStateChangedFromNotifService();
        }
        if (!isMirrorEnabled(this)) return;

        String pkg = sbn.getPackageName();
        if (TextUtils.isEmpty(pkg) || SKIP_PACKAGES.contains(pkg)) return;

        Notification n = sbn.getNotification();
        if (n == null) return;

        // Skip ongoing / foreground services; allow group summaries for all non-skipped apps
        // when no non-summary child notification was just pushed for the same package.
        if (sbn.isOngoing()) return;
        int flags = n.flags;
        if ((flags & Notification.FLAG_ONGOING_EVENT) != 0) return;
        if ((flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) return;
        boolean isGroupSummary = (flags & Notification.FLAG_GROUP_SUMMARY) != 0;

        // Skip media playback & progress bar notifications
        String category = n.category;
        if (Notification.CATEGORY_TRANSPORT.equals(category)
                || Notification.CATEGORY_PROGRESS.equals(category)
                || Notification.CATEGORY_SERVICE.equals(category)) {
            return;
        }

        Bundle extras = n.extras;
        if (extras == null) return;
        int progMax = extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0);
        boolean progIndet = extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
        if (progMax > 0 || progIndet) return;

        CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
        if (TextUtils.isEmpty(titleCs)) {
            titleCs = extras.getCharSequence(Notification.EXTRA_TITLE_BIG);
        }
        CharSequence textCs = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (TextUtils.isEmpty(textCs)) {
            textCs = extras.getCharSequence(Notification.EXTRA_TEXT);
        }
        if (TextUtils.isEmpty(textCs)) {
            CharSequence[] lines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null) {
                for (int i = lines.length - 1; i >= 0; i--) {
                    CharSequence line = lines[i];
                    if (line != null && !line.toString().trim().isEmpty()) {
                        textCs = line;
                        break;
                    }
                }
            }
        }
        if (TextUtils.isEmpty(textCs) && !TextUtils.isEmpty(n.tickerText)) {
            textCs = n.tickerText;
        }
        String title = titleCs != null ? titleCs.toString().trim() : "";
        String text = textCs != null ? textCs.toString().trim() : "";
        if (title.isEmpty() && text.isEmpty()) return;

        String code = extractVerificationCode(title, text);
        // 放宽推送：保留音乐/下载/常驻过滤，其余所有 App 的普通通知全部推送给电脑，由托盘右键黑名单按需屏蔽

        // Deduplicate rapid identical notifications within 3 seconds, and suppress
        // priority-app group summary if a non-summary child notification was just pushed (< 1500ms).
        long now = System.currentTimeMillis();
        String dedupKey = pkg + "|" + title + "|" + text;
        synchronized (dedupLock) {
            if (isGroupSummary) {
                Long lastNonSum = lastNonSummaryTsByPkg.get(pkg);
                if (lastNonSum != null && (now - lastNonSum) < 1500L) {
                    return;
                }
            }
            if (dedupKey.equals(lastDedupKey) && (now - lastDedupTs) < 3000L) {
                return;
            }
            lastDedupKey = dedupKey;
            lastDedupTs = now;
            if (!isGroupSummary) {
                lastNonSummaryTsByPkg.put(pkg, now);
            }
        }

        String appName = resolveAppName(pkg);
        long postTs = sbn.getPostTime() > 0 ? sbn.getPostTime() : now;

        if (!pushExecutor.isShutdown()) {
            try {
                pushExecutor.execute(() -> postToPc(pkg, appName, title, text, code, postTs));
            } catch (java.util.concurrent.RejectedExecutionException ignored) {}
        }
    }

    static String extractVerificationCode(String title, String text) {
        String combined = ((title != null ? title : "") + " " + (text != null ? text : "")).trim();
        if (combined.isEmpty()) return "";
        if (!CODE_CONTEXT_PATTERN.matcher(combined).find()) return "";

        Matcher near = CODE_NEAR_PATTERN.matcher(combined);
        if (near.find()) {
            return near.group(1);
        }
        Matcher any = CODE_ANY_PATTERN.matcher(combined);
        if (any.find()) {
            return any.group(1);
        }
        return "";
    }

    private String resolveAppName(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence label = pm.getApplicationLabel(ai);
            if (!TextUtils.isEmpty(label)) {
                return label.toString().trim();
            }
        } catch (Exception ignored) {}
        return pkg;
    }

    private static String resolvePcBaseUrlStatic(Context ctx) {
        LiteDropEngine eng = LiteDropEngine.peekInstance();
        if (eng != null) {
            String base = eng.getPcBaseUrl();
            if (!TextUtils.isEmpty(base)) return base;
        }
        LiteDropService svc = LiteDropService.getInstance();
        if (svc != null) {
            String base = svc.getPcBaseUrl();
            if (!TextUtils.isEmpty(base)) return base;
        }
        if (ctx != null) {
            try {
                SharedPreferences sp = ctx.getSharedPreferences("litedrop_prefs", Context.MODE_PRIVATE);
                String manual = sp.getString("manual_pc_ip", "");
                if (!TextUtils.isEmpty(manual)) {
                    return "http://" + manual.trim() + ":" + LiteDropServer.DROP_PORT;
                }
                String last = sp.getString("last_pc_ip", "");
                if (!TextUtils.isEmpty(last)) {
                    return "http://" + last.trim() + ":" + LiteDropServer.DROP_PORT;
                }
            } catch (Exception ignored) {}
        }
        return "";
    }

    private String resolvePcBaseUrl() {
        return resolvePcBaseUrlStatic(this);
    }

    public static JSONObject sendTestNotification(Context ctx) {
        JSONObject result = new JSONObject();
        try {
            boolean granted = isNotificationAccessEnabled(ctx);
            boolean enabled = isMirrorEnabled(ctx);
            boolean connected = isListenerConnected();
            result.put("notifAccessGranted", granted);
            result.put("notifMirrorEnabled", enabled);
            result.put("notifListenerConnected", connected);

            String base = resolvePcBaseUrlStatic(ctx);
            result.put("pcBaseUrl", base);
            if (TextUtils.isEmpty(base)) {
                result.put("ok", false);
                result.put("error", "未发现电脑端地址，请确认手机与电脑在同一网络");
                return result;
            }

            JSONObject pushRes = postPayloadToPc(
                    base,
                    "com.litedrop.test",
                    "轻传测试",
                    "手机通知镜像正常",
                    "电脑已成功收到来自手机的测试通知，测试验证码 520131",
                    "520131",
                    System.currentTimeMillis()
            );
            boolean ok = pushRes.optBoolean("ok", false);
            boolean forwarded = pushRes.optBoolean("forwarded", false);
            boolean suppressed = pushRes.optBoolean("suppressed", false);
            result.put("ok", ok && forwarded);
            result.put("forwarded", forwarded);
            result.put("suppressed", suppressed);
            if (pushRes.has("reason")) result.put("reason", pushRes.optString("reason", ""));
            if (pushRes.has("error")) result.put("error", pushRes.optString("error", ""));
            if (!result.has("error") && !forwarded) {
                if (suppressed) {
                    result.put("error", "电脑端已静音或屏蔽测试通知");
                } else {
                    result.put("error", "电脑托盘未弹出通知");
                }
            }
        } catch (Exception e) {
            try {
                result.put("ok", false);
                result.put("error", e.getMessage() != null ? e.getMessage() : "测试发送失败");
            } catch (Exception ignored) {}
        }
        return result;
    }

    private static JSONObject postPayloadToPc(String base, String pkg, String appName, String title, String text, String code, long ts) {
        JSONObject out = new JSONObject();
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            body.put("pkg", pkg);
            body.put("appName", appName);
            body.put("title", title);
            body.put("text", text);
            body.put("code", code);
            body.put("ts", ts);

            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            URL url = new URL(base + "/api/notify/push");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(3000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("X-LiteDrop-Token", LiteDropServer.TOKEN);
            conn.setFixedLengthStreamingMode(bytes.length);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }
            int status = conn.getResponseCode();
            String respText = "";
            try (InputStream is = status >= 200 && status < 400 ? conn.getInputStream() : conn.getErrorStream()) {
                if (is != null) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] buf = new byte[1024];
                    int n;
                    while ((n = is.read(buf)) != -1) {
                        baos.write(buf, 0, n);
                    }
                    respText = baos.toString("UTF-8");
                }
            }
            if (status == 200 && !TextUtils.isEmpty(respText)) {
                return new JSONObject(respText);
            }
            out.put("ok", false);
            out.put("status", status);
            out.put("error", "HTTP " + status);
            if (status != 200) {
                Log.w(TAG, String.format(Locale.ROOT, "notify push status=%d pkg=%s", status, pkg));
            }
        } catch (Exception e) {
            Log.d(TAG, "notify push skipped: " + e.getMessage());
            try {
                out.put("ok", false);
                out.put("error", e.getMessage() != null ? e.getMessage() : "network_error");
            } catch (Exception ignored) {}
        } finally {
            if (conn != null) conn.disconnect();
        }
        return out;
    }

    private void postToPc(String pkg, String appName, String title, String text, String code, long ts) {
        if (System.currentTimeMillis() - ts > 30_000L) return;
        String base = resolvePcBaseUrl();
        if (TextUtils.isEmpty(base)) return;
        postPayloadToPc(base, pkg, appName, title, text, code, ts);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        listenerConnected = false;
        if (activeInstance == this) {
            activeInstance = null;
        }
        LiteDropService.notifyStateChangedFromNotifService();
        pushExecutor.shutdownNow();
    }
}
