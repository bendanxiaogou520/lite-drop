package com.litedrop.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * LiteDrop 2.5 Process-level Shared Engine.
 * Decouples LiteDropServer (LAN HTTP/UDP, battery telemetry, file/media browsing, receiving)
 * from LiteDropService (on-demand foreground transfer executor), so it can run silently inside
 * the system-managed NotificationListenerService process without a persistent notification bar.
 */
public class LiteDropEngine implements LiteDropServer.Listener {

    private static final String TAG = "LiteDropEngine";
    private static final String PREFS_ENGINE = "litedrop_prefs";
    private static final String KEY_SEAMLESS_BG = "seamless_bg_enabled";
    private static final String PREFS_HIST = "litedrop_history";
    private static final String RECEIVE_CHANNEL_ID = "litedrop_receive_channel";
    private static final int RECEIVE_NOTIF_BASE_ID = 53400;

    public interface EngineCallback {
        void onEngineStateChanged();
        void onEngineToast(String msg);
        void onEnginePcOnline(String pcIp, String pcName);
    }

    private static volatile LiteDropEngine instance;

    private final Context appContext;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService pairPool = Executors.newSingleThreadExecutor();
    private final Object serverLock = new Object();
    private final List<JSONObject> historyList = new ArrayList<>();

    private volatile LiteDropServer server;
    private volatile EngineCallback uiCallback;
    private volatile EngineCallback serviceCallback;
    private volatile boolean activityInForeground = false;
    private int receiveNotifSeq = 0;

    private LiteDropEngine(Context ctx) {
        this.appContext = ctx.getApplicationContext();
        loadHistory();
        ensureReceiveNotificationChannel();
    }

    public static LiteDropEngine getInstance(Context ctx) {
        if (instance == null) {
            synchronized (LiteDropEngine.class) {
                if (instance == null) {
                    instance = new LiteDropEngine(ctx);
                }
            }
        }
        return instance;
    }

    public static LiteDropEngine peekInstance() {
        return instance;
    }

