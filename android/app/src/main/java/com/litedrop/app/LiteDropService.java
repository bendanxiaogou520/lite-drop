package com.litedrop.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class LiteDropService extends Service implements LiteDropServer.Listener {

    private static final String TAG = "LiteDropService";
    public static final String ACTION_STOP = "com.litedrop.app.ACTION_STOP";
    public static final String ACTION_ENQUEUE_URIS = "com.litedrop.app.ACTION_ENQUEUE_URIS";
    public static final String ACTION_ENQUEUE_TEXT = "com.litedrop.app.ACTION_ENQUEUE_TEXT";
    public static final String EXTRA_URIS = "extra_uris";
    public static final String EXTRA_TEXT = "extra_text";
    public static final String EXTRA_OPEN_URL = "extra_open_url";
    public static final String EXTRA_FROM_SHARE = "extra_from_share";

    private static final String CHANNEL_ID = "litedrop_bg_channel";
    private static final int NOTIF_ID = 53318;
    private static final String PREFS_HIST = "litedrop_history";
    private static final long PENDING_EXPIRE_MS = 30_000L;
    private static final int MAX_UPLOAD_HISTORY = 20;
    private static final int MAX_DOWNLOAD_HISTORY = 20;
    private static final long CHUNK_UPLOAD_THRESHOLD = 4L * 1024L * 1024L;
    private static final int CHUNK_SIZE_BYTES = 2 * 1024 * 1024;

    public interface UiCallback {
        void onStateChanged();
        void onToast(String msg);
        void onUploadProgress(JSONObject progress);
        void onDownloadProgress(JSONObject progress);
    }

    private static class PendingItem {
        final Uri uri;
        final String text;
        final boolean openUrl;
        final long createdAt;

        PendingItem(Uri uri, String text, boolean openUrl) {
            this.uri = uri;
            this.text = text;
            this.openUrl = openUrl;
            this.createdAt = System.currentTimeMillis();
        }
    }

    private static class UploadTask {
        final String id;
        final Uri uri;
        final String name;
        volatile long size;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile HttpURLConnection conn;
        volatile InputStream inputStream;
        volatile int pct;
        volatile String status; // queued, sending, ok, err, cancelled
        volatile String message;
        volatile String speedText;
        volatile double speedBps;
        volatile long updatedAt;

        UploadTask(String id, Uri uri, String name, long size) {
            this.id = id;
            this.uri = uri;
            this.name = name;
            this.size = size;
            this.pct = 0;
            this.status = "queued";
            this.message = "等待发送...";
            this.speedText = "";
            this.speedBps = 0;
            this.updatedAt = System.currentTimeMillis();
        }

        JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", id);
                obj.put("name", name);
                obj.put("size", size);
                obj.put("pct", pct);
                obj.put("status", status);
                obj.put("message", message);
                obj.put("speedText", speedText != null ? speedText : "");
                obj.put("speedBps", speedBps);
            } catch (Exception ignored) {}
            return obj;
        }
    }

    private static class DownloadTask {
        final String id;
        final String url;
        final String name;
        final String kind;
        final String mime;
        volatile long size;
        volatile long loaded;
        volatile int pct;
        volatile String status; // downloading, ok, err, cancelled
        volatile String message;
        volatile String speedText;
        volatile String localPath;
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile HttpURLConnection conn;

        DownloadTask(String id, String url, String name, String kind, String mime) {
            this.id = id;
            this.url = url;
            this.name = name;
            this.kind = kind;
            this.mime = mime;
            this.status = "downloading";
            this.message = "准备下载...";
            this.speedText = "";
            this.localPath = "";
        }

        JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", id);
                obj.put("name", name);
                obj.put("kind", kind);
                obj.put("mime", mime);
                obj.put("size", size);
                obj.put("loaded", loaded);
                obj.put("pct", pct);
                obj.put("status", status);
                obj.put("message", message);
                obj.put("speedText", speedText != null ? speedText : "");
                obj.put("localPath", localPath != null ? localPath : "");
            } catch (Exception ignored) {}
            return obj;
        }
    }

    private static volatile LiteDropService instance;
    private static volatile UiCallback uiCallback;

    private LiteDropServer server;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService sendPool = Executors.newSingleThreadExecutor();
    private final ExecutorService downloadPool = Executors.newFixedThreadPool(2);
    private final ExecutorService probeWaitPool = Executors.newSingleThreadExecutor();
    private final ExecutorService cancelPool = Executors.newCachedThreadPool();

    private final List<JSONObject> historyList = new ArrayList<>();
    private final List<PendingItem> pendingQueue = new ArrayList<>();
    private final LinkedHashMap<String, UploadTask> uploadTasks = new LinkedHashMap<>();
    private final LinkedHashMap<String, DownloadTask> downloadTasks = new LinkedHashMap<>();
    private final AtomicBoolean flushInFlight = new AtomicBoolean(false);
    private final Runnable pendingCleanupRunnable = this::pruneExpiredPending;

    private volatile String lastNotifNote = "";
    private volatile long lastProgressNotifAt = 0L;
    private volatile boolean hasActiveUploadNotif = false;

    public static LiteDropService getInstance() {
        return instance;
    }

    public static void setUiCallback(UiCallback cb) {
        uiCallback = cb;
    }

    public static void notifyStateChangedFromNotifService() {
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        loadHistory();
        ensureNotificationChannel();
        startAsForeground("等待电脑连接 · 后台可随时接收");

        server = new LiteDropServer(this, this);
        server.start();
        LiteDropNotifService.ensureListenerBound(this, false);

        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_STOP.equals(action)) {
                cancelAllActiveUploads("服务已停止");
                stopForegroundCompat();
                stopSelf();
                return START_NOT_STICKY;
            } else if (ACTION_ENQUEUE_URIS.equals(action)) {
                List<Uri> uris = extractUrisFromIntent(intent);
                if (!uris.isEmpty()) {
                    enqueueUris(uris);
                }
            } else if (ACTION_ENQUEUE_TEXT.equals(action)) {
                String text = intent.getStringExtra(EXTRA_TEXT);
                boolean openUrl = intent.getBooleanExtra(EXTRA_OPEN_URL, false);
                boolean fromShare = intent.getBooleanExtra(EXTRA_FROM_SHARE, false);
                if (text != null && !text.trim().isEmpty()) {
                    if (fromShare) {
                        enqueueSharedText(text);
                    } else {
                        sendTextAsync(text, openUrl);
                    }
                }
            }
        }
        return START_STICKY;
    }

    @Override
    public void onTimeout(int startId) {
        handleForegroundTimeout(startId);
    }

    // Android 15 (API 35) dataSync FGS timeout callback (kept without @Override for compileSdk 34)
    public void onTimeout(int startId, int fgsType) {
        handleForegroundTimeout(startId);
    }

    private void handleForegroundTimeout(int startId) {
        Log.w(TAG, "Foreground service dataSync timeout reached, stopping gracefully. startId=" + startId);
        cancelAllActiveUploads("后台服务超时已停止");
        stopForegroundCompat();
        stopSelf(startId);
    }

    private void stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } else {
                stopForeground(true);
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacks(pendingCleanupRunnable);
        cancelAllActiveUploads("服务已关闭");
        if (instance == this) instance = null;
        if (server != null) server.stop();
        sendPool.shutdownNow();
        downloadPool.shutdownNow();
        probeWaitPool.shutdownNow();
        cancelPool.shutdownNow();
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private List<Uri> extractUrisFromIntent(Intent intent) {
        List<Uri> out = new ArrayList<>();
        ArrayList<Uri> extraUris = intent.getParcelableArrayListExtra(EXTRA_URIS);
        if (extraUris != null) {
            for (Uri u : extraUris) {
                if (u != null) out.add(u);
            }
        }
        if (out.isEmpty()) {
            ClipData clip = intent.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) out.add(u);
                }
            }
        }
        return out;
    }

    private void ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID,
                        "轻传后台传输服务",
                        NotificationManager.IMPORTANCE_LOW
                );
                ch.setDescription("保持后台可稳定收发电脑照片、文件和文字");
                ch.setShowBadge(false);
                ch.enableVibration(false);
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private void startAsForeground(String contentText) {
        try {
            Notification notif = buildNotification("轻传后台运行中", contentText, -1);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTIF_ID, notif);
            }
        } catch (Exception e) {
            Log.e(TAG, "startAsForeground failed: " + e.getMessage(), e);
        }
    }

    private void updateNotification(String title, String contentText, int progressPct) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNotification(title, contentText, progressPct));
            }
        } catch (Exception ignored) {}
    }

    private Notification buildNotification(String title, String contentText, int progressPct) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent stopIntent = new Intent(this, LiteDropService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
                this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification.Builder b = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);

        b.setContentTitle(title)
                .setContentText(contentText)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "停止服务", stopPi).build());
        if (progressPct >= 0) {
            b.setProgress(100, Math.min(100, progressPct), false);
        } else {
            b.setProgress(0, 0, false);
        }
        return b.build();
    }

    private void refreshNotifLine() {
        if (hasActiveUploadNotif) return;
        String base;
        if (server != null && server.isPcOnline()) {
            base = "已连电脑：" + server.getPcName() + "（" + server.getPcIp() + "）";
        } else {
            base = "等待电脑连接 · 后台随时接收";
        }
        String text = lastNotifNote.isEmpty() ? base : (lastNotifNote + " · " + base);
        updateNotification("轻传后台运行中", text, -1);
    }

    private void updateUploadNotification(String fileName, int pct, String speedText, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && (now - lastProgressNotifAt) < 500L) return;
        lastProgressNotifAt = now;
        hasActiveUploadNotif = true;
        String detail = pct + "%";
        if (speedText != null && !speedText.isEmpty()) {
            detail = detail + " · " + speedText;
        }
        updateNotification("正在发送：" + fileName, detail, pct);
    }

    private void finishUploadNotification() {
        hasActiveUploadNotif = false;
        refreshNotifLine();
    }

    // ---- Shared API for MainActivity ----
    public boolean isPcOnline() {
        return server != null && server.isPcOnline();
    }

    public String getPcIp() {
        return server != null ? server.getPcIp() : "";
    }

    public String getPcName() {
        return server != null ? server.getPcName() : "";
    }

    public String getManualPcIp() {
        return server != null ? server.getManualPcIp() : "";
    }

    public String getLastPcIp() {
        return server != null ? server.getLastPcIp() : "";
    }

    public String getPcBaseUrl() {
        String ip = getPcIp();
        if (ip == null || ip.isEmpty()) ip = getManualPcIp();
        if (ip == null || ip.isEmpty()) return "";
        return "http://" + ip + ":" + LiteDropServer.DROP_PORT;
    }

    public boolean setManualPcIp(String ip) {
        return server != null && server.setManualPcIp(ip);
    }

    public void scanNow() {
        if (server != null) server.scanNow();
    }

    public boolean sendUdpInput(String jsonPayload) {
        return server != null && server.sendUdpInput(jsonPayload);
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

            final List<String> probeList = ips;
            probeWaitPool.execute(() -> {
                String winner = server != null ? server.probeAndSavePairIps(probeList) : "";
                if (!winner.isEmpty()) {
                    emitToast("配对成功：" + winner);
                } else {
                    emitToast("已保存配对地址，等待电脑上线");
                }
                UiCallback cb = uiCallback;
                if (cb != null) cb.onStateChanged();
            });
        } catch (Exception e) {
            try {
                res.put("ok", false);
                res.put("message", "解析配对码失败：" + e.getMessage());
            } catch (Exception ignored) {}
        }
        return res;
    }

    // ---- Background Upload Queue & Pending Management ----
    public void enqueueUris(List<Uri> uris) {
        if (uris == null || uris.isEmpty()) return;
        if (isPcOnline()) {
            submitUrisDirectly(uris);
            return;
        }
        synchronized (pendingQueue) {
            pruneExpiredPendingLocked();
            for (Uri u : uris) {
                if (u != null) pendingQueue.add(new PendingItem(u, null, false));
            }
        }
        schedulePendingExpiryCleanup();
        triggerFlushPending(true);
    }

    public void enqueueSharedText(String text) {
        if (text == null || text.trim().isEmpty()) return;
        if (isPcOnline()) {
            sendTextAsync(text, false);
            return;
        }
        synchronized (pendingQueue) {
            pruneExpiredPendingLocked();
            pendingQueue.add(new PendingItem(null, text, false));
        }
        schedulePendingExpiryCleanup();
        triggerFlushPending(true);
    }

    public void sendTextAsync(String text) {
        sendTextAsync(text, false);
    }

    public void sendTextAsync(String text, boolean openUrl) {
        sendPool.execute(() -> sendTextInternal(text, openUrl));
    }

    private void schedulePendingExpiryCleanup() {
        mainHandler.removeCallbacks(pendingCleanupRunnable);
        mainHandler.postDelayed(pendingCleanupRunnable, PENDING_EXPIRE_MS + 500L);
    }

    private void pruneExpiredPending() {
        synchronized (pendingQueue) {
            pruneExpiredPendingLocked();
        }
    }

    private void pruneExpiredPendingLocked() {
        long now = System.currentTimeMillis();
        Iterator<PendingItem> it = pendingQueue.iterator();
        while (it.hasNext()) {
            PendingItem item = it.next();
            if ((now - item.createdAt) > PENDING_EXPIRE_MS) {
                it.remove();
            }
        }
    }

    private void triggerFlushPending(boolean notifyIfOffline) {
        if (!flushInFlight.compareAndSet(false, true)) {
            return;
        }
        probeWaitPool.execute(() -> {
            try {
                if (!isPcOnline()) {
                    scanNow();
                    long deadline = System.currentTimeMillis() + 2500L;
                    while (System.currentTimeMillis() < deadline && !isPcOnline()) {
                        try { Thread.sleep(350); } catch (InterruptedException e) { break; }
                    }
                }

                List<PendingItem> ready = new ArrayList<>();
                synchronized (pendingQueue) {
                    pruneExpiredPendingLocked();
                    if (!isPcOnline()) {
                        if (notifyIfOffline && !pendingQueue.isEmpty()) {
                            emitToast("电脑未连接，请先打开电脑「轻传」或填写电脑 IP");
                        }
                        return;
                    }
                    ready.addAll(pendingQueue);
                    pendingQueue.clear();
                }

                List<Uri> uris = new ArrayList<>();
                for (PendingItem item : ready) {
                    if (item.uri != null) uris.add(item.uri);
                    if (item.text != null) sendTextAsync(item.text, item.openUrl);
                }
                if (!uris.isEmpty()) {
                    submitUrisDirectly(uris);
                }
            } finally {
                flushInFlight.set(false);
                boolean stillHasFresh;
                synchronized (pendingQueue) {
                    pruneExpiredPendingLocked();
                    stillHasFresh = !pendingQueue.isEmpty() && isPcOnline();
                }
                if (stillHasFresh) {
                    triggerFlushPending(false);
                }
            }
        });
    }

    private void submitUrisDirectly(List<Uri> uris) {
        List<UploadTask> created = new ArrayList<>();
        for (Uri uri : uris) {
            if (uri == null) continue;
            FileMeta meta = resolveFileMeta(uri);
            String taskId = UUID.randomUUID().toString();
            UploadTask task = new UploadTask(taskId, uri, meta.name, meta.size);
            synchronized (uploadTasks) {
                uploadTasks.put(taskId, task);
                trimUploadTasksLocked();
            }
            created.add(task);
            emitUploadProgress(task);
        }
        for (UploadTask task : created) {
            sendPool.execute(() -> runUploadTask(task));
        }
    }

    private static class FileMeta {
        String name;
        long size;
    }

    private FileMeta resolveFileMeta(Uri uri) {
        FileMeta meta = new FileMeta();
        meta.name = "file_" + System.currentTimeMillis();
        meta.size = -1L;
        ContentResolver resolver = getContentResolver();
        try (Cursor c = resolver.query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (nameIdx >= 0) {
                    String n = c.getString(nameIdx);
                    if (n != null && !n.trim().isEmpty()) meta.name = n.trim();
                }
                int sizeIdx = c.getColumnIndex(OpenableColumns.SIZE);
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) {
                    meta.size = c.getLong(sizeIdx);
                }
            }
        } catch (Exception ignored) {}
        return meta;
    }

    public boolean cancelUpload(String taskId) {
        if (taskId == null || taskId.isEmpty()) return false;
        UploadTask task;
        synchronized (uploadTasks) {
            task = uploadTasks.get(taskId);
        }
        if (task == null) return false;
        String st = task.status;
        if (!"sending".equals(st) && !"queued".equals(st)) {
            return false;
        }
        task.cancelled.set(true);
        task.status = "cancelled";
        task.message = "已取消";
        task.speedText = "";
        task.speedBps = 0;
        task.updatedAt = System.currentTimeMillis();
        emitUploadProgress(task);

        final HttpURLConnection c = task.conn;
        final InputStream is = task.inputStream;
        cancelPool.execute(() -> {
            try { if (is != null) is.close(); } catch (Exception ignored) {}
            try { if (c != null) c.disconnect(); } catch (Exception ignored) {}
        });
        return true;
    }

    private void cancelAllActiveUploads(String reason) {
        List<UploadTask> active = new ArrayList<>();
        synchronized (uploadTasks) {
            for (UploadTask t : uploadTasks.values()) {
                if ("sending".equals(t.status) || "queued".equals(t.status)) {
                    t.cancelled.set(true);
                    t.status = "cancelled";
                    t.message = reason;
                    t.speedText = "";
                    t.speedBps = 0;
                    active.add(t);
                }
            }
        }
        for (UploadTask t : active) {
            emitUploadProgress(t);
            final HttpURLConnection c = t.conn;
            final InputStream is = t.inputStream;
            try { if (is != null) is.close(); } catch (Exception ignored) {}
            try { if (c != null) c.disconnect(); } catch (Exception ignored) {}
        }
        hasActiveUploadNotif = false;
    }

    public void clearCompletedUploads() {
        synchronized (uploadTasks) {
            Iterator<Map.Entry<String, UploadTask>> it = uploadTasks.entrySet().iterator();
            while (it.hasNext()) {
                UploadTask t = it.next().getValue();
                if (!"sending".equals(t.status) && !"queued".equals(t.status)) {
                    it.remove();
                }
            }
        }
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    private void trimUploadTasksLocked() {
        while (uploadTasks.size() > MAX_UPLOAD_HISTORY) {
            String removableKey = null;
            for (Map.Entry<String, UploadTask> entry : uploadTasks.entrySet()) {
                String st = entry.getValue().status;
                if (!"sending".equals(st) && !"queued".equals(st)) {
                    removableKey = entry.getKey();
                    break;
                }
            }
            if (removableKey == null) break;
            uploadTasks.remove(removableKey);
        }
    }

    private void runUploadTask(UploadTask task) {
        if (task.cancelled.get()) {
            markTaskCancelled(task);
            return;
        }
        if (!isPcOnline()) {
            task.status = "err";
            task.message = "电脑未连接";
            task.speedText = "";
            task.speedBps = 0;
            task.updatedAt = System.currentTimeMillis();
            emitUploadProgress(task);
            return;
        }

        ContentResolver resolver = getContentResolver();
        AssetFileDescriptor afd = null;
        InputStream in = null;
        long fileSize = task.size;

        try {
            try {
                afd = resolver.openAssetFileDescriptor(task.uri, "r");
                if (afd != null) {
                    long realLen = afd.getLength();
                    if (realLen >= 0) {
                        fileSize = realLen;
                        task.size = realLen;
                    }
                    in = afd.createInputStream();
                }
            } catch (Exception ignored) {}
            if (in == null) {
                in = resolver.openInputStream(task.uri);
            }
            if (in == null) throw new IllegalStateException("无法读取该文件");
            task.inputStream = in;

            if (task.cancelled.get()) {
                markTaskCancelled(task);
                return;
            }

            task.status = "sending";
            task.pct = 0;
            task.message = "正在连接电脑...";
            task.speedText = "";
            task.speedBps = 0;
            task.updatedAt = System.currentTimeMillis();
            emitUploadProgress(task);
            updateUploadNotification(task.name, 0, "", true);

            String pcIp = getPcIp();

            // Use resumable chunked upload for large files (> 4MB)
            if (fileSize > CHUNK_UPLOAD_THRESHOLD) {
                Boolean chunkedResult = tryChunkedUpload(task, in, fileSize, pcIp);
                if (chunkedResult != null) {
                    return;
                }
                // If null, PC does not support v2 chunked upload; reopen stream & fallback to v1.1
                try { in.close(); } catch (Exception ignored) {}
                in = resolver.openInputStream(task.uri);
                if (in == null) throw new IllegalStateException("无法重新读取该文件");
                task.inputStream = in;
            }

            runLegacyStreamUpload(task, in, fileSize, pcIp);
        } catch (Exception e) {
            if (task.cancelled.get()) {
                markTaskCancelled(task);
            } else {
                task.size = Math.max(fileSize, 0L);
                task.pct = 0;
                task.status = "err";
                task.speedText = "";
                task.speedBps = 0;
                String msg = e.getMessage();
                task.message = "失败：" + (msg != null && !msg.isEmpty() ? msg : "网络中断");
                task.updatedAt = System.currentTimeMillis();
                emitUploadProgress(task);
            }
        } finally {
            task.conn = null;
            task.inputStream = null;
            try { if (in != null) in.close(); } catch (Exception ignored) {}
            try { if (afd != null) afd.close(); } catch (Exception ignored) {}
            finishUploadNotification();
        }
    }

    /**
     * Returns TRUE if handled (ok/cancelled/err), or NULL if PC returned 404 (fallback to v1.1).
     */
    private Boolean tryChunkedUpload(UploadTask task, InputStream in, long fileSize, String pcIp) throws Exception {
        String uploadId = task.id.replace("-", "");
        // 1. Init
        HttpURLConnection initConn = (HttpURLConnection) new URL("http://" + pcIp + ":" + LiteDropServer.DROP_PORT + "/api/upload/init").openConnection();
        task.conn = initConn;
        initConn.setRequestMethod("POST");
        initConn.setDoOutput(true);
        initConn.setConnectTimeout(5000);
        initConn.setReadTimeout(15000);
        initConn.setRequestProperty("X-LiteDrop-Token", LiteDropServer.TOKEN);
        initConn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

        JSONObject initBody = new JSONObject();
        initBody.put("uploadId", uploadId);
        initBody.put("name", task.name);
        initBody.put("size", fileSize);
        initBody.put("chunkSize", CHUNK_SIZE_BYTES);
        byte[] initBytes = initBody.toString().getBytes(StandardCharsets.UTF_8);
        initConn.setFixedLengthStreamingMode(initBytes.length);
        try (OutputStream out = initConn.getOutputStream()) {
            out.write(initBytes);
        }
        int initCode = initConn.getResponseCode();
        initConn.disconnect();
        task.conn = null;
        if (initCode == 404) return null;
        if (initCode != 200) throw new IllegalStateException("分片初始化失败 HTTP " + initCode);

        // 2. Upload chunks
        byte[] chunkBuf = new byte[CHUNK_SIZE_BYTES];
        long sentTotal = 0L;
        int chunkIndex = 0;
        long lastSampleMs = System.currentTimeMillis();
        long lastSampleBytes = 0L;
        double smoothBps = -1.0;

        while (true) {
            if (task.cancelled.get()) {
                markTaskCancelled(task);
                return Boolean.TRUE;
            }
            int readInChunk = 0;
            while (readInChunk < CHUNK_SIZE_BYTES) {
                int n = in.read(chunkBuf, readInChunk, CHUNK_SIZE_BYTES - readInChunk);
                if (n < 0) break;
                readInChunk += n;
            }
            if (readInChunk <= 0) break;

            long offset = sentTotal;
            int attempts = 0;
            while (true) {
                if (task.cancelled.get()) {
                    markTaskCancelled(task);
                    return Boolean.TRUE;
                }
                attempts++;
                HttpURLConnection putConn = null;
                try {
                    String q = "uploadId=" + URLEncoder.encode(uploadId, "UTF-8")
                            + "&index=" + chunkIndex
                            + "&offset=" + offset;
                    putConn = (HttpURLConnection) new URL("http://" + pcIp + ":" + LiteDropServer.DROP_PORT + "/api/upload/chunk?" + q).openConnection();
                    task.conn = putConn;
                    putConn.setRequestMethod("PUT");
                    putConn.setDoOutput(true);
                    putConn.setConnectTimeout(6000);
                    putConn.setReadTimeout(60000);
                    putConn.setRequestProperty("X-LiteDrop-Token", LiteDropServer.TOKEN);
                    putConn.setFixedLengthStreamingMode(readInChunk);
                    try (OutputStream out = putConn.getOutputStream()) {
                        int off = 0;
                        while (off < readInChunk) {
                            if (task.cancelled.get()) {
                                markTaskCancelled(task);
                                return Boolean.TRUE;
                            }
                            int step = Math.min(65536, readInChunk - off);
                            out.write(chunkBuf, off, step);
                            off += step;
                            long currentSent = sentTotal + off;
                            long now = System.currentTimeMillis();
                            long elapsed = now - lastSampleMs;
                            if (elapsed >= 180L) {
                                long deltaBytes = currentSent - lastSampleBytes;
                                double instBps = (deltaBytes * 1000.0) / Math.max(1L, elapsed);
                                smoothBps = (smoothBps < 0) ? instBps : (smoothBps * 0.65 + instBps * 0.35);
                                lastSampleMs = now;
                                lastSampleBytes = currentSent;
                                long displayTotal = Math.max(fileSize, currentSent);
                                int pct = displayTotal > 0 ? (int) Math.min(99L, (currentSent * 100L) / displayTotal) : 50;
                                String speedStr = formatSpeed(smoothBps);
                                task.size = displayTotal;
                                task.pct = pct;
                                task.speedBps = smoothBps;
                                task.speedText = speedStr;
                                task.message = "分片发送中...";
                                task.updatedAt = now;
                                emitUploadProgress(task);
                                updateUploadNotification(task.name, pct, speedStr, false);
                            }
                        }
                        out.flush();
                    }
                    int code = putConn.getResponseCode();
                    if (code != 200) throw new IllegalStateException("分片 #" + chunkIndex + " HTTP " + code);
                    break;
                } catch (Exception ex) {
                    if (task.cancelled.get()) {
                        markTaskCancelled(task);
                        return Boolean.TRUE;
                    }
                    if (attempts >= 3) throw ex;
                    try { Thread.sleep(400L * attempts); } catch (InterruptedException ie) { throw ex; }
                } finally {
                    task.conn = null;
                    if (putConn != null) putConn.disconnect();
                }
            }
            sentTotal += readInChunk;
            chunkIndex++;
        }

        if (task.cancelled.get()) {
            markTaskCancelled(task);
            return Boolean.TRUE;
        }

        // 3. Complete
        HttpURLConnection doneConn = (HttpURLConnection) new URL("http://" + pcIp + ":" + LiteDropServer.DROP_PORT + "/api/upload/complete").openConnection();
        task.conn = doneConn;
        try {
            doneConn.setRequestMethod("POST");
            doneConn.setDoOutput(true);
            doneConn.setConnectTimeout(6000);
            doneConn.setReadTimeout(120000);
            doneConn.setRequestProperty("X-LiteDrop-Token", LiteDropServer.TOKEN);
            doneConn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            JSONObject doneBody = new JSONObject();
            doneBody.put("uploadId", uploadId);
            byte[] doneBytes = doneBody.toString().getBytes(StandardCharsets.UTF_8);
            doneConn.setFixedLengthStreamingMode(doneBytes.length);
            try (OutputStream out = doneConn.getOutputStream()) {
                out.write(doneBytes);
            }
            int code = doneConn.getResponseCode();
            if (code == 200) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] b = new byte[4096];
                try (InputStream respIn = doneConn.getInputStream()) {
                    int n;
                    while ((n = respIn.read(b)) >= 0) baos.write(b, 0, n);
                }
                JSONObject resp = new JSONObject(baos.toString("UTF-8"));
                String loc = resp.optString("locationLabel", "电脑");
                long finalSize = resp.optLong("size", sentTotal);
                if (finalSize <= 0) finalSize = sentTotal > 0 ? sentTotal : fileSize;

                task.size = finalSize;
                task.pct = 100;
                task.status = "ok";
                task.speedText = "";
                task.speedBps = 0;
                task.message = "已存至电脑「" + loc + "」";
                task.updatedAt = System.currentTimeMillis();
                emitUploadProgress(task);
                lastNotifNote = "已发送：" + task.name;
                addHistoryEntry("out", inferKind(task.name), task.name, finalSize, null, "已存入电脑「" + loc + "」");
            } else {
                task.status = "err";
                task.pct = 0;
                task.message = "合并失败 HTTP " + code;
                task.updatedAt = System.currentTimeMillis();
                emitUploadProgress(task);
            }
        } finally {
            task.conn = null;
            doneConn.disconnect();
        }
        return Boolean.TRUE;
    }

    private void runLegacyStreamUpload(UploadTask task, InputStream in, long fileSize, String pcIp) throws Exception {
        HttpURLConnection conn = null;
        long sent = 0L;
        try {
            URL url = new URL("http://" + pcIp + ":" + LiteDropServer.DROP_PORT + "/litedrop/upload");
            conn = (HttpURLConnection) url.openConnection();
            task.conn = conn;
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(180000);
            conn.setRequestProperty("X-LiteDrop-Token", LiteDropServer.TOKEN);
            conn.setRequestProperty("X-File-Name", URLEncoder.encode(task.name, "UTF-8").replace("+", "%20"));
            conn.setChunkedStreamingMode(65536);

            byte[] buf = new byte[65536];
            long lastSampleMs = System.currentTimeMillis();
            long lastSampleBytes = 0L;
            double smoothBps = -1.0;

            try (OutputStream out = conn.getOutputStream()) {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (task.cancelled.get()) {
                        markTaskCancelled(task);
                        return;
                    }
                    if (n == 0) continue;
                    out.write(buf, 0, n);
                    sent += n;

                    long now = System.currentTimeMillis();
                    long elapsed = now - lastSampleMs;
                    if (elapsed >= 180L) {
                        long deltaBytes = sent - lastSampleBytes;
                        double instBps = (deltaBytes * 1000.0) / Math.max(1L, elapsed);
                        smoothBps = (smoothBps < 0) ? instBps : (smoothBps * 0.65 + instBps * 0.35);
                        lastSampleMs = now;
                        lastSampleBytes = sent;

                        long displayTotal = Math.max(fileSize, sent);
                        int pct = displayTotal > 0 ? (int) Math.min(99L, (sent * 100L) / displayTotal) : 50;
                        String speedStr = formatSpeed(smoothBps);
                        task.size = displayTotal;
                        task.pct = pct;
                        task.speedBps = smoothBps;
                        task.speedText = speedStr;
                        task.message = "正在发送...";
                        task.updatedAt = now;
                        emitUploadProgress(task);
                        updateUploadNotification(task.name, pct, speedStr, false);
                    }
                }
                if (task.cancelled.get()) {
                    markTaskCancelled(task);
                    return;
                }
                out.flush();
            }

            if (task.cancelled.get()) {
                markTaskCancelled(task);
                return;
            }

            int code = conn.getResponseCode();
            if (task.cancelled.get()) {
                markTaskCancelled(task);
                return;
            }
            if (code == 200) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                try (InputStream respIn = conn.getInputStream()) {
                    int n;
                    while ((n = respIn.read(buf)) >= 0) baos.write(buf, 0, n);
                }
                JSONObject resp = new JSONObject(baos.toString("UTF-8"));
                String loc = resp.optString("locationLabel", "电脑");
                long finalSize = resp.optLong("size", sent);
                if (finalSize <= 0) finalSize = sent > 0 ? sent : fileSize;

                task.size = finalSize;
                task.pct = 100;
                task.status = "ok";
                task.speedText = "";
                task.speedBps = 0;
                task.message = "已存至电脑「" + loc + "」";
                task.updatedAt = System.currentTimeMillis();
                emitUploadProgress(task);
                lastNotifNote = "已发送：" + task.name;
                addHistoryEntry("out", inferKind(task.name), task.name, finalSize, null, "已存入电脑「" + loc + "」");
            } else {
                task.size = Math.max(fileSize, sent);
                task.pct = 0;
                task.status = "err";
                task.speedText = "";
                task.speedBps = 0;
                task.message = "发送失败 HTTP " + code;
                task.updatedAt = System.currentTimeMillis();
                emitUploadProgress(task);
            }
        } finally {
            task.conn = null;
            if (conn != null) conn.disconnect();
        }
    }

    // ---- Background PC File Download (Tab 2) ----
    public String downloadPcFile(String url, String rawName, String rawKind) {
        String name = (rawName == null || rawName.trim().isEmpty())
                ? ("download_" + System.currentTimeMillis())
                : new File(rawName).getName().replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "_").trim();
        String kind = (rawKind != null && !rawKind.trim().isEmpty()) ? rawKind.trim().toLowerCase(Locale.ROOT) : inferKind(name);
        String mime = LiteDropServer.inferMimeStatic(name);
        String id = UUID.randomUUID().toString();
        DownloadTask task = new DownloadTask(id, url, name, kind, mime);
        synchronized (downloadTasks) {
            downloadTasks.put(id, task);
            while (downloadTasks.size() > MAX_DOWNLOAD_HISTORY) {
                Iterator<Map.Entry<String, DownloadTask>> it = downloadTasks.entrySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                } else break;
            }
        }
        emitDownloadProgress(task);
        downloadPool.execute(() -> runDownloadTask(task));
        return id;
    }

    public boolean cancelDownload(String taskId) {
        if (taskId == null || taskId.isEmpty()) return false;
        DownloadTask task;
        synchronized (downloadTasks) {
            task = downloadTasks.get(taskId);
        }
        if (task == null || !"downloading".equals(task.status)) return false;
        task.cancelled.set(true);
        task.status = "cancelled";
        task.message = "已取消下载";
        task.speedText = "";
        emitDownloadProgress(task);
        HttpURLConnection c = task.conn;
        cancelPool.execute(() -> {
            try { if (c != null) c.disconnect(); } catch (Exception ignored) {}
        });
        return true;
    }

    private void runDownloadTask(DownloadTask task) {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(task.url);
            conn = (HttpURLConnection) u.openConnection();
            task.conn = conn;
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(180000);
            conn.setRequestProperty("X-LiteDrop-Token", LiteDropServer.TOKEN);

            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                task.status = "err";
                task.message = "下载失败 HTTP " + code;
                emitDownloadProgress(task);
                return;
            }
            long totalLen = conn.getContentLengthLong();
            task.size = Math.max(0L, totalLen);

            boolean isMedia = "image".equals(task.kind) || "video".equals(task.kind);
            if (isMedia && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                downloadToMediaStore(task, conn);
            } else {
                downloadToFile(task, conn, isMedia);
            }
        } catch (Exception e) {
            if (!task.cancelled.get()) {
                task.status = "err";
                task.message = "下载失败：" + (e.getMessage() != null ? e.getMessage() : "网络中断");
                task.speedText = "";
                emitDownloadProgress(task);
            }
        } finally {
            task.conn = null;
            if (conn != null) conn.disconnect();
        }
    }

    private void downloadToMediaStore(DownloadTask task, HttpURLConnection conn) throws Exception {
        boolean isImg = "image".equals(task.kind);
        Uri collection = isImg
                ? MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                : MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String relPath = (isImg ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_MOVIES) + "/轻传";
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, task.name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, task.mime);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);

        ContentResolver resolver = getContentResolver();
        Uri itemUri = resolver.insert(collection, values);
        if (itemUri == null) {
            downloadToFile(task, conn, true);
            return;
        }
        boolean completed = false;
        try (InputStream in = conn.getInputStream(); OutputStream out = resolver.openOutputStream(itemUri)) {
            if (out == null) throw new IllegalStateException("openOutputStream null");
            streamDownloadCopy(task, in, out);
            if (task.cancelled.get()) return;
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            resolver.update(itemUri, done, null, null);
            completed = true;

            String realPath = "";
            try (Cursor c = resolver.query(itemUri, new String[]{MediaStore.MediaColumns.DATA}, null, null, null)) {
                if (c != null && c.moveToFirst()) realPath = c.getString(0);
            } catch (Exception ignored) {}

            task.localPath = realPath != null ? realPath : "";
            task.pct = 100;
            task.status = "ok";
            task.speedText = "";
            task.message = "已保存到相册 / 轻传";
            emitDownloadProgress(task);
            addHistoryEntry("in", task.kind, task.name, task.loaded, null, "已存至手机相册 / 轻传");
            emitToast("已保存到相册：" + task.name);
        } finally {
            if (!completed) {
                try { resolver.delete(itemUri, null, null); } catch (Exception ignored) {}
            }
        }
    }

    private void downloadToFile(DownloadTask task, HttpURLConnection conn, boolean isMedia) throws Exception {
        File targetDir;
        if (isMedia) {
            String type = "image".equals(task.kind) ? Environment.DIRECTORY_PICTURES : Environment.DIRECTORY_MOVIES;
            targetDir = new File(Environment.getExternalStoragePublicDirectory(type), "轻传");
        } else {
            targetDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "LiteDrop");
        }
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            // Fallback to app external files dir (always writable & covered by FileProvider)
            File fallbackBase = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            targetDir = new File(fallbackBase != null ? fallbackBase : getFilesDir(), "LiteDrop");
            targetDir.mkdirs();
        }
        File outFile = new File(targetDir, task.name);
        boolean completed = false;
        try (InputStream in = conn.getInputStream(); FileOutputStream fos = new FileOutputStream(outFile)) {
            streamDownloadCopy(task, in, fos);
            if (task.cancelled.get()) return;
            fos.flush();
            completed = true;
            MediaScannerConnection.scanFile(this, new String[]{outFile.getAbsolutePath()}, new String[]{task.mime}, null);
            task.localPath = outFile.getAbsolutePath();
            task.pct = 100;
            task.status = "ok";
            task.speedText = "";
            task.message = "已保存至 " + targetDir.getName();
            emitDownloadProgress(task);
            addHistoryEntry("in", task.kind, task.name, task.loaded, null, "已下载至 " + targetDir.getName());
            emitToast("下载完成：" + task.name);
        } finally {
            if (!completed && outFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                outFile.delete();
            }
        }
    }

    private void streamDownloadCopy(DownloadTask task, InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[65536];
        long loaded = 0L;
        long lastSampleMs = System.currentTimeMillis();
        long lastSampleBytes = 0L;
        double smoothBps = -1.0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (task.cancelled.get()) return;
            if (n == 0) continue;
            out.write(buf, 0, n);
            loaded += n;
            task.loaded = loaded;

            long now = System.currentTimeMillis();
            long elapsed = now - lastSampleMs;
            if (elapsed >= 180L) {
                long delta = loaded - lastSampleBytes;
                double instBps = (delta * 1000.0) / Math.max(1L, elapsed);
                smoothBps = (smoothBps < 0) ? instBps : (smoothBps * 0.65 + instBps * 0.35);
                lastSampleMs = now;
                lastSampleBytes = loaded;
                long total = Math.max(task.size, loaded);
                task.pct = total > 0 ? (int) Math.min(99L, (loaded * 100L) / total) : 50;
                task.speedText = formatSpeed(smoothBps);
                task.message = "正在下载...";
                emitDownloadProgress(task);
            }
        }
        task.loaded = loaded;
        if (task.size <= 0) task.size = loaded;
    }

    private void markTaskCancelled(UploadTask task) {
        task.status = "cancelled";
        task.message = "已取消";
        task.speedText = "";
        task.speedBps = 0;
        task.updatedAt = System.currentTimeMillis();
        emitUploadProgress(task);
    }

    private String formatSpeed(double bps) {
        if (bps <= 0 || Double.isNaN(bps) || Double.isInfinite(bps)) return "";
        if (bps < 1024.0) return String.format(Locale.US, "%.0f B/s", bps);
        if (bps < 1024.0 * 1024.0) return String.format(Locale.US, "%.1f KB/s", bps / 1024.0);
        return String.format(Locale.US, "%.1f MB/s", bps / (1024.0 * 1024.0));
    }

    private String inferKind(String name) {
        return LiteDropServer.inferKindStatic(name);
    }

    private void sendTextInternal(String text, boolean openUrl) {
        if (text == null || text.trim().isEmpty()) {
            emitToast("内容不能为空");
            return;
        }
        if (!isPcOnline()) {
            emitToast("电脑未连接，请先确认电脑「轻传」已开启");
            return;
        }
        String pcIp = getPcIp();
        int code = postTextToEndpoint(pcIp, "/api/text", text, openUrl);
        if (code == 404) {
            code = postTextToEndpoint(pcIp, "/litedrop/text", text, openUrl);
        }
        if (code == 200) {
            int len = text.getBytes(StandardCharsets.UTF_8).length;
            String label = openUrl ? "已在电脑浏览器打开" : "已复制到电脑剪贴板";
            addHistoryEntry("out", "text", openUrl ? "发往电脑打开的链接" : "发往电脑的文字", len, text, label);
            emitToast(openUrl ? "已在电脑浏览器打开链接" : "已发到电脑剪贴板");
        } else if (code > 0) {
            emitToast("发送失败 HTTP " + code);
        }
    }

    private int postTextToEndpoint(String pcIp, String endpoint, String text, boolean openUrl) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + pcIp + ":" + LiteDropServer.DROP_PORT + endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("X-LiteDrop-Token", LiteDropServer.TOKEN);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            JSONObject body = new JSONObject();
            body.put("text", text);
            body.put("openUrl", openUrl);
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            return conn.getResponseCode();
        } catch (Exception e) {
            emitToast("发送失败：" + e.getMessage());
            return -1;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void emitUploadProgress(UploadTask task) {
        UiCallback cb = uiCallback;
        if (cb != null) {
            cb.onUploadProgress(task.toJson());
        }
    }

    private void emitDownloadProgress(DownloadTask task) {
        UiCallback cb = uiCallback;
        if (cb != null) {
            cb.onDownloadProgress(task.toJson());
        }
    }

    private void emitToast(String msg) {
        UiCallback cb = uiCallback;
        if (cb != null) {
            cb.onToast(msg);
        }
    }

    private void loadHistory() {
        try {
            SharedPreferences sp = getSharedPreferences(PREFS_HIST, Context.MODE_PRIVATE);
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
            getSharedPreferences(PREFS_HIST, Context.MODE_PRIVATE)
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
            UiCallback cb = uiCallback;
            if (cb != null) cb.onStateChanged();
        } catch (Exception ignored) {}
    }

    public void clearHistory() {
        synchronized (historyList) {
            historyList.clear();
        }
        saveHistory();
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    public JSONArray getUploadTasksJson() {
        JSONArray arr = new JSONArray();
        synchronized (uploadTasks) {
            for (UploadTask t : uploadTasks.values()) {
                arr.put(t.toJson());
            }
        }
        return arr;
    }

    public JSONArray getDownloadTasksJson() {
        JSONArray arr = new JSONArray();
        synchronized (downloadTasks) {
            for (DownloadTask t : downloadTasks.values()) {
                arr.put(t.toJson());
            }
        }
        return arr;
    }

    public JSONObject buildStateJson() {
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
            obj.put("notifAccessGranted", LiteDropNotifService.isNotificationAccessEnabled(this));
            obj.put("notifMirrorEnabled", LiteDropNotifService.isMirrorEnabled(this));
            obj.put("notifListenerConnected", LiteDropNotifService.isListenerConnected());
            obj.put("version", LiteDropServer.VERSION);
            JSONArray arr = new JSONArray();
            synchronized (historyList) {
                for (JSONObject item : historyList) arr.put(item);
            }
            obj.put("history", arr);
            obj.put("uploadTasks", getUploadTasksJson());
            obj.put("downloadTasks", getDownloadTasksJson());
        } catch (Exception ignored) {}
        return obj;
    }

    // ---- LiteDropServer.Listener ----
    @Override
    public void onPcStateChanged(boolean online, String pcIp, String pcName) {
        refreshNotifLine();
        if (online) {
            if (LiteDropNotifService.isNotificationAccessEnabled(this)
                    && LiteDropNotifService.isMirrorEnabled(this)
                    && !LiteDropNotifService.isListenerConnected()) {
                LiteDropNotifService.ensureListenerBound(this, false);
            }
            boolean hasFreshPending;
            synchronized (pendingQueue) {
                pruneExpiredPendingLocked();
                hasFreshPending = !pendingQueue.isEmpty();
            }
            if (hasFreshPending) {
                triggerFlushPending(false);
            }
        }
        UiCallback cb = uiCallback;
        if (cb != null) cb.onStateChanged();
    }

    @Override
    public void onReceivedFile(String kind, String name, long size, String locationLabel) {
        lastNotifNote = "刚收到：" + name;
        refreshNotifLine();
        addHistoryEntry("in", kind, name, size, null, "已存入" + locationLabel);
        emitToast("收到文件：" + name);
    }

    @Override
    public void onReceivedText(String text) {
        mainHandler.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("LiteDrop", text));
                }
            } catch (Exception ignored) {}
        });
        String preview = text.length() > 18 ? (text.substring(0, 18) + "...") : text;
        lastNotifNote = "刚收到文字：" + preview;
        refreshNotifLine();
        addHistoryEntry("in", "text", "来自电脑的文字", text.getBytes(StandardCharsets.UTF_8).length, text, "已自动复制到手机剪贴板");
        emitToast("收到文字并已复制到剪贴板");
    }
}
