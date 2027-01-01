package com.litedrop.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.media.MediaScannerConnection;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;
import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class LiteDropServer {

    private static final String TAG = "LiteDropServer";
    public static final int DROP_PORT = 53318;
    public static final int UDP_INPUT_PORT = 53319;
    public static final String VERSION = "2.5.0";
    public static final String TOKEN = "litedrop-lan-v1";
    private static final String BEACON_RAW_URL = "";
    private static final String PREFS_NAME = "litedrop_prefs";
    private static final String KEY_LAST_PC_IP = "last_pc_ip";
    private static final String KEY_LAST_PC_IPS = "last_pc_ips";
    private static final String KEY_MANUAL_PC_IP = "manual_pc_ip";
    private static final int MAX_JSON_BODY_BYTES = 4 * 1024 * 1024;
    private static final long CHUNK_STALE_MAX_AGE_MS = 24L * 60L * 60L * 1000L;

    private static final Set<String> IMAGE_EXTS = new HashSet<>(Arrays.asList(
            ".jpg", ".jpeg", ".png", ".webp", ".gif", ".heic", ".heif", ".bmp", ".dng", ".raw"
    ));
    private static final Set<String> VIDEO_EXTS = new HashSet<>(Arrays.asList(
            ".mp4", ".mov", ".mkv", ".avi", ".webm", ".3gp", ".m4v", ".ts"
    ));

    private static final Map<String, String> EXTRA_MIME_MAP = new HashMap<>();
    static {
        EXTRA_MIME_MAP.put(".jpg", "image/jpeg");
        EXTRA_MIME_MAP.put(".jpeg", "image/jpeg");
        EXTRA_MIME_MAP.put(".png", "image/png");
        EXTRA_MIME_MAP.put(".webp", "image/webp");
        EXTRA_MIME_MAP.put(".gif", "image/gif");
        EXTRA_MIME_MAP.put(".heic", "image/heic");
        EXTRA_MIME_MAP.put(".heif", "image/heif");
        EXTRA_MIME_MAP.put(".bmp", "image/bmp");
        EXTRA_MIME_MAP.put(".dng", "image/x-adobe-dng");
        EXTRA_MIME_MAP.put(".raw", "image/x-raw");
        EXTRA_MIME_MAP.put(".mp4", "video/mp4");
        EXTRA_MIME_MAP.put(".m4v", "video/x-m4v");
        EXTRA_MIME_MAP.put(".mov", "video/quicktime");
        EXTRA_MIME_MAP.put(".mkv", "video/x-matroska");
        EXTRA_MIME_MAP.put(".avi", "video/x-msvideo");
        EXTRA_MIME_MAP.put(".webm", "video/webm");
        EXTRA_MIME_MAP.put(".3gp", "video/3gpp");
        EXTRA_MIME_MAP.put(".ts", "video/mp2t");
        EXTRA_MIME_MAP.put(".pdf", "application/pdf");
        EXTRA_MIME_MAP.put(".zip", "application/zip");
        EXTRA_MIME_MAP.put(".7z", "application/x-7z-compressed");
        EXTRA_MIME_MAP.put(".rar", "application/vnd.rar");
        EXTRA_MIME_MAP.put(".apk", "application/vnd.android.package-archive");
        EXTRA_MIME_MAP.put(".txt", "text/plain");
        EXTRA_MIME_MAP.put(".md", "text/markdown");
        EXTRA_MIME_MAP.put(".json", "application/json");
        EXTRA_MIME_MAP.put(".mp3", "audio/mpeg");
        EXTRA_MIME_MAP.put(".wav", "audio/wav");
        EXTRA_MIME_MAP.put(".flac", "audio/flac");
        EXTRA_MIME_MAP.put(".m4a", "audio/mp4");
        EXTRA_MIME_MAP.put(".doc", "application/msword");
        EXTRA_MIME_MAP.put(".docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        EXTRA_MIME_MAP.put(".xls", "application/vnd.ms-excel");
        EXTRA_MIME_MAP.put(".xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        EXTRA_MIME_MAP.put(".ppt", "application/vnd.ms-powerpoint");
        EXTRA_MIME_MAP.put(".pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
    }

    public interface Listener {
        void onPcStateChanged(boolean online, String pcIp, String pcName);
        void onReceivedFile(String kind, String name, long size, String locationLabel);
        void onReceivedText(String text);
    }

    private static final class ChunkUploadSession {
        final String uploadId;
        final String name;
        final long expectedSize;
        final String relPath;
        final String targetDir;
        final int chunkSize;
        final File tempDir;
        final long createdAt;

        ChunkUploadSession(String uploadId, String name, long expectedSize, String relPath, String targetDir, int chunkSize, File tempDir) {
            this.uploadId = uploadId;
            this.name = name;
            this.expectedSize = expectedSize;
            this.relPath = relPath;
            this.targetDir = targetDir;
            this.chunkSize = chunkSize;
            this.tempDir = tempDir;
            this.createdAt = System.currentTimeMillis();
        }
    }

    private final Context context;
    private final Listener listener;
    private final SharedPreferences prefs;
    private final ExecutorService pool = new ThreadPoolExecutor(
            4,
            24,
            60L,
            TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            new ThreadPoolExecutor.AbortPolicy()
    );
    private final ExecutorService udpInputPool = Executors.newSingleThreadExecutor();
    private final Object pcStateLock = new Object();
    private final ConcurrentHashMap<String, ChunkUploadSession> chunkSessions = new ConcurrentHashMap<>();

    private volatile boolean running = false;
    private volatile ServerSocket serverSocket;
    private volatile DatagramSocket udpSocket;
    private volatile DatagramSocket udpInputSocket;
    private WifiManager.MulticastLock multicastLock;

    private volatile String pcIp = "";
    private volatile String pcName = "";
    private volatile long pcLastSeen = 0L;
    private volatile boolean reportedOnline = false;
    private volatile String reportedPcIp = "";
    private volatile long lastCloudBeaconAt = 0L;
    private volatile long lastAnnounceAt = 0L;
    private volatile String lastLocalIpsKey = "";
    private volatile boolean powerSleepMode = false;
    private final Object sleepWakeLock = new Object();
    private ConnectivityManager.NetworkCallback networkCallback;

    public LiteDropServer(Context ctx, Listener listener) {
        this.context = ctx.getApplicationContext();
        this.listener = listener;
        this.prefs = this.context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public boolean isPowerSleepMode() {
        return powerSleepMode;
    }

    public void start() {
        if (running) return;
        running = true;
        cleanupStaleChunkDirs(CHUNK_STALE_MAX_AGE_MS);
        registerNetworkCallback();
        updatePowerSleepState(false);
        if (!powerSleepMode) {
            acquireMulticastLock();
        }
        pool.execute(this::runHttpServer);
        pool.execute(this::runUdpDiscovery);
        pool.execute(this::runUdpBeaconLoop);
        pool.execute(this::runProbeLoop);
    }

    public void stop() {
        running = false;
        unregisterNetworkCallback();
        synchronized (sleepWakeLock) {
            sleepWakeLock.notifyAll();
        }
        ServerSocket ss = serverSocket;
        serverSocket = null;
        try { if (ss != null) ss.close(); } catch (Exception ignored) {}
        DatagramSocket ds = udpSocket;
        udpSocket = null;
        try { if (ds != null) ds.close(); } catch (Exception ignored) {}
        DatagramSocket uis = udpInputSocket;
        udpInputSocket = null;
        try { if (uis != null) uis.close(); } catch (Exception ignored) {}
        releaseMulticastLock();
        LiteDropMediaFs.handleRing(context, true);
        pool.shutdownNow();
        udpInputPool.shutdownNow();
    }

    private void acquireMulticastLock() {
        try {
            WifiManager wm = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                if (multicastLock == null) {
                    multicastLock = wm.createMulticastLock("litedrop_udp");
                    multicastLock.setReferenceCounted(false);
                }
                if (!multicastLock.isHeld()) {
                    multicastLock.acquire();
                }
            }
        } catch (Exception ignored) {}
    }

    private void releaseMulticastLock() {
        try {
            if (multicastLock != null && multicastLock.isHeld()) {
                multicastLock.release();
            }
        } catch (Exception ignored) {}
    }

    private boolean hasLanOrVpnNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                Network[] nets = cm.getAllNetworks();
                if (nets != null) {
                    for (Network n : nets) {
                        NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                        if (nc == null) continue;
                        if (nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                                || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                                || nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                            return true;
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return !getLocalIps().isEmpty();
    }

    private void updatePowerSleepState(boolean triggerScanOnWake) {
        boolean shouldSleep = !hasLanOrVpnNetwork();
        boolean prev = powerSleepMode;
        powerSleepMode = shouldSleep;
        if (shouldSleep) {
            releaseMulticastLock();
            if (!prev) {
                Log.i(TAG, "No Wi-Fi/VPN detected — entering low-power sleep mode");
                boolean shouldNotifyOffline = false;
                synchronized (pcStateLock) {
                    if (reportedOnline) {
                        reportedOnline = false;
                        reportedPcIp = "";
                        shouldNotifyOffline = true;
                    }
                }
                if (shouldNotifyOffline) {
                    listener.onPcStateChanged(false, "", "");
                }
            }
        } else {
            acquireMulticastLock();
            if (prev) {
                Log.i(TAG, "Wi-Fi/VPN restored — waking up from low-power sleep mode");
                synchronized (sleepWakeLock) {
                    sleepWakeLock.notifyAll();
                }
                if (triggerScanOnWake) {
                    scanNow();
                }
            }
        }
    }

    private void registerNetworkCallback() {
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
                    .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                    .build();
            ConnectivityManager.NetworkCallback cb = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    updatePowerSleepState(true);
                }

                @Override
                public void onLost(Network network) {
                    updatePowerSleepState(false);
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities nc) {
                    updatePowerSleepState(true);
                }
            };
            cm.registerNetworkCallback(req, cb);
            networkCallback = cb;
        } catch (Exception e) {
            Log.w(TAG, "registerNetworkCallback failed: " + e.getMessage());
        }
    }

    private void unregisterNetworkCallback() {
        ConnectivityManager.NetworkCallback cb = networkCallback;
        networkCallback = null;
        if (cb == null) return;
        try {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) cm.unregisterNetworkCallback(cb);
        } catch (Exception ignored) {}
    }

    private void waitQuietly(long ms) throws InterruptedException {
        synchronized (sleepWakeLock) {
            sleepWakeLock.wait(ms);
        }
    }

    public boolean isPcOnline() {
        return !pcIp.isEmpty() && (System.currentTimeMillis() - pcLastSeen) < 16000L;
    }

    public String getPcIp() {
        return pcIp;
    }

    public String getPcName() {
        return pcName;
    }

    public String getManualPcIp() {
        return prefs.getString(KEY_MANUAL_PC_IP, "");
    }

    public String getLastPcIp() {
        return prefs.getString(KEY_LAST_PC_IP, "");
    }

    private List<String> getSavedPcIps() {
        List<String> list = new ArrayList<>();
        try {
            String raw = prefs.getString(KEY_LAST_PC_IPS, "[]");
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                String ip = arr.optString(i, "");
                if (!ip.isEmpty() && !list.contains(ip)) list.add(ip);
            }
        } catch (Exception ignored) {}
        String single = getLastPcIp();
        if (!single.isEmpty() && !list.contains(single)) list.add(single);
        return list;
    }

    private void savePcIpHistory(String ip) {
        if (ip == null || ip.isEmpty()) return;
        List<String> prev = getSavedPcIps();
        List<String> merged = new ArrayList<>();
        merged.add(ip);
        for (String old : prev) {
            if (!old.equals(ip) && merged.size() < 10) {
                merged.add(old);
            }
        }
        prefs.edit()
                .putString(KEY_LAST_PC_IP, ip)
                .putString(KEY_LAST_PC_IPS, new JSONArray(merged).toString())
                .apply();
    }

    private void safePoolExecute(Runnable task) {
        if (pool.isShutdown()) return;
        try {
            pool.execute(task);
        } catch (RejectedExecutionException ree) {
            Log.w(TAG, "Thread pool saturated, skipping background task");
        }
    }

    public boolean setManualPcIp(String rawIp) {
        String clean = rawIp == null ? "" : rawIp.trim().replaceFirst("^https?://", "").split(":")[0];
        if (!clean.isEmpty() && !clean.matches("^(\\d{1,3}\\.){3}\\d{1,3}$")) {
            return false;
        }
        prefs.edit().putString(KEY_MANUAL_PC_IP, clean).apply();
        if (!clean.isEmpty()) {
            safePoolExecute(() -> probeSingleIp(clean));
        }
        return true;
    }

    public String probeAndSavePairIps(List<String> ips) {
        if (ips == null || ips.isEmpty()) return "";
        List<String> valid = new ArrayList<>();
        for (String raw : ips) {
            if (raw == null) continue;
            String clean = raw.trim().replaceFirst("^https?://", "").split(":")[0];
            if (clean.matches("^(\\d{1,3}\\.){3}\\d{1,3}$") && !valid.contains(clean)) {
                valid.add(clean);
            }
        }
        if (valid.isEmpty()) return "";

        // Save all to history immediately so reconnect loop remembers LAN + Tailscale IPs
        for (int i = valid.size() - 1; i >= 0; i--) {
            savePcIpHistory(valid.get(i));
        }

        // Probe concurrently for fastest reachable IP
        AtomicReference<String> winner = new AtomicReference<>("");
        CountDownLatch latch = new CountDownLatch(1);
        CountDownLatch allDone = new CountDownLatch(valid.size());
        for (String cand : valid) {
            try {
                pool.execute(() -> {
                    try {
                        if (probeSingleIp(cand)) {
                            if (winner.compareAndSet("", cand)) {
                                prefs.edit().putString(KEY_MANUAL_PC_IP, cand).apply();
                                latch.countDown();
                            }
                        }
                    } finally {
                        allDone.countDown();
                    }
                });
            } catch (RejectedExecutionException ree) {
                allDone.countDown();
            }
        }
        try {
            if (!latch.await(1800, TimeUnit.MILLISECONDS)) {
                allDone.await(400, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException ignored) {}

        String best = winner.get();
        if (best.isEmpty()) {
            // Even if offline right now, save first IP as manual so background probe keeps trying
            prefs.edit().putString(KEY_MANUAL_PC_IP, valid.get(0)).apply();
            return "";
        }
        return best;
    }

    public void scanNow() {
        safePoolExecute(() -> {
            sendUdpBeacon();
            if (!probeCandidates()) {
                fetchCloudBeaconAndProbe(true);
            }
        });
    }

    public boolean sendUdpInput(String jsonPayload) {
        String targetIp = !pcIp.isEmpty() ? pcIp : getManualPcIp();
        if (targetIp == null || targetIp.isEmpty() || jsonPayload == null || jsonPayload.isEmpty()) {
            return false;
        }
        udpInputPool.execute(() -> {
            try {
                String finalPayload = jsonPayload;
                if (!finalPayload.contains("\"t\"")) {
                    JSONObject obj = new JSONObject(finalPayload);
                    obj.put("t", TOKEN);
                    finalPayload = obj.toString();
                }
                byte[] bytes = finalPayload.getBytes(StandardCharsets.UTF_8);
                DatagramSocket ds = udpInputSocket;
                if (ds == null || ds.isClosed()) {
                    ds = new DatagramSocket();
                    udpInputSocket = ds;
                }
                InetAddress addr = InetAddress.getByName(targetIp);
                ds.send(new DatagramPacket(bytes, bytes.length, addr, UDP_INPUT_PORT));
            } catch (Exception e) {
                Log.d(TAG, "sendUdpInput error: " + e.getMessage());
            }
        });
        return true;
    }

    private void markPcSeen(String ip, String name) {
        if (ip == null || ip.isEmpty() || "127.0.0.1".equals(ip)) return;
        boolean shouldNotify = false;
        String notifyIp;
        String notifyName;
        synchronized (pcStateLock) {
            pcIp = ip;
            if (name != null && !name.isEmpty()) {
                pcName = name;
            } else if (pcName.isEmpty()) {
                pcName = "我的电脑";
            }
            pcLastSeen = System.currentTimeMillis();
            if (!reportedOnline || !ip.equals(reportedPcIp)) {
                reportedOnline = true;
                reportedPcIp = ip;
                shouldNotify = true;
            }
            notifyIp = pcIp;
            notifyName = pcName;
        }
        savePcIpHistory(ip);
        if (shouldNotify) {
            listener.onPcStateChanged(true, notifyIp, notifyName);
            safePoolExecute(() -> announceToPc(ip));
        }
    }

    private void runHttpServer() {
        while (running) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(DROP_PORT));
                serverSocket = ss;
                Log.i(TAG, "HTTP server bound on port " + DROP_PORT);
                while (running && !ss.isClosed()) {
                    Socket client = ss.accept();
                    try {
                        pool.execute(() -> handleHttpClient(client));
                    } catch (RejectedExecutionException ree) {
                        Log.w(TAG, "Thread pool saturated, rejecting HTTP client");
                        try { client.close(); } catch (Exception ignored) {}
                    }
                }
            } catch (Exception e) {
                if (running) {
                    Log.e(TAG, "HTTP server bind/accept failed on port " + DROP_PORT + ", retrying in 2s", e);
                }
            } finally {
                if (ss != null) {
                    try { ss.close(); } catch (Exception ignored) {}
                }
                if (serverSocket == ss) {
                    serverSocket = null;
                }
            }
            if (running) {
                try { Thread.sleep(2000); } catch (InterruptedException ie) { break; }
            }
        }
    }

    private Map<String, String> parseQueryParams(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) return map;
        String[] pairs = query.split("&");
        for (String p : pairs) {
            if (p.isEmpty()) continue;
            int eq = p.indexOf('=');
            try {
                if (eq >= 0) {
                    String k = URLDecoder.decode(p.substring(0, eq), "UTF-8");
                    String v = URLDecoder.decode(p.substring(eq + 1), "UTF-8");
                    map.put(k, v);
                } else {
                    map.put(URLDecoder.decode(p, "UTF-8"), "");
                }
            } catch (Exception ignored) {}
        }
        return map;
    }

    private int[] readBatteryStatus() {
        int level = -1;
        int charging = 0;
        try {
            IntentFilter ifilter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
            Intent batteryStatus = context.registerReceiver(null, ifilter);
            if (batteryStatus != null) {
                int lv = batteryStatus.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = batteryStatus.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                if (lv >= 0 && sc > 0) {
                    level = Math.max(0, Math.min(100, Math.round((lv * 100f) / sc)));
                }
                int status = batteryStatus.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int plugged = batteryStatus.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                if (status == BatteryManager.BATTERY_STATUS_CHARGING
                        || status == BatteryManager.BATTERY_STATUS_FULL
                        || plugged != 0) {
                    charging = 1;
                }
            }
            if (level < 0) {
                BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
                if (bm != null) {
                    int cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    if (cap >= 0 && cap <= 100) level = cap;
                }
            }
        } catch (Exception ignored) {}
        return new int[]{level, charging};
    }

    private void handleHttpClient(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(30000);
            BufferedInputStream in = new BufferedInputStream(s.getInputStream(), 65536);
            OutputStream out = s.getOutputStream();

            String headerBlock = readHeadersRaw(in);
            if (headerBlock == null || headerBlock.isEmpty()) return;

            String[] lines = headerBlock.split("\r\n");
            if (lines.length == 0) return;
            String[] reqParts = lines[0].split(" ");
            if (reqParts.length < 2) return;
            String method = reqParts[0].toUpperCase(Locale.ROOT);
            String fullPath = reqParts[1];
            String path = fullPath;
            String queryStr = "";
            int qIdx = fullPath.indexOf('?');
            if (qIdx >= 0) {
                path = fullPath.substring(0, qIdx);
                queryStr = fullPath.substring(qIdx + 1);
            }
            Map<String, String> query = parseQueryParams(queryStr);

            Map<String, String> headers = new HashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    String k = lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
                    String v = lines[i].substring(colon + 1).trim();
                    headers.put(k, v);
                }
            }

            if ("OPTIONS".equals(method)) {
                String preflight = "HTTP/1.1 204 No Content\r\n"
                        + "Access-Control-Allow-Origin: *\r\n"
                        + "Access-Control-Allow-Methods: GET, POST, PUT, DELETE, HEAD, OPTIONS\r\n"
                        + "Access-Control-Allow-Headers: Content-Type, X-LiteDrop-Token, X-File-Name, Range\r\n"
                        + "Access-Control-Max-Age: 86400\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(preflight.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }

            String remoteIp = s.getInetAddress() != null ? s.getInetAddress().getHostAddress() : "";

            // ---- Ping (v1.1 + v2.0, unauthenticated) ----
            if ("GET".equals(method) && ("/litedrop/ping".equals(path) || "/api/ping".equals(path))) {
                if (remoteIp != null && !remoteIp.isEmpty() && !"127.0.0.1".equals(remoteIp)) {
                    pool.execute(() -> probeSingleIp(remoteIp));
                }
                int[] bat = readBatteryStatus();
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("app", "litedrop");
                resp.put("role", "phone");
                resp.put("version", VERSION);
                resp.put("name", Build.MODEL);
                resp.put("port", DROP_PORT);
                resp.put("battery", bat[0]);
                resp.put("charging", bat[1] == 1);
                resp.put("hasAllFilesPerm", LiteDropMediaFs.hasAllFilesPermission());
                resp.put("notifAccessGranted", LiteDropNotifService.isNotificationAccessEnabled(context));
                resp.put("notifMirrorEnabled", LiteDropNotifService.isMirrorEnabled(context));
                resp.put("notifListenerConnected", LiteDropNotifService.isListenerConnected());
                writeJsonResponse(out, 200, resp.toString());
                return;
            }

            // ---- Auth Check (header OR ?token=) ----
            String token = headers.get("x-litedrop-token");
            if (token == null || token.isEmpty()) token = query.get("token");
            if (!TOKEN.equals(token)) {
                writeJsonResponse(out, 403, "{\"ok\":false,\"error\":\"Forbidden\"}");
                return;
            }

            if (remoteIp != null && !remoteIp.isEmpty() && !"127.0.0.1".equals(remoteIp)) {
                markPcSeen(remoteIp, pcName);
            }

            String te = headers.get("transfer-encoding");
            boolean isChunked = te != null && te.toLowerCase(Locale.ROOT).contains("chunked");
            long contentLength = -1L;
            if (!isChunked && headers.containsKey("content-length")) {
                try {
                    contentLength = Long.parseLong(headers.get("content-length"));
                } catch (Exception ignored) {}
            }

            // ---- Notification Listener Rebind & Test (v2.2) ----
            if ("POST".equals(method) && ("/litedrop/notify/rebind".equals(path) || "/api/notify/rebind".equals(path))) {
                boolean triggered = LiteDropNotifService.ensureListenerBound(context, true);
                if (triggered && !LiteDropNotifService.isListenerConnected()) {
                    try { Thread.sleep(700L); } catch (InterruptedException ignored) {}
                }
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("triggered", triggered);
                resp.put("notifAccessGranted", LiteDropNotifService.isNotificationAccessEnabled(context));
                resp.put("notifMirrorEnabled", LiteDropNotifService.isMirrorEnabled(context));
                resp.put("notifListenerConnected", LiteDropNotifService.isListenerConnected());
                writeJsonResponse(out, 200, resp.toString());
                return;
            }

            if ("POST".equals(method) && ("/litedrop/notify/test".equals(path) || "/api/notify/test".equals(path))) {
                JSONObject resp = LiteDropNotifService.sendTestNotification(context);
                writeJsonResponse(out, 200, resp.toString());
                return;
            }

            // ---- v1.1 Streaming Upload ----
            if ("POST".equals(method) && "/litedrop/upload".equals(path)) {
                String rawName = headers.get("x-file-name");
                String fileName = "file_" + System.currentTimeMillis();
                if (rawName != null && !rawName.isEmpty()) {
                    try {
                        fileName = URLDecoder.decode(rawName, "UTF-8");
                    } catch (Exception e) {
                        fileName = rawName;
                    }
                }
                fileName = sanitizeFileName(fileName);
                SaveResult res = saveIncomingFile(in, contentLength, isChunked, fileName);
                if (res.ok) {
                    JSONObject resp = new JSONObject();
                    resp.put("ok", true);
                    resp.put("name", res.name);
                    resp.put("size", res.size);
                    resp.put("locationLabel", res.locationLabel);
                    writeJsonResponse(out, 200, resp.toString());
                    listener.onReceivedFile(res.kind, res.name, res.size, res.locationLabel);
                } else {
                    writeJsonResponse(out, 500, "{\"ok\":false,\"error\":\"Save failed\"}");
                }
                return;
            }

            // ---- Text & Link Handoff (v1.1 + v2.0) ----
            if ("POST".equals(method) && ("/litedrop/text".equals(path) || "/api/text".equals(path))) {
                byte[] buf = readBodyBytes(in, contentLength, isChunked, MAX_JSON_BODY_BYTES);
                if (buf == null || buf.length == 0) {
                    writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Empty body\"}");
                    return;
                }
                JSONObject body = new JSONObject(new String(buf, StandardCharsets.UTF_8));
                String text = body.optString("text", "");
                boolean openUrl = body.optBoolean("openUrl", false);
                if (text.trim().isEmpty()) {
                    writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Empty text\"}");
                    return;
                }
                boolean opened = false;
                if (openUrl) {
                    String trimmed = text.trim();
                    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                        opened = openUrlInBrowser(trimmed);
                    }
                }
                listener.onReceivedText(text);
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("opened", opened);
                writeJsonResponse(out, 200, resp.toString());
                return;
            }

            // ---- v2.0 Resumable Chunked Upload ----
            if ("POST".equals(method) && "/api/upload/init".equals(path)) {
                handleChunkInit(in, contentLength, isChunked, out);
                return;
            }
            if ("PUT".equals(method) && "/api/upload/chunk".equals(path)) {
                s.setSoTimeout(60000);
                handleChunkPut(in, contentLength, isChunked, query, out);
                return;
            }
            if ("POST".equals(method) && "/api/upload/complete".equals(path)) {
                s.setSoTimeout(60000);
                handleChunkComplete(in, contentLength, isChunked, out);
                return;
            }

            // ---- v2.0 Gallery & Thumbnails ----
            if ("GET".equals(method) && "/api/gallery".equals(path)) {
                String filter = query.getOrDefault("filter", "all");
                int offset = parseIntSafe(query.get("offset"), 0);
                int limit = parseIntSafe(query.get("limit"), 60);
                JSONObject resp = LiteDropMediaFs.queryGallery(context, filter, offset, limit);
                writeJsonResponse(out, 200, resp.toString());
                return;
            }
            if ("GET".equals(method) && "/api/gallery/thumb".equals(path)) {
                long id = parseLongSafe(query.get("id"), 0L);
                String p = query.get("path");
                File thumb = LiteDropMediaFs.getOrCreateThumb(context, id, p);
                if (thumb == null || !thumb.exists()) {
                    writeJsonResponse(out, 404, "{\"ok\":false,\"error\":\"Thumb not found\"}");
                    return;
                }
                writeBinaryFileResponse(out, thumb, "image/jpeg", "public, max-age=86400");
                return;
            }

            // ---- v2.0 File Stream with HTTP Range ----
            if (("GET".equals(method) || "HEAD".equals(method)) && "/api/file/stream".equals(path)) {
                String filePath = query.get("path");
                long mediaId = parseLongSafe(query.get("id"), 0L);
                if ((filePath == null || filePath.isEmpty()) && mediaId > 0) {
                    filePath = lookupMediaPathById(mediaId);
                }
                File f = LiteDropMediaFs.resolveSafeSdcardFile(filePath);
                if (f == null || !f.exists() || !f.isFile()) {
                    writeJsonResponse(out, 404, "{\"ok\":false,\"error\":\"File not found\"}");
                    return;
                }
                String mime = inferMimeStatic(f.getName());
                boolean asDownload = "1".equals(query.get("download")) || "true".equalsIgnoreCase(query.get("download"));
                LiteDropMediaFs.streamFileWithRange(out, f, mime, headers.get("range"), "HEAD".equals(method), asDownload);
                return;
            }

            // ---- v2.0 /sdcard File Manager ----
            if ("GET".equals(method) && "/api/fs/list".equals(path)) {
                String reqPath = query.get("path");
                String q = query.get("q");
                JSONObject resp = LiteDropMediaFs.listDirectory(reqPath, q);
                writeJsonResponse(out, 200, resp.toString());
                return;
            }
            if ("POST".equals(method) && "/api/fs/mkdir".equals(path)) {
                byte[] buf = readBodyBytes(in, contentLength, isChunked, MAX_JSON_BODY_BYTES);
                JSONObject body = new JSONObject(new String(buf != null ? buf : new byte[0], StandardCharsets.UTF_8));
                String targetPath = body.optString("path", "");
                if (targetPath.isEmpty()) {
                    String parent = body.optString("parent", "");
                    String name = sanitizeFileName(body.optString("name", ""));
                    if (!parent.isEmpty() && !name.isEmpty()) {
                        targetPath = new File(parent, name).getAbsolutePath();
                    }
                }
                File dir = LiteDropMediaFs.resolveSafeSdcardFile(targetPath);
                if (dir == null) {
                    writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Invalid path\"}");
                    return;
                }
                boolean ok = dir.exists() || dir.mkdirs();
                JSONObject resp = new JSONObject();
                resp.put("ok", ok);
                resp.put("path", dir.getAbsolutePath());
                writeJsonResponse(out, ok ? 200 : 500, resp.toString());
                return;
            }
            if ("POST".equals(method) && "/api/fs/delete".equals(path)) {
                byte[] buf = readBodyBytes(in, contentLength, isChunked, MAX_JSON_BODY_BYTES);
                JSONObject body = new JSONObject(new String(buf != null ? buf : new byte[0], StandardCharsets.UTF_8));
                int deleted = 0;
                int failed = 0;
                String single = body.optString("path", "");
                if (!single.isEmpty()) {
                    if (LiteDropMediaFs.deletePathAndMediaStore(context, single)) deleted++;
                    else failed++;
                }
                JSONArray paths = body.optJSONArray("paths");
                if (paths != null) {
                    for (int i = 0; i < paths.length(); i++) {
                        String p = paths.optString(i, "");
                        if (p.isEmpty()) continue;
                        if (LiteDropMediaFs.deletePathAndMediaStore(context, p)) deleted++;
                        else failed++;
                    }
                }
                JSONArray ids = body.optJSONArray("ids");
                if (ids != null) {
                    for (int i = 0; i < ids.length(); i++) {
                        long id = ids.optLong(i, 0L);
                        if (id <= 0) continue;
                        if (LiteDropMediaFs.deleteMediaId(context, id)) deleted++;
                        else failed++;
                    }
                }
                JSONObject resp = new JSONObject();
                resp.put("ok", deleted > 0 || failed == 0);
                resp.put("deleted", deleted);
                resp.put("failed", failed);
                writeJsonResponse(out, 200, resp.toString());
                return;
            }
            if ("POST".equals(method) && "/api/fs/zip".equals(path)) {
                byte[] buf = readBodyBytes(in, contentLength, isChunked, MAX_JSON_BODY_BYTES);
                JSONObject body = new JSONObject(new String(buf != null ? buf : new byte[0], StandardCharsets.UTF_8));
                JSONArray paths = body.optJSONArray("paths");
                String zipName = body.optString("name", "litedrop_files.zip");
                List<File> files = new ArrayList<>();
                if (paths != null) {
                    for (int i = 0; i < paths.length(); i++) {
                        File f = LiteDropMediaFs.resolveSafeSdcardFile(paths.optString(i, ""));
                        if (f != null && f.exists()) files.add(f);
                    }
                }
                if (files.isEmpty()) {
                    writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"No valid files\"}");
                    return;
                }
                LiteDropMediaFs.streamZipResponse(out, files, zipName);
                return;
            }

            // ---- v2.0 Storage Audit ----
            if ("GET".equals(method) && "/api/storage/audit".equals(path)) {
                JSONObject resp = LiteDropMediaFs.runStorageAudit();
                writeJsonResponse(out, 200, resp.toString());
                return;
            }

            // ---- v2.0 Device Ring & Screen ----
            if ("POST".equals(method) && "/api/device/ring".equals(path)) {
                boolean stop = false;
                if (contentLength > 0 || isChunked) {
                    byte[] buf = readBodyBytes(in, contentLength, isChunked, 65536);
                    if (buf != null && buf.length > 0) {
                        try {
                            JSONObject body = new JSONObject(new String(buf, StandardCharsets.UTF_8));
                            stop = body.optBoolean("stop", false);
                        } catch (Exception ignored) {}
                    }
                }
                LiteDropMediaFs.handleRing(context, stop);
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("ringing", !stop);
                writeJsonResponse(out, 200, resp.toString());
                return;
            }
            if ("POST".equals(method) && "/api/device/screen".equals(path)) {
                String action = "wake";
                if (contentLength > 0 || isChunked) {
                    byte[] buf = readBodyBytes(in, contentLength, isChunked, 65536);
                    if (buf != null && buf.length > 0) {
                        try {
                            JSONObject body = new JSONObject(new String(buf, StandardCharsets.UTF_8));
                            action = body.optString("action", "wake");
                        } catch (Exception ignored) {}
                    }
                }
                if ("wake".equalsIgnoreCase(action) || "toggle".equalsIgnoreCase(action)) {
                    LiteDropMediaFs.wakeScreen(context);
                }
                JSONObject resp = new JSONObject();
                resp.put("ok", true);
                resp.put("action", action);
                writeJsonResponse(out, 200, resp.toString());
                return;
            }

            writeJsonResponse(out, 404, "{\"ok\":false,\"error\":\"Not Found\"}");
        } catch (Exception e) {
            Log.d(TAG, "HTTP client closed/error: " + e.getMessage());
        }
    }

    private void cleanupStaleChunkDirs(long maxAgeMs) {
        try {
            File chunksRoot = new File(context.getCacheDir(), "chunks");
            if (!chunksRoot.exists() || !chunksRoot.isDirectory()) return;
            File[] dirs = chunksRoot.listFiles();
            if (dirs == null) return;
            long now = System.currentTimeMillis();
            for (File dir : dirs) {
                if (!dir.isDirectory()) continue;
                long latestMod = dir.lastModified();
                File[] children = dir.listFiles();
                if (children != null) {
                    for (File c : children) {
                        if (c.lastModified() > latestMod) {
                            latestMod = c.lastModified();
                        }
                    }
                }
                if ((now - latestMod) > maxAgeMs) {
                    chunkSessions.remove(dir.getName());
                    deleteDirQuietly(dir);
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "cleanupStaleChunkDirs failed: " + e.getMessage());
        }
    }

    // ---- Chunked Upload Handlers ----
    private void handleChunkInit(InputStream in, long contentLength, boolean isChunked, OutputStream out) throws Exception {
        cleanupStaleChunkDirs(CHUNK_STALE_MAX_AGE_MS);
        byte[] buf = readBodyBytes(in, contentLength, isChunked, MAX_JSON_BODY_BYTES);
        if (buf == null || buf.length == 0) {
            writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Empty body\"}");
            return;
        }
        JSONObject body = new JSONObject(new String(buf, StandardCharsets.UTF_8));
        String uploadId = body.optString("uploadId", "").trim();
        if (uploadId.isEmpty()) uploadId = UUID.randomUUID().toString().replace("-", "");
        uploadId = uploadId.replaceAll("[^a-zA-Z0-9_-]", "_");

        String name = sanitizeFileName(body.optString("name", "file_" + System.currentTimeMillis()));
        long size = body.optLong("size", 0L);
        String relPath = body.optString("relPath", "").trim();
        String targetDir = body.optString("targetDir", "").trim();
        int chunkSize = body.optInt("chunkSize", 2 * 1024 * 1024);
        if (chunkSize <= 0) chunkSize = 2 * 1024 * 1024;

        File tempDir = new File(new File(context.getCacheDir(), "chunks"), uploadId);
        if (!tempDir.exists()) tempDir.mkdirs();

        ChunkUploadSession session = new ChunkUploadSession(uploadId, name, size, relPath, targetDir, chunkSize, tempDir);
        chunkSessions.put(uploadId, session);

        JSONArray existing = new JSONArray();
        File[] parts = tempDir.listFiles();
        if (parts != null) {
            for (File p : parts) {
                String fn = p.getName();
                if (fn.startsWith("chunk_") && fn.endsWith(".part") && p.isFile()) {
                    try {
                        int idx = Integer.parseInt(fn.substring(6, fn.length() - 5));
                        if (idx < 0) continue;
                        if (size > 0L) {
                            long offset = (long) idx * chunkSize;
                            if (offset >= size) continue;
                            long expectedLen = Math.min((long) chunkSize, size - offset);
                            if (p.length() != expectedLen) continue;
                        } else if (idx > 0 || p.length() != 0L) {
                            continue;
                        }
                        existing.put(idx);
                    } catch (NumberFormatException ignored) {}
                }
            }
        }

        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("uploadId", uploadId);
        resp.put("chunkSize", chunkSize);
        resp.put("receivedChunks", existing);
        writeJsonResponse(out, 200, resp.toString());
    }

    private void handleChunkPut(InputStream in, long contentLength, boolean isChunked, Map<String, String> query, OutputStream out) throws Exception {
        String uploadId = query.get("uploadId");
        int index = parseIntSafe(query.get("index"), -1);
        if (uploadId == null || uploadId.isEmpty() || index < 0) {
            writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Missing uploadId or index\"}");
            return;
        }
        String cleanId = uploadId.replaceAll("[^a-zA-Z0-9_-]", "_");
        ChunkUploadSession session = chunkSessions.get(cleanId);
        File tempDir = session != null
                ? session.tempDir
                : new File(new File(context.getCacheDir(), "chunks"), cleanId);
        if (!tempDir.exists()) tempDir.mkdirs();

        File partFile = new File(tempDir, String.format(Locale.US, "chunk_%06d.part", index));
        File tmpFile = new File(tempDir, String.format(Locale.US, "chunk_%06d.uploading", index));
        long written;
        try {
            try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                written = isChunked
                        ? copyChunkedStream(in, fos, -1L)
                        : copyStreamExact(in, fos, contentLength);
                fos.flush();
            }
            if (!isChunked && contentLength >= 0L && written != contentLength) {
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
                writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Incomplete chunk upload\"}");
                return;
            }
            if (partFile.exists()) {
                //noinspection ResultOfMethodCallIgnored
                partFile.delete();
            }
            if (!tmpFile.renameTo(partFile)) {
                //noinspection ResultOfMethodCallIgnored
                tmpFile.delete();
                writeJsonResponse(out, 500, "{\"ok\":false,\"error\":\"Failed to finalize chunk file\"}");
                return;
            }
            //noinspection ResultOfMethodCallIgnored
            tempDir.setLastModified(System.currentTimeMillis());
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            tmpFile.delete();
            throw e;
        }
        JSONObject resp = new JSONObject();
        resp.put("ok", true);
        resp.put("uploadId", cleanId);
        resp.put("index", index);
        resp.put("receivedBytes", written);
        writeJsonResponse(out, 200, resp.toString());
    }

    private void handleChunkComplete(InputStream in, long contentLength, boolean isChunked, OutputStream out) throws Exception {
        byte[] buf = readBodyBytes(in, contentLength, isChunked, MAX_JSON_BODY_BYTES);
        if (buf == null || buf.length == 0) {
            writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"Empty body\"}");
            return;
        }
        JSONObject body = new JSONObject(new String(buf, StandardCharsets.UTF_8));
        String rawUploadId = body.optString("uploadId", "").trim();
        String uploadId = rawUploadId.replaceAll("[^a-zA-Z0-9_-]", "_");
        ChunkUploadSession session = chunkSessions.remove(uploadId);
        if (session == null || !session.tempDir.exists()) {
            if (!uploadId.isEmpty()) {
                File orphanDir = new File(new File(context.getCacheDir(), "chunks"), uploadId);
                if (orphanDir.exists()) {
                    deleteDirQuietly(orphanDir);
                }
            }
            writeJsonResponse(out, 404, "{\"ok\":false,\"error\":\"Upload session not found\"}");
            return;
        }

        File[] parts = session.tempDir.listFiles((d, fn) -> fn.startsWith("chunk_") && fn.endsWith(".part"));
        if (parts == null || parts.length == 0) {
            deleteDirQuietly(session.tempDir);
            writeJsonResponse(out, 400, "{\"ok\":false,\"error\":\"No chunks uploaded\"}");
            return;
        }
        Arrays.sort(parts, Comparator.comparing(File::getName));

        long totalSize = 0L;
        for (File p : parts) totalSize += p.length();

        String cleanRel = sanitizeRelPath(session.relPath);
        File directDest = null;
        String locationLabel = "";
        if (session.targetDir != null && !session.targetDir.isEmpty()) {
            File baseDir = LiteDropMediaFs.resolveSafeSdcardFile(session.targetDir);
            if (baseDir != null) {
                directDest = cleanRel.isEmpty() ? new File(baseDir, session.name) : new File(baseDir, cleanRel);
                locationLabel = baseDir.getName();
            }
        } else if (!cleanRel.isEmpty() && cleanRel.contains("/") && LiteDropMediaFs.hasAllFilesPermission()) {
            File baseDir = new File(new File(LiteDropMediaFs.getSdcardRoot(), Environment.DIRECTORY_DOWNLOADS), "轻传");
            directDest = new File(baseDir, cleanRel);
            locationLabel = "手机下载 / 轻传";
        }

        SaveResult res;
        if (directDest != null) {
            res = assembleToDirectFile(parts, directDest, session.name, locationLabel);
        } else {
            res = assembleToMediaStore(parts, totalSize, session.name);
        }
        deleteDirQuietly(session.tempDir);

        if (res.ok) {
            JSONObject resp = new JSONObject();
            resp.put("ok", true);
            resp.put("name", res.name);
            resp.put("size", res.size);
            resp.put("path", res.path != null ? res.path : "");
            resp.put("locationLabel", res.locationLabel);
            writeJsonResponse(out, 200, resp.toString());
            listener.onReceivedFile(res.kind, res.name, res.size, res.locationLabel);
        } else {
            writeJsonResponse(out, 500, "{\"ok\":false,\"error\":\"Assemble failed\"}");
        }
    }

    private SaveResult assembleToDirectFile(File[] parts, File dest, String displayName, String locationLabel) {
        SaveResult res = new SaveResult();
        res.name = displayName;
        res.kind = inferKindStatic(displayName);
        res.locationLabel = (locationLabel != null && !locationLabel.isEmpty()) ? locationLabel : "手机存储";
        try {
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            long total = 0L;
            byte[] buf = new byte[65536];
            try (FileOutputStream fos = new FileOutputStream(dest)) {
                for (File part : parts) {
                    try (FileInputStream fis = new FileInputStream(part)) {
                        int n;
                        while ((n = fis.read(buf)) >= 0) {
                            if (n > 0) {
                                fos.write(buf, 0, n);
                                total += n;
                            }
                        }
                    }
                }
                fos.flush();
            }
            MediaScannerConnection.scanFile(context, new String[]{dest.getAbsolutePath()}, null, null);
            res.size = total;
            res.path = dest.getAbsolutePath();
            res.ok = true;
        } catch (Exception e) {
            Log.w(TAG, "assembleToDirectFile failed: " + e.getMessage());
            res.ok = false;
        }
        return res;
    }

    private SaveResult assembleToMediaStore(File[] parts, long totalLen, String fileName) {
        InputStream combined = new InputStream() {
            int idx = 0;
            FileInputStream cur = null;

            private boolean ensureOpen() throws IOException {
                while (cur == null) {
                    if (idx >= parts.length) return false;
                    cur = new FileInputStream(parts[idx++]);
                }
                return true;
            }

            @Override
            public int read() throws IOException {
                byte[] b = new byte[1];
                int n = read(b, 0, 1);
                return n < 0 ? -1 : (b[0] & 0xFF);
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                while (ensureOpen()) {
                    int n = cur.read(b, off, len);
                    if (n >= 0) return n;
                    cur.close();
                    cur = null;
                }
                return -1;
            }

            @Override
            public void close() throws IOException {
                if (cur != null) {
                    cur.close();
                    cur = null;
                }
            }
        };
        try {
            return saveIncomingFile(combined, totalLen, false, fileName);
        } finally {
            try { combined.close(); } catch (Exception ignored) {}
        }
    }

    private String sanitizeRelPath(String relPath) {
        if (relPath == null || relPath.trim().isEmpty()) return "";
        String norm = relPath.replace('\\', '/');
        String[] segs = norm.split("/");
        List<String> clean = new ArrayList<>();
        for (String s : segs) {
            String t = s.trim();
            if (t.isEmpty() || ".".equals(t) || "..".equals(t)) continue;
            clean.add(t.replaceAll("[<>:\"|?*\\x00-\\x1f]", "_"));
        }
        return String.join("/", clean);
    }

    private void deleteDirQuietly(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] list = dir.listFiles();
        if (list != null) {
            for (File f : list) {
                if (f.isDirectory()) deleteDirQuietly(f);
                else //noinspection ResultOfMethodCallIgnored
                    f.delete();
            }
        }
        //noinspection ResultOfMethodCallIgnored
        dir.delete();
    }

    private String lookupMediaPathById(long mediaId) {
        try (Cursor c = context.getContentResolver().query(
                MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.Files.FileColumns.DATA},
                MediaStore.Files.FileColumns._ID + "=?",
                new String[]{String.valueOf(mediaId)},
                null)) {
            if (c != null && c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {}
        return "";
    }

    public boolean openUrlInBrowser(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(trimmed));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "openUrlInBrowser failed: " + e.getMessage());
            return false;
        }
    }

    private byte[] readBodyBytes(InputStream in, long contentLength, boolean isChunked, int maxBytes) throws IOException {
        if (isChunked) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            copyChunkedStream(in, baos, maxBytes);
            return baos.toByteArray();
        }
        if (contentLength <= 0 || contentLength > maxBytes) {
            return new byte[0];
        }
        return readExactBytes(in, (int) contentLength);
    }

    private int parseIntSafe(String s, int def) {
        if (s == null || s.isEmpty()) return def;
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return def; }
    }

    private long parseLongSafe(String s, long def) {
        if (s == null || s.isEmpty()) return def;
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return def; }
    }

    private String readHeadersRaw(InputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int state = 0; // match \r\n\r\n
        while (baos.size() < 16384) {
            int b = in.read();
            if (b < 0) return null;
            baos.write(b);
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = (b == '\r') ? 1 : 0;
        }
        return baos.toString("UTF-8");
    }

    private String readAsciiLine(InputStream in, int maxLen) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        int prev = -1;
        while (baos.size() < maxLen) {
            int b = in.read();
            if (b < 0) {
                if (baos.size() == 0) return null;
                throw new EOFException("Unexpected EOF while reading line");
            }
            if (b == '\n') {
                byte[] arr = baos.toByteArray();
                int len = arr.length;
                if (len > 0 && prev == '\r') len--;
                return new String(arr, 0, len, StandardCharsets.US_ASCII);
            }
            baos.write(b);
            prev = b;
        }
        throw new IOException("Chunk header line too long");
    }

    private byte[] readExactBytes(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) throw new EOFException("Unexpected EOF while reading exact bytes");
            off += n;
        }
        return buf;
    }

    private long copyChunkedStream(InputStream in, OutputStream out, long maxBytes) throws IOException {
        byte[] buf = new byte[65536];
        long total = 0L;
        while (true) {
            String sizeLine = readAsciiLine(in, 4096);
            if (sizeLine == null) {
                throw new EOFException("Unexpected EOF before chunk size");
            }
            int semi = sizeLine.indexOf(';');
            String hexPart = (semi >= 0 ? sizeLine.substring(0, semi) : sizeLine).trim();
            if (hexPart.isEmpty()) {
                throw new IOException("Empty chunk size");
            }
            long chunkSize;
            try {
                chunkSize = Long.parseLong(hexPart, 16);
            } catch (NumberFormatException nfe) {
                throw new IOException("Invalid chunk size: " + hexPart, nfe);
            }
            if (chunkSize < 0) {
                throw new IOException("Negative chunk size");
            }
            if (chunkSize == 0L) {
                while (true) {
                    String trailer = readAsciiLine(in, 4096);
                    if (trailer == null || trailer.isEmpty()) break;
                }
                return total;
            }
            long remaining = chunkSize;
            while (remaining > 0) {
                int toRead = (int) Math.min(buf.length, remaining);
                int n = in.read(buf, 0, toRead);
                if (n < 0) {
                    throw new EOFException("Unexpected EOF inside chunk data");
                }
                if (maxBytes > 0 && total + n > maxBytes) {
                    throw new IOException("Chunked payload exceeds maxBytes=" + maxBytes);
                }
                out.write(buf, 0, n);
                remaining -= n;
                total += n;
            }
            int c1 = in.read();
            if (c1 == '\r') {
                int c2 = in.read();
                if (c2 != '\n') throw new IOException("Malformed chunk CRLF");
            } else if (c1 != '\n') {
                throw new IOException("Missing chunk delimiter");
            }
        }
    }

    private void writeJsonResponse(OutputStream out, int code, String json) throws Exception {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        String statusText = code == 200 ? "OK" : (code == 403 ? "Forbidden" : (code == 404 ? "Not Found" : "Error"));
        String head = "HTTP/1.1 " + code + " " + statusText + "\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: " + body.length + "\r\n" +
                "Access-Control-Allow-Origin: *\r\n" +
                "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }

    private void writeBinaryFileResponse(OutputStream out, File file, String contentType, String cacheControl) throws IOException {
        long len = file.length();
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 200 OK\r\n");
        sb.append("Content-Type: ").append(contentType).append("\r\n");
        sb.append("Content-Length: ").append(len).append("\r\n");
        if (cacheControl != null && !cacheControl.isEmpty()) {
            sb.append("Cache-Control: ").append(cacheControl).append("\r\n");
        }
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Connection: close\r\n\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
        byte[] buf = new byte[32768];
        try (FileInputStream fis = new FileInputStream(file)) {
            int n;
            while ((n = fis.read(buf)) >= 0) {
                if (n > 0) out.write(buf, 0, n);
            }
        }
        out.flush();
    }

    private static class SaveResult {
        boolean ok;
        String kind;
        String name;
        long size;
        String path;
        String locationLabel;
    }

    public static String inferKindStatic(String name) {
        if (name == null) return "file";
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot).toLowerCase(Locale.ROOT) : "";
        if (IMAGE_EXTS.contains(ext)) return "image";
        if (VIDEO_EXTS.contains(ext)) return "video";
        if (".apk".equals(ext)) return "apk";
        return "file";
    }

    public static String inferMimeStatic(String name) {
        if (name == null) return "application/octet-stream";
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot).toLowerCase(Locale.ROOT) : "";
        if (!ext.isEmpty()) {
            String mapped = EXTRA_MIME_MAP.get(ext);
            if (mapped != null) return mapped;
            String noDot = ext.substring(1);
            if (!noDot.isEmpty()) {
                String sysMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(noDot);
                if (sysMime != null && !sysMime.isEmpty()) return sysMime;
            }
        }
        if (IMAGE_EXTS.contains(ext)) return "image/*";
        if (VIDEO_EXTS.contains(ext)) return "video/*";
        return "application/octet-stream";
    }

    private SaveResult saveIncomingFile(InputStream in, long contentLength, boolean isChunked, String fileName) {
        SaveResult res = new SaveResult();
        res.name = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot >= 0) ext = fileName.substring(dot).toLowerCase(Locale.ROOT);
        boolean isImg = IMAGE_EXTS.contains(ext);
        boolean isVid = VIDEO_EXTS.contains(ext);
        res.kind = isImg ? "image" : (isVid ? "video" : "file");
        String mimeType = inferMimeStatic(fileName);

        ContentResolver resolver = context.getContentResolver();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Uri collection;
            String relPath;
            if (isImg) {
                collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_PICTURES + "/轻传";
                res.locationLabel = "手机相册 / 轻传";
            } else if (isVid) {
                collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_MOVIES + "/轻传";
                res.locationLabel = "手机相册 / 轻传";
            } else {
                collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
                relPath = Environment.DIRECTORY_DOWNLOADS + "/轻传";
                res.locationLabel = "手机下载 / 轻传";
            }

            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, relPath);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);

            Uri itemUri = resolver.insert(collection, values);
            if (itemUri == null) {
                Log.e(TAG, "MediaStore insert returned null for " + fileName + " mime=" + mimeType);
                res.ok = false;
                return res;
            }

            boolean completed = false;
            try {
                long total;
                try (OutputStream out = resolver.openOutputStream(itemUri)) {
                    if (out == null) throw new IllegalStateException("openOutputStream null");
                    total = isChunked
                            ? copyChunkedStream(in, out, -1L)
                            : copyStreamExact(in, out, contentLength);
                    out.flush();
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                resolver.update(itemUri, done, null, null);
                res.size = total;
                res.ok = true;
                completed = true;
                return res;
            } catch (Exception e) {
                Log.w(TAG, "Incoming transfer interrupted/failed for " + fileName + ": " + e.getMessage());
                res.ok = false;
                return res;
            } finally {
                if (!completed) {
                    try {
                        resolver.delete(itemUri, null, null);
                    } catch (Exception delErr) {
                        Log.w(TAG, "Failed to delete incomplete MediaStore item: " + delErr.getMessage());
                    }
                }
            }
        } else {
            String dirType = isImg
                    ? Environment.DIRECTORY_PICTURES
                    : (isVid ? Environment.DIRECTORY_MOVIES : Environment.DIRECTORY_DOWNLOADS);
            File dir = Environment.getExternalStoragePublicDirectory(dirType);
            File sub = new File(dir, "轻传");
            if (!sub.exists()) sub.mkdirs();
            File target = new File(sub, fileName);
            boolean completed = false;
            try {
                long total;
                try (FileOutputStream fos = new FileOutputStream(target)) {
                    total = isChunked
                            ? copyChunkedStream(in, fos, -1L)
                            : copyStreamExact(in, fos, contentLength);
                    fos.flush();
                }
                MediaScannerConnection.scanFile(context, new String[]{target.getAbsolutePath()}, null, null);
                res.size = total;
                res.path = target.getAbsolutePath();
                res.locationLabel = (isImg || isVid) ? "手机相册 / 轻传" : "手机下载 / 轻传";
                res.ok = true;
                completed = true;
                return res;
            } catch (Exception e) {
                Log.w(TAG, "Incoming transfer failed (legacy) for " + fileName + ": " + e.getMessage());
                res.ok = false;
                return res;
            } finally {
                if (!completed && target.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                }
            }
        }
    }

    private long copyStreamExact(InputStream in, OutputStream out, long contentLength) throws IOException {
        byte[] buf = new byte[65536];
        long total = 0L;
        if (contentLength >= 0) {
            while (total < contentLength) {
                int toRead = (int) Math.min(buf.length, contentLength - total);
                int n = in.read(buf, 0, toRead);
                if (n < 0) throw new EOFException("Unexpected EOF: got " + total + " / " + contentLength);
                out.write(buf, 0, n);
                total += n;
            }
        } else {
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
                total += n;
            }
        }
        return total;
    }

    private String sanitizeFileName(String name) {
        String base = new File(name).getName().replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "_").trim();
        return base.isEmpty() ? ("file_" + System.currentTimeMillis()) : base;
    }

    private void runUdpBeaconLoop() {
        while (running) {
            if (powerSleepMode) {
                try { waitQuietly(60000L); } catch (InterruptedException e) { break; }
                continue;
            }
            sendUdpBeacon();
            try { waitQuietly(3000L); } catch (InterruptedException e) { break; }
        }
    }

    private void runUdpDiscovery() {
        byte[] buf = new byte[2048];
        while (running) {
            DatagramSocket ds = null;
            try {
                ds = new DatagramSocket(null);
                ds.setReuseAddress(true);
                ds.bind(new InetSocketAddress(DROP_PORT));
                ds.setBroadcast(true);
                udpSocket = ds;
                Log.i(TAG, "UDP discovery bound on port " + DROP_PORT);

                while (running && !ds.isClosed()) {
                    DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                    ds.receive(pkt);
                    String text = new String(pkt.getData(), pkt.getOffset(), pkt.getLength(), StandardCharsets.UTF_8);
                    try {
                        JSONObject msg = new JSONObject(text);
                        if ("litedrop".equals(msg.optString("app")) && "pc".equals(msg.optString("role"))) {
                            String remoteIp = pkt.getAddress() != null ? pkt.getAddress().getHostAddress() : "";
                            markPcSeen(remoteIp, msg.optString("name", "我的电脑"));
                        }
                    } catch (Exception ignored) {}
                }
            } catch (Exception e) {
                if (running) {
                    Log.e(TAG, "UDP discovery bind/receive failed on port " + DROP_PORT + ", retrying in 2s", e);
                }
            } finally {
                if (ds != null) {
                    try { ds.close(); } catch (Exception ignored) {}
                }
                if (udpSocket == ds) {
                    udpSocket = null;
                }
            }
            if (running) {
                try { Thread.sleep(2000); } catch (InterruptedException ie) { break; }
            }
        }
    }

    private void sendUdpBeacon() {
        try {
            DatagramSocket ds = udpSocket;
            if (ds == null || ds.isClosed()) return;
            JSONObject obj = new JSONObject();
            obj.put("app", "litedrop");
            obj.put("role", "phone");
            obj.put("version", VERSION);
            obj.put("name", Build.MODEL);
            obj.put("port", DROP_PORT);
            byte[] bytes = obj.toString().getBytes(StandardCharsets.UTF_8);

            Set<InetAddress> targets = new HashSet<>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            if (nis != null) {
                for (NetworkInterface ni : Collections.list(nis)) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        InetAddress bcast = ia.getBroadcast();
                        if (bcast != null) targets.add(bcast);
                    }
                }
            }
            for (InetAddress addr : targets) {
                try {
                    ds.send(new DatagramPacket(bytes, bytes.length, addr, DROP_PORT));
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private void runProbeLoop() {
        while (running) {
            updatePowerSleepState(false);
            if (powerSleepMode) {
                try { waitQuietly(60000L); } catch (InterruptedException e) { break; }
                continue;
            }
            List<String> localIps = getLocalIps();
            String ipKey = String.join(",", localIps);
            boolean networkChanged = !ipKey.equals(lastLocalIpsKey);
            lastLocalIpsKey = ipKey;

            boolean hit = probeCandidates();
            if (!hit) {
                fetchCloudBeaconAndProbe(networkChanged);
            }
            boolean nowOnline = isPcOnline();
            if (nowOnline) {
                long now = System.currentTimeMillis();
                if (networkChanged || (now - lastAnnounceAt) >= 12000L) {
                    announceToPc(pcIp);
                }
            } else {
                boolean shouldNotifyOffline = false;
                synchronized (pcStateLock) {
                    if (reportedOnline) {
                        reportedOnline = false;
                        reportedPcIp = "";
                        shouldNotifyOffline = true;
                    }
                }
                if (shouldNotifyOffline) {
                    listener.onPcStateChanged(false, "", "");
                }
            }
            try { waitQuietly(4000L); } catch (InterruptedException e) { break; }
        }
    }

    private boolean probeCandidates() {
        List<String> ips = new ArrayList<>();
        String manual = getManualPcIp();
        if (!manual.isEmpty()) ips.add(manual);
        if (!pcIp.isEmpty() && !ips.contains(pcIp)) ips.add(pcIp);
        for (String hip : getSavedPcIps()) {
            if (!ips.contains(hip)) ips.add(hip);
        }

        for (String ip : ips) {
            if (probeSingleIp(ip)) return true;
        }
        return false;
    }

    private void fetchCloudBeaconAndProbe(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && (now - lastCloudBeaconAt) < 20000L) return;
        lastCloudBeaconAt = now;

        HttpURLConnection conn = null;
        try {
            URL url = new URL(BEACON_RAW_URL + "?t=" + now);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() == 200) {
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] b = new byte[1024];
                    int n;
                    while ((n = in.read(b)) >= 0) baos.write(b, 0, n);
                    JSONObject obj = new JSONObject(baos.toString("UTF-8"));
                    JSONArray arr = obj.optJSONArray("ips");
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            String cand = arr.optString(i, "").trim();
                            if (!cand.isEmpty() && probeSingleIp(cand)) {
                                announceToPc(cand);
                                return;
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void announceToPc(String targetPcIp) {
        if (targetPcIp == null || targetPcIp.isEmpty()) return;
        lastAnnounceAt = System.currentTimeMillis();
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + targetPcIp + ":" + DROP_PORT + "/litedrop/announce");
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(3500);
            conn.setRequestProperty("X-LiteDrop-Token", TOKEN);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            int[] bat = readBatteryStatus();
            JSONObject body = new JSONObject();
            body.put("name", Build.MODEL);
            body.put("version", VERSION);
            body.put("port", DROP_PORT);
            body.put("battery", bat[0]);
            body.put("charging", bat[1] == 1);
            body.put("hasAllFilesPerm", LiteDropMediaFs.hasAllFilesPermission());
            body.put("ips", new JSONArray(getLocalIps()));
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            conn.getResponseCode();
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private boolean probeSingleIp(String ip) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + ip + ":" + DROP_PORT + "/litedrop/ping");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(1100);
            conn.setReadTimeout(1100);
            conn.setRequestMethod("GET");
            if (conn.getResponseCode() == 200) {
                try (InputStream in = conn.getInputStream()) {
                    ByteArrayOutputStream baos = new ByteArrayOutputStream();
                    byte[] b = new byte[1024];
                    int n;
                    while ((n = in.read(b)) >= 0) baos.write(b, 0, n);
                    JSONObject obj = new JSONObject(baos.toString("UTF-8"));
                    if (obj.optBoolean("ok") && "litedrop".equals(obj.optString("app")) && "pc".equals(obj.optString("role"))) {
                        markPcSeen(ip, obj.optString("name", "我的电脑"));
                        return true;
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return false;
    }

    public static List<String> getLocalIps() {
        List<String> lan = new ArrayList<>();
        List<String> tailscale = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            if (nis != null) {
                for (NetworkInterface ni : Collections.list(nis)) {
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    String name = ni.getName().toLowerCase(Locale.ROOT);
                    if (name.contains("rmnet") || name.contains("ccmni")) continue;
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        InetAddress addr = ia.getAddress();
                        if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                            String host = addr.getHostAddress();
                            if (host == null || host.startsWith("169.254.")) continue;
                            if (host.startsWith("100.")) {
                                if (!tailscale.contains(host)) tailscale.add(host);
                            } else if (!name.contains("tun")) {
                                if (!lan.contains(host)) lan.add(host);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        lan.addAll(tailscale);
        return lan;
    }
}