    public static boolean isSeamlessBgEnabled(Context ctx) {
        if (ctx == null) return true;
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS_ENGINE, Context.MODE_PRIVATE)
                .getBoolean(KEY_SEAMLESS_BG, true);
    }

    public static void setSeamlessBgEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        app.getSharedPreferences(PREFS_ENGINE, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SEAMLESS_BG, enabled)
                .apply();

        LiteDropEngine eng = getInstance(app);
        if (enabled) {
            eng.ensureRunning();
            if (LiteDropNotifService.isNotificationAccessEnabled(app)) {
                LiteDropNotifService.ensureListenerBound(app, false);
            }
        } else {
            if (!eng.activityInForeground && !LiteDropService.hasActiveTransfers()) {
                eng.stopServer();
            }
        }
        eng.notifyStateChanged();
    }

    public static boolean isBatteryOptimizationIgnored(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true;
        try {
            PowerManager pm = (PowerManager) ctx.getApplicationContext().getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(ctx.getPackageName());
        } catch (Exception ignored) {
            return false;
        }
    }

    public void setUiCallback(EngineCallback cb) {
        this.uiCallback = cb;
    }

    public void setServiceCallback(EngineCallback cb) {
        this.serviceCallback = cb;
    }

    public void setActivityInForeground(boolean inForeground) {
        this.activityInForeground = inForeground;
        if (inForeground) {
            ensureRunning();
        } else if (!isSeamlessBgEnabled(appContext) && !LiteDropService.hasActiveTransfers()) {
            stopServer();
        }
    }

    public void ensureRunning() {
        synchronized (serverLock) {
            if (server == null) {
                Log.i(TAG, "Starting LiteDropServer inside LiteDropEngine");
                server = new LiteDropServer(appContext, this);
                server.start();
            }
        }
        notifyStateChanged();
    }

    public void ensureRunningIfEnabled() {
        if (isSeamlessBgEnabled(appContext)) {
            ensureRunning();
        }
    }

    public void stopServer() {
        synchronized (serverLock) {
            if (server != null) {
                Log.i(TAG, "Stopping LiteDropServer inside LiteDropEngine");
                try {
                    server.stop();
                } catch (Exception ignored) {}
                server = null;
            }
        }
        notifyStateChanged();
    }

    public boolean isRunning() {
        return server != null;
    }

    public boolean isPowerSleepMode() {
        LiteDropServer s = server;
        return s != null && s.isPowerSleepMode();
    }

    public boolean isPcOnline() {
        LiteDropServer s = server;
        return s != null && s.isPcOnline();
    }

    public String getPcIp() {
        LiteDropServer s = server;
        return s != null ? s.getPcIp() : "";
    }

    public String getPcName() {
        LiteDropServer s = server;
        return s != null ? s.getPcName() : "";
    }

    public String getManualPcIp() {
        LiteDropServer s = server;
        if (s != null) return s.getManualPcIp();
        return appContext.getSharedPreferences(PREFS_ENGINE, Context.MODE_PRIVATE)
                .getString("manual_pc_ip", "");
    }

    public String getLastPcIp() {
        LiteDropServer s = server;
        if (s != null) return s.getLastPcIp();
        return appContext.getSharedPreferences(PREFS_ENGINE, Context.MODE_PRIVATE)
                .getString("last_pc_ip", "");
    }

    public String getPcBaseUrl() {
        String ip = getPcIp();
        if (ip == null || ip.isEmpty()) ip = getManualPcIp();
        if (ip == null || ip.isEmpty()) ip = getLastPcIp();
        if (ip == null || ip.isEmpty()) return "";
        return "http://" + ip + ":" + LiteDropServer.DROP_PORT;
    }

    public boolean setManualPcIp(String ip) {
        ensureRunning();
        LiteDropServer s = server;
        boolean ok = s != null && s.setManualPcIp(ip);
        notifyStateChanged();
        return ok;
    }

    public void scanNow() {
        ensureRunning();
        LiteDropServer s = server;
        if (s != null) s.scanNow();
    }

    public boolean sendUdpInput(String jsonPayload) {
        LiteDropServer s = server;
        return s != null && s.sendUdpInput(jsonPayload);
    }

    public JSONObject applyPairPayload(String raw) {
        JSONObject res = new JSONObject();
        try {
            if (raw == null || raw.trim().isEmpty()) {
                res.put("ok", false);
                res.put("message", "配对内容为空");
                return res;
            }
            String s = raw.trim();
            List<String> ips = new ArrayList<>();
            int port = LiteDropServer.DROP_PORT;

            if (s.startsWith("litedrop://")) {
                Uri uri = Uri.parse(s);
                String ipsParam = uri.getQueryParameter("ips");
                if (ipsParam != null && !ipsParam.isEmpty()) {
                    for (String part : ipsParam.split(",")) {
                        String p = part.trim();
                        if (!p.isEmpty() && !ips.contains(p)) ips.add(p);
                    }
                }
                String singleIp = uri.getQueryParameter("ip");
                if (singleIp != null && !singleIp.trim().isEmpty() && !ips.contains(singleIp.trim())) {
                    ips.add(singleIp.trim());
                }
                String tailIp = uri.getQueryParameter("tailscaleIp");
                if (tailIp != null && !tailIp.trim().isEmpty() && !ips.contains(tailIp.trim())) {
                    ips.add(tailIp.trim());
                }
                String portParam = uri.getQueryParameter("port");
                if (portParam != null) {
                    try { port = Integer.parseInt(portParam.trim()); } catch (Exception ignored) {}
                }
            } else {
                for (String part : s.split("[,\\s]+")) {
                    String clean = part.trim().replaceFirst("^https?://", "").split(":")[0];
                    if (clean.matches("^(\\d{1,3}\\.){3}\\d{1,3}$") && !ips.contains(clean)) {
                        ips.add(clean);
                    }
                }
            }

            if (ips.isEmpty()) {
                res.put("ok", false);
                res.put("message", "未识别到有效 IP 地址");
                return res;
            }

            res.put("ok", true);
            res.put("ips", new JSONArray(ips));
            res.put("port", port);
            res.put("message", "正在测速连接 " + ips.size() + " 个地址...");

            ensureRunning();
            final List<String> probeList = ips;
            pairPool.execute(() -> {
                LiteDropServer srv = server;
                String winner = srv != null ? srv.probeAndSavePairIps(probeList) : "";
                if (!winner.isEmpty()) {
                    emitToast("配对成功：" + winner);
                } else {
                    emitToast("已保存配对地址，等待电脑上线");
                }
                notifyStateChanged();
            });
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("message", "解析配对码失败：" + e.getMessage());
            } catch (Exception ignored) {}
        }
        return res;
    }

    // ---- History Persistence ----
    private void loadHistory() {
        try {
            SharedPreferences sp = appContext.getSharedPreferences(PREFS_HIST, Context.MODE_PRIVATE);
            String raw = sp.getString("items", "[]");
            JSONArray arr = new JSONArray(raw);
            synchronized (historyList) {
                historyList.clear();
                for (int i = 0; i < arr.length() && i < 50; i++) {
                    historyList.add(arr.getJSONObject(i));
                }
            }
        } catch (Exception ignored) {}
    }

    private void saveHistory() {
        try {
            JSONArray arr = new JSONArray();
            synchronized (historyList) {
                for (int i = 0; i < historyList.size() && i < 50; i++) {
                    arr.put(historyList.get(i));
                }
            }
            appContext.getSharedPreferences(PREFS_HIST, Context.MODE_PRIVATE)
                    .edit()
                    .putString("items", arr.toString())
                    .apply();
        } catch (Exception ignored) {}
    }

    public void addHistoryEntry(String dir, String kind, String name, long size, String text, String locationLabel) {
        try {
            JSONObject obj = new JSONObject();
            obj.put("id", UUID.randomUUID().toString());
            obj.put("ts", System.currentTimeMillis());
            obj.put("dir", dir);
            obj.put("kind", kind);
            obj.put("name", name);
            obj.put("size", size);
            if (text != null) obj.put("text", text);
            obj.put("locationLabel", locationLabel);
            synchronized (historyList) {
                historyList.add(0, obj);
                while (historyList.size() > 50) {
                    historyList.remove(historyList.size() - 1);
                }
            }
            saveHistory();
            notifyStateChanged();
        } catch (Exception ignored) {}
    }

    public void clearHistory() {
        synchronized (historyList) {
            historyList.clear();
        }
        saveHistory();
        notifyStateChanged();
    }

    public JSONArray getHistoryJsonArray() {
        JSONArray arr = new JSONArray();
        synchronized (historyList) {
            for (JSONObject item : historyList) arr.put(item);
        }
        return arr;
    }

    public JSONObject buildStateJson(JSONArray uploadTasks, JSONArray downloadTasks) {
        JSONObject obj = new JSONObject();
        try {
            boolean online = isPcOnline();
            String activeIp = online ? getPcIp() : "";
            obj.put("pcOnline", online);
            obj.put("pcIp", activeIp);
            obj.put("pcName", online ? getPcName() : "");
            obj.put("pcBaseUrl", getPcBaseUrl());
            obj.put("token", LiteDropServer.TOKEN);
            obj.put("manualPcIp", getManualPcIp());
            obj.put("lastPcIp", getLastPcIp());
            obj.put("localIps", new JSONArray(LiteDropServer.getLocalIps()));
            obj.put("dropPort", LiteDropServer.DROP_PORT);
            obj.put("hasAllFilesPerm", LiteDropMediaFs.hasAllFilesPermission());
            obj.put("notifAccessGranted", LiteDropNotifService.isNotificationAccessEnabled(appContext));
            obj.put("notifMirrorEnabled", LiteDropNotifService.isMirrorEnabled(appContext));
            obj.put("notifListenerConnected", LiteDropNotifService.isListenerConnected());
            obj.put("seamlessBgEnabled", isSeamlessBgEnabled(appContext));
            obj.put("batteryOptIgnored", isBatteryOptimizationIgnored(appContext));
            obj.put("engineRunning", isRunning());
            obj.put("powerSleepMode", isPowerSleepMode());
            obj.put("version", LiteDropServer.VERSION);
            obj.put("history", getHistoryJsonArray());
            obj.put("uploadTasks", uploadTasks != null ? uploadTasks : new JSONArray());
            obj.put("downloadTasks", downloadTasks != null ? downloadTasks : new JSONArray());
        } catch (Exception ignored) {}
        return obj;
    }

    // ---- Ephemeral Receive Notification (dismissible, never persistent) ----
    private void ensureReceiveNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) appContext.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(RECEIVE_CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        RECEIVE_CHANNEL_ID,
                        "LiteDrop 收到文件与文字提醒",
                        NotificationManager.IMPORTANCE_DEFAULT
                );
                ch.setDescription("收到电脑发来的文件或文字时弹出的临时提示，可随时划掉");
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void showIncomingHintNotification(String title, String contentText) {
        if (activityInForeground) return;
        try {
            NotificationManager nm = (NotificationManager) appContext.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Intent openIntent = new Intent(appContext, MainActivity.class);
            openIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent openPi = PendingIntent.getActivity(
                    appContext,
                    100 + (receiveNotifSeq % 10),
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );

            Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    ? new Notification.Builder(appContext, RECEIVE_CHANNEL_ID)
                    : new Notification.Builder(appContext);

            b.setContentTitle(title)
                    .setContentText(contentText)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setAutoCancel(true)
                    .setOngoing(false)
                    .setContentIntent(openPi);

            int id = RECEIVE_NOTIF_BASE_ID + (receiveNotifSeq++ % 6);
            nm.notify(id, b.build());
        } catch (Exception e) {
            Log.d(TAG, "showIncomingHintNotification skipped: " + e.getMessage());
        }
    }

    public void notifyStateChanged() {
        EngineCallback ucb = uiCallback;
        if (ucb != null) ucb.onEngineStateChanged();
        EngineCallback scb = serviceCallback;
        if (scb != null) scb.onEngineStateChanged();
    }

    public void emitToast(String msg) {
        EngineCallback ucb = uiCallback;
        if (ucb != null) ucb.onEngineToast(msg);
    }

    // ---- LiteDropServer.Listener ----
    @Override
    public void onPcStateChanged(boolean online, String pcIp, String pcName) {
        if (online) {
            if (LiteDropNotifService.isNotificationAccessEnabled(appContext)
                    && !LiteDropNotifService.isListenerConnected()) {
                LiteDropNotifService.ensureListenerBound(appContext, false);
            }
            EngineCallback scb = serviceCallback;
            if (scb != null) scb.onEnginePcOnline(pcIp, pcName);
        }
        notifyStateChanged();
    }

    @Override
    public void onReceivedFile(String kind, String name, long size, String locationLabel) {
        addHistoryEntry("in", kind, name, size, null, "已存入" + locationLabel);
        emitToast("收到文件：" + name);
        showIncomingHintNotification("LiteDrop 已收到文件", name + " · 已存入" + locationLabel);
    }

    @Override
    public void onReceivedText(String text) {
        mainHandler.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) appContext.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("LiteDrop", text));
                }
            } catch (Exception ignored) {}
        });
        String preview = text.length() > 30 ? (text.substring(0, 30) + "...") : text;
        addHistoryEntry("in", "text", "来自电脑的文字", text.getBytes(StandardCharsets.UTF_8).length, text, "已自动复制到手机剪贴板");
        emitToast("收到文字并已复制到剪贴板");
        showIncomingHintNotification("LiteDrop 收到来自电脑的文字", preview);
    }
}
