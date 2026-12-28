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

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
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

    private final ExecutorService pushExecutor = Executors.newSingleThreadExecutor();
    private final Object dedupLock = new Object();
    private String lastDedupKey = "";
    private long lastDedupTs = 0L;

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
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        if (!isMirrorEnabled(this)) return;

        String pkg = sbn.getPackageName();
        if (TextUtils.isEmpty(pkg) || SKIP_PACKAGES.contains(pkg)) return;

        Notification n = sbn.getNotification();
        if (n == null) return;

        // Skip ongoing / foreground services / group summaries
        if (sbn.isOngoing()) return;
        int flags = n.flags;
        if ((flags & Notification.FLAG_ONGOING_EVENT) != 0) return;
        if ((flags & Notification.FLAG_FOREGROUND_SERVICE) != 0) return;
        if ((flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        if ((flags & Notification.FLAG_LOCAL_ONLY) != 0 && !PRIORITY_SOCIAL_SMS_PACKAGES.contains(pkg)) return;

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
        CharSequence textCs = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (TextUtils.isEmpty(textCs)) {
            textCs = extras.getCharSequence(Notification.EXTRA_TEXT);
        }
        String title = titleCs != null ? titleCs.toString().trim() : "";
        String text = textCs != null ? textCs.toString().trim() : "";
        if (title.isEmpty() && text.isEmpty()) return;

        String code = extractVerificationCode(title, text);
        boolean isPriorityApp = PRIORITY_SOCIAL_SMS_PACKAGES.contains(pkg)
                || Notification.CATEGORY_MESSAGE.equals(category)
                || Notification.CATEGORY_CALL.equals(category)
                || Notification.CATEGORY_EMAIL.equals(category)
                || Notification.CATEGORY_ALARM.equals(category);

        // Check importance / priority (unless verification code detected)
        if (code.isEmpty()) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                try {
                    RankingMap map = getCurrentRanking();
                    if (map != null) {
                        Ranking ranking = new Ranking();
                        if (map.getRanking(sbn.getKey(), ranking)) {
                            if (ranking.getImportance() < NotificationManager.IMPORTANCE_DEFAULT && !isPriorityApp) {
                                return;
                            }
                        }
                    }
                } catch (Exception ignored) {}
            } else {
                //noinspection deprecation
                if (n.priority < Notification.PRIORITY_DEFAULT && !isPriorityApp) {
                    return;
                }
            }

            // Smart ad / promo filter for non-messaging apps
            if (!isPriorityApp) {
                String combined = title + " " + text;
                if (AD_KEYWORD_PATTERN.matcher(combined).find()) {
                    return;
                }
            }
        }

        // Deduplicate rapid identical notifications within 3 seconds
        long now = System.currentTimeMillis();
        String dedupKey = pkg + "|" + title + "|" + text;
        synchronized (dedupLock) {
            if (dedupKey.equals(lastDedupKey) && (now - lastDedupTs) < 3000L) {
                return;
            }
            lastDedupKey = dedupKey;
            lastDedupTs = now;
        }

        String appName = resolveAppName(pkg);
        long postTs = sbn.getPostTime() > 0 ? sbn.getPostTime() : now;

        pushExecutor.execute(() -> postToPc(pkg, appName, title, text, code, postTs));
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

    private String resolvePcBaseUrl() {
        LiteDropService svc = LiteDropService.getInstance();
        if (svc != null) {
            String base = svc.getPcBaseUrl();
            if (!TextUtils.isEmpty(base)) return base;
        }
        try {
            SharedPreferences sp = getSharedPreferences("litedrop_prefs", Context.MODE_PRIVATE);
            String manual = sp.getString("manual_pc_ip", "");
            if (!TextUtils.isEmpty(manual)) {
                return "http://" + manual.trim() + ":" + LiteDropServer.DROP_PORT;
            }
            String last = sp.getString("last_pc_ip", "");
            if (!TextUtils.isEmpty(last)) {
                return "http://" + last.trim() + ":" + LiteDropServer.DROP_PORT;
            }
        } catch (Exception ignored) {}
        return "";
    }

    private void postToPc(String pkg, String appName, String title, String text, String code, long ts) {
        String base = resolvePcBaseUrl();
        if (TextUtils.isEmpty(base)) return;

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
            if (status != 200) {
                Log.w(TAG, String.format(Locale.ROOT, "notify push status=%d pkg=%s", status, pkg));
            }
        } catch (Exception e) {
            Log.d(TAG, "notify push skipped: " + e.getMessage());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        pushExecutor.shutdownNow();
    }
}
